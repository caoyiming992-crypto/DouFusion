package com.hhst.dydownloader.library;

import static org.junit.Assert.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.Test;

public class Pattern241Test {
  final ObjectMapper reader=new ObjectMapper();
  @Test public void exact()throws Exception{
    var table=reader.readTree(getClass().getResourceAsStream("/code241.json"));
    var seen=new HashSet<String>();
    for(var x:table){
      String name=x.get("id").asText(),scope=x.get("scope").asText();
      assertTrue(seen.add(name));
      var facts=new ArrayList<Pattern241.View>();
      for(var row:x.get("rows")){
        var f=new Pattern241.View(row.get("frame").asText(),row.get("person").asText(),"",-1);
        row.get("yes").forEach(v->f.yes.add(v.asText()));
        row.get("no").forEach(v->f.no.add(v.asText()));
        facts.add(f);
      }
      var result=Pattern241.decide(x.get("tree"),scope,facts,1,0,false);
      String got=result.truth().toString().toLowerCase(Locale.ROOT);
      System.out.println("truth241 "+name+" "+got+" expected "+x.get("want").asText());
      assertEquals(name,x.get("want").asText(),got);
    }
    assertEquals(16,seen.size());
  }
  Pattern241.View make(long ms,String lane,String actor,String... yes){
    var v=new Pattern241.View("track-"+ms,actor,lane,ms);
    Collections.addAll(v.yes,yes);return v;
  }
  @Test public void runs()throws Exception{
    var tree=reader.readTree("[\"all\",\"dance\",\"sleeve\"]");
    var a=make(165,"track#0","a","dance","sleeve");
    var b=make(470,"track#0","a","dance","sleeve");
    var c=make(990,"track#0","a","dance","sleeve");
    var v=Pattern241.decide(tree,"person",List.of(c,a,b),3,550,false);
    assertTrue(v.match());assertEquals(Set.of("track-165","track-470","track-990"),v.frames());
    assertFalse(Pattern241.decide(tree,"person",List.of(a,a,b),3,550,false).match());
    assertFalse(Pattern241.decide(tree,"person",List.of(c,a,b),3,510,false).match());
    for(var other:List.of(make(470,"track#1","a","dance","sleeve"),make(470,"track#0","b","dance","sleeve"),
        make(470,"track#0","a"),make(470,"","a","dance","sleeve"),make(470,"track#0","a","dance"))){
      assertFalse(Pattern241.decide(tree,"person",List.of(a,other,c),3,999,false).match());
    }
    assertFalse(Pattern241.decide(tree,"person",List.of(a,make(470,"track#0","a"),c),2,1000,false).match());
    assertFalse(Pattern241.decide(tree,"frame",List.of(a,make(470,"track#0","a"),c),2,1000,false).match());
    assertTrue(Pattern241.decide(tree,"frame",List.of(a,make(470,"track#0","a"),c),2,0,false).match());
  }
  @Test public void personNeverCountsAnotherPersonEvenWithNoGap()throws Exception{
    var tree=reader.readTree("[\"all\",\"dress\"]");
    var a=make(20,"cam","a","dress");
    var b=make(110,"cam","b","dress");
    var c=make(220,"cam","a","dress");
    assertTrue(Pattern241.decide(tree,"frame",List.of(a,b),2,0,false).match());
    assertFalse(Pattern241.decide(tree,"person",List.of(a,b),2,0,false).match());
    assertEquals(Set.of("track-20","track-220"),Pattern241.decide(tree,"person",List.of(a,b,c),2,0,false).frames());
  }
  @Test public void noGuess()throws Exception{
    var yes=make(0,"T","subject","shirt");
    var exclude=reader.readTree("[\"all\",\"shirt\",[\"not\",\"pants\"]]");
    var advice=Pattern241.decide(exclude,"person",List.of(yes),1,0,true);
    assertFalse(advice.match());assertTrue(advice.suggest());
    assertFalse(Pattern241.decide(exclude,"person",List.of(yes),1,0,false).suggest());
    yes.no.add("pants");
    assertTrue(Pattern241.decide(exclude,"person",List.of(yes),1,0,false).match());
    yes.yes.add("pants");
    assertFalse(Pattern241.decide(exclude,"person",List.of(yes),1,0,false).match());
    var negative=reader.readTree("[\"not\",\"coat\"]");
    yes.no.add("coat");
    var no=Pattern241.decide(negative,"frame",List.of(yes),1,0,false);
    assertTrue(no.match());assertFalse(no.confirmed());
    var soft=reader.readTree("[\"any\",\"pants\",\"hat\"]");
    yes.soft.add("hat");
    var possible=Pattern241.decide(soft,"frame",List.of(yes),1,0,false);
    assertTrue(possible.suggest());assertFalse(possible.confirmed());assertFalse(possible.match());
    var reliable=reader.readTree("[\"any\",\"shirt\",\"hat\"]");
    assertTrue(Pattern241.decide(reliable,"frame",List.of(yes),1,0,false).confirmed());
    var manual=make(-1,"","","shirt");
    manual=new Pattern241.View("","","",-1);manual.yes.add("shirt");
    assertFalse(Pattern241.decide(reliable,"frame",List.of(manual),1,0,false).match());
    assertTrue(Pattern241.decide(reliable,"work",List.of(manual),1,0,false).match());
  }

  @Test public void negativeNeedsCompleteSupport()throws Exception{
    var first=make(300,"s","a","top");
    first.no.add("coat");
    var second=make(300,"s","a","top");
    var tree=reader.readTree("[\"all\",\"top\",[\"not\",\"coat\"]]");
    var mixed=Pattern241.decide(tree,"frame",List.of(first,second),1,0,false);
    assertEquals(Pattern241.Truth.UNKNOWN,mixed.truth());
    assertFalse(mixed.confirmed());
    second.no.add("coat");
    assertTrue(Pattern241.decide(tree,"frame",List.of(first,second),1,0,false).confirmed());
    first.yes.clear();
    var other=make(500,"s","");
    other.no.add("coat");
    assertEquals(Pattern241.Truth.UNKNOWN,Pattern241.decide(reader.readTree("\"coat\""),"person",List.of(first,other),1,0,false).truth());
  }
}
