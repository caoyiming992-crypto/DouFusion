package com.hhst.dydownloader.library;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.json;

public class Projection243Test {
  @Test public void projectionPreservesMotionAcrossItemsAndOriginalJson()throws Exception{
    var root=json.createObjectNode().put("encoder",Encoder231.MODEL).put("precision","均衡");
    byte[] bytes=new byte[Encoder231.N];new Random(103).nextBytes(bytes);
    root.put("embedding",Base64.getEncoder().encodeToString(bytes));
    for(int i=0;i<48;i++)root.withArray("rgb").add(i+9);
    for(int j=0;j<4;j++){
      root.withArray("positions").addObject().put("item",j/2).put("ms",j*500);
      var layer=root.withArray("palette").addArray();
      for(int i=0;i<48;i++)layer.add((i*7+j*11)&255);
      var f=root.withArray("vectors").addObject();
      f.putArray("decisions").addObject().put("name","保留").putArray("scores").add(1);
      if(j!=1){
        var motion=f.putObject("motion").put("order",j).putArray("regions");
        for(int i=0;i<16;i++)motion.add(9*i+j);
      }
    }
    var expected=new VisualIndex.Sample(root);
    var actual=VisualIndex.project(root.toString());
    assertArrayEquals(expected.body,actual.body);
    assertEquals(expected.model,actual.model);assertEquals(expected.preset,actual.preset);
    assertTrue(actual.usable());assertNull(actual.legacy);
    assertThrows(java.io.IOException.class,()->VisualIndex.project(root+" {}"));
    var older=json.createObjectNode().put("encoder","grid4-v2");older.putArray("terms").add("衣服");
    assertEquals(older,VisualIndex.project(older.toString()).legacy);
  }
}
