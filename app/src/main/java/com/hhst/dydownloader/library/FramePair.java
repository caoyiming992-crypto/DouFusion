package com.hhst.dydownloader.library;

import com.hhst.dydownloader.db.ResourceEntity;
import java.io.IOException;
import android.graphics.Bitmap;
import java.nio.ByteBuffer;
import java.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.concurrent.*;

/** Single bounded handoff between two authorized queues. Never blocks the producer on a
 * sibling's model, network, consent or job start. There is no persistent image copy. */
final class FramePair {
  private static final int MAX=6*1024*1024;
  private record Key(long work,long revision,String precision,long local,long remote,String provider){}
  /** Identity belongs to the decoded source, not to a particular JPEG encoder.
   * Use a bounded buffer so single-lane saves can skip a lossy round trip. */
  static final class Identity {
    final MessageDigest sha;
    final int[] pixels=new int[16*1024];
    final ByteBuffer bytes=ByteBuffer.allocate(pixels.length*4);
    Identity(){
      try{sha=MessageDigest.getInstance("SHA-256");}
      catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    String of(String track,long ms,Bitmap picture){
      int w=picture.getWidth(),h=picture.getHeight();
      sha.reset();
      bytes.clear();bytes.putInt(w).putInt(h);sha.update(bytes.array(),0,8);
      bytes.clear();var out=bytes.asIntBuffer();
      int rows=Math.max(1,pixels.length/w);
      for(int y=0;y<h;y+=rows){
        int n=Math.min(rows,h-y);
        picture.getPixels(pixels,0,w,0,y,w,n);
        out.clear();out.put(pixels,0,w*n);
        sha.update(bytes.array(),0,4*w*n);
      }
      return track+":"+ms+":"+Base64.getUrlEncoder().withoutPadding().encodeToString(sha.digest());
    }
  }
  record Source(String anchor,Bitmap raw,byte[] jpeg,JsonNode palette,JsonNode window){
    // SigLIP v1 examples and thresholds were fitted on JPEG83. Generate one
    // compatible input on cache misses only, or reuse the authorized pair's bytes.
    Bitmap generalInput()throws IOException{
      var bytes=jpeg==null?AiFrames.jpeg(raw):jpeg;
      var b=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
      if(b==null)throw new IOException("画面解码失败");
      return b;
    }
  }
  interface Sink {void accept(ResourceEntity row,int slot,long ms,String track,Source source)throws IOException;}
  private record Point(ResourceEntity row,int slot,long ms,String track,Source source){
    void put(Sink sink,boolean local)throws IOException{
      try{sink.accept(row,slot,ms,track,source);}
      finally{if(local)source.raw.recycle();} // The other consumer reads only JPEG and metadata.
    }
  }
  private record Selected(List<Point> points,String scope,Map<String,String> gaps,boolean previews,boolean allowed){}
  private static FramePair last;
  private final Key key;
  private final boolean ownerLocal;
  private final CompletableFuture<Selected> selected=new CompletableFuture<>();
  private FramePair(Key key,boolean local){this.key=key;this.ownerLocal=local;}
  private static synchronized void forget(FramePair pair){if(last==pair)last=null;}

