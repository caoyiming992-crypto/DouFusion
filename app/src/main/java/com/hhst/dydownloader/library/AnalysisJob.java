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
import com.fasterxml.jackson.databind.JsonNode;
import static com.hhst.dydownloader.library.Vision.*;
import static com.hhst.dydownloader.library.AiLibrary.*;

/** Room owns the queue. System jobs supply background time, independent of the Flutter activity. */
public final class AnalysisJob extends JobService {
  private static final int ID=210045, LOCAL_JOB=210048;
  private static ThreadFactory background(String name){
    return r->new Thread(()->{
      android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
      r.run();
    },name);
  }
  private static ThreadPoolExecutor serial(String name){
    return new ThreadPoolExecutor(0,1,8,TimeUnit.SECONDS,new LinkedBlockingQueue<>(),background(name));
  }
  private static final ThreadPoolExecutor worker=serial("df-cloud"),local=serial("df-vision");
  // Single detached endpoint. Only the local lane submits, and joins before
  // any further model call. The thread expires with the other worker pools.
  static final Executor firstFrame=serial("df-first");
  private static final ScheduledThreadPoolExecutor intake=new ScheduledThreadPoolExecutor(1,background("df-discovery"));
  static {
    intake.setKeepAliveTime(16,TimeUnit.SECONDS);
    intake.allowCoreThreadTimeOut(true);
    intake.setRemoveOnCancelPolicy(true);
  }
  private static volatile boolean visible;
  private static volatile JobParameters active;
  private static final String NEXT=" FROM ai_state WHERE provider=? AND target=? AND status IN ('待分析','限流') ORDER BY history,work DESC LIMIT 1";
  private static final Lane device=new Lane(LOCAL_JOB,"本机");
  private static final Lane learning=new Lane(Training23.JOB,"学习");
  private static final java.util.concurrent.atomic.AtomicBoolean requested=new java.util.concurrent.atomic.AtomicBoolean();

