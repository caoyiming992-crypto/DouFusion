package com.hhst.dydownloader.library;

import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.json;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.Test;

public class Stage243Test {
  private ArrayNode sequence(int lower,boolean movingBackground){
    var frames=json.createArrayNode();
    for(int i=0;i<3;i++){
      var f=frames.addObject().put("track","frame").put("item",2).put("ms",700+1300*i)
          .put("continuity",.93).put("anchor","k"+i);
      var m=f.putObject("motion").put("shot",0).put("dance",.09).put("rest",.099)
          .put("wave",.071).put("hair",.082).put("gesture",.079)
          .put("perform",.09).put("stageStill",.078).put("activity",.066)
          .put("span",2200).put("changes",11).put("path",69).put("turns",4);
      var cells=m.putArray("regions");
      for(int row=0;row<4;row++)for(int col=0;col<4;col++)
        cells.add(movingBackground?100:col==1?row==1?110:row==2?90:row==3?lower:32:col==2&&row<3?49:7);
    }
    return frames;
  }
  @Test public void repeatedChoreographyRequiresLegsDirectionAndContext(){
    var frames=sequence(56,false);
    var r=Movement240.decision(frames);
    assertEquals("舞蹈",r.path("tag").asText());
    assertEquals("k1",r.path("midAnchor").asText());
    assertFalse(Movement240.decision(sequence(0,false)).has("tag"));
    assertFalse(Movement240.decision(sequence(56,true)).has("tag"));
    for(var f:frames)f.withObject("motion").put("stageStill",.104);
    assertFalse(Movement240.decision(frames).has("tag"));
    frames=sequence(56,false);
    frames.get(1).withObject("motion").put("shot",1);
    assertFalse(Movement240.decision(frames).has("tag"));
    frames=sequence(56,false);
    frames.remove(1);assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void occludedNeighbourMustNotEraseAContinuousDanceWindow(){
    var frames=sequence(48,false);
    var extra=frames.get(1).deepCopy();
    extra.withObject("motion").put("rest",.115);
    ((com.fasterxml.jackson.databind.node.ObjectNode)extra).put("ms",2350).put("anchor","occluded");
    frames.insert(2,extra);
    var d=Movement240.decision(frames);
    assertEquals("舞蹈",d.path("tag").asText());
    assertEquals("k1",d.path("midAnchor").asText());
    assertEquals(3300,d.path("end").asInt());
    extra.withObject("motion").put("shot",7);
    assertFalse(Movement240.decision(frames).has("tag"));
    extra.withObject("motion").put("shot",0);
    ((com.fasterxml.jackson.databind.node.ObjectNode)extra).put("continuity",.56);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
}
