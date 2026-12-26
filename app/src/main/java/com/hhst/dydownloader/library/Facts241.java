package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Provenance is part of the predicate. Rules cannot see a projection created by any rule. */
final class Facts241 {
  record Anchor(long item,int slot,long ms){}
  final Map<String,Anchor> anchors=new LinkedHashMap<>();
  final Map<String,Pattern241.View> views=new LinkedHashMap<>();
  final Set<String> rejected=new HashSet<>(),fixed=new HashSet<>(),visible=new HashSet<>();
  final Set<String> own=new HashSet<>(),shared=new HashSet<>();
  final Pattern241.View work=new Pattern241.View("","","",-1);
  final List<Map<String,Object>> hits;
  final String media;
  boolean isolated,local;
  Facts241(AiLibrary ai,long id,JsonNode inspection)throws IOException{
    var db=ai.index;
    var row=db.rows("SELECT kind,"+Device231.SAFE+" allowed FROM library_works w WHERE id=?",id);
    isolated=row.isEmpty()||((long)row.get(0).get("allowed"))==0;
    media=isolated?"":(String)row.get(0).get("kind");
    views.put("",work);
    hits=isolated?List.of():db.rows("SELECT h.*,("+AiIndex.ANCHORED+") anchored,"+AiIndex.POINT+" point FROM ai_hit h WHERE work=? AND "+ReviewScope.VISIBLE,id);
    if(isolated)return;
    for(var h:hits){
      String tag=(String)h.get("tag");
      long manual=(long)h.get("manual");
      if(manual<0)rejected.add(tag);
      if(manual>0)fixed.add(tag);
    }
    // A frame without any positives is still a barrier in a contiguous run.
    if(inspection==null){
      var stored=db.rows("SELECT features FROM df_profile WHERE work=? AND json_extract(features,'$.pipeline')=?",id,GarmentVision.PIPELINE);
      if(!stored.isEmpty())inspection=json.readTree((String)stored.get(0).get("features"));
    }
    if(inspection!=null)frames(ai,inspection);
    boolean titles=ai.shared.getBoolean("title231",false);
    for(var h:hits){
      String tag=(String)h.get("tag"),key=(String)h.get("frame");
      if(rejected.contains(tag))continue;
      visible.add(tag);
      if(key.startsWith("rule:"))continue;
      if((long)h.get("manual")>0){work.yes.add("m|"+tag);continue;}
      if(key.equals("work:title")){if(titles)work.yes.add("t|"+tag);continue;}
      if(key.equals("work:personal"))continue;
      String point=(String)h.get("point");
      if(point.contains(":preview:")||point.contains(":cover:"))continue;
      Pattern241.View view=work;
      if((long)h.get("anchored")==1){
        long ms=(long)h.get("atMs");
        anchors.putIfAbsent(point,new Anchor((long)h.get("item"),((Long)h.get("slot")).intValue(),ms));
        view=views.computeIfAbsent(point,k->new Pattern241.View(k,"","",ms));
      }
      view.yes.add("k|"+tag);
      if(!local&&(key.startsWith("local:")||key.startsWith("seq:local:")))view.yes.add("v|"+tag);
    }
    if(ai.shared.getBoolean("personal",true)){
      for(var p:db.rows("SELECT tag,applied FROM df_prediction WHERE work=? AND eligible=1",id)){
        String tag=(String)p.get("tag");
        if(rejected.contains(tag))continue;
        if((long)p.get("applied")==1&&visible.contains(tag)&&ai.shared.getBoolean("apply."+tag,false))
          work.yes.add("s|"+tag);
        else work.soft.add("s|"+tag);
      }
    }
    for(var b:db.rows("""
        SELECT * FROM df_box b WHERE b.work=? AND b.media=coalesce((SELECT revision FROM df_media WHERE work=b.work),0)
        AND (vote=-1 OR b.feedback=(SELECT max(id) FROM ai_feedback WHERE work=b.work AND tag=b.tag))
        AND state='完成' AND model=?""",id,Boxes241.MODEL)){
      String key=b.get("item")+":"+b.get("point");
      long ms=(long)b.get("us")<0?-1:(long)b.get("us")/1000;
      String actor=(String)b.get("actor");
      String localKey=key+"#"+(actor.isEmpty()?b.get("token"):actor);
      var v=views.computeIfAbsent(localKey,k->new Pattern241.View(key,actor,"",ms));
      anchors.put(key,new Anchor((long)b.get("item"),((Long)b.get("slot")).intValue(),ms));
      if((long)b.get("vote")==1)v.yes.add("b|"+b.get("tag"));
    }
    // An explicit negative is authoritative, unlike a missing detection.
    for(var tag:rejected)for(var v:views.values())for(String src:List.of("v","m","k","s","b")){
      String key=src+"|"+tag;
      v.yes.remove(key);v.soft.remove(key);v.no.add(key);
    }
  }
  void split(String rule){
    own.clear();shared.clear();
    for(var r:hits){
      String tag=(String)r.get("tag");
      if(rejected.contains(tag))continue;
      if(((String)r.get("frame")).startsWith("rule:"+rule+":"))own.add(tag);else shared.add(tag);
    }
  }
  private void frames(AiLibrary ai,JsonNode data)throws IOException{
    local=true;
    var book=ai.book();
    var tune=new Tune241(ai.index);
    long last=-1,item=-1,cut=-1;
    int shot=0;
    for(var f:data.path("vectors")){
      String track=f.path("track").asText();
      if(AiRules.weak(track))continue;
      long next=f.path("item").asLong(),ms=f.path("ms").asLong(-1);
      String point=next+":"+f.path("anchor").asText();
      boolean video=track.equals("frame")&&ms>=0;
      long segment=f.path("motion").path("shot").asLong(-1);
      if(!video||next!=item||segment!=cut||ms<=last||f.path("continuity").asDouble()<.80)shot++;
      item=next;last=ms;cut=segment;
      var v=new Pattern241.View(point,"",video?item+":"+track+":"+shot:"",ms);
      views.put(point,v);
      anchors.put(point,new Anchor(next,f.path("slot").asInt(),ms));
      for(var hit:f.path("matches")){
        String tag=hit.path("tag").asText();
        var rule=book.rules.path(tag);
        if(tune.rank(hit,true,media)==2&&!book.disabled.contains(tag)&&rule.path("mode").asText().equals("visual")&&rule.path("minEvidence").asInt()<=1)v.yes.add("v|"+tag);
      }
    }
    for(var motion:Movement240.all(data.path("sequence"))){
      String tag=motion.path("tag").asText();
      if(!book.disabled.contains(tag)&&book.rules.path(tag).path("mode").asText().equals("sequence")
          &&tune.rank(motion,true,media)==2)work.yes.add("v|"+tag);
    }
  }
  Pattern241.Decision decide(JsonNode spec){
    String kind=spec.path("media").asText();
    boolean applies=switch(kind){
      case "视频" -> media.equals("video");
      case "图片" -> Set.of("album","image","mixed").contains(media);
      case "实况" -> Set.of("mixed","live","liveAlbum").contains(media);
      default -> true;
    };
    if(isolated||!applies)return new Pattern241.Decision(Pattern241.Truth.UNKNOWN,false,false,Set.of(),isolated?"原件受保护或已移除":"未选择此媒体类型");
    return Pattern241.decide(spec.get("tree"),spec.path("scope").asText(),new ArrayList<>(views.values()),
        spec.path("min").asInt(1),spec.path("gap").asLong(0),spec.path("softNot").asBoolean());
  }
}
