package com.hhst.dydownloader.library;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;

/** Both towers share the SigLIP2 base-p16-224 embedding space. Only the image tower runs on the phone. */
final class Encoder231 implements AutoCloseable {
  static final String MODEL="siglip2-224-int8-dedd1e35-v1";
  static final int N=768, SIDE=224, AREA=SIDE*SIDE;
  private final OrtSession session;
  private final Map<String,List<float[]>> concepts=new LinkedHashMap<>();
  static boolean installed(Context c){
    try(var f=c.getAssets().openFd("offline/siglip2.onnx")){return f.getLength()==94553333;}
    catch(IOException e){return false;}
  }
  Encoder231(Context c)throws IOException{
    try(var data=new DataInputStream(new BufferedInputStream(c.getAssets().open("offline/concepts.bin")))){
      for(int ch;(ch=data.read())!=-1;){
        var key=new ByteArrayOutputStream();
        while(ch!='\n'){if(ch<0)throw new EOFException();key.write(ch);ch=data.read();}
        var v=new float[N];for(int k=0;k<N;k++)v[k]=data.readFloat();
        concepts.computeIfAbsent(key.toString("UTF-8"),k->new ArrayList<>()).add(v);
      }
    }
    // Uncompressed signed APK asset, read-only mapping. No second model install or network fetch.
    try(var fd=c.getAssets().openFd("offline/siglip2.onnx");var in=new android.os.ParcelFileDescriptor.AutoCloseInputStream(android.os.ParcelFileDescriptor.dup(fd.getFileDescriptor()));var opt=new OrtSession.SessionOptions()){
      var buf=in.getChannel().map(FileChannel.MapMode.READ_ONLY,fd.getStartOffset(),fd.getLength());
      opt.setIntraOpNumThreads(1);opt.setInterOpNumThreads(1);opt.setCPUArenaAllocator(false);
      opt.addConfigEntry("session.intra_op.allow_spinning","0");
      session=OrtEnvironment.getEnvironment().createSession(buf,opt);
    }catch(OrtException|LinkageError e){throw new IOException("本机模型加载失败 · 检查版本与设备支持",e);}
  }
  static float dot(float[] a,float[] b){
    float s=0;for(int k=0;k<N;k++)s+=a[k]*b[k];return s;
  }
  static float[] norm(float[] v){
    float n=(float)Math.sqrt(dot(v,v));if(!(n>0))throw new IllegalArgumentException("无有效视觉向量");
    for(int k=0;k<N;k++)v[k]/=n;
    return v;
  }
  static String pack(float[] v){
    byte[] out=new byte[N];
    float scale=0;for(float x:v)scale=Math.max(scale,Math.abs(x));
    for(int k=0;k<N;k++)out[k]=(byte)Math.round(v[k]*127f/scale);
    return Base64.getEncoder().encodeToString(out);
  }
  static float[] unpack(String s){
    var bytes=Base64.getDecoder().decode(s);
    var v=new float[N];for(int i=0;i<N;i++)v[i]=bytes[i];return norm(v);
  }
  private final float[] input=new float[3*AREA];
  private final int[] pixels=new int[AREA];
  float[] embed(byte[] jpeg)throws IOException{
    var bitmap=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
    if(bitmap==null)throw new IOException("画面解码失败");
    var scaled=Bitmap.createScaledBitmap(bitmap,SIDE,SIDE,true);
    scaled.getPixels(pixels,0,SIDE,0,0,SIDE,SIDE);
    if(bitmap!=scaled)bitmap.recycle();
    scaled.recycle();
    for(int k=0;k<AREA;k++)for(int j=0;j<3;j++)input[j*AREA+k]=((pixels[k]>>(16-j*8))&255)/127.5f-1;
    try(var tensor=OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),FloatBuffer.wrap(input),new long[]{1,3,SIDE,SIDE});
        var result=session.run(Map.of("pixel_values",tensor),Set.of("pooler_output"))){
      return norm(((float[][])result.get(0).getValue())[0]);
    }catch(OrtException e){throw new IOException("本机模型推理失败",e);}
  }
  record Hit(String tag,float similarity,float margin){}
  List<Hit> classify(float[] v){
    var scores=new HashMap<String,Float>();
    for(var entry:concepts.entrySet())for(var text:entry.getValue())scores.merge(entry.getKey(),dot(v,text),Math::max);
    float bg=scores.remove("_");
    List<Hit> out=new ArrayList<>();
    scores.forEach((k,s)->{if(s>=.08f&&s>bg+.009f)out.add(new Hit(k,s,s-bg));});
    out.sort(Comparator.comparingDouble(Hit::similarity).reversed());
    return out;
  }
  @Override public void close()throws IOException{try{session.close();}catch(OrtException e){throw new IOException(e);}}
}
