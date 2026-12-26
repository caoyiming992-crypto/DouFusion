package com.hhst.dydownloader.library;

import android.os.Build;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import static com.hhst.dydownloader.library.Vision.json;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only selected numeric fields and closed sets may cross the archive boundary. */
final class Diagnostics240 {
  private Diagnostics240(){}
  private static final Set<String> STATUS=Set.of("待分析","分析中","提取中","手动设置","完成","部分完成","已取消","已忽略","旧队列待报价","模型拒绝",
      AiLibrary.LIMIT,AiIndex.UNKNOWN,"响应格式不符","无可用画面","输出截断","信息不足","素材已变化，请重新复核","限流","已暂停","服务异常","历史记录无法还原");
  private static final Set<String> STAGE=Set.of("发现","等待","需处理","时间片结束","提取中","解码完成","本机推理","特征已提取","写入","提交","本批已保存","已跳过","云端分析","领取","已接收");
  private static final Set<String> WHY=Set.of("下载优先","用户已暂停","任务已让行","新作优先","等待媒体库解锁","等待设备解锁","等待充电","等待非计费网络","等待网络","等待设备降温","系统尚未启动，原因待查","系统拒绝调度，请恢复队列","内存紧张","电量不足","等待时段");
  private static final Set<String> REASONS=Set.of("不在本批允许词表","无画面引用","无可核实依据","证据类型或观察信号不符","结构缺失或不规范","手势编排需要同一视频连续画面",
      "依据否定或不确定","判定非肯定或同画面存在冲突","画面编号重复或不属于本批","轨道、主体或顺序不符","有效画面不足","排除冲突画面后缺少证据","仅建议，待人工确认","证据通过");
  static String code(Object tag,Set<String> valid){
    String value=Objects.toString(tag,"");
    return valid.contains(value)?value:value.isEmpty()?"":"其他";
  }
  private static String lane(Object s){return code(s,Set.of(AiLibrary.OPEN,AiLibrary.DS,"本机","学习","标题","云端"));}
  private static void numbers(ObjectNode row,Map<String,Object> values,String... names){
    for(var name:names)if(values.get(name) instanceof Number n)row.set(name,json.valueToTree(n));
  }
  private static String number(String name,String prefix){
    return name.startsWith(prefix)&&name.substring(prefix.length()).matches("[0-9]{1,6}")?name:"?";
  }
  // Only quote structural fields with a closed vocabulary, after preview.
  static String snippet(AiLibrary ai,long work,String request)throws IOException{
    if(work<=0||LibraryLock.blocked(ai.context))return "";
    ReplyVault.purge(ai.index);
    var rows=ai.index.rows("""
      SELECT r.work,r.request,r.generation,u.provider,r.stamp,r.trace,r.content
      FROM df_reply r JOIN ai_usage u USING(request)
      WHERE r.work=? AND r.request=? AND length(r.content)>0 AND json_extract(r.trace,'$.protected')=0
      AND json_extract(r.trace,'$.revision')=coalesce((SELECT revision FROM df_media WHERE work=r.work),0)
      AND NOT EXISTS(SELECT 1 FROM df_scope s WHERE s.work=r.work)
      AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=r.work AND h.tag='限制展示')
      """,work,request);
    if(rows.size()!=1)return "";
    var r=rows.get(0);var info=(ObjectNode)json.readTree((String)r.get("trace"));
    if(info.path("truncated").asBoolean())return "";
    var response=ReplyVault.open(r,info);
    if(response.isEmpty())return "";
    var wrapper=json.createObjectNode();
    wrapper.putArray("choices").addObject().putObject("message").put("content",response);
    JsonNode body;
    try{body=Vision.answer(wrapper);}catch(IllegalArgumentException|com.fasterxml.jackson.core.JsonProcessingException malformed){return "";}
    if(!body.path("hits").isArray())return "";
    var safe=json.createObjectNode().put("summary","[已省略正文]");
    var hits=safe.putArray("hits");
    for(var h:body.path("hits")){
      String id=number(h.path("tag").asText(),"r");
      if(!info.path("terms").has(id))continue;
      var row=hits.addObject().put("tag",id).put("verdict",code(h.path("verdict").asText(),Set.of("present","absent","uncertain","not_observable")))
          .put("evidenceKind",code(h.path("evidenceKind").asText(),Set.of("single","sequence")));
      var refs=row.putArray("frames");
      for(var ref:h.path("frames"))refs.add(number(ref.asText(),"f"));
    }
    return safe.toPrettyString();
  }
  private static void entry(ZipOutputStream zip,String name,String text)throws IOException{
    zip.putNextEntry(new ZipEntry(name));zip.write(text.getBytes(UTF_8));zip.closeEntry();
  }
  private static void line(ZipOutputStream zip,ObjectNode row)throws IOException{
    zip.write(json.writeValueAsBytes(row));zip.write('\n');
  }
  private static final String STATUS_FILTER="""
    WHERE r.work IN (
      SELECT work FROM df_run WHERE status IN ('完成','部分完成') ORDER BY changed DESC LIMIT 1)
       OR r.work IN (SELECT work FROM df_run WHERE status NOT IN ('完成','部分完成','已取消','已忽略','手动设置')
            ORDER BY changed DESC LIMIT 1)
    """;
  static void pack(AiLibrary ai,OutputStream stream,String mode,long id,String batch,String request,String confirmed)throws IOException{
    if(LibraryLock.blocked(ai.context))throw new IOException("请先解锁");
    String slice=switch(mode){
      case "work" -> "WHERE r.work=?";
      case "batch" -> "WHERE EXISTS(SELECT 1 FROM df_order o WHERE o.work=r.work AND o.generation=r.generation AND o.scope=?)";
      case "waiting" -> "WHERE r.provider='本机' AND r.status IN ('待分析','提取中','分析中')";
      case "pair" -> STATUS_FILTER;
      default -> "WHERE r.rowid IN(SELECT rowid FROM df_run ORDER BY changed DESC LIMIT 100)";
    };
    Object[] args=switch(mode){case "work" -> new Object[]{id};case "batch" -> new Object[]{batch};default -> new Object[0];};
    var db=ai.index;
    var index=new HashMap<Long,String>();
    try(var zip=new ZipOutputStream(stream)){
      zip.setLevel(2);
      entry(zip,"说明.txt","DouFusion 离线诊断\n执行 python -I replay.py 即可按匿名编号查看各路进度，用量与逐项过滤计数。\n"+
          "当前版本采用毫秒。created 至 ended 是开机单调时钟，heartbeat、changed 是本地时间戳。0 表示无观测。没有画面与原文，不能重建模型的视觉判定。\n");
      entry(zip,"replay.py","""
        import json, pathlib, collections
        p=pathlib.Path(__file__).parent
        def lines(name):
            with (p/name).open(encoding="utf8") as f:
                for line in f:
                    yield json.loads(line)
        print(json.loads((p/"context.json").read_text(encoding="utf8")))
        calls=collections.defaultdict(list)
        for row in lines("responses.jsonl"):
            calls[row["sample"]].append(row)
        status=collections.Counter()
        for task in lines("runs.jsonl"):
            lane=task["lane"]
            status[lane,task["status"]]+=1
            print(task)
            for call in calls.get(task["sample"],[]):
                print(" response",call)
        print("counts",dict(status))
        """);
      String version;
      try{version=ai.context.getPackageManager().getPackageInfo(ai.context.getPackageName(),0).versionName;}
      catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IOException("读取应用版本失败",e);}
      var meta=json.createObjectNode().put("schema",2).put("app",version)
          .put("sdk",Build.VERSION.SDK_INT).put("ramClass",ai.context.getSystemService(android.app.ActivityManager.class).getMemoryClass())
          .put("engine",GarmentVision.PIPELINE).put("rules",AiRules.REV);
      var jobs=meta.putArray("scheduler");
      for(var stat:db.rows("SELECT * FROM df_scheduler")){
        var job=jobs.addObject().put("lane",lane(stat.get("lane"))).put("stage",code(stat.get("stage"),STAGE)).put("reason",code(stat.get("reason"),WHY));
        numbers(job,stat,"stamp","wake");
      }
      entry(zip,"context.json",meta.toString());
      zip.putNextEntry(new ZipEntry("runs.jsonl"));
      var runs=db.rows("SELECT r.*,(SELECT count(distinct h.tag) FROM ai_hit h WHERE h.work=r.work AND "+AiIndex.ACTIVE+") AS visible FROM df_run r "+slice+" ORDER BY r.changed DESC",args);
      for(var task:runs){
        long work=(long)task.get("work");
        String status=code(task.get("status"),STATUS);
        var r=json.createObjectNode().put("sample",index.computeIfAbsent(work,x->UUID.randomUUID().toString()))
            .put("lane",lane(task.get("provider"))).put("status",status)
            .put("stage",code(task.get("stage"),STAGE)).put("reason",code(task.get("reason"),WHY));
        numbers(r,task,"created","started","decoded","infer","inferred","ended","frames","heartbeat","changed","wake","attempt","visible");
        line(zip,r);
      }
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("responses.jsonl"));
      var keys=new ArrayList<>(index.keySet());
      for(int start=0;start<keys.size();start+=64){
        if(LibraryLock.blocked(ai.context))throw new IOException("已锁定");
        var part=keys.subList(start,Math.min(start+64,keys.size()));
        String query="SELECT u.work,u.provider,u.stamp,u.pending,u.input,u.output,u.cached,u.amount,r.trace FROM ai_usage u LEFT JOIN df_reply r USING(request) WHERE u.work IN ("+AiIndex.marks(part.size())+")";
        var params=new ArrayList<Object>(part);
        if(mode.equals("batch")){
          // A work may have many orders. A receipt without a generation cannot be attributed.
          query+=" AND EXISTS(SELECT 1 FROM df_order o WHERE o.work=u.work AND o.generation=r.generation AND o.scope=?)";
          params.add(batch);
        }
        for(var row:db.rows(query,params.toArray())){
          var safe=json.createObjectNode().put("sample",index.get((long)row.get("work"))).put("lane",lane(row.get("provider")));
          numbers(safe,row,"stamp","pending","input","output","cached","amount");
          var trace=json.readTree(Objects.toString(row.get("trace"),"{}"));
          for(String k:List.of("bytes","frames","localFrames","overlap","cloudStart","cloudEnd","http","accepted","skipped"))
            if(trace.path(k).isNumber())safe.set(k,trace.path(k));
          safe.put("termCount",trace.path("terms").size());
          var why=safe.putObject("reasons");
          for(var decision:trace.path("decisions")){
            String reason=code(decision.path("reason").asText(),REASONS);why.put(reason,why.path(reason).asInt()+1);
          }
          line(zip,safe);
        }
      }
      zip.closeEntry();
      if(!confirmed.isEmpty()){
        if(!mode.equals("work")||!confirmed.equals(snippet(ai,id,request)))throw new IOException("脱敏预览已变化");
        entry(zip,"approved.json",confirmed);
      }
    }
  }
}
