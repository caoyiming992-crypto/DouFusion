package com.hhst.dydownloader.library;

import android.content.Context;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.util.*;
import java.io.*;
import java.util.*;

/** Sparse luma pass followed by decoding selected presentation timestamps only. */
final class AdaptiveFrames {
  record Point(long us,int[] y){}
  static int delta(int[] a,int[] b){
    // Hands are a small fraction of the full frame. Require spatially coherent change within a tile.
    int sum=0,peak=0;
    for(int y=0;y<32;y+=4)for(int x=0;x<32;x+=4){
      int tile=0;
      for(int j=0;j<4;j++)for(int i=(y+j)*32+x;i<(y+j)*32+x+4;i++)tile+=Math.abs(a[i]-b[i]);
      sum+=tile;peak=Math.max(peak,tile);
    }
    return Math.max(sum/a.length,peak/80);
  }
  static boolean useful(int[] y){
    int lo=255,hi=0,sharp=0;
    for(int i=0;i<y.length;i++){
      lo=Math.min(lo,y[i]);hi=Math.max(hi,y[i]);
      if(i%32>0)sharp=Math.max(sharp,Math.abs(y[i]-y[i-1]));
      if(i>=32)sharp=Math.max(sharp,Math.abs(y[i]-y[i-32]));
    }
    return hi>30&&lo<223&&hi-lo>=10&&sharp>=8;
  }
  static long[] select(List<Point> raw,int cap){
    var samples=new ArrayList<Point>();
    for(var p:raw){
      if(!useful(p.y))continue;
      if(samples.isEmpty()||delta(samples.get(samples.size()-1).y,p.y)>=4)samples.add(p);
    }
    if(samples.isEmpty())return new long[0];
    if(cap<=0)return new long[0];
    if(samples.size()<=cap)return samples.stream().mapToLong(Point::us).toArray();
    if(cap==1)return new long[]{samples.get(samples.size()/2).us};
    long start=samples.get(0).us,span=samples.get(samples.size()-1).us-start+1;
    var keep=new TreeSet<Long>();
    for(int bin=0;bin<cap;bin++){
      int best=-1,rank=-1;
      for(int i=0;i<samples.size();i++){
        var p=samples.get(i);
        if(Math.max(0,(p.us-start)*cap-1)/span!=bin)continue;
        int change=i==0?0:delta(p.y,samples.get(i-1).y);
        if(i+1<samples.size())change=Math.max(change,delta(p.y,samples.get(i+1).y));
        if(i==0||i==samples.size()-1)change=256;
        if(change>rank){rank=change;best=i;}
      }
      if(best>=0)keep.add(samples.get(best).us);
    }
    while(keep.size()<cap){
      long far=-1,choice=-1;
      for(var p:samples){
        if(keep.contains(p.us))continue;
        long distance=Math.min(p.us-keep.floor(p.us),keep.ceiling(p.us)-p.us);
        if(distance>far){far=distance;choice=p.us;}
      }
      keep.add(choice);
    }
    return keep.stream().mapToLong(Long::longValue).toArray();
  }
  static long[] targets(long duration,int n){
    long margin=Math.min(duration/24,180000);
    long[] pts=new long[n];
    for(int i=0;i<n;i++)pts[i]=n==1?duration/2:margin+(duration-2*margin)*i/(n-1);
    return pts;
  }
  static int sample(Image.Plane p,int x,int y){
    var b=p.getBuffer();
    return b.get(b.position()+y*p.getRowStride()+x*p.getPixelStride())&255;
  }
  static int[] tones(Image frame){
    var area=frame.getCropRect();var y=frame.getPlanes()[0];
    int[] grid=new int[32*32];
    for(int i=0;i<grid.length;i++)
      grid[i]=sample(y,area.left+(i%32)*area.width()/32,area.top+(i/32)*area.height()/32);
    return grid;
  }
  static int clamp(int v){return Math.max(0,Math.min(255,v>>8));}
  static Bitmap rgb(Image frame,int rotation,int edge)throws IOException{
    var area=frame.getCropRect();var p=frame.getPlanes();
    if(frame.getFormat()!=ImageFormat.YUV_420_888)throw new IOException("非标准视频色彩格式");
    double scale=Math.min(1d,(double)edge/Math.max(area.width(),area.height()));
    int w=Math.max(1,(int)(area.width()*scale)),h=Math.max(1,(int)(area.height()*scale));
    int[] pixels=new int[w*h];
    for(int j=0;j<h;j++)for(int i=0;i<w;i++){
      int x=area.left+i*area.width()/w,y=area.top+j*area.height()/h;
      int l=298*(sample(p[0],x,y)-16),u=sample(p[1],x/2,y/2)-128,v=sample(p[2],x/2,y/2)-128;
      pixels[j*w+i]=Color.rgb(clamp(l+409*v+128),clamp(l-100*u-208*v+128),clamp(l+516*u+128));
    }
    var b=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
    if(rotation==0)return b;
    var m=new Matrix();m.postRotate(rotation);
    var rotated=Bitmap.createBitmap(b,0,0,w,h,m,true);
    if(rotated!=b)b.recycle();
    return rotated;
  }
  interface Visitor {void take(long us,Image image)throws IOException;}
  static void pass(MediaExtractor ex,MediaFormat format,long[] pts,boolean exact,AiFrames.Guard guard,Visitor out)throws IOException{
    var codec=MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
    try{
      codec.configure(format,null,null,0);
      codec.start();
      int next=0,idle=0,lastSeek=-1,steps=0;
      boolean end=false;
      var info=new MediaCodec.BufferInfo();
      long last=-1;
      ex.seekTo(0,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      while(next<pts.length){
        if(idle++>400)throw new IOException("视频解码无进展");
        if((steps++&15)==0)guard.check();
        if(!end){
          int in=codec.dequeueInputBuffer(4000);
          if(in>=0){
            var buffer=codec.getInputBuffer(in);buffer.clear();
            int bytes=ex.readSampleData(buffer,0);
            if(bytes<0){end=true;codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);}
            else {codec.queueInputBuffer(in,0,bytes,ex.getSampleTime(),0);ex.advance();}
          }
        }
        int index=codec.dequeueOutputBuffer(info,4000);
        if(index<0)continue;
        idle=0;
        long ptsUs=info.presentationTimeUs;
        try{
          if(info.size>0&&ptsUs>last&&(ptsUs>=pts[next]||!exact&&last<0)){
            while(exact&&next<pts.length&&pts[next]<ptsUs)next++;
            if(!exact||next<pts.length&&pts[next]==ptsUs){
              try(var image=codec.getOutputImage(index)){
                if(image==null)throw new IOException("解码器无可读图像");
                out.take(ptsUs,image);
              }
              last=ptsUs;
              do{next++;}while(next<pts.length&&pts[next]<=ptsUs);
            }
          }
        }finally{codec.releaseOutputBuffer(index,false);}
        if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
        if(next<pts.length&&lastSeek!=next&&pts[next]-ptsUs>1200000&&pts[next]>ex.getSampleTime()){
          lastSeek=next;
          ex.seekTo(pts[next],MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
          codec.flush();end=false;
        }
      }
    }finally{codec.release();}
  }
  static int video(Context c,ResourceEntity row,int slot,AiRules book,String precision,int remaining,AiFrames.Guard guard,AiFrames.Consumer out)throws IOException{
    String ref=LibraryCopies.resolve(c,row);
    if(ref==null||StorageReferenceUtils.isRemoteReference(ref))throw new FileNotFoundException();
    var ex=new MediaExtractor();
    try(var pfd=StorageReferenceUtils.isContentReference(ref)?c.getContentResolver().openFileDescriptor(Uri.parse(ref),"r"):
        ParcelFileDescriptor.open(new File(ref),ParcelFileDescriptor.MODE_READ_ONLY)){
      if(pfd==null)throw new FileNotFoundException();
      var fd=pfd.getFileDescriptor();
      if(SourceKeyUtils.liveIndex(row.sourceKey)>=0){
        var range=MotionPhotoWriter.findEmbeddedMp4Range(fd,pfd.getStatSize());
        if(range==null)throw new IOException("未找到实况片段");
        ex.setDataSource(fd,range.offset(),range.length());
      }else ex.setDataSource(fd);
      for(int i=0;i<ex.getTrackCount();i++){
        var f=ex.getTrackFormat(i);
        if(!f.getString(MediaFormat.KEY_MIME).startsWith("video/"))continue;
        ex.selectTrack(i);
        int rotation=f.getInteger(MediaFormat.KEY_ROTATION,0);
        f.setInteger(MediaFormat.KEY_ROTATION,0);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        long duration=f.getLong(MediaFormat.KEY_DURATION);
        if(duration<=0)throw new IOException("片长无效");
        int cap=Math.min(book.cap(duration/1000,precision),remaining);
        var points=new ArrayList<Point>();
        pass(ex,f,targets(duration,cap*book.profile.path("candidateMultiplier").asInt()),false,guard,
            (us,img)->points.add(new Point(us,tones(img))));
        var chosen=select(points,cap);
        if(chosen.length==0)return 0;
        int[] n={0};
        pass(ex,f,chosen,true,guard,(us,img)->{
          guard.check();
          out.accept(row,slot,us/1000,AiFrames.encode(rgb(img,rotation,book.profile.path("maxLongEdgePx").asInt())));
          n[0]++;
        });
        return n[0];
      }
      throw new IOException("无视频轨道");
    }catch(IllegalStateException|IllegalArgumentException e){throw new IOException("视频解码不可用",e);}
    finally{ex.release();}
  }
}
