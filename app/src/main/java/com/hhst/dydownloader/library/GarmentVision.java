package com.hhst.dydownloader.library;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.SystemClock;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.ImageTower.Model.*;
import static com.hhst.dydownloader.library.Vision.json;

/** One upright frame. Segmentation provides geometry, never a garment decision. */
final class GarmentVision {
  static final String SPACE="marqo-e7e5df63/512/fit-cubic1/seg-4f9d3e4f";
  static final String PIPELINE=Encoder231.MODEL+"+"+SPACE+"/r28";
  final Map<String,Float> context;
  final List<Field> fields=new ArrayList<>(3);
  final List<Encoder231.Hit> general;
  ClothesMap map;
  ClothesMap.Foot foot;
  String missing="";
  long fullNs,segmentNs,partsNs;
  float[] whole;
  Map<String,Float> plate;
  final Map<String,Map<String,Float>> detail=new HashMap<>(2);
  Rect dining;
  private boolean sideLower,sidePlate;
  record Field(String place,Rect box,Map<String,Float> scores,byte[] embedding){
    float at(String name){return scores.getOrDefault(name,-1f);}
    float max(String... ids){
      float top=-1;
      for(String id:ids)top=Math.max(top,at(id));
      return top;
    }
  }
  GarmentVision(Encoder231 encoder,float[] generalFeature){
    context=encoder.contrast(generalFeature);
    general=encoder.classify(generalFeature);
  }
  boolean relevant(){
    return context.get("portrait")>.064f&&context.get("portrait")>context.get("still")-.018f
        ||context.get("~ceremony")>.060f&&context.get("~ceremony")>context.get("~dressDown")+.012f
        ||context.get("nylon")>.09f||context.get("black")>.094f;
  }
  private void project(Encoder231 encoder,Bitmap src,String place,Rect box,AiFrames.Guard guard)throws IOException{
    float[] v;
    if(box==null&&whole!=null)v=whole;
    else{
      var tower=encoder.engine(OUTFIT);
      synchronized(tower){v=tower.vector(src,box,guard);}
      if(box==null)whole=v;
    }
    fields.add(new Field(place,box,encoder.garment(v),Encoder231.quantize(v)));
  }
  void examine(Encoder231 encoder,Bitmap src,AiFrames.Guard guard)throws IOException{
    guard.check();
    long now=SystemClock.elapsedRealtimeNanos();
    boolean reused=whole!=null;
    project(encoder,src,"全图",null,guard);
    long done=SystemClock.elapsedRealtimeNanos();fullNs=reused?0:done-now;
    guard.check();
    if(Math.min(src.getWidth(),src.getHeight())<64){missing="局部像素不足";return;}
    try{
      var tower=encoder.engine(REGION);
      synchronized(tower){
        map=tower.segment(src,guard);
        foot=map.foot(src.getWidth(),src.getHeight());
      }
    }catch(AiLibrary.Halt stop){throw stop;}
    catch(IOException e){
      missing="分割失败 · "+e.getMessage();return;
    }
    long ready=SystemClock.elapsedRealtimeNanos();segmentNs=ready-done;
    if(map.ambiguous)missing="多人或区域重叠";
    else if(map.regions.isEmpty())missing="无清晰独立区域";
    int w=src.getWidth(),h=src.getHeight();
    boolean diningCue=context.get("dining")>=.055f&&context.get("meal")>=.036f;
    int side=w>=h&&context.get("dish")>.050f&&context.get("dining")>.050f&&context.get("meal")>.045f?map.occupiedSide():0;
    var regions=map.regions;
    if(side==0&&map.lowerOnly){
      if(context.get("black")>.064f||context.get("boots")>.065f||context.get("nylon")>.075f)
        missing="上身重叠，仅复核彼此分离的下装，不推断人物归属";
      else{regions=List.of();missing="多人且衣物相连，未见明确的下装复核线索";}
    }
    if(side!=0){
      var left=new Rect(0,0,w/2,h);
      var right=new Rect(w/2,0,w,h);
      var person=side<0?left:right;
      dining=side<0?right:left;
      sidePlate=true;
      if(map.ambiguous||map.faces>1||regions.isEmpty()){
        // A separate plate can still be reviewed. Do not crop across people.
        regions=List.of();
      }else{
        // When a meal shares a frame with a covered leg, use the one remaining
        // region for textile evidence. A wide top can hide the end of leggings.
        if(map.count[6]>.80f*map.bottoms()&&regions.get(0).name().equals("下装")){
          var patch=new Rect(regions.get(0).box());
          if(patch.top>0&&patch.intersect(person)&&patch.width()>=40){
            person=patch;sideLower=true;
          }
        }
        regions=List.of(new ClothesMap.Part(sideLower?"下装":"穿搭局部",person));
      }
    }
    for(var roi:regions){
      guard.check();
      project(encoder,src,roi.name(),roi.box(),guard);
      if(side!=0||roi.name().startsWith("独立")||roi.name().equals("下装")&&(context.get("black")>.059f||context.get("boots")>.064f||map.shoes()>=36&&context.get("~highPump")>context.get("~lowPump"))){
        guard.check();
        var general=encoder.engine(GENERAL);
        synchronized(general){detail.put(roi.name(),encoder.contrast(general.vector(src,roi.box(),guard)));}
      }
    }
    // A full view of diners often contains a small serving. Only review an
    // ambiguous table when there is room in the per-frame region budget.
    if(dining==null&&fields.size()<3&&diningCue&&context.get("empty")<.08f&&context.get("meal")<.085f)
      dining=map.faces>1?new Rect(w/4,h/5,w*3/4,h*4/5):new Rect(w/5,h/2,w*4/5,h);
    if(dining!=null){
      guard.check();
      var general=encoder.engine(GENERAL);
      synchronized(general){plate=encoder.contrast(general.vector(src,dining,guard));}
    }
    partsNs=SystemClock.elapsedRealtimeNanos()-ready;
  }
  void writeFields(AiIndex db,long work,long item,long revision,String anchor){
    for(var field:fields){
      var rect=field.box();
      db.write("INSERT OR REPLACE INTO df_outfit VALUES(?,?,?,?,?,?,?,?)",
          work,item,revision,anchor,SPACE,field.place(),rect==null?"":rect.flattenToString(),field.embedding());
    }
  }
  void explain(ObjectNode f){
    if(!fields.isEmpty()){
      f.put("outfit",SPACE).put("fullNs",fullNs).put("segmentNs",segmentNs).put("partsNs",partsNs);
      for(var fld:fields)f.withArray("areas").addObject().put("place",fld.place())
          .put("bounds",fld.box()==null?"":fld.box().flattenToString());
      if(plate!=null)f.withArray("areas").addObject().put("place","餐桌局部").put("bounds",dining.flattenToString());
      if(map!=null&&map.vivid)f.put("colourConflict",true);
      if(map!=null&&!map.ambiguous&&!map.lowerOnly&&map.faces==1&&map.tops()>=150)f.put("singleTop",true).put("neckline",map.neckline);
      if(!missing.isEmpty())f.put("regionNote",missing);
      if(map==null&&missing.startsWith("分割失败"))f.put("localRetry",true);
    }else f.put("regionNote","整图未发现需复核的穿搭");
    if(f.path("ms").asLong(-1)>=0){
      var motion=f.putObject("motion");
      for(var key:List.of("dance","gesture","wave","hair","rest","perform","hands","ordinary","rehearse","activity",
          "steps","dailyMove","onStage","stageControl","pairSpin","pairTalk","fest","crowd","pop","poseOnly","handSteps","handDaily",
          "stepsLesson","stageStill","floorRoutine","floorControl",
          "stepShoes","idleShoes","tapStep","walkingOnly","floorBand","walkBand",
          "runwayWalk","inMotion","openCrew","openIdle","streetDance","joined","unrelated",
          "showSteps","showPose","soleDancer","soleStill","retroDancing","retroStill"))motion.put(key,context.get(key));
      if(map!=null&&map.faces>1)motion.put("several",true);
      if(map!=null&&map.faces==0&&map.shoes()>=36&&map.tops()*2<map.bottoms())motion.put("legView",true);
      if(!fields.isEmpty()){
        var full=fields.get(0);
        motion.put("ensemble",context.get("~groupDance")-context.get("~groupExercise"))
            .put("costumes",full.at("~groupDance")-full.at("~groupExercise"));
      }
      if(map!=null&&map.faces<=1&&!map.ambiguous&&map.armSpan>0)motion.put("armSpan",map.armSpan);
      if(map!=null&&map.faces<=1&&!map.ambiguous&&map.tops()>230){
        motion.put("bodyX",map.upperX).put("bodyY",map.upperY).put("torso",map.tops())
            .put("reachX",map.handsX-map.upperX).put("reachY",map.handsY-map.upperY).put("arms",map.arms());
      }
      if(map!=null&&map.faces==1&&!map.ambiguous){
        motion.put("x",map.faceX).put("y",map.faceY).put("arms",map.arms())
            .put("dx",map.handsX-map.faceX).put("dy",map.handsY-map.faceY);
      }
    }
  }
  // The laboratory can evaluate the identical decision functions with only the
  // first field or without general context. Normal inference always uses all evidence.
  // Hard negatives share a silhouette or a venue. Compare in each tower's
  // own space; never treat a large absolute cosine as a calibrated percentage.
  private void scene(ObjectNode frame,List<Field> views,Map<String,ObjectNode> keep){
    float live=context.get("direct"),other=context.get("informal");
    if(context.get("venue")>.062f&&live>.079f&&live>other+.007f)
      keep.put("舞台",hit("舞台","SigLIP","演出环境",live,live-other));
    float stage=context.get("openStage"),practice=context.get("ordinaryRoom");
    if(stage>.079f&&stage>practice+.008f&&context.get("venue")>.061f&&live>.065f&&live>=other-.002f)
      keep.putIfAbsent("舞台",hit("舞台","SigLIP","舞台环境",stage,stage-practice));
    float mic=context.get("stageMic"),speech=context.get("streetMic");
    if(mic>.075f&&mic>speech+.007f&&context.get("stageWear")>.075f&&live>.066f&&live>other+.007f)
      keep.putIfAbsent("舞台",hit("舞台","SigLIP","现场演出",mic,mic-speech));
    if(keep.containsKey("街拍")){
      boolean show=frame.path("track").asText().equals("frame")&&context.get("pop")>.08f&&
          context.get("steps")>context.get("dailyMove")+.006f&&context.get("onStage")>.06f;
      boolean green=false;
      if(!views.isEmpty()){
        float park=views.get(0).at("~ruralPark")-views.get(0).at("~streetFrame");
        green=park>.024f&&context.get("~ruralPark")>context.get("~streetFrame")-.008f||
            park>.045f&&map!=null&&map.shoes()<50;
      }
      if(show||green||context.get("inside")>context.get("outdoor")+.004f)
        reject(frame,keep,show?"演出背景，不足以确认街拍":"室外人像不足以确认街拍，缺少街道依据","街拍");
    }
    float car=context.get("vehicles"),street=context.get("city");
    if(car>.069f&&car>street+.004f)keep.put("汽车",hit("汽车","SigLIP","全图",car,car-street));
    float musical=context.get("monochromeShow"),road=context.get("vintageCar");
    if(keep.containsKey("汽车")&&musical>.080f&&context.get("perform")>.073f&&musical>car+.009f&&
        (musical>road||car-street<.010f&&context.get("retroDancing")>Math.max(road+.008f,context.get("retroStill"))))
      reject(frame,keep,"黑白演出场景，未见独立车辆依据","汽车");
    if(!views.isEmpty()){
      var view=views.get(0);
      float dog=view.at("~walking"),walk=view.at("~pedestrians");
      if(context.get("~dog")>.058f&&context.get("~walking")>.07f&&dog>.18f&&dog>walk+.010f)
        keep.put("宠物",hit("宠物","Marqo + SigLIP","人与宠物",dog,dog-walk));
    }
  }
  private void cut(ObjectNode frame,Field view,Map<String,ObjectNode> keep){
    float white=context.get("~buttons"),front=context.get("~blouseAlt");
    if(map.tops()>100&&white>.078f&&white>front&&context.get("blouse")>context.get("jacket")
        &&view.at("~buttons")>.145f&&view.at("~buttons")>view.at("~blouseAlt")-.01f)
      keep.put("白衬衫",hit("白衬衫","Marqo + SigLIP","上装 · 翻领与门襟",white,white-front));
    float denim=context.get("jeans"),other=context.get("notJeans");
    if((fields.size()>1||denim>other+.006f)&&map.count[6]>150&&denim>.067f&&denim>other&&context.get("denim")>.081f)
      keep.putIfAbsent("牛仔裤",hit("牛仔裤","SegFormer + SigLIP","裤装 · 牛仔布料",denim,denim-other));
    float skirt=context.get("~separate"),dress=context.get("~same");
    if(skirt>.09f&&skirt>dress+.011f&&skirt>context.get("casual")+.005f&&context.get("mini")>.10f&&map.count[7]<100
        &&(map.count[5]>100||view.at("~separate")>=view.at("~same")-.003f))
      keep.putIfAbsent("短裙",hit("短裙","Marqo + SigLIP","上下分界",skirt,skirt-dress));
    var localHem=detail.get("下装");
    if(localHem!=null)for(var part:fields)if(part.place.equals("下装")&&separateHems(map,localHem,part)){
      float shortScore=localHem.get("waistBand");
      keep.put("热裤",hit("热裤","SegFormer + SigLIP + Marqo","下装 · 独立裤口",shortScore,shortScore-localHem.get("flaredHem")));
      reject(frame,keep,"同一区域两段裤口，未辨认到裙片","短裙","百褶裙","连衣裙","旗袍");
      return;
    }
    if(localHem!=null&&keep.containsKey("短裙")&&keep.get("短裙").path("model").asText().equals("SigLIP")
        &&separateLegs(map,localHem))
      reject(frame,keep,"局部可见分开的裤腿，不能仅凭整体轮廓确认裙片","短裙");
    if(shortLegs(map,context)){
      float shorts=context.get("~frayedShorts");
      keep.put("热裤",hit("热裤","SegFormer + SigLIP","短裤口与腿部可见",shorts,shorts-context.get("~otherBottom")));
      reject(frame,keep,"短裤腿分开且有裤口，未见独立裙片或连续长裤","短裙","百褶裙","牛仔裤","瑜伽裤");
      return;
    }
    float pleat=context.get("~check"),plain=context.get("~smooth");
    float otherMargin=view.at("~check")-view.at("~smooth");
    if(map.count[5]>100&&pleat>plain+.009f&&otherMargin>.009f)
      keep.put("百褶裙",hit("百褶裙","Marqo + SigLIP","裙装 · 褶纹",pleat,pleat-plain));
    else if(keep.containsKey("百褶裙")&&pleat<plain&&otherMargin<-.01f)
      frame.withArray("decisions").add(keep.remove("百褶裙").put("why","轮廓相似，褶纹证据不足"));
  }
  private static void reject(ObjectNode frame,Map<String,ObjectNode> keep,String reason,String... tags){
    for(String name:tags){
      var item=keep.remove(name);
      if(item!=null)frame.withArray("decisions").add(item.put("why",reason).put("corrected",true));
    }
  }
  // A borrowed shape in an unoccupied or animal-only view cannot stand in for
  // clothing evidence. Keep a person with an animal distinct from an isolated pet.
  private void competition(ObjectNode frame,Map<String,ObjectNode> keep){
    float cat=Math.max(context.get("catScene"),context.get("creature"));
    float petHuman=context.get("petHuman"),wear=context.get("wearScene");
    boolean pet=cat>.065f&&cat>petHuman+.009f&&cat>wear-.008f;
    boolean sky=Math.max(context.get("astral"),context.get("aircraft"))>.09f&&
        Math.max(context.get("astral"),context.get("aircraft"))>wear+.016f;
    boolean gear=context.get("machines")>.091f&&context.get("machines")>wear+.015f;
    if(pet||sky||gear){
      String reason=pet?"动物主体明显，缺少独立穿搭或场景依据":sky?"天空或飞行器特征占优":"器械轮廓占优";
      if(map==null||map.faces==0)
        reject(frame,keep,reason,"牛仔裤","白衬衫","衬衫","长靴","短靴","运动鞋","高跟鞋","紧身上衣","瑜伽裤","连衣裙","短裙");
      if(!gear&&(sky||context.get("vehicles")<cat+.003f))reject(frame,keep,reason,"汽车");
      if(context.get("eatScene")<.067f&&plate==null)reject(frame,keep,reason,"美食");
    }
    if(context.get("closePortrait")>.10f&&context.get("vanity")>context.get("eatScene")+.025f&&context.get("dish")<.08f)
      reject(frame,keep,"近景化妆特征占优，没有餐食依据","美食");
  }
  private void outline(ObjectNode frame,Field view,Map<String,ObjectNode> keep){
    if(map.tops()<100)return;
    var robe=keep.get("汉服");
    if(robe!=null&&"SigLIP".equals(robe.path("model").asText())){
      float modern=context.get("~modernWear")-context.get("~classicRobe");
      float drape=view.at("~classicRobe")-view.at("~modernWear");
      robe.put("cutDelta",drape).put("contextDelta",-modern);
      if(modern>0&&drape<-.016f&&view.at("汉服")<.175f)
        reject(frame,keep,"现代穿搭的轮廓依据更强，未辨认到交领或宽袖","汉服");
    }
    if(context.get("~studio")>context.get("~cityView")+.022f&&view.at("~studio")>view.at("~cityView")+.035f){
      reject(frame,keep,"棚拍背景，未见独立街景","街拍");
      if(view.at("白衬衫")<.125f&&view.at("~buttons")<view.at("~blouseAlt")-.01f)
        reject(frame,keep,"未见衬衫门襟或领口，仅有白色不足以辨认款式","白衬衫","衬衫");
    }
    float arm=context.get("~noSleeve")-context.get("~sleeve");
    float cut=view.at("~noSleeve")-view.at("~sleeve");
    if(arm>.009f&&cut>.035f&&context.get("~noSleeve")>.052f&&view.at("~noSleeve")>.155f)
      keep.putIfAbsent("露肩",hit("露肩","Marqo + SigLIP","上装 · 肩线",view.at("~noSleeve"),cut).put("contextDelta",arm));
    float shape=view.at("~fitUpper")-view.at("~relaxed");
    float slim=context.get("~fitUpper")-context.get("~relaxed");
    if(map.count[4]>=100&&view.at("~fitUpper")>.168f&&view.at("紧身上衣")>.168f&&shape>.016f&&slim>.007f)
      keep.putIfAbsent("紧身上衣",hit("紧身上衣","Marqo + SigLIP","上装 · 贴合与宽松剪裁",view.at("~fitUpper"),shape).put("contextDelta",slim));
    // Judge the garment silhouette, never the wearer's measurements. A loose
    // overshirt can hide the line of the inner layer from the full-frame model.
    float crop=view.at("~cropFit")-view.at("~cropAlt");
    float split=view.at("~splitLook")-view.at("~onePiece");
    boolean separates=map.count[5]>120||context.get("~splitLook")>context.get("~onePiece")+.006f;
    if(separates&&map.count[4]>=100&&view.at("~cropFit")>.15f&&crop>.015f&&split>.01f
        &&shape>.01f&&slim>0&&context.get("~cropFit")>context.get("~cropAlt")-.006f){
      keep.putIfAbsent("紧身上衣",hit("紧身上衣","Marqo + SigLIP","上装 · 分体短款",view.at("~cropFit"),crop).put("waist",split));
      if(map.count[7]==0&&map.count[5]>120)reject(frame,keep,"短款上下装分界更清晰，缺乏连身衣片","旗袍","连衣裙");
    }
    for(var top:fields)if(top.place.equals("上装")&&context.get("~baseFit")>.10f&&context.get("~baseFit")>context.get("~baseAlt")
        &&top.at("~baseFit")>.18f&&top.at("~splitLook")>top.at("~onePiece")&&top.at("紧身上衣")>.17f){
      float fit=top.at("紧身上衣")-top.max("衬衫","连衣裙","西装");
      // With a loose outer layer the item may be small. Require a stronger
      // relative margin against the other visible garment classes in that crop.
      if(fit>(top.at("紧身上衣")>.195f?.008f:.02f))keep.putIfAbsent("紧身上衣",hit("紧身上衣","Marqo + SigLIP","上装 · 内搭剪裁",top.at("紧身上衣"),fit)
          .put("contextDelta",context.get("~baseFit")-context.get("~baseAlt")));
    }
    // A whole-picture label is allowed on a visible garment; competing
    // outfits cannot be used to veto each other.
    if(map.count[7]<55&&map.count[5]>120&&keep.containsKey("短裙")&&view.at("短裙")>view.at("连衣裙")+.025f)
      reject(frame,keep,"分体裙装特征更清晰","连衣裙");
    if(map.faces>1)return;
    float suit=view.at("西装")-view.at("连衣裙");
    boolean tailored=map.count[6]>250&&map.count[7]<60&&context.get("formal")>.081f&&
        context.get("~lapels")>.081f&&view.at("西装")>.160f&&suit>.010f;
    if(tailored){
      keep.putIfAbsent("西装",hit("西装","Marqo + SigLIP","翻领与裤装",view.at("西装"),suit));
      reject(frame,keep,"分体西装和裤装轮廓更明确","礼服","连衣裙","旗袍","汉服");
    }else if(map.count[7]>300&&context.get("~ceremony")>Math.max(.060f,context.get("~dressDown")+.012f)
        &&view.at("~ceremony")>Math.max(.185f,view.at("~dressDown")+.025f)){
      keep.putIfAbsent("礼服",hit("礼服","Marqo + SigLIP","礼服剪裁",view.at("~ceremony"),view.at("~ceremony")-view.at("~dressDown")));
    }
    if(keep.containsKey("旗袍")&&keep.containsKey("汉服")){
      String preferred=view.at("汉服")>view.at("旗袍")?"汉服":"旗袍";
      for(String tag:List.of("汉服","旗袍"))if(!tag.equals(preferred)||view.at(tag)<.192f)
        reject(frame,keep,"裙装风格有冲突，具体款式证据不足",tag);
    }
  }
  // A still can support a yoga pose. Equipment, ballet attire and a stage
  // sequence are independent alternatives; a dancer's pose alone is ambiguous.
  // Review visibility after combining the independent scene, full outfit
  // and crop votes. A rejected candidate remains visible in the trace.
  // A blanket or cushion can dominate the global embedding. Require a
  // separated lower region and independent contrasts on that exact patch.
  static String drapedMaterial(Map<String,Float> local,Field fabric){
    if(local.get("~clothSit")<=local.get("~clothSitNo")+.012f||
        local.get("~thinHose")<local.get("~bareSeat")||
        fabric.at("~drapeHose")<=fabric.at("~drapeNo")+.012f||
        fabric.at("~costumeSheer")<=fabric.at("~costumeBare")+.020f)return null;
    return local.get("~knit")>local.get("~knitAlt")&&
        fabric.at("~knit")>fabric.at("~knitAlt")+.020f&&
        fabric.at("~thinHose")>fabric.at("~bareSeat")+.020f?"黑丝":"丝袜";
  }
  static boolean supportsReflection(float reflection,float fashion,float phone,float device){
    return reflection>-.012f&&fashion>0&&phone>-.01f&&device>-.01f&&(phone>.010f||device>.015f);
  }
  static boolean mealSupport(float food,float people,float meal,float table){
    return food>.068f&&food>people+.010f||meal>table+.018f&&food>=people;
  }
  static boolean croppedFabric(int leg,int trousers,float visible,float material){
    return leg>=90&&leg+trousers>=300&&visible>.008f&&material>.010f;
  }
  static boolean stepCrop(ClothesMap shape,Map<String,Float> scene){
    if(shape.faces>1||shape.count[5]>=65||scene.get("stepShoes")<=.095f||
        scene.get("tapStep")<=scene.get("walkingOnly")+.012f)return false;
    if(shape.faces==0&&shape.shoes()>=36&&shape.tops()<shape.bottoms())return true;
    // During a step the raised shoe may vanish from the shoe mask or be
    // segmented as a face. Require visible legs and two crop comparisons.
    return (shape.faces==0||shape.tops()==0&&shape.shoes()>=36)&&shape.bottoms()>=180
        &&(shape.tops()<shape.bottoms()||shape.shoes()>=100)
        &&scene.get("stepShoes")>scene.get("idleShoes")+.003f&&scene.get("~legCrop")>scene.get("~topCrop")+.015f;
  }
  // A continuous trouser mask also occurs on opaque tights. Require both
  // scales to favour trousers, and the complete outfit to favour leggings.
  static boolean continuousPants(Field full,Field lower){
    return full.at("@leggings")>full.at("黑丝")+.012f
        &&full.at("~trousers")>full.at("~hosiery")+.008f
        &&lower.at("~trousers")>lower.at("~hosiery")+.008f;
  }
  static boolean opaqueSportswear(Map<String,Float> scene,Field full,Field lower){
    return scene.get("~lycra")>scene.get("~hosieryLook")+.012f
        &&full.at("@leggings")>full.at("黑丝")+.035f
        &&full.at("~socksNegative")>full.at("~socksLeg")+.015f
        &&lower.at("~socksNegative")>lower.at("~socksLeg")+.015f;
  }
  static boolean sheerFabric(Map<String,Float> scene,Field full){
    return scene.get("nylon")>.100f&&scene.get("nylon")>Math.max(scene.get("bare"),scene.get("leggings"))+.008f
        &&scene.get("~knit")>scene.get("~knitAlt")+.020f&&full.at("~knit")>full.at("~knitAlt")+.020f
        &&scene.get("~socksLeg")>scene.get("~socksNegative")+.010f
        &&full.at("~socksLeg")>full.at("~socksNegative")+.006f
        &&full.at("~hosiery")>full.at("~trousers")+.015f;
  }
  private void visibleParts(ObjectNode frame,Field full,Map<String,ObjectNode> keep){
    boolean footwearView=stepCrop(map,context);
    if(footwearView||map.faces==0&&map.shoes()>60&&map.tops()*2<map.bottoms()
        &&map.count[5]+map.count[7]<50&&context.get("~legCrop")>context.get("~topCrop")+.01f){
      reject(frame,keep,"画面仅显示小腿与鞋，缺少裙摆依据","短裙","百褶裙");
      if(footwearView&&full.at("~lowPump")>full.at("~highPump")+.02f)
        reject(frame,keep,"舞步近景缺少明确增高鞋跟","高跟鞋");
    }
    int legs=map.count[12]+map.count[13],shoes=map.shoes(),face=map.count[11];
    float hair=full.at("~longHair"),shorter=full.at("~shortHair");
    if(map.hairBelow&&hair>.127f&&hair>shorter+.009f&&
        context.get("~longHair")>context.get("~shortHair")-.013f){
      keep.putIfAbsent("长发",hit("长发","SegFormer + Marqo","同一头部的发束延伸",hair,hair-shorter));
      if(map.faces==1)reject(frame,keep,"下颌以下发束连续","短发");
    }
    // An individual strand may be unambiguous in two views even when
    // different head styles compete in the whole-image embeddings.
    if(map.hairBelow&&map.lockSize>=12&&map.faces>=2&&map.count[2]>500
        &&hair>.11f&&hair>shorter-.015f&&context.get("~longHair")>=context.get("~shortHair")-.004f
        &&frame.path("track").asText().equals("frame"))
      frame.putObject("strand").put("x",map.lockX).put("y",map.lockY).put("size",map.lockSize)
          .put("cos",hair).put("margin",hair-shorter);
    float crop=context.get("~cut")-context.get("~fromHead");
    float upper=full.at("~cut")-full.at("~fromHead");
    boolean portrait=face>420&&legs+shoes<face/2&&map.count[5]<55&&crop>.010f&&upper>.014f;
    if(portrait||face>540&&map.tops()>2300&&legs+shoes<100&&crop>0&&upper>.014f)
      keep.putIfAbsent("近景",hit("近景","SegFormer + SigLIP + Marqo","面部或上半身占主体",full.at("~cut"),upper));
    boolean cropped=noLowerView(map,full,context);
    if(portrait||cropped){
      var dark=keep.get("黑丝");
      // Knees can enter a head-and-shoulders composition. Only retain an
      // existing two-encoder match with a visible leg and fabric evidence.
      if(cropped||dark==null||!croppedFabric(legs,map.count[6],context.get("~sockFine")-context.get("~sockOff"),
          (float)dark.path("combined").asDouble()))
        reject(frame,keep,"上半身近景，腿部材质不可辨","丝袜","连裤袜","黑丝","灰丝","白丝","肤色丝袜","网袜");
      reject(frame,keep,"上半身近景，未见完整下装或鞋型","短裙","百褶裙","热裤",
          "长靴","短靴","高跟鞋","运动鞋","瑜伽裤","牛仔裤","全身构图");
    }else{
      boolean draped=map.faces<=1&&map.count[5]+map.count[7]<160&&context.get("~throw")>.063f&&
          context.get("~throw")>context.get("~skirtPanel")-.013f&&full.at("~throw")>full.at("~skirtPanel")+.035f;
      if(draped){
        reject(frame,keep,"披盖织物或坐垫遮住腰胯，缺少独立裙片","短裙","百褶裙","连衣裙","旗袍","礼服");
        if(legs>shoes*3&&map.count[6]<120&&(shoes<36||context.get("boots")<.085f)){
          reject(frame,keep,"足部与背景相连，未能确认靴筒","长靴","短靴");
          var lower=detail.get("下装");
          if(legs>=120&&lower!=null&&!map.ambiguous&&!map.vivid&&map.faces==1
              &&!keep.containsKey("黑丝")&&!keep.containsKey("牛仔裤")&&!keep.containsKey("瑜伽裤")){
            for(var view:fields)if(view.place.equals("下装")){
              var cloth=drapedMaterial(lower,view);
              if(cloth==null)break;
              float contrast=view.at("~drapeHose")-view.at("~drapeNo");
              var alt=hit(cloth,"Marqo + SigLIP","下装",view.at("~drapeHose"),contrast)
                .put("seat",lower.get("~clothSit")-lower.get("~clothSitNo")).put("colour",view.at("~knit")-view.at("~knitAlt"));
              stronger(keep,alt);
            }
          }
        }
      }
      // On stage a boot may be half behind another performer. A strong
      // trouser mask and two boot comparisons still contradict a weak skirt.
      if(shoes>=100&&map.count[6]>=120&&map.count[5]<20&&context.get("~platform")>context.get("~overLeg")+.006f&&
          full.at("~platform")>full.at("~overLeg")+.006f&&context.get("~hotPants")>context.get("~skirtLine"))
        reject(frame,keep,"裤装与靴筒均有依据，未辨认到独立裙片","短裙","百褶裙");
      boolean tall=shoes>=160&&keep.containsKey("长靴")&&legs>=shoes/2&&map.count[5]<60;
      if(tall&&context.get("~platform")>=context.get("~overLeg")
          &&full.at("~platform")>full.at("~overLeg")+.006f){
        var dark=keep.get("黑丝");
        if(dark!=null&&!dark.path("scope").asText().startsWith("独立")&&!dark.has("layer"))
          reject(frame,keep,"长靴以上缺少独立袜面证据","黑丝","丝袜","连裤袜");
        if(context.get("~hotPants")>context.get("~skirtLine"))
          reject(frame,keep,"靴筒上方为独立裤腿轮廓，缺少裙摆","短裙","百褶裙","连衣裙");
      }
      boolean pants=map.count[6]>210&&legs<36&&map.count[5]<32&&map.faces<=1;
      if(pants&&shoes<36&&context.get("~lycra")>.095f&&context.get("~lycra")>context.get("~hosieryLook")+.005f
          &&context.get("~ballet")>.082f&&full.at("~lycra")>full.at("~hosieryLook"))
        reject(frame,keep,"连续练功裤轮廓和不透明运动面料占优，未见独立袜面","黑丝","连裤袜","丝袜");
      if(pants&&shoes<25&&context.get("~socksLeg")<context.get("~socksNegative")+.008f
          &&full.at("~socksLeg")<full.at("~socksNegative")){
        reject(frame,keep,"裤装连续覆盖，未见独立裙边或袜口","短裙","百褶裙","黑丝","丝袜","连裤袜");
      }
      // The segmenter groups a stocking and a trouser leg under the same
      // class. A separate garment above a boot needs both encoders on that
      // same leg. Do not infer it from the boot or the scene alone.
      var stocking=keep.get("黑丝");
      boolean separated=stocking!=null&&stocking.has("layer")&&stocking.path("shoeContrast").asDouble()>0
          &&map.faces==1&&!map.ambiguous&&keep.containsKey("长靴")&&"下装".equals(stocking.path("scope").asText());
      if(pants&&!separated&&!map.ambiguous&&map.count[7]<90){
        for(var lower:fields)if(lower.place.equals("下装")&&
            (continuousPants(full,lower)||opaqueSportswear(context,full,lower))){
          reject(frame,keep,"全身和下装均支持连续裤腿，紧身裤强于薄袜","黑丝","丝袜","连裤袜");
          if(map.count[5]+map.count[7]==0)
            reject(frame,keep,"裤腿连贯，未见裙身或独立裙摆","短裙","百褶裙","连衣裙");
        }
      }
      if(pants&&!separated&&map.count[7]<90&&context.get("~knit")<.060f&&map.shoes()>50)
        reject(frame,keep,"仅局部接近深色裤袜，全身与裤腿均不支持","黑丝","连裤袜");
    }
  }
  private void movementSetting(ObjectNode frame,Field full,Map<String,ObjectNode> keep){
    // Machines in a room establish a scene, not what the person is doing.
    float equipmentRoom=context.get("~strengthRoom"),fitness=context.get("fitness");
    if(fitness>.09f&&equipmentRoom>.06f&&equipmentRoom>context.get("~studioRoom")+.01f
        &&full.at("~strengthRoom")>full.at("~studioRoom")+.012f&&context.get("perform")<fitness)
      keep.putIfAbsent("健身房",hit("健身房","Marqo + SigLIP","健身器材背景",equipmentRoom,equipmentRoom-context.get("~studioRoom")));
    if(map!=null&&map.count[6]>=180&&map.count[12]+map.count[13]>250&&map.faces==1&&
        context.get("runwayWalk")>.09f&&context.get("runwayWalk")>context.get("inMotion")&&
        equipmentRoom<context.get("runwayWalk")-.015f&&map.count[5]+map.count[7]<40)
      reject(frame,keep,"服装展示画面，裤装与走台环境强于裙装或训练场地","旗袍","健身房","短裙","百褶裙","连衣裙");
    float yoga=context.get("~asanas");
    boolean ballet=context.get("~ballet")>.10f&&full.at("~ballet")>full.at("~asanas")+.02f;
    if(keep.containsKey("瑜伽")){
      boolean equipment=context.get("~racket")>yoga+.015f&&full.at("~racket")>.21f||
          context.get("~weights")>yoga+.01f&&full.at("~weights")>full.at("~asanas");
      boolean ensemble=context.get("~groupDance")>.105f&&context.get("perform")>context.get("fitness")+.01f
          &&full.at("~groupDance")>full.at("~groupExercise")+.01f;
      if(equipment||ballet||ensemble)reject(frame,keep,equipment?"球拍或举重器械提供了不同的运动语境":"舞蹈排练的依据更强，单次姿势不足","瑜伽");
      else if(map!=null&&map.faces<=1&&map.shoes()<20&&full.at("~plainLeg")>.21f
          &&full.at("~plainLeg")>full.at("~nylonLeg")+.025f&&context.get("~plainLeg")>context.get("~nylonLeg"))
        reject(frame,keep,"赤足运动与裸露腿部的依据更强，缺乏袜面","黑丝","连裤袜");
    }
    if(map!=null&&map.count[6]>180&&context.get("~lycra")>.094f&&context.get("~ballet")>.09f
        &&full.at("~cutCasual")>full.at("~cutSuit")+.02f&&full.at("西装")<.15f)
      reject(frame,keep,"练功服的版型依据更强，未确认西装翻领与衣身","西装");
    if(ballet&&map!=null&&map.faces<=1&&map.count[5]<35&&map.count[7]<35
        &&full.at("~tankHem")>full.at("~skirtHem")+.018f)
      reject(frame,keep,"较长上衣下摆，没有独立裙片","短裙","百褶裙");
  }
  void decide(ObjectNode frame,List<Field> views,boolean combined){
    var keep=new LinkedHashMap<String,ObjectNode>();
    if(combined){
      float stage=Math.max(context.get("perform"),context.get("stageWear"));
      float bag=context.get("bag");
      for(var h:general){
        var vote=hit(h.tag(),"SigLIP","全图",h.similarity(),h.margin());
        if((h.tag().equals("瑜伽")||h.tag().equals("健身房"))&&stage>.095f&&
            stage>context.get("fitness")+.01f&&stage>h.similarity()){
          frame.withArray("decisions").add(vote.put("why","表演或舞台造型更明显，姿势不能单独确认健身场景").put("other",stage));
        }else if((h.tag().equals("运动鞋")||h.tag().equals("高跟鞋"))&&bag>.090f&&
            bag>h.similarity()-.005f&&bag>context.get("textile")+.01f){
          frame.withArray("decisions").add(vote.put("why","袋口轮廓可能与鞋混淆，等待服饰特征复核").put("other",bag));
        }else keep.put(h.tag(),vote);
      }
      scene(frame,views,keep);
      if(keep.containsKey("对镜拍")){
        float camera=context.get("~mirrorSnap")-context.get("~notMirror");
        float phone=context.get("~handset")-context.get("~handsFree");
        if(views.isEmpty()||!supportsReflection(camera,views.get(0).at("~mirrorSnap")-views.get(0).at("~notMirror"),
            phone,views.get(0).at("~handset")-views.get(0).at("~handsFree")))
          reject(frame,keep,"正面构图不足以确认镜面及手机反射","对镜拍");
      }
      float pet=Math.max(context.get("~cat"),context.get("~dog"));
      if(context.get("activeCat")>.09f&&context.get("~cat")>context.get("~wild"))
        pet=Math.max(pet,context.get("activeCat"));
      if(pet>=.085f&&pet>context.get("~wild")+.012f)
        keep.put("宠物",hit("宠物","SigLIP","全图",pet,pet-context.get("~wild")));
      float meal=context.get("meal"), eating=context.get("eating"),table=context.get("table");
      float serving=Math.max(context.get("dish"),context.get("outdoors"));
      float empty=context.get("empty");
      if(meal>.092f&&meal>table+.015f)
        keep.put("美食",hit("美食","SigLIP","全图",meal,meal-table));
      else if(eating>.082f&&eating>context.get("kitchen")+.012f&&meal>.066f)
        keep.put("美食",hit("美食","SigLIP","用餐场景",eating,eating-context.get("kitchen")));
      else if(serving>.078f&&serving>empty+.008f&&context.get("dining")>.06f){
        float other=Math.max(context.get("technology"),bag-.008f);
        var vote=hit("美食","SigLIP","餐食与餐具",serving,serving-empty);
        if(other>serving)frame.withArray("decisions").add(vote.put("why","器材或包袋比餐盘更明显，未确认餐食").put("other",other));
        else if(stage>.09f&&stage>serving&&stage>meal)
          frame.withArray("decisions").add(vote.put("why","表演造型比餐具更明确，缺少独立用餐依据").put("other",stage));
        else keep.put("美食",vote);
      }
      // A cup on its own does not establish a meal. An independent plate
      // region below can still provide evidence on a mixed frame.
      if(keep.containsKey("美食")&&!views.isEmpty()&&context.get("dish")<.084f){
        var field=views.get(0);
        float drink=context.get("~cup")-context.get("~mealPlus");
        if(drink>.018f&&field.at("~cup")>field.at("~mealPlus")+.020f)
          frame.withArray("decisions").add(keep.remove("美食").put("why","只看见饮品，缺少明确餐食").put("drinkDelta",drink));
      }
      // Tableware in a crowd is weak evidence. A separately observed plate
      // is still allowed, even when a performance dominates the frame.
      boolean performance=context.get("onStage")>.081f&&context.get("onStage")>context.get("stageControl")+.009f
          &&context.get("scenePeople")>context.get("sceneFood")+.015f;
      if(keep.containsKey("美食")&&"餐食与餐具".equals(keep.get("美食").path("scope").asText())
          &&(performance||frame.path("ms").asLong(-1)>=0&&!mealSupport(context.get("sceneFood"),context.get("scenePeople"),meal,table)))
        reject(frame,keep,"餐具形状未得到独立餐食证据支持","美食");
      var servingHit=keep.get("美食");
      if(servingHit!=null&&frame.path("ms").asLong(-1)>=0&&"用餐场景".equals(servingHit.path("scope").asText())){
        // The general encoder calls a crowd holding props diners. Test for
        // an actual meal and leave the independent plate path available.
        if(performance||context.get("stageWear")>.085f&&context.get("perform")>meal+.012f
            &&context.get("scenePeople")>context.get("sceneFood")+.01f)
          reject(frame,keep,"舞台人群与餐具相似，缺少独立餐食依据","美食");
        else if(context.get("perform")>.06f&&context.get("dish")<.097f&&meal<.095f)
          servingHit.put("diningOnly",true);
      }
      // Selecting a region for a meal check is not itself evidence of food.
      if(plate!=null&&(!keep.containsKey("美食")||keep.get("美食").has("diningOnly"))){
        float food=plate.get("meal"), emptyPlate=Math.max(plate.get("table"),plate.get("empty"));
        boolean diners=map.faces>1&&plate.get("dining")>.083f&&plate.get("dining")>plate.get("wait")+.010f&&
            plate.get("eating")>.070f&&food>plate.get("table")+.009f&&plate.get("dish")>.050f;
        boolean servingOnSide=sidePlate&&food>.080f&&plate.get("dish")>.083f&&
            plate.get("eating")>.07f&&plate.get("eating")>plate.get("kitchen")+.012f&&
            (food>plate.get("empty")+.005f||plate.get("dish")>plate.get("empty")+.006f&&
             plate.get("dining")>plate.get("wait")+.006f&&plate.get("eating")>plate.get("table"));
        boolean clearServing=!performance||plate.get("sceneFood")>.073f&&plate.get("sceneFood")>plate.get("scenePeople")+.009f;
        boolean crowd=context.get("~groupDance")>context.get("~groupExercise")+.015f;
        if(clearServing&&(servingOnSide||diners||food>.077f&&food>emptyPlate+.006f&&plate.get("dish")>.072f&&plate.get("eating")>.060f)){
          float tableMargin=food-emptyPlate;
          var local=hit("美食","SigLIP","餐桌局部",food,tableMargin);
          // A bright prop carried by a performer can look like a plate.
          // Verify it only against a measured routine in the same shot.
          if(crowd&&food<.10f&&tableMargin<.012f&&frame.path("ms").asLong(-1)>=0)
            local.put("diningOnly",true);
          keep.put("美食",local);
        }
        else frame.withArray("decisions").add(hit("美食","SigLIP","餐桌局部",food,food-emptyPlate).put("why","餐具或餐桌不足以证明有食物"));
      }
    }
    if(!views.isEmpty()){
      if(!combined){
        var all=views.get(0);
        for(var id:List.of("美食","宠物","汽车","足球","海边","夜景","咖啡厅","舞台","数码","动漫","健身房","台球"))
          if(all.at(id)>.18f&&all.at(id)>all.at("_")+.015f)
            keep.put(id,hit(id,"Marqo",all.place(),all.at(id),all.at(id)-all.at("_")));
      }
      for(String tag:KEYS.keySet()){
        var rule=KEYS.get(tag);
        // Independent evidence. A crop with equally strong negative evidence
        // must not evict an already confirmed whole frame.
        Field best=views.get(0);
        for(var view:views){
          if(!view.place().equals(rule.part)&&!view.place().contains("穿搭"))continue;
          if(rule.support(view,tag)>rule.support(best,tag))best=view;
        }
        float score=best.at(tag),margin=score-best.max(rule.alternatives);
        boolean enough=rule.support(best,tag)>=0;
        if(enough&&combined&&map!=null)enough=switch(rule.part){
          case "下装" -> map.bottoms()+map.shoes()+map.count[7]>85;
          case "上装" -> map.tops()>100;
          default -> map.count[11]+map.count[2]>80;
        };
        if(enough)keep.put(tag,hit(tag,"Marqo",best.place(),score,margin));
        else if(score>=rule.min-.012f&&!keep.containsKey(tag))
          frame.withArray("decisions").add(hit(tag,"Marqo",best.place(),score,margin).put("why","与相近物品难区分"));
      }
      // Denim with cut-outs can look like dark stockings. Require a matching
      // trouser region and independent material evidence, not a dark leg mask.
      boolean trousers=false;
      if(combined && map!=null && !map.ambiguous)for(var view:views){
        float rip=context.get("distressed"),denim=view.max("@denim","牛仔裤");
        if(view.place().equals("下装")&&map.count[6]>140&&context.get("animal")<context.get("textile")&&rip>.082f&&context.get("pants")>.095f
            &&context.get("denim")>.080f&&denim>.134f&&denim>view.at("短裙")-.035f
            &&context.get("black")<context.get("pants")+.010f){
          trousers=true;
          keep.put("牛仔裤",hit("牛仔裤","Marqo + SigLIP","下装",denim,denim-view.at("短裙")).put("ripped",rip));
          frame.withArray("decisions").add(hit("黑丝","Marqo + SigLIP","下装",view.at("黑丝"),view.at("黑丝")-denim)
              .put("why","裤装和破洞牛仔布特征同时出现"));
        }
        if(!view.place().equals("上装"))continue;
        float printed=view.at("@button"),fitted=view.at("@top");
        if(printed>.217f&&printed>view.at("衬衫")-.01f&&printed>fitted+.016f&&view.at("衬衫")>.174f&&
            context.get("formal")>context.get("shirt"))
          keep.put("衬衫",hit("衬衫","Marqo + SigLIP","上装",printed,printed-fitted));
        if(fitted>.212f&&fitted>printed+.04f&&context.get("shirt")>.103f&&context.get("shirt")>context.get("formal")+.01f)
          keep.put("紧身上衣",hit("紧身上衣","Marqo + SigLIP","上装",fitted,fitted-printed));
      }
      if(combined){
        var full=views.get(0);
        // A traditional performance and a ball gown can both be ornate.
        // Require specific dress evidence before naming a costume's style.
        float costume=full.at("@costume");
        if(context.get("stageWear")>.080f||context.get("dance")>.092f){
          for(String style:List.of("汉服","旗袍","礼服","运动装")){
            var plain=keep.get(style);
            boolean specific=style.equals("汉服")||style.equals("旗袍");
            boolean uncertain=costume>full.at(style)+.012f||
                specific&&full.at(style)<.175f&&context.get("china")<=context.get("stageWear")+.012f;
            if(style.equals("运动装")&&context.get("~slip")>.10f&&full.at("~slip")>.23f)continue;
            if(plain!=null&&uncertain){
              keep.remove(style);
              frame.withArray("decisions").add(plain.put("why","演出造型或长裙更明显，具体款式证据不足")
                  .put("other",costume));
            }
          }
        }
      }
      if(combined&&map!=null){
        cut(frame,views.get(0),keep);
        if(trousers)reject(frame,keep,"同一区域有牛仔裤依据","百褶裙","短裙","瑜伽裤");
        outline(frame,views.get(0),keep);
        // A close-up of hands or an object can give the general encoder a
        // confident shoe/skirt hit. Preserve local and cross-encoder matches.
        var full=views.get(0);
        float hands=full.at("~handTask"),garments=full.at("~clothFrame");
        if(hands>.19f&&hands>garments+.03f)for(var name:List.of("短裙","高跟鞋","运动鞋")){
          var item=keep.get(name);
          if(item==null||!"SigLIP".equals(item.path("model").asText()))continue;
          item.put("apparel",garments).put("handTask",hands);
          reject(frame,keep,"手部操作特征占优，缺少独立服饰依据",name);
        }
        boots(frame,full,keep);
        footwear(views,keep);
      }
      boolean leggings=combined&&map!=null&&!map.ambiguous&&map.faces<=1&&keep.containsKey("瑜伽裤")
          &&map.count[6]>140&&map.count[6]>.85f*map.bottoms()&&map.count[5]<55;
      if(leggings){
        reject(frame,keep,"同一下装区域为合身运动裤，裙身不可见","短裙","百褶裙");
        frame.withArray("decisions").add(hit("黑丝","Marqo + SigLIP","下装",views.get(0).at("黑丝"),views.get(0).at("黑丝")-views.get(0).at("瑜伽裤"))
            .put("why","同一下装有明确的运动裤证据，深色或反光不能证明袜面").put("corrected",true));
      }
      if(!trousers&&!leggings)fabric(frame,views,combined,keep);
      if(combined && map!=null&&!map.ambiguous&&map.count[6]>100)frame.put("denimCue",context.get("distressed"));
    }
    if(combined){
      if(map==null)reject(frame,keep,"未获得可靠局部，暂不确认鞋裤","牛仔裤","长靴","短靴","瑜伽裤");
      if(map==null||map.shoes()<36)reject(frame,keep,"鞋部可见范围不足","高跟鞋","运动鞋");
      else if(map.faces<=1&&(keep.containsKey("长靴")||keep.containsKey("短靴")))
        reject(frame,keep,"同一画面有更明确的靴筒依据","运动鞋");
      if(!views.isEmpty()){
        movementSetting(frame,views.get(0),keep);
        if(map!=null)visibleParts(frame,views.get(0),keep);
      }
      if(keep.containsKey("台球")&&context.get("otherRoom")>context.get("poolGame")+.015f)
        reject(frame,keep,"普通室内器材的依据更强，缺少球台和球杆","台球");
      var pose=keep.get("瑜伽");
      if(pose!=null&&frame.path("ms").asLong(-1)>=0&&context.get("perform")>context.get("activity")+.012f)
        pose.put("poseOnly",true);
      competition(frame,keep);
    }
    boolean both=keep.containsKey("无框眼镜")&&keep.containsKey("黑框眼镜");
    if((both&&keep.get("无框眼镜").path("scope").equals(keep.get("黑框眼镜").path("scope")))||
        (!both&&keep.containsKey("无框眼镜")&&"全图".equals(keep.get("无框眼镜").path("scope").asText())
            &&context.get("~darkRim")>context.get("~noRim")+.005f&&!views.isEmpty()
            &&views.get(0).at("~darkRim")>views.get(0).at("~noRim")+.02f)){
      // The two subtype prompts can both win against a generic background.
      // Split face masks are not separate observations. Keep the subtype
      // only when both encoders resolve the same whole-frame conflict.
      var rimless=keep.remove("无框眼镜");
      var black=keep.remove("黑框眼镜");
      var source=!both||rimless.path("margin").asDouble()>black.path("margin").asDouble()?rimless:black;
      keep.putIfAbsent("眼镜",source.deepCopy().put("tag","眼镜"));
      float rim=context.get("~darkRim")-context.get("~noRim");
      float style=views.isEmpty()?0:views.get(0).at("~darkRim")-views.get(0).at("~noRim");
      if(both&&rim>.01f&&style>.02f)keep.put("黑框眼镜",black);
      else if(rim<-.01f&&style<-.02f)keep.put("无框眼镜",rimless);
      for(var item:new ObjectNode[]{rimless,black})if(item!=null&&!keep.containsKey(item.path("tag").asText()))
        frame.withArray("decisions").add(item.put("why","同一视图的镜框类型冲突，未取得一致依据").put("rimDelta",rim).put("styleDelta",style));
    }
    // Keep independent observations until after per-label choices and thresholds.
    keep.values().forEach(frame.withArray("matches")::add);
  }
  /** Conflicting, weak single-frame votes between two matching views
   * of the same jeans stay in the audit trail. A positive sleeve or fabric
   * finding in another shot or from another person is never propagated. */
  static void resolveNeighbors(com.fasterxml.jackson.databind.JsonNode frames){
    for(int i=1;i<frames.size();i++){
      var f=(ObjectNode)frames.get(i);
      var prev=frames.get(i-1);
      if(!f.has("strand")||!prev.has("strand")||f.path("continuity").asDouble()<.90
          ||!f.path("track").asText().equals("frame")||!f.path("track").equals(prev.get("track"))
          ||!f.path("item").equals(prev.get("item"))||!f.path("motion").has("shot")
          ||!f.at("/motion/shot").equals(prev.at("/motion/shot")))continue;
      var a=prev.get("strand");var b=f.get("strand");
      long dt=f.path("ms").asLong()-prev.path("ms").asLong();
      int size=b.path("size").asInt();
      if(dt<200||dt>2200||Math.abs(a.path("size").asInt()-size)>size/3||
          Math.abs(a.path("x").asInt()-b.path("x").asInt())+Math.abs(a.path("y").asInt()-b.path("y").asInt())>size/2)continue;
      boolean decided=false;
      for(var h:f.path("matches"))if(h.path("tag").asText().equals("长发"))decided=true;
      if(!decided)f.withArray("matches").add(hit("长发","SegFormer + Marqo","同镜头两次可见发束延伸",
          (float)b.path("cos").asDouble(),(float)b.path("margin").asDouble()).put("supportMs",prev.path("ms").asLong()));
    }
    for(int i=1;i<frames.size()-1;i++){
      var before=frames.get(i-1);
      var f=(ObjectNode)frames.get(i);
      var after=frames.get(i+1);
      if(!f.path("track").asText().equals("frame")||f.path("denimCue").asDouble()<.058||
          f.path("continuity").asDouble()<.94||after.path("continuity").asDouble()<.94||
          !sameTrousers(before,f)||!sameTrousers(after,f))continue;
      var hits=f.withArray("matches");
      for(int j=hits.size()-1;j>=0;j--){
        var hit=(ObjectNode)hits.get(j);
        if((hit.path("tag").asText().equals("丝袜")&&hit.path("cos").asDouble()<.21)||
            (hit.path("tag").asText().equals("短裙")&&hit.path("cos").asDouble()<.225)){
          hits.remove(j);f.withArray("decisions").add(hit.put("why","与同一连续镜头前后清晰的裤装依据冲突"));
        }
      }
    }
  }
  private static boolean sameTrousers(com.fasterxml.jackson.databind.JsonNode a,com.fasterxml.jackson.databind.JsonNode b){
    if(!a.path("motion").path("shot").equals(b.path("motion").path("shot"))||!a.path("item").equals(b.path("item"))||!a.path("track").equals(b.get("track"))||
        Math.abs(a.path("ms").asLong()-b.path("ms").asLong())>2200)return false;
    for(var h:a.path("matches"))if(h.has("ripped"))return true;
    return false;
  }
  private static ObjectNode hit(String tag,String model,String scope,float cos,float margin){
    return json.createObjectNode().put("tag",tag).put("model",model).put("scope",scope).put("cos",cos).put("margin",margin);
  }
  // The same paired text directions are projected in each tower's own space.
  // Compare materials with similar silhouettes. A dark mask is not a vote.
  private record Contrast(float fiber,float delta,float tone,float pants,float boot,float bare,float capri,float high){
    static Contrast of(Map<String,Float> s){
      float fiber=.55f*s.get("~sheer")+.15f*(s.get("~dark")+s.get("~feet")+s.get("~full"));
      float pants=fiber-Math.max(s.get("~yoga"),s.get("~blackPants"));
      float boot=fiber-Math.max(s.get("~tall"),s.get("~boots"));
      float bare=fiber-Math.max(s.get("~bare"),s.get("~shadow"));
      float tone=.6f*s.get("~sheer")+.2f*(s.get("~full")+s.get("~dark"))-.5f*(s.get("~white")+s.get("~pale"));
      float max=-1,mean=0;
      for(String k:List.of("~bare","~full","~short","~heel","~sneak","~yoga")){
        float f=s.get(k);max=Math.max(max,f);mean+=f/6;
      }
      float high=.6f*s.get("~tall")+.4f*s.get("~toe")-.4f*max-.6f*mean;
      return new Contrast(fiber,(pants+boot+bare)/3,tone,pants,boot,bare,fiber-s.get("~calf"),high);
    }
    boolean dark(Contrast textile,float min){
      return fiber>.073f&&textile.fiber>.07f&&tone>0&&boot>-.007f&&pants>-.002f&&bare>-.012f&&
          capri>0&&textile.capri>0&&delta>=.003f&&textile.delta>-.038f&&delta+.2f*textile.delta>=min;
    }
  }
  static boolean longShaft(float product,float detail,float tall,float leg,float fabric){
    return product>.020f&&detail>.005f&&tall>.085f&&leg>.008f&&fabric>.005f;
  }
  // Narrow, upright shoe components can belong to a second performer.
  // Demand height in both encoders. A cropped component needs stronger
  // support than a complete shaft and cannot win on coverage alone.
  static boolean stageShaft(ClothesMap.Foot foot,Field view,Map<String,Float> context){
    float tall=context.get("~stageBoot"),height=foot.height(),span=foot.coverage(),aspect=foot.aspect();
    float length=context.get("~tall")-context.get("~short");
    if(tall<.06f||tall-context.get("~stageShoe")<.005f||length<=0||view.at("长靴")-view.at("短靴")<.012f)
      return false;
    if(span>=.40f)return height>.11f&&aspect>1.18f&&view.at("~highshaft")>view.at("~lowshaft")+.004f
        &&view.at("~tall")>view.at("~short")+.012f;
    return height>.20f&&aspect>1.9f&&length>.005f&&view.at("~tall")>view.at("~short");
  }
  static boolean noLowerView(ClothesMap shape,Field full,Map<String,Float> context){
    return shape.tops()>2300&&shape.shoes()==0&&shape.count[5]+shape.count[6]<40
        &&full.at("~topCrop")>full.at("~legCrop")+.02f&&context.get("~topCrop")>context.get("~legCrop")+.02f;
  }
  static boolean separateLegs(ClothesMap shape,Map<String,Float> region){
    float legs=region.get("~hotPants")-region.get("~skirtLine");
    return shape.faces<=1&&!shape.ambiguous&&shape.count[6]>=180&&shape.count[12]+shape.count[13]>=250
        &&shape.count[5]+shape.count[7]<40&&(legs>.012f||legs>0&&shape.count[6]>450);
  }
  static boolean separateHems(ClothesMap shape,Map<String,Float> region,Field part){
    return separateLegs(shape,region)&&region.get("~hotPants")>region.get("~skirtLine")+.012f
        &&region.get("waistBand")>region.get("flaredHem")+.01f
        &&part.at("~hotPants")>part.at("~skirtLine")+.012f;
  }
  static boolean shortLegs(ClothesMap shape,Map<String,Float> context){
    float denim=context.get("~frayedShorts");
    return shape.count[5]<Math.max(40,shape.count[6]/8)&&shape.count[6]>=120&&shape.count[12]+shape.count[13]>=140
        &&(shape.faces<=1||shape.count[6]>500&&denim>context.get("~otherBottom")+.028f)
        &&denim>.095f&&denim>context.get("~otherBottom")+.017f&&context.get("~hotPants")>context.get("~skirtLine")+.015f;
  }
  private void bootDetail(Map<String,ObjectNode> keep){
    if(map.faces>1||map.ambiguous||map.shoes()+map.count[6]<120||keep.containsKey("长靴")||keep.containsKey("短靴"))return;
    var local=detail.get("下装");
    if(local==null)return;
    float stage=local.get("~stageBoot"),height=stage-local.get("~stageShoe");
    if(stage<=.08f||height<=.003f)return;
    for(var f:fields)if(f.place.equals("下装")){
      float fabric=f.at("~shaftBoot")-f.at("~opaqueShoe");
      boolean distinct=f.at("~stageBoot")>.20f&&f.at("~stageBoot")>f.at("~stageShoe")+.02f&&f.at("长靴")>f.at("短靴")+.012f;
      boolean covered=map.shoes()<36&&height>.012f&&fabric>.004f&&local.get("~tall")>local.get("~short")+.006f
          &&context.get("~shaftBoot")>context.get("~opaqueShoe")+.005f&&context.get("~stageBoot")>context.get("~stageShoe")+.012f;
      if(distinct||covered)keep.put("长靴",hit("长靴","Marqo + SigLIP","下装 · 靴筒与裤腿对照",stage,height)
          .put("garmentDelta",distinct?f.at("~stageBoot")-f.at("~stageShoe"):fabric));
      return;
    }
  }
  private void boots(ObjectNode frame,Field view,Map<String,ObjectNode> keep){
    float boots=context.get("boots");
    var oldTall=keep.remove("长靴");
    var oldShort=keep.remove("短靴");
    // An occluded toe (or an isolated product) can leave no shoe mask.
    // Require both towers to distinguish long shafts from shorter footwear
    // AND from tights worn with shoes. A dark region alone cannot vote.
    float tallCue=context.get("~shaftBoot");
    float leg=tallCue-context.get("~opaqueShoe"),fashion=view.at("~shaftBoot")-view.at("~opaqueShoe");
    if(map.faces<=1&&!map.ambiguous&&longShaft(context.get("~footProduct")-context.get("~shortProduct"),
        view.at("~footProduct")-view.at("~shortProduct"),tallCue,leg,fashion))
      keep.put("长靴",hit("长靴","Marqo + SigLIP","长靴与低帮鞋、裤腿对照",tallCue,Math.min(leg,fashion)));
    else if(foot!=null&&map.shoes()>=150&&stageShaft(foot,view,context)){
      float tall=context.get("~stageBoot");
      keep.put("长靴",hit("长靴","Marqo + SigLIP","足部 · 直立靴筒",tall,tall-context.get("~stageShoe"))
          .put("extent",foot.coverage()).put("height",foot.height()));
    }
    else if(foot!=null&&boots>.060f){
      float h=foot.height(),span=foot.coverage(),aspect=foot.aspect();
      float high=Contrast.of(context).high,material=Contrast.of(view.scores).high;
      float ankle=context.get("~short"),length=context.get("~tall")-ankle;
      boolean shaft=h>=.20f&&span>=.40f||h>.15f&&aspect>2.3f;
      boolean tall=boots>.066f&&(shaft&&(length>=-.006f&&high+.3f*material>.003f
          ||(h>.30f||aspect>1.8f)&&high>-.010f&&material>-.030f&&(length>=-.008f||h>.40f))
          ||length>.005f&&high>.016f&&material>.016f&&boots>.085f);
      float shape=context.get("~highshaft")-context.get("~lowshaft");
      float fit=view.at("~highshaft")-view.at("~lowshaft");
      float alternative=Math.max(context.get("~heel"),context.get("~sneak"));
      boolean upright=span>.38f&&(aspect>1.65f||h>.18f&&aspect>1.1f);
      boolean corroborated=map.shoes()>100&&(
          span>.38f&&shape>.004f&&fit>0&&(aspect>1.25f||fit>.025f)
          ||map.faces>1&&span>.30f&&aspect>1.2f&&h>.10f&&shape>.01f&&fit>.01f&&length>0
          ||upright&&context.get("~tall")>alternative+.002f&&length>.004f&&fit>-.019f
          ||h>.10f&&length>.013f&&fit>-.012f&&shape>-.009f&&(aspect>1.6f||h>.2f));
      tall|=corroborated;
      if(tall&&!shaft&&map.faces==1&&map.count[5]>100&&leg<-.008f&&fashion<-.006f){
        frame.withArray("decisions").add(hit("长靴","Marqo + SigLIP","全图 · 鞋筒",boots,length)
            .put("why","低帮鞋和袜裤的轮廓更清晰，未见独立高靴筒"));
        tall=false;
      }
      boolean ankleBoot=h>=.115f&&length<.007f&&(span<=.41f||length<-.006f)&&boots>.081f
          &&ankle>context.get("~sneak")+.006f&&ankle>context.get("~heel")-.006f
          &&view.at("~short")>view.at("~sneak")-.005f&&view.at("~short")>view.at("~tall")-.018f;
      if(tall||ankleBoot){
        String tag=tall?"长靴":"短靴";
        keep.put(tag,hit(tag,"Marqo + SigLIP","全图 · 鞋筒",boots,tall?length:-length)
            .put("extent",span).put("other",material));
      }
    }
    bootDetail(keep);
    for(var old:new ObjectNode[]{oldTall,oldShort})if(old!=null&&!keep.containsKey(old.path("tag").asText()))
      frame.withArray("decisions").add(old.put("why","鞋筒不清晰或长短依据冲突").put("corrected",map.shoes()<36));
  }

