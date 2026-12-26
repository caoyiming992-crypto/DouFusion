package com.hhst.dydownloader.library;

import org.junit.Test;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import static com.hhst.dydownloader.library.Vision.*;
import static org.junit.Assert.*;

public class Observe241Test {
  @Test public void fourFramesIsAnExplicitBudgetForEveryClip()throws Exception{
    var book=PersonalTest.rules(PersonalTest.words());
    assertEquals("均衡",book.profile.path("default").asText());
    assertEquals(6,book.cap(22000,"经济"));
    assertEquals(12,book.cap(22000,"均衡"));
    for(long ms:new long[]{350,5100,11000,22000,182000,600000})
      assertEquals(4,book.cap(ms,"四帧"));
  }

  @Test public void compareSuppliedDecisions()throws Exception{
    var fixtures=json.readTree(java.nio.file.Path.of("src/test/resources/observation241.json").toFile());
    var schema=PersonalTest.read("frames241");
    assertEquals(85,fixtures.path("cases").size());
    int n=0;
    for(var sample:fixtures.path("cases")){
      var example=(ObjectNode)fixtures.path("samples").get(sample.get("seed").asInt()).deepCopy();
      sample.path("fields").fields().forEachRemaining(e->{
        var entry=example.withObject("/features").putObject(e.getKey());
        entry.put("confidence",e.getValue().asText().equals("看不清")?0:.94).set("value",e.getValue());
      });
      ObjectNode env=json.createObjectNode().set("result",example);
      var input=Observe241.unpack(env,schema,4);
      var res=new Observe241(input.path("features"),sample.get("c").asBoolean(),sample.get("t").asBoolean(),
          sample.get("a").asBoolean(),sample.get("e").asBoolean(),tag->sample.path("limits").path(tag).asDouble(.75));
      var expected=new TreeSet<String>();sample.path("want").forEach(x->expected.add(x.asText()));
      assertEquals("case "+(++n),expected,res.labels.keySet());
    }
  }
  @Test public void rejectInconsistentFieldsAndEvidence()throws Exception{
    var doc=json.readTree(java.nio.file.Path.of("src/test/resources/observation241.json").toFile());
    var schema=PersonalTest.read("frames241");
    ObjectNode env=json.createObjectNode().set("result",doc.at("/samples/0"));
    assertThrows(IllegalArgumentException.class,()->Observe241.unpack(env,schema,2));
    for(String key:List.of("上衣类型","腿部覆盖","露肤部位","画面中人数","主体一致性","鞋类")){
      var invalid=env.deepCopy();
      var item=(ObjectNode)invalid.at("/result/features/"+key);
      switch(key){
        case "画面中人数"->item.put("value",0);
        case "上衣类型"->item.put("value","用户造词");
        case "露肤部位"->item.putArray("value").add("无").add("肩");
        case "腿部覆盖"->item.put("value","看不清").put("confidence",.7);
        case "主体一致性"->item.put("value","多人主角不明");
        case "鞋类"->item.put("其他",1);
      }
      assertThrows(key,IllegalArgumentException.class,()->Observe241.unpack(invalid,schema,4));
    }
  }

  @Test public void reportedUncertaintyIsATerminalResponse()throws Exception{
    var skip=json.createObjectNode().put("skip",true).put("reason","age_uncertain");
    var book=PersonalTest.rules(PersonalTest.words());
    var frames=json.createArrayNode();
    frames.addObject().put("id","f1").put("track","still").put("item",31);
    assertEquals(skip,book.new Batch(frames,false).decode(skip,false));
    var invalid=skip.deepCopy().put("summary","不允许附加内容");
    assertThrows(IllegalArgumentException.class,()->book.new Batch(frames,false).decode(invalid,false));
  }

  @Test public void olderProtocolCannotTurnAnUncertaintyIntoAnEmptyCompletion()throws Exception{
    var book=PersonalTest.rules(PersonalTest.words());
    var frames=json.createArrayNode();
    frames.addObject().put("id","f1").put("track","still").put("item",3);
    var packet=json.createObjectNode().put("summary","age_uncertain");
    packet.putArray("hits").addObject().put("tag","misleading");
    var result=book.new Batch(frames,false).decode(packet,false);
    assertTrue(Observe241.skip(result));
    assertFalse(result.has("hits"));
  }

  @Test public void identifiableMainActorAndOffScreenCutsAreNotEquivalent()throws Exception{
    var word=PersonalTest.words();
    var book=PersonalTest.rules(word);
    var sample=(ObjectNode)json.readTree(java.nio.file.Path.of("src/test/resources/observation241.json").toFile()).at("/samples/0");
    sample.withObject("/features/画面中人数").put("value",2);
    sample.withObject("/features/主体一致性").put("value","多人主角明确");
    sample.withObject("/features/动作序列").put("value","舞蹈");
    var frames=json.createArrayNode();
    for(int j=0;j<4;j++)frames.addObject().put("id","f"+(j+1)).put("item",9).put("timeMs",800*j)
        .put("moving",j>0).put("shot",0L).put("track","frame");
    var result=Observe241.map(sample,frames,book,word.path("别名"),false,false,k->.75);
    assertTrue(result.path("raw").toString(),result.path("raw").toString().contains("舞蹈"));
    assertTrue(result.path("hits").get(0).get("sequence").asBoolean());
    for(var f:frames)((ObjectNode)f).put("shot",-1L);
    sample.withObject("/features/主体一致性").put("value","单一主体");
    sample.withObject("/features/画面中人数").put("value",1);
    assertFalse(Observe241.map(sample,frames,book,word.path("别名"),false,false,k->.75).path("raw").toString().contains("舞蹈"));
    for(var f:frames)((ObjectNode)f).put("shot",0);
    ((ObjectNode)frames.get(2)).put("shot",1600);
    assertFalse(Observe241.map(sample,frames,book,word.path("别名"),false,false,k->.75).path("raw").toString().contains("舞蹈"));
  }

  @Test public void doNotTreatProviderErrorsAsNormalResults(){
    var response=json.createObjectNode().put("status","completed");
    response.putObject("error").put("code","invalid_request_error");
    response.putArray("output");
    assertFalse(error(200,response).isBlank());
  }
}
