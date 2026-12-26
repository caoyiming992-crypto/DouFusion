package com.hhst.dydownloader.library;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public class Region243Test {
  @Test public void channelReductionMatchesScalarIncludingTies(){
    int area=128*128;
    var input=ByteBuffer.allocateDirect(area*18*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    var rng=new java.util.Random(434);
    for(int i=0;i<input.capacity();i++)input.put(rng.nextInt(6)-3f);
    input.flip();
    var expected=new byte[area];
    for(int i=0;i<area;i++){
      float best=input.get(i);
      for(byte k=1;k<18;k++){
        float s=input.get(k*area+i);
        if(s>best){best=s;expected[i]=k;}
      }
    }
    var actual=new byte[area];
    ClothesMap.winners(input,new float[area*2],actual);
    assertArrayEquals(expected,actual);
    assertEquals(0,input.position());
  }
}
