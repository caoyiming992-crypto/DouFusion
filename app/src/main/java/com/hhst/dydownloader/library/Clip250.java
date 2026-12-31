package com.hhst.dydownloader.library;

import android.content.*;
import android.graphics.Bitmap;
import android.media.*;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import static com.hhst.dydownloader.library.Region241.num;

/** User requested copies. Neither the source row nor its file is opened for writing. */
final class Clip250 {
  static Map<String,Object> save(AiLibrary ai,Map<String,Object> box,boolean movie,AiFrames.Guard active)throws IOException{
    var media=new Region241(ai);
    long id=num(box,"work"),item=num(box,"item"),us=num(box,"us"),end=num(box,"endUs");
    var src=media.sources(id).stream().filter(s->Region241.owns(s,item)).findFirst()
        .orElseThrow(()->new AiLibrary.Halt("找不到所选原件"));
    var row=media.resource(src,us<0);
    AiFrames.Guard guard=()->{
      active.check();media.guard();
      if(media.revision(id)!=num(box,"media")||ai.index.value("SELECT 1 FROM library_works w WHERE w.id=? AND "+Device231.SAFE,id)==0)
        throw new AiLibrary.Halt("原件或授权已改变");
    };
    guard.check();
    var resolver=ai.context.getContentResolver();
    var values=new ContentValues();
    values.put("is_pending",1);
    values.put("_display_name","DouFusion_"+UUID.randomUUID()+(movie?".mp4":".png"));
    values.put("mime_type",movie?"video/mp4":"image/png");
    values.put("relative_path",movie?"Movies/DouFusion":"Pictures/DouFusion");
    Uri target=resolver.insert(movie?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
    if(target==null)throw new IOException("未能创建媒体文件");
    boolean ok=false;
    try{
      long start=us;
      try(var f=media.read(row,us<0,us,0,guard)){
        if(!f.point().equals(box.get("point")))throw new AiLibrary.Halt("原画面已变化，请重新选择");
        if(movie){
          if(us<0||end<=us||end>f.duration())throw new AiLibrary.Halt("请检查片段起止时间");
          start=AdaptiveFrames.readVideo(ai.context,row,(ex,format,rotation,duration)->{
            try(var fd=resolver.openFileDescriptor(target,"rw")){
              if(fd==null)throw new IOException("新文件无法写入");
              return copy(ex,fd.getFileDescriptor(),rotation,us,end,guard);
            }
          });
        }else try(var stream=resolver.openOutputStream(target)){
          if(stream==null||!f.picture().compress(Bitmap.CompressFormat.PNG,100,stream))throw new IOException("画面未保存");
        }
      }
      guard.check();
      values.clear();values.put("is_pending",0);
      if(resolver.update(target,values,null,null)!=1)throw new IOException("相册发布失败");
      ok=true;
      return Map.of("startUs",start,"uri",target.toString());
    }finally{if(!ok)resolver.delete(target,null,null);}
  }
  static long copy(MediaExtractor ex,FileDescriptor fd,int rotation,long us,long end,AiFrames.Guard guard)throws IOException{
    var mux=new MediaMuxer(fd,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    try{
      int video=-1,audio=-1;
      for(int i=0;i<ex.getTrackCount();i++){
        String type=ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME,"");
        if(type.startsWith("video/")&&video<0)video=i;
        if(type.startsWith("audio/")&&audio<0)audio=i;
      }
      if(video<0)throw new IOException("无视频轨");
      ex.seekTo(us,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      long start=ex.getSampleTime();
      if(start<0||start>=end||(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)==0)throw new IOException("无可用关键帧");
      // Extractor returns decode order. A later B picture may still need a
      // reference with PTS beyond the requested boundary. Keep only through
      // the last in-range picture in decode order, including its dependencies.
      int seen=0,last=0;
      while(ex.getSampleTrackIndex()==video){
        if((seen&31)==0)guard.check();
        long pts=ex.getSampleTime();
        if(pts>=end&&(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0)break;
        seen++;
        if(pts>=start&&pts<end)last=seen;
        if(!ex.advance())break;
      }
      if(last==0)throw new IOException("片段没有可用画面");
      ex.seekTo(us,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      if(ex.getSampleTime()!=start)throw new IOException("关键帧定位已变化");
      int v=mux.addTrack(ex.getTrackFormat(video));
      int a=-1;
      if(audio>=0){a=mux.addTrack(ex.getTrackFormat(audio));ex.selectTrack(audio);}
      mux.setOrientationHint(rotation);
      mux.start();
      var info=new MediaCodec.BufferInfo();
      var buffer=ByteBuffer.allocateDirect(256*1024);
      int count=0,index=0;
      while(ex.getSampleTrackIndex()>=0){
        long pts=ex.getSampleTime();
        boolean isVideo=ex.getSampleTrackIndex()==video;
        boolean keep=isVideo?++index<=last:pts<end;
        if(!keep){
          ex.unselectTrack(ex.getSampleTrackIndex());
          if(isVideo&&a<0)break;
          continue;
        }
        if(pts>=start){
          guard.check();
          long n=ex.getSampleSize();
          if(n<=0||n>16*1024*1024)throw new IOException("片段数据异常");
          if(n>buffer.capacity())buffer=ByteBuffer.allocateDirect((int)n);
          buffer.clear();
          int got=ex.readSampleData(buffer,0);
          if(got!=n)throw new IOException("读取不完整");
          if(isVideo)count++;
          info.set(0,got,pts-start,(ex.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
          mux.writeSampleData(isVideo?v:a,buffer,info);
        }
        if(!ex.advance())break;
      }
      if(count==0)throw new IOException("无可保存画面");
      mux.stop();
      return start;
    }finally{mux.release();}
  }
}
