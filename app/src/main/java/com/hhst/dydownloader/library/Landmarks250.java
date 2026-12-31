package com.hhst.dydownloader.library;

import android.content.Context;
import android.graphics.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.Map;
import org.tensorflow.lite.Interpreter;

/** The same decoded frame and activity window as Device231. No track IDs across shots.
 * Lightweight landmark heads, not the full MediaPipe Tasks graph. */
final class Landmarks250 implements AutoCloseable {
  static final String VERSION="pose-ad6cfd3c/hand-6acda74a/r1";
  static final java.util.Map<String,String> state=new java.util.concurrent.ConcurrentHashMap<>();
  private final Context context;
  private Head pose,hand;
  private boolean unavailable;
  Landmarks250(Context c){context=c;}

  private static final class Head implements AutoCloseable {
    final String asset;
    final Interpreter interpreter;
    final int n;
    final Bitmap surface;
    final Canvas canvas;
    final Paint filter=new Paint(Paint.FILTER_BITMAP_FLAG);
    final ByteBuffer pixels;
    final int[] packed;
    final float[][] points,score=new float[1][1];
    final Map<Integer,Object> out;
    final Object[] in;
    Head(Context c,String asset,int side,int size)throws IOException{
      n=side;this.asset=asset;
      try(var fd=c.getAssets().openFd("offline/"+asset+".tflite");var stream=fd.createInputStream()){
        var model=stream.getChannel().map(FileChannel.MapMode.READ_ONLY,fd.getStartOffset(),fd.getLength());
        interpreter=new Interpreter(model,new Interpreter.Options().setNumThreads(1));
      }
      state.putIfAbsent(asset,"已加载");
      surface=Bitmap.createBitmap(n,n,Bitmap.Config.ARGB_8888);
      canvas=new Canvas(surface);
      packed=new int[n*n];
      pixels=ByteBuffer.allocateDirect(n*n*12).order(ByteOrder.nativeOrder());
      points=new float[1][size];
      out=Map.of(0,points,1,score);
      in=new Object[]{pixels};
    }
    float run(Bitmap src,float x,float y,float side,float angle){
      canvas.drawColor(Color.BLACK);
      int saved=canvas.save();
      canvas.translate(n*.5f,n*.5f);
      canvas.scale(n/side,n/side);
      canvas.rotate(angle);
      canvas.drawBitmap(src,-x,-y,filter);
      canvas.restoreToCount(saved);
      surface.getPixels(packed,0,n,0,0,n,n);
      pixels.clear();
      for(int c:packed) pixels.putFloat((c>>16&255)/255f).putFloat((c>>8&255)/255f).putFloat((c&255)/255f);
      pixels.rewind();
      interpreter.runForMultipleInputsOutputs(in,out);
      state.put(asset,"已执行");
      return score[0][0];
    }
    public void close(){interpreter.close();surface.recycle();}
  }
  private static boolean visible(float[] p,int j){
    int i=j*5;
    return p[i+3]>.5&&p[i+4]>0&&p[i]>=0&&p[i]<256&&p[i+1]>=0&&p[i+1]<256;
  }
  private static float distance(float[] p,int a,int b){
    return (float)Math.hypot(p[5*a]-p[5*b],p[5*a+1]-p[5*b+1]);
  }
  void observe(Bitmap bitmap,ObjectNode result,AiFrames.Guard guard)throws IOException{
    if(unavailable)return;
    var m=result.withObject("motion");
    if(!m.has("dance"))return;
    int w=bitmap.getWidth(),h=bitmap.getHeight();
    float side=Math.max(w,h);
    guard.check();
    long t=android.os.SystemClock.elapsedRealtimeNanos();
    String head="pose";
    try{
      if(pose==null)pose=new Head(context,"pose",256,195);
      float confidence=pose.run(bitmap,w*.5f,h*.5f,side,0);
      m.put("poseScore",confidence);
      float[] p=pose.points[0];
      if(confidence<.65||!visible(p,11)||!visible(p,12))return;
      float span=distance(p,11,12);
      if(span<18)return;
      float x=(p[55]+p[60])*.5f,y=(p[56]+p[61])*.5f;
      m.put("shoulderX",x).put("shoulderY",y).put("shoulderSpan",span);
      int wrist=-1;
      for(int j=15;j<=16;j++)if(visible(p,j)){
        int i=5*j;
        m.put("wx"+j,(p[i]-x)/span).put("wy"+j,(p[i+1]-y)/span);
        if(visible(p,j+4)&&p[i+1]<y+span&&distance(p,j,j+4)>5
            &&(wrist<0||distance(p,j,j+4)>distance(p,wrist,wrist+4)))wrist=j;
      }
      if(wrist<0||m.path("gesture").asDouble()<.06)return;
      guard.check();
      int i=5*wrist;
      float dx=p[i+20]-p[i],dy=p[i+21]-p[i+1],unit=side/256;
      float cx=(p[i]+dx*.7f-128)*unit+w*.5f,cy=(p[i+1]+dy*.7f-128)*unit+h*.5f;
      if(cx<0||cx>=w||cy<0||cy>=h)return;
      head="hand";
      if(hand==null)hand=new Head(context,"hand",224,63);
      float score=hand.run(bitmap,cx,cy,Math.max(32,3.4f*distance(p,wrist,wrist+4)*unit),
          (float)-Math.toDegrees(Math.atan2(dx,-dy)));
      m.put("handScore",score);
      if(score>.72f){
        var a=hand.points[0];
        double width=Math.hypot(a[15]-a[51],a[16]-a[52]);
        if(width>10)m.put("spread",Math.hypot(a[24]-a[60],a[25]-a[61])/width).put("wrist",wrist);
      }
    }catch(IllegalArgumentException|IllegalStateException|LinkageError err){
      state.put(head,"不可用，继续轻量判定");
      unavailable=true;
      m.put("landmarkError",err.getClass().getSimpleName());
      android.util.Log.w("DFRun","landmarks: "+err.getClass().getSimpleName());
    }finally{m.put("landmarkNs",android.os.SystemClock.elapsedRealtimeNanos()-t);}
  }
  static boolean linked(JsonNode a,JsonNode b){
    if(!a.has("shoulderSpan")||!b.has("shoulderSpan"))return false;
    double span=a.get("shoulderSpan").asDouble(),ratio=b.get("shoulderSpan").asDouble()/span;
    return ratio>.68&&ratio<1.47&&Math.hypot(delta(a,b,"shoulderX"),delta(a,b,"shoulderY"))<.65*span;
  }
  static boolean articulated(JsonNode a,JsonNode b){
    if(!linked(a,b))return false;
    int moving=0;
    for(int j=15;j<=16;j++)if(a.has("wx"+j)&&b.has("wx"+j)
        &&Math.hypot(delta(a,b,"wx"+j),delta(a,b,"wy"+j))>.38)moving++;
    return moving==2||moving==1&&a.has("spread")&&a.get("wrist").equals(b.get("wrist"))&&Math.abs(delta(a,b,"spread"))>.3;
  }
  private static double delta(JsonNode a,JsonNode b,String k){return a.get(k).asDouble()-b.get(k).asDouble();}
  @Override public void close(){if(hand!=null)hand.close();if(pose!=null)pose.close();}
}
