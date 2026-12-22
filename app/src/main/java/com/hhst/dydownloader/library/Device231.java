package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static com.hhst.dydownloader.library.Vision.json;

final class Device231 implements AutoCloseable {
  static final String LOCAL="本机";
  static final String SAFE="NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag='限制展示' AND h.manual=1) AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=w.id AND t.split='保留')";
  static final String NEXT=" FROM ai_state WHERE provider='本机' AND status IN ('待分析','提取中') ORDER BY history,work DESC LIMIT 1";
  final AiLibrary ai;
  final AiIndex db;
  Encoder231 encoder;
  Device231(AiLibrary ai){this.ai=ai;db=ai.index;}
  @Override public void close()throws IOException{if(encoder!=null)encoder.close();}
  static void seed(android.content.Context c,android.content.SharedPreferences prefs){
    if(!prefs.getBoolean("deviceAuto",false)&&!prefs.getBoolean("deviceWork",false))return;
    if(LibraryLock.blocked(c)||prefs.getBoolean("devicePause",false))return;
    var db=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(c));
    if(prefs.getBoolean("deviceAuto",false))db.write(AiIndex.INSERT+AiIndex.RECENT+" AND "+SAFE+" AND "+AiIndex.UNMARKED,
        System.nanoTime(),0,LOCAL,Encoder231.MODEL,prefs.getLong("deviceSince",Long.MAX_VALUE));
    if(db.value("SELECT 1"+NEXT)>0)Training23.schedule(c,500);
  }
  // Do not start a non-preemptible native inference in a short gap between two saves.
  static void beforeStep(AiFrames.Guard guard)throws IOException{
    try{com.hhst.dydownloader.manager.DownloadQueue.awaitSaveGap(200);}
    catch(InterruptedException e){Thread.currentThread().interrupt();throw new AiLibrary.Halt("已暂停");}
    guard.check();
  }
  boolean step(AiFrames.Guard guard)throws IOException{
    if(ai.shared.getBoolean("devicePause",false))return false;
    var list=db.rows("SELECT work,generation"+NEXT);
    if(list.isEmpty())return false;
    beforeStep(guard);
    long id=(long)list.get(0).get("work"),gen=(long)list.get(0).get("generation");
    db.write("UPDATE ai_state SET status='提取中' WHERE work=? AND generation=? AND provider='本机'",id,gen);
    try{
      process(id,gen,()->{
        guard.check();
        if(ai.shared.getBoolean("devicePause",false))throw new AiLibrary.Halt("已暂停");
      });
    }catch(AiLibrary.Halt e){
      if(e.getMessage().equals("已暂停")){
        db.write("UPDATE ai_state SET status='待分析' WHERE work=? AND generation=? AND status='提取中'",id,gen);
        if(ai.shared.getBoolean("devicePause",false))return false;
        throw e;
      }
      failed(id,gen,e.getMessage());
    }catch(IOException|SecurityException|IllegalArgumentException e){
      guard.check();
      failed(id,gen,e instanceof SecurityException?"权限受限":e instanceof FileNotFoundException?"文件不可用":e.getMessage()!=null&&(e.getMessage().startsWith("本机模型")||e.getMessage().equals("空白画面，未提交"))?e.getMessage():"无法解码画面");
    }
    return true;
  }
  private void failed(long id,long gen,String reason){
    String hint=switch(reason){
      case "抽帧无有效画面","空白画面，未提交"->"没有可分辨的内容，未发起云端请求。可更换采样精度或手动标注";
      default->"请检查媒体授权、原件与模型后重试";
    };
    db.write("UPDATE ai_state SET status=?,summary=? WHERE work=? AND generation=?",reason,hint,id,gen);
  }
  String encode(long id,AiFrames.Guard guard)throws IOException{
    long revision=db.value("SELECT revision FROM df_media WHERE work=?",id);
    if(db.value("SELECT count(*) FROM library_works w WHERE w.id=? AND "+SAFE,id)==0)throw new AiLibrary.Halt("已隔离");
    var data=json.createObjectNode();float[] pooled=new float[Encoder231.N];
    var gaps=new LinkedHashMap<String,String>();
    String precision=ai.precision();
    String scope=AiFrames.collect(ai,id,precision,true,guard,(row,slot,ms,track,jpeg)->{
      guard.check();
      if(encoder==null){
        encoder=new Encoder231(ai.context);
        guard.check(); // a download may have started during the cold session load
      }
      var v=encoder.embed(jpeg);
      guard.check();
      for(int k=0;k<v.length;k++)pooled[k]+=v[k];
      Local23.sample(data,jpeg,row.id,ms);
      if(track.equals("preview"))data.put("preview",true);
      var f=data.withArray("vectors").addObject().put("item",row.id).put("slot",slot).put("ms",ms).put("track",track).put("v",Encoder231.pack(v));
      for(var hit:encoder.classify(v))f.withArray("matches").addObject().put("tag",hit.tag()).put("margin",hit.margin()).put("cos",hit.similarity());
    },Set.of(),gaps);
    guard.check();
    boolean partial=!gaps.isEmpty()||data.has("preview")||scope.contains("未覆盖");
    data.put("origin",scope+(partial?" · "+(data.has("preview")?"仅含预览或部分原件":"缺轨")+String.join("；",gaps.values()):" · 本地原件"));
    var v=Local23.vector(data).put("encoder",Encoder231.MODEL).put("precision",precision).put("embedding",Encoder231.pack(Encoder231.norm(pooled)));
    v.set("vectors",data.get("vectors"));
    var fingerprint=UUID.nameUUIDFromBytes(json.writeValueAsBytes(data.path("palette"))).toString();
    db.db.runInTransaction(()->{
      if(db.value("SELECT revision FROM df_media WHERE work=?",id)!=revision||db.value("SELECT count(*) FROM library_works w WHERE w.id=? AND "+SAFE,id)==0)return;
      db.write("INSERT INTO df_profile SELECT id,?,?,coalesce(sourceKey,''),?,?,0 FROM library_works WHERE id=? ON CONFLICT(work) DO UPDATE SET features=excluded.features,fingerprint=excluded.fingerprint,source=excluded.source,stamp=excluded.stamp,partial=excluded.partial",v.toString(),fingerprint,System.currentTimeMillis(),partial?1:0,id);
    });
    return partial?"仅预览或轨道不全 · 不自动应用":"";
  }
  void process(long id,long gen,AiFrames.Guard guard)throws IOException{
    if(db.value("SELECT count(*) FROM df_profile WHERE work=? AND partial=0 AND json_extract(features,'$.encoder')=? AND json_extract(features,'$.precision')=?",id,Encoder231.MODEL,ai.precision())==0)encode(id,guard);
    var rows=db.rows("SELECT features,stamp,partial FROM df_profile WHERE work=?",id);
    if(rows.isEmpty())throw new AiLibrary.Halt("媒体已变化");
    var p=rows.get(0);boolean weak=(long)p.get("partial")>0;
    var v=json.readTree((String)p.get("features"));
    var book=ai.book();var model=new Local23(ai);
    var result=model.evaluate(id,v,false,weak);
    guard.check();
    db.db.runInTransaction(()->{
      if(db.value("SELECT count(*) FROM ai_state s JOIN library_works w ON w.id=s.work JOIN df_profile p ON p.work=s.work WHERE w.id=? AND s.generation=? AND s.status='提取中' AND p.stamp=? AND "+SAFE,id,gen,p.get("stamp"))==0)return;
      db.write("DELETE FROM ai_hit WHERE work=? AND manual=0 AND frame LIKE 'local:%'",id);
      var tags=new LinkedHashSet<String>();
      for(var f:v.path("vectors"))if(!AiRules.weak(f.path("track").asText()))for(var hit:f.path("matches")){
        String tag=hit.path("tag").asText();var rule=book.rules.path(tag);
        if(book.disabled.contains(tag)||!rule.path("mode").asText().equals("visual")||rule.path("minEvidence").asInt()>1)continue;
        long item=f.path("item").asLong(),ms=f.path("ms").asLong();
        String anchor="local:"+item+":"+f.path("track").asText()+":"+ms;
        if(db.value("SELECT 1 FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,tag)>0)continue;
        tags.add(tag);
        db.write("INSERT OR IGNORE INTO ai_hit VALUES(?,?,?,?,0,?,?,?)",id,item,f.path("slot").asInt(),ms,tag,anchor,String.format(Locale.ROOT,"本机画面对照 · 余弦 %.3f · 高于背景 %.3f",hit.path("cos").asDouble(),hit.path("margin").asDouble()));
      }
      model.persist(id,result,Encoder231.MODEL,0);
      db.write("UPDATE ai_state SET status=?,version=?,summary=CASE WHEN version<>? AND length(summary)>0 THEN summary||char(10) ELSE '' END||? WHERE work=? AND generation=?",weak?"部分完成":"完成",Encoder231.MODEL,Encoder231.MODEL,
          v.path("origin").asText()+" · "+(tags.isEmpty()?"暂无可靠画面标签":String.join("、",tags)),id,gen);
      db.write("DELETE FROM df_issue WHERE work=?",id);
    });
    db.write("UPDATE ai_state SET status='素材已变化，请重新复核' WHERE work=? AND generation=? AND status='提取中'",id,gen);
  }
}
