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
  final long rev,ticket;
  final boolean retain;
  boolean protectedReply;
  record Response(int code,JsonNode body){}
  Reply231(AiLibrary ai,long work,long gen,String request,ArrayNode frames){
    this.ai=ai;this.work=work;this.gen=gen;this.request=request;this.frames=frames;
    rev=ai.index.value("SELECT revision FROM df_media WHERE work=?",work);
    synchronized(AiLibrary.LOCK){
      ticket=ai.shared.getLong("rawTicket",0);
      retain=work>0&&ReplyVault.take(ai);
    }
  }
  void mapping(AiRules.Batch batch,boolean adult,int bytes){
    if(work==0||batch==null)return;
    protectedReply=adult;
    trace.put("protected",adult).put("bytes",bytes).put("rules",AiRules.REV);
    trace.set("terms",json.valueToTree(batch.keys));
    trace.set("manifest",frames.deepCopy());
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
    long stamp=System.currentTimeMillis();
    trace.put("http",response.code()).put("cloudStart",started).put("cloudEnd",finished)
        .put("frames",frames.size()).put("retained",false).put("revision",rev);
    boolean trusted=Vision.trusted(answer)&&answer.has(ai.deep?"choices":"output");
    String end=ai.deep?answer.at("/choices/0/finish_reason").asText():answer.path("status").asText();
    trace.put("end",Set.of("stop","completed","length","content_filter","incomplete","failed").contains(end)?end:"unknown");
    String problem=Vision.error(response.code(),answer);
    boolean current=ticket==ai.shared.getLong("rawTicket",0);
    boolean scope=!protectedReply||new Catalog231(ai).allowed(work);
    byte[] sealed=null;
    if(!trusted||response.code()!=200||problem.equals("模型拒绝"))trace.put("storage","来源、拒绝或协议异常，仅留状态");
    else if(!scope||!current||!retain)trace.put("storage","未授权保留原文");
    else {
      var aad=ReplyVault.binding(request,work,gen,ai.provider,rev,stamp);
      sealed=ReplyVault.protect(Vision.content(answer),aad,trace);
    }
    if(!scope){
      trace.remove(List.of("terms","manifest","decisions"));
      trace.put("cleared",true);
    }
    var local=trace.putArray("localTags");
    if(scope)for(var f:vectors)for(var h:f.path("matches"))local.addObject().put("id",f.path("id").asText()).put("tag",h.path("tag").asText());
    ai.index.write("""
        INSERT INTO df_reply SELECT ?,u.work,?,?,?,?,? FROM resources w JOIN ai_usage u ON w.id=u.work
        WHERE u.request=? AND u.work=? AND u.provider=?
        """,request,gen,stamp,sealed==null?"":sealed,trace.toString(),"待校验",request,work,ai.provider);
    if(sealed!=null)ReplyVault.purge(ai.index);
  }
  void finish(String state,ObjectNode result){
    if(work==0)return;
    if(protectedReply&&!ReviewScope.allowed(ai,work)){
      ReplyVault.revoke(ai.index,work);
      return;
    }
    if(result!=null){
      trace.set("decisions",result.path("decisions"));
      trace.put("accepted",result.path("hits").size()).put("skipped",result.path("partial").asInt());
      if(!vectors.isEmpty())result.set("localVectors",vectors);
    }
    ai.index.write("UPDATE df_reply SET trace=?,outcome=? WHERE request=? AND coalesce(json_extract(trace,'$.cleared'),0)=0",trace.toString(),state,request);
  }
  static List<Map<String,Object>> detail(AiLibrary ai,long id)throws IOException{
    return detail(ai,id,0,true);
  }
  static Map<String,Object> saved(AiLibrary ai,long id,String request)throws IOException{
    var list=detail(ai,id,0,true,request);
    if(list.isEmpty())return Map.of();
    var row=list.get(0);
    String raw=(String)row.get("content");
    if(!raw.isEmpty()&&!Boolean.TRUE.equals(row.get("truncated"))){
      var wrapper=json.createObjectNode();
      wrapper.putArray("choices").addObject().putObject("message").put("content",raw);
      try{
        var pretty=Vision.answer(wrapper);
        if(pretty!=null)row.put("pretty",pretty.toPrettyString());
      }catch(IllegalArgumentException|com.fasterxml.jackson.core.JsonProcessingException malformed){
        row.put("formatError","无法格式化，已保留原文");
      }
    }
    return LibraryLock.blocked(ai.context)?Map.of():row;
  }
  static List<Map<String,Object>> detail(AiLibrary ai,long id,int from,boolean showText)throws IOException{
    return detail(ai,id,from,showText,null);
  }
  private static List<Map<String,Object>> detail(AiLibrary ai,long id,int from,boolean showText,String request)throws IOException{
    if(LibraryLock.blocked(ai.context))return List.of();
    ReplyVault.purge(ai.index);
    var rows=ai.index.rows("""
        SELECT r.request,r.work,r.generation,r.stamp,CASE WHEN ? THEN r.content END content,length(r.content) bytes,
               r.trace,r.outcome,u.provider,u.model,u.pending,u.amount,u.input,u.output
        FROM df_reply r JOIN ai_usage u USING(request) WHERE r.work=? AND (? IS NULL OR r.request=?)
        ORDER BY r.stamp DESC,r.rowid DESC LIMIT 12 OFFSET ?
        """,showText?1:0,id,request,request,from);
    var catalog=new Catalog231(ai);
    long rev=ai.index.value("SELECT revision FROM df_media WHERE work=?",id);
    for(var row:rows){
      var info=(ObjectNode)json.readTree((String)row.remove("trace"));
      boolean old=info.path("revision").asLong(-1)!=rev;
      boolean restricted=info.path("protected").asBoolean()||!info.has("revision");
      boolean locked=restricted&&!catalog.allowed(id);
      row.put("old",old);row.put("protected",restricted);row.put("locked",locked);
      row.put("truncated",info.path("truncated").asBoolean());
      row.put("storage",info.path("storage").asText((long)row.get("bytes")==0?"已清理或到期":"保存在本机"));
      String text=!locked&&showText?ReplyVault.open(row,info):"";
      row.put("content",text);
      var labels=new LinkedHashSet<String>();
      for(var local:info.path("localTags"))labels.add(local.path("tag").asText());
      row.put("local",locked?"":String.join("、",labels));
      row.put("overlap",info.path("overlap").asLong());row.put("localFrames",info.path("localFrames").asInt());
      var decisions=new LinkedHashSet<String>();
      for(var d:info.path("decisions"))decisions.add(d.path("tag").asText()+" · "+d.path("reason").asText()+" "+d.path("frames").toString());
      row.put("why",locked?"复核范围已关闭":String.join("\n",decisions));
      row.put("frames",info.path("frames").asInt());
      row.put("scope",info.path("terms").size());
      row.put("rules",info.path("rules").asText("历史版本"));
    }
    return LibraryLock.blocked(ai.context)?List.of():rows;
  }
  static String explain(AiLibrary ai,long id,String request,String raw)throws IOException{
    if(LibraryLock.blocked(ai.context))return "请先解锁";
    var key=AiRules.canonical(raw,ai.vocab.path("别名"));
    if(key.isEmpty())return "请输入要查询的词";
    var db=ai.index;
    var lines=new LinkedHashSet<String>();
    boolean restricted="adult".equals(ai.book().rules.path(key).path("mode").asText());
    if(restricted&&!new Catalog231(ai).allowed(id))return "需要先确认复核范围";
    if(request.isEmpty()){
      var rule=ai.book().rules.path(key);
      boolean configured=!rule.isMissingNode()&&!ai.book().disabled.contains(key);
      boolean supported=configured&&Encoder231.supports(ai.context,key);
      if(!configured)lines.add("词库中未配置此词或已停用");
      else if(!supported)lines.add("本机模型不支持直接识别此词，可手动标注");
      boolean traced=false;
      var profiles=db.rows("SELECT features FROM df_profile WHERE work=?",id);
      for(var row:profiles){
        var data=json.readTree((String)row.get("features"));
        lines.add("本机 · "+data.path("pipeline").asText(data.path("encoder").asText("旧版"))+" · "+data.path("vectors").size()+" 帧");
        for(var f:data.path("vectors")){
          String anchor="第"+(f.path("slot").asInt()+1)+"项"+(f.path("ms").asLong(-1)<0?"":" "+f.path("ms").asLong()+" 毫秒");
          if(f.path("localRetry").asBoolean())lines.add(anchor+" · 分割失败，已保留全图结果，可重试局部");
          for(var path:List.of("matches","decisions"))for(var tag:f.path(path)){
            String name=tag.path("tag").asText();
            if(!key.equals(name)&&!key.equals(AiRules.PARENT.get(name)))continue;
            traced=true;
            String reason=tag.path("why").asText(AiRules.weak(f.path("track").asText())?"预览依据，不自动确认":"模型命中");
            lines.add(anchor+" · "+name+" · "+tag.path("model").asText()+" "+tag.path("scope").asText()+" · "+reason+
                String.format(Locale.ROOT," · 余弦 %.3f · 对照差 %+.3f",tag.path("cos").asDouble(),tag.path("margin").asDouble()));
          }
        }
        if(data.has("sequence")&&(key.equals("手势舞")||key.equals("舞蹈"))){
          var seq=data.path("sequence");traced=true;
          if(!seq.has("tag"))lines.add(seq.path("why").asText("连续动作证据不足"));
          else for(var vote:Movement240.all(seq)){
            String label=vote.path("tag").asText();
            if(!key.equals(label)&&!key.equals(AiRules.PARENT.get(label)))continue;
            lines.add("连续动作 · 第"+(1+vote.path("slot").asInt())+"项 · "+label+" · "+vote.path("ms").asLong()+" 至 "+vote.path("end").asLong()+" 毫秒");
          }
        }
      }
      for(var row:db.rows("SELECT status FROM ai_state WHERE work=? AND provider='本机' AND status NOT IN ('完成','部分完成')",id))
        lines.add("最近本机任务 · "+row.get("status"));
      if(profiles.isEmpty())lines.add("尚未取得可判定的本机画面");
      else if(supported&&!traced)lines.add("画面证据不足，未命中此词");
    }else{
      var rows=db.rows("SELECT trace FROM df_reply WHERE request=? AND work=?",request,id);
      if(rows.isEmpty())return "此批暂无记录";
      var data=json.readTree((String)rows.get(0).get("trace"));
      if(data.path("protected").asBoolean()&&!new Catalog231(ai).allowed(id))return "复核范围已关闭";
      boolean observed=Observe241.REV.equals(data.path("protocol").asText());
      if(!data.has("terms")&&!observed)return "历史范围无法还原";
      boolean sent=false;
      for(var t:data.path("terms"))if(t.asText().equals(key))sent=true;
      for(var entry:data.path("decisions"))if(key.equals(entry.path("tag").asText()))
        lines.add(observed?entry.path("frame").asText("整段")+" · "+Observe241.REV+
            (entry.has("confidence")?" · 置信度 "+entry.get("confidence"):"")+
            " · 阈值 "+entry.path("threshold").asText("—")+
            (entry.has("signals")?" · 命中信号 "+entry.get("signals"):"")+" · "+entry.path("reason").asText():
            entry.path("frames").toString()+" · "+entry.path("reason").asText());
      if(observed&&lines.isEmpty())lines.add("本批仅提取可见特征，未满足该词的本地映射条件");
      if(lines.isEmpty())lines.add(sent?(data.has("decisions")?"列入范围，模型没有报此词":"已列入范围，尚无可解析结果"):"本批没有发送此词");
      if(data.path("revision").asLong(-1)!=db.value("SELECT revision FROM df_media WHERE work=?",id))return "旧媒体版本，不参与当前结果\n"+String.join("\n",lines);
    }
    if(db.value("SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual=-1",id,key)>0)lines.add("人工已排除");
    else {
      var bind=new ArrayList<Object>();bind.add(id);
      var condition=AiIndex.condition(List.of(key),bind);
      var matches=db.rows("SELECT DISTINCT h.manual,h.tag FROM ai_hit h WHERE h.work=? AND ("+condition+") AND "+AiIndex.ACTIVE,bind.toArray());
      for(var row:matches)if(((Number)row.get("manual")).longValue()==1)lines.add("人工已确认 · "+row.get("tag"));
      lines.add(matches.isEmpty()?"未作为正式标签入库":"已入库，可按此标签检索");
    }
    return LibraryLock.blocked(ai.context)?"请先解锁":String.join("\n",lines);
  }

  static String reparse(AiLibrary ai,long work,String key)throws IOException{
    if(LibraryLock.blocked(ai.context))return "请先解锁";
    var db=ai.index;
    ReplyVault.purge(db);
    var rows=db.rows("""
      SELECT r.*,u.provider FROM df_reply r JOIN ai_usage u USING(request)
       JOIN ai_state s ON s.work=r.work AND s.generation=r.generation AND s.provider=u.provider
       WHERE r.work=? AND r.request=? AND u.pending=0 AND length(r.content)>0
       AND s.status NOT IN ('已取消','已忽略','分析中','提取中','模型拒绝','待分析',?)
       AND json_extract(r.trace,'$.revision')=coalesce((SELECT revision FROM df_media WHERE work=s.work),0)
       """,work,key,AiIndex.UNKNOWN);
    if(rows.size()!=1)return "没有与当前任务匹配且可重读的回答";
    var row=rows.get(0);
    var info=(ObjectNode)json.readTree((String)row.get("trace"));
    if(info.path("truncated").asBoolean()||info.path("http").asInt()!=200||
          !Set.of("stop","completed").contains(info.path("end").asText())||!info.path("manifest").isArray())return "该回答不完整，不能重放";
    if(info.path("protected").asBoolean())return "受保护的回答只供人工查看";
    var text=ReplyVault.open(row,info);
    if(text.isEmpty())return "回答不可读取";
    var wrapper=json.createObjectNode();
    wrapper.putArray("choices").addObject().putObject("message").put("content",text);
    var frames=(ArrayNode)info.get("manifest");
    var batch=ai.book().new Batch(frames,false);
    var permitted=new HashSet<>(batch.keys.values());
    batch.keys.clear();
    info.path("terms").fields().forEachRemaining(e->{if(permitted.contains(e.getValue().asText()))batch.keys.put(e.getKey(),e.getValue().asText());});
    var points=new HashMap<String,String>();
    for(var frame:frames)if(frame.has("point"))points.put(frame.path("id").asText(),frame.path("point").asText());
    if(points.size()!=frames.size())return "缺少原画面对应关系";
    ObjectNode decoded;
    try{
      var data=Vision.answer(wrapper);
      if(Observe241.REV.equals(info.path("protocol").asText())){
        var facts=Observe241.unpack(data,ai.asset("frames241.json"),frames.size());
        decoded=Observe241.map(facts,frames,ai.book(),ai.vocab.path("别名"),false,false,Observe241.floors(ai));
      }else decoded=batch.decode(data,false);
      if(Observe241.skip(decoded)){ReviewScope.stop(db,work);return Observe241.STOP;}
    }
    catch(IllegalArgumentException|com.fasterxml.jackson.core.JsonProcessingException e){return "回答格式仍不符合要求，未重新请求";}
    int saved=db.db.runInTransaction(()->{
      if(LibraryLock.blocked(ai.context)||db.value("""
          SELECT 1 FROM df_reply r JOIN ai_usage u USING(request) JOIN ai_state s
          ON s.work=r.work AND s.generation=r.generation AND s.provider=u.provider
          WHERE r.request=? AND length(r.content)>0 AND s.status NOT IN ('已取消','已忽略','分析中','提取中','模型拒绝','待分析',?)
          AND coalesce((SELECT revision FROM df_media WHERE work=s.work),0)=?
          """,key,AiIndex.UNKNOWN,info.path("revision").asLong())==0)return -1;
      int n=AnalysisJob.Batch.insertChecked(db,work,AiLibrary.DS.equals(row.get("provider")),points,decoded);
      info.set("decisions",decoded.path("decisions"));
      info.put("parsedAt",System.currentTimeMillis()).put("accepted",n).put("skipped",decoded.path("partial").asInt());
      db.write("UPDATE df_reply SET trace=?,outcome='已在本地复核' WHERE request=?",info.toString(),key);
      return n;
    });
    return saved<0?"任务已变化":"本机复核 "+saved+" 条证据，未联网";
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
