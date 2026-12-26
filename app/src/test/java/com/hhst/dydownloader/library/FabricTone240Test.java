package com.hhst.dydownloader.library;

import static org.junit.Assert.*;
import org.junit.Test;

/** Boundaries only. A hue can veto an incompatible colour, not assert a fabric. */
public class FabricTone240Test {
  private static ClothesMap tone(int label,int fill,int ambient,int samples){
    final int side=128,n=side*side;
    float[] logits=new float[n*18];
    int[] rgb=new int[512*512];
    java.util.Arrays.fill(rgb,ambient);
    for(int y=37;y<49;y++)for(int x=61;x<76;x++){
      logits[label*n+y*side+x]=1;
      if(samples-->0)for(int line=y*4;line<y*4+4;line++)
        java.util.Arrays.fill(rgb,line*512+x*4,line*512+(x+1)*4,fill);
    }
    return new ClothesMap(logits,rgb,640,480);
  }
  private boolean hair(int x0,int y0,int end){
    var mask=new float[128*128*18];
    for(int y=20;y<35;y++)for(int x=50;x<66;x++)
      mask[11*128*128+128*y+x]=1;
    for(int y=y0;y<end;y++)for(int x=x0;x<x0+8;x++)
      mask[2*128*128+128*y+x]=1;
    return new ClothesMap(mask,new int[512*512],540,960).hairBelow;
  }
  @Test public void hairMustExtendDownFromTheSameHead(){
    assertTrue(hair(43,20,61));
    assertFalse(hair(74,20,37));
    assertFalse("not isolated texture below a face",hair(42,48,78));
    assertFalse("not another person's hair",hair(92,21,63));
  }
  @Test public void textileMayBeVisibleEvenWhenColourIsNot(){
    var local=java.util.Map.of("~clothSit",.096f,"~clothSitNo",.075f,"~thinHose",.084f,"~bareSeat",.08f,"~knit",.06f,"~knitAlt",.061f);
    var scores=new java.util.HashMap<>(java.util.Map.of(
        "~costumeSheer",.185f,"~costumeBare",.145f,"~thinHose",.22f,"~bareSeat",.214f,
        "~knit",.19f,"~knitAlt",.195f,"~drapeHose",.22f,"~drapeNo",.20f));
    var lower=new GarmentVision.Field("下装",null,scores,null);
    assertEquals("丝袜",GarmentVision.drapedMaterial(local,lower));
    scores.put("~knit",.26f);
    scores.put("~thinHose",.26f);
    assertEquals("丝袜",GarmentVision.drapedMaterial(local,lower));
    var dark=new java.util.HashMap<>(local);
    dark.put("~knit",.078f);
    assertEquals("黑丝",GarmentVision.drapedMaterial(dark,lower));
    scores.put("~drapeNo",.225f);
    assertNull(GarmentVision.drapedMaterial(dark,lower));
    scores.put("~drapeNo",.18f);
    dark.put("~bareSeat",.11f);
    assertNull(GarmentVision.drapedMaterial(dark,lower));
  }
  @Test public void tablewareInMotionIsNotEnough(){
    assertFalse(GarmentVision.mealSupport(.061f,.038f,.065f,.051f));
    assertTrue(GarmentVision.mealSupport(.092f,.050f,.082f,.06f));
    assertFalse(GarmentVision.mealSupport(.070f,.086f,.077f,.088f));
    assertTrue(GarmentVision.mealSupport(.088f,.064f,.074f,.060f));
  }
  @Test public void posingMustNotCreateAReflection(){
    assertFalse(GarmentVision.supportsReflection(.02f,.06f,-.008f,-.025f));
    assertFalse(GarmentVision.supportsReflection(.03f,.03f,.011f,-.038f));
    assertFalse(GarmentVision.supportsReflection(-.035f,-.015f,.054f,.060f));
    assertTrue(GarmentVision.supportsReflection(.009f,.034f,.021f,.002f));
    assertTrue(GarmentVision.supportsReflection(.017f,.040f,.005f,.032f));
  }
  @Test public void shaftMustBeatBothShoesAndTrousers(){
    assertTrue(GarmentVision.longShaft(.044f,.034f,.122f,.035f,.026f));
    assertFalse(GarmentVision.longShaft(.044f,.034f,.122f,-.014f,.026f));
    assertFalse(GarmentVision.longShaft(.044f,.034f,.122f,.035f,-.016f));
    assertFalse(GarmentVision.longShaft(.044f,-.014f,.122f,.035f,.026f));
  }
  private static com.fasterxml.jackson.databind.node.ObjectNode lockAt(long ms,int x,int cut){
    var f=Vision.json.createObjectNode().put("track","frame").put("item",2).put("ms",ms).put("continuity",.96);
    f.putObject("motion").put("shot",cut);
    f.putObject("strand").put("x",x).put("y",44).put("size",25).put("cos",.128).put("margin",.009);
    return f;
  }
  @Test public void twoViewsMustKeepTheSameLocalAnchor(){
    var a=lockAt(0,32,0);
    var b=lockAt(1500,33,0);
    var c=lockAt(2700,99,0);
    var d=lockAt(3900,97,1);
    var e=lockAt(4300,96,1).put("item",4);
    var f=lockAt(5100,99,1).put("item",4).put("track","still");
    var frames=Vision.json.createArrayNode().add(a).add(b).add(c).add(d).add(e).add(f);
    GarmentVision.resolveNeighbors(frames);
    assertEquals("长发",b.at("/matches/0/tag").asText());
    for(var v:java.util.List.of(a,c,d,e,f))assertFalse(v.hasNonNull("matches")&&v.get("matches").size()!=0);
    GarmentVision.resolveNeighbors(frames);
    assertEquals(1,b.path("matches").size());
  }
  @Test public void mutedVioletIsNotAShadowOrWarmLight(){
    assertTrue(tone(6,0xff855072,0xff501203,143).vivid);
    assertTrue(tone(6,0xff855072,0xff501203,60).vivid); // other pixels deep red
    assertFalse(tone(6,0xff855072,0xff232023,60).vivid);
    assertFalse(tone(13,0xff9e786a,0xff111010,170).vivid);
    assertFalse(tone(6,0xff252239,0xff906130,170).vivid);
  }
  @Test public void vividLegColourVetoIsLimitedToStrongLocalContradictions(){
    assertTrue(tone(12,0xffae1676,0xff151413,150).vivid);
    assertTrue(tone(6,0xff0055b0,0xff101010,170).vivid);
    assertFalse(tone(6,0xff1c222e,0xffff0000,178).vivid);
    assertFalse(tone(13,0xff455055,0xff139aff,168).vivid);
    assertFalse(tone(12,0xffa26749,0xff2d132a,178).vivid);
    assertFalse(tone(4,0xffae1676,0xff101010,150).vivid);
    assertFalse(tone(12,0xffae1676,0xff101010,10).vivid);
  }
  private ClothesMap lighting(int reference,int lower,int foreground,int material) {
    float[] mask=new float[18*128*128];int[] pixels=new int[512*512];
    java.util.Arrays.fill(pixels,foreground);
    for(int y=15;y<37;y++)for(int x=50;x<61;x++){
      int code=y<21?11:material;
      mask[code*16384+y*128+x]=1;
      pixels[(y*4+2)*512+x*4+2]=code==11?reference:lower;
    }
    return new ClothesMap(mask,pixels,540,960);
  }
  @Test public void visibleMidtonesNeedIndependentColourSupport(){
    assertTrue(lighting(0xffdab7a4,0xffdac1aa,0xff181425,12).unshaded);
    assertTrue(lighting(0xff965223,0xff905021,0xff171023,13).unshaded);
    assertFalse(lighting(0xffdfbbab,0xff494340,0xffead7b1,13).unshaded);
    assertFalse(lighting(0xffdfbbab,0xffeed0b3,0xff1a1a1a,6).unshaded);
    assertFalse(tone(12,0xff906040,0xffd3a974,180).unshaded);
  }
  @Test public void portraitCanContainKneesButNotUnseenShoes(){
    assertTrue(GarmentVision.croppedFabric(280,900,.015f,.03f));
    assertFalse(GarmentVision.croppedFabric(0,0,.06f,.03f));
    assertFalse(GarmentVision.croppedFabric(18,700,.003f,.024f));
    assertFalse(GarmentVision.croppedFabric(240,420,-.003f,.024f));
    assertFalse(GarmentVision.croppedFabric(240,420,.031f,-.009f));
  }
  private static GarmentVision.Field outfit(java.util.Map<String,Float> scores){
    return new GarmentVision.Field("全图",null,scores,null);
  }
  @Test public void raisedShaftNeedsLengthAndSilhouette(){
    var context=java.util.Map.of("~stageBoot",.072f,"~stageShoe",.06f,"~tall",.079f,"~short",.073f);
    var q=new java.util.HashMap<>(java.util.Map.of("~highshaft",.141f,"~lowshaft",.126f,"~tall",.162f,"~short",.132f,"长靴",.173f,"短靴",.148f));
    var boot=new ClothesMap.Foot(.163f,.50f,1.32f);
    assertTrue(GarmentVision.stageShaft(boot,outfit(q),context));
    assertFalse(GarmentVision.stageShaft(new ClothesMap.Foot(.075f,.8f,1.04f),outfit(q),context));
    q.put("~lowshaft",.15f);
    assertFalse(GarmentVision.stageShaft(boot,outfit(q),context));
    var cropped=new ClothesMap.Foot(.24f,.31f,2.22f);
    q.put("~short",.157f);
    assertTrue(GarmentVision.stageShaft(cropped,outfit(q),context));
    q.put("短靴",.181f);
    assertFalse(GarmentVision.stageShaft(cropped,outfit(q),context));
  }
  @Test public void upperCollageCannotInventLegwear(){
    var base=new ClothesMap(new float[18*128*128],new int[512*512],500,600);
    base.count[7]=4100;base.count[12]=440;
    var q=outfit(java.util.Map.of("~topCrop",.205f,"~legCrop",.147f));
    var context=java.util.Map.of("~topCrop",.088f,"~legCrop",.046f);
    assertTrue(GarmentVision.noLowerView(base,q,context));
    base.count[6]=210;
    assertFalse(GarmentVision.noLowerView(base,q,context));
    base.count[7]=0;
    var shorts=java.util.Map.of("~frayedShorts",.108f,"~otherBottom",.081f,"~hotPants",.097f,"~skirtLine",.070f);
    assertTrue(GarmentVision.shortLegs(base,shorts));
    base.count[12]=0;
    assertFalse(GarmentVision.shortLegs(base,shorts));
    base.count[12]=800;base.count[5]=540;
    assertFalse(GarmentVision.shortLegs(base,shorts));
  }
  @Test public void coatedTrousersNeedIndependentWholeAndCropEvidence(){
    var context=java.util.Map.of("~glossPants",.092f,"~softHose",.077f);
    var full=outfit(java.util.Map.of("~glossPants",.157f,"~softHose",.126f));
    var patch=java.util.Map.of("~glossPants",.112f,"~softHose",.094f);
    var part=outfit(java.util.Map.of("~glossPants",.186f,"~softHose",.155f));
    assertTrue(GarmentVision.coated(patch,part,context,full));
    var other=java.util.Map.of("~glossPants",.101f,"~softHose",.119f);
    assertFalse(GarmentVision.coated(other,part,context,full));
    assertFalse(GarmentVision.coated(patch,part,other,full));
    assertFalse(GarmentVision.coated(patch,outfit(other),context,full));
    assertFalse(GarmentVision.coated(patch,part,context,outfit(other)));
  }
  @Test public void separateLegEdgesCanHaveSmallDiscontinuousSkirtMask(){
    var shape=new ClothesMap(new float[18*128*128],new int[512*512],600,360);
    shape.count[5]=55;shape.count[6]=790;shape.count[12]=620;shape.faces=2;
    var context=java.util.Map.of("~frayedShorts",.141f,"~otherBottom",.090f,"~hotPants",.112f,"~skirtLine",.075f);
    assertTrue(GarmentVision.shortLegs(shape,context));
    shape.count[5]=390;
    assertFalse(GarmentVision.shortLegs(shape,context));
    shape.count[5]=28;shape.count[6]=120;
    assertFalse(GarmentVision.shortLegs(shape,context));
  }

