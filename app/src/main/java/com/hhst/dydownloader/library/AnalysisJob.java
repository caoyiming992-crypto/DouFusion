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
  private static volatile JobParameters active,localActive;
  private void localBatch(JobParameters p){
    boolean retry=false;
    try(var device=new Device231(new AiLibrary(this))){
      var training=new Training23(device.ai);
      var memory=new android.app.ActivityManager.MemoryInfo();
      var resources=getSystemService(android.app.ActivityManager.class);
      var lock=getSystemService(android.app.KeyguardManager.class);
      AiFrames.Guard guard=()->{
        if(localActive!=p||LibraryLock.blocked(this)||training.db.busy()||getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE)throw new Halt("已暂停");
      };
      if(training.ai.shared.getBoolean("devicePause",false)&&training.db.value("SELECT 1"+Device231.NEXT)>0)return;
      long until=SystemClock.elapsedRealtime()+20000;
      do{
        guard.check();
        resources.getMemoryInfo(memory);
        if(memory.lowMemory||lock.isDeviceLocked())throw new Halt("已暂停");
        if(!device.step(guard)&&!training.step(guard,device))return;
      }while(SystemClock.elapsedRealtime()<until);
      retry=true;
    }catch(Halt pause){retry=true;}
    catch(IOException|RuntimeException e){
      var idx=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(this));
      idx.write("UPDATE df_history SET state='暂停',error=? WHERE state='运行'",e.getClass().getSimpleName());
    }finally{
      boolean again=retry;
      getMainExecutor().execute(()->{
        if(localActive!=p)return;
        localActive=null;jobFinished(p,again);
      });
    }
  }
  private static final String NEXT=" FROM ai_state WHERE provider=? AND target=? AND status IN ('待分析','限流') ORDER BY history,work DESC LIMIT 1";

  static void visible(Context c,boolean value){
    visible=value;
    afterSave(c);
  }
  public static void afterSave(Context c){
    Context app=c.getApplicationContext();
    worker.execute(()->{
      var prefs=AiLibrary.prefs(app);
      if(prefs.getBoolean("title231",false))Title231.scan(app,prefs,false);
      Device231.seed(app,prefs);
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
    idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status=CASE status WHEN '提取中' THEN '待分析' ELSE ? END WHERE provider<>'本机' AND status IN ('提取中','分析中')",AiIndex.UNKNOWN));
  }
  @Override public boolean onStopJob(JobParameters p){
    if(localActive==p)localActive=null;
    if(active==p)active=null;
    return true;
  }
  @Override public boolean onStartJob(JobParameters p){
    if(p.getJobId()==Training23.JOB){localActive=p;worker.execute(()->localBatch(p));return true;}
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
        if(active!=job||!ready(this,ai.prefs)||epoch!=ai.prefs.getLong("epoch",0)||!current(this).equals(ai.provider)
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
      String detail="";
      long began=SystemClock.elapsedRealtime();
      Batch batch=null;
      try{
        guard.check();
        if(idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",id)>0)
          throw new Halt("已忽略");
        idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status='提取中' WHERE work=? AND generation=?",id,gen));
        batch=new Batch(ai,row,epoch,guard);
        batch.process();
        idx.write("INSERT OR REPLACE INTO df_elapsed SELECT work,? FROM ai_state WHERE work=? AND generation=?",SystemClock.elapsedRealtime()-began,id,gen);
        continue;
      }catch(Halt h){error=h.getMessage();detail=h.code;}
      catch(FileNotFoundException e){error="本地文件不可访问";}
      catch(android.database.sqlite.SQLiteException e){error="数据库写入失败";detail=e.getClass().getSimpleName();}
      catch(SecurityException e){error="文件权限失效";}
      catch(IOException e){error=Set.of("空白画面，未提交","静态图解码失败","动态轨解码失败","图片编码失败","读取权限失效","本地文件不可访问").contains(Objects.toString(e.getMessage(),""))?e.getMessage():"抽帧失败";detail=e.getClass().getSimpleName();}
      catch(IllegalArgumentException e){error="媒体轨道或序号不明";}
      catch(IllegalStateException e){error="密钥或作品状态已变化";}
      boolean paused=error.equals("已暂停");
      boolean retry=error.equals("限流")&&!detail.startsWith("BILLED_")&&idx.value("SELECT 1 FROM ai_usage WHERE work=? AND pending=1",id)==0&&(long)row.get("tries")<2;
      String status=paused?"待分析":error.equals("限流")&&!retry?"限流已停止":error;
      String code=detail.isBlank()?Queue23.stage(status):detail;
      int done=batch==null?0:batch.finished();
      idx.db.runInTransaction(()->{
        idx.write("UPDATE ai_state SET status=?,tries=tries+? WHERE work=? AND generation=?",status,retry?1:0,id,gen);
        if(idx.value("SELECT changes()")>0&&!paused)new Queue23(ai).failure(id,gen,status,code,done,"从已结算批次之后继续");
      });
      if(paused)return 60000;
      if(retry)return 60000L*(1+(long)row.get("tries"));
      if(!Set.of("已忽略","批次配置已改变，请重新复核","素材已变化，请重新复核","信息不足","文件权限失效","空白画面，未提交","静态图解码失败","动态轨解码失败","图片编码失败","读取权限失效","媒体轨道或序号不明","抽帧失败","抽帧无有效画面","本地文件不可访问","模型拒绝","输出截断","响应格式不符").contains(status)){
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
      adult=Set.of(2L,3L).contains(row.get("adult"))&&ai.shared.getBoolean("mature",false)&&PreviewJob.prefs(ai.context).getBoolean("libraryLock",false);
      String checkpoint=(String)row.get("checkpoint");
      saved=checkpoint.isEmpty()?json.createObjectNode():(ObjectNode)json.readTree(checkpoint);
      if(saved.has("version")&&!ai.version().equals(saved.path("version").asText()))throw new Halt("批次配置已改变，请重新复核");
      saved.put("version",ai.version());
      hits=saved.withArray("hits");
    }
    int finished(){
      Set<Long> items=new HashSet<>();
      for(var b:saved.path("batches"))for(var frame:b.path("frames"))items.add(frame.path("item").asLong());
      return items.size();
    }
    void process()throws IOException{
      var precision=saved.path("high").asBoolean()?"高精度":ai.precision();
      var only=new HashSet<String>();
      saved.path("missing").forEach(k->only.add(k.asText()));
      count=saved.path("base").asInt();
      var gaps=new LinkedHashMap<String,String>();
      String scope=AiFrames.collect(ai,id,precision,ai.prefs.getBoolean("fromPreview",false),guard,this::add,only,gaps);
      if(count<saved.path("cursor").asInt())throw new Halt("素材已变化，请重新复核");
      flush();
      saved.put("base",count).set("missing",json.valueToTree(gaps.keySet()));
      if(!gaps.isEmpty())saved.put("gaps",String.join("；",gaps.values()));else saved.remove("gaps");
      String revision=saved.path("version").asText();
      var report=saved.deepCopy();
      var vector=Local23.vector(saved);
      var localFrames=saved.path("localVectors");
      if(!localFrames.isEmpty()&&localFrames.size()==count&&previewCount==0){
        float[] pooled=new float[Encoder231.N];
        for(var f:localFrames){
          var v=Encoder231.unpack(f.path("v").asText());
          for(int k=0;k<v.length;k++)pooled[k]+=v[k];
        }
        vector.put("embedding",Encoder231.pack(Encoder231.norm(pooled))).put("encoder",Encoder231.MODEL).put("precision",precision).set("vectors",localFrames);
      }
      report.remove("localVectors");
      String fingerprint=java.util.UUID.nameUUIDFromBytes(json.writeValueAsBytes(saved.path("palette"))).toString();
      report.remove("palette");
      report.put("scope",scope+(gaps.isEmpty()?"":" · "+saved.path("gaps").asText())+(saved.path("partial").asInt()>0?" · 部分证据未采纳":""));
      String payload=report.toString();
      var local=new Local23(ai);
      boolean partial=!gaps.isEmpty()||scope.contains("未覆盖")||previewCount>0||saved.path("preview").asBoolean();
      var predictions=local.evaluate(id,vector,adult,partial||precision.equals("经济"));
      guard.check();
      index.db.runInTransaction(()->{
        if(index.value("SELECT generation FROM ai_state WHERE work=?",id)!=gen||!ai.version().equals(revision)||!current(ai.context).equals(ai.provider)||ai.prefs.getLong("epoch",0)!=epoch)return;
        if(count>previewCount){
          index.write("DELETE FROM ai_hit WHERE work=? AND manual=0 AND frame<>'work:title' AND frame NOT LIKE 'local:%'",id);
          for(var hit:hits){
            if(hit.path("candidate").asBoolean()||!"present".equals(hit.path("verdict").asText())||AiRules.contradiction(hit.path("basis").asText()))continue;
            String key=(hit.path("sequence").asBoolean()?"seq:":"")+hit.path("item").asLong()+":"+hit.path("timeMs").asLong()+":"+hit.path("id").asText();
            index.write("INSERT OR IGNORE INTO ai_hit(work,item,slot,atMs,manual,tag,frame,basis) VALUES(?,?,?,?,0,?,?,?)",
              id,hit.path("item").asLong(),hit.path("slot").asInt(),hit.path("timeMs").asLong(),hit.path("tag").asText(),key,hit.path("basis").asText());
          }
        }
        if(count>previewCount){
          index.write("INSERT OR REPLACE INTO df_profile SELECT id,?,?,coalesce(sourceKey,''),?,?,? FROM library_works WHERE id=?",
              vector.toString(),fingerprint,System.currentTimeMillis(),partial||precision.equals("经济")?1:0,saved.path("candidates").size(),id);
          local.persist(id,predictions,revision,0);
        }
        index.write("INSERT OR REPLACE INTO ai_review VALUES(?,?,?,?)",id,gen,revision,payload);
        index.write("DELETE FROM df_issue WHERE work=?",id);
        if(!gaps.isEmpty())new Queue23(ai).failure(id,gen,saved.path("gaps").asText(),"TRACK",finished(),"仅重试缺失轨道");
        index.write("UPDATE ai_state SET summary=?,status=?,version=?,checkpoint=? WHERE work=? AND generation=?",
          (previewCount>0?"预览补充 · "+previewCount+"/"+count+" 帧 · ":"")+saved.path("summary").asText(),partial?"部分完成":"完成",revision,gaps.isEmpty()?"":saved.toString(),id,gen);
      });
    }
    int encoded;
    void add(com.hhst.dydownloader.db.ResourceEntity row,int slot,long ms,String track,byte[] jpeg)throws IOException{
      String anchor=row.id+":"+ms+":"+track+":"+java.util.Arrays.hashCode(jpeg);
      if(track.equals("preview")){previewCount++;saved.put("preview",true);}
      if(count<saved.path("cursor").asInt()){
        if(!anchor.equals(saved.path("anchors").path(count++).asText()))throw new Halt("素材已变化，请重新复核");
        return;
      }
      int bytes=4*((jpeg.length+2)/3);
      if(Quote23.split(images.size(),encoded+bytes,frames.path(0).path("track").asText(),track))flush();
      if(!track.equals("preview"))Local23.sample(saved,jpeg,row.id,ms);
      saved.withArray("anchors").add(anchor);
      frames.addObject().put("id","f"+(++count)).put("item",row.id).put("slot",slot).put("timeMs",ms).put("track",track);
      images.add(Base64.getEncoder().encodeToString(jpeg));encoded+=bytes;
    }
    void flush()throws IOException{
      if(images.isEmpty())return;
      guard.check();
      var data=ai.send(frames,images,adult,epoch,id,gen);
      for(var f:data.path("localVectors")){
        saved.withArray("localVectors").add(f);
        for(var match:f.path("matches")){
          String tag=match.path("tag").asText();
          if(!ai.book().rules.path(tag).path("mode").asText().equals("visual")||ai.book().disabled.contains(tag))continue;
          boolean exists=false;
          for(var h:data.path("hits"))if(tag.equals(h.path("tag").asText()))exists=true;
          for(var t:data.path("excluded"))if(tag.equals(t.asText()))exists=true;
          if(!exists){
            var idea=((ObjectNode)f).deepCopy();idea.remove(List.of("v","matches"));
            saved.withArray("candidates").add(idea.put("tag",tag).put("basis","本机独立建议 · 需人工确认").put("candidate",true));
          }
        }
      }
      for(var hit:data.path("hits")){
        if(hit.path("candidate").asBoolean())saved.withArray("candidates").add(hit);
        else hits.add(hit);
      }
      saved.put("partial",saved.path("partial").asInt()+data.path("partial").asInt());
      var batch=saved.withArray("batches").addObject().put("provider",ai.provider).put("model",data.path("actual").asText())
          .put("track",frames.get(0).path("track").asText()).put("size",frames.size()).put("request",data.path("request").asText());
      batch.set("frames",frames.deepCopy());
      batch.put("accepted",data.path("hits").size()).put("discarded",data.path("partial").asInt()).put("negative",data.path("excluded").size());
      String caption=data.path("summary").asText();
      if(caption.isBlank())caption=data.path("hits").isEmpty()?"未发现有充分依据的标签":"已保存画面依据，服务未返回文字描述";
      if(data.path("hits").isEmpty()&&data.path("partial").asInt()>0)caption+=" · 已保留描述，标签依据未通过校验";
      String summary=(saved.path("summary").asText()+" "+caption).trim();
      saved.put("cursor",count).put("summary",summary.substring(0,Math.min(summary.length(),1600)));
      index.db.runInTransaction(()->index.write("UPDATE ai_state SET checkpoint=?,summary=?,status='提取中' WHERE work=? AND generation=?",saved.toString(),saved.path("summary").asText(),id,gen));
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
