package com.hhst.dydownloader.library;

import android.app.job.*;
import android.content.*;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.os.*;
import com.hhst.dydownloader.db.*;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Only temporary pins live here. Finished preview data belongs to the app-private Room database. */
public final class PreviewJob extends JobService {
  static final int ID=210046;
  private static ThreadPoolExecutor serial(String name){
    return new ThreadPoolExecutor(0,1,6,TimeUnit.SECONDS,new LinkedBlockingQueue<>(),r->new Thread(()->{
      android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);r.run();
    },name));
  }
  private static final ThreadPoolExecutor worker=serial("df-preview");
  private static final ThreadPoolExecutor writer=serial("df-poster");
  static SharedPreferences prefs(Context c){return BridgeSettings.prefs(c);}
  static boolean keep(Context c){return prefs(c).getBoolean("keepOriginals",false)||prefs(c).getBoolean("previews",true);}
  private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"preview-inbox");}
  private static final Object gate=new Object();
  private static volatile JobParameters active;
  private static final Set<java.util.function.Consumer<Set<String>>> observers=new CopyOnWriteArraySet<>();
  static void observe(java.util.function.Consumer<Set<String>> changed,boolean enabled){
    if(enabled)observers.add(changed);else observers.remove(changed);
  }
  private static void publish(List<Preview> frames){
    if(frames.isEmpty()||observers.isEmpty())return;
    var changes=new LinkedHashSet<String>();
    changes.add("preview_frames");
    for(var frame:frames){
      changes.add("preview:"+frame.source.id);
      if(frame.source.parentId>0)changes.add("preview:"+frame.source.parentId);
    }
    for(var observer:observers)observer.accept(changes);
  }
  static void warn(Context c,String reason){prefs(c).edit().putString("previewWarning",reason).apply();}
  public static void saved(Context c,Map<String,File> files){
    Context app=c.getApplicationContext();
    if(files.isEmpty()||!keep(app))return;
    File root=dir(app);
    try{
      root.mkdirs();
      var rootPath=new File(app.getFilesDir(),"download-staging").getCanonicalFile().toPath();
      for(var e:files.entrySet()){
        String name=UUID.randomUUID().toString();
        File pin=new File(root,name);
        if(e.getValue()!=null&&e.getValue().isFile()){
          // After publication the queue discards this private staging tree. Transfer ownership
          // with a same-filesystem rename. Never move a gallery file or a retained original.
          var source=e.getValue();
          if(!source.getCanonicalFile().toPath().startsWith(rootPath)||!source.renameTo(pin))
            warn(app,"暂存交接未完成，将从相册或副本取图");
        }
        var temp=new File(root,name+".tmp");
        try{
          Files.write(temp.toPath(),e.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
          Files.move(temp.toPath(),new File(root,name+".ref").toPath(),StandardCopyOption.ATOMIC_MOVE);
        }catch(IOException failure){
          temp.delete();pin.delete();warn(app,"暂存空间不足，请重新补存预览");
        }
      }
      resume(app);
    }catch(IOException|RuntimeException failure){warn(app,"预览待补存，请检查空间");}
  }
  static void schedule(Context c){
    if(!keep(c))return;
    var p=prefs(c);
    var scheduler=c.getSystemService(JobScheduler.class);
    if(active!=null||scheduler.getPendingJob(ID)!=null)return;
    boolean staged=incoming(c);
    if(!staged&&!backfill(p))return;
    var delivery=new PersistableBundle();
    delivery.putLong("run",System.nanoTime());
    var job=new JobInfo.Builder(ID,new ComponentName(c,PreviewJob.class)).setPersisted(true)
          .setExtras(delivery).setRequiresBatteryNotLow(true)
        // Staged sources are already pinned. Coalesce consecutive saves before opening a decoder.
        .setMinimumLatency(staged?1200:0)
        .setBackoffCriteria(15000,JobInfo.BACKOFF_POLICY_LINEAR).build();
    if(scheduler.schedule(job)!=JobScheduler.RESULT_SUCCESS)warn(c,"未能调度，请重新打开媒体库");
  }
  static boolean backfill(SharedPreferences p){
    return p.getBoolean("backfill",false)&&!p.getBoolean("previewPaused",false);
  }
  private static void pauseForSpace(Context c){
    prefs(c).edit().putBoolean("previewPaused",true).putString("previewWarning","空间不足，释放空间后可继续补存").apply();
  }
  // A deferred system job can still be pending long after a foreground download
  // finishes. Recheck once on yielding, then rely on persisted OS backoff or a
  // download-complete/UI lifecycle event. Never keep an idle service alive.
  private static final Handler main=new Handler(Looper.getMainLooper());
  private static Runnable wake;
  private static void recheck(Context c){
    synchronized(gate){
      if(wake!=null)return;
      wake=()->{
        synchronized(gate){wake=null;}
        if(keep(c)&&(incoming(c)||backfill(prefs(c))))resume(c,false);
      };
      main.postDelayed(wake,1800);
    }
  }
  static void resume(Context c){resume(c,true);}
  private static void resume(Context c,boolean first){
    Context app=c.getApplicationContext();
    worker.execute(()->{
      if(!keep(app))return;
      // One executor for the foreground and OS deliveries. A deferred job remains
      // the recovery ticket, but its backoff never blocks an explicit foreground scan.
      try{schedule(app);}
      catch(IllegalStateException|SecurityException e){warn(app,"系统暂不允许后台补存，保持应用打开可继续");}
      var p=prefs(app);
      if(active!=null||!AnalysisJob.foreground()||!backfill(p))return;
      try{
        if(fill(app,null,p.getLong("previewEpoch",0))&&first)recheck(app);
      }catch(android.database.sqlite.SQLiteFullException e){pauseForSpace(app);}
      catch(RuntimeException e){warn(app,"预览中断 · "+e.getClass().getSimpleName());}
      if(active==null&&!backfill(p)&&!incoming(app))
        app.getSystemService(JobScheduler.class).cancel(ID);
    });
  }
  private static boolean incoming(Context c){
    var refs=dir(c).list((d,n)->n.endsWith(".ref"));
    return refs!=null&&refs.length>0;
  }
  @Override public boolean onStopJob(JobParameters params){
    var owner=active;
    // Android delivers another parcel of JobParameters on stop.
    if(owner!=null&&owner.getExtras().getLong("run")==params.getExtras().getLong("run"))active=null;
    return keep(this)&&(incoming(this)||backfill(prefs(this)));
  }
  @Override public boolean onStartJob(JobParameters params){
    active=params;
    worker.execute(()->{
      boolean again=false;
      try{again=drain(params);}
      catch(android.database.sqlite.SQLiteFullException e){pauseForSpace(this);}
      catch(RuntimeException e){again=true;warn(this,"预览中断 · "+e.getClass().getSimpleName());}
      finally{
        boolean retry=again;
        getMainExecutor().execute(()->{
          if(active!=params)return;
          active=null;jobFinished(params,retry);
          if(!retry)resume(this);
          if(keep(this)&&(incoming(this)||backfill(prefs(this))))recheck(getApplicationContext());
        });
      }
    });
    return true;
  }
  private boolean drain(JobParameters job){
    var p=prefs(this);
    if(!keep(this))return false;
    var idx=new AiIndex(AppDatabase.getDatabase(this));
    var dao=idx.db.resourceDao();
    long epoch=p.getLong("previewEpoch",0);
    var inbox=dir(this);
    var entries=inbox.listFiles(f->f.getName().endsWith(".ref"));
    var orphaned=inbox.listFiles(f->(f.getName().length()==36||f.getName().endsWith(".tmp"))&&System.currentTimeMillis()-f.lastModified()>600000&&!new File(inbox,f.getName()+".ref").exists());
    if(orphaned!=null)for(var orphan:orphaned)orphan.delete();
    if(entries!=null)for(var entry:entries){
      if(active!=job||!keep(this))return false;
      if(idx.busy()||hot(this))return true;
      boolean finished=true;
      File pin=new File(inbox,entry.getName().substring(0,36));
      try{
        String ref=new String(Files.readAllBytes(entry.toPath()),java.nio.charset.StandardCharsets.UTF_8);
        long id=idx.value("SELECT id FROM resources WHERE downloadPath=? ORDER BY parentId DESC LIMIT 1",ref);
        if(id>0){
          var row=dao.getById(id);
          if(row!=null&&ref.equals(row.downloadPath)){
            finished=generate(this,idx,job,row,pin,epoch,false,null)!=Result.YIELD;
            if(!finished)return true; // Preserve both files until the next job resumes.
          }
        }
      }catch(IOException|RuntimeException e){warn(this,"部分预览未生成，可重新关联或补存 · "+e.getClass().getSimpleName());}
      finally{if(finished){pin.delete();entry.delete();}}
    }
    return fill(this,job,epoch);
  }
  private static boolean owns(Context c,JobParameters job,long epoch){
    // Both deliveries share the same serial worker. A scheduled delivery
    // waits behind the current file instead of aborting a foreground decode.
    return (job==null?AnalysisJob.foreground():active==job)&&keep(c)
        &&prefs(c).getLong("previewEpoch",0)==epoch;
  }
  private static boolean hot(Context c){
    return c.getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE;
  }
  private static boolean fill(Context c,JobParameters job,long epoch){
    var p=prefs(c);
    if(!backfill(p)||!owns(c,job,epoch))return false;
    var idx=new AiIndex(AppDatabase.getDatabase(c));
    var library=idx.db.libraryDao();
    long cursor=p.getLong("previewCursor",0),done=p.getLong("previewDone",0);
    int saved=p.getInt("previewAdded",0),skipped=p.getInt("previewSkipped",0);
    // Preferences are a throttled UI snapshot. A crash can leave them a batch
    // behind the images. Only an explicit new scan changes the run identifier.
    long run=p.getLong("previewRun",0);
    idx.write("CREATE TABLE IF NOT EXISTS preview_checkpoint(id INTEGER PRIMARY KEY,run INTEGER,lastId INTEGER,done INTEGER,added INTEGER,skipped INTEGER)");
    try(var r=idx.db.query("SELECT lastId,done,added,skipped FROM preview_checkpoint WHERE id=1 AND run=? AND done>?",new Object[]{run,done})){
      if(r.moveToFirst()){
        cursor=r.getLong(0);done=r.getLong(1);saved=r.getInt(2);skipped=r.getInt(3);
      }
    }
    idx.write("CREATE TABLE IF NOT EXISTS preview_problem(item INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,missing INTEGER NOT NULL,reason TEXT NOT NULL)");
    idx.write("CREATE TABLE IF NOT EXISTS preview_checked(item INTEGER REFERENCES resources(id) ON DELETE CASCADE,atMs INTEGER,crc INTEGER,PRIMARY KEY(item,atMs))");
    boolean retry=p.getBoolean("previewRetry",false);
    long total=done+(retry?idx.value("SELECT count(*) FROM preview_problem WHERE item>?",cursor):library.previewCount(cursor));
    boolean force=p.getBoolean("forcePreview",false);
    long tick=SystemClock.elapsedRealtime(),until=tick+60000;
    String wait="";
    boolean complete=false;
    var batch=new FrameBatch(c,idx,epoch,run);
    try{
      while(owns(c,job,epoch)&&backfill(p)){
        wait=AnalysisJob.pressure(c,idx);
        if(!wait.isEmpty())return true;
        List<ResourceEntity> rows;
        if(retry){
          rows=new ArrayList<>();
          for(var item:idx.rows("SELECT item FROM preview_problem WHERE item>? ORDER BY item LIMIT 64",cursor)){
            var row=idx.db.resourceDao().getById((long)item.get("item"));
            if(row!=null)rows.add(row);
          }
        }else rows=library.previewPage(cursor);
        if(rows.isEmpty()){complete=true;break;}
        for(var row:rows){
          if(job==null&&active!=null)return false;
          if(!owns(c,job,epoch)||!backfill(p))return false;
          if(idx.busy()||hot(c)){wait=idx.busy()?"下载优先":"等待降温";return true;}
          try{
            var result=generate(c,idx,job,row,null,epoch,force,batch);
            if(result==Result.YIELD){
              wait=AnalysisJob.pressure(c,idx);
              return owns(c,job,epoch)&&backfill(p);
            }
            if(result==Result.WRITTEN)saved++;
            if(retry)batch.prune.add(()->idx.write("DELETE FROM preview_problem WHERE item=?",row.id));
          }catch(IOException|SecurityException|IllegalArgumentException e){
            skipped++;
            String reason=e instanceof SecurityException?"读取权限不足":e instanceof FileNotFoundException?
                "原件或副本不可读":e instanceof LocalImage.UnsupportedFormat?"暂不支持此图片格式":"读取或解码失败";
            boolean absent=e instanceof FileNotFoundException||e instanceof SecurityException;
            batch.prune.add(()->idx.write("INSERT OR REPLACE INTO preview_problem SELECT id,?,? FROM resources WHERE id=? AND createTime=? AND downloadPath IS ?",
                absent?1:0,reason,row.id,row.createTime,row.downloadPath));
            if(p.getLong("previewEpoch",0)==epoch)warn(c,reason+"。可在作品详情重新关联原件后补存。");
          }
          cursor=row.id;done++;
          long now=SystemClock.elapsedRealtime();
          boolean publish=now-tick>=450||done%32==0;
          if(publish||batch.rows.size()>=8||batch.bytes>=512*1024)batch.flush(cursor,done,saved,skipped);
          if(publish){
            checkpoint(p,epoch,cursor,done,total,saved,skipped,false,"");tick=now;
            if(job!=null&&now>=until)return false;
            // A deferred inbox delivery must not strand an explicit scan at row 32.
            // Only an active job takes ownership at the next file boundary.
            if(job!=null&&incoming(c))return false;
          }
        }
      }
      return false;
    }finally{
      if(!batch.failed){
        batch.flush(cursor,done,saved,skipped);
        checkpoint(p,epoch,cursor,done,total,saved,skipped,complete,wait);
      }
    }
  }
  private static void checkpoint(SharedPreferences p,long epoch,long cursor,long done,long total,
                                 int saved,int skipped,boolean complete,String wait){
    synchronized(gate){
      if(p.getLong("previewEpoch",0)!=epoch)return;
      var edit=p.edit().putLong("previewCursor",cursor).putLong("previewDone",done)
          .putLong("previewTotal",complete?done:Math.max(total,done)).putInt("previewAdded",saved)
          .putInt("previewSkipped",skipped).putString("previewWait",wait);
      if(complete)edit.putBoolean("previewFinished",true).putBoolean("backfill",false).putBoolean("forcePreview",false);
      edit.apply();
    }
  }
  private enum Result { EXISTING, WRITTEN, YIELD }

  // A packaged live photo and its retained components are one logical item.
  // Try the package for just the missing track, preserving previews of the other one.
  private static Result generate(Context c,AiIndex idx,JobParameters job,ResourceEntity row,File pin,long epoch,boolean force,FrameBatch batch)throws IOException{
    // A missing URI can still have valid frames or a paired live-photo source.
    // Only decide that the source is missing after checking both.
    if(pin!=null&&pin.isFile()){
      String sample=LibraryCopies.sample(pin);
      synchronized(gate){
        if(!keep(c)||epoch!=prefs(c).getLong("previewEpoch",0))return Result.YIELD;
        idx.write("INSERT OR IGNORE INTO df_source_sample SELECT id,? FROM resources WHERE id=? AND downloadPath=? AND createTime=?",sample,row.id,row.downloadPath,row.createTime);
      }
    }
    boolean still=row.type!=CardType.VIDEO,video=!still;
    var dao=idx.db.resourceDao();
    if(SourceKeyUtils.liveIndex(row.sourceKey)>=0){
      // Original tracks get their own turn in the page (or download inbox).
      var image=dao.getByParentIdAndSourceKey(row.parentId,row.platform,row.sourceKey.replace("#live:","#still-original:"));
      var clip=dao.getByParentIdAndSourceKey(row.parentId,row.platform,row.sourceKey.replace("#live:","#motion-original:"));
      // Children with a missing URI also get their own turn, with package fallback.
      still=image==null;video=clip==null;
    }
    try{
      return tracks(c,idx,job,row,pin,epoch,force,still,video,batch);
    }catch(IOException|IllegalArgumentException|SecurityException missing){
      if(!LibraryCopies.extra(row)||row.parentId==0)throw missing;
      var pair=dao.getByParentIdAndSourceKey(row.parentId,row.platform,
          row.sourceKey.replace("#still-original:","#live:").replace("#motion-original:","#live:"));
      if(pair==null)throw missing;
      return tracks(c,idx,job,pair,null,epoch,force,still,video,batch);
    }
  }
  // Only probe previously unseen bytes. A stale timestamp or nonempty damaged
  // image is not a cover. Do not re-decode the library on every repair.
  private static Set<Long> verified(AiIndex idx,long item,FrameBatch batch){
    Set<Long> valid=new HashSet<>();
    try(var r=idx.db.query("""
        SELECT p.atMs,p.image,c.crc FROM preview_frames p LEFT JOIN preview_checked c
          ON p.item=c.item AND p.atMs=c.atMs WHERE p.item=? AND (p.atMs=-1 OR (p.atMs>=0 AND p.evidence=0))
        """,new Object[]{item})){
      while(r.moveToNext()){
        long at=r.getLong(0);byte[] data=r.getBlob(1);
        var digest=new java.util.zip.CRC32();digest.update(data);
        long crc=digest.getValue();
        if(r.isNull(2)||r.getLong(2)!=crc){
          var options=new BitmapFactory.Options();options.inSampleSize=8;
          var decoded=BitmapFactory.decodeByteArray(data,0,data.length,options);
          if(decoded==null)continue;
          decoded.recycle();
          batch.prune.add(()->idx.write("INSERT OR REPLACE INTO preview_checked SELECT item,atMs,? FROM preview_frames WHERE item=? AND atMs=?",crc,item,at));
        }
        valid.add(at);
      }
    }
    return valid;
  }
  private static Result tracks(Context c,AiIndex idx,JobParameters job,ResourceEntity row,File pin,
                               long epoch,boolean force,boolean still,boolean video,FrameBatch batch)throws IOException{
    int limit=prefs(c).getInt("previewCount",4);
    if(!still&&!video)return Result.EXISTING;
    var valid=batch!=null&&!force?verified(idx,row.id,batch):null;
    if(!force){
      if(still&&(valid!=null?valid.contains(-1L):has(idx,row.id,-1)))still=false;
      if(video&&(valid!=null?valid.stream().filter(ms->ms>=0).count():
          idx.value("SELECT count(*) FROM preview_frames WHERE item=? AND atMs>=0 AND evidence=0 AND length(image)>0",row.id))>=limit)video=false;
    }
    if(!still&&!video)return Result.EXISTING;
    String path=pin!=null&&pin.isFile()?pin.getAbsolutePath():LibraryCopies.resolve(c,row);
    if(path==null||path.isBlank()||StorageReferenceUtils.isRemoteReference(path))throw new FileNotFoundException();
    try{
      return decode(c,idx,job,row,path,epoch,force,still,video,batch,limit,valid);
    }catch(InterruptedIOException|WriteFailure e){throw e;}
    catch(IOException|IllegalArgumentException|SecurityException e){
      // A damaged retained copy must not mask a readable gallery original.
      String original=row.downloadPath;
      if(original==null||original.isBlank()||original.equals(path)||StorageReferenceUtils.isRemoteReference(original))throw e;
      return decode(c,idx,job,row,original,epoch,force,still,video,batch,limit,valid);
    }
  }
  private static Result decode(Context c,AiIndex idx,JobParameters job,ResourceEntity row,String path,
                               long epoch,boolean force,boolean still,boolean video,FrameBatch batch,int limit,Set<Long> valid)throws IOException{
    if(still)save(c,row,-1,0,LocalImage.decode(c,path,640),epoch,batch);
    if(!video)return Result.WRITTEN;
    try(var r=AiFrames.open(c,row,path)){
      long length=Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
      if(length<=0)throw new IOException("视频时长不可用");
      var times=new ArrayList<Long>(limit);
      var missing=new ArrayDeque<Long>(limit);
      for(int i=0;i<limit;i++){
        long at=length*(2*i+1)/(limit*2);
        times.add(at);
        if(force||!(valid!=null?valid.contains(at):has(idx,row.id,at)))missing.add(at);
      }
      AiFrames.Guard guard=()->{
        if(!owns(c,job,epoch)||idx.busy()||hot(c)||batch!=null&&!backfill(prefs(c)))
          throw new InterruptedIOException();
      };
      try{
        guard.check();
        var bounds=missing.isEmpty()?null:AiFrames.bounds(r,560);
        try(var posters=new PosterWriter(c,row,length,epoch,batch)){
          if(batch!=null&&missing.size()>=3&&length<=15000){
            // Keep the first poster. Its displayed size includes non-square pixels
            // and container crop metadata which are not in the coded frame size.
            var first=AiFrames.frame(r,missing.element(),bounds);
            int width=first.getWidth(),height=first.getHeight();
            posters.next(missing.remove(),first);
            try{
              // The retriever already adjusted the aspect (e.g. anamorphic
              // pixels). Do not reopen the track to reject it a second time.
              if(width==bounds.width()&&height==bounds.height())
                AdaptiveFrames.posters(c,row,path,missing.stream().mapToLong(Long::longValue).toArray(),width,height,guard,bitmap->{
                posters.next(missing.element(),bitmap);
                missing.remove();
              });
            }catch(InterruptedIOException e){return Result.YIELD;}
            catch(WriteFailure e){throw e;}
            catch(IOException codec){
              // A system retriever can read tracks whose codec has no YUV output.
              // Only ask it for the frames the sequential decoder did not supply.
              android.util.Log.d("PreviewJob","转系统抽帧 · "+codec.getClass().getSimpleName());
            }
          }
          for(long at:missing){
            guard.check();
            posters.next(at,AiFrames.frame(r,at,bounds));
          }
        }
      }catch(InterruptedIOException e){return Result.YIELD;}
      if(force){
        if(!owns(c,job,epoch))return Result.YIELD;
        batch.prune.add(()->idx.write("DELETE FROM preview_frames WHERE item="+row.id+" AND evidence=0 AND atMs>=0 AND NOT EXISTS (SELECT 1 FROM ai_hit a WHERE a.item=preview_frames.item AND a.atMs=preview_frames.atMs) AND atMs NOT IN ("+AiIndex.marks(times.size())+")",times.toArray()));
      }
    }
    return Result.WRITTEN;
  }
  private record Preview(ResourceEntity source,long ms,long duration,byte[] data,boolean evidence){
    void write(AiIndex idx){
      idx.write("INSERT OR REPLACE INTO preview_frames(item,atMs,duration,evidence,image) SELECT id,?,?,?,? FROM resources WHERE id=? AND downloadPath IS ? AND createTime=? AND sizeBytes=? AND sourceKey IS ?",
          ms,duration,evidence?1:0,data,source.id,source.downloadPath,source.createTime,source.sizeBytes,source.sourceKey);
    }
  }
  // Do not hold Room's writer during file I/O, decoding or compression.
  // Checkpoints only advance after these bounded writes have committed.
  private static final class FrameBatch {
    final Context c;
    final AiIndex idx;
    final long epoch,run;
    final List<Preview> rows=new ArrayList<>(8);
    final List<Runnable> prune=new ArrayList<>();
    int bytes;
    boolean failed;
    FrameBatch(Context c,AiIndex idx,long epoch,long run){this.c=c;this.idx=idx;this.epoch=epoch;this.run=run;}
    void add(Preview row){rows.add(row);bytes+=row.data.length;}
    void flush(long cursor,long done,int saved,int skipped){
      if(rows.isEmpty()&&prune.isEmpty())return;
      synchronized(gate){
        var p=prefs(c);
        if(epoch==p.getLong("previewEpoch",0)&&keep(c)){
          failed=true;
          idx.db.runInTransaction(()->{
            for(var row:rows)row.write(idx);
            for(var action:prune)action.run();
            idx.write("INSERT OR REPLACE INTO preview_checkpoint(id,run,lastId,done,added,skipped) VALUES(1,?,?,?,?,?)",run,cursor,done,saved,skipped);
          });
          failed=false;
          publish(rows);
        }
      }
      rows.clear();prune.clear();bytes=0;
    }
  }
  static void save(Context c,ResourceEntity row,long ms,long duration,Bitmap bitmap,long epoch)throws IOException{
    save(c,row,ms,duration,bitmap,epoch,null);
  }
  private static final class WriteFailure extends IOException {
    WriteFailure(Throwable cause){super("预览压缩失败",cause);}
  }
  // While the retriever decodes frame N+1, encode N at background priority.
  // One outstanding bitmap at most. Only the caller touches Room and the
  // checkpoint. Individual downloads never start this extra thread.
  private static final class PosterWriter implements Closeable {
    final Context c;
    final ResourceEntity row;
    final long duration,epoch;
    final FrameBatch batch;
    Future<Preview> pending;
    PosterWriter(Context c,ResourceEntity row,long duration,long epoch,FrameBatch batch){
      this.c=c;this.row=row;this.duration=duration;this.epoch=epoch;this.batch=batch;
    }
    void next(long at,Bitmap b)throws IOException{
      if(batch==null){save(c,row,at,duration,b,epoch);return;}
      try{
        drain();
        pending=writer.submit(()->new Preview(row,at,duration,compress(c,b),false));
      }catch(IOException|RuntimeException e){b.recycle();throw e;}
    }
    private void drain()throws IOException{
      if(pending==null)return;
      try{batch.add(pending.get());}
      catch(InterruptedException e){
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("补图暂停");
      }catch(ExecutionException e){
        if(e.getCause() instanceof Error fatal)throw fatal;
        throw new WriteFailure(e.getCause());
      }finally{pending=null;}
    }
    public void close()throws IOException{drain();}
  }
  private static byte[] compress(Context c,Bitmap bitmap)throws IOException{
    var buf=new ByteArrayOutputStream(16384);
    try{
      if(!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY,prefs(c).getInt("previewQuality",78),buf))
        throw new IOException("预览压缩失败");
      return buf.toByteArray();
    }finally{bitmap.recycle();}
  }
  private static void save(Context c,ResourceEntity row,long ms,long duration,Bitmap bitmap,long epoch,FrameBatch batch)throws IOException{
    var data=compress(c,bitmap);
    if(batch==null)put(c,row,ms,duration,data,epoch,false);
    else batch.add(new Preview(row,ms,duration,data,false));
  }
  static void put(Context c,ResourceEntity row,long at,long duration,byte[] bytes,long epoch,boolean ai){
    var idx=new AiIndex(AppDatabase.getDatabase(c));
    synchronized(gate){
      if(!keep(c)||epoch!=prefs(c).getLong("previewEpoch",0))return;
      var preview=new Preview(row,at,duration,bytes,ai);
      idx.db.runInTransaction(()->preview.write(idx));
      if(!ai&&at>=-1)publish(List.of(preview));
    }
  }
  static boolean has(AiIndex db,long item,long ms){
    return db.value("SELECT 1 FROM preview_frames WHERE item=? AND atMs=? AND length(image)>0",item,ms)!=0;
  }
  static byte[] read(Context c,long id,long ms){
    try(var cursor=AppDatabase.getDatabase(c).query("SELECT image FROM preview_frames WHERE item=? AND atMs=? ",new Object[]{id,ms})){
      return cursor.moveToFirst()?cursor.getBlob(0):null;
    }
  }

  static List<Map<String,Object>> frames(Context c,ResourceEntity row){
    var idx=new AiIndex(AppDatabase.getDatabase(c));
    String images="SELECT item,atMs,duration FROM preview_frames WHERE atMs>=-1 AND length(image)>0 AND ";
    if(row.parentId==0||SourceKeyUtils.imageLeafIndex(row.sourceKey)<0)
      return idx.rows(images+"item=? ORDER BY atMs",row.id);
    return idx.rows(images+"(item=? OR item IN (SELECT id FROM resources WHERE parentId=? AND platform=? AND sourceKey IN (?,?))) ORDER BY atMs",
      row.id,row.parentId,row.platform.name(),row.sourceKey.replace("#live:","#still-original:"),
      row.sourceKey.replace("#live:","#motion-original:").replace("#photo:","#motion-original:"));
  }
  static Map<String,Object> settings(Context c){return settings(c,false);}
  static Map<String,Object> settings(Context c,boolean progress){
    var p=prefs(c);
    boolean filling=p.getBoolean("backfill",false);
    Map<String,Object> data=progress?new HashMap<>():
        new AiIndex(AppDatabase.getDatabase(c)).rows("SELECT count(*) n,coalesce(sum(length(image)),0) bytes FROM preview_frames").get(0);
    data.put("mode",p.getBoolean("keepOriginals",false)?2:keep(c)?1:0);
    data.put("quality",p.getInt("previewQuality",78));
    data.put("count",p.getInt("previewCount",4));
    data.put("paused",p.getBoolean("previewPaused",false));
    data.put("backfill",filling);
    data.put("finished",p.getBoolean("previewFinished",false));
    data.put("done",p.getLong("previewDone",0));
    data.put("total",p.getLong("previewTotal",0));
    data.put("added",p.getInt("previewAdded",0));
    data.put("wait",p.getString("previewWait",""));
    data.put("skipped",p.getInt("previewSkipped",0));
    data.put("cursor",p.getLong("previewCursor",0));
    if(p.getInt("previewSkipped",0)>0){
      var idx=new AiIndex(AppDatabase.getDatabase(c));
      if(idx.value("SELECT count(*) FROM sqlite_master WHERE type='table' AND name='preview_problem'")>0){
        data.put("missing",idx.value("SELECT count(*) FROM preview_problem WHERE missing=1 AND item<=?",p.getLong("previewCursor",0)));
        if(!progress)data.put("issues",idx.rows("""
            SELECT w.id AS work,w.text AS title,p.reason,
              CASE WHEN r.sourceKey LIKE '%#cover' THEN '平台封面'
                   WHEN r.sourceKey LIKE '%#motion-original:%' THEN '实况动态轨'
                   WHEN r.sourceKey LIKE '%#still-original:%' THEN '实况静态轨'
                   WHEN r.sourceKey LIKE '%#live:%' THEN '实况'
                   WHEN r.sourceKey LIKE '%#photo:%' THEN '图集第 '||substr(r.sourceKey,instr(r.sourceKey,'#photo:')+7)||' 项'
                   WHEN r.type='VIDEO' THEN '视频' ELSE '照片' END AS kind
            FROM preview_problem p JOIN resources r ON p.item=r.id
            JOIN resources w ON w.id=CASE WHEN r.parentId=0 THEN r.id ELSE r.parentId END
            ORDER BY r.id"""));
      }
    }
    data.put("warning",p.getString("previewWarning",""));
    data.put("lock",p.getBoolean("libraryLock",false));
    return data;
  }
  static void command(Context c,String name,int value){
    synchronized(gate){
      var p=prefs(c);
      var edit=p.edit();
      boolean enable=name.equals("enableHistory");
      if(enable){
        edit.putBoolean("previews",true);
        name=p.getBoolean("backfill",false)?"pause":"history";
        value=0; // resume any suspended cursor only after explicit consent
      }
      boolean start=name.equals("history")||name.equals("regenerate")||name.equals("retry");
      if(start){
        if(p.getBoolean("backfill",false))return;
        if(!enable&&!keep(c))throw new IllegalStateException("请先开启永久预览");
      }
      if(start||name.equals("clear")){
        var index=new AiIndex(AppDatabase.getDatabase(c));
        boolean retry=name.equals("retry");
        if(!retry&&index.value("SELECT 1 FROM sqlite_master WHERE type='table' AND name='preview_problem'")!=0)
          index.write("DELETE FROM preview_problem");
        edit.putBoolean("previewRetry",retry);
        long run=System.nanoTime();
        edit.putLong("previewRun",run).putBoolean("previewFinished",false).putLong("previewCursor",0).putLong("previewDone",0).putLong("previewTotal",0)
            .putInt("previewSkipped",0).putInt("previewAdded",0).remove("previewWait")
            .remove("previewWarning").putLong("previewEpoch",run);
      }
      switch(name){
        case "mode" -> {
          // Save only the last committed checkpoint. A cancelled batch can still
          // be finishing an image when the user switches back to preview mode.
          if(value==0&&keep(c))edit.putLong("previewEpoch",System.nanoTime());
          edit.putBoolean("keepOriginals",value==2).putBoolean("previews",value>0);
        }
        case "quality" -> edit.putInt("previewQuality",Math.max(45,Math.min(value,94)));
        case "count" -> edit.putInt("previewCount",Math.max(1,Math.min(value,12)));
        case "history","regenerate","retry" -> edit.putBoolean("forcePreview",name.equals("regenerate"))
            .putBoolean("previewPaused",false).putBoolean("backfill",true);
        case "pause" -> {
          edit.putBoolean("previewPaused",value==1).remove("previewWait");
          if(value==0&&p.getInt("previewSkipped",0)==0)edit.remove("previewWarning");
        }
        case "clear" -> edit.putBoolean("backfill",false).putBoolean("previewPaused",false);
        default -> throw new IllegalArgumentException();
      }
      edit.commit();
      if(name.equals("clear")||!keep(c)){
        c.getSystemService(JobScheduler.class).cancel(ID);
        active=null;
        var pins=dir(c).listFiles();if(pins!=null)for(var f:pins)f.delete();
      }
      if(name.equals("clear")){
        var idx=new AiIndex(AppDatabase.getDatabase(c));
        idx.db.runInTransaction(()->{
          idx.write("DELETE FROM preview_frames");idx.write("DELETE FROM df_source_sample");
          if(idx.value("SELECT 1 FROM sqlite_master WHERE type='table' AND name='preview_checked'")!=0)idx.write("DELETE FROM preview_checked");
        });
      }
    }
    resume(c);
  }
}
