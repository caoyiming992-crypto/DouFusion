package com.hhst.dydownloader.library;

import java.util.Map;
import static org.junit.Assert.*;
import org.junit.Test;

public class Material243Test {
  @Test public void disputedColourStillNeedsTwoIndependentFabricSignals(){
    var ctx=new java.util.HashMap<>(Map.of("nylon",.112f,"bare",.101f,"leggings",.10f,
        "~knit",.13f,"~knitAlt",.11f,"~socksLeg",.145f,"~socksNegative",.12f));
    var garment=new java.util.HashMap<>(ctx);
    var full=new GarmentVision.Field("全图",null,garment,null);
    assertTrue(GarmentVision.neutralFabric(ctx,full));
    ctx.put("leggings",.14f);
    assertFalse(GarmentVision.neutralFabric(ctx,full));
    ctx.put("leggings",.09f);
    garment.put("~socksNegative",.18f);
    assertFalse(GarmentVision.neutralFabric(ctx,full));
  }
  private GarmentVision.Field view(float leg,float dark,float pants,float hose){
    return new GarmentVision.Field("下装",null,Map.of("@leggings",leg,"黑丝",dark,
        "~trousers",pants,"~hosiery",hose),null);
  }
  @Test public void bootsAndDarkLegsAloneDoNotSettleTheMaterial(){
    var tights=view(.18f,.212f,.151f,.19f);
    var pants=view(.20f,.179f,.175f,.15f);
    assertTrue(GarmentVision.continuousPants(pants,view(.16f,.17f,.152f,.141f)));
    assertFalse(GarmentVision.continuousPants(pants,tights));
    assertFalse(GarmentVision.continuousPants(tights,pants));
    assertFalse(GarmentVision.continuousPants(view(.20f,.179f,.17f,.169f),pants));
  }
  @Test public void sportsFabricNeedsLocalAndFullEvidence(){
    var scene=Map.of("~lycra",.105f,"~hosieryLook",.078f);
    var sport=new GarmentVision.Field("全图",null,Map.of("@leggings",.24f,"黑丝",.16f,
        "~socksLeg",.15f,"~socksNegative",.18f),null);
    var lower=new GarmentVision.Field("下装",null,Map.of("~socksLeg",.14f,"~socksNegative",.17f),null);
    assertTrue(GarmentVision.opaqueSportswear(scene,sport,lower));
    assertFalse(GarmentVision.opaqueSportswear(scene,sport,
        new GarmentVision.Field("下装",null,Map.of("~socksLeg",.18f,"~socksNegative",.17f),null)));
    assertFalse(GarmentVision.opaqueSportswear(Map.of("~lycra",.097f,"~hosieryLook",.102f),sport,lower));
  }
  @Test public void textileDoesNotDetermineBlackOrSkinTone(){
    var outfit=Map.of("~knit",.14f,"~knitAlt",.11f,"~socksLeg",.121f,"~socksNegative",.094f,
        "nylon",.118f,"bare",.10f,"leggings",.089f);
    var textile=Map.of("~knit",.201f,"~knitAlt",.16f,"~socksLeg",.18f,"~socksNegative",.16f,
        "~hosiery",.154f,"~trousers",.119f);
    assertTrue(GarmentVision.sheerFabric(outfit,new GarmentVision.Field("全图",null,textile,null)));
    var rival=new java.util.HashMap<>(textile);
    rival.put("~socksNegative",.188f);
    assertFalse(GarmentVision.sheerFabric(outfit,new GarmentVision.Field("全图",null,rival,null)));
    rival.putAll(textile);rival.put("~trousers",.156f);
    assertFalse(GarmentVision.sheerFabric(outfit,new GarmentVision.Field("全图",null,rival,null)));
  }
}
