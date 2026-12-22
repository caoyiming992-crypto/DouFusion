package com.hhst.dydownloader.library;

import android.app.ActivityManager;
import android.os.PowerManager;
import android.os.SystemClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static com.hhst.dydownloader.library.Vision.json;

/** One consented HTTP call; when requested the queue worker processes the same JPEGs locally. */
final class Reply231 {
  final AiLibrary ai;
  final long work,gen;
  final String request;
  final ArrayNode frames;
  final ObjectNode trace=json.createObjectNode();
  final ArrayNode vectors=json.createArrayNode();
  long started,finished;
  record Response(int code,JsonNode body){}
  Reply231(AiLibrary ai,long work,long gen,String request,ArrayNode frames){
    this.ai=ai;this.work=work;this.gen=gen;this.request=request;this.frames=frames;
  }
  Response receive(okhttp3.Call call)throws IOException{
    started=SystemClock.elapsedRealtime();
    try(var response=call.execute()){return new Response(response.code(),AiLibrary.read(response));}
    finally{finished=SystemClock.elapsedRealtime();}
  }
  boolean yieldToMedia(){
    var c=ai.context;
    var mem=new ActivityManager.MemoryInfo();
    c.getSystemService(ActivityManager.class).getMemoryInfo(mem);
    return mem.lowMemory||LibraryLock.blocked(c)||ai.index.busy()||ai.shared.getBoolean("devicePause",false)
      ||c.getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE;
  }
  Response run(okhttp3.Call call,List<String> jpeg,boolean enabled)throws IOException{
    if(!enabled||yieldToMedia())return receive(call);
    var cloud=new FutureTask<Response>(()->receive(call));
    new Thread(cloud,"df-cloud-response").start();
    long start=SystemClock.elapsedRealtime(),first=0,last=0;
    try(var encoder=new Encoder231(ai.context)){
      for(int i=0;i<jpeg.size();i++){
        if(yieldToMedia()){trace.put("device","已让行");break;}
        var f=frames.get(i);
        if(first==0)first=SystemClock.elapsedRealtime();
        var v=encoder.embed(Base64.getDecoder().decode(jpeg.get(i)));
        last=SystemClock.elapsedRealtime();
        var row=((ObjectNode)f).deepCopy().put("v",Encoder231.pack(v));
        for(var h:encoder.classify(v))row.withArray("matches").addObject().put("tag",h.tag()).put("cos",h.similarity()).put("margin",h.margin());
        vectors.add(row);
      }
    }catch(IOException|IllegalArgumentException e){trace.put("device","模型或画面不可用");}
    long end=SystemClock.elapsedRealtime();
    try{return cloud.get();}
    catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
    catch(ExecutionException e){throw new IOException(e.getCause());}
    finally{
      trace.put("localStart",start).put("localEnd",end).put("inferenceStart",first).put("inferenceEnd",last)
        .put("localFrames",vectors.size()).put("overlap",Math.max(0,Math.min(finished,last)-Math.max(started,first)));
    }
  }
  void receipt(Response response){
    if(work==0)return;
    var answer=response.body();
    String text=Vision.content(answer);
    trace.put("http",response.code()).put("cloudStart",started).put("cloudEnd",finished)
      .put("frames",frames.size()).put("retained",text.length()<=65536);
    var local=trace.putArray("localTags");
    for(var f:vectors)for(var h:f.path("matches"))local.addObject().put("id",f.path("id").asText()).put("tag",h.path("tag").asText());
    ai.index.write("INSERT INTO df_reply SELECT ?,work,generation,?,?,?,? FROM ai_state WHERE work=? AND generation=?",
       request,System.currentTimeMillis(),text.substring(0,Math.min(text.length(),65536)),trace.toString(),"待校验",work,gen);
  }
  void finish(String state,ObjectNode result){
    if(work==0)return;
    if(result!=null){
      trace.set("decisions",result.path("decisions"));
      trace.put("accepted",result.path("hits").size()).put("skipped",result.path("partial").asInt());
      if(!vectors.isEmpty())result.set("localVectors",vectors);
    }
    ai.index.write("UPDATE df_reply SET trace=?,outcome=? WHERE request=?",trace.toString(),state,request);
  }
  static List<Map<String,Object>> detail(AiLibrary ai,long id)throws IOException{
    if(LibraryLock.blocked(ai.context))return List.of();
    var rows=ai.index.rows("SELECT r.stamp,r.content,r.trace,r.outcome,u.provider,u.model,u.pending,u.amount,u.input,u.output FROM df_reply r JOIN ai_usage u USING(request) WHERE r.work=? ORDER BY r.stamp DESC LIMIT 12",id);
    for(var row:rows){
      JsonNode info=json.readTree((String)row.get("trace"));
      var labels=new LinkedHashSet<String>();
      for(var local:info.path("localTags"))labels.add(local.path("tag").asText());
      row.put("local",String.join("、",labels));
      row.put("overlap",info.path("overlap").asLong());row.put("localFrames",info.path("localFrames").asInt());
      var decisions=new LinkedHashSet<String>();
      for(var d:info.path("decisions"))decisions.add(d.path("tag").asText()+" · "+d.path("reason").asText());
      row.put("why",String.join("\n",decisions));row.remove("trace");
    }
    return rows;
  }
  static String export(AiLibrary ai)throws IOException{
    var report=json.createObjectNode().put("schema",1).put("deviceModel",Encoder231.MODEL);
    var records=report.putArray("responses");
    for(var row:ai.index.rows("SELECT r.outcome,r.trace,u.provider,u.pending,u.input,u.output FROM df_reply r JOIN ai_usage u USING(request) ORDER BY r.stamp DESC LIMIT 100")){
      JsonNode info=json.readTree((String)row.remove("trace"));
      var out=records.addObject();
      out.setAll((ObjectNode)json.valueToTree(row));
      for(String k:List.of("http","frames","localFrames","overlap","accepted","skipped"))if(info.has(k))out.set(k,info.get(k));
      out.put("httpMs",info.path("cloudEnd").asLong()-info.path("cloudStart").asLong());
      var counts=out.putObject("reasons");
      for(var d:info.path("decisions")){String reason=d.path("reason").asText();counts.put(reason,counts.path(reason).asInt()+1);}
    }
    report.set("issues",json.valueToTree(ai.index.rows("SELECT stage,code,count(*) n FROM df_issue GROUP BY stage,code")));
    return report.toPrettyString();
  }
}