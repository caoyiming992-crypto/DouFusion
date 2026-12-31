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
      FROM ai_feedback f WHERE f.learn=1 AND f.vote<>0 AND f.tag NOT IN(SELECT tag FROM df_limited) AND
      f.id=(SELECT max(i.id) FROM ai_feedback i WHERE i.work=f.work AND i.tag=f.tag AND i.scene=f.scene)
      AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=f.work AND t.split='保留')
      AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=f.work AND verify=1)
      AND NOT EXISTS(SELECT 1 FROM ai_hit WHERE work=f.work AND tag='限制展示' AND manual=1)
      AND EXISTS(SELECT 1 FROM df_profile WHERE work=f.work AND partial=0)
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
  int learned,pending,held,manual,unsupported,changes;
  String origin="旧编辑器";
  final List<Map<String,Object>> items=new ArrayList<>();
  boolean defaultLearn(io.flutter.plugin.common.MethodCall call){
    return learning()&&!Boolean.FALSE.equals(call.argument("teach"));
  }
  static boolean canLearn(String mode){
    return switch(mode){case "style","personal","visual","sequence","" -> true;default -> false;};
  }
  String receipt(){
    if(changes==0)return "已记录过此决定，没有重复计票";
    var summary=new ArrayList<String>();
    if(learned>0)summary.add(learned+" 项已记住 · 仅在本机使用");
    if(pending>0)summary.add(pending+" 项已保存，等待学习 · 待提取本机特征");
    if(held>0)summary.add(held+" 项仅用于测试 · 只计独立预测");
    if(manual>0)summary.add(manual+" 项只改本条");
    if(unsupported>0)summary.add(unsupported+" 项仅标注 · 已停用、保留集或复核范围不支持学习");
    return "已记录 "+changes+" 项 · "+String.join("，",summary);
  }
  void correct(List<Long> ids,String tag,int vote,boolean teach,boolean validate,String mode){
    if(vote<-1||vote>1)throw new IllegalArgumentException("未知标注状态");
    boolean supported=canLearn(mode)&&!ai.shared.getStringSet("disabledRules",Set.of()).contains(tag)&&!tag.equals("限制展示")&&!Vision.ACCOUNT.contains(tag);
    var targets=new ArrayList<Long>();
    for(long id:new LinkedHashSet<>(ids)){
      var state=db.rows("""
          SELECT coalesce(h.manual,0) prev,coalesce(f.learn,0) learn,coalesce(t.verify,0) held,
          CASE WHEN p.partial=0 AND json_extract(p.features,'$.encoder')=? THEN 1 ELSE 0 END ready,
          NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback v ON v.id=a.feedback WHERE v.work=w.id) AS unseen,
          """+Device231.SAFE+"""
           AS safe FROM library_works w LEFT JOIN df_training t ON t.work=w.id
           LEFT JOIN df_profile p ON p.work=w.id LEFT JOIN ai_hit h ON h.work=w.id AND h.tag=? AND h.frame='*'
           LEFT JOIN ai_feedback f ON f.id=(SELECT max(id) FROM ai_feedback WHERE work=w.id AND tag=?)
           WHERE w.id=?
          """,Encoder231.MODEL,tag,tag,id);
      if(state.isEmpty())continue;
      var row=state.get(0);
      int prev=((Long)row.get("prev")).intValue();
      boolean test=validate||(long)row.get("held")==1||(long)row.get("unseen")==0;
      boolean usable=supported&&(long)row.get("safe")==1;
      boolean include=teach&&vote!=0&&usable&&!test;
      String purpose=vote==0?"remove":include?"sample":!usable?"restricted":test&&teach?"hold":!learning()?"off":"only";
      items.add(Map.of("work",id,"tag",tag,"vote",vote,"purpose",purpose,"ready",row.get("ready")));
      if(vote==prev&&include==((long)row.get("learn")==1)&&
          (vote==0||include||purpose.equals("hold")&&!validate
            ||db.value("SELECT 1 FROM df_intent WHERE feedback=(SELECT max(id) FROM ai_feedback WHERE work=? AND tag=?) AND purpose=?",id,tag,purpose)>0))continue;
      changes++;
      db.write("INSERT INTO ai_feedback(work,tag,scene,vote,prev,learn) SELECT id,?,kind,?,?,? FROM library_works WHERE id=?",
          tag,vote,prev,include?1:0,id);
      db.write("INSERT INTO df_intent VALUES(last_insert_rowid(),?,?,coalesce((SELECT revision FROM df_media WHERE work=?),0))",purpose,origin,id);
      if(include){
        if((long)row.get("ready")==0){
          db.write("INSERT OR REPLACE INTO df_need(work) VALUES(?)",id);
          pending++;
        }else learned++;
      }else if(test&&teach&&vote!=0&&usable){
        if(validate)db.write("INSERT INTO df_training(work,verify,done) VALUES(?,1,1) ON CONFLICT(work) DO UPDATE SET verify=1",id);
        if(validate)new Local23(ai).answer(id,tag,vote);
        held++;
      }else if(teach&&!usable&&vote!=0)unsupported++;
      else manual++;
      if(prev!=vote)targets.add(id);
    }
    if(!targets.isEmpty())db.manual(targets,tag,vote);
  }
  static void restore(AiIndex db,Map<String,Object> row){
    long work=(long)row.get("work");
    db.manual(List.of(work),(String)row.get("tag"),((Long)row.get("prev")).intValue());
    db.write("DELETE FROM ai_feedback WHERE id=?",row.get("id"));
    if(db.value("""
        SELECT 1 FROM ai_feedback f WHERE f.work=? AND f.tag=? AND f.learn=1
        AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
        AND NOT EXISTS(SELECT 1 FROM df_profile p WHERE p.work=f.work AND partial=0 AND json_extract(p.features,'$.encoder')=?)
        """,work,row.get("tag"),Encoder231.MODEL)!=0)db.write("INSERT OR IGNORE INTO df_need(work) VALUES(?)",work);
  }
  String undo(long work){
    return db.db.runInTransaction(()->{
      var prev=db.rows("SELECT id,work,tag,prev FROM ai_feedback WHERE work=? ORDER BY id DESC LIMIT 1",work);
      if(prev.isEmpty())return "没有可撤销的修正";
      var row=prev.get(0);
      restore(db,row);
      new Local23(ai).reviewApplied();
      return "已撤销上次修正";
    });
  }
  String preference(String action,String key){
    var e=ai.shared.edit();
    switch(action){
      case "forget" -> {
        db.db.runInTransaction(()->{
          db.write("UPDATE df_intent SET purpose='cleared' WHERE purpose IN ('sample','hold')");
          db.write("UPDATE ai_feedback SET learn=0 WHERE learn=1");
          db.write("DELETE FROM df_box");db.write("DELETE FROM df_scale");
          db.write("DELETE FROM df_need");db.write("DELETE FROM df_answer");db.write("DELETE FROM df_blind");
          db.write("DELETE FROM df_training");db.write("DELETE FROM df_entry");
          db.write("DELETE FROM df_study");db.write("DELETE FROM df_roll");db.write("DELETE FROM df_study_hit");
          new Local23(ai).clearOutputs();
        });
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
    if(rows.isEmpty())rows=db.rows("""
        SELECT '{}' payload,'local' version,0 run,w.kind FROM library_works w WHERE w.id=?
        AND (EXISTS(SELECT 1 FROM df_profile p WHERE p.work=w.id) OR EXISTS(SELECT 1 FROM df_link l WHERE l.work=w.id) OR EXISTS(SELECT 1 FROM df_suspect s WHERE s.work=w.id))""",id);
    if(rows.isEmpty())return Map.of();
    var review=rows.get(0);
    var data=json.readTree((String)review.remove("payload"));
    review.put("batches",json.convertValue(data.path("batches").isArray()?data.path("batches"):json.createArrayNode(),List.class));
    review.put("scope",data.path("scope").asText());
    var suggestions=new LinkedHashMap<String,Map<String,Object>>();
    var marked=new HashSet<String>();
    var denied=new HashSet<String>();
    for(var m:db.rows("SELECT tag,manual FROM ai_hit WHERE work=?",id)){
      String key=(String)m.get("tag");
      marked.add(key);
      if(((Number)m.get("manual")).intValue()<0)denied.add(key);
    }
    boolean adultAllowed=ReviewScope.allowed(ai,id);
    var rules=ai.book().rules;
    for(var hit:data.path("candidates")){
      String tag=AiRules.canonical(hit.path("tag").asText(),ai.vocab.path("别名"));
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
    var visible=json.createArrayNode();
    for(var hit:data.path("hits")){
      String tag=AiRules.canonical(hit.path("tag").asText(),ai.vocab.path("别名"));
      if(adultAllowed||!rules.path(tag).path("mode").asText().equals("adult"))visible.add(hit);
    }
    review.put("raw",json.convertValue(visible,List.class));
    if(db.value("SELECT 1 FROM df_training WHERE work=? AND verify=1",id)!=0){
      review.put("predictions",List.of());review.put("candidates",List.of());
      return review;
    }
    boolean safe=db.value("SELECT 1 FROM library_works w WHERE w.id=? AND "+Device231.SAFE,id)>0;
    review.put("predictions",safe?db.rows("SELECT tag,score,eligible,applied,stamp,version FROM df_prediction WHERE work=? AND tag NOT IN(SELECT tag FROM df_limited)",id):List.of());
    if(safe){
      var profiles=db.rows("SELECT features FROM df_profile WHERE work=? AND partial=0",id);
      if(!profiles.isEmpty()){
        var features=json.readTree((String)profiles.get(0).get("features"));
        boolean adult=adultAllowed;
        var scores=new Local23(ai).suggest(id,features,adult,false);
        scores.removeIf(x->marked.contains(x.get("tag")));
        review.put("neighbors",scores.stream().map(score->{
          var suggestion=new HashMap<>(score);
          String key=(String)score.get("tag");
          suggestion.put("name",ai.shared.getString("show."+key,key));
          return suggestion;
        }).toList());
        for(var s:scores){
          String tag=(String)s.get("tag");
          if((boolean)s.get("eligible")||suggestions.containsKey(tag)){
            var row=suggestions.computeIfAbsent(tag,k->new HashMap<>(Map.of("tag",tag,"frames",List.of())));
            row.put("name",ai.shared.getString("show."+tag,tag));
            row.put("rank",Double.compare((double)s.get("score"),0));row.put("why",s.get("why"));
          }
        }
      }
    }
    if(safe){
      // Decode each saved frame identifier once even when several rules share it.
      var anchors=new HashMap<String,Map<String,Object>>();
      var list=db.rows(AiIndex.LOCAL_IDEAS.replace("w.id","?1"),id);
      if(list.stream().anyMatch(row->row.get("point")!=null)){
        for(var f:db.rows("""
            SELECT json_extract(v.value,'$.item') item,json_extract(v.value,'$.slot') slot,
              json_extract(v.value,'$.ms') timeMs,json_extract(v.value,'$.track') track,
              json_extract(v.value,'$.anchor') anchor
            FROM df_profile p,json_each(p.features,'$.vectors') v WHERE p.work=?""",id))
          anchors.put(f.get("item")+":"+f.remove("anchor"),f);
      }
      for(var hint:list){
        String tag=(String)hint.get("tag");
        if(ai.book().disabled.contains(tag)||suggestions.containsKey(tag))continue;
        var frames=new ArrayList<Map<String,Object>>();
        if(hint.get("point") instanceof String point&&anchors.containsKey(point)){
          var f=new HashMap<>(anchors.get(point));
          f.put("id","local:"+point);f.put("basis",hint.get("why"));frames.add(f);
        }
        suggestions.put(tag,Map.of("tag",tag,"name",ai.shared.getString("show."+tag,tag),"rank",0,
            "why",hint.get("why"),"frames",frames));
      }
    }
    var result=new ArrayList<>(suggestions.values());
    result.sort(Comparator.comparingInt(x->-(int)x.get("rank")));
    review.put("candidates",result);
    return review;
  }
}