  private void footwear(List<Field> views,Map<String,ObjectNode> keep){
    if(map.shoes()<36||keep.containsKey("长靴")||keep.containsKey("短靴")||
       foot!=null&&foot.height()>=.22f)return;
    for(var v:views){
      var local=v.box==null?context:detail.get(v.place);
      if(local==null)continue;
      float pump=local.get("~highPump")-local.get("~lowPump");
      if(v.place.equals("下装")&&pump>.020f&&local.get("~highPump")>.099f&&
          local.get("~heels")>local.get("~trainers")+.020f&&context.get("~highPump")>context.get("~lowPump")+.004f&&
          v.at("~heels")>v.at("运动鞋")+.010f)
        keep.putIfAbsent("高跟鞋",hit("高跟鞋","Marqo + SigLIP","下装 · 鞋跟",local.get("~highPump"),pump));
      for(String key:List.of("~heels","~trainers")){
        String other=key.equals("~heels")?"~trainers":"~heels";
        float styles=v.at(key)-v.max("~flat",other);
        float shape=local.get(key)-Math.max(local.get("~flat"),local.get(other));
        if(styles>.004f&&shape>.010f&&shape+.3f*styles>.020f&&local.get(key)>local.get("~boots")){
          String tag=key.equals("~heels")?"高跟鞋":"运动鞋";
          keep.putIfAbsent(tag,hit(tag,"Marqo + SigLIP",v.place,v.at(key),styles).put("contextDelta",shape));
        }
      }
    }
  }
  // Test the paired alternatives on the same patch: stockings inside boots
  // against boots over trousers and bare legs. A boot alone cannot pass.
  private static boolean layered(Map<String,Float> general,Field crop,Contrast sig,Contrast texture){
    return sig.tone>.008f&&sig.pants>0&&texture.tone>0&&texture.fiber>.12f&&texture.capri>0&&
        general.get("~hosiery")>Math.max(general.get("~trousers"),general.get("~noSocks"))&&
        general.get("~pose")>general.get("~noPose")+.006f&&general.get("~layer")>general.get("~plain")+.003f&&
        crop.at("~pose")>crop.at("~noPose");
  }

