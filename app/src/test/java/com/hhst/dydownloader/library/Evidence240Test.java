package com.hhst.dydownloader.library;

import static com.hhst.dydownloader.library.Vision.json;
import static org.junit.Assert.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.Test;

public class Evidence240Test {
  private ArrayNode sequence(){
    var frames=json.createArrayNode();
    for(int i=0;i<4;i++){
      var at=frames.addObject().put("track","frame").put("item",7).put("ms",400+i*740)
          .put("slot",1).put("continuity",.93).put("anchor","a"+i);
      at.putObject("motion").put("dance",.13).put("gesture",.15).put("rest",.088)
          .put("wave",.06).put("hair",.07).put("x",60+i).put("y",34)
          .put("arms",230).put("dx",i%2==0?-18:9).put("dy",i*9)
          .put("changes",7).put("path",48).put("span",1840).put("turns",2);
    }
    return frames;
  }
  private static int active(int angle,boolean right){
    var d=new Movement240();
    d.window(angle,right?.5:.1,.1,right?.9:.5,.9);
    for(int n=0;n<10;n++){
      var grid=new int[1024];
      // An isolated moving square on the right in upright coordinates.
      for(int j=0;j<1024;j++){
        int x=j%32,y=j/32;
        int u=switch(angle){case 90->31-y;case 180->31-x;case 270->y;default->x;};
        int v=switch(angle){case 90->x;case 180->31-y;case 270->31-x;default->y;};
        grid[j]=(u>=19&&u<=26&&v>=10&&v<20&&n%2==1)?248:18;
      }
      d.add(200L*n,grid);
    }
    var answer=json.createObjectNode();
    d.describe(900,answer);
    if(right)for(int i=0;i<16;i++)if(i%4<2)assertEquals(0,answer.path("regions").get(i).asInt());
    return answer.path("changes").asInt();
  }
  @Test public void onlyMovementInsideTheApprovedBox(){
    for(int angle:new int[]{0,90,180,270}){
      assertEquals("left should be still at "+angle,0,active(angle,false));
      assertEquals("right must move at "+angle,9,active(angle,true));
    }
  }
  @Test public void legacyDanceNeedsSequence(){
    var raw=json.createArrayNode();
    raw.addObject().put("tag","跳舞舞蹈").put("mode","visual").put("minEvidence",2);
    var book=new AiRules(raw,json.createObjectNode(),json.createObjectNode(),java.util.Set.of());
    assertEquals("sequence",book.rules.path("舞蹈").path("mode").asText());
    assertEquals(2,book.rules.path("舞蹈").path("minEvidence").asInt());
    assertFalse(AiIndex.ANCHORED.isEmpty());
  }
  @Test public void tightTurnNeedsAPairedWideMoveAndStageEvidence(){
    var x=pair();
    for(int i=0;i<2;i++){
      ((com.fasterxml.jackson.databind.node.ObjectNode)x.get(i)).put("ms",1500*i);
      var m=x.get(i).withObject("/motion");
      m.put("dance",.086).put("gesture",.07).put("rest",.096).put("perform",.084)
          .put("steps",.08).put("dailyMove",.059).put("pop",.093).put("poseOnly",.08)
          .put("onStage",.075).put("shot",0).put("path",i==0?61:21).put("turns",i==0?4:2);
      m.set("regions",json.valueToTree(new int[]{2,11,24,40,27,62,63,27,53,41,49,28,3,23,50,21}));
    }
    assertEquals("舞蹈",Movement240.decision(x).path("tag").asText());
    var b=x.get(1).withObject("/motion");
    b.put("turns",1);
    assertFalse("little movement",Movement240.decision(x).has("tag"));
    b.put("turns",3).put("shot",1);
    assertFalse("different shot",Movement240.decision(x).has("tag"));
    b.put("shot",0).put("dailyMove",.12);
    assertFalse("daily",Movement240.decision(x).has("tag"));
    b.put("dailyMove",.059).put("changes",2);
    assertFalse("ordinary wave",Movement240.decision(x).has("tag"));
    b.put("changes",6).put("path",40).put("turns",0);
    assertFalse("unidirectional pan",Movement240.decision(x).has("tag"));
    b.put("path",22).put("turns",3);
    x.get(0).withObject("/motion").put("path",21);
    assertFalse("both too small",Movement240.decision(x).has("tag"));
  }
  @Test public void motionAndTwoIndependentCuesForDuetAndStage(){
    var x=pair();
    int[] dancing={12,8,9,17,22,38,41,30,15,50,80,62,8,29,24,53};
    for(int i=0;i<2;i++){
      ((com.fasterxml.jackson.databind.node.ObjectNode)x.get(i)).put("ms",1430*i);
      var m=x.get(i).withObject("/motion");
      m.put("gesture",.06).put("dance",.079).put("perform",.082).put("rest",.081)
          .put("steps",.089).put("dailyMove",.057).put("onStage",.082).put("stageControl",.05)
          .put("pairSpin",.112).put("pairTalk",.068).put("turns",3).put("shot",1);
      m.set("regions",json.valueToTree(dancing));
    }
    assertEquals("舞蹈",Movement240.decision(x).path("tag").asText());
    var later=x.get(1).withObject("/motion");
    later.put("shot",2);
    assertFalse("cut",Movement240.decision(x).has("tag"));
    later.put("shot",1).put("pairSpin",.04).put("dailyMove",.11);
    assertFalse("one still",Movement240.decision(x).has("tag"));
    for(var f:x)f.withObject("/motion").put("pairSpin",.04).put("dailyMove",.057)
        .put("fest",.112).put("crowd",.05);
    assertEquals("舞蹈",Movement240.decision(x).path("tag").asText());
    for(var f:x)f.withObject("/motion").set("regions",json.valueToTree(
        new int[]{0,0,0,0,0,60,40,0,0,0,0,0,0,0,0,0}));
    assertFalse("an isolated hand gesture is not a routine",Movement240.decision(x).has("tag"));
    for(var f:x)f.withObject("/motion").set("regions",json.valueToTree(
        new int[]{75,75,70,69,77,81,73,77,78,80,70,69,70,74,71,76}));
    assertFalse("pan or strobe",Movement240.decision(x).has("tag"));
  }
  @Test public void smallRepeatedFormationNeedsThreeActiveWindowsFromOneClip(){
    var seq=sequence();
    seq.remove(3);
    int k=0;
    for(var frame:seq){
      ((com.fasterxml.jackson.databind.node.ObjectNode)frame).put("ms",1300*k++);
      var m=frame.withObject("/motion");
      m.put("gesture",.058).put("dance",.078).put("perform",.084).put("rest",.082)
          .put("rehearse",.076).put("activity",.061).put("steps",.064)
          .put("dailyMove",.057).put("turns",4).put("shot",0);
      m.set("regions",json.valueToTree(new int[]{0,13,13,17,42,55,38,19,22,45,63,54,19,5,21,9}));
    }
    var result=Movement240.decision(seq);
    assertEquals("舞蹈",result.path("tag").asText());
    assertEquals("a0",result.path("startAnchor").asText());
    assertEquals("a2",result.path("endAnchor").asText());
    var mid=seq.path(1).withObject("/motion");
    mid.put("shot",1);
    assertFalse("cut",Movement240.decision(seq).has("tag"));
    mid.put("shot",0).put("turns",0);
    assertFalse("pan between poses",Movement240.decision(seq).has("tag"));
    mid.put("turns",4);
    for(var f:seq)f.withObject("/motion").put("activity",.092);
    assertFalse("outdoor activity",Movement240.decision(seq).has("tag"));
  }
  @Test public void threeWindowsTrackMotionThroughAnUnclearFrame(){
    var seq=sequence();
    seq.remove(3);
    int k=0;
    for(var frame:seq){
      ((com.fasterxml.jackson.databind.node.ObjectNode)frame).put("ms",1450*k++);
      var m=frame.withObject("/motion");
      m.put("gesture",.067).put("dance",k==2?.074:.106).put("perform",k==2?.073:.102)
          .put("rest",k==2?.07:.091).put("steps",.077).put("dailyMove",.063).put("turns",3).put("shot",1);
      m.set("regions",json.valueToTree(new int[]{0,1,0,1,4,16,8,5,3,56,63,10,2,4,1,0}));
    }
    assertEquals("舞蹈",Movement240.decision(seq).path("tag").asText());
    var mid=seq.get(1).withObject("/motion");
    mid.set("regions",json.valueToTree(new int[]{61,46,8,3,12,3,2,5,0,0,0,0,0,0,1,1}));
    assertFalse("another subject or a cut",Movement240.decision(seq).has("tag"));
    for(var f:seq){
      var m=f.withObject("/motion");
      m.set("regions",json.valueToTree(new int[]{0,26,57,10,0,47,53,10,0,5,50,36,1,30,24,0}));
      m.put("dance",.098).put("rest",.102).put("perform",.096).put("path",165)
          .put("bodyX",52).put("bodyY",58).put("arms",106).put("reachY",f.path("ms").asInt()==1450?-26:-12);
    }
    assertEquals("舞蹈",Movement240.decision(seq).path("tag").asText());
    mid.put("bodyX",122);
    assertFalse("new subject",Movement240.decision(seq).has("tag"));
    mid.put("bodyX",52).put("reachY",-12);
    assertFalse("constant pose",Movement240.decision(seq).has("tag"));
  }
  @Test public void distantLineNeedsTwoActiveRowsAndDanceContext(){
    var x=pair();
    for(int i=0;i<2;i++){
      ((com.fasterxml.jackson.databind.node.ObjectNode)x.get(i)).put("ms",1700*i);
      var m=x.get(i).withObject("/motion");
      m.put("gesture",.060).put("dance",.079).put("perform",.101).put("rest",.081)
          .put("rehearse",.112).put("activity",.089).put("turns",3).put("span",1650).put("path",48);
      m.set("regions",json.valueToTree(new int[]{5,14,12,10,44,86,73,64,15,95,72,71,0,5,4,2}));
    }
    assertEquals("舞蹈",Movement240.decision(x).path("tag").asText());
    var later=x.get(1).withObject("/motion");
    later.put("activity",.14);
    assertFalse("sport",Movement240.decision(x).has("tag"));
    later.put("activity",.09);
    later.set("regions",json.valueToTree(new int[]{0,0,0,0,0,16,55,0,0,10,19,0,0,0,0,0}));
    assertFalse("speaker",Movement240.decision(x).has("tag"));
    later.set("regions",json.valueToTree(new int[]{75,82,80,80,75,82,80,80,75,82,80,80,75,82,80,80}));
    assertFalse("camera",Movement240.decision(x).has("tag"));
  }
  @Test public void patternedFootworkNeedsSpatialContrastAndTime(){
    var x=sequence();
    for(int n=0;n<x.size();n++){
      ((com.fasterxml.jackson.databind.node.ObjectNode)x.get(n)).put("ms",1700*n).put("continuity",.98);
      var m=x.get(n).withObject("/motion");
      m.put("gesture",.082).put("dance",.097).put("perform",.117).put("rest",.092);
      m.set("regions",json.valueToTree(new int[]{12,32,36,5,22,90,74,14,48,126,90,37,24,86,88,12}));
    }
    x.get(0).withObject("/motion").put("path",18).put("span",1200).put("turns",1);
    for(int n=2;n<x.size();n++)x.get(n).withObject("/motion").put("shot",5).put("turns",0);
    x.get(0).withObject("/motion").put("shot",1);
    x.get(1).withObject("/motion").put("shot",1);
    var hit=Movement240.decision(x);
    assertEquals("舞蹈",hit.path("tag").asText());
    assertTrue(hit.path("end").asLong()>hit.path("ms").asLong());
    for(var other:x){
      var m=other.withObject("/motion");
      for(int k=8;k<16;k++)m.withArray("regions").set(k,json.getNodeFactory().numberNode(0));
    }
    assertFalse("seated, only arms moving",Movement240.decision(x).has("tag"));
    for(var other:x){
      var m=other.withObject("/motion");
      m.set("regions",json.valueToTree(new int[]{97,94,89,93,92,96,95,88,90,93,97,95,91,95,94,93}));
    }
    assertFalse("camera translation",Movement240.decision(x).has("tag"));
    for(var other:x){
      var m=other.withObject("/motion");
      m.put("wave",.14);
      m.set("regions",json.valueToTree(new int[]{12,32,36,5,22,90,74,14,48,126,90,37,24,86,88,12}));
    }
    assertFalse("ordinary action outweighs dance",Movement240.decision(x).has("tag"));
  }
  @Test public void orderedEvidenceOnly(){
    var frames=sequence();
    var h=Movement240.decision(frames);
    assertEquals("手势舞",h.path("tag").asText());
    assertTrue(h.path("end").asLong()>h.path("ms").asLong());
    frames.remove(3);frames.remove(2);
    frames.get(1).withObject("/motion").put("turns",0);
    frames.get(0).withObject("/motion").put("turns",0);
    assertFalse(Movement240.decision(frames).has("tag"));
    assertFalse(Movement240.decision(json.createArrayNode().add(frames.get(1)).add(frames.get(0))).has("tag"));
    for(String type:new String[]{"still","preview"}){
      var v=sequence();
      for(var f:v) ((com.fasterxml.jackson.databind.node.ObjectNode)f).put("track",type);
      assertFalse(Movement240.decision(v).has("tag"));
    }
    var tracks=sequence();
    for(int i=0;i<tracks.size();i++) ((com.fasterxml.jackson.databind.node.ObjectNode)tracks.get(i)).put("item",100+i);
    assertFalse(Movement240.decision(tracks).has("tag"));
    var edits=sequence();
    for(var f:edits)((com.fasterxml.jackson.databind.node.ObjectNode)f).put("continuity",.1);
    assertFalse(Movement240.decision(edits).has("tag"));
  }
  @Test public void independentShotsCannotRemoveAnOutfit(){
    var frames=sequence();
    for(int i=0;i<3;i++){
      var f=(com.fasterxml.jackson.databind.node.ObjectNode)frames.get(i);
      f.put("denimCue",.09).put("continuity",.96).withObject("/motion").put("shot",i);
      f.putArray("matches").addObject().put("tag",i==1?"短裙":"牛仔裤").put("cos",.18).put("ripped",i!=1);
    }
    GarmentVision.resolveNeighbors(frames);
    assertEquals(1,frames.get(1).path("matches").size());
  }
  @Test public void negatives(){
    for(String key:new String[]{"wave","hair","rest","changes","span","turns","path"}){
      var frames=sequence();
      for(var f:frames)f.withObject("/motion").put(key,key.matches("wave|hair|rest")?.2:0);
      assertFalse(key,Movement240.decision(frames).has("tag"));
    }
    var jitter=new Movement240();
    for(int i=0;i<15;i++){
      var grid=new int[1024];
      for(int j=0;j<1024;j++)grid[j]=((j%32+i%2)/4%2)*167+30;
      jitter.add(i*200L,grid);
    }
    var capture=json.createObjectNode();jitter.describe(1400,capture);
    assertEquals(0,capture.path("changes").asInt(-1));
  }

