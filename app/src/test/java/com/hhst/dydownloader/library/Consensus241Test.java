package com.hhst.dydownloader.library;

import org.junit.Test;
import static org.junit.Assert.*;

/** Kernel boundaries from a cross-media control. Endpoint tests use independent real files. */
public class Consensus241Test {
  @Test public void spread(){
    assertTrue(Local23.agree(.839,.686,.669,.725));
    assertFalse(Local23.agree(.739,.658,.636,.725));
    assertFalse("an unusually tight cluster needs closer support",Local23.agree(.893,.819,.808,.916));
    assertFalse("one neighbour cannot drag two unrelated votes over the line",Local23.agree(.995,.708,.602,.72));
    assertTrue(Local23.agree(.91,.904,.888,.96));
    assertFalse(Local23.agree(.9,Double.NaN,.89,.91));
  }
  @Test public void softVote(){
    assertEquals(.63,Local23.weight(.8853),1e-5);
    assertEquals(0,Local23.weight(.59),0);
    assertTrue(Local23.weight(.65)>0);
    double prev=0;
    for(int i=0;i<=1000;i++){
      double now=Local23.weight(i/1000d);
      assertTrue(now>=prev);assertTrue(now<=1);prev=now;
    }
  }
}
