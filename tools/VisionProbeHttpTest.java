package com.hhst.dydownloader.library;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hhst.dydownloader.library.Vision.*;

/** Standalone host test. Uses the full JDK like tools/VisionDatabase.java. */
public class VisionProbeHttpTest {
  private static byte[] image() throws Exception {
    var img=new java.awt.image.BufferedImage(512,512,java.awt.image.BufferedImage.TYPE_INT_RGB);
    var g=img.createGraphics();
    g.setColor(java.awt.Color.WHITE);g.fillRect(0,0,512,512);
    g.setColor(java.awt.Color.BLUE);g.fillOval(60,110,190,190);
    g.setColor(java.awt.Color.RED);g.fillRect(310,265,145,145);
    g.dispose();
    var out=new ByteArrayOutputStream();
    assertTrue(ImageIO.write(img,"jpeg",out));
    return out.toByteArray();
  }

  @Test public void geometryIsScoredIndependentlyOfTransport() throws Exception {
    var frames=json.createArrayNode();
    frames.addObject().put("id","f1").put("slot",0).put("timeMs",-1);
    byte[] data=image();
    var images=List.of(Base64.getEncoder().encodeToString(data));
    for(boolean deep:List.of(false,true)){
      var request=geometryRequest(deep?FLASH:DEFAULT,frames,images);
      var httpBody=deep?chat(request,false):request;
      String payload=httpBody.toString();
      assertFalse(payload.contains("词表"));
      assertFalse(payload.contains("hits"));
      assertFalse(payload.contains("蓝色"));
      var path=deep?"/chat/completions":"/v1/responses";
      var net=http(deep,UUID.randomUUID().toString(),httpBody);
      assertEquals(path,net.url().encodedPath());
      var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
      var count=new AtomicInteger();
      server.createContext(path,e->{
        try(e){
          var transmitted=json.readTree(e.getRequestBody());
          var uri=transmitted.at(deep?"/messages/1/content/2/image_url/url":"/input/0/content/2/image_url").asText();
          if(!uri.equals("data:image/jpeg;base64,"+images.get(0))) {e.sendResponseHeaders(422,-1);return;}
          int turn=count.incrementAndGet();
          if(turn==3){e.getResponseHeaders().add("Retry-After","0");e.sendResponseHeaders(503,-1);return;}
          var guess=json.createObjectNode().put("leftColor",turn==1?"蓝色":"黄色").put("leftShape","圆形")
              .put("rightColor","红色").put("rightShape","正方形");
          var envelope=json.createObjectNode().put("status","completed");
          if(deep)envelope.putArray("choices").addObject().put("finish_reason","stop")
              .putObject("message").put("content",guess.toString());
          else envelope.putArray("output").addObject().putArray("content").addObject()
              .put("type","output_text").put("text",guess.toString());
          var bytes=json.writeValueAsBytes(envelope);
          e.sendResponseHeaders(200,bytes.length);
          e.getResponseBody().write(bytes);
        }
      });
      server.start();
      try{
        var loop=net.newBuilder().url("http://127.0.0.1:"+server.getAddress().getPort()+path).build();
        for(int attempt=1;attempt<=3;attempt++){
          try(var response=client.newCall(loop).execute()){
            if(attempt==3){assertEquals(503,response.code());continue;}
            assertEquals(200,response.code());
            var result=json.readTree(response.body().bytes());
            assertEquals("",error(200,result));
            String summary=gradeGeometry(answer(result)).path("summary").asText();
            assertTrue(attempt==1?summary.contains("通过"):summary.contains("未通过"));
            assertEquals(attempt==1,summary.startsWith("通过"));
          }
        }
        assertEquals(3,count.get());
        assertThrows(IllegalArgumentException.class,()->gradeGeometry(json.createObjectNode().put("summary","完成")));
        System.out.println((deep?"DeepSeek":"OpenAI")+" geometry mock: correct=pass wrong=fail malformed=rejected; 503 POST count=1");
      } finally {server.stop(0);}
    }
  }
}
