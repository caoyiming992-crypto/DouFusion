package com.hhst.dydownloader.library;

import android.content.Context;
import android.os.SystemClock;
import com.hhst.dydownloader.db.AppDatabase;
import java.util.*;
import static com.hhst.dydownloader.library.AiLibrary.*;
import static com.hhst.dydownloader.library.Device231.LOCAL;

/** SQLite owns intent and progress. A process has one local and one cloud executor. */
final class Run240 {
  static final String PROCESS=UUID.randomUUID().toString();
  static final String LIVE="r.lease<>'' AND r.heartbeat>CAST((julianday('now')-2440587.5)*86400000 AS INTEGER)-30000";
  static final String ACTIVE="s.status IN ('提取中','分析中') AND "+LIVE;
  static final String JOIN=" FROM ai_state s JOIN df_run r USING(work,generation,provider) ";
  static final String READY="待分析";
  final AiIndex db;
  final long work,gen;
  final String provider,token;
  Run240(AiIndex db,long work,long gen,String provider) {
    this.db=db;this.work=work;this.gen=gen;this.provider=provider;
    token=PROCESS+"/"+UUID.randomUUID();
  }

  // The transaction that inserts a work reads this exact row. Never infer consent
  // for a new provider, key or model from a previous SharedPreferences flag.
  static void configure(AiLibrary ai,boolean local,boolean cloud) {
    ai.index.write("UPDATE df_mode SET device=?,cloud=?,target=?,notice=''",local?1:0,
        cloud?ai.provider:"",cloud?ai.model():"");
  }
  static void withdraw(AiLibrary ai) {
    var db=ai.index;
    db.db.runInTransaction(()->{
      db.write("UPDATE df_mode SET cloud='',target='' WHERE cloud=?",ai.provider);
      db.write("UPDATE df_inbox SET cloud='',target='' WHERE cloud=?",ai.provider);
      db.write("""
        UPDATE ai_state AS s SET status=CASE
          WHEN EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=s.work AND u.pending=1) THEN ?
          WHEN """+" "+AiIndex.UNAPPLIED+"""
            THEN '已结算待复核'
          ELSE '旧队列待报价' END
        WHERE provider=? AND status IN ('待分析','提取中','分析中','限流',?)
        """,AiIndex.UNKNOWN,ai.provider,AiLibrary.LIMIT);
    });
  }
  static void mark(AiIndex db,String lane,String stage,String reason,long delay) {
    long now=System.currentTimeMillis();
    db.write("INSERT INTO df_scheduler VALUES(?,?,?,?,?) ON CONFLICT(lane) DO UPDATE SET stage=excluded.stage,reason=excluded.reason,stamp=excluded.stamp,wake=excluded.wake",
        lane,stage,reason,now,delay>0?now+delay:0);
  }
  // Only events committed after a policy was selected carry that policy. Drain in short transactions.
  static void discover(Context c,AiIndex db) {
    boolean restricted=LibraryLock.blocked(c);
    if(restricted&&!LibraryLock.newLocal(c))return;
    // A locked session may consume the local half only. Keep the other
    // half intact until authentication, without spinning on retained rows.
    String filter=restricted?" WHERE i.device=1 AND i.origin='新下载'":"";
    while(true){
      int n=db.db.runInTransaction(()->{
        var rows=db.rows("SELECT i.*,w.id FROM df_inbox i LEFT JOIN library_works w ON w.id=i.work"+filter+" ORDER BY seq LIMIT 16");
        for(var e:rows){
          long id=(long)e.get("work");
          if(restricted!=LibraryLock.blocked(c)||restricted&&!LibraryLock.newLocal(c))return 0;
          if(e.get("id")!=null && db.value("SELECT 1 FROM library_works w WHERE w.id=? AND "+Device231.SAFE+
              " AND NOT EXISTS(SELECT 1 FROM ai_state WHERE work=w.id AND status='已忽略') AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=w.id AND verify=1)",id)>0){
            // A held cloud half retains its original authorization. Its local half may
            // have been reopened by a later track without changing the cloud target.
            boolean patch="补轨".equals(e.get("origin"))||!((String)e.get("cloud")).isEmpty();
            if((long)e.get("device")==1&&db.value("SELECT device FROM df_mode")==1)offer(db,id,LOCAL,Encoder231.MODEL,(String)e.get("origin"),patch);
            String cloud=(String)e.get("cloud");
            if(restricted&&!cloud.isEmpty()){
              db.write("UPDATE df_inbox SET device=0 WHERE seq=?",e.get("seq"));
              continue;
            }
            if(!cloud.isEmpty() && db.value("SELECT 1 FROM ai_usage WHERE work=? UNION ALL SELECT 1 FROM ai_state WHERE work=? AND provider<>'本机' UNION ALL SELECT 1 FROM ai_hit WHERE work=? AND manual<>0",id,id,id)==0){
              var p=c.getSharedPreferences(FILE+"_"+cloud,0);
              if(enabled(p))offer(db,id,cloud,(String)e.get("target"),"新下载",false);
            }
          }else mark(db,"发现","未纳入",e.get("id")==null?"来源未就绪，等待有效路径":"已忽略、留验或受限",0);
          db.write("DELETE FROM df_inbox WHERE seq=?",e.get("seq"));
        }
        return rows.size();
      });
      if(n<16)return;
    }
  }
  static void offer(AiIndex db,long id,String provider,String model,String origin,boolean patch){
    long gen=System.nanoTime();
    db.write(AiIndex.INSERT+"w.id=?",gen,0,provider,model,id);
    if(patch)db.write("UPDATE ai_state SET generation=?,history=0,status='待分析',tries=0,summary='',checkpoint='',target=? WHERE work=? AND provider='本机' AND status='素材已变化，请重新复核'",gen,model,id);
    db.write("UPDATE df_run SET origin=?,created=? WHERE work=? AND generation=? AND provider=?",origin,SystemClock.elapsedRealtime(),id,gen,provider);
  }
  // Only called by the serial admission lane when the local owner is idle.
  // A job may have died without taking the whole Android process down.
  static void recoverLocal(AiIndex db){
    db.write("""
      UPDATE ai_state SET tries=tries+1,status=CASE WHEN tries>=2 THEN '多次中断，需手动恢复' ELSE '待分析' END
        WHERE provider='本机' AND status IN ('提取中','分析中')
        """);
  }
  static final String RETRIABLE="s.provider='本机' AND (s.status IN ('多次中断，需手动恢复','数据库写入失败','文件不可用','本地文件不可访问','权限受限','读取权限失效','空白画面，未提交','无法解码画面','画面处理失败','图片编码失败','抽帧无有效画面','信息不足','部分完成') OR s.status LIKE '本机模型%' OR s.status LIKE '%解码失败')";
  static String retryLocal(AiLibrary ai,List<Long> ids){
    var db=ai.index;
    int n=db.db.runInTransaction(()->{
      db.write("UPDATE ai_state AS s SET status='待分析',tries=0 WHERE "+RETRIABLE+
          " AND EXISTS(SELECT 1 FROM library_works w WHERE w.id=s.work AND "+Device231.SAFE+
          " AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=w.id AND t.verify=1))"+
          (ids.isEmpty()?" AND status<>'部分完成'":" AND work IN ("+AiIndex.marks(ids.size())+")"),ids.toArray());
      return (int)db.value("SELECT changes()");
    });
    AnalysisJob.reconcile(ai.context);
    return n==0?"没有需要重试的本机任务":"已恢复 "+n+" 件 · 仅本机，不请求云端";
  }
  boolean claim(String precision) {
    return db.db.runInTransaction(()->{
      db.write("""
        UPDATE df_run SET lease=?,attempt=attempt+1,heartbeat=?,stage='提取中',started=?,decoded=0,infer=0,inferred=0,ended=0,frames=0,reason='',wake=0,
          precision=CASE WHEN precision='' THEN ? ELSE precision END
        WHERE work=? AND generation=? AND provider=? AND lease='' AND revision=coalesce((SELECT revision FROM df_media WHERE work=?),0)
        AND EXISTS(SELECT 1 FROM ai_state WHERE work=? AND generation=? AND provider=? AND status IN ('待分析','限流'))
        """,token,System.currentTimeMillis(),SystemClock.elapsedRealtime(),precision,work,gen,provider,work,work,gen,provider);
      if(db.value("SELECT changes()")==0)return false;
      db.write("UPDATE ai_state SET status='提取中' WHERE work=? AND generation=? AND provider=?",work,gen,provider);
      return true;
    });
  }
  boolean owns(){
    return db.value("SELECT 1"+JOIN+"WHERE s.work=? AND s.generation=? AND s.provider=? AND r.lease=? AND r.revision=coalesce((SELECT revision FROM df_media WHERE work=?),0)",work,gen,provider,token,work)>0;
  }
  String precision(){
    return (String)db.rows("SELECT precision FROM df_run WHERE work=? AND generation=? AND provider=?",work,gen,provider).get(0).get("precision");
  }
  void point(String stage,String field,long elapsed){
    String value=field.equals("infer")?"CASE WHEN infer=0 THEN ? ELSE infer END":"?";
    db.write("UPDATE df_run SET stage=?,heartbeat=?,"+field+"="+value+" WHERE work=? AND generation=? AND provider=? AND lease=?",
        stage,System.currentTimeMillis(),elapsed,work,gen,provider,token);
  }
  void release(String result,String reason){
    db.db.runInTransaction(()->{
      if(!owns())return;
      db.write("UPDATE df_run SET reason=?,ended=? WHERE work=? AND generation=? AND provider=?",reason,SystemClock.elapsedRealtime(),work,gen,provider);
      db.write("UPDATE ai_state SET status=?,summary=CASE WHEN ?='待分析' THEN summary ELSE ? END WHERE work=? AND generation=? AND provider=?",result,result,reason,work,gen,provider);
    });
  }
}
