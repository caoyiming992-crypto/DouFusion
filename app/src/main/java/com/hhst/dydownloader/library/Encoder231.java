package com.hhst.dydownloader.library;

import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.util.*;

/** Both towers share the SigLIP2 base-p16-224 embedding space. Only the image tower runs on the phone. */
final class Encoder231 implements AutoCloseable {
  static final String MODEL="siglip2-224-int8-dedd1e35-v1";
  static final int N=768, SIDE=224, AREA=SIDE*SIDE;
  // Callers own a short lease, not an independent 94 MB model. The last lease may be
  // reacquired across a time-slice boundary; no idle process is kept alive.
  private static Core active;
  private static int users;
  private static long lastLease;
  private static java.util.concurrent.ScheduledFuture<?> expiry;
  private final Core core;
  private boolean closed;
  final boolean cold;
  Encoder231(Context c)throws IOException{
    synchronized(Encoder231.class){
      if(expiry!=null){expiry.cancel(false);expiry=null;}
      cold=active==null;
      if(cold)active=new Core(c);
      core=active;users++;lastLease++;
    }
  }
  static synchronized void trim(){trim(lastLease);}
  private static synchronized void trim(long lease){
    if(lease!=lastLease||users!=0||active==null)return;
    // Do not let a new borrower open a second set of native sessions during teardown.
    active.general.close();
    if(active.marqo!=null)active.marqo.close();
    if(active.regions!=null)active.regions.close();
    active=null;expiry=null;
  }
  @Override public void close()throws IOException{
    synchronized(Encoder231.class){
      if(closed)return;
      closed=true;
      if(--users==0){
        long lease=lastLease;
        expiry=AnalysisJob.idleModel(()->trim(lease));
      }
    }
  }
  static boolean installed(Context c){
    return ImageTower.Model.GENERAL.installed(c);
  }
  ImageTower engine(ImageTower.Model model)throws IOException{
    synchronized(core){
      switch(model){
        case OUTFIT:
          if(core.marqo==null)core.marqo=new ImageTower(core.context,model);
          return core.marqo;
        case REGION:
          if(core.regions==null)core.regions=new ImageTower(core.context,model);
          return core.regions;
        default:return core.general;
      }
    }
  }
  private static final class Core {
    final ImageTower general;
    ImageTower marqo,regions;
    final Context context;
    final Map<String,List<float[]>> concepts,contrast;
    Map<String,List<float[]>> fashion;
    Core(Context c)throws IOException{
      concepts=read(c,"concepts",N);
      contrast=read(c,"context",N);
      context=c.getApplicationContext();
    general=new ImageTower(context,ImageTower.Model.GENERAL);
    }
  }
  // Only needed by the explicit "why" lookup. Never start a model session to
  // inspect the list of supported concepts.
  private static Set<String> supported;
  static synchronized boolean supports(Context c,String key)throws IOException{
    if(supported==null)supported=Set.copyOf(active==null?read(c,"concepts",N).keySet():active.concepts.keySet());
    return GarmentVision.direct(key)||supported.contains(key);
  }
  static Map<String,List<float[]>> read(Context c,String name,int dim)throws IOException{
    var result=new LinkedHashMap<String,List<float[]>>();
    try(var data=new DataInputStream(new BufferedInputStream(c.getAssets().open("offline/"+name+".bin")))){
      if(dim==512 && (data.readInt()!=0x44464d43||data.read()!=1))throw new IOException("本机模型词向量版本不符");
      // Model tables use DataOutputStream's big-endian float layout.
      byte[] block=new byte[dim*Float.BYTES];
      var values=java.nio.ByteBuffer.wrap(block).asFloatBuffer();
      for(int ch;(ch=data.read())!=-1;){
        var key=new ByteArrayOutputStream();
        while(ch!='\n'){if(ch<0)throw new EOFException();key.write(ch);ch=data.read();}
        var group=result.computeIfAbsent(key.toString("UTF-8"),k->new ArrayList<>());
        for(int i=dim==512?data.readUnsignedByte():1;i>0;i--){
          var v=new float[dim];data.readFully(block);values.rewind();values.get(v);
          group.add(v);
        }
      }
    }
    return result;
  }
  static float dot(float[] a,float[] b){
    if(a.length!=b.length)throw new IllegalArgumentException("向量空间不匹配");
    float s=0;for(int k=0;k<a.length;k++)s+=a[k]*b[k];return s;
  }
  static Map<String,Float> scores(Map<String,List<float[]>> table,float[] v){
    var scores=new LinkedHashMap<String,Float>();
    for(var e:table.entrySet()){
      float best=-1;
      for(float[] p:e.getValue())best=Math.max(best,dot(v,p));
      scores.put(e.getKey(),best);
    }
    return scores;
  }
  Map<String,Float> contrast(float[] general){return scores(core.contrast,general);}
  Map<String,Float> garment(float[] feature)throws IOException{
    synchronized(core){
      if(core.fashion==null)core.fashion=read(core.context,"outfit",512);
      return scores(core.fashion,feature);
    }
  }
  static float[] norm(float[] v){
    float n=(float)Math.sqrt(dot(v,v));if(!(n>0))throw new IllegalArgumentException("无有效视觉向量");
    for(int k=0;k<v.length;k++)v[k]/=n;
    return v;
  }
  static byte[] quantize(float[] v){
    byte[] out=new byte[v.length];
    float scale=0;for(float x:v)scale=Math.max(scale,Math.abs(x));
    for(int k=0;k<v.length;k++)out[k]=(byte)Math.round(v[k]*127f/scale);
    return out;
  }
  static String pack(float[] v){return Base64.getEncoder().encodeToString(quantize(v));}
  static float[] unpack(String s){return unpack(Base64.getDecoder().decode(s));}
  static float[] unpack(byte[] raw){
    if(raw.length!=N)throw new IllegalArgumentException("向量版本不一致");
    var v=new float[N];for(int i=0;i<N;i++)v[i]=raw[i];return norm(v);
  }
  long inferStartNs,inferEndNs;
  float[] embed(byte[] jpeg)throws IOException{
    var bitmap=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
    if(bitmap==null)throw new IOException("画面解码失败");
    try{return embed(bitmap);}finally{bitmap.recycle();}
  }
  float[] embed(Bitmap bitmap)throws IOException{
    return embed(bitmap,null);
  }
  float[] embed(Bitmap bitmap,AiFrames.Guard guard)throws IOException{
    synchronized(core.general){
      var v=core.general.vector(bitmap,null,guard);
      inferStartNs=core.general.started;
      inferEndNs=core.general.ended;
      return v;
    }
  }
  record Hit(String tag,float similarity,float margin){}
  List<Hit> classify(float[] v){
    var scores=scores(core.concepts,v);
    float bg=scores.remove("_");
    List<Hit> out=new ArrayList<>();
    scores.forEach((k,s)->{if(s>=.08f&&s>bg+.009f)out.add(new Hit(k,s,s-bg));});
    out.sort(Comparator.comparingDouble(Hit::similarity).reversed());
    return out;
  }
}
