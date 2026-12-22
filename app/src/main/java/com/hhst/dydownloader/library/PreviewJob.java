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
  private static final ThreadPoolExecutor worker=new ThreadPoolExecutor(0,1,6,TimeUnit.SECONDS,
      new LinkedBlockingQueue<>(),r->new Thread(()->{
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);r.run();
      },"df-preview"));
  static SharedPreferences prefs(Context c){return BridgeSettings.prefs(c);}
  static boolean keep(Context c){return prefs(c).getBoolean("keepOriginals",false)||prefs(c).getBoolean("previews",true);}
  private static File dir(Context c){return new File(c.getNoBackupFilesDir(),"preview-inbox");}
  private static final Object gate=new Object();
  private static volatile JobParameters active;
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
      worker.execute(()->schedule(app));
    }catch(IOException|RuntimeException failure){warn(app,"预览待补存，请检查空间");}
  }
  static void schedule(Context c){
    if(!keep(c))return;
    var p=prefs(c);
    var scheduler=c.getSystemService(JobScheduler.class);
    if(active!=null||scheduler.getPendingJob(ID)!=null)return;
    File[] incoming=dir(c).listFiles(f->f.getName().endsWith(".ref"));
    if((incoming==null||incoming.length==0)&&(!p.getBoolean("backfill",false)||p.getBoolean("previewPaused",false)))return;
    var job=new JobInfo.Builder(ID,new ComponentName(c,PreviewJob.class)).setPersisted(true)
          .setRequiresBatteryNotLow(true)
        // Staged sources are already pinned. Coalesce consecutive saves before opening a decoder.
        .setMinimumLatency(incoming!=null&&incoming.length>0?1200:0)
        .setBackoffCriteria(15000,JobInfo.BACKOFF_POLICY_LINEAR).build();
    if(scheduler.schedule(job)!=JobScheduler.RESULT_SUCCESS)warn(c,"未能调度，请重新打开媒体库");
  }
  static void resume(Context c){Context app=c.getApplicationContext();worker.execute(()->schedule(app));}
  @Override public boolean onStopJob(JobParameters params){if(active==params)active=null;return true;}
  @Override public boolean onStartJob(JobParameters params){
    active=params;
    worker.execute(()->{
      boolean again=false;
      try{again=drain(params);}
      catch(RuntimeException e){again=true;warn(this,"预览中断 · "+e.getClass().getSimpleName());}
      finally{
        boolean retry=again;
        getMainExecutor().execute(()->{
          if(active!=params)return;
          active=null;jobFinished(params,retry);
          if(!retry)resume(this);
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
      if(idx.busy()||hot())return true;
      boolean finished=true;
      File pin=new File(inbox,entry.getName().substring(0,36));
      try{
        String ref=new String(Files.readAllBytes(entry.toPath()),java.nio.charset.StandardCharsets.UTF_8);
        long id=idx.value("SELECT id FROM resources WHERE downloadPath=? ORDER BY parentId DESC LIMIT 1",ref);
        if(id>0){
          var row=dao.getById(id);
          if(row!=null&&ref.equals(row.downloadPath)){
            finished=generate(job,row,pin,epoch,false);
            if(!finished)return true; // Preserve both files until the next job resumes.
          }
        }
      }catch(IOException|RuntimeException e){warn(this,"部分预览未生成，可重新关联或补存 · "+e.getClass().getSimpleName());}
      finally{if(finished){pin.delete();entry.delete();}}
    }
    long until=SystemClock.elapsedRealtime()+60000;
    while(active==job&&p.getBoolean("backfill",false)&&!p.getBoolean("previewPaused",false)&&keep(this)){
      if(SystemClock.elapsedRealtime()>=until)return true;
      if(p.getLong("previewEpoch",0)!=epoch)return false;
      var rows=idx.db.libraryDao().originalPage(p.getLong("previewCursor",0));
      if(rows.isEmpty()){p.edit().putBoolean("backfill",false).putBoolean("forcePreview",false).commit();break;}
      for(var row:rows){
        if(active!=job||!keep(this)||p.getBoolean("previewPaused",false)||p.getLong("previewEpoch",0)!=epoch)return false;
        if(hot()||idx.busy())return true;
        try{if(!generate(job,row,null,epoch,p.getBoolean("forcePreview",false)))return true;}
        catch(IOException|RuntimeException e){p.edit().putInt("previewSkipped",1+p.getInt("previewSkipped",0)).apply();}
        synchronized(gate){
          if(p.getLong("previewEpoch",0)==epoch)p.edit().putLong("previewCursor",row.id).apply();
        }
      }
    }
    return false;
  }
  private boolean hot(){return getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE;}
  private boolean generate(JobParameters job,ResourceEntity row,File pin,long epoch,boolean force)throws IOException{
    if(row.downloadPath==null||StorageReferenceUtils.isRemoteReference(row.downloadPath))return true;
    var idx=new AiIndex(AppDatabase.getDatabase(this));
    boolean live=SourceKeyUtils.liveIndex(row.sourceKey)>=0;
    if(live&&idx.value("SELECT count(*) FROM resources WHERE parentId=? AND sourceKey IN (?,?)",row.parentId,
      row.sourceKey.replace("#live:","#still-original:"),row.sourceKey.replace("#live:","#motion-original:"))==2)return true;
    String path=pin!=null&&pin.isFile()?pin.getAbsolutePath():LibraryCopies.resolve(this,row);
    if(row.type!=CardType.VIDEO){
      if(force||read(this,row.id,-1)==null)save(this,row,-1,0,LocalImage.decode(this,path,640),epoch);
      if(!live)return true;
    }
    int limit=prefs(this).getInt("previewCount",4);
    if(!force&&idx.value("SELECT count(*) FROM preview_frames WHERE item=? AND atMs>=0 AND evidence=0",row.id)>=limit)return true;
    try(var r=AiFrames.open(this,row,path)){
      long length=Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
      if(length<=0)throw new IOException();
      var times=new ArrayList<Long>();
      for(int i=0;i<limit;i++){
        if(active!=job||idx.busy()||hot())return false;
        long at=length*(2*i+1)/(limit*2);
        times.add(at);
        if(force||read(this,row.id,at)==null)save(this,row,at,length,AiFrames.frame(r,at,560),epoch);
      }
      if(force)idx.db.runInTransaction(()->idx.write("DELETE FROM preview_frames WHERE item="+row.id+" AND evidence=0 AND atMs>=0 AND NOT EXISTS (SELECT 1 FROM ai_hit a WHERE a.item=preview_frames.item AND a.atMs=preview_frames.atMs) AND atMs NOT IN ("+AiIndex.marks(times.size())+")",times.toArray()));
    }
    return true;
  }
  static void save(Context c,ResourceEntity row,long ms,long duration,Bitmap bitmap,long epoch)throws IOException{
    var buf=new ByteArrayOutputStream();
    try{if(!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY,prefs(c).getInt("previewQuality",78),buf))throw new IOException();}
    finally{bitmap.recycle();}
    put(c,row,ms,duration,buf.toByteArray(),epoch,false);
  }
  static void put(Context c,ResourceEntity row,long at,long duration,byte[] bytes,long epoch,boolean ai){
    var idx=new AiIndex(AppDatabase.getDatabase(c));
    synchronized(gate){
      if(!keep(c)||epoch!=prefs(c).getLong("previewEpoch",0))return;
      idx.db.runInTransaction(()->idx.write("INSERT OR REPLACE INTO preview_frames(item,atMs,duration,evidence,image) SELECT id,?,?,?,? FROM resources WHERE id=? AND downloadPath=? AND createTime=?",
          at,duration,ai?1:0,bytes,row.id,row.downloadPath,row.createTime));
    }
  }
  static byte[] read(Context c,long id,long ms){
    try(var cursor=AppDatabase.getDatabase(c).query("SELECT image FROM preview_frames WHERE item=? AND atMs=? ",new Object[]{id,ms})){
      return cursor.moveToFirst()?cursor.getBlob(0):null;
    }
  }

  static List<Map<String,Object>> frames(Context c,ResourceEntity row){
    var idx=new AiIndex(AppDatabase.getDatabase(c));
    return idx.rows("SELECT item,atMs,duration FROM preview_frames WHERE atMs>=-1 AND item IN (SELECT id FROM resources WHERE id=? OR (parentId=? AND platform=? AND sourceKey IN (?,?))) ORDER BY atMs",
      row.id,row.parentId,row.platform.name(),Objects.toString(row.sourceKey,"").replace("#live:","#still-original:"),
      Objects.toString(row.sourceKey,"").replace("#live:","#motion-original:").replace("#photo:","#motion-original:"));
  }
  static Map<String,Object> settings(Context c){
    var p=prefs(c);
    var idx=new AiIndex(AppDatabase.getDatabase(c));
    var data=idx.rows("SELECT count(*) n,coalesce(sum(length(image)),0) bytes FROM preview_frames").get(0);
    data.put("mode",p.getBoolean("keepOriginals",false)?2:keep(c)?1:0);
    data.put("quality",p.getInt("previewQuality",78));
    data.put("count",p.getInt("previewCount",4));
    data.put("paused",p.getBoolean("previewPaused",false));
    data.put("backfill",p.getBoolean("backfill",false));
    data.put("skipped",p.getInt("previewSkipped",0));
    data.put("cursor",p.getLong("previewCursor",0));
    data.put("warning",p.getString("previewWarning",""));
    data.put("lock",p.getBoolean("libraryLock",false));
    return data;
  }
  static void command(Context c,String name,int value){
    synchronized(gate){
      var edit=prefs(c).edit();
      switch(name){
        case "mode" -> edit.putBoolean("keepOriginals",value==2).putBoolean("previews",value>0);
        case "quality" -> edit.putInt("previewQuality",Math.max(45,Math.min(value,94)));
        case "count" -> edit.putInt("previewCount",Math.max(1,Math.min(value,12)));
        case "history","regenerate" -> edit.putLong("previewCursor",0).putBoolean("forcePreview",name.equals("regenerate"))
            .putBoolean("previewPaused",false).putBoolean("backfill",true).putLong("previewEpoch",System.nanoTime())
            .putInt("previewSkipped",0).remove("previewWarning");
        case "pause" -> edit.putBoolean("previewPaused",value==1);
        case "clear" -> edit.putBoolean("backfill",false).putLong("previewEpoch",System.nanoTime()).remove("previewWarning");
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
        idx.db.runInTransaction(()->idx.write("DELETE FROM preview_frames"));
      }
    }
    resume(c);
  }
}
