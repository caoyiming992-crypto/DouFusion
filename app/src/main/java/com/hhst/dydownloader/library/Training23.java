package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import static com.hhst.dydownloader.library.Vision.json;

/** No provider or network requirement. Shares AnalysisJob's single background worker. */
final class Training23 {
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
    if(LibraryLock.blocked(c))return;
    var scheduler=c.getSystemService(JobScheduler.class);
    if(scheduler.getPendingJob(JOB)!=null)return;
    int ok=scheduler.schedule(new JobInfo.Builder(JOB,new ComponentName(c,AnalysisJob.class))
      .setPersisted(true).setMinimumLatency(delay).setRequiresBatteryNotLow(true).build());
    if(ok!=JobScheduler.RESULT_SUCCESS)throw new IllegalStateException("本机队列被系统拒绝");
  }
  void start(boolean explicit){
    if(!explicit&&!ai.shared.getBoolean("reclass",false))return;
    prepare(explicit);
    schedule(ai.context,explicit?0:4500);
  }
  void prepare(boolean explicit){
    db.db.runInTransaction(()->{
      var last=db.rows(LAST);
      if(!last.isEmpty()&&Set.of("运行","暂停").contains(last.get(0).get("state"))){
        db.write("UPDATE df_history SET rev=?,cursor=0,checked=0,same=0,added=0,removed=0,skipped=0,last=coalesce((SELECT max(id) FROM resources),0),state=? WHERE batch=?",model.revision(),
          explicit?"运行":last.get(0).get("state"),last.get(0).get("batch"));
      }else{
        db.write("DELETE FROM df_prior");
        db.write("DELETE FROM df_history");
        db.write("INSERT INTO df_history(batch,rev,last,state) SELECT ?,?,coalesce(max(id),0),'运行' FROM resources",System.currentTimeMillis(),model.revision());
      }
    });
  }
  void control(boolean run){
    db.write("UPDATE df_history SET state=? WHERE state IN ('运行','暂停')",run?"运行":"暂停");
    if(run)schedule(ai.context,0);else ai.context.getSystemService(JobScheduler.class).cancel(JOB);
  }
  void enroll(List<Long> ids,boolean verify){
    db.db.runInTransaction(()->{
      for(long id:new LinkedHashSet<>(ids)){
        boolean wasVerify=db.value("SELECT verify FROM df_training WHERE work=?",id)>0;
        db.write("INSERT INTO df_training(work,verify) SELECT id,? FROM library_works WHERE id=? ON CONFLICT(work) DO UPDATE SET verify=excluded.verify,done=0",verify?1:0,id);
        if(wasVerify&&!verify){
          db.write("DELETE FROM df_answer WHERE feedback IN(SELECT id FROM ai_feedback WHERE work=?)",id);
          if(ai.shared.getBoolean("learn",false))db.write("UPDATE ai_feedback SET learn=1 WHERE work=? AND vote<>0 AND tag<>'限制展示' AND id IN(SELECT max(id) FROM ai_feedback WHERE work=? GROUP BY tag) AND NOT EXISTS(SELECT 1 FROM ai_trial WHERE work=? AND split='保留')",id,id,id);
        }
      }
    });
  }
  Map<String,Object> page(long work,AiFrames.Guard guard)throws IOException{
    var m=status();
    var page=db.rows("SELECT work,verify FROM df_training WHERE done=0 ORDER BY seq");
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
    m.put("video",db.value("SELECT count(*) FROM library_works WHERE id=? AND kind='video'",work)>0);
    var words=new LinkedHashSet<String>();
    for(var r:db.rows("SELECT tag FROM df_private UNION SELECT tag FROM ai_feedback WHERE learn=1"))words.add((String)r.get("tag"));
    ai.book().rules.fields().forEachRemaining(e->{if(!Vision.ACCOUNT.contains(e.getKey())&&!Set.of("manual","behavior","adult").contains(e.getValue().path("mode").asText()))words.add(e.getKey());});
    m.put("words",new ArrayList<>(words));
    m.put("votes",db.rows("SELECT tag,manual FROM ai_hit WHERE work=? AND manual<>0",work));
    try{
      guard.check();
      String why=extract(work,guard);
      m.put("source",why);
      if(!why.isEmpty())return m;
      var f=db.rows("SELECT stamp,features FROM df_profile WHERE work=?",work).get(0);
      var v=json.readTree((String)f.get("features"));
      m.put("positions",json.convertValue(v.path("positions"),List.class));
      var result=model.evaluate(work,v,false,false);
      // Freeze before revealing any validation answer. No automatic tags are applied here.
      db.db.runInTransaction(()->{
        if(model.revision()!=result.revision()||db.value("SELECT stamp FROM df_profile WHERE work=?",id)!=(long)f.get("stamp"))return;
        for(var s:result.scores())db.write("INSERT OR IGNORE INTO df_prediction VALUES(?,?,?,?,?,?,?,0,?)",id,s.get("tag"),System.currentTimeMillis(),"local/"+result.revision(),s.get("score"),s.get("threshold"),(boolean)s.get("eligible")?1:0,json.valueToTree(s).toString());
      });
    }catch(IOException|IllegalArgumentException e){m.put("source","原件不可读或已暂停 · 可手动标记，暂不计入验证");}
    return m;
  }
  String extract(long id,AiFrames.Guard guard)throws IOException{
    try(var driver=new Device231(ai)){return extract(id,guard,driver);}
  }
  String extract(long id,AiFrames.Guard guard,Device231 driver)throws IOException{
    if(db.value("SELECT 1 FROM df_profile WHERE work=? AND partial=0 AND json_extract(features,'$.encoder')=? AND json_extract(features,'$.precision')=?",id,Encoder231.MODEL,ai.precision())>0)return "";
    return driver.encode(id,guard);
  }
  Set<String> applied(long id){
    var tags=new HashSet<String>();
    for(var r:db.rows("SELECT tag FROM ai_hit WHERE work=? AND frame='work:personal'",id))tags.add((String)r.get("tag"));
    return tags;
  }
  boolean step(AiFrames.Guard guard)throws IOException{
    try(var driver=new Device231(ai)){return step(guard,driver);}
  }
  boolean step(AiFrames.Guard guard,Device231 driver)throws IOException{
    var rows=db.rows(LAST);
    if(rows.isEmpty()||!"运行".equals(rows.get(0).get("state")))return false;
    Device231.beforeStep(guard);
    var row=rows.get(0);long batch=(long)row.get("batch"),rev=(long)row.get("rev");
    if(model.revision()!=rev){
      db.write("UPDATE df_history SET cursor=0,checked=0,same=0,added=0,removed=0,skipped=0,rev=? WHERE batch=?",model.revision(),batch);return true;
    }
    var next=db.rows("SELECT id FROM library_works WHERE id>? AND id<=? ORDER BY id LIMIT 24",row.get("cursor"),row.get("last"));
    if(next.isEmpty()){db.write("UPDATE df_history SET state='完成' WHERE state='运行' AND batch=? AND rev=? AND cursor=?",batch,rev,row.get("cursor"));return false;}
    for(var w:next){
      guard.check();
      long id=(long)w.get("id");
      String error="";
      try{error=extract(id,guard,driver);}catch(IOException|SecurityException e){guard.check();error="读取受限 · "+e.getClass().getSimpleName();}
      var f=db.rows("SELECT stamp,features FROM df_profile WHERE work=? AND partial=0",id);
      var result=!error.isEmpty()||f.isEmpty()?null:model.evaluate(id,json.readTree((String)f.get(0).get("features")),false,false);
      String reason=error;
      guard.check();
      boolean keep=db.db.runInTransaction(()->{
        if(db.value("SELECT count(*) FROM df_history WHERE state='运行' AND batch=? AND rev=?",batch,rev)==0||model.revision()!=rev)return false;
        int add=0,remove=0,skip=1;
        if(result!=null&&db.value("SELECT stamp FROM df_profile WHERE work=?",id)==(long)f.get(0).get("stamp")){
          var before=applied(id);
          if(!before.isEmpty()||!result.scores().isEmpty()||db.value("SELECT count(*) FROM df_prediction WHERE work=?",id)>0){
            model.persist(id,result,"local",batch);
            var after=applied(id);
            for(String tag:after)if(!before.contains(tag))add++;
            for(String tag:before)if(!after.contains(tag))remove++;
          }
          skip=0;
        }
        db.write("UPDATE df_history SET cursor=?,checked=checked+1,added=added+?,removed=removed+?,same=same+?,skipped=skipped+?,error=CASE WHEN ?='' THEN error ELSE ? END WHERE batch=?",id,add,remove,skip+add+remove==0?1:0,skip,reason,reason,batch);
        return true;
      });
      if(!keep)return true;
    }
    return true;
  }
}
