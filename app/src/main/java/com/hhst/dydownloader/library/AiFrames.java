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
    if(content.isEmpty()&&root.type==CardType.VIDEO)content=List.of(root);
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

  private static List<Map<String,Object>> previewTrack(Context c,ResourceEntity row,boolean still){
    return PreviewJob.frames(c,row).stream()
        .filter(f->((long)f.get("atMs")<0)==still&&(long)f.get("item")==row.id).toList();
  }

  static Set<String> outstanding(AiLibrary ai,long work,com.fasterxml.jackson.databind.JsonNode saved)throws IOException{
    var keys=new LinkedHashSet<String>();
    if(!saved.path("repair").asBoolean()){
      saved.path("missing").forEach(k->keys.add(k.asText()));
      return keys;
    }
    var dao=ai.index.db.resourceDao();
    var root=dao.getById(work);
    if(root==null)throw new FileNotFoundException();
    var settled=saved.path("paidTracks");
    for(var source:sources(root,dao.getByParentId(work))){
      for(boolean still:List.of(true,false)){
        var item=still?source.still():source.video();
        String suffix=still?":still":":motion";
        if(item==null||settled.has(item.id+suffix))continue;
        // The combined file can have supplied exactly this half of a logical
        // live item when a separate original was inaccessible on the first run.
        if(source.combined()==null||!settled.has(source.combined().id+suffix))keys.add(item.id+suffix);
      }
    }
    return keys;
  }

  interface Consumer { void accept(ResourceEntity item,int slot,long ms,Bitmap image)throws IOException; }
  interface Guard {void check()throws IOException;}
  static byte[] analyzeImage(Bitmap b)throws IOException{return encode(checked(b));}
  private static Bitmap checked(Bitmap b)throws IOException{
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
    return b;
  }
  static byte[] encode(Bitmap b)throws IOException{
    try{return jpeg(b);}finally{b.recycle();}
  }
  // The caller still owns the source (e.g. for lossless crops).
  static byte[] jpeg(Bitmap b)throws IOException{
    try(var buf=new ByteArrayOutputStream()){
      if(!b.compress(Bitmap.CompressFormat.JPEG,83,buf))throw new IOException("无法编码画面");
      return buf.toByteArray();
    }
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
        attach(retriever,fd,range.offset(),range.length());
      }else attach(retriever,fd,0,-1);
      return retriever;
    }catch(IOException|RuntimeException e){retriever.release();throw e;}
  }
  // MediaMetadataRetriever throws a plain RuntimeException for corrupt video tracks.
  // Convert the failure at the decoder boundary so the next item can still run.
  private static void attach(MediaMetadataRetriever retriever,FileDescriptor fd,long start,long length)throws IOException{
    try{
      if(length<0)retriever.setDataSource(fd);else retriever.setDataSource(fd,start,length);
    }catch(SecurityException e){throw e;}
    catch(RuntimeException e){throw new IOException("视频轨道无法读取",e);}
  }
  record Bounds(int width,int height){}
  static Bounds bounds(MediaMetadataRetriever r,int edge){
    int w=Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
    int h=Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
    double scale=Math.min(1d,edge/(double)Math.max(w,h));
    return new Bounds(Math.max(1,(int)Math.round(w*scale)),Math.max(1,(int)Math.round(h*scale)));
  }
  static Bitmap frame(MediaMetadataRetriever r,long ms,int edge)throws IOException{
    return frame(r,ms,bounds(r,edge));
  }
  static Bitmap frame(MediaMetadataRetriever r,long ms,Bounds target)throws IOException{
    var b=r.getScaledFrameAtTime(ms*1000,MediaMetadataRetriever.OPTION_CLOSEST,target.width,target.height);
    if(b==null)throw new IOException("视频无法取帧");
    return b;
  }
  static byte[] thumb(Context c,ResourceEntity row,long ms,int edge)throws IOException{
    if(ms<0)return encode(LocalImage.decode(c,LibraryCopies.resolve(c,row),edge));
    try(var r=open(c,row)){return encode(frame(r,ms,edge));}
  }
  interface Sink {void accept(ResourceEntity row,int slot,long ms,String track,byte[] jpeg)throws IOException;}
  static int uniform(int i,int n,int total){return n==1?0:(int)Math.round(i*(total-1d)/(n-1));}
  static String collect(AiLibrary ai,long work,String precision,boolean allowPreview,Guard guard,Sink sink)throws IOException{
    return collect(ai,work,precision,allowPreview,guard,sink,Set.of(),new LinkedHashMap<>());
  }
  static String collect(AiLibrary ai,long work,String precision,boolean allowPreview,Guard guard,Sink sink,Set<String> only,Map<String,String> gaps)throws IOException{
    return read(ai,work,precision,allowPreview,guard,(row,slot,ms,track,bitmap)->
        sink.accept(row,slot,ms,track,encode(bitmap)),only,gaps);
  }
  interface View { void accept(ResourceEntity row,int slot,long ms,String track,Bitmap image)throws IOException; }
  static String read(AiLibrary ai,long work,String precision,boolean allowPreview,Guard guard,View sink,Set<String> only,Map<String,String> gaps)throws IOException{
    return read(ai,work,precision,allowPreview,guard,sink,only,gaps,null);
  }
  static String read(AiLibrary ai,long work,String precision,boolean allowPreview,Guard guard,View sink,Set<String> only,Map<String,String> gaps,Movement240 movement)throws IOException{
    var dao=ai.index.db.resourceDao();
    var root=dao.getById(work);
    if(root==null)throw new FileNotFoundException();
    var list=sources(root,dao.getByParentId(work));
    var book=ai.book();
    var c=ai.context;
    int pending=only.isEmpty()?Math.max(0,root.childrenNum-list.size()):0;
    if(!only.isEmpty())list=list.stream().filter(x->x.still()!=null&&only.contains(x.still().id+":still")
        ||x.video()!=null&&only.contains(x.video().id+":motion")).toList();
    int slots=Math.min(list.size(),book.profile.path("albumMaxPerWork").asInt());
    int left=book.profile.path("maxTotalPerMixedWork").asInt(),missing=0,movies=0,shown=0;
    IOException last=null;
    int used=0;
    for(int index=0;index<list.size();index++){
      var source=list.get(index);
      boolean selected=used<slots&&uniform(used,slots,list.size())==index;
      int i=source.slot();
      int quota=selected?left/(slots-used++):0;
      for(boolean still:List.of(true,false)){
        var row=still?source.still():source.video();
        if(row==null)continue;
        String key=row.id+(still?":still":":motion");
        if(!only.isEmpty()&&!only.contains(key))continue;
        if(!still)movies++;
        if(quota<=0){
          missing++;
          gaps.put(key,"第"+(i+1)+"项"+(still?"静态":"动态")+" · 本次采样额度已用完");
          continue;
        }
        guard.check();
        int n=0;
        int[] sent={0};
        boolean interrupted=false;
        View pass=(r,s,ms,t,image)->{
          try{sink.accept(r,s,ms,t,image);sent[0]++;}
          catch(AiLibrary.Halt h){throw h;}
          catch(IOException e){throw new UncheckedIOException(e);}
          catch(IllegalStateException|IllegalArgumentException e){
            throw new UncheckedIOException(new IOException("画面处理失败",e));
          }
          finally{if(!image.isRecycled())image.recycle();}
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
            var candidates=previewTrack(c,row,still);
            if(candidates.isEmpty()&&source.combined()!=null&&source.combined()!=row){
              row=source.combined();
              candidates=previewTrack(c,row,still);
            }
            int take=Math.min(quota,Math.min(candidates.size(),still?1:book.cap(60000,precision)));
            for(int k=0;k<take;k++){
              guard.check();
              long ms=(long)candidates.get(uniform(k,take,candidates.size())).get("atMs");
              byte[] bytes=PreviewJob.read(c,row.id,ms);
              if(bytes==null)continue;
              Bitmap preview=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
              if(preview==null)continue;
              pass.accept(row,source.slot(),ms,"preview",checked(preview));n++;
            }
          }
        }else if(still){
          pass.accept(row,source.slot(),-1,"still",checked(LocalImage.decode(c,ref,book.profile.path("maxLongEdgePx").asInt())));n++;
        }else{
          n=AdaptiveFrames.video(c,row,source.slot(),book,precision,quota,guard,movement,
              (item,slot,ms,bitmap)->pass.accept(item,slot,ms,"frame",bitmap));
        }
        if(n==0&&ref!=null&&StorageReferenceUtils.exists(c,ref)){
          issue="抽帧无有效画面";
          last=new AiLibrary.Halt(issue);
        }
        }catch(UncheckedIOException e){throw e.getCause();}
        catch(AiLibrary.Halt h){throw h;}
        catch(IOException|SecurityException|IllegalArgumentException|IllegalStateException e){
          interrupted=true;n=sent[0];issue=e instanceof SecurityException?"读取权限失效":e instanceof FileNotFoundException?"本地文件不可访问":
              "空白画面".equals(e.getMessage())?"空白画面，未提交":"无法编码画面".equals(e.getMessage())?"图片编码失败":still?"静态图解码失败":"动态轨解码失败";
          last=new IOException(issue,e);
        }
        if(interrupted||n==0){missing++;gaps.put(key,"第"+(i+1)+"项"+(still?"静态":"动态")+" · "+issue);}

        left-=n;quota-=n;shown+=n;
      }
    }
    if(shown==0){if(last!=null)throw last;if(missing>0)throw new FileNotFoundException();throw new AiLibrary.Halt("信息不足");}
    return precision+" · "+shown+" 帧 · "+slots+"/"+(list.size()+pending)+" 项"+(pending>0?" · 未覆盖 "+pending+" 项，等待补轨":"")+(movies>0?" · 视频局部采样":"")+(missing>0?" · 未覆盖 "+missing+" 轨":"");
  }
}