  private static ClothesMap litLegs(int ref,int leg,int shoulders) {
    int n=128*128;
    float[] mask=new float[n*18];
    int[] px=new int[512*512];
    // 280 cells exercise colour comparison below Android rectangle extraction.
    for(int y=12;y<40;y++)for(int x=47;x<57;x++){
      int label=y<23?shoulders:6;
      mask[n*label+128*y+x]=1;
      px[512*(y*4+2)+4*x+2]=label==6?leg:ref;
    }
    return new ClothesMap(mask,px,520,940);
  }
  @Test public void aPantsMaskUnderWarmLightIsNotProofOfDarkHosiery(){
    assertTrue(litLegs(0xffb78a7e,0xffb2857c,11).warmReflection);
    assertTrue(litLegs(0xffb78a7e,0xff6c412f,14).warmReflection);
    assertFalse("neutral fabric",litLegs(0xffb78a7e,0xff353134,11).warmReflection);
    assertFalse("no reference area",litLegs(0xffb78a7e,0xffb2857c,4).warmReflection);
    assertFalse("grey shot",litLegs(0xff898989,0xff898989,11).warmReflection);
  }

  @Test public void patternedWoolIsNotAnOpenMeshOrBlackNylon(){
    var patch=new ClothesMap(new float[18*128*128],new int[512*512],520,940);
    patch.count[9]=410;
    var wool=java.util.Map.of("~woolSock",.104f,"~fineBlack",.110f,"~legCrop",.118f,"~topCrop",.054f);
    var image=outfit(java.util.Map.of("~woolSock",.18f,"~fineBlack",.20f));
    assertTrue(GarmentVision.knittedFootwear(patch,wool,image,-.02f));
    assertFalse("two towers still see the dark shade",GarmentVision.knittedFootwear(patch,wool,image,.022f));
    assertFalse("Marqo resolves the finer texture",GarmentVision.knittedFootwear(patch,wool,outfit(java.util.Map.of("~woolSock",.13f,"~fineBlack",.23f)),-.02f));
    patch.faces=1;
    assertFalse("not a close view",GarmentVision.knittedFootwear(patch,wool,image,-.02f));
  }
  @Test public void visibleSkirtAboveAnIsolatedFootCanRequestReview(){
    assertTrue(ClothesMap.lowerFabric(24,185,136,160));
    assertFalse(ClothesMap.lowerFabric(24,0,136,160));
    assertFalse(ClothesMap.lowerFabric(24,185,0,160));
    assertFalse(ClothesMap.lowerFabric(24,185,136,0));
  }
  @Test public void twoHemsNeedConfirmationOnTheSameLowerRegion(){
    var m=new ClothesMap(new float[18*128*128],new int[512*512],480,720);
    m.count[6]=500;m.count[12]=820;m.faces=1;
    var vote=java.util.Map.of("waistBand",.103f,"flaredHem",.076f,"~hotPants",.110f,"~skirtLine",.091f);
    var panel=outfit(java.util.Map.of("~hotPants",.254f,"~skirtLine",.167f));
    assertTrue(GarmentVision.separateHems(m,vote,panel));
    m.faces=2;
    assertFalse(GarmentVision.separateHems(m,vote,panel));
    m.faces=1;m.count[5]=200;
    assertFalse(GarmentVision.separateHems(m,vote,panel));
    m.count[5]=0;
    assertFalse(GarmentVision.separateHems(m,vote,outfit(java.util.Map.of("~hotPants",.204f,"~skirtLine",.241f))));
  }
  @Test public void stepsRemainCroppedWhenHandsOrALiftedKneeChangeTheMask(){
    var shape=new ClothesMap(new float[18*128*128],new int[512*512],600,340);
    shape.count[4]=350;shape.count[12]=215;shape.count[9]=152;
    var context=java.util.Map.of("stepShoes",.120f,"idleShoes",.108f,"tapStep",.103f,"walkingOnly",.082f,
        "~legCrop",.101f,"~topCrop",.068f);
    assertTrue(GarmentVision.stepCrop(shape,context));
    shape.count[5]=160;
    assertFalse(GarmentVision.stepCrop(shape,context));
    shape.count[5]=0;shape.faces=1;
    assertFalse(GarmentVision.stepCrop(shape,context));
  }
  @Test public void splitPantLegsWithNoSkirtAreaVetoOnlyUnsupportedWholeView(){
    var shape=new ClothesMap(new float[18*128*128],new int[512*512],480,860);
    shape.count[6]=565;shape.count[13]=500;shape.faces=1;
    var context=java.util.Map.of("~hotPants",.102f,"~skirtLine",.087f);
    assertTrue(GarmentVision.separateLegs(shape,context));
    shape.faces=2;
    assertFalse(GarmentVision.separateLegs(shape,context));
    shape.faces=1;shape.count[5]=100;
    assertFalse(GarmentVision.separateLegs(shape,context));
  }
  @Test public void sameFootworkOnTheNextFrameDoesNotDependOnAShoeMask(){
    var shape=new ClothesMap(new float[18*128*128],new int[512*512],720,480);
    shape.count[12]=380;shape.count[7]=232;
    var tap=java.util.Map.of("stepShoes",.115f,"idleShoes",.108f,"tapStep",.100f,"walkingOnly",.086f,
        "~legCrop",.107f,"~topCrop",.086f);
    assertTrue(GarmentVision.stepCrop(shape,tap));
    shape.faces=1;shape.count[7]=0;shape.count[9]=200;
    assertTrue(GarmentVision.stepCrop(shape,tap));
    shape.count[4]=500;
    assertFalse(GarmentVision.stepCrop(shape,tap));
    shape.count[4]=0;shape.count[5]=92;
    assertFalse(GarmentVision.stepCrop(shape,tap));
  }
  @Test public void uncertainSideSeamIsNotASkirtOrAConfirmedShortHem(){
    var shape=new ClothesMap(new float[18*128*128],new int[512*512],480,720);
    shape.count[6]=555;shape.count[13]=700;
    var vote=java.util.Map.of("waistBand",.09f,"flaredHem",.078f,"~hotPants",.091f,"~skirtLine",.089f);
    assertTrue(GarmentVision.separateLegs(shape,vote));
    assertFalse(GarmentVision.separateHems(shape,vote,outfit(java.util.Map.of("~hotPants",.260f,"~skirtLine",.215f))));
    shape.count[6]=200;assertFalse(GarmentVision.separateLegs(shape,vote));
  }
}
