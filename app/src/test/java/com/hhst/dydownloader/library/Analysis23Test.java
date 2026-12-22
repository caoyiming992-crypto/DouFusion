package com.hhst.dydownloader.library;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.*;

public class Analysis23Test {
 @Test public void aliases(){
   var words=json.createObjectNode();
   for(String raw:List.of("跳舞","跳舞舞蹈"," 舞蹈　"))assertEquals("舞蹈",AiRules.canonical(raw,words));
   assertEquals("丝袜",AiRules.canonical("穿丝袜",words));
   assertEquals("OL",AiRules.canonical("ｏＬ",words));
   assertEquals("舞蹈",AiRules.canonical("跳舞舞蹈",words));
   assertEquals("耳饰",AiRules.canonical("耳饰",words));
 }

 @Test public void productionFixtures()throws Exception{
   var rules=PersonalTest.rules(PersonalTest.words());
   for(String label:List.of("眼镜","双人舞","舞蹈","豹纹","双人造型反差"))assertTrue(label,rules.rules.has(label));
   assertEquals(4,rules.cap(11400,"经济"));assertEquals(8,rules.cap(11400,"均衡"));assertEquals(12,rules.cap(11400,"高精度"));
   var evidence=new HashSet<String>();var ids=new HashSet<String>();
   for(String h:List.of("舞蹈1","跳舞2","舞蹈3","跳舞舞蹈4","舞蹈5","舞蹈5","黑丝3","穿丝袜3","反差4","双人造型反差4")){
     String name=AiRules.canonical(h.substring(0,h.length()-1),json.createObjectNode());
     ids.add(name);if(name.equals("舞蹈"))evidence.add(name+h.charAt(h.length()-1));
   }
   assertEquals(5,evidence.size());assertEquals(Set.of("舞蹈","黑丝","双人造型反差"),AiRules.visible(ids));
   var h=json.createObjectNode().put("signal","outfitContrast").put("subject","pair").put("continuity","simultaneous");
   assertTrue(AiRules.supports("双人造型反差",h,false));
   for(String tag:List.of("变装","变装反差","唱歌","丝袜","清纯反差"))assertFalse(AiRules.supports(tag,h,true));
   h.put("signal","wardrobe").put("subject","left").put("continuity","same");
   assertTrue(AiRules.supports("变装",h,true));assertFalse(AiRules.supports("变装反差",h,true));
   System.out.println("DF23 rules canonical="+rules.rules.size()+" grouped=3 dance anchors=5");
 }
 @Test public void prices(){
   int[] count={0,4,8,12,1},expected={0,1,2,2,1};
   for(int i=0;i<count.length;i++){
     var plan=new Quote23.Plan();for(int n=0;n<count[i];n++)plan.push("frame",6000);plan.flush();
     assertEquals(expected[i],plan.sizes.size());
   }
   assertEquals(.0231,Quote23.amount(10000,2500,1000,new double[]{2,.04,8}),0);
   double[] idle={1,.02,4};
   assertEquals(.0218,Quote23.amount(18600,0,800,idle),0);
   assertEquals(.0436,Quote23.amount(18600,0,800,new double[]{2,.04,8}),0);
   assertEquals(.012,Quote23.amount(18600,10000,800,idle),0);
   assertEquals(.00226,Quote23.amount(18600,0,800,new double[]{.1,.01,.5}),0);
   assertThrows(IllegalArgumentException.class,()->Quote23.amount(0,2,0,idle));
 }
 static com.fasterxml.jackson.databind.JsonNode feature(String tag,String who,String signal,int color){
   var data=json.createObjectNode();
   data.putArray("hits").addObject().put("tag",tag).put("subject",who).put("signal",signal);
   var v=data.putArray("palette").addArray();
   for(int i=0;i<48;i++)v.add(color+i%3);
   return Local23.vector(data);
 }
 @Test public void shuffledAndNegative(){
   var v=feature("双人舞","pair","duet",112);
   var a=feature("双人舞","pair","duet",124);
   var b=feature("眼镜","center","other",115);
   var c=feature("双人舞","left","other",191);
   assertFalse(Local23.duplicate(v,a));assertTrue(Local23.duplicate(v,feature("双人舞","pair","duet",115)));
   assertTrue(Local23.similarity(v,b,"偏好甲","综合")<.63);assertTrue(Local23.similarity(v,c,"偏好甲","综合")<.63);
   assertTrue(Local23.tokens(v,"舞蹈","综合").isEmpty());
   var pool=new ArrayList<Local23.Neighbor>();
   for(int direction:new int[]{1,-1}){
     pool.clear();
     for(int i=1;i<=6;i++)pool.add(new Local23.Neighbor(i,"a"+i,"f"+i,Local23.similarity(v,i<=3?a:b,"偏好甲","综合"),i<=3?direction:-direction));
     assertTrue(Local23.rank(pool).value()*direction>.5);
   }
   pool.clear();int n=0;
   for(double s:new double[]{.9,.85,.8,.95})pool.add(new Local23.Neighbor(n++,"a"+n,"f"+n,s,n==4?0:1));
   double before=Local23.rank(pool).value();assertEquals(3,Local23.rank(pool).n());
   pool.add(new Local23.Neighbor(99,"zz","q",.97,-1));assertTrue(Local23.rank(pool).value()<before);
   System.out.println("L3 signed permutation passed, known positives="+before+" negative="+Local23.rank(pool).value());
 }
 @Test public void comparison(){
   var item=json.createObjectNode();var gold=item.putObject("gold");
   for(int n=0;n<5;n++)gold.put("g"+n,1);gold.put("n",-1);
   var responses=item.putObject("results");
   for(var name:List.of("OpenAI","DeepSeek")){
     var entry=responses.putObject(name+"/v").put("status","ok");
     entry.putArray("raw").add("g1").add("g2").add("g3").add("n").add("unknown");
   }
   var stats=Duel23.statistics(List.of(item));assertEquals(4,stats.size());
   assertTrue(stats.toString(),stats.get("OpenAI 原始").toString().contains("75.0% / 60.0% / 66.7%"));
   responses.withObject("/DeepSeek~1v").put("status","refused");
   assertTrue(Duel23.statistics(List.of(item)).toString().contains("配对 0"));
 }
}
