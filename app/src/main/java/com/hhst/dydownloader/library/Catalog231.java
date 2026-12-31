package com.hhst.dydownloader.library;

import io.flutter.plugin.common.MethodCall;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.*;

final class Catalog231 {
  final AiLibrary ai;final AiIndex db;
  Catalog231(AiLibrary ai){this.ai=ai;db=ai.index;}
  // An editor is bound to both the human decisions and the media it actually displayed.
  String revision(List<Long> ids){
    if(ids.isEmpty())return "";
    var rows=db.rows("""
        SELECT r.id,r.sizeBytes,r.createTime,r.sourceKey,r.downloadPath,coalesce(e.n,0) version,coalesce(m.revision,0) media
        FROM json_each(?) ids JOIN resources r ON r.id=ids.value AND r.parentId=0
        LEFT JOIN df_edit_rev e ON e.work=r.id LEFT JOIN df_media m ON m.work=r.id ORDER BY r.id
        """,ids.toString());
    return rows.size()!=ids.size()?"missing":UUID.nameUUIDFromBytes(json.valueToTree(rows).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
  }
  Map<String,Object> catalog(long id)throws IOException{return catalog(id,id==0?List.of():List.of(id));}
  Map<String,Object> catalog(long id,List<Long> ids)throws IOException{
    String stamp=revision(ids);
    var book=ai.book();
    var tags=new LinkedHashMap<String,Map<String,Object>>();
    boolean verified=allowed(id);
    book.rules.fields().forEachRemaining(e->{
      var rule=e.getValue();var key=e.getKey();
      if(ACCOUNT.contains(key)||Set.of("behavior","manual").contains(rule.path("mode").asText()))return;
      if(rule.path("mode").asText().equals("adult")&&!verified)return;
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
    var aliases=new LinkedHashMap<String,String>();
    ai.vocab.path("别名").fields().forEachRemaining(e->{if(tags.containsKey(e.getValue().asText()))aliases.put(e.getKey(),e.getValue().asText());});
    var title=id==0?List.<Map<String,Object>>of():db.rows("SELECT text,authorNickname FROM library_works WHERE id=?",id);
    var result=new LinkedHashMap<String,Object>(Map.of("version",stamp,"topics",topics,"words",new ArrayList<>(tags.values()),"aliases",aliases,
      "work",title.isEmpty()?Map.of():title.get(0),
      "current",db.evidence(id).stream().filter(h->tags.containsKey(h.get("tag"))).toList(),"learn",ai.shared.getBoolean("learn",false),"lock",PreviewJob.prefs(ai.context).getBoolean("libraryLock",false),
      "verified",verified,"held",db.value("SELECT count(*) FROM df_training WHERE verify=1")));
    result.put("learnChosen",ai.shared.contains("learn"));
    return result;
  }
  boolean allowed(long id){
    return ReviewScope.allowed(ai,id);
  }
  String save(MethodCall call,List<Long> ids)throws IOException{
    var changes=SmartGroups.map(call.argument("changes"));
    if(ids.isEmpty()||changes.isEmpty())return "请选择作品与标签";
    var review=new AiReview(ai);
    boolean learn=review.defaultLearn(call);
    boolean verify=Boolean.TRUE.equals(call.argument("verify"));
    if(verify&&!learn)return "从标注学习已关闭，验证未提交。请先开启学习或跳过";
    String op=Objects.toString(call.argument("operation"),"");
    String expected=Objects.toString(call.argument("version"),"");
    review.origin=Objects.toString(call.argument("origin"),ids.size()>1?"批量":"标注");
    long batch=System.currentTimeMillis()*1000+Math.floorMod(System.nanoTime(),1000L);
    var book=ai.book();var votes=new LinkedHashMap<String,Integer>();
    for(var e:changes.entrySet()){
      String k=AiRules.canonical(e.getKey(),ai.vocab.path("别名"));
      String mode=book.rules.path(k).path("mode").asText();
      boolean overlong=k.length()>40||k.length()>32&&db.value("SELECT 1 FROM df_private WHERE tag=? UNION ALL SELECT 1 FROM ai_hit WHERE tag=? LIMIT 1",k,k)==0;
      if(k.isEmpty()||overlong||k.equals("限制展示")||ACCOUNT.contains(k)||Set.of("manual","behavior").contains(mode))return "请在对应的专用入口修改此词";
      if(mode.equals("adult")&&(ids.size()!=1||!allowed(ids.get(0))))return "需要逐件确认复核权限";
      int sign=((Number)e.getValue()).intValue();
      if(votes.putIfAbsent(k,sign)!=null&&votes.get(k)!=sign)return "同一标签不能同时符合和排除";
      if(sign< -1||sign>1)return "未知标注状态";
    }
    int changed=db.db.runInTransaction(()->{
      if(LibraryLock.blocked(ai.context))return -1;
      if(!op.isEmpty()&&db.value("SELECT 1 FROM df_op WHERE token=?",op)!=0)return -2;
      if(!expected.isEmpty()&&(expected.equals("missing")||!expected.equals(revision(ids))))return -3;
      if(call.argument("checked") instanceof Map<?,?> checked){
        for(long id:ids){
          String stamp=revision(List.of(id));
          if(stamp.equals("missing")||!stamp.equals(checked.get(""+id)))return -3;
        }
      }
      if(verify&&db.value("SELECT 1 FROM json_each(?) z WHERE EXISTS(SELECT 1 FROM ai_feedback f WHERE f.work=z.value AND f.learn=1) OR EXISTS(SELECT 1 FROM df_box b WHERE b.work=z.value) LIMIT 1",ids.toString())!=0)return -4;
      long before=db.value("SELECT coalesce(max(id),0) FROM ai_feedback");
      for(var e:votes.entrySet()){
        String k=e.getKey();int vote=e.getValue();
        if(!book.rules.has(k)&&vote!=0)db.write("INSERT OR IGNORE INTO df_private VALUES(?,1)",k);
        review.correct(ids,k,vote,learn,verify,book.rules.path(k).path("mode").asText());
      }
      db.write("INSERT INTO df_edits SELECT id,?,? FROM ai_feedback WHERE id>?",batch,System.currentTimeMillis(),before);
      int n=(int)db.value("SELECT changes()");
      if(!op.isEmpty())db.write("INSERT INTO df_op VALUES(?,?,?)",op,batch,System.currentTimeMillis());
      if(n>0)new Local23(ai).reviewApplied();
      if(Boolean.TRUE.equals(call.argument("advance")))db.write("UPDATE df_training SET done=1 WHERE work=?",ids.get(0));
      return n;
    });
    if(changed==-2){ai.committedEdit=0L;return "此操作已处理，保留之后的新决定";}
    if(changed==-3)return "作品或标注已改变，请重新打开再编辑";
    if(changed==-4)return "已学习的作品不能参与独立验证";
    if(changed<0)return "媒体库已锁定";
    ai.decisions=review.items;
    ai.committedEdit=changed==0?0L:batch;
    return review.receipt();
  }
  String undo(long batch){
    return db.db.runInTransaction(()->{
      var rows=db.rows("SELECT f.* FROM df_edits e JOIN ai_feedback f ON f.id=e.feedback WHERE e.batch=? ORDER BY f.id DESC",batch);
      if(rows.isEmpty())return "记录已撤销或无法成批撤销";
      if(LibraryLock.blocked(ai.context))return "媒体库已锁定";
      int restored=0;
      for(var r:rows){
        if(db.value("SELECT 1 FROM ai_feedback WHERE work=? AND tag=? AND id>?",r.get("work"),r.get("tag"),r.get("id"))>0)continue;
        AiReview.restore(db,r);
        restored++;
      }
      if(restored==0)return "已有更新的决定，请先撤销后续修改";
      new Local23(ai).reviewApplied();
      return "已恢复 "+restored+" 项人工决定"+(restored==rows.size()?"":"，保留 "+(rows.size()-restored)+" 项后续决定");
    });
  }
  List<Map<String,Object>> events(int offset){
    return db.rows("""
        SELECT f.*,e.batch,e.stamp,w.text,w.authorNickname,p.partial,json_extract(p.features,'$.encoder') encoder,t.verify
        FROM ai_feedback f JOIN library_works w ON w.id=f.work LEFT JOIN df_edits e ON e.feedback=f.id
        LEFT JOIN df_profile p ON p.work=w.id LEFT JOIN df_training t ON t.work=w.id
        WHERE f.tag NOT IN(SELECT tag FROM df_limited) OR f.work IN(SELECT work FROM df_scope WHERE active=1)
        ORDER BY f.id DESC LIMIT 60 OFFSET ?
        """,offset);
  }
  Map<String,Object> learning(int offset){
    var result=db.rows("SELECT count(DISTINCT work) n,count(DISTINCT tag) tags FROM (SELECT p.work,f.tag"+
        Local23.VOTE_FROM+") WHERE work NOT IN(SELECT work FROM df_need)").get(0);
    result.put("learning",ai.shared.getBoolean("learn",false));
    result.put("pending",db.value("SELECT count(*) FROM df_need WHERE reason=''"));
    result.put("blocked",db.value("SELECT count(*) FROM df_need WHERE reason<>'' AND EXISTS("+Training23.WANTED+")"));
    result.put("practice",db.value("SELECT count(*) FROM df_training WHERE done=0"));
    result.put("held",db.value("SELECT count(*) FROM df_training WHERE verify=1"));
    var items=new ArrayList<Map<String,Object>>();
    long last=-1;
    List<Map<String,Object>> edits=null;
    for(var row:db.rows("""
        WITH visible AS (
          SELECT f.*,e.batch,e.stamp FROM ai_feedback f LEFT JOIN df_edits e ON f.id=e.feedback
          WHERE f.tag NOT IN(SELECT tag FROM df_limited) OR f.work IN(SELECT work FROM df_scope WHERE active=1)
        ), recent AS (
          SELECT work,max(id) seq FROM visible GROUP BY work ORDER BY seq DESC LIMIT 40 OFFSET ?
        )
        SELECT w.id AS work,w.text,w.authorNickname,t.verify,p.partial,v.batch,v.stamp,v.tag,v.prev,v.vote,v.learn,n.reason waiting,
          (SELECT count(*) FROM df_used u WHERE u.feedback=v.id) AS uses,
          (SELECT purpose FROM df_intent i WHERE i.feedback=v.id) AS purpose,
          (SELECT origin FROM df_intent i WHERE i.feedback=v.id) AS origin,
          NOT EXISTS(SELECT 1 FROM visible f WHERE f.work=v.work AND f.tag=v.tag AND f.id>v.id) currentVote
        FROM recent r JOIN library_works w ON w.id=r.work JOIN visible v USING(work)
        LEFT JOIN df_training t ON t.work=w.id LEFT JOIN df_profile p ON p.work=w.id LEFT JOIN df_need n ON n.work=w.id
        ORDER BY r.seq DESC,v.id DESC
        """,offset)){
      if(last!=(long)row.get("work")){
        last=(long)row.get("work");
        var item=new HashMap<>(row);edits=new ArrayList<>();item.put("edits",edits);items.add(item);
      }
      row.put("name",ai.shared.getString("show."+row.get("tag"),(String)row.get("tag")));
      edits.add(row);
    }
    result.put("items",items);
    return result;
  }
  static final String QUEUE="""
    WITH lanes AS (
      SELECT s.*,r.stage,r.reason,r.changed,r.attempt,r.heartbeat,r.frames,r.origin,r.revision,
        CASE WHEN """+" "+Run240.ACTIVE+"""
          AND r.lease LIKE ? THEN 0
          WHEN s.status IN ('待分析','提取中','分析中','限流') THEN 1
          WHEN s.status IN ('完成','已取消','已忽略','手动设置') THEN 3 ELSE 2 END priority
        """+Run240.JOIN+"""
    ), roots AS (
      SELECT work,min(priority) as rank,sum(priority=0) runs,sum(priority=1) waiting,max(changed) tick
      FROM lanes GROUP BY work
    )
    """;
  static final String[] TABS={"正在处理","等待","需处理","已结束"};
  static Map<String,Object> overview(AiIndex db) {
    var totals=db.rows(QUEUE+"""
      SELECT count(*) total,count(CASE WHEN rank=0 THEN 1 END) running,
        count(CASE WHEN rank=1 THEN 1 END) waiting,count(CASE WHEN rank=2 THEN 1 END) attention,
        count(CASE WHEN rank=3 THEN 1 END) ended,coalesce(sum(runs),0) engines,coalesce(sum(waiting),0) queued
      FROM roots
      """,Run240.PROCESS+"/%").get(0);
    totals.putAll(db.rows("SELECT * FROM df_mode").get(0));
    totals.put("admitting",db.value("SELECT count(*) FROM df_inbox"));
    totals.put("eligible",db.value("SELECT count(*) FROM library_works w WHERE "+Order231.ELIGIBLE));
    totals.put("learn",db.value("SELECT count(DISTINCT work) FROM ai_feedback WHERE learn=1 AND vote<>0"));
    return totals;
  }
  String waiting(String engine,String target,long historical){
    if(engine.equals(Device231.LOCAL)){
      if(ai.shared.getBoolean("devicePause",false))return "用户暂停了本机队列";
      String pressure=AnalysisJob.pressure(ai.context,db);
      if(!pressure.isEmpty())return pressure;
      var last=db.rows("SELECT reason FROM df_scheduler WHERE lane='本机'");
      if(!last.isEmpty()&&!last.get(0).get("reason").equals(""))return (String)last.get(0).get("reason");
      return db.value("SELECT 1 FROM ai_state WHERE provider='本机' AND status='提取中' LIMIT 1")>0?"前一项处理中":"系统尚未启动，原因待查";
    }
    if(!ai.provider.equals(engine)||!ai.model().equals(target))return "切回原服务与模型";
    if(!ai.enabled())return "未开启云服务";
    if(ai.prefs.getBoolean("paused",false))return "用户暂停了云队列";
    return new Queue23(ai).condition(historical==1);
  }
  static List<Map<String,Object>> batches(AiIndex db){
    return db.rows("""
      SELECT c.scope,c.provider,c.stamp,c.model,c.amount,
        CASE WHEN json_valid(c.plan) AND json_type(c.plan)='array' THEN max(count(o.work),json_array_length(c.plan)) ELSE count(o.work) END n,
        count(CASE WHEN r.status='完成' THEN 1 END) done,
        count(CASE WHEN r.status='部分完成' THEN 1 END) partial,
        count(CASE WHEN r.status='已取消' THEN 1 END) cancelled,
        count(CASE WHEN r.status='旧队列待报价' THEN 1 END) requote,
        count(CASE WHEN r.status IS NULL OR r.status='历史记录无法还原' THEN 1 END) unknown,
        (SELECT coalesce(sum(u.amount),0) FROM df_cost b JOIN ai_usage u USING(request) WHERE b.scope=c.scope AND u.pending=0) spent
      FROM df_consent c LEFT JOIN df_order o USING(scope)
      LEFT JOIN df_run r ON r.work=o.work AND r.generation=o.generation AND r.provider=c.provider
      GROUP BY c.scope ORDER BY max(CASE
        WHEN r.status IN ('提取中','分析中') AND """+" "+Run240.LIVE+"""
          THEN 3
        WHEN r.status IN ('待分析','提取中','分析中','限流') THEN 2
        WHEN r.status='旧队列待报价' THEN 0 ELSE 1 END) DESC,c.stamp DESC LIMIT 12""");
  }
  Map<String,Object> tasks(int offset,String tab){
    var totals=overview(db);
    var counts=new ArrayList<Map<String,Object>>();
    int rank=List.of(TABS).indexOf(tab);
    int k=0;for(String key:List.of("running","waiting","attention","ended"))counts.add(Map.of("tab",TABS[k++],"n",totals.get(key)));
    String select=rank<0?"rank<=1":"rank="+rank;
    var rows=db.rows(QUEUE+"""
      ,page AS (SELECT work,rank,tick FROM roots WHERE """+" "+select+"""
        ORDER BY rank,tick DESC,work DESC LIMIT 40 OFFSET ?)
      SELECT s.work,s.status,s.provider,s.target,s.summary,w.text,w.kind,i.advice hint,coalesce(i.reason,s.reason) reason,
        coalesce(i.stage,s.stage) stage,o.scope,s.changed,s.frames,s.attempt,s.heartbeat,s.origin,s.priority,s.history,
        s.generation,s.revision, w.savedAt,("""+Run240.RETRIABLE+"""
        ) retryLocal,
        EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=s.work AND """+" "+AiIndex.ACTIVE+"""
        ) tagged,EXISTS(SELECT 1 FROM df_prediction d WHERE d.work=s.work AND d.eligible=1 AND d.applied=0) suggested
      FROM page p JOIN lanes s USING(work) JOIN library_works w ON w.id=s.work
      LEFT JOIN df_order o ON o.work=s.work AND s.generation=o.generation
      LEFT JOIN df_issue i ON i.work=s.work AND i.task=s.generation AND i.provider=s.provider
      ORDER BY p.rank,p.tick DESC,p.work DESC,s.priority,s.changed DESC
      """,Run240.PROCESS+"/%",offset);
    var items=new ArrayList<Map<String,Object>>();
    var reasons=new HashMap<String,String>();
    var lanes=new ArrayList<Map<String,Object>>();
    long last=-1;
    for(var r:rows){
      if((long)r.get("priority")==1){
        var key=r.get("provider")+"/"+r.get("target")+"/"+r.get("history");
        if(Device231.LOCAL.equals(r.get("provider"))&&Set.of("新下载","补轨").contains(r.get("origin"))&&(long)totals.get("device")==0)
          r.put("reason","本机自动分析已关闭，重新开启后继续");
        else r.put("reason",reasons.computeIfAbsent(key,x->waiting((String)r.get("provider"),(String)r.get("target"),(long)r.get("history"))));
      }
      if((long)r.get("work")!=last){
        last=(long)r.get("work");lanes=new ArrayList<>();
        var root=new HashMap<>(r);root.put("lanes",lanes);items.add(root);
      }
      lanes.add(r);
    }
    return Map.of("items",items,"counts",counts,"hasCloud",db.value("SELECT 1 FROM ai_state WHERE provider=? AND status IN ('待分析','提取中','分析中','限流') LIMIT 1",ai.provider)>0,"pause",ai.shared.getBoolean("devicePause",false),"cloudPause",ai.prefs.getBoolean("paused",false),
      "wait",waiting(Device231.LOCAL,Encoder231.MODEL,0),"provider",ai.provider,"overview",totals,
      "scheduler",db.rows("SELECT * FROM df_scheduler"),"batches",batches(db));
  }
}