  // The lower crop may omit the feet entirely in seated portraits. Require
  // two independent comparisons with seated pants and bare legs on that crop.
  private static boolean seated(Map<String,Float> general,Field fabric,Contrast sig,Contrast texture){
    float sit=general.get("~sofa");
    return sit>.080f&&sit>Math.max(general.get("~sitPants"),general.get("~sitLeg"))+.005f&&
        fabric.at("~sofa")>fabric.max("~sitPants","~sitLeg")-.012f&&
        sig.pants>.006f&&sig.bare>0&&sig.boot>-.006f&&sig.delta>.009f&&sig.tone>.008f&&
        texture.tone>0&&texture.fiber>.11f&&texture.capri>0&&texture.delta>-.025f;
  }
  // A bent knee can look like the hem of cropped trousers. An override
  // requires the seated comparison against pants to agree in both encoders.
  private static boolean folded(Map<String,Float> s,Field f,Contrast sig,Contrast texture,boolean cutOff){
    float sheer=s.get("~sheer");
    if(sig.tone<=.007f||sig.delta<=.003f||texture.delta<=-.036f||sheer<s.get("~bare")-.004f||
        sheer<s.get("~shadow")-.006f||s.get("nylon")<=.089f)return false;
    float sit=s.get("~bend")-s.get("~bendAlt"),fabric=f.at("~bend")-f.at("~bendAlt");
    if(sit>.025f&&fabric>.014f&&s.get("nylon")>.09f&&sheer>s.get("~yoga")+.012f)return true;
    return !cutOff&&sit>.012f&&fabric>-.015f&&s.get("~bend")>.068f&&
        sheer>s.get("~trousers")+.015f&&
        s.get("~elastic")>s.get("~legs")+.015f&&f.at("~elastic")>f.at("~legs")+.008f&&
        s.get("black")>s.get("leggings")+.012f;
  }
  // A glossy leg patch alone also fits a boot. Require a consistent
  // whole/outfit and local contrast before overriding a fine-fabric hit.
  static boolean coated(Map<String,Float> local,Field part,Map<String,Float> context,Field full){
    return local.get("~glossPants")>local.get("~softHose")+.010f&&part.at("~glossPants")>part.at("~softHose")+.018f
        &&context.get("~glossPants")>context.get("~softHose")+.007f&&full.at("~glossPants")>full.at("~softHose")+.016f;
  }
  static boolean knittedFootwear(ClothesMap map, Map<String,Float> scene, Field full,float shade) {
    return map.faces==0&&map.shoes()>=100&&shade<0
        &&scene.get("~legCrop")>scene.get("~topCrop")+.012f
        &&scene.get("~woolSock")>.085f&&scene.get("~woolSock")>scene.get("~fineBlack")-.012f
        &&full.at("~woolSock")>full.at("~fineBlack")-.05f;
  }
  private void fabric(ObjectNode frame,List<Field> views,boolean combined,Map<String,ObjectNode> keep){
    var full=Contrast.of(context);
    var garment=Contrast.of(views.get(0).scores);
    float support=full.delta+.2f*garment.delta;
    boolean cutOff=combined&&views.stream().anyMatch(v->v.place.equals("下装")&&
        v.at("~calf")>v.max("~sheer","~feet","~dark")-.004f&&v.at("~calf")>.16f);
    boolean pantOnly=map!=null&&map.count[6]>100&&
        map.count[5]+map.count[7]+map.count[12]+map.count[13]+map.shoes()<65;
    var fullView=views.get(0);
    boolean stockingMaterial=combined&&map!=null&&!map.ambiguous&&map.faces==1&&map.count[6]>100&&
        map.count[5]+map.count[7]>90&&!cutOff&&sheerFabric(context,fullView);
    boolean wool=combined&&map!=null&&knittedFootwear(map,context,fullView,garment.tone);
    boolean lights=combined&&map!=null&&map.faces==1&&!map.ambiguous&&map.warmReflection&&
        map.shoes()<36&&context.get("~costumeBody")>.09f&&fullView.at("~costumeBody")>.24f&&
        fullView.at("~costumeBody")>fullView.at("~pleatedMini")+.05f;
    if(lights&&map.count[5]+map.count[7]<40)
      reject(frame,keep,"紧身演出服轮廓，未见独立裙边","短裙","连衣裙","百褶裙");
    if(wool)reject(frame,keep,"针织袜与低帮鞋特写，画面未提供相应轮廓依据",
        "网袜","过膝袜","西装","长靴","百褶裙","短裙");
    boolean separate=combined&&map!=null&&map.faces==2&&!map.ambiguous&&!map.lowerOnly;
    float bare=context.get("~sockOff")-context.get("~sockFine");
    boolean uncovered=combined&&bare>.014f&&fullView.at("~sockOff")>fullView.at("~sockFine")+.04f;
    boolean covered=combined&&map!=null&&map.bottoms()<64&&map.count[7]>300&&bare>.014f&&
        fullView.at("~drape")>fullView.at("~drapeShort");
    boolean localDisagrees=false;
    for(var view:views){
      if(view.place.equals("上装")||separate&&view.box==null)continue;
      var actor=map==null?null:map.isolated(view.place);
      int shoes=actor!=null?actor.shoes():map==null?0:map.shoes();
      boolean crop=view.box!=null;
      var texture=crop?Contrast.of(view.scores):garment;
      var local=detail.get(view.place);
      boolean same=local!=null;
      var sig=same?Contrast.of(local):full;
      float delta=texture.delta,margin=sig.delta+.2f*delta;
      // A dark coat can dominate both whole-frame votes. Challenge only
      // the colour of that vote, never the other subject's clothing.
      if(combined&&same&&"下装".equals(view.place)&&map!=null&&!map.ambiguous&&map.faces<=1&&
          sig.bare<-.012f&&sig.tone<.008f&&sig.delta<0&&texture.delta<0)localDisagrees=true;
      boolean outfit=actor!=null||view.place.contains("穿搭")||crop&&sideLower;
      // In a mixed scene the evidence in a complete, isolated outfit must agree
      // across both encoders. The table in the other half is not a negative vote.
      boolean dark=combined?!cutOff&&(!pantOnly||delta>0||support>.012f)&&
          (crop&&!outfit?same&&support>-.009f&&sig.dark(texture,.008f):sig.dark(texture,.004f))
          :delta>0&&texture.tone>.010f&&texture.fiber>.130f&&texture.capri>0;
      // Secondary evidence from a boot + hosiery outfit may be weak on the
      // footwear crop. Accept a paired material decision only on the same view.
      boolean bootMaterial=shoes>36&&(actor!=null?local:context).get("boots")>.072f&&
          sig.high+.35f*texture.high>.005f&&texture.high>-.029f;
      if(combined&&!cutOff&&same&&actor==null&&bootMaterial&&support>0&&sig.pants>.006f&&sig.delta>.005f&&
          texture.delta>-.020f&&sig.tone>.008f&&full.tone>.004f&&sig.boot>-.008f&&
          context.get("black")>.096f&&texture.fiber>.120f&&texture.capri>0)dark=true;
      if(!dark&&combined&&same&&!cutOff&&seated(local,view,sig,texture))dark=true;
      // A small subject can be overwhelmed by scenery in the full image.
      // Require two material comparisons *on that same crop* plus a
      // consistent colour and a garment decision above the trouser rival.
      boolean woven=!dark&&combined&&same&&!cutOff&&sig.tone>.006f&&sig.delta>.007f&&sig.bare>-.006f
          &&texture.fiber>.082f&&texture.delta>-.036f&&texture.capri>0
          &&local.get("~knit")>.118f&&local.get("~knit")>local.get("~knitAlt")+.017f
          &&local.get("~costumeSheer")>local.get("~costumeBare")+.016f
          &&local.get("~socksLeg")>local.get("~socksNegative")+.011f
          &&map!=null&&map.count[6]>90&&shoes>=35;
      if(woven)dark=true;
      // An isolated lower garment may include shoes. Resolve a boot rivalry
      // from independent textile and colour evidence in that same crop.
      boolean pairedFabric=!dark&&combined&&actor!=null&&same&&!cutOff&&shoes>=36&&
          sig.fiber>.09f&&sig.delta>0&&sig.tone>.01f&&sig.pants>0&&sig.bare>0&&sig.capri>0
          &&texture.tone>.01f&&texture.boot>.005f&&texture.bare>0&&texture.capri>0
          &&texture.delta>.015f&&margin>=.008f;
      if(pairedFabric)dark=true;
      // The crop may end at a covered calf. Without visible footwear, a
      // separate material vote against trousers is required on a pants mask.
      boolean incomplete=combined&&sideLower&&crop&&shoes<60&&texture.pants<=0;
      if(incomplete)dark=false;
      boolean underBoots=!dark&&combined&&same&&!cutOff&&shoes>=60&&layered(local,view,sig,texture);
      if(underBoots)dark=true;
      boolean vivid=combined&&map!=null&&(actor!=null?actor.vivid():map.vivid&&!map.ambiguous);
      var patch=crop?local:context;
      boolean bent=!dark&&combined&&patch!=null&&!incomplete&&!vivid&&
          folded(patch,view,sig,texture,cutOff);
      boolean dotted=combined&&patch!=null&&patch.get("~patternSocks")>patch.get("~dotAlt")+.006f&&
          patch.get("black")>.08f&&view.at("~patternSocks")>view.at("~dotAlt")&&
          view.at("~sockFine")>view.at("~sockOff")+.022f&&patch.get("~sockFine")>patch.get("~sockOff")&&
          patch.get("nylon")>.074f&&patch.get("~sheer")>patch.get("~yoga")&&sig.tone>.008f;
      boolean glossy=actor!=null&&same&&coated(local,view,context,views.get(0));
      boolean conflict=wool||lights||glossy||actor==null&&(uncovered||covered);
      boolean toneWeak=actor==null&&combined&&(bare>.013f&&context.get("black")<.085f
          ||map!=null&&map.unshaded&&bare>=0&&sig.tone<.016f);
      boolean uncoloured=dark&&toneWeak&&!conflict&&bare<.003f&&sig.delta>.009f;
      boolean coloured=stockingMaterial&&context.get("~saturated")>context.get("~flatBlack")+.010f
          &&fullView.at("~saturated")>fullView.at("~flatBlack")+.025f;
      if(vivid||conflict||toneWeak||coloured)dark=false;
      else if(bent||dotted)dark=true;
      float color=combined?sig.tone:texture.tone;
      var decision=hit("黑丝",combined?"Marqo + SigLIP":"Marqo",view.place,texture.fiber,delta)
          .put("colorDelta",color);
      if(combined)decision.put("contextDelta",sig.delta).put("combined",margin);
      if(pairedFabric)decision.put("garmentVsBoot",texture.boot);
      if(woven)decision.put("fabric",local.get("~knit")-local.get("~knitAlt"));
      if(dotted)decision.put("dots",patch.get("~patternSocks")-patch.get("~dotAlt"));
      if(bent)decision.put("sit",patch.get("~bend")-patch.get("~bendAlt"))
          .put("fabricSit",view.at("~bend")-view.at("~bendAlt"));
      if(underBoots)decision.put("layer",local.get("~layer")-local.get("~plain"))
          .put("shoeContrast",local.get("~hosiery")-Math.max(local.get("~trousers"),local.get("~noSocks")));
      if(dark){
        if(combined)decision.put("margin",dotted?Math.max(margin,decision.path("dots").floatValue()):margin);
        stronger(keep,decision);
      }else{
        float plain=view.max("丝袜","连裤袜","黑丝");
        float other=view.max("@trousers","@leggings","@boots","@bare","@shade");
        boolean neutral=vivid&&patch!=null&&patch.get("~saturated")>patch.get("~flatBlack")+.01f&&
            patch.get("nylon")>.099f&&sig.delta>.005f&&sig.bare>0&&sig.pants>0&&texture.capri>0;
        boolean material=!conflict&&(uncoloured||plain>.18f&&plain>other+.010f&&plain>view.at("_")+.008f&&
            (!combined||!cutOff&&patch!=null&&(neutral||texture.capri>0&&patch.get("nylon")>.097f&&
            sig.delta>.001f&&sig.pants>0&&sig.bare>-.008f&&texture.delta>-.025f)));
        String hue=conflict||vivid||cutOff||coloured?null:shade(patch,view);
        if(hue!=null){
          float score=view.at(hue);
          stronger(keep,hit(hue,"Marqo + SigLIP",view.place,score,score-other));
        }else if(stockingMaterial&&!conflict&&view==fullView){
          stronger(keep,hit("丝袜","Marqo + SigLIP",view.place,view.at("~knit"),view.at("~knit")-view.at("~knitAlt"))
              .put("material",context.get("~socksLeg")-context.get("~socksNegative")));
        }else if(material)stronger(keep,hit("丝袜","Marqo",view.place,plain,plain-other));
        String why=wool?"厚针织袜特写，纹理和颜色与黑色薄袜冲突":
            lights?"舞台光下局部偏色与上身一致，未确认深色袜面":glossy?"独立下装与全图同时支持反光裤装，缺少袜面依据":conflict?(covered?"长裙遮挡，袜面不可见":"裸腿与光影证据更强"):
            vivid||coloured?"局部有明显彩色，黑色依据冲突":material?"袜面可辨，颜色依据不足":cutOff||incomplete||sig.pants<-.002f?"与裤装难区分":
            sig.boot<-.007f?"高靴证据更强":sig.bare<-.012f?"可能是光影或裸腿":"缺少可辨的袜面和颜色依据";
        frame.withArray("decisions").add(decision.put("why",why));
      }
      if(conflict)continue;
      if(view.at("连裤袜")>=.222f&&view.at("连裤袜")>view.max("过膝袜","长筒袜","短袜")+.015f)
        frame.withArray("decisions").add(hit("连裤袜","Marqo",view.place,view.at("连裤袜"),delta)
            .put("why","仅凭局部袜面不能确认是否连裤，缺少对应商品标识"));
      if(view.at("网袜")>.22f&&view.at("网袜")>view.max("丝袜","黑丝","@leggings","@bare")+.016f
          &&(!combined||patch!=null&&patch.get("net")>Math.max(patch.get("bare"),patch.get("leggings"))+.009f))
        stronger(keep,hit("网袜","Marqo",view.place,view.at("网袜"),delta));
      else if(combined&&!crop&&context.get("net")>.085f){
        float mesh=context.get("~mesh"),cloth=view.at("~mesh");
        if(mesh>.091f&&mesh>context.get("~fine")-.015f&&mesh>context.get("~lace")+.012f&&
            cloth>view.at("~fine")-.025f&&cloth>view.at("~lace")-.022f)
          keep.put("网袜",hit("网袜","Marqo + SigLIP",view.place,mesh,mesh-context.get("~lace"))
              .put("fabricMesh",cloth).put("fineDelta",mesh-context.get("~fine")));
      }
    }
    var black=keep.get("黑丝");
    if(localDisagrees&&black!=null&&"全图".equals(black.path("scope").asText())&&
        !black.has("dots")&&!black.has("sit")&&!black.has("layer")){
      reject(frame,keep,"全图偏暗，但同一主体下装的两路证据都不支持黑色薄袜","黑丝");
      // The lower crop contradicts colour, not necessarily material.
      // Require independent textile and leg evidence before dropping the colour.
      boolean neutral=neutralFabric(context,fullView);
      if(full.delta>.009f&&(neutral||garment.delta>0&&bare<.003f&&full.bare>0&&garment.bare>0))
        stronger(keep,hit("丝袜","Marqo + SigLIP","全图",neutral?full.fiber:garment.fiber,
            neutral?full.delta:garment.delta).put("material",full.delta));
    }
  }

