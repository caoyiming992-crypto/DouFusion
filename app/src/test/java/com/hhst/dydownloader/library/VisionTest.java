package com.hhst.dydownloader.library;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;
import java.nio.file.*;
import com.fasterxml.jackson.databind.JsonNode;
import static com.hhst.dydownloader.library.Vision.*;

public class VisionTest {
 static String fixture(String file)throws Exception{
    return new String(Files.readAllBytes(Path.of("src/"+(file.startsWith("sample")||file.startsWith("frames")?"test/resources":"main/assets")+"/dfai/"+file)),java.nio.charset.StandardCharsets.UTF_8);
 }
 @Test public void matchesContract() throws Exception {
   var frames=json.readTree(fixture("frames.json")).path("frames");
   var output=json.readTree(fixture("sample.json"));
   var allowed=terms(json.readTree(fixture("tags.json")),false);
   assertFalse(allowed.has("限制展示"));
   var hits=parse(output,frames,allowed);
   assertEquals(7,hits.size());
   assertTrue(hits.toString().contains("穿丝袜"));
   assertEquals(2000,hits.get(1).get("timeMs").asInt());
   assertEquals(24000,hits.get(2).get("timeMs").asInt());
   assertEquals("黑丝",hits.get(5).path("tag").asText());
   assertEquals(24000,hits.get(5).get("timeMs").asInt());
   assertEquals(0,parse(json.readTree("{\"summary\":\"\",\"hits\":[]}"),frames,allowed).size());
   for(String invalid:List.of("f9","不存在","限制展示")){
     var bad=json.readTree(fixture("sample.json").replace("f1",invalid.equals("f9")?invalid:"f1").replace("眼镜",invalid.equals("f9")?"眼镜":invalid));
     assertThrows(IllegalArgumentException.class,()->parse(bad,frames,allowed));
   }
 }
 @Test public void sampling() {
   assertEquals(3,points(5000).size());assertEquals(5,points(15000).size());
   assertEquals(8,points(30000).size());assertEquals(12,points(60000).size());
   assertTrue(points(60010).size()>12);
 }

 @Test public void dualProtocol() throws Exception {
   var frames=(com.fasterxml.jackson.databind.node.ArrayNode) json.readTree(fixture("frames.json")).path("frames");
   var vocab=json.readTree(fixture("tags.json"));
   var bytes=List.of("AQ==","Ag==","Aw==");
   for(boolean ds:List.of(false,true)){
     var body=request(ds?FLASH:DEFAULT,fixture("prompt.txt"),json.readTree(fixture("schema.json")),vocab,false,frames,bytes);
     if(ds) body=chat(body,false);
     assertTrue(body.toString().contains("timeMs≈24000"));
     if(ds)assertEquals("disabled",body.at("/thinking/type").asText());
     else assertFalse(body.path("store").asBoolean(true));
     assertEquals("data:image/jpeg;base64,Aw==",body.at(ds?"/messages/1/content/6/image_url/url":"/input/0/content/6/image_url").asText());
     var mock=json.createObjectNode().put("status","completed");
     if(ds)mock.putArray("choices").addObject().put("finish_reason","stop").putObject("message").put("content",fixture("sample.json"));
     else mock.putArray("output").addObject().putArray("content").addObject().put("type","output_text").put("text",fixture("sample.json"));
     var req=http(ds,UUID.randomUUID().toString(),body);
     assertEquals(ds?"api.deepseek.com":"api.openai.com",req.url().host());
     assertEquals(ds?"/chat/completions":"/v1/responses",req.url().encodedPath());
     assertEquals("/models",http(true,"dummy",null).url().encodedPath());
     try(var server=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){
       var receipt=java.util.concurrent.CompletableFuture.supplyAsync(()->{
         try(var socket=server.accept()){
           var in=socket.getInputStream();var header=new StringBuilder();
           while(!header.toString().endsWith("\r\n\r\n")){int b=in.read();if(b<0)throw new java.io.IOException();header.append((char)b);}
           int len=Integer.parseInt(header.toString().split("Content-Length: ")[1].split("\r")[0]);
           var got=json.readTree(in.readNBytes(len));
           byte[] data=json.writeValueAsBytes(mock);
           var out=socket.getOutputStream();out.write(("HTTP/1.1 200 OK\r\nContent-Length: "+data.length+"\r\n\r\n").getBytes());out.write(data);
           return got;
         }catch(Exception e){throw new RuntimeException(e);}
       });
       var local=req.newBuilder().url("http://127.0.0.1:"+server.getLocalPort()+req.url().encodedPath()).build();
       try(var r=client.newCall(local).execute()){
         assertEquals(body,receipt.get());
         var result=json.readTree(r.body().bytes());
         assertEquals("",error(200,result));
         assertEquals(7,parse(answer(result),frames,terms(vocab,false)).size());
       }
     }
   }
   assertThrows(IllegalArgumentException.class,()->chat(json.createObjectNode().put("model","deepseek-v4-pro"),false));
   for(int code:List.of(401,402,403,429,500))assertFalse(error(code,json.createObjectNode()).isEmpty());
   assertEquals("输出截断",error(200,json.readTree("{\"choices\":[{\"finish_reason\":\"length\"}]}")));
   assertEquals("模型拒绝",error(200,json.readTree("{\"choices\":[{\"finish_reason\":\"content_filter\"}]}")));
 }
 @Test public void billing()throws Exception{
   var t=json.readTree("{\"prompt_tokens\":1000,\"prompt_cache_hit_tokens\":600,\"prompt_cache_miss_tokens\":400,\"completion_tokens\":40}");
   assertEquals(.001144,charge(t,2,.04,8),1e-10);
   assertEquals(.000572,charge(t,1,.02,4),1e-10);
   for(String date:List.of("2026-12-21T01:00:00Z","2026-12-22T07:00:00Z"))assertTrue(peak(java.time.Instant.parse(date)));
   for(String date:List.of("2026-12-20T01:00:00Z","2026-12-22T04:00:00Z","2027-02-08T03:00:00Z"))assertFalse(peak(java.time.Instant.parse(date)));
 }
}
