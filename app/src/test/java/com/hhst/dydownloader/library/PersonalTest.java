package com.hhst.dydownloader.library;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.*;
import static com.hhst.dydownloader.library.Taste.*;
import com.fasterxml.jackson.databind.node.*;
import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;
import java.time.*;

public class PersonalTest {
 @Test public void storedCoverIsNotASecondAlbumSlot(){
   var root=new com.hhst.dydownloader.db.ResourceEntity();
   var clip=new com.hhst.dydownloader.db.ResourceEntity();
   clip.sourceKey="work#video";clip.type=com.hhst.dydownloader.model.CardType.VIDEO;
   var cover=new com.hhst.dydownloader.db.ResourceEntity();cover.sourceKey="work#cover";
   for(var children:List.of(List.of(clip,cover),List.of(cover,clip))){
     var tracks=AiFrames.sources(root,children);
     assertEquals(1,tracks.size());assertSame(clip,tracks.get(0).video());assertNull(tracks.get(0).still());
   }
   assertTrue(AiFrames.sources(root,List.of(cover)).isEmpty());
   var extra=new com.hhst.dydownloader.db.ResourceEntity();extra.sourceKey="unknown";
   assertThrows(IllegalArgumentException.class,()->AiFrames.sources(root,List.of(clip,extra)));
 }

