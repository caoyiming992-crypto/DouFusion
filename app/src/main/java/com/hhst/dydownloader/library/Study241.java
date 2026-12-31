package com.hhst.dydownloader.library;

import android.os.SystemClock;
import io.flutter.plugin.common.MethodCall;
import java.io.*;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** One explicit, resumable course on the existing local lane. No provider handoff. */
final class Study241 {
  static final String[] PHASE={"扫描历史标注","提取视觉特征","建立个人学习样本","验证学习结果","分析历史作品","补全遗漏标签","更新搜索与智能分组","完成"};
  static final String ACTIVE="SELECT 1 FROM df_study WHERE state='运行'";
  static final String LAST="SELECT * FROM df_study ORDER BY batch DESC LIMIT 1";
  private final AiLibrary ai;
  private final AiIndex db;
  Study241(AiLibrary ai){this.ai=ai;db=ai.index;}
  static long now(){return System.currentTimeMillis();}
  static boolean yes(Map<String,Object> row,String key){return ((Number)row.getOrDefault(key,0L)).longValue()!=0;}
  // Old builds can have either just a manual hit or a feedback row. Never take a machine hit as a vote.
  static final String PEOPLE="""
      WITH current AS (
        SELECT f.work,f.tag,f.id,f.vote,f.learn FROM ai_feedback f
        WHERE NOT EXISTS(SELECT 1 FROM ai_feedback x WHERE x.work=f.work AND x.tag=f.tag AND x.id>f.id)
      ), human AS (
        SELECT h.work,h.tag,h.manual vote,f.id,f.learn FROM ai_hit h
        LEFT JOIN current f ON f.work=h.work AND f.tag=h.tag AND f.vote=h.manual WHERE h.manual<>0
        UNION ALL
        SELECT work,tag,vote,id,learn FROM current f WHERE vote<>0
        AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=f.work AND h.tag=f.tag AND h.manual<>0)
      )
      SELECT f.work,f.tag,f.vote,f.id,coalesce(f.learn,0) learn,coalesce(i.purpose,'legacy') purpose,
        coalesce(m.revision,0) media,i.media recorded,coalesce((SELECT n FROM df_edit_rev WHERE work=w.id),0) edits,
        coalesce((SELECT max(a.feedback) FROM df_answer a JOIN ai_feedback x ON x.id=a.feedback WHERE x.work=w.id),0) answer,coalesce(n.reason,'') reason,w.kind,
        coalesce(t.verify,0)=1 OR EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback x ON x.id=a.feedback WHERE x.work=w.id) held,
        coalesce(p.partial=0 AND coalesce(substr(e.model,1,instr(e.model||'|','|')-1),json_extract(p.features,'$.encoder'))=?,0) ready,
        (f.tag NOT IN(SELECT tag FROM df_limited) AND """+" "+Device231.SAFE+"""
        ) safe
      FROM human f JOIN library_works w ON w.id=f.work
      LEFT JOIN df_intent i ON f.id=i.feedback LEFT JOIN df_media m ON m.work=f.work
      LEFT JOIN df_training t ON t.work=f.work LEFT JOIN df_need n ON n.work=f.work
      LEFT JOIN df_profile p ON p.work=f.work LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp
      WHERE f.work<=? ORDER BY f.work,f.tag
      """;
  String reason(Map<String,Object> r)throws IOException{
    String tag=(String)r.get("tag");
    var book=ai.book();
    String mode=book.rules.path(tag).path("mode").asText();
    if(!yes(r,"safe")||tag.equals("限制展示")||Vision.ACCOUNT.contains(tag)||!AiReview.canLearn(mode))return "保护范围或仅限人工";
    if(book.disabled.contains(tag))return "已停用该词";
    if(r.get("recorded")!=null&&!r.get("media").equals(r.get("recorded")))return "原件已变，需重新确认";
    String intent=(String)r.get("purpose");
    if(Set.of("only","off","restricted","cleared").contains(intent))return "已选仅标注、停用或清除";
    if(yes(r,"held"))return "独立验证";
    if(yes(r,"learn"))return "";
    return intent.equals("legacy")?"旧版用途不明":"待重新确认";
  }
  Map<String,Object> inspect()throws IOException{
    var all=new HashSet<Long>();var ready=new HashSet<Long>();var missing=new HashSet<Long>();
    var waiting=new HashSet<Long>();var hold=new HashSet<Long>();var old=new HashSet<Long>();
    var blocked=new LinkedHashMap<String,Integer>();
    long version=db.value("SELECT n FROM df_lesson_rev");
    var rows=db.rows(PEOPLE,Encoder231.MODEL,Long.MAX_VALUE);
    int accepted=0;
    for(var row:rows){
      long work=(long)row.get("work");all.add(work);
      if(yes(row,"held"))hold.add(work);
      String why=reason(row);
      if(!why.isEmpty())blocked.merge(why,1,Integer::sum);
      if(why.equals("旧版用途不明"))old.add(work);
      if(!yes(row,"ready")){
        waiting.add(work);
        if(!row.get("reason").equals(""))missing.add(work);
      }else if(why.isEmpty()){ready.add(work);accepted++;}
    }
    // Resolve originals only for missing samples, on the read executor. An unreadable
    // path must neither erase an annotation nor be inferred from queue membership.
    var dao=db.db.resourceDao();
    var ids=new ArrayList<>(waiting);
    for(int start=0;start<ids.size();start+=128){
      var page=ids.subList(start,Math.min(start+128,ids.size()));
      var children=dao.getByParentIds(page);
      var roots=new LinkedHashSet<>(page);
      for(var child:children)roots.remove(child.parentId);
      var assets=new ArrayList<>(children);
      if(!roots.isEmpty())assets.addAll(dao.getByIds(new ArrayList<>(roots)));
      for(var file:assets){
        long work=file.parentId>0?file.parentId:file.id;
        if(!missing.contains(work)&&LibraryCopies.copy(ai.context,file)==null
            &&!com.hhst.dydownloader.util.StorageReferenceUtils.exists(ai.context,file.downloadPath))missing.add(work);
      }
    }
    var data=new LinkedHashMap<String,Object>();
    data.put("works",all.size());data.put("votes",rows.size());data.put("active",ready.size());
    data.put("learned",accepted);data.put("pending",rows.size()-accepted);data.put("extract",waiting.size());
    data.put("missing",missing.size());data.put("legacy",old.size());data.put("held",hold.size());
    data.put("blocked",blocked);data.put("enabled",new AiReview(ai).learning());
    data.put("used",db.value("SELECT count(DISTINCT feedback) FROM df_used"));
    data.put("auto",ai.shared.getBoolean("reclass",false));
    data.put("personal",ai.shared.getBoolean("personal",true));
    data.put("version",version);data.put("status",status());
    return data;
  }
  Map<String,Object> status(){
    var rows=db.rows(LAST);
    if(rows.isEmpty())return Map.of();
    var s=rows.get(0);
    int phase=((Long)s.get("phase")).intValue();
    boolean active=s.get("state").equals("运行");
    boolean running=active&&s.get("owner").equals(Run240.PROCESS)&&AnalysisJob.studying()
      &&now()-(long)s.get("beat")<60000;
    if(active&&!running){
      s.put("state","等待");
      String wait=AnalysisJob.pressure(ai.context,db);
      if(!new AiReview(ai).learning())wait="学习已关闭";
      if(wait.isEmpty()&&db.value("SELECT 1"+Device231.NEXT)>0)wait="新作和本机分析优先";
      if(wait.isEmpty())wait="等待系统派发";
      s.put("reason",wait);
    }
    var counts=db.rows("""
        SELECT coalesce(sum(teacher),0) teachers,coalesce(sum(target),0) targets,
          coalesce(sum(teacher+target),0) total,coalesce(sum(teacher*ready+target*projected),0) done,
          count(CASE WHEN reason<>'' THEN 1 END) failed,coalesce(sum(added),0) added,coalesce(sum(suggested),0) suggested,
          count(CASE WHEN added>0 THEN 1 END) affected FROM df_roll
        """).get(0);
    s.putAll(counts);
    s.put("skipped",db.rows("SELECT key AS reason,value AS n FROM df_study s,json_each(s.notes) WHERE s.batch=?",s.get("batch")));
    s.put("steps",List.of(PHASE));s.put("title",PHASE[phase]);s.put("running",running);
    s.put("errors",db.rows("SELECT r.work,r.reason,w.text FROM df_roll r JOIN library_works w ON w.id=r.work WHERE r.reason<>'' ORDER BY r.work LIMIT 15"));
    s.put("recent",db.rows("""
        SELECT r.work,r.added,r.suggested,w.text,(SELECT group_concat(value,'、') FROM json_each(r.delta)) AS labels
        FROM df_roll r JOIN library_works w ON w.id=r.work WHERE r.added+r.suggested>0 ORDER BY r.stamp DESC LIMIT 24"""));
    s.put("proposals",db.value("SELECT count(*)"+PROPOSALS));
    return s;
  }
  private static final String PROPOSALS="""
      FROM df_prediction p JOIN library_works w ON p.work=w.id
      WHERE p.eligible=1 AND p.applied=0
        AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=p.work AND h.tag=p.tag)
        AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=p.work AND t.verify=1)
        AND p.tag NOT IN(SELECT tag FROM df_limited) AND """+" "+Device231.SAFE;
  List<Map<String,Object>> proposals(int offset){
    var items=db.rows("""
      SELECT p.work,w.text,p.tag,p.score,
        (SELECT count(*) FROM df_used u JOIN ai_feedback f ON u.feedback=f.id WHERE u.target=p.work AND f.tag=p.tag) AS basis
      """+PROPOSALS+" ORDER BY p.stamp DESC,p.work,p.tag LIMIT 40 OFFSET ?",offset);
    for(var r:items)r.put("name",ai.shared.getString("show."+r.get("tag"),(String)r.get("tag")));
    return items;
  }
  String control(MethodCall call,String key,String mode){
    if(LibraryLock.blocked(ai.context))return "媒体库已锁定";
    var rows=db.rows(LAST);
    if(key.equals("undo"))return rows.isEmpty()?"还没有可撤销的整理":undo((long)rows.get(0).get("batch"));
    if(key.equals("pause")){
      db.write("UPDATE df_study SET state='暂停',owner='' WHERE state='运行'");
      return "已暂停，保留进度";
    }
    if(!new AiReview(ai).learning())return "请先开启从标注学习";
    String scope=key.equals("resume")&&!rows.isEmpty()?(String)rows.get(0).get("mode"):mode;
    if(!ai.shared.getBoolean("personal",true)&&!"learn".equals(scope))return "请先启用本机预测";
    if(key.equals("resume")){
      if(rows.isEmpty())return "没有待处理的整理";
      if((long)rows.get(0).get("phase")==0&&db.value("SELECT n FROM df_lesson_rev")!=(long)rows.get(0).get("revision")){
        db.write("UPDATE df_study SET state='待确认',reason='标注有变化，请重新选择范围' WHERE phase=0");
        return "标注已变化，请重新核对范围";
      }
      db.write("UPDATE df_study SET state='运行',reason='' WHERE state IN ('暂停','失败')");
    }
    else if(key.equals("begin")){
      if(!Set.of("learn","unmarked","marked","all").contains(mode))return "请选择整理范围";
      if(!rows.isEmpty()&&Set.of("运行","暂停","失败").contains(rows.get(0).get("state")))return "已有整理队列，请查看或继续";
      Number seen=call.argument("version");
      boolean started=db.db.runInTransaction(()->{
        if(seen!=null&&seen.longValue()!=db.value("SELECT n FROM df_lesson_rev"))return false;
        db.write("DELETE FROM df_entry");
        db.write("DELETE FROM df_study_hit");
        db.write("DELETE FROM df_prior WHERE batch IN(SELECT batch FROM df_study)");
        db.write("DELETE FROM df_roll");
        db.write("DELETE FROM df_study");
        db.write("""
          INSERT INTO df_study(batch,mode,legacy,hold,last,state,revision)
          SELECT ?,?,?,?,coalesce(max(id),0),'运行',(SELECT n FROM df_lesson_rev) FROM resources
          """,now(),mode,Boolean.TRUE.equals(call.argument("legacy"))?1:0,Boolean.TRUE.equals(call.argument("hold"))?1:0);
        return true;
      });
      if(!started)return "标注已变化，请重新核对";
    }else return "未知操作";
    Training23.schedule(ai.context,0);
    return "已安排本机整理，不会调用云服务";
  }
  boolean alive(long batch){
    return db.value(ACTIVE+" AND batch=?",batch)>0&&!LibraryLock.blocked(ai.context)&&new AiReview(ai).learning();
  }
  private void scan(Map<String,Object> s,AiFrames.Guard guard)throws IOException{
    long batch=(long)s.get("batch"),last=(long)s.get("last");
    var votes=new LinkedHashMap<Long,List<Map<String,Object>>>();
    var skipped=new LinkedHashMap<String,Integer>();
    for(var row:db.rows(PEOPLE,Encoder231.MODEL,last)){
      String why=reason(row);
      if(why.isEmpty()||why.equals("旧版用途不明")&&yes(s,"legacy")||why.equals("独立验证")&&yes(s,"hold")){
        votes.computeIfAbsent((Long)row.get("work"),k->new ArrayList<>()).add(Map.of(
            "tag",row.get("tag"),"vote",row.get("vote"),"id",Objects.requireNonNullElse(row.get("id"),0L),
            "media",row.get("media"),"held",row.get("held"),"learn",row.get("learn"),"edits",row.get("edits"),"answer",row.get("answer")));
      }else skipped.merge(why,1,Integer::sum);
    }
    String seeds=json.writeValueAsString(votes),notes=json.writeValueAsString(skipped);
    guard.check();
    db.db.runInTransaction(()->{
      if(!alive(batch))return;
      if(db.value("SELECT n FROM df_lesson_rev")!=(long)s.get("revision")){
        db.write("UPDATE df_study SET state='失败',reason='确认后标注已变化，请重新核对' WHERE batch=?",batch);return;
      }
      db.write("""
          INSERT OR IGNORE INTO df_roll(work,media,teacher,held,labels)
          SELECT CAST(key AS INTEGER),json_extract(value,'$[0].media'),1,json_extract(value,'$[0].held'),value
          FROM json_each(?)""",seeds);
      if(!"learn".equals(s.get("mode"))){
        String filter=switch((String)s.get("mode")){
          case "marked" -> " AND EXISTS(SELECT 1 FROM ai_hit h WHERE work=w.id AND "+AiIndex.ACTIVE+")";
          case "unmarked" -> " AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE work=w.id AND "+AiIndex.ACTIVE+")";
          default -> "";
        };
        db.write("""
            INSERT INTO df_roll(work,media,target)
            SELECT w.id,coalesce(m.revision,0),1 FROM library_works w LEFT JOIN df_media m ON m.work=w.id
            WHERE w.id<=? AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=w.id AND t.verify=1)
              AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback f ON f.id=a.feedback WHERE f.work=w.id)
              AND """+" "+Device231.SAFE+filter+" ON CONFLICT(work) DO UPDATE SET target=1",last);
      }
      db.write("UPDATE df_study SET phase=1,notes=? WHERE batch=?",notes,batch);
    });
  }
  boolean unchanged(long id,long rev){
    return db.value("SELECT 1 FROM library_works w LEFT JOIN df_media m ON m.work=w.id WHERE w.id=? AND coalesce(m.revision,0)=? AND "+Device231.SAFE,id,rev)>0;
  }
  void prepare(long batch,boolean teacher,Training23 t,AiFrames.Guard guard,Device231 device)throws IOException{
    String find=teacher?"teacher=1 AND ready=0":"target=1 AND projected=0 AND ready=0";
    var page=db.rows("SELECT work,media,reason FROM df_roll WHERE "+find+" ORDER BY work LIMIT 1");
    if(page.isEmpty()){
      db.write("UPDATE df_study SET phase=phase+1 WHERE batch=? AND state='运行'",batch);return;
    }
    var row=page.get(0);
    long id=(long)row.get("work");
    String why=unchanged(id,(long)row.get("media"))?t.rebuild(id,guard,device):"原件已变或受保护";
    guard.check();
    db.write("UPDATE df_roll SET ready=1,reason=? WHERE work=? AND EXISTS("+ACTIVE+" AND batch=?)",why,id,batch);
  }
  void enroll(long batch,Local23 model)throws IOException{
    var items=db.rows("SELECT * FROM df_roll WHERE teacher=1 AND enrolled=0 ORDER BY work LIMIT 24");
    if(items.isEmpty()){db.write("UPDATE df_study SET phase=3 WHERE state='运行' AND batch=?",batch);return;}
    var terms=ai.book().rules;
    var disabled=ai.book().disabled;
    var plan=new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
    for(var item:items)plan.add(json.readTree((String)item.get("labels")));
    db.db.runInTransaction(()->{
      if(!alive(batch))return;
      for(int k=0;k<items.size();k++){
        var item=items.get(k);
        long id=(long)item.get("work"),media=(long)item.get("media");
        boolean held=yes(item,"held");
        var votes=plan.get(k);
        // Compare with the user's selection before consuming any holdout or later edit.
        var frozen=votes.get(0);
        boolean valid=unchanged(id,media)&&db.value("""
            SELECT 1 WHERE coalesce((SELECT n FROM df_edit_rev WHERE work=?1),0)=?2
            AND coalesce((SELECT max(a.feedback) FROM df_answer a JOIN ai_feedback x ON x.id=a.feedback WHERE x.work=?1),0)=?3
            AND (EXISTS(SELECT 1 FROM df_training WHERE work=?1 AND verify=1) OR ?3>0)=?4
            """,id,frozen.path("edits").asLong(),frozen.path("answer").asLong(),held?1:0)==1;
        for(var vote:votes){
          if(disabled.contains(vote.get("tag").asText())||db.value("SELECT max(id) FROM ai_feedback WHERE work=? AND tag=?",id,vote.get("tag").asText())!=vote.get("id").asLong()){
            valid=false;break;
          }
        }
        if(!valid){
          db.write("UPDATE df_roll SET enrolled=1,reason='标注或原件已更新，保留新决定' WHERE work=?",id);continue;
        }
        if(held){
          db.write("DELETE FROM df_answer WHERE feedback IN(SELECT id FROM ai_feedback WHERE work=?)",id);
          db.write("DELETE FROM df_blind WHERE work=?",id);
          db.write("UPDATE df_training SET verify=0 WHERE work=?",id);
        }
        for(var vote:votes){
          String tag=vote.get("tag").asText();
          int sign=vote.get("vote").asInt();
          if(!terms.has(tag))db.write("INSERT OR IGNORE INTO df_private VALUES(?,1)",tag);
          if(db.value("SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual=?",id,tag,sign)==0)db.manual(List.of(id),tag,sign);
          if(vote.get("learn").asInt()==1)continue;
          db.write("""
              INSERT INTO ai_feedback(work,tag,scene,vote,prev,learn)
              SELECT id,?,kind,?,?,1 FROM library_works WHERE id=?""",tag,sign,sign,id);
          long feedback=db.value("SELECT last_insert_rowid()");
          db.write("INSERT INTO df_intent VALUES(?,'sample','历史转入',?)",feedback,media);
          db.write("INSERT INTO df_entry VALUES(?,?)",feedback,batch);
          db.write("INSERT INTO df_edits VALUES(?,?,?)",feedback,batch,now());
        }
        if(!item.get("reason").equals(""))db.write("INSERT OR REPLACE INTO df_need VALUES(?,?)",id,item.get("reason"));
        // A held teacher may already have learn=1. There is no new feedback id in
        // that case. Restore its split only if no subsequent edit superseded it.
        db.write("""
            UPDATE df_roll SET enrolled=1,convertedRev=CASE WHEN held=1 THEN
              coalesce((SELECT n FROM df_edit_rev WHERE work=df_roll.work),0) END WHERE work=?
            """,id);
      }
      model.reviewApplied();
    });
  }
  void check(long batch,Local23 model)throws IOException{
    long revision=model.revision();
    model.load(revision);
    var teachers=new HashSet<Long>();var words=new HashSet<String>();
    for(var v:model.examples)if(v.sample().body!=null&&v.sample().usable()){
      teachers.add(v.work());words.add(v.tag());
    }
    long passed=0;
    for(String tag:words)if((boolean)model.validation(tag,Encoder231.MODEL).get("pass"))passed++;
    var count=db.value("SELECT count(*) FROM df_roll WHERE teacher=1 AND reason='' AND work IN(SELECT value FROM json_each(?))",teachers.toString());
    db.write("UPDATE df_study SET loaded=?,valid=?,phase=4,revision=? WHERE state='运行' AND batch=? AND (SELECT n FROM df_revision)=?",count,passed,revision,batch,revision);
  }
  Set<String> labels(long id){
    var out=new LinkedHashSet<String>();
    for(var r:db.rows("SELECT DISTINCT tag FROM ai_hit h WHERE work=? AND "+AiIndex.ACTIVE,id))out.add((String)r.get("tag"));
    return out;
  }
  private void project(long batch,Local23 model,Device231 device,AiFrames.Guard guard)throws IOException{
    var page=db.rows("""
        SELECT r.work,r.reason,r.media,p.stamp,p.features,p.partial FROM df_roll r
        LEFT JOIN df_profile p ON p.work=r.work WHERE r.target=1 AND r.projected=0 ORDER BY r.work LIMIT 1""");
    if(page.isEmpty()){
      db.write("UPDATE df_study SET phase=6 WHERE batch=? AND state='运行'",batch);return;
    }
    var r=page.get(0);
    long id=(long)r.get("work");
    if(!r.get("reason").equals("")||r.get("features")==null||yes(r,"partial")){
      db.write("UPDATE df_roll SET projected=1,reason=CASE WHEN reason='' THEN '缺少可复用的完整特征' ELSE reason END WHERE work=? AND EXISTS("+ACTIVE+" AND batch=?)",id,batch);
      return;
    }
    var v=json.readTree((String)r.get("features"));
    var result=model.evaluate(id,v,false,false);
    var book=ai.book();
    guard.check();
    db.db.runInTransaction(()->{
      if(!alive(batch)||model.revision()!=result.revision())return;
      if(!unchanged(id,(long)r.get("media"))||db.value("SELECT 1 FROM df_profile WHERE work=? AND stamp=? AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=? AND verify=1)",id,r.get("stamp"),id)==0){
        db.write("UPDATE df_roll SET projected=1,reason='原件或用途已更新' WHERE work=?",id);return;
      }
      var before=labels(id);
      if(v.path("pipeline").asText().equals(GarmentVision.PIPELINE)){
        for(String tag:device.facts(id,v,book,true))
          db.write("INSERT OR IGNORE INTO df_study_hit SELECT work,tag,frame FROM ai_hit WHERE work=? AND tag=? AND manual=0 AND (frame LIKE 'local:%' OR frame LIKE 'seq:local:%')",id,tag);
      }
      model.persist(id,result,"本机整理",batch);
      var delta=labels(id);delta.removeAll(before);
      long suggestions=db.value("SELECT count(*) FROM df_prediction WHERE work=? AND eligible=1 AND applied=0",id);
      db.write("UPDATE df_roll SET projected=1,added=?,suggested=?,stamp=?,delta=? WHERE work=?",delta.size(),suggestions,now(),json.valueToTree(delta).toString(),id);
    });
  }
  private void finish(long batch){
    // ai_hit drives the group and search queries directly. Check the committed deltas, including
    // changes made by the user while this course was running.
    db.db.runInTransaction(()->{
      if(!alive(batch))return;
      db.write("""
          WITH kept AS MATERIALIZED (
            SELECT r.work,json_group_array(j.value) words FROM df_roll r,json_each(r.delta) j
            WHERE r.added>0 AND EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=r.work AND h.tag=j.value AND
          """+AiIndex.ACTIVE+"""
            ) GROUP BY r.work)
          UPDATE df_roll SET (added,delta)=(SELECT coalesce(json_array_length(words),0),coalesce(words,'[]')
            FROM (SELECT 1) LEFT JOIN kept k ON k.work=df_roll.work) WHERE added>0
          """);
      db.write("UPDATE df_study SET phase=7,state=CASE WHEN EXISTS(SELECT 1 FROM df_roll WHERE reason<>'') THEN '部分完成' ELSE '完成' END,ended=?,owner='' WHERE batch=?",now(),batch);
    });
  }
  void step(Training23 t,AiFrames.Guard guard,Device231 device)throws IOException{
    var rows=db.rows(LAST);
    if(rows.isEmpty())return;
    var s=rows.get(0);
    long batch=(Long)s.get("batch"),start=SystemClock.elapsedRealtime();
    if(!alive(batch))return;
    guard.check();
    db.write("UPDATE df_study SET owner=?,beat=? WHERE batch=? AND state='运行'",Run240.PROCESS,now(),batch);
    switch(((Long)s.get("phase")).intValue()){
      case 0 -> scan(s,guard);
      case 1 -> prepare(batch,true,t,guard,device);
      case 2 -> enroll(batch,t.model);
      case 3 -> check(batch,t.model);
      case 4 -> prepare(batch,false,t,guard,device);
      case 5 -> project(batch,t.model,device,guard);
      case 6 -> finish(batch);
    }
    db.write("UPDATE df_study SET activeMs=activeMs+?,beat=? WHERE batch=?",SystemClock.elapsedRealtime()-start,now(),batch);
  }
  private String undo(long batch){
    db.db.runInTransaction(()->{
      db.write("UPDATE df_study SET state='已撤销',owner='',ended=? WHERE batch=?",now(),batch);
      db.write("DELETE FROM ai_hit WHERE (work,tag,frame) IN (SELECT work,tag,frame FROM df_study_hit) AND manual=0");
      db.write("""
          INSERT INTO df_training(work,verify,done)
          SELECT r.work,1,1 FROM df_roll r LEFT JOIN df_edit_rev e ON e.work=r.work
          WHERE r.convertedRev=coalesce(e.n,0) AND r.media=coalesce((SELECT revision FROM df_media WHERE work=r.work),0)
          ON CONFLICT(work) DO UPDATE SET verify=1
          """);
      db.write("DELETE FROM ai_feedback WHERE id IN(SELECT feedback FROM df_entry WHERE batch=?)",batch);
      db.write("DELETE FROM df_need WHERE NOT EXISTS("+Training23.WANTED+")");
      var model=new Local23(ai);
      model.undoBatch(batch);
      model.reviewApplied();
      db.write("DELETE FROM df_roll");
    });
    return "已撤销本次转入和整理，保留人工标签。请用新的独立样本重新验证";
  }
}
