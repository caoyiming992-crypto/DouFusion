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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Sparse luma pass followed by decoding selected presentation timestamps only. */
final class AdaptiveFrames {
  record Point(long us,int[] y,int detail){
    Point(long us,int[] y){this(us,y,clarity(y));}
  }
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
  static int clarity(int[] y){
    int lo=255,hi=0,sharp=0;
    for(int i=0;i<y.length;i++){
      lo=Math.min(lo,y[i]);hi=Math.max(hi,y[i]);
      if(i%32>0)sharp=Math.max(sharp,Math.abs(y[i]-y[i-1]));
      if(i>=32)sharp=Math.max(sharp,Math.abs(y[i]-y[i-32]));
    }
    return hi>30&&lo<223&&hi-lo>=10&&sharp>=8?sharp:0;
  }
  static long[] select(List<Point> raw,int cap){
    var samples=new ArrayList<Point>();
    for(var p:raw)add(samples,p,cap);
    return selectDistinct(samples,cap);
  }
  private static boolean add(List<Point> samples,Point p,int cap){
    if(p.detail==0)return false;
    if(!samples.isEmpty()){
      var prior=samples.get(samples.size()-1);
      if(prior.us>=p.us)return false;
      if(delta(prior.y,p.y)<4){
        // Ordinary motion windows keep the earlier anchor. Only the four-view
        // protocol compares the focus of equivalent neighbouring poses.
        if(cap!=4||p.detail<=prior.detail)return false;
        samples.remove(samples.size()-1);
      }
    }
    return samples.add(p);
  }
  private static long[] selectDistinct(List<Point> samples,int cap){return selectDistinct(samples,cap,0);}
  private static long[] selectDistinct(List<Point> samples,int cap,long timeline){
    if(samples.isEmpty()||cap<=0)return new long[0];
    if(cap==4)return four(samples,timeline);
    if(samples.size()<=cap)return samples.stream().mapToLong(Point::us).toArray();
    if(cap==1)return new long[]{samples.get(samples.size()/2).us};
    long start=timeline>0?0:samples.get(0).us,span=Math.max(timeline,samples.get(samples.size()-1).us-start+1);
    var keep=new TreeSet<Long>();
    int next=0;
    for(int bin=0;bin<cap;bin++){
      int first=next,detail=0;
      while(next<samples.size()&&Math.max(0,(samples.get(next).us-start)*cap-1)/span==bin){
        detail=Math.max(detail,samples.get(next++).detail);
      }
      int best=-1,rank=-1;
      for(int i=first;i<next;i++){
        var p=samples.get(i);
        // Suppress a near featureless fade or defocus only when the same
        // interval has a clearly sharper alternative. Keep the time budget.
        if(p.detail<24&&3*p.detail<detail)continue;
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
        Long lo=keep.floor(p.us),hi=keep.ceiling(p.us);
        long distance=Math.min(lo==null?Long.MAX_VALUE:p.us-lo,hi==null?Long.MAX_VALUE:hi-p.us);
        if(distance>far){far=distance;choice=p.us;}
      }
      keep.add(choice);
    }
    return keep.stream().mapToLong(Long::longValue).toArray();
  }
  // Four-frame plan. Select on the actual decoded luma, independent of the encoder.
  // An unfilled time quarter wins over an already represented one, unless its
  // only remaining frames repeat an earlier pose. Never pad a static clip.
  private static long[] four(List<Point> candidates,long duration){
    long first=duration>0?0:candidates.get(0).us;
    long span=Math.max(duration,candidates.get(candidates.size()-1).us-first+1);
    int peak=0;
    for(var p:candidates)peak=Math.max(peak,p.detail);
    int[] distance=new int[candidates.size()];
    for(int i=0;i<candidates.size();i++){
      var p=candidates.get(i);
      if(p.detail<24&&p.detail*3<peak)continue;
      if(i>0&&i+1<candidates.size()){
        var left=candidates.get(i-1);var right=candidates.get(i+1);
        if(delta(left.y,right.y)<12&&delta(left.y,p.y)>48&&p.detail*2<Math.min(left.detail,right.detail))continue;
      }
      int twin=0;
      while(twin<i&&(distance[twin]==0||delta(candidates.get(twin).y,p.y)>=4))twin++;
      if(twin<i){
        if(distance[twin]>=p.detail)continue;
        distance[twin]=0;
      }
      distance[i]=p.detail;
    }
    long[] keep=new long[4];
    int used=0,mask=0;
    while(used<4){
      int best=-1,rank=-1,bit=0;
      for(int i=0;i<candidates.size();i++){
        if(distance[i]==0)continue;
        var p=candidates.get(i);
        int quarter=1<<(int)(Math.max(0,(p.us-first)*4-1)/span);
        int score=distance[i]+((mask&quarter)==0?256:0);
        if(score>rank){rank=score;best=i;bit=quarter;}
      }
      if(best<0)break;
      var chosen=candidates.get(best);
      mask|=bit;
      keep[used++]=chosen.us;
      for(int i=0;i<distance.length;i++)if(distance[i]!=0){
        int d=delta(candidates.get(i).y,chosen.y);
        distance[i]=d<4?0:used==1?d:Math.min(d,distance[i]);
      }
    }
    Arrays.sort(keep,0,used);
    return Arrays.copyOf(keep,used);
  }
  static long[] targets(long duration,int n){
    long margin=Math.min(duration/24,180000);
    long[] pts=new long[n];
    for(int i=0;i<n;i++)pts[i]=n==1?duration/2:margin+(duration-2*margin)*i/(n-1);
    return pts;
  }
  // Far-apart isolated stills cannot show movement. On longer clips put the
  // probes for two adjacent bins on either side of their common boundary.
  // The coverage, candidate count and frame budget stay the same.
  static long[] windows(long duration,int cap,int perBin){
    var pts=targets(duration,cap*perBin);
    long stride=1_000_000L/perBin;
    for(int bin=1;bin+1<cap-1;bin+=2){
      long center=duration*(bin+1)/cap;
      for(int i=0;i<2*perBin;i++)pts[bin*perBin+i]=center+(i-perBin)*stride+stride/2;
    }
    // Keep close neighbours for motion, but do not put every probe of an
    // outer interval inside its first/last second. A fade can hide both.
    for(int i=1;i<perBin;i++){
      pts[i]=pts[0]+i*stride;
      pts[pts.length-1-i]=pts[pts.length-1]-i*stride;
    }
    if(perBin>=3){
      long inside=duration/cap*(2L*perBin-1)/(2L*perBin);
      pts[perBin-1]=inside;
      pts[pts.length-perBin]=duration-inside;
    }
    return pts;
  }
  record Plane(java.nio.ByteBuffer bytes,int row,int pixel,int offset) {
    Plane(Image.Plane p){this(p.getBuffer(),p.getRowStride(),p.getPixelStride(),p.getBuffer().position());}
    int sample(int x,int y){return bytes.get(offset+y*row+x*pixel)&255;}
    // Only retain samples which rgb() reads. U and V share a chroma grid,
    // even for odd crops, padded planes and interleaved decoder output.
    byte[] gather(int[] xs,int[] ys){
      var result=new byte[xs.length*ys.length];
      gather(xs,ys,result);
      return result;
    }
    void gather(int[] xs,int[] ys,byte[] result){
      int width=xs.length,start=xs[0]*pixel,span=(xs[width-1]-xs[0])*pixel+1;
      var input=bytes.duplicate();
      if(span==width&&row==width&&ys[ys.length-1]-ys[0]==ys.length-1){
        input.position(offset+ys[0]*row+start);
        input.get(result);
      }else if(span==width){
        for(int y=0;y<ys.length;y++){
          input.position(offset+ys[y]*row+start);
          input.get(result,y*width,width);
        }
      }else{
        var line=new byte[span];
        for(int y=0;y<ys.length;y++){
          input.position(offset+ys[y]*row+start);
          input.get(line);
          for(int x=0;x<width;x++)result[y*width+x]=line[xs[x]*pixel-start];
        }
      }
    }
  }
  record Axis(int[] luma,int[] chroma,int[] index){
    static Axis of(int origin,int size,int n){
      int[] luma=new int[n],unique=new int[n],index=new int[n];
      int used=0;
      for(int i=0;i<n;i++){
        int position=origin+i*size/n;
        luma[i]=position;
        if(used==0||unique[used-1]!=position/2)unique[used++]=position/2;
        index[i]=used-1;
      }
      return new Axis(luma,Arrays.copyOf(unique,used),index);
    }
  }
  record Grid(Axis x,Axis y){
    static Grid of(Rect area,int edge){
      double scale=Math.min(1d,(double)edge/Math.max(area.width(),area.height()));
      return new Grid(Axis.of(area.left,area.width(),Math.max(1,(int)(area.width()*scale))),
          Axis.of(area.top,area.height(),Math.max(1,(int)(area.height()*scale))));
    }
    long size(){return (long)x.luma.length*y.luma.length+2L*x.chroma.length*y.chroma.length;}
    Samples detach(Picture p){
      return new Samples(this,p.y.gather(x.luma,y.luma),p.u.gather(x.chroma,y.chroma),p.v.gather(x.chroma,y.chroma));
    }
  }
  record Samples(Grid grid,byte[] y,byte[] u,byte[] v){
    void refill(Picture picture){
      picture.y.gather(grid.x.luma,grid.y.luma,y);
      picture.u.gather(grid.x.chroma,grid.y.chroma,u);
      picture.v.gather(grid.x.chroma,grid.y.chroma,v);
    }
    Bitmap render(int rotation){
      var b=FramePixels.render(this,false);
      if(rotation==0)return b;
      var m=new Matrix();m.postRotate(rotation);
      var rotated=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);
      if(rotated!=b)b.recycle();
      return rotated;
    }
  }
  static int[] tones(Image frame){
    var area=frame.getCropRect();var y=new Plane(frame.getPlanes()[0]);
    int[] grid=new int[32*32];
    for(int i=0;i<grid.length;i++)
      grid[i]=y.sample(area.left+(i%32)*area.width()/32,area.top+(i/32)*area.height()/32);
    return grid;
  }
  static int clamp(int v){return Math.max(0,Math.min(255,v>>8));}
  record Picture(Rect area,Plane y,Plane u,Plane v){
    static Picture from(Image frame)throws IOException{
      if(frame.getFormat()!=ImageFormat.YUV_420_888)throw new IOException("非标准视频色彩格式");
      var p=frame.getPlanes();
      return new Picture(frame.getCropRect(),new Plane(p[0]),new Plane(p[1]),new Plane(p[2]));
    }

  }
  static Bitmap rgb(Picture frame,int rotation,int edge){
    return Grid.of(frame.area,edge).detach(frame).render(rotation);
  }
  interface Early extends AiFrames.Guard {
    void inspect(long item,long ms,Bitmap detached)throws IOException;
  }
  interface Delivery { void send()throws IOException; }
  interface Visitor { Delivery take(long us,Image image)throws IOException; }
  static void pass(MediaExtractor ex,MediaFormat format,long[] pts,boolean exact,AiFrames.Guard guard,Movement240 movement,Visitor out)throws IOException{
    pass(ex,format,pts,exact,guard,movement,out,exact&&pts.length>0?pts[0]:0);
  }
  static void pass(MediaExtractor ex,MediaFormat format,long[] pts,boolean exact,AiFrames.Guard guard,Movement240 movement,Visitor out,long startUs)throws IOException{
    var codec=MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
    try{
      codec.configure(format,null,null,0);
      codec.start();
      int next=0,idle=0,steps=0;
      // Check the sync table before streaming. Seeking to an earlier I-frame
      // on a long GOP used to decode the same prefix for every sparse probe.
      long[] jump=new long[pts.length];
      // Flushing between adjacent probes costs more than continuing to
      // decode on short GOPs, even on high frame rate sources.
      final long gap=exact?480000:1200000;
      for(int i=1;i<pts.length;i++)if(pts[i]-pts[i-1]>gap){
        guard.check();
        ex.seekTo(pts[i],MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        jump[i]=ex.getSampleTime();
      }
      boolean end=false;
      var info=new MediaCodec.BufferInfo();
      long last=-1;
      ex.seekTo(startUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      while(next<pts.length){
        if(idle++>400)throw new IOException("视频解码无进展");
        if((steps++&15)==0)guard.check();
        boolean fed=false;
        if(!end){
          int in=codec.dequeueInputBuffer(0);
          if(in>=0){
            fed=true;
            var buffer=codec.getInputBuffer(in);buffer.clear();
            int bytes=ex.readSampleData(buffer,0);
            if(bytes<0){end=true;codec.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);}
            else {codec.queueInputBuffer(in,0,bytes,ex.getSampleTime(),0);ex.advance();}
          }
        }
        int index=codec.dequeueOutputBuffer(info,fed?0:4000);
        if(index<0)continue;
        idle=0;
        long ptsUs=info.presentationTimeUs;
        Delivery pending=null;
        try{
          boolean observe=movement!=null&&info.size>0&&movement.due(ptsUs/1000);
          boolean take=info.size>0&&ptsUs>last&&(ptsUs>=pts[next]||!exact&&last<0);
          if(take&&exact){
            while(next<pts.length&&pts[next]<ptsUs)next++;
            take=next<pts.length&&pts[next]==ptsUs;
          }
          if(observe||take){
            try(var image=codec.getOutputImage(index)){
              if(image==null)throw new IOException("解码器无可读图像");
              if(observe)movement.add(ptsUs/1000,tones(image));
              if(take)pending=out.take(ptsUs,image);
            }
            if(take){
              last=ptsUs;
              do{next++;}while(next<pts.length&&pts[next]<=ptsUs);
            }
          }
        }finally{codec.releaseOutputBuffer(index,false);}
        // Never hold a decoder output buffer during model inference, storage or remote I/O.
        if(pending!=null)pending.send();
        if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0)break;
        if(!end&&next<pts.length&&pts[next]-ptsUs>gap&&jump[next]>ptsUs&&jump[next]>ex.getSampleTime()+120000){
          jump[next]=0;
          ex.seekTo(pts[next],MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
          codec.flush();end=false;
        }
      }
    }finally{codec.release();}
  }
  // Compressed samples arrive in decode order (B frames can go backwards).
  // Keep the closest presentation time, not a frame number derived from FPS.
  static void nearest(long[] ms,long[] pts,long us){
    for(int i=0;i<ms.length;i++){
      long dt=Math.abs(us-ms[i]*1000);
      if(pts[i]<0||dt<Math.abs(pts[i]-ms[i]*1000)||
          dt==Math.abs(pts[i]-ms[i]*1000)&&us<pts[i])pts[i]=us;
    }
  }
  static int fullColor(byte y,byte cb,byte cr){
    int l=256*(y&255),u=(cb&255)-128,v=(cr&255)-128;
    return 0xff000000|clamp(l+359*v+128)<<16|clamp(l-88*u-183*v+128)<<8|clamp(l+454*u+128);
  }
  interface Poster { void store(Bitmap image)throws IOException; }
  // Several MMR calls into the same GOP each start at its I-frame. Stream that
  // GOP once for a short SDR clip. Other formats keep the system retriever.
  static void posters(Context c,ResourceEntity row,String path,long[] ms,int width,int height,AiFrames.Guard guard,Poster out)throws IOException{
    readVideo(c,row,path,(ex,f,rotation,duration)->{
      int w=f.getInteger(MediaFormat.KEY_WIDTH),h=f.getInteger(MediaFormat.KEY_HEIGHT);
      int standard=f.getInteger(MediaFormat.KEY_COLOR_STANDARD,0);
      // A retriever may also apply non-square pixel geometry or a container
      // crop. Keep its renderer for the whole set if that changes the aspect.
      if(rotation!=0||duration>15_000_000||w<=0||h<=0||Math.max(w,h)>1920||w*h>1920*1080||
          Math.abs((long)width*h-(long)height*w)>Math.max(w,h)||
          !MediaFormat.MIMETYPE_VIDEO_AVC.equals(f.getString(MediaFormat.KEY_MIME))||
          standard!=0&&standard!=MediaFormat.COLOR_STANDARD_BT601_PAL&&standard!=MediaFormat.COLOR_STANDARD_BT601_NTSC||
          f.getInteger(MediaFormat.KEY_COLOR_TRANSFER,0)>MediaFormat.COLOR_TRANSFER_SDR_VIDEO)return null;
      ex.seekTo(ms[ms.length-1]*1000,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      if(ex.getSampleTime()<0)return null;
      // Several targets may belong to different GOPs. Enumerate from
      // the first one and jump between sync samples on exact passes.
      if(ex.getSampleTime()>ms[0]*1000)ex.seekTo(ms[0]*1000,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
      long[] pts=new long[ms.length];
      Arrays.fill(pts,-1);
      for(int i=0;i<960&&ex.getSampleTime()>=0;i++){
        if((i&31)==0)guard.check();
        nearest(ms,pts,ex.getSampleTime());
        if(!ex.advance())break;
      }
      if(pts[0]<0||pts[pts.length-1]<ms[ms.length-1]*1000-100000)return null;
      for(int i=1;i<pts.length;i++)if(pts[i]<=pts[i-1])return null;
      boolean full=f.getInteger(MediaFormat.KEY_COLOR_RANGE,0)==MediaFormat.COLOR_RANGE_FULL;
      // pass delivers each image synchronously after releasing its codec
      // buffer. Never retain a full-sized set of planes per selected frame.
      class Posters implements Visitor {
        int next;
        Samples src;
        Rect area;
        public Delivery take(long us,Image img)throws IOException{
          if(us!=pts[next]||img.getCropRect().width()!=w||img.getCropRect().height()!=h)
            throw new IOException("预览画面时间或尺寸变化");
          var picture=Picture.from(img);
          if(src==null){
            area=picture.area;
            src=Grid.of(area,Math.max(w,h)).detach(picture);
          }else{
            if(!picture.area.equals(area))throw new IOException("预览裁剪区域变化");
            src.refill(picture);
          }
          return ()->{
            var raw=FramePixels.render(src,full);
            var result=Bitmap.createScaledBitmap(raw,width,height,true);
            if(result!=raw)raw.recycle();
            out.store(result);next++;
          };
        }
      }
      pass(ex,f,pts,true,guard,null,new Posters());
      return null;
    });
  }
  interface Reader<T> { T decode(MediaExtractor ex,MediaFormat format,int rotation,long duration)throws IOException; }
  static <T> T readVideo(Context c,ResourceEntity row,Reader<T> reader)throws IOException{
    return readVideo(c,row,LibraryCopies.resolve(c,row),reader);
  }
  private static <T> T readVideo(Context c,ResourceEntity row,String ref,Reader<T> reader)throws IOException{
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
        return reader.decode(ex,f,rotation,duration);
      }
      throw new IOException("无视频轨道");
    }catch(IllegalStateException|IllegalArgumentException e){throw new IOException("视频解码不可用",e);}
    finally{ex.release();}
  }
  static int video(Context c,ResourceEntity row,int slot,AiRules book,String precision,int remaining,AiFrames.Guard guard,Movement240 movement,AiFrames.Consumer out)throws IOException{
    return readVideo(c,row,(ex,f,rotation,duration)->{
        int cap=Math.min(book.cap(duration/1000,precision),remaining);
        var points=new ArrayList<Point>();
        int probes=book.profile.path("candidateMultiplier").asInt();
        boolean paired=cap>=4&&duration>2_500_000L*cap;
        var times=paired?windows(duration,cap,probes):targets(duration,cap*probes);
        int edge=book.profile.path("maxLongEdgePx").asInt();
        // Hold a suffix within the previous memory cap. For a long clip only
        // the uncached prefix of the chosen timestamps needs a second pass.
        long limit=Math.min(12L<<20,Runtime.getRuntime().maxMemory()/20);
        var held=new HashMap<Long,Samples>();
        class Candidates implements Visitor,AutoCloseable {
          CompletableFuture<Void> head;
          public void close() throws IOException {
            // Drain even on stop or decode failure. No bitmap, model session
            // or database lease may outlive this pass.
            if(head==null)return;
            try{head.join();}
            catch(CompletionException error){
              var cause=error.getCause();
              if(cause instanceof IOException io)throw io;
              if(cause instanceof RuntimeException ex)throw ex;
              if(cause instanceof Error fatal)throw fatal;
              throw error;
            }
          }
          int seen;
          Grid grid;
          Rect area;
          public Delivery take(long us,Image image)throws IOException{
            int left=times.length-seen++;
            int size=points.size();
            long prior=size==0?-1:points.get(size-1).us;
            if(!add(points,new Point(us,tones(image)),cap))return null;
            // If a sharper duplicate replaced the previous point its planes
            // are no longer reachable by the selection algorithm.
            Samples reuse=points.size()==size?held.remove(prior):null;
            var p=Picture.from(image);
            if(!p.area.equals(area)){
              grid=Grid.of(p.area,edge);area=p.area;
              held.clear();
            }
            if(grid.size()*left<=limit){
              if(reuse!=null&&reuse.grid()==grid)reuse.refill(p);
              else reuse=grid.detach(p);
              held.put(us,reuse);
            }
            // For >4 slots the sharp first frame is an endpoint of the
            // stratified selection. Four-view farthest-point sampling can
            // replace it, so leave that protocol alone.
            if(size==0&&us<1000&&cap>4&&points.get(0).detail>=24&&guard instanceof Early early){
              var sample=reuse!=null?reuse:grid.detach(p);
              return ()->{
                // Render before returning to the codec. A sharper near-duplicate
                // may immediately refill the reusable planes of this sample.
                Bitmap detached=sample.render(rotation);
                head=CompletableFuture.runAsync(()->{
                  try{early.inspect(row.id,us/1000,detached);}
                  catch(IOException error){throw new CompletionException(error);}
                  finally{detached.recycle();}
                },AnalysisJob.firstFrame);
              };
            }
            return null;
          }
        }
        if(movement!=null)movement.window(rotation,0,0,1,1);
        try(var candidates=new Candidates()){
          pass(ex,f,times,false,guard,movement,candidates);
        }
        var chosen=selectDistinct(points,cap,paired?duration:0);
        if(chosen.length==0)return 0;
        held.keySet().retainAll(Arrays.stream(chosen).boxed().toList());
        int prefix=chosen.length-held.size();
        if(prefix>0){
          int[] n={0};
          pass(ex,f,Arrays.copyOf(chosen,prefix),true,guard,null,(us,img)->{
            guard.check();
            Bitmap frame=rgb(Picture.from(img),rotation,edge);
            return ()->{out.accept(row,slot,us/1000,frame);n[0]++;};
          });
          if(n[0]!=prefix)throw new IOException("未解出全部选定时间点");
        }
        for(int i=prefix;i<chosen.length;i++){
          guard.check();
          long us=chosen[i];
          out.accept(row,slot,us/1000,held.remove(us).render(rotation));
        }
        return chosen.length;
    });
  }
}