 static final Path dir=Path.of("src/main/assets/dfai");
 static JsonNode read(String name)throws Exception{return json.readTree(dir.resolve(name+".json").toFile());}
 static ObjectNode words()throws Exception{
   var v=extend((ObjectNode)read("tags"),read("vocabulary"));
   AiRules.aliases(v,read("ai04-tags"));return v;
 }
 static AiRules rules(ObjectNode words)throws Exception{
   var a=(ArrayNode)read("ai03-rules");
   assertEquals(84,a.size());a.addAll((ArrayNode)read("ai04-tags").get("add"));assertEquals(121,a.size());
   return new AiRules(a,read("ai03-budget"),words,Set.of());
 }
 @Test public void titleLabelsAreIndependentAndCanonical()throws Exception{
   var w=words();var b=rules(w);
   var lex=new Title231(b,w.path("别名"),List.of("金属风","测试自建"),Map.of("show.足球","绿茵比赛"));
   assertEquals(Set.of("足球","金属风","测试自建","cosplay","咖啡厅"),lex.match("#绿茵比赛 金属风#测试自建#COSPLAY 今天去了咖啡厅"));
   assertEquals(List.of("星海穿搭"),lex.unknown("#星海穿搭 #星海穿搭 #手势舞 #眼镜娘 #眼镜"));
   assertEquals(Set.of("咖啡厅"),lex.match("咖啡厅 #没穿长靴 #不知道有没有手势舞"));
   assertTrue(b.rules.has("手势舞"));
   assertFalse(b.rules.has("眼镜娘"));
   assertEquals(Set.of("黑丝","过膝袜","靴子","手势舞","眼镜"),lex.match("#OOTD 黑丝袜＋过膝袜 #靴子#手势舞 #眼镜娘 #眼镜"));
   assertEquals(Set.of("短靴","黑框眼镜","连衣裙"),lex.match("今天穿了短靴搭连衣裙 #黑框眼镜"));
   assertTrue(lex.match("没穿黑丝，也没有靴子 #ootd #不是手势舞 #黑丝绒 #短靴还是长靴？").isEmpty());
   assertFalse(lex.match("今天不穿#黑丝 #眼镜").contains("黑丝"));
   assertTrue(lex.match("今天不穿#黑丝 #眼镜").contains("眼镜"));
   assertFalse(lex.match("午餐青椒肉丝 #灰丝绒 #白丝带").contains("肤色丝袜"));
   assertFalse(lex.match("午餐青椒肉丝 #灰丝绒 #白丝带").contains("灰丝"));
   assertTrue(lex.match("自定义词 限制展示 #ootd").isEmpty());
   assertTrue(lex.match("#无框眼镜 #不穿高跟鞋").equals(Set.of("无框眼镜")));
   assertEquals(Set.of("手势舞"),AiRules.visible(Set.of("手势舞","舞蹈")));
   assertEquals(Set.of("手势舞"),lex.match("每天练手势舞，今天不戴眼镜"));
 }
 @Test public void sourceVocabulary()throws Exception{
   var w=words();var b=rules(w);var seen=new HashSet<String>();var names=new HashSet<String>();
   for(var column:read("ai04-tags").path("categories"))for(var tag:column){
     var name=AiRules.canonical(tag.asText(),w.path("别名"));
     assertTrue(name,b.rules.has(name));seen.add(name);names.add(tag.asText());
   }
   assertEquals(54,names.size());assertEquals(54,seen.size());
   assertEquals(AiRules.canonical("肉丝",w.path("别名")),AiRules.canonical("肉色丝袜",w.path("别名")));
   assertEquals(b.rules,rules(w).rules);
   assertEquals(Set.of("黑框眼镜","白衬衫"),AiRules.visible(List.of("眼镜","黑框眼镜","白衬衫","衬衫")));
   assertEquals("眼镜",AiRules.canonical("眼镜娘",w.path("别名")));
   w.withObject("/自定义").put("上装测试","自定义测试").put("旗袍","自定义优先");
   assertEquals("自定义优先",rules(w).rules.path("旗袍").path("include").asText());
 }
 @Test public void providerScope()throws Exception{
   var b=rules(words());var frames=json.createArrayNode();
   for(int i=1;i<=2;i++)frames.addObject().put("item",61431).put("id","f"+i).put("slot",0).put("track","frame").put("timeMs",i*234);
   var batch=b.new Batch(frames,false);
   assertTrue(Collections.disjoint(batch.keys.values(),ACCOUNT));
   var sample=json.createObjectNode().put("summary","ok");var hits=sample.putArray("hits");
   batch.keys.forEach((k,id)->{
     String mode=b.rules.get(id).get("mode").asText();
     assertTrue(Set.of("visual","style","sequence").contains(mode));
     if(hits.size()<30&&mode.equals("visual")&&b.rules.get(id).path("minEvidence").asInt()==1)
       hits.addObject().put("tag",k).put("basis","test").put("verdict","present").put("proof","visible").put("signal","fabric").put("continuity","unknown").put("subject","center").put("evidenceKind","single").putArray("frames").add("f1");
   });
   assertEquals(30,hits.size());
   assertTrue(batch.validate(sample).path("hits").size()>=30);
   for(String model:List.of(DEFAULT,FLASH)){
     var obj=batch.requestBody(model,new String(Files.readAllBytes(dir.resolve("ai03-prompt.txt")),java.nio.charset.StandardCharsets.UTF_8),(ObjectNode)read("ai03-schema"),frames,List.of("YWJj","ZWZq"));
     if(model.equals(FLASH))obj=chat(obj,false);
     assertFalse(obj.toString().contains("61431"));assertTrue(obj.toString().contains("data:image/jpeg;base64,YWJj"));
     assertFalse(obj.toString().contains("{{"));
   }
   hits.removeAll();
   String seq=batch.keys.entrySet().stream().filter(e->e.getValue().equals("变装")).findFirst().orElseThrow().getKey();
   var refs=hits.addObject().put("basis","two").put("tag",seq).put("verdict","present").put("proof","clothes_changed").put("signal","wardrobe").put("continuity","same").put("subject","center").put("evidenceKind","sequence").putArray("frames");
   refs.add("f2").add("f1");assertThrows(IllegalArgumentException.class,()->batch.validate(sample));
   refs.removeAll().add("f1").add("f2");assertEquals(2,batch.validate(sample).path("hits").size());
   var result=(ObjectNode)hits.get(0);
   for(String neg:List.of("无前后服装明显变化","未见同主体换装及风格反转","未见换装式明显前后对照","没有可靠演唱语境","缺少明确编舞节奏")){
     result.put("basis",neg);assertEquals(0,batch.validate(sample).path("hits").size());
   }
   result.put("basis","同一主体从长裙换为西装");
   for(String state:List.of("absent","uncertain","not_observable")){
      result.put("verdict",state);assertEquals(0,batch.validate(sample).path("hits").size());
   }
   result.put("verdict","present");
   for(var f:frames)((ObjectNode)f).put("track","preview");
   var weak=b.new Batch(frames,true);assertFalse(weak.keys.containsKey(seq));
   assertThrows(IllegalArgumentException.class,()->weak.validate(sample));
   var label=weak.keys.entrySet().stream().filter(e->b.rules.path(e.getValue()).path("minEvidence").asInt()==1).findFirst().orElseThrow();
   hits.removeAll();hits.addObject().put("tag",label.getKey()).put("basis","test").put("verdict","present").put("proof","visible").put("signal","fabric").put("continuity","unknown").put("subject","center").put("evidenceKind","single").putArray("frames").add("f1");
   assertTrue(weak.validate(sample).at("/hits/0/candidate").asBoolean());
   assertEquals(0,AiReview.direction(4,4));assertEquals(1,AiReview.direction(5,4));assertEquals(-1,AiReview.direction(5,1));
   assertEquals(Set.of("a"),Blind.mask(json.readTree("[\"a\",\"b\",\"c\"]"),json.readTree("[\"b\"]"),Set.of("a","b")));
 }
 @Test public void timelineAndContradictions()throws Exception{
   var raw=new ArrayList<AdaptiveFrames.Point>();
   for(int k=0;k<12;k++){
     int[] y=new int[1024];for(int i=0;i<y.length;i++)y[i]=25+6*k+(k>=10?100:0)+15*(i%2);
     raw.add(new AdaptiveFrames.Point(k*1000000L,y));
   }
   var points=AdaptiveFrames.select(raw,4);
   assertEquals(4,points.length);for(int k=0;k<4;k++)assertEquals(k,Math.min(3,points[k]/2750000L));
 }
 @Test public void cuts()throws Exception{
   var b=rules(words());assertEquals(5,b.cap(5000,"均衡"));assertEquals(48,b.cap(300000,"高精度"));
   var frames=new ArrayList<AdaptiveFrames.Point>();
   for(int n:List.of(0,20,20,25,32,146,166,255)){
     int[] p=new int[1024];
     for(int i=0;i<1024;i++)p[i]=n==0||n==255?n:n+20*(i%2);
     frames.add(new AdaptiveFrames.Point(frames.size(),p));
   }
   assertArrayEquals(new long[]{1,4,5,6},AdaptiveFrames.select(frames,4));
 }
 @Test public void reference()throws Exception{
   double[] scores={90,19.3,23.8,23.7,27.7,15,0,100,14.7};int i=0;
   for(var c:json.readTree(Path.of("src/test/resources/dfai/taste-cases.json").toFile())){
     var a=new Author("a");a.picked=c.path("picked").asBoolean();
     for(var day:c.get("ages"))for(int k=0;k<c.path("copies").asInt(1);k++){
       Work item=new Work();item.age=day.asInt(UNKNOWN);item.bulk=c.path("bulk").asBoolean();a.add(item);
     }
     a.finish(LIMITS,WEIGHTS,c.has("F")?c.get("F").asInt():null,c.has("R")?c.get("R").asInt():null);
     assertEquals(json.convertValue(c.get("groups"),List.class),a.groups);
     assertEquals(c.path("E").asInt(),a.eff);
     if(a.d==0)assertNull(a.score);else assertEquals(scores[i],a.score,0.01);
     System.out.println(c.path("name")+" "+a.groups+" E="+a.eff+" score="+a.score);i++;
   }assertEquals(9,i);
 }
 @Test public void windows(){
   var z=ZoneId.of("Asia/Shanghai");var date=LocalDate.of(2026,12,22);
   long from=date.atStartOfDay(z).toInstant().toEpochMilli();
   assertEquals(0,age(from,z,date));assertEquals(1,age(from-1,z,date));
   assertEquals(1,age(from,ZoneOffset.UTC,date));
   assertFalse(TasteStore.inside(12,"1-12,",20));assertTrue(TasteStore.inside(20,"1-12,",20));
   var a=new Author("a");
   for(int i=0;i<30;i++){var w=new Work();w.age=0;w.bulk=i!=0;a.add(w);}
   a.finish(LIMITS,WEIGHTS,0,0);assertEquals(3,a.eff);assertTrue(a.groups.contains("近期上头"));
 }
 @Test public void suggestions(){
   for(var e:AiRules.PARENT.entrySet())assertTrue(e.getKey(),nested(List.of(e.getKey(),e.getValue())));
   assertFalse(nested(List.of("白衬衫","眼镜")));
   var pool=new ArrayList<Work>();var profile=new Profile();
   for(int i=1;i<=3;i++){
     var w=new Work();w.id=i;w.age=0;w.who=i==2?"b":"a";
     if(i<=2)w.tags.addAll(Set.of("甲","乙"));pool.add(w);profile.add(w);
   }
   assertEquals(3,profile.total);assertEquals(2,profile.n);assertEquals(2,(int)profile.counts.get("甲"));
   assertTrue(combinations(pool,profile,false,Set.of()).isEmpty());
   pool.get(2).tags.addAll(Set.of("甲","乙"));profile=new Profile();pool.forEach(profile::add);
   assertEquals(1,combinations(pool,profile,false,Set.of()).size());
   assertEquals(0,combinations(pool,profile,true,Set.of()).size());
   for(var w:pool)w.anchors.put("f",w.tags);
   assertEquals(1,combinations(pool,profile,true,Set.of()).size());
   pool.get(1).who="a";assertTrue(combinations(pool,profile,false,Set.of()).isEmpty());
   var out=recommendations(pool,profile,Map.of(),Set.of("甲","乙"),false,w->true);
   assertEquals(2,out.size());assertEquals(1,out.get(0).item().id);assertEquals(.5,out.get(0).score(),.001);
   pool.get(0).privateItem=true;
   assertEquals(3,recommendations(pool,profile,Map.of(),Set.of(),false,w->w.id!=2).get(0).item().id);
   pool.get(0).privateItem=false;
   pool.get(0).tags.add("唯一");profile.counts.put("唯一",1);
   assertEquals(2d/3,recommendations(pool,profile,Map.of(),Set.of(),false,w->w.id==1).get(0).score(),.001);
 }

