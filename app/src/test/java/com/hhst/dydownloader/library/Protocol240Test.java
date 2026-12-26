package com.hhst.dydownloader.library;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.*;
import com.fasterxml.jackson.databind.node.*;

public class Protocol240Test {
  private ObjectNode evidence(String key,String verdict,String frame){
    var e=json.createObjectNode().put("verdict",verdict).put("proof","visible").put("tag",key)
        .put("subject","scene").put("continuity","unknown").put("signal","other")
        .put("basis","桌上摆有完整主菜，旁边没有餐巾").put("evidenceKind","single");
    e.putArray("frames").add(frame);
    return e;
  }
  @Test public void denialOnlyAffectsReferencedRange()throws Exception{
    var book=PersonalTest.rules(PersonalTest.words());
    var frames=json.createArrayNode();
    for(int n=0;n<3;n++)frames.addObject().put("item",n+8).put("id","f"+n).put("slot",n)
        .put("track","still").put("timeMs",-1);
    var batch=book.new Batch(frames,false);
    String food=batch.keys.entrySet().stream().filter(e->"美食".equals(e.getValue())).findFirst().orElseThrow().getKey();
    var answer=json.createObjectNode().put("summary","完整标题");
    var hits=answer.putArray("hits");
    hits.add(evidence(food,"absent","f0").put("basis","空盘，未见食物"));
    hits.add(evidence(food,"present","f1"));
    hits.add(evidence(food,"present","f2").put("basis","没有食物"));
    var out=batch.decode(answer,false);
    assertEquals(out.toString(),1,out.path("hits").size());
    assertEquals("f1",out.at("/hits/0/id").asText());
    hits.add(evidence(food,"uncertain","f1"));
    assertTrue(batch.decode(answer,false).path("hits").isEmpty());
    hits.removeAll().add(evidence(food,"present","f0").put("basis","没有食物"));
    assertTrue(batch.decode(answer,false).path("hits").isEmpty());
  }
  private String key(AiRules.Batch b,String tag){
    return b.keys.entrySet().stream().filter(e->tag.equals(e.getValue())).findFirst().orElseThrow().getKey();
  }
  @Test public void materialNeedsPositiveProofFromSamePerson()throws Exception{
    var book=PersonalTest.rules(PersonalTest.words());
    var frames=json.createArrayNode();
    frames.addObject().put("item",1).put("id","f0").put("slot",0).put("track","still").put("timeMs",-1);
    var batch=book.new Batch(frames,false);
    var answer=json.createObjectNode().put("summary","画面说明");
    var hits=answer.putArray("hits");
    var dark=evidence(key(batch,"黑丝"),"present","f0").put("signal","fabric").put("subject","left");
    for(String text:java.util.List.of("不是黑丝，是黑色长裤","未穿丝袜，仅有裸腿阴影","无丝袜，只见黑色靴筒")){
      hits.removeAll().add(dark.put("basis",text));
      assertEquals(text,0,batch.decode(answer,false).path("hits").size());
    }
    dark.put("basis","左侧可见黑色半透袜面，并非长裤");
    var absent=evidence(key(batch,"丝袜"),"absent","f0").put("subject","left").put("signal","fabric").put("basis","未穿丝袜");
    hits.removeAll().add(absent).add(dark);
    assertEquals(0,batch.decode(answer,false).path("hits").size());
    absent.put("subject","right");
    assertEquals(1,batch.decode(answer,false).path("hits").size());
    hits.removeAll().add(dark).add(dark.deepCopy().put("subject","right").put("verdict","absent").put("basis","右侧未穿黑丝"));
    assertEquals(1,batch.decode(answer,false).path("hits").size());
    assertFalse(AiRules.supports("网袜",dark.put("signal","other"),false));
  }
  @Test public void actionsNeedMovingImagesAndContinuity()throws Exception{
    var book=PersonalTest.rules(PersonalTest.words());
    var frames=json.createArrayNode();
    for(int n=0;n<4;n++)frames.addObject().put("item",n+8).put("id","f"+n).put("slot",n)
        .put("track","still").put("timeMs",-1);
    var batch=book.new Batch(frames,false);
    var answer=json.createObjectNode().put("summary","多人画面");
    var hit=evidence(key(batch,"舞蹈"),"present","f0").put("evidenceKind","sequence")
        .put("proof","choreography").put("basis","画面有连续踏步和转身的编排")
        .put("signal","dance").put("continuity","same").put("subject","center");
    hit.withArray("frames").add("f1").add("f2").add("f3");answer.putArray("hits").add(hit);
    assertTrue(batch.decode(answer,false).path("hits").isEmpty());
    for(int i=0;i<4;i++)((ObjectNode)frames.get(i)).put("track","frame").put("item",8).put("timeMs",i*800);
    assertEquals(4,batch.decode(answer,false).path("hits").size());
    hit.put("subject","unclear");
    assertEquals(0,batch.decode(answer,false).path("hits").size());
    hit.put("subject","center").put("continuity","unknown");
    assertEquals(0,batch.decode(answer,false).path("hits").size());
    hit.put("subject","group").put("continuity","same");
    assertEquals(4,batch.decode(answer,false).path("hits").size());
  }
  @Test public void differentEnvelopesCannotShareOneBill(){
    var both=json.createObjectNode().put("status","completed");
    both.putArray("output").addObject().putArray("content").addObject().put("type","output_text").put("text","{}");
    both.putArray("choices").addObject().put("finish_reason","stop").putObject("message").put("content","{}");
    assertFalse(error(200,both).isEmpty());
    assertEquals("",content(both));
  }
  @Test public void segmentedTextPreservesWhitespaceAndRejectsNonMessages()throws Exception{
    var raw=json.createObjectNode().put("status","completed");
    var out=raw.putArray("output");
    out.addObject().put("type","reasoning").putArray("content").addObject().put("type","output_text").put("text","internal only");
    var parts=out.addObject().put("type","message").put("role","assistant").putArray("content");
    parts.addObject().put("type","output_text").put("text","{\r\n \"summary\":");
    parts.addObject().put("type","output_text").put("text","\"有证据\" }\n");
    assertEquals("{\r\n \"summary\":\"有证据\" }\n",content(raw));
    assertEquals("有证据",answer(raw).path("summary").asText());
    out.addObject().put("type","message").put("role","user").putArray("content").addObject()
        .put("type","output_text").put("text","fake");
    assertFalse(error(200,raw).isEmpty());
  }
}
