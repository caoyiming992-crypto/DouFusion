package com.hhst.dydownloader.library;
import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.concurrent.*;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.model.CardType;

/** Lab-only workloads. Never enable a cloud provider. */
public final class Load231 {
  public static void start(Context c,String mode)throws IOException{
    if(!c.getPackageName().endsWith(".dfai01lab"))throw new AssertionError();
    var ai=new AiLibrary(c);
    boolean modern=c.getAssets().list("offline").length>0;
    if(mode.equals("active")){
      if(modern){
        ai.shared.edit().putBoolean("deviceAuto",true).putLong("deviceSince",System.currentTimeMillis()).commit();
      }else{
        // 2.3.0 has no on-device encoder. Run its existing feature extraction on the same saved roots.
        System.out.println("DF231_LOAD legacy no local auto");
      }
    }else{
      var file=new File(c.getFilesDir(),"bench.jpg");
      try(var in=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("df231/test1.jpg");var out=new FileOutputStream(file)){in.transferTo(out);}
      ai.index.db.runInTransaction(()->{
        for(int i=0;i<568;i++){
          var r=new ResourceEntity();r.sourceKey="history-"+i;r.text="test";r.type=CardType.PHOTO;r.mediaKind="image";r.createTime=i+1;r.downloadPath=file.getAbsolutePath();r.sizeBytes=file.length();
          ai.index.db.resourceDao().insert(r);
        }
      });
      new Training23(ai).prepare(true);
    }
    // The platform runner can hold JobScheduler bindings until instrumentation exits.
    // Drive the actual offline worker at controlled inter-download gaps. Job wake-up is tested separately.
    load=new FutureTask<>(()->{
      android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
      var train=new Training23(ai);
      AiFrames.Guard guard=()->{
        if(ai.index.busy()){
          long delta=android.os.SystemClock.elapsedRealtime()-submission;
          if(delta>=0)delays.add(delta);
          throw new AiLibrary.Halt("已暂停");
        }
      };
      int yielded=0;
      try(var device=modern?new Device231(ai):null){
        while(true){
          long root=signal.take();
          if(done)break;
          try{
            guard.check();
            if(mode.equals("active")){
              if(modern)device.step(guard);
              else {
                try{train.extract(root,guard);}
                catch(FileNotFoundException e){
                  var dao=ai.index.db.resourceDao();
                  var w=dao.getById(root);
                  System.out.println("DF231_LOAD missing legacy id="+root+" mode="+w.text+" children="+dao.getByParentId(root).size());
                  misses++;
                }
              }
            }else if(modern)train.step(guard,device);
            else train.step(guard);
          }catch(AiLibrary.Halt pause){yielded++;}
        }
      }
      return yielded;
    });
    new Thread(load,"lab-load").start();
  }
  private static FutureTask<Integer> load;
  private static final BlockingQueue<Long> signal=new LinkedBlockingQueue<>();
  private static int misses;
  private static final java.util.List<Long> delays=new java.util.ArrayList<>();
  private static volatile long submission;
  public static void submitted(long ms){if(load!=null)submission=ms;}
  private static volatile boolean done;
  public static void gap(int i,long root)throws InterruptedException{
    if(load!=null)signal.add(root);
    if(i==0)Thread.sleep(700);
  }
  public static void end(Context c)throws Exception{
    done=true;signal.add(-1L);
    int yielded=load.get(15,TimeUnit.SECONDS);
    var i=new AiLibrary(c).index;
    long states=i.value("SELECT count(*) FROM ai_state");
    long profiles=i.value("SELECT count(*) FROM df_profile");
    long cost=i.value("SELECT count(*) FROM ai_usage");
    System.out.println("DF231_LOAD checked="+i.value("SELECT coalesce(max(checked),0) FROM df_history")+" states="+states+" vectors="+profiles+" calls="+cost+" yielded="+yielded+" PSS="+android.os.Debug.getPss()+" missing="+misses);
    System.out.println("DF231_YIELD "+delays);
    if(cost!=0||profiles==0||misses!=0)throw new AssertionError("unverified workload");
  }
}
