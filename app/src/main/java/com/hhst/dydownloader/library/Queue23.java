package com.hhst.dydownloader.library;

import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.time.Instant;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.*;

final class Queue23 {
  final AiLibrary ai;
  final AiIndex db;
  Queue23(AiLibrary ai){this.ai=ai;db=ai.index;}
  static final String HELD="旧队列待报价";
  static final List<String> FOCUS=List.of("私人审美","穿搭","表演风格","动作","造型反差","配饰","拍摄方式","场景");
  List<String> focus(){
    var set=ai.shared.getStringSet("focus",Set.of("私人审美","穿搭","表演风格","造型反差"));
    return FOCUS.stream().filter(set::contains).toList();
  }
  String condition(){return condition(true);}
  String condition(boolean batch){
    var p=ai.prefs;
    if(!ai.enabled())return "先配置当前服务并开启 AI";
    if(p.getBoolean("paused",false))return "用户暂停 · 关闭暂停开关可继续";
    String reason=hold(batch,conditions());
    if(!reason.isEmpty())return reason;
    if(db.value("SELECT count(*) FROM ai_state WHERE provider=? AND status=?",ai.provider,AiLibrary.LIMIT)>0)return "已达预算 · 调整后重新报价";
    return "等待系统调度";
  }
  record Conditions(boolean foreground,boolean locked,boolean busy,boolean deviceLock,
                    int heat,boolean charging,int level,boolean connected,boolean wifi,boolean metered,Instant now){}
  Conditions conditions(){
    var c=ai.context;
    var bat=c.getSystemService(BatteryManager.class);
    var network=c.getSystemService(ConnectivityManager.class);
    var caps=network.getNetworkCapabilities(network.getActiveNetwork());
    boolean charging=bat.isCharging();
    return new Conditions(AnalysisJob.foreground(),LibraryLock.blocked(c),db.busy(),
        c.getSystemService(android.app.KeyguardManager.class).isDeviceLocked(),
        c.getSystemService(PowerManager.class).getCurrentThermalStatus(),charging,
        charging?-1:bat.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
        caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        caps==null||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),Instant.now());
  }
  // Progress and the actual send guard must agree even if the network changes after dispatch.
  String hold(boolean batch,Conditions now){
    var p=ai.prefs;
    if(!now.foreground&&!p.getBoolean("background",true))return "等待回到应用";
    if(now.locked)return "等待媒体库解锁";
    if(now.busy)return "下载优先";
    if(now.deviceLock)return "等待设备解锁";
    if(now.heat>=PowerManager.THERMAL_STATUS_MODERATE)return "等待降温";
    if(!now.charging&&now.level>=0&&now.level<=15)return "等待电量恢复";
    if(batch&&!now.charging&&p.getBoolean("charging",true))return "等待充电";
    if(!now.connected)return "等待联网";
    if(batch&&p.getBoolean("wifi",false)&&!now.wifi)return "等待 Wi-Fi";
    if(now.metered&&(!p.getBoolean("mobile",false)||batch&&p.getBoolean("unmetered",true)))return "等待非计费网络";
    if(batch&&ai.deep&&p.getBoolean("idle",false)&&peak(now.now))return "等待优惠时段";
    return "";
  }
  void describe(Map<String,Object> settings){
    settings.put("focus",focus());
    long total=db.value("SELECT count(*) FROM library_works w WHERE "+AiIndex.QUOTABLE);
    long held=db.value("SELECT count(*) FROM ai_state WHERE status=?",HELD);
    var queue=db.rows("SELECT work,status,provider,target,history FROM ai_state WHERE provider<>'本机' AND status IN ('分析中','提取中','限流','待分析') ORDER BY status IN ('分析中','提取中') DESC,history,work DESC");
    long waiting=queue.stream().filter(q->ai.provider.equals(q.get("provider"))&&ai.model().equals(q.get("target"))).count();
    String progress=held>0?"旧队列 "+held+" 件待重新授权。":"";
    long mismatch=queue.size()-waiting;
    if(mismatch>0)progress+=mismatch+" 件服务商或模型不一致，请切回原配置。";
    if(waiting>0){
      var w=queue.stream().filter(q->ai.provider.equals(q.get("provider"))&&ai.model().equals(q.get("target"))).findFirst().get();
      progress+=waiting+" 件在队 · #"+w.get("work")+" "+w.get("status")+" · "+
        (Set.of("分析中","提取中").contains(w.get("status"))?"处理中":condition((long)w.get("history")==1));
    }
    settings.put("remaining",total);settings.put("held",held);settings.put("waiting",waiting);
    settings.put("progress",progress);
    double spent=((Number)((Map<?,?>)settings.get("today")).get("amount")).doubleValue();
    var costs=db.rows("SELECT sum(amount) spent,count(DISTINCT work) n FROM ai_usage WHERE pending=0 AND provider=? AND work>0",ai.provider).get(0);
    settings.put("avg",((Number)Objects.requireNonNullElse(costs.get("spent"),0)).doubleValue()/Math.max(1,(long)costs.get("n")));
    settings.put("spent",spent);
    settings.put("seconds",db.value("SELECT coalesce(avg(ms),0) FROM df_elapsed")*waiting/1000);
  }
  String submit(List<Long> ids,long epoch,String params){
    String scope=UUID.randomUUID().toString();
    int[] n=new int[3];
    db.db.runInTransaction(()->{
      for(long id:new LinkedHashSet<>(ids)){
        db.write(AiIndex.INSERT+AiIndex.UNMARKED+" AND id=?",epoch,1,ai.provider,ai.model(),id);
        if(db.value("SELECT changes()")==0){
          db.write("UPDATE ai_state SET generation=?,status='待分析',checkpoint='',tries=0 WHERE work=? AND history=1 AND status=? AND provider=? AND target=? AND work IN(SELECT id FROM library_works w WHERE "+AiIndex.UNMARKED+")",epoch,id,HELD,ai.provider,ai.model());
          if(db.value("SELECT changes()")==0){
            if(db.value("SELECT count(*) FROM ai_state WHERE work=? AND status IN ('待分析','提取中','分析中','限流')",id)>0)n[1]++;
            continue;
          }
          n[2]++;
        }else n[0]++;
        db.write("INSERT OR REPLACE INTO df_order VALUES(?,?,?,?,?)",id,epoch,scope,params,ai.budget("batch"));
      }
    });
    AnalysisJob.reconcile(ai.context);
    return "新增 "+n[0]+" 件 · 原已排队 "+n[1]+" 件 · 已授权旧队列 "+n[2]+" 件 · 未变更 "+(ids.size()-n[0]-n[1]-n[2])+" 件。"+condition()+"。返回查看进度，配置不一致请切换后再报价。";
  }
  static String stage(String reason){
    if(reason.contains("预算"))return "预算限制";
    if(reason.contains("额度"))return "额度";
    if(reason.contains("密钥"))return "密钥";
    if(reason.contains("权限"))return "权限";
    if(reason.contains("限流"))return "限流";
    if(reason.contains("解码"))return "解码";
    if(reason.contains("编码"))return "图片编码";
    if(reason.contains("文件")||reason.contains("原件"))return "读取";
    if(reason.contains("数据库"))return "数据库写入";
    if(reason.contains("拒绝"))return "模型拒绝";
    if(reason.contains("截断"))return "输出截断";
    if(reason.contains("格式"))return "响应格式";
    if(reason.contains("网络")||reason.contains("HTTP"))return "网络";
    if(reason.equals(AiIndex.UNKNOWN))return "结果未知";
    return "抽帧与校验";
  }
  void failure(long work,long gen,String reason,String code,int finished,String range){
    String stage=code.equals("TIMEOUT")?"超时":code.equals("NETWORK")?"网络":stage(reason);
    boolean pending=db.value("SELECT 1 FROM ai_usage WHERE work=? AND provider=? AND pending=1",work,ai.provider)>0;
    String hint=pending?"先核对服务商账单，避免重复扣费":switch(stage){
      case "额度","预算限制","密钥","限流"->"检查余额、预算、密钥或等待限流解除";
      case "读取","权限","图片编码","解码","抽帧与校验"->"检查本地原件和授权，必要时重新关联";
      case "模型拒绝"->"停止重试，检查分析范围";
      case "输出截断","响应格式"->"核对模型能力，减少画面数后手动复核";
      default->"检查系统状态和服务配置后手动确认";
    };
    if(Set.of("输出截断","响应格式不符","信息不足","模型拒绝").contains(reason)||code.startsWith("BILLED_")){
      range="不自动重发";
      hint=switch(code){
        case "BILLED_CHANGED"->"已结算后授权或配置发生变化，未采用迟到结果，不会自动重发";
        case "JSON_INVALID"->"服务返回的 JSON 不完整，已停止重发。可在本机免费整理";
        case "CONTENT_STRUCTURE"->"回包未包含可用的描述或标签字段，已停止重发";
        case "EMPTY_RESULT"->"服务未给出可保存的内容，可查看原画面或改用本机整理";
        default->"已保留已有结果，请先核对用量。不会自动重复提交";
      };
    }
    db.write("INSERT OR REPLACE INTO df_issue VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",work,gen,ai.provider,ai.model(),stage,code,reason,System.currentTimeMillis(),finished,pending?"禁止自动重发":range,pending?"待核账":db.value("SELECT 1 FROM ai_usage WHERE work=? AND provider=? AND pending=0",work,ai.provider)>0?"有已结算调用，详见用量":"未记录用量",hint);
  }
  static final String CLOUD_FRAME = "frame NOT GLOB 'rule:*' AND frame NOT IN ('work:personal','work:title') AND frame NOT GLOB 'local:*' AND frame NOT GLOB 'seq:local:*'";
  int audit(){
    return db.db.runInTransaction(()->{
      int removed=0;
      for(var row:db.rows("SELECT work,tag,frame,basis FROM ai_hit WHERE manual=0 AND basis<>'' AND "+CLOUD_FRAME)){
        String tag=(String)row.get("tag"),why=(String)row.get("basis");
        if(!AiRules.contradiction(tag,why)&&!(tag.equals("反差")&&why.contains("摆姿")))continue;
        if(removed==0)db.write("DELETE FROM df_audit");
        var work=row.get("work");
        // Make even a legacy cloud-only work participate in media invalidation.
        db.write("INSERT OR IGNORE INTO df_media VALUES(?,0)",work);
        String path=termPath(tag);
        db.write("""
            INSERT INTO df_audit
            SELECT h.work,item,slot,atMs,tag,frame,basis,json_extract(p.features,?),p.stamp FROM ai_hit h
            LEFT JOIN df_profile p ON p.work=h.work AND json_extract(p.features,'$.pipeline') IS NULL
            WHERE h.work=? AND tag=? AND frame=? AND manual=0
            """,path,work,tag,row.get("frame"));
        db.write("DELETE FROM ai_hit WHERE work=? AND tag=? AND frame=? AND manual=0",work,tag,row.get("frame"));
        removed++;
        // A good second source, including an on-device match, takes precedence.
        db.write("""
            UPDATE df_profile SET features=json_remove(features,?) WHERE work=? AND json_extract(features,'$.pipeline') IS NULL
              AND json_extract(features,?) IS NOT NULL AND NOT EXISTS(
                SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual=0 AND frame<>'work:personal')
            """,path,work,path,work,tag);
      }
      if(removed>0)db.write("UPDATE df_revision SET n=n+1");
      return removed;
    });
  }
  private static String termPath(String tag){return "$.terms.\""+tag+"\"";}
  int undoAudit(){
    return db.db.runInTransaction(()->{
      db.write("""
          INSERT OR IGNORE INTO ai_hit SELECT work,item,slot,atMs,0,tag,frame,basis FROM df_audit
          """);
      int restored=(int)db.value("SELECT changes()");
      for(var row:db.rows("SELECT DISTINCT work,tag,stamp,term FROM df_audit WHERE term IS NOT NULL")){
        String path=termPath((String)row.get("tag"));
        db.write("UPDATE df_profile SET features=json_set(features,?,?) WHERE work=? AND stamp=? AND json_extract(features,?) IS NULL",
            path,row.get("term"),row.get("work"),row.get("stamp"),path);
      }
      db.write("DELETE FROM df_audit");
      if(restored>0)db.write("UPDATE df_revision SET n=n+1");
      return restored;
    });
  }
}