 @Test public void replay231()throws Exception{
   var b=rules(words());var frames=json.createArrayNode();
   for(int k=0;k<4;k++)frames.addObject().put("id","f"+(k+1)).put("item",1).put("slot",0).put("timeMs",700*k).put("track","frame");
   var batch=b.new Batch(frames,false);
   String key=batch.keys.entrySet().stream().filter(e->e.getValue().equals("黑丝")).findFirst().orElseThrow().getKey();
   var body=json.createObjectNode().put("summary","双手连续比划，针织上装");var hits=body.putArray("hits");
   var h=hits.addObject().put("tag",key).put("verdict","present").put("proof","visible").put("subject","center").put("signal","fabric").put("basis","黑色织物与袜口清晰，没有裤缝").put("continuity","unknown").put("evidenceKind","single").put("confidence",0.93);
   h.putArray("frames").add("f1").add("f3");
   hits.addObject().put("tag","arbitrary");
   var ds=json.createObjectNode();ds.putArray("choices").addObject().put("finish_reason","stop").putObject("message").put("content","```json\n"+body+"\n```");
   var oa=json.createObjectNode().put("status","completed");
   oa.putArray("output").addObject().putArray("content").addObject().put("type","output_text").put("text",body.toString());
   for(var fixture:List.of(ds,oa)){
     assertEquals("",error(200,fixture));var actual=batch.decode(answer(fixture),false);
     assertEquals(2,actual.path("hits").size());assertEquals(1,actual.path("partial").asInt());
   }
   h.put("basis","未见明确丝袜证据");assertEquals(0,batch.decode(body,false).path("hits").size());
   h.put("basis","可见黑色织物");h.put("signal","unclear");
   var review=batch.decode(body,false);assertEquals(0,review.path("hits").size());assertEquals(body.get("summary"),review.get("summary"));
   h.put("signal","fabric");h.putArray("frames").add("f64");
   assertEquals(0,batch.decode(body,false).path("hits").size());
   ((ObjectNode)ds.at("/choices/0/message")).put("content","{}{}");
   assertThrows(java.io.IOException.class,()->answer(ds));
 }
 @Test public void gestureNeedsMotionAndTimelyEvidence()throws Exception{
   var book=rules(words());
   for(String track:List.of("still","frame")){
     var frames=json.createArrayNode();
     for(int n=1;n<=3;n++)frames.addObject().put("item",track.equals("frame")?800:n).put("slot",n).put("timeMs",n*1200L).put("id","f"+n).put("track",track);
     var batch=book.new Batch(frames,false);
     var data=json.createObjectNode().put("summary","动作观察");
     var key=batch.keys.entrySet().stream().filter(e->"手势舞".equals(e.getValue())).findFirst().orElseThrow().getKey();
     var hit=data.putArray("hits").addObject().put("tag",key).put("verdict","present").put("signal","dance").put("continuity","same")
          .put("subject","center").put("evidenceKind","sequence").put("proof","choreography").put("basis","先交叉后张开，连续手势编排");
     hit.putArray("frames").add("f1").add("f2").add("f3");
     assertEquals(track.equals("frame")?3:0,batch.decode(data,false).path("hits").size());
     hit.put("signal","other");
     assertEquals(0,batch.decode(data,false).path("hits").size());
     hit.put("signal","dance").put("verdict","absent");
     assertEquals(0,batch.decode(data,false).path("hits").size());
   }
 }
 @Test public void localGesture231(){
   var frames=new ArrayList<AdaptiveFrames.Point>();
   for(int k=0;k<12;k++){
     int[] y=new int[1024];Arrays.fill(y,100);y[0]=50;
     for(int r=12;r<16;r++)for(int col=0;col<4;col++)y[r*32+col+2*k]=175;
     frames.add(new AdaptiveFrames.Point(k*1000000L,y));
   }
   var keep=AdaptiveFrames.select(frames,4);
   assertEquals(4,keep.length);
   for(int k=0;k<4;k++)assertEquals(k,keep[k]/3000000);
 }
}