  private static String read(AiLibrary ai,long work,String precision,boolean local,boolean preview,
                             AiFrames.Guard guard,Sink sink,Set<String> only,Map<String,String> gaps)throws IOException{
    var hash=new Identity();
    var motion=new Movement240();
    return AiFrames.read(ai,work,precision,preview,guard,(row,slot,ms,track,image)->{
      if(ai.index.busy())guard.check();
      String key=hash.of(track,ms,image);
      // Raw pixels here live only until the decoder callback returns.
      JsonNode palette=local?null:Local23.palette(image);
      var window=Vision.json.createObjectNode();
      if(track.equals("frame"))motion.describe(ms,window);
      var src=new Source(key,image,local?null:AiFrames.jpeg(image),palette,window);
      sink.accept(row,slot,ms,track,src);
    },only,gaps,motion);
  }
  static String collect(AiLibrary ai,long work,String precision,boolean local,boolean preview,
                        AiFrames.Guard guard,Sink sink,Set<String> only,Map<String,String> gaps)throws IOException{
    if(!only.isEmpty()||local&&LibraryLock.blocked(ai.context))return read(ai,work,precision,local,preview,guard,sink,only,gaps);
    String provider=AiLibrary.current(ai.context);
    var pair=ai.index.rows("""
        SELECT a.generation l,b.generation r,coalesce((SELECT revision FROM df_media WHERE work=a.work),0) rev
        FROM ai_state a JOIN ai_state b USING(work) WHERE a.work=? AND a.provider='本机' AND b.provider=?
        AND a.status IN ('提取中','待分析') AND b.status IN ('提取中','待分析','分析中')
        AND NOT EXISTS(SELECT 1 FROM df_scope v WHERE v.work=a.work AND v.active=1)
        """,work,provider);
    var row=pair.isEmpty()?null:pair.get(0);
    FramePair exchange;
    synchronized(FramePair.class){
      if(last!=null&&last.ownerLocal!=local&&last.key.work==work&&last.key.provider.equals(provider)
          &&last.key.precision.equals(precision)&&matches(last.key,ai.index)){
        exchange=last;
        last=null;
      }else if(row!=null){
        var key=new Key(work,(long)row.get("rev"),precision,(long)row.get("l"),(long)row.get("r"),provider);
        exchange=last=new FramePair(key,local);
      }else exchange=null;
    }
    if(exchange!=null&&exchange.ownerLocal==local)
      return exchange.produce(ai,preview,guard,sink,gaps);
    if(exchange!=null){
      Selected shared;
      try{shared=exchange.selected.get(12,TimeUnit.SECONDS);}
      catch(InterruptedException e){Thread.currentThread().interrupt();throw new AiLibrary.Halt("已暂停");}
      catch(ExecutionException|TimeoutException e){shared=null;}
      guard.check();
      if(shared!=null&&(preview||!shared.previews)&&(!preview||shared.allowed||shared.gaps.isEmpty())){
        for(var f:shared.points){guard.check();f.put(sink,local);}
        gaps.putAll(shared.gaps);
        return shared.scope;
      }
    }
    return read(ai,work,precision,local,preview,guard,sink,only,gaps);
  }
  private static boolean matches(Key k,AiIndex db){
    return db.value("""
      SELECT 1 FROM ai_state a JOIN ai_state b USING(work)
      WHERE a.work=? AND a.provider='本机' AND a.generation=? AND b.provider=? AND b.generation=?
      AND coalesce((SELECT revision FROM df_media WHERE work=a.work),0)=?
      """,k.work,k.local,k.provider,k.remote,k.revision)>0;
  }
  private String produce(AiLibrary ai,boolean preview,AiFrames.Guard guard,Sink sink,Map<String,String> gaps)throws IOException{
    var list=new ArrayList<Point>();
    int[] bytes={0};
    String scope;
    try{
      scope=read(ai,key.work,key.precision,false,preview,guard,(row,slot,ms,track,source)->{
        // The outfit tower and segmentation must see exactly the same pixels
        // in both modes. Bound *all* detached data, including the raw copy.
        if(!selected.isDone()&&(bytes[0]+=source.jpeg.length+source.raw.getByteCount())>MAX){
          selected.complete(null);forget(this);
          for(var item:list){guard.check();item.put(sink,ownerLocal);}
          list.clear();
        }
        if(selected.isDone())sink.accept(row,slot,ms,track,source);
        else{
          var raw=source.raw.copy(Bitmap.Config.ARGB_8888,false);
          if(raw==null)throw new IOException("无法暂存配对画面");
          list.add(new Point(row,slot,ms,track,new Source(source.anchor,raw,source.jpeg,source.palette,source.window)));
        }
      },Set.of(),gaps);
      if(selected.isDone())return scope;
      selected.complete(new Selected(List.copyOf(list),scope,Map.copyOf(gaps),
          list.stream().anyMatch(p->AiRules.weak(p.track)),preview));
      var ref=new java.lang.ref.WeakReference<>(this);
      AnalysisJob.expirePair(()->forget(ref.get()));
    }finally{
      if(!selected.isDone()){selected.complete(null);forget(this);}
    }
    for(var f:list){guard.check();f.put(sink,ownerLocal);}
    return scope;
  }
}
