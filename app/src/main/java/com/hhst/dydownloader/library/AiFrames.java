package com.hhst.dydownloader.library;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.ParcelFileDescriptor;
import android.net.Uri;
import com.hhst.dydownloader.db.*;
import com.hhst.dydownloader.util.*;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import java.io.*;
import java.util.*;

final class AiFrames {
  record Source(int slot,ResourceEntity still,ResourceEntity video){}
  static List<Source> sources(ResourceEntity root,List<ResourceEntity> children){
    var map=new TreeMap<Integer,ResourceEntity[]>();
    for(var row:children.isEmpty()?List.of(root):children){
      String key=row.sourceKey;
      if(key!=null&&key.endsWith("#cover"))continue;
      int orig=SourceKeyUtils.markerIndex(key,"#still-original:");
      int clip=SourceKeyUtils.markerIndex(key,"#motion-original:");
      int index=Math.max(Math.max(orig,clip),SourceKeyUtils.imageLeafIndex(key));
      if(index<0&&!children.isEmpty()&&children.size()>1)throw new IllegalArgumentException("图集序号不明");
      var pair=map.computeIfAbsent(Math.max(0,index),k->new ResourceEntity[4]);
      if(orig>=0)pair[1]=row;
      else if(clip>=0||row.type==CardType.VIDEO)pair[2]=row;
      else if(SourceKeyUtils.liveIndex(key)>=0)pair[3]=row;
      else pair[0]=row;
    }
    return map.entrySet().stream().map(e->{
      var a=e.getValue();
      return new Source(e.getKey(),a[1]!=null?a[1]:a[0]!=null?a[0]:a[3],a[2]!=null?a[2]:a[3]);
    }).toList();
  }

  interface Consumer { void accept(ResourceEntity item,int slot,long ms,byte[] jpeg)throws IOException; }
  interface Guard {void check()throws IOException;}
  static byte[] encode(Bitmap b)throws IOException{
    try(var buf=new ByteArrayOutputStream()){
      if(!b.compress(Bitmap.CompressFormat.JPEG,83,buf))throw new IOException("无法编码画面");
      return buf.toByteArray();
    }finally{b.recycle();}
  }
  private static MediaMetadataRetriever open(Context c,ResourceEntity row)throws IOException{
    return open(c,row,LibraryCopies.resolve(c,row));
  }
  static MediaMetadataRetriever open(Context c,ResourceEntity row,String ref)throws IOException{
    if(ref==null||StorageReferenceUtils.isRemoteReference(ref))throw new FileNotFoundException();
    var retriever=new MediaMetadataRetriever();
    try(var pfd=StorageReferenceUtils.isContentReference(ref)?
        c.getContentResolver().openFileDescriptor(Uri.parse(ref),"r"):
        ParcelFileDescriptor.open(new File(ref),ParcelFileDescriptor.MODE_READ_ONLY)){
      if(pfd==null)throw new FileNotFoundException();
      var fd=pfd.getFileDescriptor();
      if(SourceKeyUtils.liveIndex(row.sourceKey)>=0){
        var range=MotionPhotoWriter.findEmbeddedMp4Range(fd,pfd.getStatSize());
        if(range==null)throw new IOException("未找到实况片段");
        retriever.setDataSource(fd,range.offset(),range.length());
      }else retriever.setDataSource(fd);
      return retriever;
    }catch(IOException|RuntimeException e){retriever.release();throw e;}
  }
  static Bitmap frame(MediaMetadataRetriever r,long ms,int edge)throws IOException{
    int w=Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
    int h=Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
    double scale=Math.min(1d,edge/(double)Math.max(w,h));
    var b=r.getScaledFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST,
        Math.max(1,(int)Math.round(w*scale)),Math.max(1,(int)Math.round(h*scale)));
    if(b==null)throw new IOException("视频无法取帧");
    return b;
  }
  static byte[] thumb(Context c,ResourceEntity row,long ms)throws IOException{
    if(ms<0)return encode(LocalImage.decode(c,LibraryCopies.resolve(c,row),368));
    try(var r=open(c,row)){return encode(frame(r,ms,368));}
  }
  interface Sink {void accept(ResourceEntity row,int slot,long ms,String track,byte[] jpeg)throws IOException;}
  static int uniform(int i,int n,int total){return n==1?0:(int)Math.round(i*(total-1d)/(n-1));}
  static String collect(AiLibrary ai,long work,String precision,boolean allowPreview,Guard guard,Sink sink)throws IOException{
    var dao=ai.index.db.resourceDao();
    var root=dao.getById(work);
    if(root==null)throw new FileNotFoundException();
    var list=sources(root,dao.getByParentId(work));
    var book=ai.book();
    var c=ai.context;
    int slots=Math.min(list.size(),book.profile.path("albumMaxPerWork").asInt());
    int left=book.profile.path("maxTotalPerMixedWork").asInt(),missing=0,movies=0,shown=0;
    for(int i=0;i<slots;i++){
      var source=list.get(uniform(i,slots,list.size()));
      int quota=left/(slots-i);
      for(boolean still:List.of(true,false)){
        var row=still?source.still():source.video();
        if(row==null)continue;
        if(!still)movies++;
        if(quota<=0){missing++;continue;}
        guard.check();
        int n=0;
        String ref=LibraryCopies.resolve(c,row);
        if(ref==null||StorageReferenceUtils.isRemoteReference(ref)||!StorageReferenceUtils.exists(c,ref)){
          if(allowPreview){
            var candidates=PreviewJob.frames(c,row).stream().filter(f->((long)f.get("atMs")<0)==still&&(long)f.get("item")==row.id).toList();
            int take=Math.min(quota,Math.min(candidates.size(),still?1:book.cap(60000,precision)));
            for(int k=0;k<take;k++){
              guard.check();
              long ms=(long)candidates.get(uniform(k,take,candidates.size())).get("atMs");
              byte[] bytes=PreviewJob.read(c,row.id,ms);
              if(bytes==null)continue;
              Bitmap preview=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
              if(preview==null)continue;
              sink.accept(row,source.slot(),ms,"preview",encode(preview));n++;
            }
          }
        }else if(still){
          sink.accept(row,source.slot(),-1,"still",encode(LocalImage.decode(c,ref,book.profile.path("maxLongEdgePx").asInt())));n++;
        }else{
          n=AdaptiveFrames.video(c,row,source.slot(),book,precision,quota,guard,
              (item,slot,ms,jpeg)->sink.accept(item,slot,ms,"frame",jpeg));
        }
        if(n==0)missing++;
        left-=n;quota-=n;shown+=n;
      }
    }
    if(shown==0){if(missing>0)throw new FileNotFoundException();throw new AiLibrary.Halt("信息不足");}
    return precision+" · "+shown+" 帧 · "+slots+"/"+list.size()+" 项"+(movies>0?" · 视频局部采样":"")+(missing>0?" · 未覆盖 "+missing+" 轨":"");
  }
}
