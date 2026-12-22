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
  void correct(List<Long> ids,String tag,int vote){
    db.db.runInTransaction(()->{
      for(long id:ids){
        int prev=(int)db.value("SELECT manual FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,tag);
        db.write("INSERT INTO ai_feedback(work,tag,scene,vote,prev,learn) SELECT id,?,kind,?,?,? FROM library_works WHERE id=?",
           tag,vote,prev,learning()&&db.value("SELECT count(*) FROM ai_trial WHERE work=? AND split='保留'",id)==0?1:0,id);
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
        db.db.runInTransaction(()->db.write("UPDATE ai_feedback SET learn=0 WHERE learn=1"));
        for(String k:ai.shared.getAll().keySet())if(k.startsWith("vote:"))e.remove(k);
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
    if(rows.isEmpty())return Map.of();
    var review=rows.get(0);
    var data=json.readTree((String)review.remove("payload"));
    review.put("batches",json.convertValue(data.path("batches"),List.class));
    review.put("scope",data.path("scope").asText());
    var suggestions=new LinkedHashMap<String,Map<String,Object>>();
    var marked=new HashSet<String>();
    for(var m:db.rows("SELECT tag FROM ai_hit WHERE work=? AND manual<>0",id))marked.add((String)m.get("tag"));
    for(var hit:data.path("candidates")){
      String tag=hit.path("tag").asText();
      if(marked.contains(tag))continue;
      var row=suggestions.computeIfAbsent(tag,k->new HashMap<>(Map.of("tag",tag,"rank",0,"frames",new ArrayList<>())));
      ((List<Object>)row.get("frames")).add(json.convertValue(hit,Map.class));
    }
    if(learning()&&!suggestions.isEmpty()&&db.value("SELECT count(*) FROM ai_trial WHERE work=? AND split='保留'",id)==0){
      for(var stat:stats()){
        if(!review.get("kind").equals(stat.get("scene")))continue;
        var row=suggestions.get(stat.get("tag"));if(row==null)continue;
        int adopt=(int)stat.get("adopted");
        int rank=adopt!=0?adopt:(int)stat.get("direction");
        row.put("rank",rank);
        if(rank!=0)row.put("why",(adopt!=0?"个人规则":"同类 "+stat.get("n")+" 件，接受 "+stat.get("positive")+" 件")+(rank<0?" · 降序":" · 优先复核"));
      }
    }
    var result=new ArrayList<>(suggestions.values());
    result.sort(Comparator.comparingInt(x->-(int)x.get("rank")));
    review.put("candidates",result);
    return review;
  }
}
