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
  String condition(){
    var p=ai.prefs;
    if(!ai.enabled())return "先配置当前服务并开启 AI";
    if(p.getBoolean("paused",false))return "用户暂停 · 关闭暂停开关可继续";
    if(LibraryLock.blocked(ai.context))return "等待媒体库解锁";
    if(db.busy())return "下载优先";
    var c=ai.context;
    if(c.getSystemService(PowerManager.class).getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE)return "等待降温";
    var bat=c.getSystemService(BatteryManager.class);
    if(!bat.isCharging()&&p.getBoolean("charging",true))return "等待充电";
    if(!bat.isCharging()&&bat.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)<=15)return "等待电量恢复";
    var net=c.getSystemService(ConnectivityManager.class);
    var caps=net.getNetworkCapabilities(net.getActiveNetwork());
    if(caps==null||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))return "等待联网";
    if(p.getBoolean("wifi",false)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))return "等待 Wi-Fi";
    if((!p.getBoolean("mobile",false)||p.getBoolean("unmetered",true))&&net.isActiveNetworkMetered())return "等待非计费网络";
    if(ai.deep&&p.getBoolean("idle",false)&&peak(Instant.now()))return "等待优惠时段";
    if(db.value("SELECT count(*) FROM ai_state WHERE provider=? AND status=?",ai.provider,AiLibrary.LIMIT)>0)return "已达预算 · 调整后重新报价";
    return "等待系统调度";
  }
  void describe(Map<String,Object> settings){
    settings.put("focus",focus());
    long total=db.value("SELECT count(*) FROM library_works w WHERE "+AiIndex.QUOTABLE);
    long held=db.value("SELECT count(*) FROM ai_state WHERE status=?",HELD);
    var queue=db.rows("SELECT work,status,provider,target FROM ai_state WHERE status IN ('分析中','提取中','限流','待分析') ORDER BY status IN ('分析中','提取中') DESC,history,work DESC");
    long waiting=queue.stream().filter(q->ai.provider.equals(q.get("provider"))&&ai.model().equals(q.get("target"))).count();
    String progress=held>0?"旧队列 "+held+" 件待重新授权。":"";
    long mismatch=queue.size()-waiting;
    if(mismatch>0)progress+=mismatch+" 件服务商或模型不一致，请切回原配置。";
    if(waiting>0){
      var w=queue.stream().filter(q->ai.provider.equals(q.get("provider"))&&ai.model().equals(q.get("target"))).findFirst().get();
      progress+=waiting+" 件在队 · #"+w.get("work")+" "+w.get("status")+" · "+
        (Set.of("分析中","提取中").contains(w.get("status"))?"处理中":condition());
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
    boolean pending=db.value("SELECT count(*) FROM ai_usage WHERE work=? AND pending=1",work)>0;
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
        case "JSON_INVALID"->"服务返回的 JSON 不完整，已停止重发。可在本机免费整理";
        case "CONTENT_STRUCTURE"->"回包未包含可用的描述或标签字段，已停止重发";
        case "EMPTY_RESULT"->"服务未给出可保存的内容，可查看原画面或改用本机整理";
        default->"已保留已有结果，请先核对用量。不会自动重复提交";
      };
    }
    db.write("INSERT OR REPLACE INTO df_issue VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",work,gen,ai.provider,ai.model(),stage,code,reason,System.currentTimeMillis(),finished,pending?"禁止自动重发":range,pending?"待核账":db.value("SELECT count(*) FROM ai_usage WHERE work=? AND pending=0",work)>0?"有已结算调用，详见用量":"未记录用量",hint);
  }
  int audit(){
    int[] count={0};
    db.db.runInTransaction(()->{
      for(var row:db.rows("SELECT work,tag,frame,basis FROM ai_hit WHERE manual=0 AND frame<>'work:personal' AND basis<>''")){
        String tag=(String)row.get("tag"),why=(String)row.get("basis");
        if(!AiRules.contradiction(why)&&!(tag.equals("反差")&&why.contains("摆姿")))continue;
        db.write("DELETE FROM ai_hit WHERE work=? AND tag=? AND frame=? AND manual=0",row.get("work"),tag,row.get("frame"));
        count[0]+=(int)db.value("SELECT changes()");
        // Keep the provider report for review but remove rejected material from the local descriptor.
        db.write("UPDATE df_profile SET features=json_remove(features,?),stamp=? WHERE work=? AND NOT EXISTS(SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual=0 AND frame<>'work:personal')",
          "$.terms.\""+tag+"\"",System.currentTimeMillis(),row.get("work"),row.get("work"),tag);
      }
      if(count[0]>0)db.write("UPDATE df_revision SET n=n+1");
    });
    return count[0];
  }
}
