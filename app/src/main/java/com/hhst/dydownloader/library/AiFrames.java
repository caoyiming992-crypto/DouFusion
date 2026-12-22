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
  record Source(int slot,ResourceEntity still,ResourceEntity video,ResourceEntity combined){}
  static List<Source> sources(ResourceEntity root,List<ResourceEntity> children){
    var map=new TreeMap<Integer,ResourceEntity[]>();
    // A video may carry an independent cover child. Only content rows require an album index.
    var content=children.isEmpty()?List.of(root):children.stream()
        .filter(r->r.sourceKey==null||!r.sourceKey.endsWith("#cover")).toList();
    for(var row:content){
      String key=row.sourceKey;
      if(key!=null&&key.endsWith("#cover"))continue;
      int orig=SourceKeyUtils.markerIndex(key,"#still-original:");
      int clip=SourceKeyUtils.markerIndex(key,"#motion-original:");
      int index=Math.max(Math.max(orig,clip),SourceKeyUtils.imageLeafIndex(key));
      if(index<0&&content.size()>1)throw new IllegalArgumentException("图集序号不明");
      var pair=map.computeIfAbsent(Math.max(0,index),k->new ResourceEntity[4]);
      if(orig>=0)pair[1]=row;
      else if(SourceKeyUtils.liveIndex(key)>=0)pair[3]=row;
      else if(clip>=0||row.type==CardType.VIDEO)pair[2]=row;
      else pair[0]=row;
    }
    return map.entrySet().stream().map(e->{
      var a=e.getValue();
      return new Source(e.getKey(),a[1]!=null?a[1]:a[0]!=null?a[0]:a[3],a[2]!=null?a[2]:a[3],a[3]);
    }).toList();
  }

  interface Consumer { void accept(ResourceEntity item,int slot,long ms,byte[] jpeg)throws IOException; }
  interface Guard {void check()throws IOException;}
  static byte[] analyzeImage(Bitmap b)throws IOException{
    int lo=255,hi=0,first=b.getPixel(0,0);boolean uniform=true;
    for(int y=1;y<32;y+=2)for(int x=1;x<32;x+=2){
      int color=b.getPixel(b.getWidth()*x/32,b.getHeight()*y/32);
      if(color!=first)uniform=false;
      int v=(77*android.graphics.Color.red(color)+150*android.graphics.Color.green(color)+29*android.graphics.Color.blue(color))>>8;
      lo=Math.min(lo,v);hi=Math.max(hi,v);
    }
    // Grid hits can all land on the background of a small centred subject.
    // Only the suspect thumbnails need the exact pass, one reusable row at a time.
    if(uniform||hi-lo<3&&(hi<10||lo>245)){
      int[] line=new int[b.getWidth()];
      boolean blank=true;
      outer:for(int y=0;y<b.getHeight();y++){
        b.getPixels(line,0,line.length,0,y,line.length,1);
        for(int pixel:line)if(Math.abs((pixel&255)-(first&255))>=8||
            Math.abs((pixel>>8&255)-(first>>8&255))>=8||Math.abs((pixel>>16&255)-(first>>16&255))>=8){
          blank=false;break outer;
        }
      }
      if(blank){b.recycle();throw new IOException("空白画面");}
    }
    return encode(b);
  }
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
    return collect(ai,work,precision,allowPreview,guard,sink,Set.of(),new LinkedHashMap<>());
  }
  static String collect(AiLibrary ai,long work,String precision,boolean allowPreview,Guard guard,Sink sink,Set<String> only,Map<String,String> gaps)throws IOException{
    var dao=ai.index.db.resourceDao();
    var root=dao.getById(work);
    if(root==null)throw new FileNotFoundException();
    var list=sources(root,dao.getByParentId(work));
    var book=ai.book();
    var c=ai.context;
    int slots=Math.min(list.size(),book.profile.path("albumMaxPerWork").asInt());
    int left=book.profile.path("maxTotalPerMixedWork").asInt(),missing=0,movies=0,shown=0;
    IOException last=null;
    for(int i=0;i<slots;i++){
      var source=list.get(uniform(i,slots,list.size()));
      int quota=left/(slots-i);
      for(boolean still:List.of(true,false)){
        var row=still?source.still():source.video();
        if(row==null)continue;
        String key=row.id+(still?":still":":motion");
        if(!only.isEmpty()&&!only.contains(key))continue;
        if(!still)movies++;
        if(quota<=0){missing++;continue;}
        guard.check();
        int n=0;
        int[] sent={0};
        Sink pass=(r,s,ms,t,bytes)->{
          try{sink.accept(r,s,ms,t,bytes);sent[0]++;}
          catch(AiLibrary.Halt h){throw h;}
          catch(IOException e){throw new UncheckedIOException(e);}
        };
        String issue="本地文件不可访问";
        try{
        String ref=LibraryCopies.resolve(c,row);
        if(source.combined()!=null&&source.combined()!=row&&(ref==null||!StorageReferenceUtils.exists(c,ref))){
          var alternate=LibraryCopies.resolve(c,source.combined());
          if(alternate!=null&&!StorageReferenceUtils.isRemoteReference(alternate)&&StorageReferenceUtils.exists(c,alternate)){
            row=source.combined();ref=alternate;
          }
        }
        if(ref==null||StorageReferenceUtils.isRemoteReference(ref)||!StorageReferenceUtils.exists(c,ref)){
          if(allowPreview){
            long itemId=row.id;
            var candidates=PreviewJob.frames(c,row).stream().filter(f->((long)f.get("atMs")<0)==still&&(long)f.get("item")==itemId).toList();
            int take=Math.min(quota,Math.min(candidates.size(),still?1:book.cap(60000,precision)));
            for(int k=0;k<take;k++){
              guard.check();
              long ms=(long)candidates.get(uniform(k,take,candidates.size())).get("atMs");
              byte[] bytes=PreviewJob.read(c,row.id,ms);
              if(bytes==null)continue;
              Bitmap preview=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
              if(preview==null)continue;
              pass.accept(row,source.slot(),ms,"preview",analyzeImage(preview));n++;
            }
          }
        }else if(still){
          pass.accept(row,source.slot(),-1,"still",analyzeImage(LocalImage.decode(c,ref,book.profile.path("maxLongEdgePx").asInt())));n++;
        }else{
          n=AdaptiveFrames.video(c,row,source.slot(),book,precision,quota,guard,
              (item,slot,ms,jpeg)->pass.accept(item,slot,ms,"frame",jpeg));
        }
        if(n==0&&ref!=null&&StorageReferenceUtils.exists(c,ref)){
          issue="抽帧无有效画面";
          last=new AiLibrary.Halt(issue);
        }
        }catch(UncheckedIOException e){throw e.getCause();}
        catch(AiLibrary.Halt h){throw h;}
        catch(IOException|SecurityException|IllegalArgumentException|IllegalStateException e){
          n=sent[0];issue=e instanceof SecurityException?"读取权限失效":e instanceof FileNotFoundException?"本地文件不可访问":
              "空白画面".equals(e.getMessage())?"空白画面，未提交":"无法编码画面".equals(e.getMessage())?"图片编码失败":still?"静态图解码失败":"动态轨解码失败";
          last=new IOException(issue,e);
        }
        if(n==0){missing++;gaps.put(key,"第"+(i+1)+"项"+(still?"静态":"动态")+" · "+issue);}

        left-=n;quota-=n;shown+=n;
      }
    }
    if(shown==0){if(last!=null)throw last;if(missing>0)throw new FileNotFoundException();throw new AiLibrary.Halt("信息不足");}
    return precision+" · "+shown+" 帧 · "+slots+"/"+list.size()+" 项"+(movies>0?" · 视频局部采样":"")+(missing>0?" · 未覆盖 "+missing+" 轨":"");
  }
}
