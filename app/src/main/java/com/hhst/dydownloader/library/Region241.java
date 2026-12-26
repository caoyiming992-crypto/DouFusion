package com.hhst.dydownloader.library;

import android.graphics.*;
import android.media.ExifInterface;
import android.media.MediaExtractor;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.util.*;
import io.flutter.plugin.common.MethodCall;
import java.io.*;
import java.util.*;

/** Coordinates and checksums are in the same upright media space as the inference input.
 * No views, overlay pixels or client-provided JPEGs are used as evidence. */
final class Region241 {
  final AiLibrary ai;
  final AiIndex db;
  Region241(AiLibrary ai){this.ai=ai;db=ai.index;}
  static long num(Map<?,?> m,String k){return m.get(k) instanceof Number n?n.longValue():0;}
  static final String TRANSFORM="upright-half-open-v1";
  record Frame(Bitmap picture,int width,int height,int angle,boolean mirrored,long us,long duration) implements AutoCloseable{
    @Override public void close(){picture.recycle();}
    String point(){return new FramePair.Identity().of(us<0?"still":"frame",us<0?-1:us/1000,picture);}
  }
  static Rect pixels(int width,int height,List<? extends Number> rect)throws AiLibrary.Halt{
    if(rect.size()!=4)throw new AiLibrary.Halt("请先画框");
    double[] v=rect.stream().mapToDouble(Number::doubleValue).toArray();
    for(double n:v)if(!Double.isFinite(n)||n<0||n>1)throw new AiLibrary.Halt("框超出画面");
    var box=new Rect((int)Math.floor(v[0]*width),(int)Math.floor(v[1]*height),(int)Math.ceil(v[2]*width),(int)Math.ceil(v[3]*height));
    if(box.width()<24||box.height()<24||box.width()*(long)box.height()<1200)throw new AiLibrary.Halt("框太小，请重新选择");
    return box;
  }
  static void check(Bitmap bmp,Rect box)throws AiLibrary.Halt{
    int size=64;
    int[] gray=new int[size*size];
    int bright=0;
    double lap=0;
    for(int y=0;y<size;y++)for(int x=0;x<size;x++){
      int p=bmp.getPixel(box.left+x*box.width()/size,box.top+y*box.height()/size);
      gray[y*size+x]=(3*Color.red(p)+6*Color.green(p)+Color.blue(p))/10;
      if(gray[y*size+x]>20&&Color.alpha(p)>96)bright++;
    }
    for(int i=size+1;i<gray.length-size-1;i++)if(i%size!=0&&i%size!=size-1){
      int d=4*gray[i]-gray[i+1]-gray[i-1]-gray[i-size]-gray[i+size];
      lap+=d*d;
    }
    if(bright<gray.length/40||lap/gray.length<18)throw new AiLibrary.Halt("选区太暗或太模糊，请移动框或换一帧");
  }
  long revision(long work){return db.value("SELECT revision FROM df_media WHERE work=?",work);}
  List<AiFrames.Source> sources(long work)throws AiLibrary.Halt{
    if(LibraryLock.blocked(ai.context)||db.value("SELECT 1 FROM library_works w WHERE id=? AND "+Device231.SAFE,work)==0)
      throw new AiLibrary.Halt("此作品不可用于框选");
    var dao=db.db.resourceDao();var root=dao.getById(work);
    if(root==null)throw new AiLibrary.Halt("作品已变化");
    return AiFrames.sources(root,dao.getByParentId(work));
  }
  private boolean available(ResourceEntity row){
    String ref=row==null?null:LibraryCopies.resolve(ai.context,row);
    return ref!=null&&!StorageReferenceUtils.isRemoteReference(ref)&&StorageReferenceUtils.exists(ai.context,ref);
  }
  ResourceEntity resource(AiFrames.Source src,boolean still)throws AiLibrary.Halt{
    var row=still?src.still():src.video();
    if(available(row))return row;
    if(row!=src.combined()&&available(src.combined()))return src.combined();
    throw new AiLibrary.Halt(still?"没有可读静图，请重新关联原件":"找不到可读动态轨，请切换画面");
  }
  static boolean owns(AiFrames.Source s,long item){
    return s.video()!=null&&s.video().id==item||s.still()!=null&&s.still().id==item||s.combined()!=null&&s.combined().id==item;
  }
  Map<String,Object> frame(MethodCall call)throws IOException{
    Map<?,?> args=(Map<?,?>)call.arguments;
    long id=num(args,"id"),item=num(args,"item");
    var all=sources(id);
    long version=revision(id);
    var choices=new ArrayList<Map<String,Object>>();
    AiFrames.Source src=null;
    for(var v:all){
      if(item!=0?owns(v,item):!args.containsKey("slot")?src==null:v.slot()==num(args,"slot"))src=v;
      choices.add(Map.of("slot",v.slot(),"still",v.still()!=null,"motion",v.video()!=null));
    }
    if(src==null)throw new AiLibrary.Halt("媒体项已变化，请重新选择");
    boolean still=switch(Objects.toString(args.get("track"),"")){
      case "still"->true;
      case "frame"->false;
      default->src.still()!=null;
    };
    var row=resource(src,still);
    try(var f=read(row,still,num(args,"us"),(int)num(args,"step"),this::guard)){
      guard();
      String key=f.point();
      var out=new ByteArrayOutputStream();
      if(!f.picture.compress(Bitmap.CompressFormat.PNG,100,out))throw new AiLibrary.Halt("画面编码失败");
      var info=new HashMap<String,Object>();
      info.put("work",id);info.put("slot",src.slot());info.put("item",row.id);info.put("track",still?"still":"frame");
      info.put("us",f.us);info.put("duration",f.duration);info.put("orientation",f.angle);info.put("mirror",f.mirrored);
      info.put("width",f.width);info.put("height",f.height);info.put("media",version);info.put("point",key);
      info.put("transform",TRANSFORM);info.put("choices",choices);info.put("picture",out.toByteArray());
      return info;
    }
  }
  void guard()throws AiLibrary.Halt{
    if(LibraryLock.blocked(ai.context))throw new AiLibrary.Halt("请解锁媒体库");
    if(db.busy())throw new AiLibrary.Halt("下载优先，请稍后再选画面");
  }
  Frame read(ResourceEntity row,boolean still,long target,int step,AiFrames.Guard guard)throws IOException{
    guard.check();
    int edge=ai.book().profile.path("maxLongEdgePx").asInt();
    if(still){
      var ref=LibraryCopies.resolve(ai.context,row);
      var resolver=ai.context.getContentResolver();
      int rotation=0;boolean mirror=false;
      boolean content=StorageReferenceUtils.isContentReference(ref);
      try(var in=content?resolver.openInputStream(StorageReferenceUtils.parseReference(ref)):new FileInputStream(ref)){
        if(in==null)throw new FileNotFoundException();
        var exif=new ExifInterface(in);
        int n=exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
        mirror=n==2||n==4||n==5||n==7;
        rotation=switch(n){case 5,6->90;case 3,4->180;case 7,8->270;default->0;};
      }
      var size=LocalImage.inspect(content?ImageDecoder.createSource(resolver,StorageReferenceUtils.parseReference(ref)):ImageDecoder.createSource(new File(ref)));
      var bitmap=LocalImage.decode(ai.context,ref,edge);
      // ImageDecoder applies EXIF including transposition. Never rotate a second time.
      return new Frame(bitmap,size.width(),size.height(),rotation,mirror,-1,0);
    }
    return AdaptiveFrames.readVideo(ai.context,row,(ex,format,rotation,duration)->{
      long at=Math.max(0,Math.min(target,duration-1));
      ex.seekTo(Math.max(0,at-(step<0?1:0)),MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      // The extractor can be in decode order. Select by actual PTS, then require that exact decoder output.
      long chosen=-1;int after=0;
      while(ex.getSampleTime()>=0){
        long us=ex.getSampleTime();
        if((step==0||step<0&&us<at||step>0&&us>at)&&(chosen<0||Math.abs(us-at)<Math.abs(chosen-at)))chosen=us;
        if(us>at&&++after>=20||!ex.advance())break;
      }
      if(chosen<0)throw new AiLibrary.Halt(step<0?"已到第一帧":"已到最后一帧");
      Frame[] captured={null};
      AdaptiveFrames.pass(ex,format,new long[]{chosen},true,guard,null,(pts,img)->{
        var p=AdaptiveFrames.Picture.from(img);
        var bmp=AdaptiveFrames.rgb(p,rotation,edge);
        int w=p.area().width(),h=p.area().height();
        captured[0]=new Frame(bmp,rotation%180==0?w:h,rotation%180==0?h:w,rotation,false,pts,duration);
        return null;
      });
      if(captured[0]==null)throw new AiLibrary.Halt("这一帧无法解码，请微调时间");
      return captured[0];
    });
  }
}
