package com.hhst.dydownloader.library;

import java.util.*;
import java.io.IOException;
import static com.hhst.dydownloader.library.Vision.json;

final class AiReview {
  final AiLibrary ai;
  final AiIndex db;
  AiReview(AiLibrary ai){this.ai=ai;db=ai.index;}
  boolean learning(){return ai.shared.getBoolean("learn",false);}
  static int direction(int n,int positive){
    if(n<5)return 0;
    return positive*5>=n*4?1:(n-positive)*5>=n*4?-1:0;
  }
  static String key(String tag,String scene){return scene+"·"+tag;}
  static final String VOTES="""
      SELECT f.tag,f.scene,count(*) n,sum(f.vote=1) positive
      FROM ai_feedback f WHERE f.learn=1 AND f.vote<>0 AND
      f.id=(SELECT max(i.id) FROM ai_feedback i WHERE i.work=f.work AND i.tag=f.tag AND i.scene=f.scene)
      AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=f.work AND t.split='保留')
      GROUP BY f.tag,f.scene
      """;
  List<Map<String,Object>> stats(){
    var rows=db.rows(VOTES);
    for(var row:rows){
      int direction=direction(((Long)row.get("n")).intValue(),((Long)row.get("positive")).intValue());
      String k=key((String)row.get("tag"),(String)row.get("scene"));
      row.put("direction",direction);row.put("adopted",ai.shared.getInt("vote:"+k,0));
      row.put("key",k);
    }
    return rows;
  }
  void correct(List<Long> ids,String tag,int vote,boolean teach,boolean validate){
    db.db.runInTransaction(()->{
      for(long id:ids){
        int prev=(int)db.value("SELECT manual FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,tag);
        db.write("INSERT INTO ai_feedback(work,tag,scene,vote,prev,learn) SELECT id,?,kind,?,?,? FROM library_works WHERE id=?",
           tag,vote,prev,teach&&!validate&&learning()&&db.value("SELECT count(*) FROM ai_trial WHERE work=? AND split='保留'",id)==0?1:0,id);
        if(teach&&validate&&learning())new Local23(ai).answer(id,tag,vote);
      }
      db.manual(ids,tag,vote);
    });
  }
  String undo(long work){
    return db.db.runInTransaction(()->{
      var prev=db.rows("SELECT id,tag,prev FROM ai_feedback WHERE work=? ORDER BY id DESC LIMIT 1",work);
      if(prev.isEmpty())return "没有可撤销的修正";
      var row=prev.get(0);
      db.manual(List.of(work),(String)row.get("tag"),((Long)row.get("prev")).intValue());
      db.write("DELETE FROM ai_feedback WHERE id=?",row.get("id"));
      return "已撤销上次修正";
    });
  }
  String preference(String action,String key){
    var e=ai.shared.edit();
    switch(action){
      case "forget" -> {
        db.db.runInTransaction(()->{db.write("UPDATE ai_feedback SET learn=0 WHERE learn=1");db.write("DELETE FROM df_answer");new Local23(ai).clearOutputs();});
        for(String k:ai.shared.getAll().keySet())if(k.startsWith("vote:")||k.startsWith("threshold.")||k.startsWith("apply."))e.remove(k);
      }
      case "adopt" -> {
        for(var row:stats())if(key.equals(row.get("key")))e.putInt("vote:"+key,(int)row.get("direction"));
      }
      case "rollback" -> e.remove("vote:"+key);
    }
    return e.commit()?"已更新":"保存失败";
  }
  Map<String,Object> detail(long id)throws IOException{
    var rows=db.rows("SELECT r.payload,r.version,r.run,w.kind FROM ai_review r JOIN library_works w ON r.work=w.id WHERE r.work=?",id);
    if(rows.isEmpty())rows=db.rows("SELECT '{}' payload,'local' version,0 run,w.kind FROM df_profile p JOIN library_works w ON p.work=w.id WHERE p.work=?",id);
    if(rows.isEmpty())return Map.of();
    var review=rows.get(0);
    var data=json.readTree((String)review.remove("payload"));
    review.put("batches",json.convertValue(data.path("batches").isArray()?data.path("batches"):json.createArrayNode(),List.class));
    review.put("scope",data.path("scope").asText());
    var suggestions=new LinkedHashMap<String,Map<String,Object>>();
    var marked=new HashSet<String>();
    for(var m:db.rows("SELECT tag FROM ai_hit WHERE work=? AND manual<>0",id))marked.add((String)m.get("tag"));
    boolean adultAllowed=db.value("SELECT adult FROM ai_state WHERE work=?",id)>=2&&ai.shared.getBoolean("mature",false)&&PreviewJob.prefs(ai.context).getBoolean("libraryLock",false);
    var rules=ai.book().rules;
    for(var hit:data.path("candidates")){
      String tag=hit.path("tag").asText();
      if(marked.contains(tag)||!adultAllowed&&rules.path(tag).path("mode").asText().equals("adult"))continue;
      var row=suggestions.computeIfAbsent(tag,k->new HashMap<>(Map.of("tag",tag,"rank",0,"frames",new ArrayList<>())));
      ((List<Object>)row.get("frames")).add(json.convertValue(hit,Map.class));
    }
    if(ai.shared.getBoolean("personal",true)&&!suggestions.isEmpty()&&db.value("SELECT count(*) FROM ai_trial WHERE work=? AND split='保留'",id)==0){
      for(var stat:stats()){
        if(!review.get("kind").equals(stat.get("scene")))continue;
        var row=suggestions.get(stat.get("tag"));if(row==null)continue;
        int adopt=(int)stat.get("adopted");
        int rank=adopt!=0?adopt:(int)stat.get("direction");
        row.put("rank",rank);
        if(rank!=0)row.put("why",(adopt!=0?"个人规则":"同类 "+stat.get("n")+" 件，接受 "+stat.get("positive")+" 件")+(rank<0?" · 降序":" · 优先复核"));
      }
    }
    review.put("raw",json.convertValue(data.path("hits").isArray()?data.path("hits"):json.createArrayNode(),List.class));
    review.put("predictions",db.rows("SELECT tag,score,eligible,applied,stamp,version FROM df_prediction WHERE work=?",id));
    if(db.value("SELECT count(*) FROM ai_trial WHERE work=? AND split='保留'",id)==0){
      var profiles=db.rows("SELECT features FROM df_profile WHERE work=? AND partial=0",id);
      if(!profiles.isEmpty()){
        var features=json.readTree((String)profiles.get(0).get("features"));
        boolean adult=adultAllowed;
        var scores=new Local23(ai).suggest(id,features,adult,false);
        scores.removeIf(x->marked.contains(x.get("tag")));
        review.put("neighbors",scores);
        for(var s:scores){
          String tag=(String)s.get("tag");
          if((boolean)s.get("eligible")||suggestions.containsKey(tag)){
            var row=suggestions.computeIfAbsent(tag,k->new HashMap<>(Map.of("tag",tag,"frames",List.of())));
            row.put("rank",Double.compare((double)s.get("score"),0));row.put("why",s.get("why"));
          }
        }
      }
    }
    var result=new ArrayList<>(suggestions.values());
    result.sort(Comparator.comparingInt(x->-(int)x.get("rank")));
    review.put("candidates",result);
    return review;
  }
}
