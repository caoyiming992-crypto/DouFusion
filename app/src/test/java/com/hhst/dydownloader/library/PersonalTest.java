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
 @Test public void sourceVocabulary()throws Exception{
   var w=words();var b=rules(w);var seen=new HashSet<String>();var names=new HashSet<String>();
   for(var column:read("ai04-tags").path("categories"))for(var tag:column){
     var name=AiRules.canonical(tag.asText(),w.path("别名"));
     assertTrue(name,b.rules.has(name));seen.add(name);names.add(tag.asText());
   }
   assertEquals(54,names.size());assertEquals(54,seen.size());
   assertEquals(AiRules.canonical("肉丝",w.path("别名")),AiRules.canonical("肉色丝袜",w.path("别名")));
   assertEquals(b.rules,rules(w).rules);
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
       hits.addObject().put("tag",k).put("basis","test").put("evidenceKind","single").putArray("frames").add("f1");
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
   String seq=batch.keys.entrySet().stream().filter(e->b.rules.path(e.getValue()).path("mode").asText().equals("sequence")).findFirst().orElseThrow().getKey();
   var refs=hits.addObject().put("basis","two").put("tag",seq).put("evidenceKind","sequence").putArray("frames");
   refs.add("f2").add("f1");assertThrows(IllegalArgumentException.class,()->batch.validate(sample));
   refs.removeAll().add("f1").add("f2");assertEquals(2,batch.validate(sample).path("hits").size());
   for(var f:frames)((ObjectNode)f).put("track","preview");
   var weak=b.new Batch(frames,true);assertFalse(weak.keys.containsKey(seq));
   assertThrows(IllegalArgumentException.class,()->weak.validate(sample));
   var label=weak.keys.entrySet().stream().filter(e->b.rules.path(e.getValue()).path("minEvidence").asInt()==1).findFirst().orElseThrow();
   hits.removeAll();hits.addObject().put("tag",label.getKey()).put("basis","test").put("evidenceKind","single").putArray("frames").add("f1");
   assertTrue(weak.validate(sample).at("/hits/0/candidate").asBoolean());
   assertEquals(0,AiReview.direction(4,4));assertEquals(1,AiReview.direction(5,4));assertEquals(-1,AiReview.direction(5,1));
   assertEquals(Set.of("a"),Blind.mask(json.readTree("[\"a\",\"b\",\"c\"]"),json.readTree("[\"b\"]"),Set.of("a","b")));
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
}