  static boolean neutralFabric(Map<String,Float> context,Field full){
    return context.get("nylon")>Math.max(context.get("bare"),context.get("leggings"))&&
        context.get("~knit")>context.get("~knitAlt")&&full.at("~knit")>full.at("~knitAlt")&&
        context.get("~socksLeg")>context.get("~socksNegative")&&full.at("~socksLeg")>full.at("~socksNegative");
  }

  private static void stronger(Map<String,ObjectNode> keep,ObjectNode vote){
    keep.merge(vote.path("tag").asText(),vote,(a,b)->
        a.path("margin").asDouble()>=b.path("margin").asDouble()?a:b);
  }
  private static final Map<String,String> PALE=Map.of("白丝","white","灰丝","gray","肤色丝袜","tan");
  // Light hosiery must outscore skin and trousers locally. Its material
  // evidence must not depend on the prompts for black stockings.
  private static String shade(Map<String,Float> local,Field view){
    if(local==null||local.get("nylon")<.087f)return null;
    String winner=null;float best=-1,second=-1;
    float alternative=Math.max(local.get("black"),Math.max(local.get("bare"),local.get("leggings")));
    for(var p:PALE.entrySet()){
      float score=view.at(p.getKey()),hue=local.get(p.getValue());
      if(score<=.216f||score<=view.max("黑丝","@bare","@trousers","@boots","@leggings")+.016f||hue<=alternative+.006f)continue;
      float joint=score+hue;
      if(joint>best){second=best;winner=p.getKey();best=joint;}
      else second=Math.max(second,joint);
    }
    return best>second+.009f?winner:null;
  }
  static boolean direct(String key){
    return KEYS.containsKey(key)||Set.of("近景","手势舞","舞蹈","热裤","短靴","靴子","黑丝","白丝","肤色丝袜","灰丝","丝袜","连裤袜","网袜","西装","礼服","旗袍","汉服").contains(key);
  }
  private record Rule(String part,float min,float margin,String... alternatives){
    float support(Field f,String tag){
      return f.at(tag)-Math.max(min,Math.max(f.at("_")+.012f,f.max(alternatives)+margin));
    }
  }
  private static final Map<String,Rule> KEYS=Map.ofEntries(
      Map.entry("短裙",new Rule("下装",.204f,.009f,"连衣裙","@trousers","牛仔裤","瑜伽裤")),
      Map.entry("百褶裙",new Rule("下装",.216f,.015f,"连衣裙","裙装","@trousers")),
      Map.entry("长靴",new Rule("下装",.219f,.011f,"短靴","运动鞋","高跟鞋","@leggings")),
      Map.entry("短靴",new Rule("下装",.234f,.009f,"高跟鞋","长靴","运动鞋")),
      Map.entry("运动鞋",new Rule("下装",.245f,.018f,"高跟鞋","长靴","短靴")),
      Map.entry("高跟鞋",new Rule("下装",.238f,.01f,"短靴","长靴","运动鞋")),
      Map.entry("牛仔裤",new Rule("下装",.236f,.021f,"@trousers","瑜伽裤","短裙")),
      Map.entry("瑜伽裤",new Rule("下装",.236f,.018f,"牛仔裤","@trousers","连裤袜")),
      Map.entry("过膝袜",new Rule("下装",.245f,.018f,"连裤袜","短袜","长靴")),
      Map.entry("连衣裙",new Rule("上装",.202f,.009f,"短裙","衬衫","运动装")),
      Map.entry("衬衫",new Rule("上装",.210f,.015f,"紧身上衣","礼服","连衣裙")),
      Map.entry("白衬衫",new Rule("上装",.215f,.008f,"衬衫","紧身上衣","连衣裙")),
      Map.entry("紧身上衣",new Rule("上装",.230f,.012f,"衬衫","吊带","西装","连衣裙")),
      Map.entry("吊带",new Rule("上装",.226f,.014f,"衬衫","礼服","连衣裙")),
      Map.entry("露肩",new Rule("上装",.222f,.014f,"吊带","衬衫","运动装")),
      Map.entry("一字肩",new Rule("上装",.229f,.018f,"衬衫","吊带","紧身上衣")),
      Map.entry("豹纹",new Rule("上装",.207f,.020f,"衬衫","紧身上衣","连衣裙")),
      Map.entry("黑框眼镜",new Rule("全图",.219f,.015f,"无框眼镜","耳饰")),
      Map.entry("耳饰",new Rule("全图",.224f,.009f,"项圈","眼镜")),
      Map.entry("项圈",new Rule("全图",.229f,.014f,"耳饰","眼镜")));
}