  private ArrayNode pair(){
    var frames=sequence();
    frames.remove(3);frames.remove(2);
    return frames;
  }
  @Test public void discontinuityMustNotBecomeAPair(){
    var frames=pair();
    var detector=new Movement240();
    var dark=new int[1024];var light=new int[1024];java.util.Arrays.fill(light,245);
    for(int i=0;i<10;i++)detector.add(i*200,i<4?dark:light);
    for(var f:frames){
      var observation=json.createObjectNode();
      detector.describe(f.path("ms").asLong(),observation);
      f.withObject("/motion").set("shot",observation.path("shot"));
    }
    assertFalse("one pair crosses the cut even if the two persons resemble each other",Movement240.decision(frames).has("tag"));
    assertNotEquals(frames.path(0).at("/motion/shot"),frames.path(1).at("/motion/shot"));
  }
  @Test public void checkBothMovementWindows(){
    var frames=pair();
    frames.get(0).withObject("/motion").put("path",107).put("turns",0);
    assertEquals("手势舞",Movement240.decision(frames).path("tag").asText());
  }
  @Test public void independentlyRankGestureAndDance(){
    for(int i:new int[]{0,2}){
      var frames=sequence();
      for(int at=i;at<i+2;at++)frames.path(at).withObject("/motion").put("dance",.19).put("gesture",.018);
      assertEquals("手势舞",Movement240.decision(frames).path("tag").asText());
    }
  }
  @Test public void symmetricArmsWithoutCentroidDrift(){
    var frames=pair();
    for(var f:frames)f.withObject("/motion").put("dy",7).put("dx",0)
        .put("hands",.1).put("ordinary",.02).put("armSpan",f.path("ms").asLong()<1000?24:54);
    assertEquals("手势舞",Movement240.decision(frames).path("tag").asText());
    frames.get(0).withObject("/motion").put("wave",.23);
    frames.get(1).withObject("/motion").put("wave",.23);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void aSinglePoseIsNotYogaDuringAConfirmedRoutine(){
    var frames=sequence();
    for(var f:frames){
      f.withObject("/motion").put("shot",0).put("dance",.19).put("gesture",.018)
          .put("perform",.133).put("activity",.057);
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).withArray("matches").addObject().put("tag","瑜伽").put("poseOnly",true);
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).withArray("matches").addObject().put("tag","美食").put("scope","餐桌局部");
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).withArray("matches").addObject().put("tag","紧身上衣");
    }
    frames.get(3).withObject("/motion").put("shot",2500);
    ((com.fasterxml.jackson.databind.node.ObjectNode)frames.get(2)).put("item",55);
    var seq=Movement240.decision(frames);
    assertEquals("舞蹈",seq.path("tag").asText());
    assertEquals(2,frames.at("/1/matches").size());
    assertEquals("美食",frames.at("/1/matches/0/tag").asText());
    assertEquals("瑜伽",frames.at("/0/decisions/0/tag").asText());
    assertTrue(frames.at("/0/decisions/0/why").asText().contains("舞蹈"));
    assertEquals(3,frames.at("/2/matches").size());
    assertEquals(3,frames.at("/3/matches").size());
  }
  @Test public void weakMealContextCannotOverrideRealMealOrCrossCut(){
    var frames=sequence();
    for(var f:frames){
      f.withObject("/motion").put("shot",0).put("dance",.19).put("gesture",.018);
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).withArray("matches").addObject().put("tag","美食").put("diningOnly",true);
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).withArray("matches").addObject().put("tag","瑜伽");
    }
    frames.path(2).withObject("/motion").put("shot",1800);
    frames.path(3).withObject("/motion").put("shot",2700);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    assertEquals(1,frames.at("/0/matches").size());
    assertEquals("瑜伽",frames.at("/1/matches/0/tag").asText());
    assertEquals(2,frames.at("/2/matches").size());
    assertEquals(2,frames.at("/3/matches").size());
  }

  private ArrayNode solo(boolean low){
    var frames=json.createArrayNode();
    int[] ms=low?new int[]{100,1300,1590,2510}:new int[]{0,1200,2500};
    for(int j=0;j<ms.length;j++){
      var m=frames.addObject().put("track","frame").put("item",1).put("slot",0).put("ms",ms[j])
          .put("anchor","p"+j).put("continuity",.95).putObject("motion");
      m.put("shot",0).put("span",1620).put("changes",10).put("path",60).put("turns",4)
          .put("dance",low?.078:.115).put("rest",low?.077:.11).put("perform",low?.07:.112)
          .put("gesture",.06).put("steps",.100).put("dailyMove",.088)
          .put("floorRoutine",low?.081:.119).put("floorControl",low?.065:.118)
          .put("stepsLesson",low?.05:.112).put("stageStill",low?.048:.093)
          .put("onStage",low?.042:.1).put("stageControl",.066);
      var cells=m.putArray("regions");
      for(int row=0;row<4;row++)
        for(int col=0;col<4;col++)cells.add(col==1||col==2?(low?new int[]{1,31,44,37}:new int[]{6,18,17,16})[row]:0);
    }
    return frames;
  }
  @Test public void narrowStageNeedsContinuingFootworkAndContrast(){
    var frames=solo(false);
    var yes=Movement240.decision(frames);
    assertEquals("舞蹈",yes.path("tag").asText());
    assertTrue(yes.has("midAnchor"));
    for(var f:frames)((ArrayNode)f.path("motion").get("regions")).set(13,0).set(14,0);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void shortGapMustNotEraseAContinuousThirdWindowOrBridgeACut(){
    var frames=solo(true);
    var yes=Movement240.decision(frames);
    assertEquals("舞蹈",yes.path("tag").asText());
    assertEquals(100,yes.path("ms").asInt());
    ((com.fasterxml.jackson.databind.node.ObjectNode)frames.get(2)).put("continuity",.59);
    assertFalse(Movement240.decision(frames).has("tag"));
    frames=solo(true);
    for(var f:frames)((com.fasterxml.jackson.databind.node.ObjectNode)f.path("motion")).put("floorControl",.099);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void reversalOnTheFloorIsNotStandingFootwork(){
    var frames=solo(true);
    for(var f:frames)((com.fasterxml.jackson.databind.node.ObjectNode)f.path("motion"))
        .put("floorRoutine",.072).put("floorControl",.059).put("steps",.046).put("dailyMove",.038)
        .put("path",84).put("span",2350);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    for(var f:frames)((com.fasterxml.jackson.databind.node.ObjectNode)f.path("motion")).put("path",26);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void aBriefTurnCanCorroborateButNotReplaceGroupMotion(){
    var frames=json.createArrayNode();
    for(int j=0;j<2;j++){
      var m=frames.addObject().put("track","frame").put("item",7).put("anchor","a"+j)
          .put("ms",j*1660).put("continuity",.97).putObject("motion");
      m.put("shot",0).put("span",j==0?1040:2130).put("changes",j==0?6:11)
          .put("turns",1+j).put("path",j==0?18:52).put("dance",.091).put("rest",.09)
          .put("perform",.102).put("onStage",.079).put("steps",.085).put("dailyMove",.074)
          .put("fest",.092).put("crowd",j==0?.078:.087).put("ensemble",.017).put("costumes",.033);
      var grid=m.putArray("regions");
      for(int row=0;row<4;row++)for(int col=0;col<4;col++)grid.add(col==0?16:(row<1?25:52));
    }
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    var second=(com.fasterxml.jackson.databind.node.ObjectNode)frames.at("/1/motion");
    second.put("costumes",-.015);
    assertFalse(Movement240.decision(frames).has("tag"));
    second.put("costumes",.024).put("path",17);
    assertFalse(Movement240.decision(frames).has("tag"));
    second.put("path",42).put("shot",35);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void sparseViewsNeedAnUnbrokenMotionTrace(){
    var f=sequence();
    f.remove(3);f.remove(2);
    var left=(com.fasterxml.jackson.databind.node.ObjectNode)f.get(0);
    var right=(com.fasterxml.jackson.databind.node.ObjectNode)f.get(1);
    left.withObject("motion").put("shot",0);
    right.put("ms",4760).withObject("motion").put("shot",0);
    assertFalse(Movement240.decision(f).has("tag"));
    var m=right.withObject("motion");
    m.put("activeFrom",0).put("activeTo",4960);
    assertEquals("手势舞",Movement240.decision(f).path("tag").asText());
    m.put("activeFrom",1000);
    assertFalse(Movement240.decision(f).has("tag"));
    m.put("activeFrom",0).put("shot",700);
    assertFalse(Movement240.decision(f).has("tag"));
    m.put("shot",0);right.put("continuity",.65);
    assertFalse(Movement240.decision(f).has("tag"));
  }
  @Test public void motionBridgeComesFromDecodedWindowsAndResetsOnStillness(){
    var tracker=new Movement240();
    for(int n=0;n<22;n++){
      var field=new int[1024];
      for(int k=0;k<64;k++)field[(k/8+8)*32+k%8+(n%2==0?3:16)]=255;
      tracker.add(n*200,field);
    }
    var mark=json.createObjectNode();tracker.describe(4080,mark);
    assertEquals(0,mark.path("activeFrom").asInt(-1));
    assertTrue(mark.path("activeTo").asInt(-1)>=4000);
    for(int n=22;n<32;n++)tracker.add(n*200,new int[1024]);
    var stop=json.createObjectNode();tracker.describe(6030,stop);
    assertFalse(stop.has("activeFrom"));
    tracker.reset();
    var reset=json.createObjectNode();tracker.describe(0,reset);
    assertFalse(reset.has("activeFrom"));
  }

  private ArrayNode twoWindows(){
    var frames=pair();
    for(int i=0;i<2;i++){
      ((com.fasterxml.jackson.databind.node.ObjectNode)frames.get(i)).put("ms",1560*i);
      var m=frames.get(i).withObject("/motion");
      m.put("gesture",.05).put("dance",.079).put("rest",.090).put("perform",.073)
          .put("shot",2).put("turns",4).put("changes",9).put("span",1700).put("path",92);
      m.set("regions",json.valueToTree(new int[]{12,15,8,29,17,65,75,35,29,65,41,40,27,6,5,18}));
    }
    return frames;
  }
  @Test public void runwayTurnsAreNotChoreography(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("dance",.084)
        .put("steps",.075).put("dailyMove",.061)
        .put("pop",.094).put("poseOnly",.086).put("onStage",.084);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    for(var f:frames)f.withObject("/motion").put("runwayWalk",.118).put("inMotion",.083);
    assertFalse(Movement240.decision(frames).has("tag"));
    for(var f:frames)f.withObject("/motion").put("dance",.121);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
  }
  @Test public void runwayAppearanceCannotOverruleMultiplePerformersInTwoWindows(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("dance",.084)
        .put("steps",.075).put("dailyMove",.061).put("pop",.094).put("poseOnly",.086)
        .put("onStage",.084).put("runwayWalk",.118).put("inMotion",.083).put("several",true);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    frames.get(1).withObject("/motion").remove("several");
    assertFalse(Movement240.decision(frames).has("tag"));
    frames.get(1).withObject("/motion").put("several",true).put("shot",3);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void tapShoesNeedRhythmAndLocalMotion(){
    var frames=twoWindows();
    var left=frames.get(0).withObject("/motion");
    for(var f:frames)f.withObject("/motion").put("stepShoes",.130).put("idleShoes",.095)
        .put("tapStep",.10).put("walkingOnly",.062).put("legView",true);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    left.put("idleShoes",.139);
    assertFalse("a single photo",Movement240.decision(frames).has("tag"));
    left.put("idleShoes",.095).put("shot",3);
    assertFalse("different camera",Movement240.decision(frames).has("tag"));
    left.put("shot",2).put("changes",0);
    assertFalse("still frame",Movement240.decision(frames).has("tag"));
  }
  @Test public void crowdNeedsAContinuousPerformanceSignal(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("openCrew",.11).put("openIdle",.082)
        .put("streetDance",.102).put("steps",.066).put("dailyMove",.044);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    for(var f:frames)f.withObject("/motion").put("openIdle",.142);
    assertFalse("ordinary crowd",Movement240.decision(frames).has("tag"));
    for(var f:frames)f.withObject("/motion").put("openIdle",.080).set("regions",json.valueToTree(
        new int[]{65,64,66,65,65,64,66,65,65,64,66,65,65,64,66,65}));
    assertFalse("camera pan",Movement240.decision(frames).has("tag"));
  }
  @Test public void shoeBeatMustRemainStrongerThanIdleFeet(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("stepShoes",.113).put("idleShoes",.110)
        .put("floorBand",.087).put("walkBand",.063)
        .put("tapStep",.094).put("walkingOnly",.07).put("legView",true);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    frames.get(1).withObject("/motion").put("stepShoes",.106);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void dancingInACrowdRequiresJointMotionNotJustStandingInARing(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("joined",.103).put("unrelated",.090)
        .put("steps",.083).put("dailyMove",.062);
    frames.get(0).withObject("/motion").put("path",56);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    frames.get(1).withObject("/motion").put("path",56);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
  @Test public void shortTurnAtACutMustBeComparedAtTheSameRate(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("retroDancing",.110).put("retroStill",.1096)
        .put("dance",.091).put("rest",.095).put("perform",.093);
    var shortOne=frames.get(0).withObject("/motion");
    shortOne.put("span",1150).put("path",53).put("turns",3).put("retroStill",.1088);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    shortOne.put("span",2700);
    assertFalse("short travel over a full window",Movement240.decision(frames).has("tag"));
    shortOne.put("span",1150).put("turns",1);
    assertFalse("pan",Movement240.decision(frames).has("tag"));
    shortOne.put("turns",3).put("retroStill",.1103);
    assertFalse("conflicting direction",Movement240.decision(frames).has("tag"));
  }
  private ArrayNode wideStage(){
    var frames=sequence();frames.remove(3);
    int i=0;
    for(var f:frames){
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).put("ms",2400*i);
      var m=f.withObject("/motion");
      m.put("gesture",.071).put("dance",i==1?.078:.10).put("rest",.081).put("perform",.117)
          .put("rehearse",.096).put("activity",.072).put("steps",.087).put("dailyMove",.071)
          .put("shot",2).put("turns",4).put("changes",9).put("span",2030).put("path",180);
      int[] cells={13,10,9,9,7,11,13,17,10,18,26,14,6,55,4,14};
      cells[2+i*4]=44;
      m.set("regions",json.valueToTree(cells));i++;
    }
    return frames;
  }
  @Test public void stationaryHandRaisesAreNotStageSteps(){
    var frames=wideStage();
    for(var f:frames){
      ((com.fasterxml.jackson.databind.node.ObjectNode)f).put("continuity",.982);
      f.withObject("/motion").put("several",true).put("stepsLesson",.050).put("stageStill",.061);
    }
    assertFalse("seated group raising hands",Movement240.decision(frames).has("tag"));
    for(var f:frames)f.withObject("/motion").put("stepsLesson",.096);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
  }
  @Test public void wideStageRequiresTheSameActiveAreaAndPerformanceThroughThreeWindows(){
    var frames=wideStage();
    var center=frames.get(1).withObject("/motion");
    var decision=Movement240.decision(frames);
    assertEquals("舞蹈",decision.path("tag").asText());
    assertEquals("a1",decision.path("midAnchor").asText());
    center.put("activity",.105);
    assertFalse("ordinary activity in the middle",Movement240.decision(frames).has("tag"));
    center.put("activity",.072).withArray("regions").set(13,json.getNodeFactory().numberNode(4));
    assertFalse("no shared region",Movement240.decision(frames).has("tag"));
    center.withArray("regions").set(13,json.getNodeFactory().numberNode(56));
    center.put("shot",3);
    assertFalse("insert",Movement240.decision(frames).has("tag"));
  }
  @Test public void twoRetroShotsCannotTeachOneAnother(){
    var frames=twoWindows();
    for(var f:frames)f.withObject("/motion").put("retroDancing",.125).put("retroStill",.113)
        .put("dance",.092).put("rest",.094).put("perform",.094).put("path",120);
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    frames.get(0).withObject("/motion").put("shot",0);
    assertFalse(Movement240.decision(frames).has("tag"));
    for(var f:frames)f.withObject("/motion").put("shot",0).put("retroStill",.136);
    assertFalse("speaker in an old movie",Movement240.decision(frames).has("tag"));
  }
  @Test public void aSoloDancerCanRemainInsideTheCentralColumns(){
    var frames=twoWindows();
    for(var f:frames){
      var m=f.withObject("/motion");
      m.put("showSteps",.114).put("showPose",.091).put("soleDancer",.12).put("soleStill",.089)
        .put("dance",.089).put("perform",.124).put("path",154).put("rest",.094);
      m.set("regions",json.valueToTree(new int[]{4,8,8,9,2,62,12,4,7,37,31,9,7,16,15,9}));
    }
    assertEquals("舞蹈",Movement240.decision(frames).path("tag").asText());
    frames.get(0).withObject("/motion").put("shot",4);
    assertFalse(Movement240.decision(frames).has("tag"));
    for(var f:frames)f.withObject("/motion").put("shot",4).put("path",15);
    assertFalse(Movement240.decision(frames).has("tag"));
  }
}
