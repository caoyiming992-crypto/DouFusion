package com.hhst.dydownloader.library;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.*;

public class VisionProbeTest {
  @Test public void geometryRequiresAllFourVisualObservations() {
    var reply=json.createObjectNode().put("leftColor","蓝色").put("leftShape","圆形")
        .put("rightColor","红色").put("rightShape","正方形");
    assertTrue(gradeGeometry(reply).path("summary").asText().startsWith("通过"));
    for(String k:java.util.List.of("leftColor","leftShape","rightColor","rightShape")){
      assertTrue(gradeGeometry(reply.deepCopy().put(k,"未知")).path("summary").asText().startsWith("未通过"));
      var missing=reply.deepCopy();missing.remove(k);
      assertThrows(IllegalArgumentException.class,()->gradeGeometry(missing));
    }
  }

  @Test public void errorsAndDisclosures() throws Exception {
    assertFalse(client.followRedirects());
    assertFalse(client.retryOnConnectionFailure());
    var blank=json.createObjectNode();
    assertEquals("限流",error(429,blank));
    assertEquals("余额或额度不足",error(429,json.readTree("{\"error\":{\"code\":\"insufficient_quota\"}}")));
    assertEquals("密钥无效或已被撤销",error(401,blank));
    assertEquals("模型不可用或无权限",error(403,blank));
    assertEquals("输出截断",error(200,json.readTree("{\"status\":\"incomplete\"}")));
    assertEquals("输出截断",error(200,json.readTree("{\"choices\":[{\"finish_reason\":\"length\"}]}")));
    assertEquals("模型拒绝",error(200,json.readTree("{\"output\":[{\"content\":[{\"type\":\"refusal\"}]}]}")));
    assertEquals("模型拒绝",error(200,json.readTree("{\"choices\":[{\"finish_reason\":\"content_filter\"}]}")));
    var invalid=json.readTree("{\"choices\":[{\"message\":{\"content\":\"{broken\"}}]}");
    assertThrows(java.io.IOException.class,()->answer(invalid));
  }
}
