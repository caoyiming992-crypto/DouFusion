package com.hhst.dydownloader.library;

import io.flutter.plugin.common.MethodCall;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.*;

final class Catalog231 {
  final AiLibrary ai;final AiIndex db;
  Catalog231(AiLibrary ai){this.ai=ai;db=ai.index;}
  Map<String,Object> catalog(long id)throws IOException{
    var book=ai.book();
    var tags=new LinkedHashMap<String,Map<String,Object>>();
    book.rules.fields().forEachRemaining(e->{
      var rule=e.getValue();var key=e.getKey();
      if(ACCOUNT.contains(key)||Set.of("behavior","manual").contains(rule.path("mode").asText()))return;
      if(rule.path("mode").asText().equals("adult")&&!allowed(id))return;
      var m=tags.computeIfAbsent(key,k->new HashMap<>());
      m.put("kind",rule.path("category").asText("其他"));m.put("disabled",book.disabled.contains(key));
    });
    for(var r:db.rows("SELECT tag,1 custom FROM df_private UNION SELECT tag,0 FROM ai_hit UNION SELECT tag,0 FROM ai_feedback")){
      String key=AiRules.canonical((String)r.get("tag"),ai.vocab.path("别名"));
      if(ACCOUNT.contains(key)||key.equals("限制展示")||book.rules.has(key)&&!tags.containsKey(key))continue;
      var m=tags.computeIfAbsent(key,k->new HashMap<>());
      if((long)r.get("custom")==1)m.put("custom",true);
    }
    for(var r:db.rows("SELECT tag,count(distinct h.work) n,count(distinct CASE WHEN h.manual=1 THEN h.work END) mine FROM ai_hit h WHERE "+AiIndex.ACTIVE+" GROUP BY tag")){
      var tag=tags.get(r.get("tag"));if(tag!=null)tag.putAll(r);
    }
    for(var r:db.rows("SELECT tag,max(id) recent FROM ai_feedback GROUP BY tag")){
      var tag=tags.get(r.get("tag"));if(tag!=null)tag.put("recent",r.get("recent"));
    }
    tags.forEach((k,v)->{v.put("tag",k);v.put("name",ai.shared.getString("show."+k,k));});
    List<String> topics=List.of();
    if(id>0&&ai.shared.getBoolean("title231",false)&&!LibraryLock.blocked(ai.context)){
      var captions=db.rows("SELECT text FROM library_works w WHERE id=? AND commentMedia=0 AND "+Device231.SAFE,id);
      if(!captions.isEmpty())topics=Title231.from(ai).unknown(Objects.toString(captions.get(0).get("text"),""));
    }
    return Map.of("topics",topics,"words",new ArrayList<>(tags.values()),"aliases",json.convertValue(ai.vocab.path("别名"),Map.class),
      "current",db.evidence(id),"learn",ai.shared.getBoolean("learn",false),"lock",PreviewJob.prefs(ai.context).getBoolean("libraryLock",false),
      "verified",allowed(id),"held",db.value("SELECT count(*) FROM df_training WHERE verify=1"));
  }
  boolean allowed(long id){
    return id>0&&ai.shared.getBoolean("mature",false)&&PreviewJob.prefs(ai.context).getBoolean("libraryLock",false)&&db.value("SELECT 1 FROM ai_state WHERE work=? AND adult IN(2,3)",id)==1;
  }
  String save(MethodCall call,List<Long> ids)throws IOException{
    var changes=SmartGroups.map(call.argument("changes"));
    if(ids.isEmpty()||changes.isEmpty())return "请选择作品与标签";
    boolean learn=ai.shared.getBoolean("learn",false)&&Boolean.TRUE.equals(call.argument("teach"));
    boolean verify=Boolean.TRUE.equals(call.argument("verify"));
    long batch=System.nanoTime();
    var book=ai.book();var votes=new LinkedHashMap<String,Integer>();
    for(var e:changes.entrySet()){
      String k=AiRules.canonical(e.getKey(),ai.vocab.path("别名"));
      String mode=book.rules.path(k).path("mode").asText();
      if(k.isEmpty()||k.length()>32||k.equals("限制展示")||ACCOUNT.contains(k)||Set.of("manual","behavior").contains(mode))return "请在对应的专用入口修改此词";
      if(mode.equals("adult")&&(ids.size()!=1||!allowed(ids.get(0))))return "需要逐件确认复核权限";
      votes.put(k,((Number)e.getValue()).intValue());
    }
    var review=new AiReview(ai);
    int changed=db.db.runInTransaction(()->{
      if(LibraryLock.blocked(ai.context))return -1;
      long before=db.value("SELECT coalesce(max(id),0) FROM ai_feedback");
      for(var e:votes.entrySet()){
        String k=e.getKey();int vote=e.getValue();
        if(!book.rules.has(k)&&vote!=0)db.write("INSERT OR IGNORE INTO df_private VALUES(?,1)",k);
        var targets=new ArrayList<Long>();
        for(long id:ids){
          int current=(int)db.value("SELECT manual FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,k);
          if(current!=vote||learn&&!verify&&vote!=0&&db.value("SELECT learn FROM ai_feedback WHERE work=? AND tag=? ORDER BY id DESC LIMIT 1",id,k)==0)targets.add(id);
        }
        if(!targets.isEmpty())review.correct(targets,k,vote,learn&&!book.rules.path(k).path("mode").asText().equals("adult"),verify);
      }
      db.write("INSERT INTO df_edits SELECT id,?,? FROM ai_feedback WHERE id>?",batch,System.currentTimeMillis(),before);
      int n=(int)db.value("SELECT changes()");
      if(Boolean.TRUE.equals(call.argument("advance")))db.write("UPDATE df_training SET done=1 WHERE work=?",ids.get(0));
      return n;
    });
    if(changed<0)return "媒体库已锁定";
    return "已保存 "+changed+" 项 · "+(verify?"仅验证":learn?"已选择学习，可在学习记录查看收录情况":"仅本次标注，不参与学习");
  }
  String undo(long batch){
    return db.db.runInTransaction(()->{
      var rows=db.rows("SELECT f.* FROM df_edits e JOIN ai_feedback f ON f.id=e.feedback WHERE e.batch=? ORDER BY f.id DESC",batch);
      if(rows.isEmpty())return "记录已撤销或无法成批撤销";
      for(var r:rows)if(db.value("SELECT 1 FROM ai_feedback WHERE work=? AND tag=? AND id>?",r.get("work"),r.get("tag"),r.get("id"))>0)return "已有更新的决定，请先撤销后续修改";
      for(var r:rows){
        db.manual(List.of((Long)r.get("work")),(String)r.get("tag"),((Long)r.get("prev")).intValue());
        db.write("DELETE FROM ai_feedback WHERE id=?",r.get("id"));
      }
      return "已恢复 "+rows.size()+" 项人工决定";
    });
  }
  List<Map<String,Object>> events(int offset){
    return db.rows("SELECT f.*,e.batch,e.stamp,w.text,w.authorNickname,p.partial,json_extract(p.features,'$.encoder') encoder,t.verify FROM ai_feedback f JOIN library_works w ON w.id=f.work LEFT JOIN df_edits e ON e.feedback=f.id LEFT JOIN df_profile p ON p.work=w.id LEFT JOIN df_training t ON t.work=w.id ORDER BY f.id DESC LIMIT 60 OFFSET ?",offset);
  }
  Map<String,Object> tasks(int offset,String tab){
    String by="CASE WHEN s.status IN ('待分析','分析中','提取中','限流') THEN '进行中' WHEN s.status IN ('已忽略','完成','已取消','手动设置') THEN '已结束' ELSE '需处理' END";
    var rows=db.rows("SELECT s.work,s.status,s.provider,s.target,s.summary,w.text,w.kind,i.advice hint,i.reason,i.stage,o.scope FROM ai_state s JOIN library_works w ON w.id=s.work LEFT JOIN df_order o ON o.work=s.work AND s.generation=o.generation LEFT JOIN df_issue i ON i.work=s.work AND i.task=s.generation WHERE "+by+"=? ORDER BY s.status IN('提取中','分析中') DESC,w.savedAt DESC,w.id DESC LIMIT 40 OFFSET ?",tab,offset);
    var counts=db.rows("SELECT "+by+" tab,count(*) n FROM ai_state s GROUP BY tab");
    return Map.of("items",rows,"counts",counts,"pause",ai.shared.getBoolean("devicePause",false),"cloudPause",ai.prefs.getBoolean("paused",false),
      "wait",db.busy()?"下载优先":ai.shared.getBoolean("devicePause",false)?"本机暂停":"本机等待系统调度或电量恢复","provider",ai.provider,
      "batches",db.rows("SELECT c.scope,c.provider,c.stamp,count(*) n,sum(s.status='完成') done,sum(s.status='已取消') cancelled,(SELECT sum(u.amount) FROM df_cost b JOIN ai_usage u USING(request) WHERE b.scope=c.scope AND u.pending=0) spent FROM df_consent c JOIN df_order o USING(scope) JOIN ai_state s ON s.work=o.work GROUP BY c.scope ORDER BY c.stamp DESC LIMIT 8"));
  }
}
