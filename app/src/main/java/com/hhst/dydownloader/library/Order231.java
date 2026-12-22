package com.hhst.dydownloader.library;

import io.flutter.plugin.common.MethodCall;
import java.io.IOException;
import java.util.*;
import java.math.BigDecimal;
import static com.hhst.dydownloader.library.Vision.json;

/** Admission and re-authorization share one census. No credential, upload, or JobScheduler call during a quote. */
final class Order231 {
  final AiLibrary ai;
  final AiIndex db;
  Order231(AiLibrary ai){this.ai=ai;db=ai.index;}
  static final String CENSUS="""
    SELECT w.id,w.kind,w.savedAt,w.sizeBytes,coalesce(m.revision,0) rev,s.generation,s.provider,s.target,s.status,
      CASE
       WHEN NOT ("""+Device231.SAFE+"""
       ) THEN '已隔离'
       WHEN EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=w.id AND u.pending=1) OR s.status LIKE '请求结果未知%' THEN '待核账'
       WHEN s.status='模型拒绝' THEN '模型拒绝'
       WHEN s.status IN ('提取中','分析中','待分析','限流') THEN '进行中'
       WHEN s.status='完成' AND s.provider='本机' AND coalesce(t.verify,0)=0
        AND EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.frame LIKE 'local:%'
          AND NOT EXISTS(SELECT 1 FROM ai_hit x WHERE x.work=w.id AND x.tag=h.tag AND x.manual=-1))
        AND NOT EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=w.id) THEN '本机已识别'
       WHEN s.status IN ('完成','已忽略') THEN s.status
       WHEN t.verify=1 THEN '验证保留'
       WHEN s.status IN ('信息不足','响应格式不符','输出截断') THEN '需处理'
       WHEN s.status='部分完成' OR coalesce(s.checkpoint,'')<>'' THEN '待补齐'
       WHEN s.status='已取消' THEN '上次取消'
       WHEN t.done=0 THEN '正在练习'
       WHEN t.done=1 OR EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.manual<>0) THEN '已标注'
       WHEN s.status IS NULL THEN '未处理'
       WHEN s.status='旧队列待报价' THEN '旧队列'
       ELSE '需处理' END bucket
    FROM library_works w LEFT JOIN ai_state s ON s.work=w.id LEFT JOIN df_training t ON t.work=w.id
    LEFT JOIN df_media m ON m.work=w.id ORDER BY w.savedAt DESC,w.id DESC
    """;
  record Scope(String range,String kind,int limit,boolean local,Set<Long> only){}
  static Scope scope(MethodCall c){
    var only=new LinkedHashSet<Long>();
    if(c.argument("only") instanceof List<?> list)for(var x:list)only.add(((Number)x).longValue());
    return new Scope(Objects.toString(c.argument("range"),"未处理"),Objects.toString(c.argument("type"),"全部"),
        c.argument("limit") instanceof Number n?n.intValue():20,!Boolean.FALSE.equals(c.argument("local")),only);
  }
  record Pick(List<Long> ids,Map<String,Integer> counts,String revision){}
  Pick select(Scope choice){
    var counts=new LinkedHashMap<String,Integer>();var ids=new ArrayList<Long>();var stamp=new StringBuilder();
    for(var row:db.rows(CENSUS)){
      long id=(long)row.get("id");String kind=(String)row.get("kind"),bucket=(String)row.get("bucket");
      if(!choice.only.isEmpty()&&!choice.only.contains(id))continue;
      if(!switch(choice.kind){case "视频"->kind.equals("video");case "实况"->Set.of("live","liveAlbum","mixed").contains(kind);
        case "图片"->Set.of("image","album","mixed","photo").contains(kind);default->true;})continue;
      if(!choice.local&&Set.of("旧队列","上次取消","待补齐").contains(bucket)&&(!ai.provider.equals(row.get("provider"))||!ai.model().equals(row.get("target"))))bucket="请切回原服务和模型";
      if(bucket.equals("待补齐")&&db.value("SELECT 1 FROM ai_state WHERE work=? AND checkpoint<>'' AND (json_array_length(json_extract(checkpoint,'$.missing'))>0 OR status='已取消')",id)==0)bucket="需处理";
      if(choice.local&&bucket.equals("本机已识别"))bucket="完成";
      if(choice.local&&bucket.equals("需处理")&&Set.of("信息不足","输出截断","响应格式不符","文件不可用","无法解码画面","本地文件不可访问","空白画面，未提交").contains(row.get("status")))bucket="本机补救";
      if(choice.local&&bucket.equals("完成")&&!Device231.LOCAL.equals(row.get("provider")))bucket="补本机特征";
      counts.merge(bucket,1,Integer::sum);
      if(!bucket.equals(choice.range)||!Set.of("上次取消","未处理","旧队列","已标注","待补齐","本机补救","补本机特征","本机已识别").contains(bucket)||choice.limit>0&&ids.size()>=choice.limit)continue;
      ids.add(id);stamp.append(id).append('/').append(row.get("generation")).append('/').append(row.get("rev")).append('/').append(row.get("sizeBytes")).append(';');
    }
    String revision=stamp+choice.toString()+ai.version()+"/"+ai.budget("batch")+"/"+ai.budget("day")+"/"+ai.budget("month")+"/"+ai.budget("single")+"/"+new Quote23(ai).parameters();
    return new Pick(ids,counts,UUID.nameUUIDFromBytes(revision.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
  }
  Map<String,Object> preview(Scope scope)throws IOException{
    var p=select(scope);
    var m=new HashMap<String,Object>();
    if(!scope.local&&!p.ids.isEmpty())m.putAll(new Quote23(ai).quote(0,false,false,p.ids));
    else{m.put("ids",p.ids);m.put("can",p.ids.size());}
    m.put("buckets",p.counts);m.put("stamp",p.revision);m.put("ready",scope.local?Encoder231.installed(ai.context):ai.enabled());
    m.put("paused",scope.local?ai.shared.getBoolean("devicePause",false):ai.prefs.getBoolean("paused",false));
    return m;
  }
  String submit(Scope scope,List<Long> ids,String stamp)throws IOException{
    if(ids.isEmpty()||LibraryLock.blocked(ai.context))return "无可授权作品或媒体库已锁";
    var q=preview(scope);
    if(!Boolean.TRUE.equals(q.get("ready")))return scope.local?"本机模型未就绪":"请先开启所选云端服务";
    if(!stamp.equals(q.get("stamp"))||!ids.equals(q.get("ids")))return "范围已改变，请重新报价";
    if((int)q.get("can")<ids.size())return "超出可用预算，请调整数量";
    String provider=scope.local?Device231.LOCAL:ai.provider, target=scope.local?Encoder231.MODEL:ai.model();
    var params=new Quote23(ai).parameters();long epoch=System.nanoTime();
    String ticket=UUID.randomUUID().toString();
    if(scope.local)ai.shared.edit().putBoolean("deviceWork",true).commit();
    boolean ok=db.db.runInTransaction(()->{
      if(!stamp.equals(select(scope).revision))return false;
      double cap=scope.local?0:Math.min(ai.budget("batch"),((Number)q.get("upper")).doubleValue());
      db.write("INSERT INTO df_consent VALUES(?,?,?,?,?,?)",ticket,System.currentTimeMillis(),provider,target,BigDecimal.valueOf(cap).toPlainString(),json.valueToTree(ids).toString());
      for(long id:ids){
        db.write(AiIndex.INSERT+"id=?",epoch,1,provider,target,id);
        db.write("UPDATE ai_state SET generation=?,history=1,provider=?,target=?,tries=0,status='待分析',checkpoint=CASE WHEN ?=1 THEN checkpoint ELSE '' END WHERE work=?",epoch,provider,target,scope.range.equals("待补齐")&&!scope.local?1:0,id);
        db.write("INSERT OR REPLACE INTO df_order VALUES(?,?,?,?,?)",id,epoch,ticket,params,cap);
      }
      return true;
    });
    if(!ok)return "范围已改变，请重新报价";
    if(scope.local)Training23.schedule(ai.context,0);else AnalysisJob.reconcile(ai.context);
    return "已加入 "+ids.size()+" 件 · "+(Boolean.TRUE.equals(q.get("paused"))?"已暂停，请继续":scope.local?"本机免费整理":new Queue23(ai).condition());
  }
}
