package com.hhst.dydownloader.library;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.os.*;
import java.io.*;
import java.nio.*;
import java.util.Map;

/** Signed, uncompressed asset. Shapes describe actual CPU runs (including dynamic ONNX axes).
 * All model calls share one native slot. The caller keeps one bitmap for all views of a frame. */
final class ImageTower implements AutoCloseable {
  static final Object SLOT=new Object();
  enum Model {
    GENERAL("siglip2",224,94553333,"pooler_output",new long[]{1,768},null,null),
    OUTFIT("marqo",224,87301091,"image_embeds",new long[]{1,512},
        new float[]{.48145466f,.4578275f,.40821073f},new float[]{.26862954f,.26130258f,.27577711f}),
    REGION("clothes",512,4384537,"logits",new long[]{1,18,128,128},
        new float[]{.485f,.456f,.406f},new float[]{.229f,.224f,.225f});
    volatile String state="未加载";
    final String path,out;
    final int side,length;
    final long[] dims;
    final float[][] rgb=new float[3][256];
    Model(String name,int size,int length,String output,long[] shape,float[] mean,float[] std){
      this.path="offline/"+name+".onnx";this.length=length;side=size;dims=shape;out=output;
      for(int i=0;i<3;i++)for(int c=0;c<256;c++)
        rgb[i][c]=mean==null?c/127.5f-1f:(c/255f-mean[i])/std[i];
    }
    boolean installed(Context c){
      try(var fd=c.getAssets().openFd(path)){return fd.getLength()==length;}
      catch(IOException e){return false;}
    }
  }
  final Model model;
  final long loadNs;
  private final OrtSession session;
  private final Map<String,OnnxTensor> inputs,outputs;
  private final OutfitPixels sampler;
  private final Bitmap canvasImage;
  private final Canvas canvas;
  private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
  private final int[] pixels;
  private final FloatBuffer in,out;
  private final float[] channel;
  float[] scores;
  long calls,ended;
  volatile long started;

  private static FloatBuffer direct(int n){
    return ByteBuffer.allocateDirect(n*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
  }
  ImageTower(Context c,Model model)throws IOException{
    long ts=SystemClock.elapsedRealtimeNanos();
    this.model=model;
    int side=model.side,n=1;
    for(long x:model.dims)n*=x;
    if(model!=Model.REGION)scores=new float[n];
    pixels=new int[side*side];channel=new float[pixels.length];
    sampler=model==Model.OUTFIT?new OutfitPixels():null;
    canvasImage=sampler==null?Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888):null;
    canvas=sampler==null?new Canvas(canvasImage):null;
    in=direct(pixels.length*3);out=direct(n);
    try(var opt=new OrtSession.SessionOptions()){
      opt.setIntraOpNumThreads(1);opt.setInterOpNumThreads(1);opt.setCPUArenaAllocator(false);
      opt.addConfigEntry("session.intra_op.allow_spinning","0");
      var env=OrtEnvironment.getEnvironment();
      session=Weights.open(c.getAssets(),model.path,model.length,opt);
      if(session==null)throw new IOException("本机模型文件不可用 · "+model.name());
      OnnxTensor input=null;
      try{
        input=OnnxTensor.createTensor(env,in,new long[]{1,3,side,side});
        inputs=Map.of("pixel_values",input);
        outputs=Map.of(model.out,OnnxTensor.createTensor(env,out,model.dims));
      }catch(OrtException e){
        if(input!=null)input.close();
        session.close();
        throw e;
      }
    }catch(OrtException|LinkageError e){throw new IOException("本机模型加载失败 · "+model.name(),e);}
    if(model.state.equals("未加载"))model.state="已加载";
    loadNs=SystemClock.elapsedRealtimeNanos()-ts;
  }
  // Use uncropped context, neutral padding for tall/wide outfits. Detector uses its own
  // square resize, so mask coordinates map linearly to the original upright bitmap.
  void prepare(Bitmap image,Rect box){
    int size=model.side;
    Rect src=box!=null?box:new Rect(0,0,image.getWidth(),image.getHeight());
    if(sampler!=null)sampler.fit(image,src,pixels);
    else{
      if(image.hasAlpha())canvasImage.eraseColor(Color.TRANSPARENT);
      canvas.drawBitmap(image,src,new Rect(0,0,size,size),paint);
      canvasImage.getPixels(pixels,0,size,0,0,size,size);
    }
    in.clear();
    for(int k=0;k<3;k++){
      int shift=16-k*8;
      float[] lut=model.rgb[k];
      for(int i=0;i<pixels.length;i++)channel[i]=lut[(pixels[i]>>shift)&255];
      in.put(channel);
    }
    in.flip();
  }
  ClothesMap segment(Bitmap image)throws IOException{
    return segment(image,null);
  }
  ClothesMap segment(Bitmap image,AiFrames.Guard guard)throws IOException{
    execute(image,null,guard);
    return new ClothesMap(out,channel,pixels,image.getWidth(),image.getHeight());
  }
  FloatBuffer tensor(){return in.asReadOnlyBuffer();}
  // scores is scratch; embeddings are normalized into a separate, small array.
  void run(Bitmap image,Rect box)throws IOException{
    run(image,box,null);
  }
  private void run(Bitmap image,Rect box,AiFrames.Guard guard)throws IOException{
    execute(image,box,guard);
    if(scores==null)scores=new float[out.capacity()];
    out.get(scores);
  }
  private void execute(Bitmap image,Rect box,AiFrames.Guard guard)throws IOException{
    prepare(image,box);
    synchronized(SLOT){
      // Loading weights, resize and waiting for another tower can all
      // outlive the preceding queue check. No Room query in this slot.
      if(guard!=null&&com.hhst.dydownloader.manager.DownloadManager.transferring())guard.check();
      started=SystemClock.elapsedRealtimeNanos();
      try(var result=session.run(inputs,outputs)){
        calls++;model.state="已执行";
        out.rewind();
      }catch(OrtException e){model.state="推理失败";throw new IOException("本机模型推理失败 · "+model.name()+" · "+e.getCode(),e);}
      finally{ended=SystemClock.elapsedRealtimeNanos();}
    }
  }
  float[] vector(Bitmap image,Rect box)throws IOException{
    return vector(image,box,null);
  }
  float[] vector(Bitmap image,Rect box,AiFrames.Guard guard)throws IOException{
    run(image,box,guard);
    float n=0;
    for(float score:scores)n+=score*score;
    if(!(n>0)||!Float.isFinite(n))throw new IOException("本机模型输出无效 · "+model.name());
    float[] v=new float[scores.length];n=(float)Math.sqrt(n);
    for(int i=0;i<v.length;i++)v[i]=scores[i]/n;
    return v;
  }
  public void close(){
    inputs.get("pixel_values").close();outputs.get(model.out).close();
    if(canvasImage!=null)canvasImage.recycle();
    try{session.close();}catch(OrtException e){android.util.Log.w("DFRun","ORT release "+e.getCode());}
  }
}
