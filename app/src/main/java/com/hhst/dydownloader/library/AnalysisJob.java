package com.hhst.dydownloader.library;

import android.app.job.*;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.node.*;
import static com.hhst.dydownloader.library.Vision.*;
import static com.hhst.dydownloader.library.AiLibrary.*;

/** A single persisted Android job. Room, not JobScheduler, owns the individual work items. */
public final class AnalysisJob extends JobService {
  private static final int ID=210045;
  private static final ThreadPoolExecutor worker=new ThreadPoolExecutor(0,1,8,TimeUnit.SECONDS,
      new LinkedBlockingQueue<>(),r->new Thread(()->{
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);r.run();
      },"df-analysis"));
  private static volatile boolean visible;
  private static volatile JobParameters active;
  private static final String NEXT=" FROM ai_state WHERE provider=? AND target=? AND status IN ('待分析','限流') ORDER BY history,work DESC LIMIT 1";

  static void visible(Context c,boolean value){
    visible=value;
    afterSave(c);
  }
  public static void afterSave(Context c){
    Context app=c.getApplicationContext();
    worker.execute(()->{
      var p=app.getSharedPreferences(FILE+"_"+current(app),0);
      if(p.getBoolean("enabled",false))plan(app,0,false);
    });
  }
  static void reconcile(Context c){worker.execute(()->plan(c,0,true));}
  private static boolean ready(Context c,SharedPreferences p){
    return !LibraryLock.blocked(c)&&enabled(p)&&!p.getBoolean("paused",false)&&(visible||p.getBoolean("background",true));
  }
  private static void plan(Context c,long delay,boolean reset){
    var scheduler=c.getSystemService(JobScheduler.class);
    try{
      // Admission only needs settings and Room. Do not load the dictionaries on every save.
      String provider=current(c);
      var p=c.getSharedPreferences(FILE+"_"+provider,0);
      if(!enabled(p)||p.getBoolean("paused",false)){
        scheduler.cancel(ID);return;
      }
      var idx=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(c));
      boolean deep=DS.equals(provider);
      String target=model(deep,p);
      if(p.getBoolean("auto",false))idx.seed(false,p.getLong("since",Long.MAX_VALUE),provider,target);
      if(!ready(c,p)||active!=null)return;
      recover(idx);
      var next=idx.rows("SELECT history"+NEXT,provider,target);
      if(next.isEmpty()){scheduler.cancel(ID);return;}
      boolean batch=(long)next.get(0).get("history")==1;
      if(batch&&visible&&p.getBoolean("background",true)&&!PreviewJob.prefs(c).getBoolean("libraryLock",false))return;
      boolean unmetered=!p.getBoolean("mobile",false)||batch&&p.getBoolean("unmetered",true);
      boolean wifi=batch&&p.getBoolean("wifi",false);
      if(batch&&deep&&p.getBoolean("idle",false)&&peak(Instant.now())){
        var z=ZonedDateTime.now(BEIJING);
        delay=Math.max(delay,Duration.between(z,z.withHour(z.getHour()<12?12:18).withMinute(0).withSecond(1)).toMillis());
      }
      var pending=scheduler.getPendingJob(ID);
      if(!reset&&pending!=null&&pending.getExtras().getBoolean("batch")==batch)return;
      var extras=new PersistableBundle();extras.putBoolean("batch",batch);
      var job=new JobInfo.Builder(ID,new ComponentName(c,AnalysisJob.class)).setExtras(extras)
          .setRequiresBatteryNotLow(true).setRequiresCharging(batch&&p.getBoolean("charging",true))
          .setPersisted(true).setMinimumLatency(delay).setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
      if(wifi){
        var req=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        if(unmetered)req.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        job.setRequiredNetwork(req.build());
      }else job.setRequiredNetworkType(unmetered?JobInfo.NETWORK_TYPE_UNMETERED:JobInfo.NETWORK_TYPE_ANY);
      if(scheduler.schedule(job.build())!=JobScheduler.RESULT_SUCCESS)reason(c,"系统未接受调度，请恢复队列");
    }catch(RuntimeException e){reason(c,"调度异常 · "+e.getClass().getSimpleName());}
  }
  private static void reason(Context c,String message){
    c.getSharedPreferences(FILE+"_"+current(c),0).edit().putString("reason",message).apply();
  }
  static void recover(AiIndex idx){
    idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status=CASE status WHEN '提取中' THEN '待分析' ELSE ? END WHERE status IN ('提取中','分析中')",AiIndex.UNKNOWN));
  }
  @Override public boolean onStopJob(JobParameters p){
    if(active==p)active=null;
    return true;
  }
  @Override public boolean onStartJob(JobParameters p){
    active=p;
    worker.execute(()->{
      long delay=0;
      try{delay=runBatch(p);}
      catch(IOException|RuntimeException e){reason(this,"处理异常 · "+e.getClass().getSimpleName());delay=-1;}
      finally{
        long wait=delay;
        getMainExecutor().execute(()->{
          if(active!=p)return;
          active=null;
          jobFinished(p,false);
          if(wait>=0)worker.execute(()->plan(this,wait,true));
        });
      }
    });
    return true;
  }
  private long runBatch(JobParameters job)throws IOException{
    var ai=new AiLibrary(this);
    var idx=ai.index;
    if(idx.busy())return 60000;
    recover(idx);
    long epoch=ai.prefs.getLong("epoch",0);
    if(ai.prefs.getBoolean("auto",false)&&ai.enabled())idx.seed(false,ai.prefs.getLong("since",Long.MAX_VALUE),ai.provider,ai.model());
    boolean history=job.getExtras().getBoolean("batch");
    long start=SystemClock.elapsedRealtime();
    for(int n=0;n<12&&active==job&&SystemClock.elapsedRealtime()-start<90000;n++){
      if(!ready(this,ai.prefs))break;
      var rows=idx.rows("SELECT *"+NEXT,ai.provider,ai.model());
      if(rows.isEmpty())break;
      var row=rows.get(0);
      if(((long)row.get("history")==1)!=history)break;
      long id=(long)row.get("work"),gen=(long)row.get("generation");
      AiFrames.Guard guard=()->{
        if(active!=job||!ready(this,ai.prefs)||history&&visible&&ai.prefs.getBoolean("background",true)&&!PreviewJob.prefs(this).getBoolean("libraryLock",false)||epoch!=ai.prefs.getLong("epoch",0)||!current(this).equals(ai.provider)
            ||idx.busy()||getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE
            ||history&&ai.deep&&ai.prefs.getBoolean("idle",false)&&peak(Instant.now()))throw new Halt("已暂停");
        var cm=getSystemService(ConnectivityManager.class);
        var caps=cm.getNetworkCapabilities(cm.getActiveNetwork());
        if(caps==null||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ||history&&ai.prefs.getBoolean("wifi",false)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            ||cm.isActiveNetworkMetered()&&(!ai.prefs.getBoolean("mobile",false)||history&&ai.prefs.getBoolean("unmetered",true)))
          throw new Halt("已暂停");
      };
      String error;
      try{
        guard.check();
        if(idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",id)>0)
          throw new Halt("已忽略");
        idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status='提取中' WHERE work=? AND generation=?",id,gen));
        new Batch(ai,row,epoch,guard).process();
        continue;
      }catch(Halt h){error=h.getMessage();}
      catch(FileNotFoundException e){error="本地文件不可访问";}
      catch(IOException|IllegalArgumentException|SecurityException e){error="无法读取有效画面";}
      catch(IllegalStateException e){error="密钥或作品状态已变化";}
      boolean paused=error.equals("已暂停");
      boolean retry=error.equals("限流")&&(long)row.get("tries")<2;
      String status=paused?"待分析":error.equals("限流")&&!retry?"限流已停止":error;
      idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status=?,tries=tries+? WHERE work=? AND generation=?",status,retry?1:0,id,gen));
      if(paused)return 60000;
      if(retry)return 60000L*(1+(long)row.get("tries"));
      if(!Set.of("已忽略","批次配置已改变，请重新复核","素材已变化，请重新复核","信息不足","无法读取有效画面","本地文件不可访问","模型拒绝","输出截断","响应格式不符").contains(status)){
        ai.prefs.edit().putBoolean("paused",true).putString("reason",status).commit();
        return -1;
      }
    }
    return 0;
  }

  static final class Batch {
    final AiLibrary ai;
    final AiIndex index;
    final long id,gen,epoch;
    final AiFrames.Guard guard;
    final boolean adult;
    final ObjectNode saved;
    final ArrayNode hits,frames=json.createArrayNode();
    final List<String> images=new ArrayList<>();
    int count,previewCount;
    final long previewEpoch;
    Batch(AiLibrary ai,Map<String,Object> row,long epoch,AiFrames.Guard guard)throws IOException{
      this.ai=ai;this.guard=guard;this.epoch=epoch;
      index=ai.index;
      previewEpoch=PreviewJob.prefs(ai.context).getLong("previewEpoch",0);
      id=(long)row.get("work");gen=(long)row.get("generation");
      adult=(long)row.get("adult")>=2&&ai.shared.getBoolean("mature",false)&&PreviewJob.prefs(ai.context).getBoolean("libraryLock",false);
      String checkpoint=(String)row.get("checkpoint");
      saved=checkpoint.isEmpty()?json.createObjectNode():(ObjectNode)json.readTree(checkpoint);
      if(saved.has("version")&&!ai.version().equals(saved.path("version").asText()))throw new Halt("批次配置已改变，请重新复核");
      saved.put("version",ai.version());
      hits=saved.withArray("hits");
    }
    void process()throws IOException{
      var precision=saved.path("high").asBoolean()?"高精度":ai.precision();
      String scope=AiFrames.collect(ai,id,precision,ai.prefs.getBoolean("fromPreview",false),guard,this::add);
      if(count<saved.path("cursor").asInt())throw new Halt("素材已变化，请重新复核");
      flush();
      String revision=saved.path("version").asText();
      var report=saved.deepCopy();
      report.remove("hits");
      report.put("scope",scope+(saved.path("partial").asInt()>0?" · 部分证据未采纳":""));
      String payload=report.toString();
      index.db.runInTransaction(()->{
        if(index.value("SELECT generation FROM ai_state WHERE work=?",id)!=gen||!ai.version().equals(revision))return;
        if(count>previewCount){
          index.write("DELETE FROM ai_hit WHERE work=? AND manual=0",id);
          for(var hit:hits){
            String key=(hit.path("sequence").asBoolean()?"seq:":"")+hit.path("id").asText();
            index.write("INSERT OR IGNORE INTO ai_hit(work,item,slot,atMs,manual,tag,frame,basis) VALUES(?,?,?,?,0,?,?,?)",
              id,hit.path("item").asLong(),hit.path("slot").asInt(),hit.path("timeMs").asLong(),hit.path("tag").asText(),key,hit.path("basis").asText());
          }
        }
        index.write("INSERT OR REPLACE INTO ai_review VALUES(?,?,?,?)",id,gen,revision,payload);
        index.write("UPDATE ai_state SET summary=?,status='完成',version=?,checkpoint='' WHERE work=? AND generation=?",
          (previewCount>0?"预览补充 · "+previewCount+"/"+count+" 帧 · ":"")+saved.path("summary").asText(),revision,id,gen);
      });
    }
    int encoded;
    void add(com.hhst.dydownloader.db.ResourceEntity row,int slot,long ms,String track,byte[] jpeg)throws IOException{
      String anchor=row.id+":"+ms+":"+track;
      if(track.equals("preview"))previewCount++;
      if(count<saved.path("cursor").asInt()){
        if(!anchor.equals(saved.path("anchors").path(count++).asText()))throw new Halt("素材已变化，请重新复核");
        return;
      }
      int bytes=4*((jpeg.length+2)/3);
      if(!images.isEmpty()&&(images.size()>=ai.book().profile.get("maxImagesPerBatch").asInt()||
          encoded+bytes>7*1024*1024||!frames.get(0).path("track").asText().equals(track)))flush();
      saved.withArray("anchors").add(anchor);
      frames.addObject().put("id","f"+(++count)).put("item",row.id).put("slot",slot).put("timeMs",ms).put("track",track);
      images.add(Base64.getEncoder().encodeToString(jpeg));encoded+=bytes;
    }
    void flush()throws IOException{
      if(images.isEmpty())return;
      guard.check();
      var data=ai.send(frames,images,adult,epoch,id,gen);
      for(var hit:data.path("hits")){
        if(hit.path("candidate").asBoolean())saved.withArray("candidates").add(hit);
        else hits.add(hit);
      }
      saved.put("partial",saved.path("partial").asInt()+data.path("partial").asInt());
      var batch=saved.withArray("batches").addObject().put("provider",ai.provider).put("model",data.path("actual").asText())
          .put("track",frames.get(0).path("track").asText()).put("size",frames.size()).put("request",data.path("request").asText());
      batch.set("frames",frames.deepCopy());
      String summary=(saved.path("summary").asText()+" "+data.path("summary").asText()).trim();
      saved.put("cursor",count).put("summary",summary.substring(0,Math.min(summary.length(),1600)));
      index.db.runInTransaction(()->index.write("UPDATE ai_state SET checkpoint=?,status='提取中' WHERE work=? AND generation=?",saved.toString(),id,gen));
      if(PreviewJob.keep(ai.context))for(int i=0;i<frames.size();i++){
        var f=frames.get(i);
        boolean matched=false;
        for(var h:data.path("hits"))if(h.get("id").equals(f.get("id"))){matched=true;break;}
        if(!matched||f.path("track").asText().equals("preview"))continue;
        long item=f.path("item").asLong(),ms=f.path("timeMs").asLong();
        if(PreviewJob.read(ai.context,item,ms)!=null)continue;
        var row=index.db.resourceDao().getById(item);
        if(row!=null&&index.value("SELECT generation FROM ai_state WHERE work=?",id)==gen)
          PreviewJob.put(ai.context,row,ms,0,Base64.getDecoder().decode(images.get(i)),previewEpoch,true);
      }
      frames.removeAll();images.clear();encoded=0;
    }
  }
}
