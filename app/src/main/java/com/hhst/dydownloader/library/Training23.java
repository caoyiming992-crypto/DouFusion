package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import static com.hhst.dydownloader.library.Vision.json;

/** No provider or network requirement. Shares AnalysisJob's single background worker. */
public final class Training23 {
  public static final String ENCODER=Encoder231.MODEL;
  static final String NEEDED=Study241.ACTIVE+" UNION ALL SELECT 1 FROM df_box WHERE state='等待' UNION ALL SELECT 1 FROM df_history WHERE state='运行' UNION ALL SELECT 1 FROM df_need WHERE reason='' LIMIT 1";
  static final String PENDING="SELECT 1 FROM df_focus WHERE NOT EXISTS(SELECT 1 FROM df_history WHERE state='暂停') LIMIT 1";
  final AiLibrary ai;
  final AiIndex db;
  final Local23 model;
  static final int JOB=210047;
  Training23(AiLibrary ai){this.ai=ai;db=ai.index;model=new Local23(ai);}
  static final String LAST="SELECT * FROM df_history ORDER BY batch DESC LIMIT 1";
  Map<String,Object> status(){
    var list=db.rows(LAST);
    var m=list.isEmpty()?new HashMap<String,Object>():list.get(0);
    m.put("automatic",ai.shared.getBoolean("reclass",false));
    m.put("held",db.value("SELECT count(*) FROM df_training WHERE verify=1"));
    m.put("remaining",db.value("SELECT count(*) FROM df_training WHERE done=0"));
    m.put("profiles",db.value("SELECT count(*) FROM df_profile"));
    return m;
  }
  static void schedule(Context c,long delay){
    AnalysisJob.learning(c,delay);
  }
  void start(boolean explicit){
    if(!explicit&&(!ai.shared.getBoolean("reclass",false)||db.value("SELECT 1 FROM df_focus LIMIT 1")==0))return;
    prepare(explicit);
    schedule(ai.context,explicit?0:4500);
  }
  void prepare(boolean explicit){
    db.db.runInTransaction(()->{
      var last=db.rows(LAST);
      if(!last.isEmpty()&&Set.of("运行","暂停").contains(last.get(0).get("state"))){
        if(explicit&&(long)last.get(0).get("delta")==1L){
          // An explicit rebuild may include missing originals. Keep the same batch and its undo log.
          db.write("UPDATE df_history SET delta=0,cursor=0");
          db.write("DELETE FROM df_dirty");
        }else if((long)last.get(0).get("rev")!=model.revision())dirtyBefore(last.get(0));
        db.write("UPDATE df_history SET rev=?,last=coalesce((SELECT max(id) FROM resources),0),state=? WHERE batch=?",model.revision(),
          explicit?"运行":last.get(0).get("state"),last.get(0).get("batch"));
      }else{
        db.write("DELETE FROM df_prior WHERE batch NOT IN(SELECT batch FROM df_study)");
        db.write("DELETE FROM df_history");
        db.write("DELETE FROM df_dirty");
        db.write("DELETE FROM df_mask");
        db.write("INSERT INTO df_history(batch,rev,delta,last,state) SELECT ?,?,?,coalesce(max(id),0),'运行' FROM resources",System.currentTimeMillis(),model.revision(),explicit?0:1);
      }
    });
  }
  private void dirtyBefore(Map<String,Object> row){
    if((long)row.get("delta")==1)return;
    db.write("INSERT OR IGNORE INTO df_dirty SELECT id FROM library_works WHERE id<=?",row.get("cursor"));
  }
  void control(boolean run){
    db.write("UPDATE df_history SET state=? WHERE state IN ('运行','暂停')",run?"运行":"暂停");
    if(run)schedule(ai.context,0);else if(db.value(NEEDED)==0)ai.context.getSystemService(JobScheduler.class).cancel(JOB);
  }
  String enroll(List<Long> ids,boolean verify){
    if(verify&&!ai.shared.getBoolean("learn",false))return "请先开启从标注学习，再加入独立验证";
    return db.db.runInTransaction(()->{
      int skipped=0;
      // An explicit conversion, not "add to practice", changes the purpose of an existing holdout.
      for(long id:new LinkedHashSet<>(ids)){
        if(verify&&db.value("SELECT 1 FROM ai_feedback WHERE work=?1 AND learn=1 UNION ALL SELECT 1 FROM df_box WHERE work=?1 LIMIT 1",id)!=0){skipped++;continue;}
        db.write("""
          INSERT INTO df_training(work,verify) SELECT id,? FROM library_works WHERE id=?
          ON CONFLICT(work) DO UPDATE SET verify=max(verify,excluded.verify),done=0
          """,verify?1:0,id);
      }
      if(verify&&skipped<ids.size())model.reviewApplied();
      return skipped==0?"已加入":"已加入 "+(ids.size()-skipped)+" 件，跳过 "+skipped+" 件已学习作品，不能用于独立验证";

    });
  }
  String convert(List<Long> selected)throws IOException{
    if(!ai.shared.getBoolean("learn",false))return "请先开启从标注学习";
    var study=new Study241(ai);
    var terms=ai.book().rules;
    var filter=new HashSet<>(selected);
    // Use the import policy here too. A holdout can mix trainable labels
    // with deliberately local-only or cleared annotations on the same work.
    long rev=db.value("SELECT n FROM df_lesson_rev");
    var grouped=new HashMap<Long,List<Map<String,Object>>>();
    for(var row:db.rows(Study241.PEOPLE,ENCODER,filter.isEmpty()?Long.MAX_VALUE:Collections.max(filter))){
      long work=(long)row.get("work");
      if(!Study241.yes(row,"held")||!filter.isEmpty()&&!filter.contains(work))continue;
      var allowed=grouped.computeIfAbsent(work,k->new ArrayList<>());
      if(row.get("id")!=null&&study.reason(row).equals("独立验证"))allowed.add(row);
    }
    return db.db.runInTransaction(()->{
      if(LibraryLock.blocked(ai.context))return "媒体库已锁定";
      if(db.value("SELECT n FROM df_lesson_rev")!=rev)return "标注已变化，请重新核对";
      int changed=0,used=0,waiting=0,kept=0;
      for(var held:db.rows("SELECT work FROM df_training WHERE verify=1")){
        long id=(long)held.get("work");
        if(!filter.isEmpty()&&!filter.contains(id))continue;
        var votes=grouped.get(id);
        if(votes!=null&&votes.isEmpty()){kept++;continue;}
        db.write("DELETE FROM df_answer WHERE feedback IN(SELECT id FROM ai_feedback WHERE work=?)",id);
        db.write("DELETE FROM df_blind WHERE work=?",id);
        db.write("UPDATE df_training SET verify=0 WHERE work=?",id);
        changed++;
        if(votes==null)continue; // An unanswered practice item only changes its split.
        for(var vote:votes){
          if(!terms.has((String)vote.get("tag")))db.write("INSERT OR IGNORE INTO df_private VALUES(?,1)",vote.get("tag"));
          db.write("UPDATE ai_feedback SET learn=1 WHERE id=? AND learn=0",vote.get("id"));
          db.write("UPDATE df_intent SET purpose='sample' WHERE feedback=?",vote.get("id"));
        }
        if(!Study241.yes(votes.get(0),"ready")){
          db.write("INSERT OR REPLACE INTO df_need(work) VALUES(?)",id);waiting+=votes.size();
        }else used+=votes.size();
      }
      if(changed>0)model.reviewApplied();
      return "已改为学习 "+changed+" 件，已收录 "+used+" 项，待提取 "+waiting+" 项。保留原标注和练习进度"
          +(kept==0?"":"。另 "+kept+" 件没有可转入的标注，保留原用途");
    });
  }
  Map<String,Object> page(long work,AiFrames.Guard guard)throws IOException{
    var m=status();
    // The pending list stays small. Include a completed work only when the
    // user explicitly steps back to it; that must not re-open the task.
    var page=db.rows("SELECT work,verify FROM df_training WHERE done=0 OR work=? ORDER BY seq",work);
    m.put("queue",page);
    if(page.isEmpty())return m;
    if(work==0){
      long last=ai.shared.getLong("trainLast",0);
      work=page.stream().anyMatch(r->(long)r.get("work")==last)?last:(long)page.get(0).get("work");
    }
    ai.shared.edit().putLong("trainLast",work).apply();
    if(db.value("SELECT count(*) FROM df_training WHERE work=?",work)==0)return m;
    long id=work;
    m.put("work",work);
    m.put("previous",db.value("SELECT work FROM df_training WHERE seq<(SELECT seq FROM df_training WHERE work=?) ORDER BY seq DESC LIMIT 1",work));
    m.put("video",db.value("SELECT count(*) FROM library_works WHERE id=? AND kind='video'",work)>0);
    // The editor reads the scoped catalog itself. Do not send a second,
    // unfiltered copy of the dictionary or manual votes with each frame.
    try{
      guard.check();
      String why=extract(work,guard);
      m.put("source",why);
      if(!why.isEmpty())return m;
      var f=db.rows("SELECT stamp,features FROM df_profile WHERE work=?",work).get(0);
      var v=json.readTree((String)f.get("features"));
      m.put("positions",json.convertValue(v.path("positions"),List.class));
      boolean exam=db.value("SELECT 1 FROM df_training WHERE work=? AND verify=1",id)==1;
      Map<String,Double> misses=exam?new TreeMap<>():null;
      var result=model.evaluate(id,new VisualIndex.Sample(v),model.identity(id).get(0),model.revision(),misses);
      // Freeze before revealing any validation answer. No automatic tags are applied here.
      db.db.runInTransaction(()->{
        if(model.revision()!=result.revision()||db.value("SELECT stamp FROM df_profile WHERE work=?",id)!=(long)f.get("stamp"))return;
        if(exam&&db.value("SELECT 1 FROM df_profile p JOIN library_works w ON w.id=p.work WHERE p.work=? AND p.partial=0 AND "+Device231.SAFE,id)==1){
          // A real comparison below the candidate floor is an abstention. Keep its raw
          // cosine before the answer, including false negatives. Never infer one from missing data.
          for(var pair:misses.entrySet())db.write("""
            INSERT OR IGNORE INTO df_blind SELECT ?,?,?,?,?,?,?,?
            WHERE NOT EXISTS(SELECT 1 FROM df_prediction WHERE work=? AND tag=?)
              AND NOT EXISTS(SELECT 1 FROM ai_feedback WHERE work=? AND vote<>0)
            """,id,pair.getKey(),f.get("stamp"),ENCODER,model.policy(pair.getKey()),model.threshold(pair.getKey()),
              pair.getValue(),result.revision(),id,pair.getKey(),id);
        }
        for(var s:result.scores())db.write("INSERT OR IGNORE INTO df_prediction VALUES(?,?,?,?,?,?,?,0,?)",id,s.get("tag"),System.currentTimeMillis(),"local/"+result.revision(),s.get("score"),s.get("threshold"),(boolean)s.get("eligible")?1:0,json.valueToTree(s).toString());
      });
    }catch(IOException|IllegalArgumentException e){m.put("source","原件不可读或已暂停 · 可手动标记，暂不计入验证");}
    return m;
  }
  String extract(long id,AiFrames.Guard guard)throws IOException{
    try(var driver=new Device231(ai)){return extract(id,guard,driver);}
  }
  String extract(long id,AiFrames.Guard guard,Device231 driver)throws IOException{
    var ready=db.rows("""
        SELECT (json_extract(features,'$.pipeline')=? OR NOT EXISTS(
                   SELECT 1 FROM df_box WHERE state='完成' AND model=?)) current
        FROM df_profile WHERE work=? AND partial=0 AND json_extract(features,'$.encoder')=?
          AND json_extract(features,'$.precision')=?""",GarmentVision.PIPELINE,Boxes241.MODEL,id,Encoder231.MODEL,ai.precision());
    if(!ready.isEmpty()&&Long.valueOf(1).equals(ready.get(0).get("current")))return "";
    Device231.beforeStep(guard);
    return driver.encode(id,guard,!ready.isEmpty());
  }
  // Bring new examples and compatible old manual decisions online before revisiting the library.
  // An unavailable original waits for explicit relinking; a missing track never becomes a vote.
  // Declined or undone feedback and validation-only examples must never wake extraction.
  static final String WANTED="""
        SELECT 1 FROM ai_feedback f JOIN library_works w ON w.id=f.work
        WHERE f.work=df_need.work AND f.learn=1 AND f.vote<>0 AND f.tag NOT IN(SELECT tag FROM df_limited)
        AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
        AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=w.id AND verify=1) AND """+" "+Device231.SAFE+
        " UNION ALL SELECT 1 FROM df_box b JOIN library_works w ON w.id=b.work WHERE b.work=df_need.work AND b.state='完成' AND "+Device231.SAFE;
  static void available(Context c,long id){
    var db=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(c));
    if(db.value("SELECT 1 FROM df_need WHERE work=? AND reason<>''",id)==0)return;
    db.write("UPDATE df_need SET reason='' WHERE work=?",id);
    if(AiLibrary.prefs(c).getBoolean("learn",false))schedule(c,0);
  }
  String rebuild(long id,AiFrames.Guard guard,Device231 driver)throws IOException{
    guard.check();
    try{return extract(id,guard,driver);}
    catch(AiLibrary.Halt h){
      if("已暂停".equals(h.getMessage()))throw h;
      return h.getMessage();
    }catch(IOException|SecurityException e){
      guard.check();
      return "原件不可用或解码失败 · "+e.getClass().getSimpleName();
    }
  }
  private boolean seed(AiFrames.Guard guard,Device231 driver)throws IOException{
    long id=db.value("SELECT work FROM df_need WHERE reason='' ORDER BY work LIMIT 1");
    if(id==0)return false;
    String reason=db.value("SELECT 1 FROM df_need WHERE work=? AND EXISTS("+WANTED+")",id)==0?"":rebuild(id,guard,driver);
    guard.check();
    if(reason.isEmpty())db.write("DELETE FROM df_need WHERE work=?",id);
    else db.write("UPDATE df_need SET reason=? WHERE work=?",reason,id);
    return true;
  }
  private Map<Long,Set<String>> applied(String ids){
    var tags=new HashMap<Long,Set<String>>();
    for(var r:db.rows("SELECT work,tag FROM ai_hit WHERE frame='work:personal' AND work IN (SELECT value FROM json_each(?))",ids))
      tags.computeIfAbsent((long)r.get("work"),k->new HashSet<>()).add((String)r.get("tag"));
    return tags;
  }
  // Materialize eight root IDs first. A join starting at all child resources
  // would otherwise sort the rest of the library for each cursor step.
  private static final String NEXT="SELECT r.id FROM resources r CROSS JOIN library_works w ON w.id=r.id WHERE r.id>? AND r.id<=? ORDER BY r.id LIMIT 8";
  private static final String REVISIT="SELECT work AS id FROM df_dirty ORDER BY work LIMIT 8";
  private List<Map<String,Object>> page(String query,Object... values){
    return db.rows("WITH ids AS MATERIALIZED ("+query+") SELECT i.id,w.accountKey,w.sourceKey,p.stamp,e.model,e.body,e.preset,"
        +"CASE WHEN e.body IS NULL THEN p.features END features,"
        +"w.id IS NULL OR NOT ("+Device231.SAFE+") OR EXISTS(SELECT 1 FROM df_training t WHERE t.work=i.id AND t.verify=1) held "
        +"FROM ids i LEFT JOIN library_works w ON w.id=i.id LEFT JOIN df_profile p ON p.work=i.id AND p.partial=0 "
        +"LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp ORDER BY i.id",values);
  }
  record Update(long id,long stamp,Local23.Result result,VisualIndex.Sample backfill,String error){}
  private Update score(Map<String,Object> row,String precision,long revision)throws IOException{
    long id=(long)row.get("id");
    if((long)row.get("held")!=0)return new Update(id,0,null,null,"");
    if(row.get("stamp")==null)return null;
    var v=VisualIndex.Sample.from(row);
    if(v.body==null||!ENCODER.equals(v.model)||!precision.equals(v.preset))return null;
    return new Update(id,(long)row.get("stamp"),model.evaluate(id,v,row,revision),row.get("body")==null?v:null,"");
  }
  // Select only neighbours of changed examples plus the old result set (including withdrawals).
  // No decoder is touched here. Each edit rewinds its word, never the entire course.
  private boolean candidates(long batch,long last,long rev,AiFrames.Guard guard)throws IOException{
    var todo=db.rows("SELECT tag,cursor FROM df_focus WHERE cursor=(SELECT min(cursor) FROM df_focus) LIMIT 16");
    if(todo.isEmpty())return false;
    long cursor=(long)todo.get(0).get("cursor");
    var tags=new LinkedHashSet<String>();
    for(var row:todo)tags.add((String)row.get("tag"));
    String words=json.valueToTree(tags).toString();
    model.load(rev);
    var seeds=new LinkedHashSet<VisualIndex.Sample>();
    for(var v:model.examples)if(tags.contains(v.tag())&&v.sample().body!=null)seeds.add(v.sample());
    var hits=new ArrayList<Long>();
    var scan=seeds.isEmpty()?List.<Map<String,Object>>of():db.rows("SELECT "+VisualIndex.FIELDS+
        " FROM df_profile p CROSS JOIN library_works w ON w.id=p.work LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp "+
        "WHERE p.work>? AND p.work<=? AND p.partial=0 AND "+Device231.SAFE+" ORDER BY p.work LIMIT 128",cursor,last);
    boolean cropped=model.regions.affects(tags);
    for(int index=0;index<scan.size();index++){
      guard.check();
      if(cropped&&index%RegionVotes241.WINDOW==0)model.regions.prepare(scan,index,"work");
      var row=scan.get(index);
      var v=VisualIndex.Sample.from(row);
      if(cropped){
        long target=(long)row.get("work");boolean found=false;
        for(var teacher:model.examples)if(tags.contains(teacher.tag())){
          var box=model.regions.compare(target,(long)row.get("stamp"),teacher,v.cosine(teacher.sample()));
          if(box!=null&&box.raw()>=.63){found=true;break;}
        }
        if(found){hits.add(target);continue;}
      }
      for(var teacher:seeds)if(v.cosine(teacher)>=.63){
        hits.add((long)row.get("work"));break;
      }
    }
    guard.check();
    db.db.runInTransaction(()->{
      if(model.revision()!=rev||db.value("SELECT 1 FROM df_history WHERE batch=? AND rev=? AND state='运行' AND delta=1",batch,rev)==0)return;
      if(cursor==0){
        db.write("INSERT OR IGNORE INTO df_mask SELECT value FROM json_each(?)",words);
        db.write("INSERT OR IGNORE INTO df_dirty SELECT work FROM df_prediction WHERE tag IN (SELECT value FROM json_each(?)) AND work<=?",words,last);
      }
      if(!hits.isEmpty())db.write("INSERT OR IGNORE INTO df_dirty SELECT id FROM resources WHERE id IN (SELECT value FROM json_each(?))",hits.toString());
      if(scan.size()<128)db.write("DELETE FROM df_focus WHERE cursor=? AND tag IN(SELECT value FROM json_each(?))",cursor,words);
      else db.write("UPDATE df_focus SET cursor=? WHERE cursor=? AND tag IN(SELECT value FROM json_each(?))",scan.get(scan.size()-1).get("work"),cursor,words);
    });
    return true;
  }
  private void commit(List<Update> updates,long batch,long rev,long cursor,boolean repair,boolean delta,long conditions){
    db.db.runInTransaction(()->{
      if(model.revision()!=rev||db.value("SELECT n FROM df_conditions")!=conditions||LibraryLock.blocked(ai.context)
          ||db.value("SELECT 1 FROM df_history WHERE state='运行' AND batch=? AND rev=? AND cursor=?",batch,rev,cursor)==0)return;
      Set<String> affected=new HashSet<>();
      if(delta)for(var row:db.rows("SELECT tag FROM df_mask"))affected.add((String)row.get("tag"));
      int added=0,removed=0,same=0,skipped=0;
      String reason="";
      String ids=updates.stream().map(Update::id).toList().toString();
      var stamps=new HashMap<Long,Long>();
      var predicted=new HashSet<Long>();
      for(var r:db.rows("""
          SELECT p.work,p.stamp,EXISTS(SELECT 1 FROM df_prediction d WHERE d.work=p.work) predicted
          FROM df_profile p WHERE p.work IN(SELECT value FROM json_each(?)) AND p.partial=0
          AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=p.work AND t.verify=1)
          """,ids)){
        long id=(long)r.get("work");
        stamps.put(id,(long)r.get("stamp"));
        if((long)r.get("predicted")==1)predicted.add(id);
      }
      var before=applied(ids);
      var ready=new LinkedHashMap<Long,Local23.Result>();
      for(var update:updates){
        long id=update.id;
        if(!update.error.isEmpty())reason=update.error;
        if(update.result==null||!Objects.equals(stamps.get(id),update.stamp)){
          skipped++;
        }else{
          var v=update.backfill;
          if(v!=null)db.write("INSERT OR IGNORE INTO df_vector VALUES(?,?,?,?,?)",id,v.model,v.body,update.stamp,v.preset);
          if(before.containsKey(id)||!update.result.scores().isEmpty()||predicted.contains(id))ready.put(id,update.result);
          else same++;
        }
      }
      if(repair)db.write("DELETE FROM df_dirty WHERE work IN(SELECT value FROM json_each(?))",ids);
      if(!ready.isEmpty()){
        model.persistPage(ready,"local",batch,affected);
        var after=applied(ids);
        for(long id:ready.keySet()){
          var old=before.getOrDefault(id,Set.of());
          var current=after.getOrDefault(id,Set.of());
          for(String tag:current)if(!old.contains(tag))added++;
          for(String tag:old)if(!current.contains(tag))removed++;
          if(old.equals(current))same++;
        }
      }
      db.write("UPDATE df_history SET cursor=max(cursor,?),checked=checked+?,added=added+?,removed=removed+?,same=same+?,skipped=skipped+?,error=CASE WHEN ?='' THEN error ELSE ? END WHERE batch=?",
          updates.get(updates.size()-1).id,repair&&!delta?0:updates.size(),added,removed,repair&&!delta?0:same,repair&&!delta?0:skipped,reason,reason,batch);
    });
  }
  boolean step(AiFrames.Guard guard)throws IOException{
    try(var driver=new Device231(ai)){return step(guard,driver);}
  }
  boolean step(AiFrames.Guard guard,Device231 driver)throws IOException{
    boolean learn=ai.shared.getBoolean("learn",false);
    if(db.value("SELECT 1 FROM df_regrade LIMIT 1")!=0){
      db.db.runInTransaction(model::reviewApplied);
      return true;
    }
    if(learn&&db.value(Boxes241.TODO)>0&&new Boxes241(ai).step(guard,driver))return true;
    if(learn&&seed(guard,driver))return true;
    if(db.value("SELECT 1 FROM df_adapt LIMIT 1")>0&&Tune241.calibrate(db,guard))return true;
    if(db.value(Trial241.WAITING)>0&&new Trial241(ai).step(guard,driver))return true;
    if(db.value("SELECT 1 FROM df_rejudge LIMIT 1")!=0&&new Rule241(ai).refreshOne())return true;
    if(learn&&db.value(Study241.ACTIVE)>0){
      new Study241(ai).step(this,guard,driver);
      return true;
    }
    var rows=db.rows(LAST);
    if(rows.isEmpty()||!"运行".equals(rows.get(0).get("state"))){
      if(!ai.shared.getBoolean("learn",false)||!ai.shared.getBoolean("reclass",false)||db.value(PENDING)==0)return false;
      prepare(false);
      return true;
    }
    var row=rows.get(0);
    boolean delta=(long)row.get("delta")==1;
    if(delta&&!ai.shared.getBoolean("learn",false))return false;
    Device231.beforeStep(guard);
    long batch=(long)row.get("batch"),rev=(long)row.get("rev");
    if(model.revision()!=rev){
      db.db.runInTransaction(()->{
        dirtyBefore(row);
        db.write("UPDATE df_history SET rev=? WHERE batch=?",model.revision(),batch);
      });
      return true;
    }
    long cursor=(long)row.get("cursor");
    if(delta&&candidates(batch,(long)row.get("last"),rev,guard))return true;
    var next=delta?List.<Map<String,Object>>of():page(NEXT,cursor,row.get("last"));
    // A dense scoring pass uses existing features only. Return idle native
    // sessions before allocating the first vector batch. Active leases stay intact.
    if(!delta&&cursor==0&&next.size()==8&&next.stream().allMatch(item->item.get("stamp")!=null))
      Encoder231.trim();
    boolean repair=next.isEmpty();
    if(repair)next=page(REVISIT);
    if(next.isEmpty()){
      db.db.runInTransaction(()->{
        if(model.revision()!=rev||db.value("SELECT 1 FROM df_history WHERE state='运行' AND batch=? AND rev=? AND cursor=?",batch,rev,cursor)==0)return;
        if(!delta)db.write("DELETE FROM df_focus");
        db.write("DELETE FROM df_mask");
        db.write("UPDATE df_history SET state='完成' WHERE batch=?",batch);
      });
      return false;
    }
    var updates=new ArrayList<Update>(next.size());
    var precision=ai.precision();
    guard.check();
    model.load(rev);
    if(model.regions.any())model.regions.prepare(next,0,"id");
    long conditions=model.beginPage();
    try{
      for(var item:next){
        guard.check();
        var update=score(item,precision,rev);
        if(update==null&&delta)update=new Update((long)item.get("id"),0,null,null,"需按当前模式补提特征");
        if(update==null){
          // Never hold a write transaction during decoding. Commit fresh frames
          // one work at a time, so a pause cannot invalidate an entire page.
          if(!updates.isEmpty())break;
          long id=(long)item.get("id");
          String reason=rebuild(id,guard,driver);
          if(reason.isEmpty())update=score(page("SELECT ? AS id",id).get(0),precision,rev);
          updates.add(update==null?new Update(id,0,null,null,reason):update);
          break;
        }
        updates.add(update);
      }
      guard.check();
    }finally{model.endPage();}
    commit(updates,batch,rev,cursor,repair,delta,conditions);
    return true;
  }
}
