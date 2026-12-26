package com.hhst.dydownloader.library;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.*;

public final class Timeline242Test {
  @Test public void blurredIntroAndCreditsDoNotEmptyTheFirstOrLastInterval(){
    for(long duration:List.of(11_000_000L,17_000_000L,40_000_000L)){
      long[] pts=AdaptiveFrames.windows(duration,4,3);
      assertEquals(12,pts.length);
      for(int k=1;k<pts.length;k++)assertTrue(pts[k]>pts[k-1]);
      long q=duration/4;
      // A two-second fade leaves a usable lead and tail in the outer quarters.
      assertTrue(Arrays.toString(pts),Arrays.stream(pts).anyMatch(t->t>=2_000_000L&&t<q));
      assertTrue(Arrays.toString(pts),Arrays.stream(pts).anyMatch(t->t>3*q&&t<=duration-2_000_000L));
      // Keep close temporal pairs in each half to check motion.
      assertTrue(pts[1]-pts[0]<440_000);
      assertTrue(pts[11]-pts[10]<440_000);
    }
  }
  @Test public void compactYuvGridKeepsExactOddCropAndStridedPositions(){
    for(int stride:new int[]{1,2})for(int width:new int[]{7,19,36,79,126}){
      var bytes=java.nio.ByteBuffer.allocateDirect(6+73*260);
      for(int i=0;i<bytes.capacity();i++)bytes.put(i,(byte)(i*37));
      var plane=new AdaptiveFrames.Plane(bytes,260,stride,5);
      int cols=Math.min(width,29);
      var x=AdaptiveFrames.Axis.of(1,width,cols);var y=AdaptiveFrames.Axis.of(3,66,39);
      byte[] lum=plane.gather(x.luma(),y.luma()),uv=plane.gather(x.chroma(),y.chroma());
      for(int j=0;j<39;j++)for(int i=0;i<cols;i++){
        int a=1+i*width/cols,b=3+j*66/39;
        assertEquals(plane.sample(a,b),lum[j*cols+i]&255);
        assertEquals(plane.sample(a/2,b/2),uv[y.index()[j]*x.chroma().length+x.index()[i]]&255);
      }
      assertEquals(0,bytes.position());
    }
  }
  @Test public void closestPreviewTimesHandleReorderedPresentationAndExactMatches(){
    long[] times={100,241,334,460},nearest={-1,-1,-1,-1};
    for(long us:new long[]{0,100000,333333,233333,300000,466667,400000})
      AdaptiveFrames.nearest(times,nearest,us);
    assertArrayEquals(new long[]{100000,233333,333333,466667},nearest);
  }
  @Test public void refillingOnePosterBufferDoesNotMixPlanesOrFrames(){
    var g=new AdaptiveFrames.Grid(AdaptiveFrames.Axis.of(1,7,7),AdaptiveFrames.Axis.of(1,5,5));
    var data=java.nio.ByteBuffer.allocateDirect(240);
    var y=new AdaptiveFrames.Plane(data,12,1,0);
    var u=new AdaptiveFrames.Plane(data,12,2,94);
    var v=new AdaptiveFrames.Plane(data,12,2,95);
    var p=new AdaptiveFrames.Picture(null,y,u,v);
    var reusable=g.detach(p);
    for(int k=1;k<=12;k++){
      for(int i=0;i<data.capacity();i++)data.put(i,(byte)(k*31+i));
      var fresh=g.detach(p);
      reusable.refill(p);
      assertArrayEquals(fresh.y(),reusable.y());
      assertArrayEquals(fresh.u(),reusable.u());
      assertArrayEquals(fresh.v(),reusable.v());
    }
  }
  @Test public void fullRangePreviewPreservesNeutrals(){
    for(int gray:new int[]{0,35,100,200,255}){
      int c=AdaptiveFrames.fullColor((byte)gray,(byte)128,(byte)128);
      assertEquals(0xff000000|gray*65793,c);
    }
  }
}