  static void expirePair(Runnable task){intake.schedule(task,8,TimeUnit.SECONDS);}
  static ScheduledFuture<?> idleModel(Runnable release){
    return intake.schedule(release,2000,TimeUnit.MILLISECONDS);
  }
  static boolean foreground(){return visible;}
  private static volatile long settleUntil;
  static void historyPriority(Context c,boolean ordered){
    // Only the model worker changes its own nice value. Never speed up the
    // download threads, the UI or an unrequested background batch.
    if(!Thread.currentThread().getName().equals("df-vision"))return;
    boolean high=ordered&&visible&&SystemClock.elapsedRealtime()>=settleUntil
        &&c.getSystemService(PowerManager.class).getCurrentThermalStatus()==PowerManager.THERMAL_STATUS_NONE;
    int nice=high?5:android.os.Process.THREAD_PRIORITY_BACKGROUND;
    if(android.os.Process.getThreadPriority(android.os.Process.myTid())!=nice){
      try{android.os.Process.setThreadPriority(nice);}
      catch(SecurityException denied){android.util.Log.i("DFRun","history:system priority");return;}
      android.util.Log.i("DFRun",high?"history:foreground":"history:balanced");
    }
  }
  static void visible(Context c,boolean value){
    visible=value;
    reconcile(c);
  }
  // Fence the final Room commit with the same durable ticket that drains it.
  // The worker cannot retire that ticket while a publication is in flight.
  private static int publishing;
  private static final String HANDOFF="analysisHandoff";
  public static boolean owesDelivery(Context c){return prefs(c).getBoolean(HANDOFF,false);}
  // A refused JobScheduler submission cannot be carried by the process that just
  // finished downloading. Keep its persisted work item until the OS accepts a handoff.
  private static void deferred(Context c,String reason){
    if(owesDelivery(c))return;
    prefs(c).edit().putBoolean(HANDOFF,true).putString("dispatchError",reason).commit();
    com.hhst.dydownloader.fusion.DownloadJob.ensureDelivery(c);
  }
  private static boolean ensureTicket(Context c){
    try{
      var scheduler=c.getSystemService(JobScheduler.class);
      if(device.ticket==null&&scheduler.getPendingJob(LOCAL_JOB)==null){
        var job=new JobInfo.Builder(LOCAL_JOB,new ComponentName(c,AnalysisJob.class))
            .setPersisted(true).setRequiresBatteryNotLow(true).setExtras(delivery()).setOverrideDeadline(5000).build();
        if(scheduler.schedule(job)!=JobScheduler.RESULT_SUCCESS)return false;
      }
      if(owesDelivery(c))prefs(c).edit().remove(HANDOFF).remove("dispatchError").apply();
      return true;
    }catch(IllegalStateException|SecurityException refused){
      android.util.Log.w("DFRun","delivery: "+refused.getClass().getSimpleName());
      return false;
    }
  }
  public static boolean deliverPending(Context c,int attempt){
    if(!owesDelivery(c))return true;
    synchronized(device){
      if(ensureTicket(c))return true;
      if(attempt<4)return false;
      prefs(c).edit().remove(HANDOFF).putString("dispatchError","系统连续拒绝调度，待下次保存或手动恢复").commit();
      return true;
    }
  }
  public static boolean reserve(Context c,com.hhst.dydownloader.db.AppDatabase database){
    try{
      if(new AiIndex(database).value("SELECT 1 FROM df_mode WHERE device=1 OR cloud<>''")==0)return false;
      synchronized(device){
        if(!ensureTicket(c))deferred(c,"系统未接受分析任务，等待下载任务交接");
        publishing++;
        return true;
      }
    }catch(RuntimeException error){
      prefs(c).edit().putString("dispatchError","保存交接失败 · "+error.getClass().getSimpleName()).apply();
      return false;
    }
  }
  public static void transferred(Context c,boolean reserved,boolean committed){
    // Release on the admission executor so a job finishing at the same time
    // cannot cancel the reservation before the inbox becomes visible.
    if(reserved){
      var app=c.getApplicationContext();
      intake.execute(()->{
        synchronized(device){publishing--;}
        admit(app);
      });
    }else if(committed||device.running||device.ticket!=null)afterSave(c);
  }
  static void reconcile(Context c){afterSave(c);}
  public static void afterSave(Context c){
    if(!requested.compareAndSet(false,true))return;
    Context app=c.getApplicationContext();
    intake.execute(()->{
      requested.set(false);
      admit(app);
    });
  }
  private static void admit(Context app){
      AiIndex idx=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(app));
      try{
        Run240.discover(app,idx);
        if(!device.running)Run240.recoverLocal(idx);
        device.plan(app,idx,0,true);
        if(LibraryLock.blocked(app))return;
        learning.plan(app,idx,0,false);
        // Serialize cloud crash recovery with the retiring HTTP worker. The
        // system may have stopped the job while its final response is in flight.
        worker.execute(()->plan(app,0,false));
      }catch(RuntimeException e){
        android.util.Log.e("DFRun","discovery: "+e.getClass().getSimpleName());
        prefs(app).edit().putString("dispatchError","发现任务失败 · "+e.getClass().getSimpleName()).apply();
        return;
      }
      var settings=prefs(app);
      if(settings.getBoolean("title231",false)){
        try{Title231.scan(app,settings,false);if(idx.value(Rule241.TODO)>0)learning.plan(app,idx,0,false);}
        catch(RuntimeException e){Run240.mark(idx,"标题","已跳过","标题整理失败 · "+e.getClass().getSimpleName(),0);}
      }
  }
  private static volatile java.lang.ref.WeakReference<Runnable> listener=new java.lang.ref.WeakReference<>(null);
  static void observe(Runnable value){listener=new java.lang.ref.WeakReference<>(value);}
  static final java.util.concurrent.atomic.AtomicBoolean ruleWrites=new java.util.concurrent.atomic.AtomicBoolean();
  static void changed(){var f=listener.get();if(f!=null)f.run();}
  static boolean studying(){return learning.executing;}
  static void learning(Context context,long delay){
    var app=context.getApplicationContext();
    intake.execute(()->learning.plan(app,new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(app)),delay,true));
  }
  static String pressure(Context c,AiIndex idx){
    return pressure(c,idx,false);
  }
  private static String pressure(Context c,AiIndex idx,boolean ordinary){
    if(LibraryLock.blocked(c)&&!ordinary)return "等待媒体库解锁";
    if(idx.busy())return "下载优先";
    if(c.getSystemService(android.app.KeyguardManager.class).isDeviceLocked())return "等待设备解锁";
    if(c.getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE)return "等待降温";
    var bat=c.getSystemService(BatteryManager.class);
    int percent=bat.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    if(!bat.isCharging()&&percent>=0&&percent<=15)return "电量较低";
    var memory=new android.app.ActivityManager.MemoryInfo();
    c.getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
    return memory.lowMemory?"内存紧张":"";
  }

  private static PersistableBundle delivery(){
    var extras=new PersistableBundle();
    extras.putString("dispatch",UUID.randomUUID().toString());
    extras.putString("process",Run240.PROCESS);
    extras.putLong("queued",SystemClock.elapsedRealtime());
    return extras;
  }
  private static boolean currentDelivery(JobParameters owner,JobParameters stopped){
    if(owner==null||owner.getJobId()!=stopped.getJobId())return false;
    return Objects.equals(owner.getExtras().getString("dispatch"),stopped.getExtras().getString("dispatch"));
  }
  private static boolean recent(JobInfo pending){
    if(pending==null)return false;
    var extras=pending.getExtras();
    long age=SystemClock.elapsedRealtime()-extras.getLong("queued");
    return Run240.PROCESS.equals(extras.getString("process"))&&age>=0&&age<15000;
  }

  /** One low-priority model owner, distinct job lifetimes. All scheduling decisions run on intake. */
  static final class Lane {
    final int id;
    final String name;
    volatile JobParameters ticket;
    AnalysisJob service;
    volatile boolean running,executing;
    volatile long sliceEnd;
    int failures,burst;
    boolean yielded;
    ScheduledFuture<?> retry;
    Lane(int id,String name){this.id=id;this.name=name;}
    boolean needed(Context c,AiIndex db){
      if(this==device){
        if(!LibraryLock.blocked(c))return db.value("SELECT 1"+Device231.NEXT)>0;
        return LibraryLock.newLocal(c)&&db.value("SELECT 1 FROM ai_state WHERE provider='本机' AND status='待分析' "+Device231.LOCKED+" LIMIT 1")!=0;
      }
      if(db.value(Rule241.TODO)!=0)return true;
      var settings=prefs(c);
      if(settings.getBoolean("learn",false)){
        return db.value(Training23.NEEDED)>0||settings.getBoolean("reclass",false)&&db.value(Training23.PENDING)>0;
      }
      return db.value("SELECT 1 FROM df_history WHERE state='运行' AND delta=0 LIMIT 1")>0;
    }
    boolean paused(Context c){return this==device&&prefs(c).getBoolean("devicePause",false);}
    synchronized void finish(){
      if(this==device&&publishing!=0)return;
      var p=ticket;
      if(p!=null){
        var owner=service;
        service=null;ticket=null;
        owner.jobFinished(p,false);
      }
    }
    synchronized void plan(Context c,AiIndex db,long delay,boolean reset){
      if(running||this==device&&publishing!=0)return;
      try{dispatch(c,db,delay,reset);}
      catch(IllegalStateException|SecurityException e){
        if(this==device)deferred(c,"系统拒绝调度，等待交接");
        finish();
        Run240.mark(db,name,"被拒","系统拒绝调度 · "+e.getClass().getSimpleName()+"，请恢复调度",0);
      }
    }
    private void dispatch(Context c,AiIndex db,long delay,boolean reset){
      boolean locked=LibraryLock.blocked(c);
      // A device screen lock is transient. Keep a persisted OS retry even
      // when a separate library grant exists and discovery could not run yet.
      if(locked&&this==device&&!paused(c)&&LibraryLock.localConsent(c)
          &&c.getSystemService(android.app.KeyguardManager.class).isDeviceLocked()
          &&db.value("SELECT 1 FROM df_mode WHERE device=1 AND (EXISTS(SELECT 1 FROM df_inbox WHERE device=1 AND origin='新下载') OR EXISTS(SELECT 1 FROM ai_state WHERE provider='本机' AND status='待分析' "+Device231.LOCKED+"))")>0){
        Run240.mark(db,name,"等待","等待设备解锁",0);
        if(ticket!=null){
          service.jobFinished(ticket,true);
          ticket=null;service=null;
        }else if(!ensureTicket(c)){
          deferred(c,"等待设备解锁和系统调度");
        }
        return;
      }
      if(paused(c)||locked&&this!=device||!needed(c,db)){
        if(locked&&this==device&&db.value("SELECT 1 FROM df_inbox UNION ALL SELECT 1 FROM ai_state WHERE provider='本机' AND status='待分析' LIMIT 1")!=0)
          Run240.mark(db,name,"等待",LibraryLock.localConsent(c)&&c.getSystemService(android.app.KeyguardManager.class).isDeviceLocked()?"等待设备解锁":"等待媒体库解锁",0);
        burst=0;yielded=false;
        var scheduler=c.getSystemService(JobScheduler.class);
        finish();
        if(retry!=null){retry.cancel(false);retry=null;}
        if(scheduler.getPendingJob(id)!=null)scheduler.cancel(id);
        return;
      }
      if(delay>0||(!visible&&ticket==null)){
        finish();
        var scheduler=c.getSystemService(JobScheduler.class);
        // Coalesce root/track notifications while the receiver is draining.
        // Replacing an already dispatched job during binding stops its only worker.
        var pending=scheduler.getPendingJob(id);
        if(recent(pending)&&(!reset||delay==0&&(pending.getMinLatencyMillis()==0
            ||pending.getMinLatencyMillis()==300&&!expired(scheduler,pending))))return;
        var job=new JobInfo.Builder(id,new ComponentName(c,AnalysisJob.class)).setPersisted(true)
            .setExtras(delivery()).setRequiresBatteryNotLow(true);
        // A service bound during a cold receiver's teardown can disconnect before its
        // first claim. Android drops the deadline on a system-stop retry. Only defer
        // that initial media bind. A resumed lesson has no receiver teardown to wait
        // for. Even a 300ms minimum latency can put it in the system's batched delay queue.
        if(delay>0)job.setMinimumLatency(delay);
        boolean cold=delay==0&&this==device&&pending==null&&!com.hhst.dydownloader.manager.DownloadQueue.hasCommittedInProcess()
            && SystemClock.uptimeMillis()-android.os.Process.getStartUptimeMillis()<2000;
        if(cold)job.setMinimumLatency(300);
        // A cold, user-initiated save can otherwise spend tens of seconds in
        // the CPU-only batch. Do not accelerate history, retries or lessons.
        // A deadline is not permission to bypass pressure() in process().
        boolean fresh=this==device&&delay<=1800&&db.value(Device231.FRESH)!=0;
        job.setOverrideDeadline(delay+(fresh?5000:TimeUnit.MINUTES.toMillis(15)));
        var info=job.build();
        if(scheduler.schedule(info)!=JobScheduler.RESULT_SUCCESS){
          if(this==device)deferred(c,"系统拒绝调度，等待下载任务交接");
          Run240.mark(db,name,"被拒","系统拒绝调度，请恢复调度",0);
        }else if(delay==0){
          if(this==device)prefs(c).edit().remove(HANDOFF).remove("dispatchError").apply();
          Run240.mark(db,name,"等待","等待系统分配执行时间",0);
          if(cold)intake.schedule(()->releaseLatency(c,db,scheduler,info),950,TimeUnit.MILLISECONDS);
        }
        if(visible&&delay>0){
          if(retry!=null)retry.cancel(false);
          retry=intake.schedule(()->plan(c,db,0,false),delay,TimeUnit.MILLISECONDS);
        }
        return;
      }
      if(retry!=null){retry.cancel(false);retry=null;}
      running=true;
      local.execute(()->process(c,db));
    }
    // Android can keep a 300ms minimum-latency alarm batched for tens of seconds.
    // Only the original, still-alive receiver can retire this one expired constraint.
    // Leave jobs that are binding, power-restricted or already replaced untouched.
    @SuppressWarnings("deprecation")
    private boolean expired(JobScheduler scheduler,JobInfo job){
      return SystemClock.elapsedRealtime()-job.getExtras().getLong("queued")>=job.getMinLatencyMillis()
          &&scheduler.getPendingJobReason(id)==JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY;
    }
    private void releaseLatency(Context c,AiIndex db,JobScheduler scheduler,JobInfo first){
      if(running||ticket!=null||paused(c)||LibraryLock.blocked(c))return;
      var pending=scheduler.getPendingJob(id);
      if(pending==null||!Objects.equals(first.getExtras().getString("dispatch"),pending.getExtras().getString("dispatch"))
          ||!expired(scheduler,pending))return;
      plan(c,db,0,true);
    }
    String load(Context c,AiIndex db){
      return pressure(c,db,this==device&&LibraryLock.newLocal(c));
    }
    void process(Context c,AiIndex db){
      long delay=0;
      String reason="";
      try{
        AiFrames.Guard guard=()->{
          if(!visible)historyPriority(c,false);
          if(!visible&&ticket==null||paused(c)||LibraryLock.blocked(c)&&(this!=device||!LibraryLock.newLocal(c))||db.busy()
              ||c.getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE)
            throw new Halt("已暂停");
        };
        long started=SystemClock.elapsedRealtime();
        long limit=ticket==null?started+20000:Math.min(sliceEnd,started+20000);
        int steps=0;
        executing=true;
        reason=load(c,db);
        if(reason.isEmpty() && !paused(c)){
          try(var model=new Device231(new AiLibrary(c))){
            var study=this==learning?new Training23(model.ai):null;
            do{
              guard.check();
              // The other lane queues on this same executor. New captures preempt at
              // work boundaries; ordinary history and lessons take bounded turns.
              if(study==null){
                // Slice boundaries release the model, not the history lane's place in line.
                model.consecutive=burst;
                try{if(!model.step(guard))break;}
                finally{burst=model.consecutive;}
              }else{
                if(!yielded&&device.running&&db.value(Device231.FRESH)>0){
                  yielded=true;
                  break;
                }
                if(!study.step(guard,model))break;
                yielded=false;
              }
              failures=0;
              if(study!=null)changed();
              reason=load(c,db);
              steps++;
              if((study==null?learning:device).running&&(steps>=4||SystemClock.elapsedRealtime()-started>=850))break;
            }while(reason.isEmpty()&&SystemClock.elapsedRealtime()<limit);
          }
        }
      }catch(Halt h){
        reason=load(c,db);
        if(reason.isEmpty())reason=paused(c)?"用户已暂停":"任务已让行";
      }catch(IOException|RuntimeException e){
        reason="处理异常 · "+e.getClass().getSimpleName();
        android.util.Log.e("DFRun",name+" "+reason);
        delay=++failures>=2?-1:3500;
      }finally{
        historyPriority(c,false);
        if(!reason.isEmpty())settleUntil=SystemClock.elapsedRealtime()+2500;
        executing=false;
        if(delay==0&&!reason.isEmpty())delay=reason.equals("下载优先")?1800:reason.equals("任务已让行")?600:30000;
        long wait=delay;String why=reason;
        intake.execute(()->{
          running=false;
          if(this==device&&failures>0)Run240.recoverLocal(db);
          if(this==learning)changed();
          else if(db.value(Rule241.TODO)>0)learning.plan(c,db,0,false);
          Run240.mark(db,name,wait<0?"需处理":why.isEmpty()?"时间片结束":"等待",why,wait);
          // A burst used to spend two persisted schedules per AI yield (backoff and
          // immediate restart), eating the same OS quota as the download receiver.
          // Retain the *current* slice only. afterSave resumes it on the final commit;
          // a failed/long save has no such signal, so return it to the OS once.
          if(wait==0&&ticket!=null&&SystemClock.elapsedRealtime()<sliceEnd){
            plan(c,db,0,true);
            return;
          }
          if("下载优先".equals(why)&&ticket!=null&&SystemClock.elapsedRealtime()<sliceEnd){
            var held=ticket;
            if(!db.busy())plan(c,db,0,true);
            else retry=intake.schedule(()->{
              if(ticket==held)plan(c,db,db.busy()?wait:0,true);
            },wait,TimeUnit.MILLISECONDS);
            return;
          }
          finish();
          if(wait>=0)plan(c,db,wait,true);
          else if(this==learning){
            db.write("UPDATE df_history SET state='暂停',error=? WHERE state='运行'",why);
            db.write("UPDATE df_dry SET state='失败',note=? WHERE state='等待'",why);
            db.write("UPDATE df_study SET state='失败',reason=? WHERE state='运行'",why);
          }
        });
      }
    }
  }
  private static boolean ready(Context c,SharedPreferences p){
    return !LibraryLock.blocked(c)&&enabled(p)&&!p.getBoolean("paused",false)&&(visible||p.getBoolean("background",true));
  }
  private static void plan(Context c,long delay,boolean reset){
    var scheduler=c.getSystemService(JobScheduler.class);
    try{
      // Admission only needs settings and Room. Do not load the dictionaries on every save.
      String provider=current(c);
      var p=c.getSharedPreferences(FILE+"_"+provider,0);
      var idx=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(c));
      if(active==null&&!AiLibrary.SENDING.get())recover(idx);
      if(!enabled(p)||p.getBoolean("paused",false)){
        if(scheduler.getPendingJob(ID)!=null)scheduler.cancel(ID);
        return;
      }
      boolean deep=DS.equals(provider);
      String target=model(deep,p);
      if(!ready(c,p)||active!=null)return;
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
      String route=provider+"/"+target+"/"+p.getLong("epoch",0);
      if(!reset&&recent(pending)&&pending.getExtras().getBoolean("batch")==batch&&route.equals(pending.getExtras().getString("route")))return;
      var extras=delivery();extras.putBoolean("batch",batch);extras.putString("route",route);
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
    idx.db.runInTransaction(()->idx.write("""
      UPDATE ai_state AS s SET status=CASE
        WHEN EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=s.work AND u.provider=s.provider AND u.pending=1) THEN ?1
        WHEN """+" "+AiIndex.UNAPPLIED+"""
          THEN '已结算待复核'
        WHEN status='提取中' THEN '待分析'
        ELSE ?1 END
      WHERE provider<>'本机' AND status IN ('提取中','分析中')
        AND NOT EXISTS (SELECT 1 FROM df_run r WHERE r.work=s.work AND r.generation=s.generation
          AND r.provider=s.provider AND r.lease LIKE ?2 AND r.heartbeat>?3)
      """,AiIndex.UNKNOWN,Run240.PROCESS+"/%",System.currentTimeMillis()-30000));
  }
  @Override public boolean onStopJob(JobParameters p){
    if(p.getJobId()==Training23.JOB||p.getJobId()==LOCAL_JOB){
      var lane=p.getJobId()==LOCAL_JOB?device:learning;
      intake.execute(()->{
        if(!currentDelivery(lane.ticket,p))return;
        lane.ticket=null;lane.service=null;
        Run240.mark(new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(this)),lane.name,"系统中止","stopReason="+p.getStopReason(),0);
      });
    }
    if(currentDelivery(active,p))active=null;
    return true;
  }
  @Override public boolean onStartJob(JobParameters p){
    if(p.getJobId()==Training23.JOB||p.getJobId()==LOCAL_JOB){
      var lane=p.getJobId()==LOCAL_JOB?device:learning;
      intake.execute(()->{
        lane.service=this;
        lane.ticket=p;
        lane.sliceEnd=SystemClock.elapsedRealtime()+20000;
        var db=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(this));
        if(!device.running)Run240.recoverLocal(db);
        Run240.discover(this,db);
        lane.plan(getApplicationContext(),db,0,true);
        if(lane==learning)device.plan(getApplicationContext(),db,0,false);
        else if(!LibraryLock.blocked(this)&&db.value("SELECT 1 FROM ai_state WHERE provider<>'本机' AND status='待分析' LIMIT 1")!=0)
          worker.execute(()->plan(getApplicationContext(),0,false));
      });
      return true;
    }
    active=p;
    worker.execute(()->{
      long delay=0;
      try{delay=runBatch(p);}
      catch(IOException|RuntimeException e){reason(this,"处理异常 · "+e.getClass().getSimpleName());delay=-1;}
      finally{
        long wait=delay;
        var index=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(this));
        if(index.value(Rule241.TODO)>0)learning(this,0);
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
    if(idx.busy())return 1800;
    recover(idx);
    long epoch=ai.prefs.getLong("epoch",0);
    boolean history=job.getExtras().getBoolean("batch");
    var queue=new Queue23(ai);
    long start=SystemClock.elapsedRealtime();
    for(int n=0;n<12&&active==job&&SystemClock.elapsedRealtime()-start<90000;n++){
      if(!ready(this,ai.prefs))break;
      var rows=idx.rows("SELECT *"+NEXT,ai.provider,ai.model());
      if(rows.isEmpty())break;
      var row=rows.get(0);
      if(((long)row.get("history")==1)!=history)break;
      AiFrames.Guard guard=()->{
        if(active!=job||epoch!=ai.prefs.getLong("epoch",0)||!current(this).equals(ai.provider)
            ||!enabled(ai.prefs)||ai.prefs.getBoolean("paused",false)||idx.busy()
            ||!queue.hold(history,queue.conditions()).isEmpty())throw new Halt("已暂停");
      };
      long wait=runItem(ai,row,epoch,guard);
      if(wait!=0)return wait;
    }
    return 0;
  }

  /** One queued item, including claim, settlement, terminal state and retry policy. */
  static long runItem(AiLibrary ai,Map<String,Object> row,long epoch,AiFrames.Guard guard){
    var idx=ai.index;
    long id=(long)row.get("work"),gen=(long)row.get("generation");
    String error;
    String detail="";
    long began=SystemClock.elapsedRealtime();
    Batch batch=null;
    try{
      guard.check();
      if(idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",id)>0)
        throw new Halt("已忽略");
      batch=new Batch(ai,row,epoch,guard);
      batch.process();
      idx.write("INSERT OR REPLACE INTO df_elapsed SELECT work,? FROM ai_state WHERE work=? AND generation=? AND provider=?",SystemClock.elapsedRealtime()-began,id,gen,ai.provider);
      return 0;
    }catch(AlreadyClaimed e){return 0;}
    catch(Halt h){error=h.getMessage();detail=h.code;}
    catch(FileNotFoundException e){error="本地文件不可访问";}
    catch(android.database.sqlite.SQLiteException e){
      if(idx.value("SELECT 1 FROM ai_state s WHERE s.work=? AND s.provider=? AND s.generation=? AND "+AiIndex.UNAPPLIED,id,ai.provider,gen)>0){
        error="已结算待复核";detail="BILLED_DB_"+e.getClass().getSimpleName();
      }else if(idx.value("SELECT 1 FROM ai_usage WHERE work=? AND provider=? AND pending=1",id,ai.provider)>0){
        error=AiIndex.UNKNOWN;detail="SETTLEMENT_DB_"+e.getClass().getSimpleName();
      }else{error="数据库写入失败";detail=e.getClass().getSimpleName();}
    }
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
      idx.write("UPDATE ai_state SET status=?,tries=tries+? WHERE work=? AND generation=? AND provider=? AND status IN ('提取中','分析中')",status,retry?1:0,id,gen,ai.provider);
      if(idx.value("SELECT changes()")>0&&!paused)new Queue23(ai).failure(id,gen,status,code,done,"从已结算批次之后继续");
    });
    if(paused)return 60000;
    if(retry)return 60000L*(1+(long)row.get("tries"));
    if(!Set.of("已忽略","批次配置已改变，请重新复核","素材已变化，请重新复核","信息不足","文件权限失效","已结算待复核","空白画面，未提交","静态图解码失败","动态轨解码失败","图片编码失败","读取权限失效","媒体轨道或序号不明","抽帧失败","抽帧无有效画面","本地文件不可访问","模型拒绝","输出截断","响应格式不符").contains(status)){
      ai.prefs.edit().putBoolean("paused",true).putString("reason",status).commit();
      return -1;
    }
    return 0;
  }

  private static final class AlreadyClaimed extends IOException {}
  static final class Batch {
    final AiLibrary ai;
    final AiIndex index;
    final long id,gen,epoch;
    final AiFrames.Guard guard;
    final Run240 claim;
    final boolean adult;
    final ObjectNode saved;
    final ArrayNode hits,frames=json.createArrayNode();
    final List<String> images=new ArrayList<>();
    final Map<String,String> points=new HashMap<>();
    int count,previewCount;
    final long previewEpoch;
    Batch(AiLibrary ai,Map<String,Object> row,long epoch,AiFrames.Guard guard)throws IOException{
      this.ai=ai;this.epoch=epoch;
      index=ai.index;
      previewEpoch=PreviewJob.prefs(ai.context).getLong("previewEpoch",0);
      id=(long)row.get("work");gen=(long)row.get("generation");
      if("提取中".equals(row.get("status"))){claim=null;this.guard=guard;}
      else{
        claim=new Run240(index,id,gen,ai.provider);
        if(!claim.claim(ai.precision()))throw new AlreadyClaimed();
        this.guard=()->{
          guard.check();
          if(!claim.owns())throw new Halt("已暂停");
        };
      }
      adult=ReviewScope.allowed(ai,id);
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
      var only=AiFrames.outstanding(ai,id,saved);
      if(saved.path("repair").asBoolean()&&only.isEmpty())throw new Halt("素材已变化，请重新复核");
      count=saved.path("base").asInt();
      var gaps=new LinkedHashMap<String,String>();
      String scope=FramePair.collect(ai,id,precision,false,ai.prefs.getBoolean("fromPreview",false),guard,this::add,only,gaps);
      if(count<saved.path("cursor").asInt())throw new Halt("素材已变化，请重新复核");
      flush();
      var paid=saved.withObject("paidTracks");
      for(var batch:saved.path("batches"))for(var f:batch.path("frames")){
        String track=f.path("track").asText();
        if(track.equals("still")||track.equals("frame"))paid.put(f.path("item").asLong()+(track.equals("still")?":still":":motion"),1);
      }
      gaps.keySet().forEach(paid::remove);
      saved.remove("repair");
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
        if(claim!=null&&!claim.owns())return;
        if(index.value("SELECT generation FROM ai_state WHERE work=? AND provider=? AND status='提取中'",id,ai.provider)!=gen||!ai.version().equals(revision)||!current(ai.context).equals(ai.provider)||ai.prefs.getLong("epoch",0)!=epoch)return;
        if(count>previewCount){
          // Accepted batches already have an atomic checkpoint and indexed evidence.
          long stamp=System.currentTimeMillis();
          index.write("""
              INSERT INTO df_profile SELECT id,?,?,coalesce(sourceKey,''),?,?,? FROM library_works WHERE id=?
              ON CONFLICT(work) DO UPDATE SET features=excluded.features,fingerprint=excluded.fingerprint,
                source=excluded.source,stamp=excluded.stamp,partial=excluded.partial,candidates=excluded.candidates
              WHERE json_extract(features,'$.pipeline') IS NULL AND (partial<>0 OR excluded.partial=0)
              """,vector.toString(),fingerprint,stamp,partial||precision.equals("经济")?1:0,saved.path("candidates").size(),id);
          if(index.value("SELECT changes()")>0){
            if(vector.has("embedding"))VisualIndex.store(index,id,stamp,vector);
            local.persist(id,predictions,revision,0);
          }else index.write("UPDATE df_profile SET candidates=? WHERE work=?",saved.path("candidates").size(),id);
        }
        index.write("DELETE FROM df_audit WHERE work=?",id);
        index.write("INSERT OR REPLACE INTO ai_review VALUES(?,?,?,?)",id,gen,revision,payload);
        index.write("DELETE FROM df_issue WHERE work=? AND provider=?",id,ai.provider);
        if(!gaps.isEmpty())new Queue23(ai).failure(id,gen,saved.path("gaps").asText(),"TRACK",finished(),"仅重试缺失轨道");
        index.write("UPDATE ai_state SET summary=?,status=?,version=?,checkpoint=? WHERE work=? AND generation=? AND provider=?",
          (previewCount>0?"预览补充 · "+previewCount+"/"+count+" 帧 · ":"")+saved.path("summary").asText(),partial?"部分完成":"完成",revision,partial?saved.toString():"",id,gen,ai.provider);
      });
    }
    int encoded;
    void add(com.hhst.dydownloader.db.ResourceEntity row,int slot,long ms,String track,FramePair.Source source)throws IOException{
      byte[] jpeg=source.jpeg();
      String anchor=row.id+":"+ms+":"+track+":"+java.util.Arrays.hashCode(jpeg);
      // A motion track may have delivered a paid prefix before the decoder stopped.
      // Only suppress frames from previous completed passes, not the current recovery cursor.
      for(int i=0;i<saved.path("base").asInt();i++)
        if(anchor.equals(saved.path("anchors").path(i).asText()))return;
      if(track.equals("preview")){previewCount++;saved.put("preview",true);}
      if(count<saved.path("cursor").asInt()){
        if(!anchor.equals(saved.path("anchors").path(count++).asText()))throw new Halt("素材已变化，请重新复核");
        return;
      }
      int bytes=4*((jpeg.length+2)/3);
      if(Quote23.split(images.size(),encoded+bytes,frames.path(0).path("track").asText(),track))flush();
      if(!track.equals("preview"))Local23.sample(saved,source.palette(),row.id,ms);
      saved.withArray("anchors").add(anchor);
      points.put("f"+(count+1),row.id+":"+source.anchor());
      frames.addObject().put("id","f"+(++count)).put("point",points.get("f"+count)).put("item",row.id).put("slot",slot).put("timeMs",ms).put("track",track);
      if(ai.prefs.getBoolean("observe241",false)&&track.equals("frame")){
        var window=source.window();
        ((ObjectNode)frames.get(frames.size()-1)).put("shot",window.path("shot").asLong(-1))
            .put("moving",Movement240.ordered(window));
      }
      images.add(Base64.getEncoder().encodeToString(jpeg));encoded+=bytes;
    }
    static int insertChecked(AiIndex index,long id,boolean deep,Map<String,String> points,JsonNode data){
      int n=0;
      for(var hit:data.path("hits")){
          if(hit.path("candidate").asBoolean()||!"present".equals(hit.path("verdict").asText())||AiRules.contradiction(hit.path("tag").asText(),hit.path("basis").asText()))continue;
          String tag=hit.path("tag").asText(),point=points.get(hit.path("id").asText());
          if(point==null||index.value("SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,tag)>0)continue;
          String key=(hit.path("sequence").asBoolean()?"seq:":"")+(deep?"deep1:":"open1:")+point;
          index.write("""
              INSERT INTO ai_hit(work,item,slot,atMs,manual,tag,frame,basis) VALUES(?,?,?,?,0,?,?,?)
              ON CONFLICT(work,tag,frame) DO UPDATE SET basis=excluded.basis,slot=excluded.slot WHERE manual=0
              """,id,hit.path("item").asLong(),hit.path("slot").asInt(),hit.path("timeMs").asLong(),tag,key,hit.path("basis").asText());
          n+=index.value("SELECT changes()");
      }
      return n;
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
          for(var t:data.path("negative"))if(tag.equals(t.path("tag").asText())&&f.path("id").equals(t.path("id")))exists=true;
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
      if(data.has("observations"))batch.set("observations",data.get("observations"));
      batch.put("accepted",data.path("hits").size()).put("discarded",data.path("partial").asInt()).put("negative",data.path("excluded").size());
      String caption=data.path("summary").asText();
      if(caption.isBlank())caption=data.path("hits").isEmpty()?"未发现有充分依据的标签":"已保存画面依据，服务未返回文字描述";
      if(data.path("hits").isEmpty()&&data.path("partial").asInt()>0)caption+=" · 已保留描述，标签依据未通过校验";
      String summary=(saved.path("summary").asText()+" "+caption).trim();
      saved.put("cursor",count).put("summary",summary.substring(0,Math.min(summary.length(),1600)));
      boolean committed=index.db.runInTransaction(()->{
        if(claim!=null&&!claim.owns())return false;
        if(!current(ai.context).equals(ai.provider)||ai.prefs.getLong("epoch",0)!=epoch||!ai.version().equals(saved.path("version").asText()))return false;
        index.write("UPDATE ai_state SET checkpoint=?,summary=?,status='提取中' WHERE work=? AND generation=? AND provider=? AND status IN ('提取中','分析中')",saved.toString(),saved.path("summary").asText(),id,gen,ai.provider);
        if(index.value("SELECT changes()")==0)return false;
        if(!"preview".equals(frames.path(0).path("track").asText()))insertChecked(index,id,ai.deep,points,data);
        index.write("UPDATE df_run SET frames=?,heartbeat=?,stage='本批已保存' WHERE work=? AND generation=? AND provider=?",
            count,System.currentTimeMillis(),id,gen,ai.provider);
        return true;
      });
      // send() has already settled this request. A revoked or changed
      // authorization must not put this same batch back on the send queue.
      if(!committed)throw new Halt("已结算待复核","BILLED_CHANGED");
      if(PreviewJob.keep(ai.context))for(int i=0;i<frames.size();i++){
        var f=frames.get(i);
        boolean matched=false;
        for(var h:data.path("hits"))if(h.get("id").equals(f.get("id"))){matched=true;break;}
        if(!matched||f.path("track").asText().equals("preview"))continue;
        long item=f.path("item").asLong(),ms=f.path("timeMs").asLong();
        if(PreviewJob.has(index,item,ms))continue;
        var row=index.db.resourceDao().getById(item);
        if(row!=null&&index.value("SELECT generation FROM ai_state WHERE work=? AND provider=?",id,ai.provider)==gen)
          PreviewJob.put(ai.context,row,ms,0,Base64.getDecoder().decode(images.get(i)),previewEpoch,true);
      }
      frames.removeAll();images.clear();points.clear();encoded=0;
    }
  }
}
