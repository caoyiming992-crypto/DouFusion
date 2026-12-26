package com.hhst.dydownloader.library;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class Adaptive240Test {
  private static AdaptiveFrames.Point frame(long ms,int edge,int level){
    int[] y=new int[32*32];
    for(int k=0;k<y.length;k++)y[k]=level+(k%2)*edge;
    return new AdaptiveFrames.Point(ms*1000,y);
  }
  @Test public void chooseSharpInSameSegment(){
    var samples=new ArrayList<AdaptiveFrames.Point>();
    for(int i=0;i<12;i++)samples.add(frame(1000*i,i<2||i>9?11:77,25+i*7));
    var pts=AdaptiveFrames.select(samples,4);
    assertEquals(4,pts.length);assertEquals(2000000,pts[0]);assertEquals(9000000,pts[3]);
    for(int k=0;k<4;k++)assertEquals(k,pts[k]/3000000);
  }
  @Test public void gapDoesNotLoseCapOrFadeOut(){
    var samples=new ArrayList<AdaptiveFrames.Point>();
    for(int i:new int[]{0,1,2,3,4,50,100,101,102})samples.add(frame(100*i,i==0||i==102?11:100,25+(i%5)*7));
    var pts=AdaptiveFrames.select(samples,6);
    assertEquals(6,pts.length);
    for(int i=1;i<pts.length;i++)assertTrue(pts[i]>pts[i-1]);
    assertTrue(Arrays.binarySearch(pts,5000000)>=0);
  }
}
