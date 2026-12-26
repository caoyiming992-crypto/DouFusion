package com.hhst.dydownloader.library;

import java.util.*;
import static org.junit.Assert.*;
import org.junit.Test;

public class Diverse241Test {
  private AdaptiveFrames.Point pose(int tick,int level,int edge){
    int[] grid=new int[1024];
    for(int i=0;i<grid.length;i++)grid[i]=level+(i%2)*edge;
    return new AdaptiveFrames.Point(tick*1_000_000L,grid);
  }

  @Test public void moreDetailedDuplicateCannotMoveAnOrdinarySequenceBoundary(){
    var x=List.of(pose(0,15,40),pose(1,15,44),pose(3,100,63));
    assertArrayEquals(new long[]{0,3_000_000},AdaptiveFrames.select(x,8));
    assertArrayEquals(new long[]{1_000_000,3_000_000},AdaptiveFrames.select(x,4));
  }

  @Test public void repeatingSceneIsNotFourIndependentFrames(){
    var list=new ArrayList<AdaptiveFrames.Point>();
    for(int k=0;k<12;k++)list.add(pose(k,k%2==0?25:120,75));
    assertArrayEquals(new long[]{0,1_000_000L},AdaptiveFrames.select(list,4));
  }

  @Test public void anchorThenFarthestNovelAppearance(){
    var list=new ArrayList<AdaptiveFrames.Point>();
    for(int k=0;k<12;k++)list.add(pose(k,20+k*6,64));
    list.set(1,pose(1,25,160));
    list.set(5,pose(5,155,60));
    list.set(7,pose(7,21,64));
    list.set(10,pose(10,157,60));
    var selected=AdaptiveFrames.select(list,4);
    assertTrue(Arrays.toString(selected),Arrays.binarySearch(selected,1_000_000L)>=0);
    assertTrue(Arrays.binarySearch(selected,5_000_000L)>=0);
    assertTrue(Arrays.binarySearch(selected,10_000_000L)<0);
  }
  @Test public void transitionShouldNotDisplaceARealPose(){
    var list=new ArrayList<AdaptiveFrames.Point>();
    for(int k=0;k<12;k++)list.add(pose(k,40+k*9,60));
    list.set(5,pose(5,215,18));
    long[] chosen=AdaptiveFrames.select(list,4);
    assertEquals(4,chosen.length);
    assertTrue(Arrays.binarySearch(chosen,5_000_000L)<0);
  }
}
