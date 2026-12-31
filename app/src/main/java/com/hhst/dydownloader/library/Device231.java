package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static com.hhst.dydownloader.library.Vision.json;

final class Device231 implements AutoCloseable {
  static final String LOCAL="本机";
  static final String SAFE=ReviewScope.CLEAR+" AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag='限制展示' AND h.manual=1) AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=w.id AND t.split='保留')";
  static final String ENABLED="""
      AND (history<>0 OR (SELECT device FROM df_mode)=1 OR NOT EXISTS(
        SELECT 1 FROM df_run r WHERE r.work=ai_state.work AND r.provider='本机'
          AND r.generation=ai_state.generation AND r.origin IN ('新下载','补轨')))
      """;
  static final String NEXT=" FROM ai_state WHERE provider='本机' AND status IN ('待分析','提取中') "+ENABLED+" ORDER BY history,work DESC LIMIT 1";
  static final String FRESH="SELECT 1 FROM ai_state WHERE provider='本机' AND history=0 AND status='待分析' "+ENABLED+" LIMIT 1";
  final AiLibrary ai;
  final AiIndex db;
  Encoder231 encoder;
  private Landmarks250 landmarks;
  static final String LOCKED="""
      AND history=0 AND adult=0 AND EXISTS(SELECT 1 FROM df_mode WHERE device=1)
      AND EXISTS(SELECT 1 FROM df_run r JOIN library_works w ON w.id=r.work
          WHERE r.work=ai_state.work AND r.provider='本机' AND r.generation=ai_state.generation
          AND r.origin='新下载' AND NOT EXISTS(SELECT 1 FROM df_scope x WHERE x.work=w.id)
          AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=w.id)
          AND NOT EXISTS(SELECT 1 FROM ai_feedback f WHERE f.work=w.id)
          AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND (h.manual<>0 OR h.tag IN (SELECT tag FROM df_limited)))
          AND """+" "+SAFE+") ";
  private boolean restricted,automatic;
  private boolean permitted(long id,long gen){
    if(!restricted)return !LibraryLock.blocked(ai.context)&&(!automatic||db.value("SELECT device FROM df_mode")==1);
    return LibraryLock.newLocal(ai.context)&&db.value("SELECT 1 FROM ai_state WHERE work=? AND generation=? AND provider='本机' "+LOCKED,id,gen)>0;
  }
  final Local23 model;
  Device231(AiLibrary ai){this.ai=ai;db=ai.index;model=new Local23(ai);}
  @Override public void close()throws IOException{if(landmarks!=null)landmarks.close();if(encoder!=null)encoder.close();}
  int consecutive;
  private Run240 lane;
  private static long now(){return android.os.SystemClock.elapsedRealtime();}
  // Do not start a non-preemptible native inference in a short gap between two saves.
  static void beforeStep(AiFrames.Guard guard)throws IOException{
    try{com.hhst.dydownloader.manager.DownloadQueue.awaitSaveGap(200);}
    catch(InterruptedException e){Thread.currentThread().interrupt();throw new AiLibrary.Halt("已暂停");}
    guard.check();
  }
  boolean step(AiFrames.Guard guard)throws IOException{
    if(ai.shared.getBoolean("devicePause",false))return false;
    beforeStep(guard);
    restricted=LibraryLock.blocked(ai.context);
    if(restricted&&!LibraryLock.newLocal(ai.context))return false;
    String order=consecutive>=4?"history DESC,work DESC":"history,work DESC";
    var list=db.rows("SELECT work,generation,history,EXISTS(SELECT 1 FROM df_run r WHERE r.work=ai_state.work AND r.generation=ai_state.generation AND r.provider='本机' AND r.origin IN ('新下载','补轨')) AS auto FROM ai_state WHERE provider='本机' AND status='待分析' "+(restricted?LOCKED:ENABLED)+" ORDER BY "+order+" LIMIT 1");
    if(list.isEmpty())return false;
    var row=list.get(0);
    long id=(long)row.get("work"),gen=(long)row.get("generation");
    automatic=(long)row.get("auto")==1;
    AnalysisJob.historyPriority(ai.context,!restricted&&(long)row.get("history")==1
        &&db.value("SELECT 1 FROM df_order WHERE work=? AND generation=?",id,gen)>0);
    var claim=new Run240(db,id,gen,LOCAL);
    if(!permitted(id,gen)||!claim.claim(ai.precision()))return false;
    lane=claim;
    consecutive=(long)row.get("history")==0?consecutive+1:0;
    try{
      process(id,gen,()->{
        guard.check();
        if(ai.shared.getBoolean("devicePause",false)||!claim.owns()||!permitted(id,gen))throw new AiLibrary.Halt("已暂停");
      });
    }catch(AiLibrary.Halt pause){
      if("新作优先".equals(pause.getMessage())){
        claim.release("待分析","已保存断点，先分析新作");
        return true;
      }
      if("已暂停".equals(pause.getMessage())){
        claim.release("待分析","在画面边界让行");
        throw pause;
      }
      claim.release(pause.getMessage(),"请检查范围和可读媒体");
    }catch(IOException|SecurityException|IllegalArgumentException|IllegalStateException e){
      String message=Objects.toString(e.getMessage(),"");
      String status=e instanceof SecurityException?"权限受限":e instanceof FileNotFoundException?"文件不可用":
          message.startsWith("本机模型")||message.equals("画面处理失败")||message.endsWith("解码失败")||message.equals("空白画面，未提交")||message.equals("读取权限失效")?message:"无法解码画面";
      claim.release(status,"检查媒体、模型或存储后重试本项 · "+e.getClass().getSimpleName());
    }catch(android.database.sqlite.SQLiteException e){
      claim.release("数据库写入失败","检查存储后重试本项 · "+e.getClass().getSimpleName());
    }finally{
      var shown=first;
      if(shown!=null&&shown.owner==claim){first=null;AnalysisJob.changed();}
      lane=null;
    }
    return true;
  }
  String encode(long id,AiFrames.Guard guard)throws IOException{
    return encode(id,guard,false);
  }
  String encode(long id,AiFrames.Guard guard,boolean preserveComplete)throws IOException{
    return collect(id,guard,true,preserveComplete).reason();
  }
  // Embeddings and taught boxes stay in their existing coordinate space.
  // Only re-evaluate affected cached decisions when analysis is requested.
  private static final int DECISIONS=5;
  private static boolean reusable(ObjectNode saved){
    if(saved==null||saved.path("localRetry").asBoolean())return false;
    if(saved.path("decisionsVersion").asInt()<DECISIONS&&(saved.has("outfit")||saved.has("motion")))return false;
    if(saved.path("decisionsVersion").asInt()<2)
      for(var h:saved.path("decisions"))if(h.has("layer")&&h.path("corrected").asBoolean())return false;
    return true;
  }
  private record Prepared(ObjectNode frame,float[] vector,GarmentVision scene){}
  private Prepared infer(long item,long ms,String track,FramePair.Source source,ObjectNode saved,AiFrames.Guard guard)throws IOException{
    String anchor=source.anchor();
    float[] v;
    ObjectNode f;
    if(encoder==null){
      encoder=new Encoder231(ai.context);
      guard.check();
    }
    if(lane!=null)lane.point("本机推理","infer",now());
    f=json.createObjectNode().put("item",item).put("ms",ms).put("track",track).put("anchor",anchor);
    GarmentVision scene;
    if(saved!=null&&saved.has("checkpoint")){
      var buffer=java.nio.ByteBuffer.wrap(saved.get("checkpoint").binaryValue()).asFloatBuffer();
      v=new float[Encoder231.N];buffer.get(v);
      scene=new GarmentVision(encoder,v);
      scene.whole=new float[512];buffer.get(scene.whole);
      f.put("wholeReused",true);
      f.set("color",saved.get("color"));
    }else{
      long decodeStart=android.os.SystemClock.elapsedRealtimeNanos();
      var image=source.generalInput();
      try{
        // A save can arrive during JPEG preparation. Yield before the
        // non-interruptible model call, including when the session is hot.
        if(db.busy())guard.check();
        v=encoder.embed(image,guard);
      }finally{image.recycle();}
      if(db.busy())guard.check();
      f.put("beginNs",encoder.inferStartNs).put("endNs",encoder.inferEndNs).put("inputNs",encoder.inferStartNs-decodeStart);
      scene=new GarmentVision(encoder,v);
      f.set("color",source.palette()==null?Local23.palette(source.raw()):source.palette());
    }
    if(scene.relevant())scene.examine(encoder,source.raw(),guard);
    scene.explain(f);
    scene.decide(f,scene.fields,true);
    f.put("decisionsVersion",DECISIONS);
    return new Prepared(f,v,scene);
  }
  private void show(ObjectNode frame){
    if(!restricted&&lane!=null&&first==null&&!AiRules.weak(frame.path("track").asText())&&!frame.path("matches").isEmpty()&&!frame.path("localRetry").asBoolean()){
      first=new First(lane,frame.deepCopy());
      AnalysisJob.changed();
    }
  }
  record Inspection(ObjectNode data,String reason,long stamp){}
  Inspection collect(long id,AiFrames.Guard guard,boolean commit)throws IOException{
    return collect(id,guard,commit,false);
  }
  private Inspection collect(long id,AiFrames.Guard guard,boolean commit,boolean preserveComplete)throws IOException{
    long revision=db.value("SELECT revision FROM df_media WHERE work=?",id);
    if(db.value("SELECT count(*) FROM library_works w WHERE w.id=? AND "+SAFE,id)==0)throw new AiLibrary.Halt("已隔离");
    var data=json.createObjectNode();float[] pooled=new float[Encoder231.N];
    var gaps=new LinkedHashMap<String,String>();
    boolean historical=lane!=null&&db.value("SELECT history FROM ai_state WHERE work=? AND provider='本机'",id)!=0;
    float[][] previous={null};
    String precision=lane==null?ai.precision():lane.precision();
    Prepared[] early=new Prepared[1];
    // One detached frame, local lane only. Never change the picker or publish
    // motion until the ordered window is available. Reuse requires exact pixels.
    AiFrames.Guard decoder=lane==null||historical?guard:new AdaptiveFrames.Early(){
      public void check()throws IOException{guard.check();}
      public void inspect(long item,long ms,android.graphics.Bitmap bitmap)throws IOException{
        if(first!=null||early[0]!=null)return;
        check();
        String key=new FramePair.Identity().of("frame",ms,bitmap);
        if(db.value("SELECT 1 FROM df_local_resume WHERE work=? AND item=? AND anchor=? AND model=?",id,item,key,GarmentVision.PIPELINE)!=0)return;
        lane.point("解码完成","decoded",now());
        var source=new FramePair.Source(key,bitmap,null,null,null);
        early[0]=infer(item,ms,"frame",source,null,guard);
        check();
        show(early[0].frame);
      }
    };
    String scope=FramePair.collect(ai,id,precision,true,commit,decoder,(row,slot,ms,track,source)->{
      guard.check();
      if(lane!=null&&early[0]==null&&!data.has("vectors"))lane.point("解码完成","decoded",now());
      String anchor=source.anchor();
      var cached=db.rows("SELECT features,embedding FROM df_local_resume WHERE work=? AND item=? AND anchor=? AND model=?",id,row.id,anchor,GarmentVision.PIPELINE);
      ObjectNode f;
      float[] v;
      var saved=cached.isEmpty()?null:(ObjectNode)json.readTree((String)cached.get(0).get("features"));
      if(reusable(saved)){
        f=saved;
        v=Encoder231.unpack((byte[])cached.get(0).get("embedding"));
        f.put("reuse",true);
        f.remove(List.of("beginNs","endNs","inputNs","fullNs","segmentNs","partsNs"));
      }else{
        var prepared=early[0];
        if(prepared!=null&&prepared.frame.path("item").asLong()==row.id&&anchor.equals(prepared.frame.path("anchor").asText())){
          early[0]=null;
          prepared.frame.put("earlyReused",true);
        }else prepared=infer(row.id,ms,track,source,saved,guard);
        var scene=prepared.scene;
        f=prepared.frame;
        v=prepared.vector;
        // Never delay the provisional label. Landmark checks run once on the
        // accepted bitmap and are cached with its versioned visual decision.
        if(track.equals("frame")&&f.path("motion").has("dance")){
          if(landmarks==null)landmarks=new Landmarks250(ai.context);
          landmarks.observe(source.raw(),f,guard);
        }
        // A failed segmentation may retry local crops. Keep both exact float
        // outputs only in the transient per-anchor row, never in the profile,
        // diagnostics or cloud payload. A successful retry replaces this row.
        ObjectNode checkpoint=f;
        if(commit&&f.path("localRetry").asBoolean()){
          var bytes=java.nio.ByteBuffer.allocate((v.length+scene.whole.length)*Float.BYTES);
          bytes.asFloatBuffer().put(v).put(scene.whole);
          checkpoint=f.deepCopy().put("checkpoint",bytes.array());
        }
        var record=commit?checkpoint.toString():null;
        if(lane!=null)lane.point("特征已提取","inferred",now());
        guard.check();
        // The decision model sees the original float output. Canonicalise
        // only the stored frame vector used for pooling and temporal comparisons,
        // so a process restart and a fresh run use identical operands.
        byte[] stored=Encoder231.quantize(v);
        v=Encoder231.unpack(stored);
        if(commit)db.db.runInTransaction(()->{
          if(lane!=null&&(!lane.owns()||!permitted(id,lane.gen))||db.value("SELECT revision FROM df_media WHERE work=?",id)!=revision||db.value("SELECT 1 FROM resources w WHERE w.id=? AND "+ReviewScope.CLEAR,id)==0)return;
          db.write("INSERT OR REPLACE INTO df_local_resume VALUES(?,?,?,?,?,?)",id,row.id,anchor,GarmentVision.PIPELINE,record,stored);
          scene.writeFields(db,id,row.id,revision,anchor);
        });
      }
      guard.check();
      if(track.equals("frame")){
        f.withObject("motion").setAll((ObjectNode)source.window());
        if(previous[0]!=null)f.put("continuity",Encoder231.dot(previous[0],v));
        previous[0]=v;
      }else previous[0]=null;
      for(int k=0;k<v.length;k++)pooled[k]+=v[k];
      Local23.sample(data,f.remove("color"),row.id,ms);
      if(f.path("localRetry").asBoolean())gaps.put(slot+"#region","第"+(slot+1)+"项分割失败，可重试局部");
      if(track.equals("preview"))data.put("preview",true);
      data.withArray("vectors").add(f.put("slot",slot));
      show(f);
      // A durable, newly computed anchor is the yield boundary. Replayed anchors
      // must not starve long histories under a steady stream of foreground saves.
      if(historical&&!f.path("reuse").asBoolean()&&db.value(FRESH)!=0)
        throw new AiLibrary.Halt("新作优先");
    },Set.of(),gaps);
    guard.check();
    boolean partial=!gaps.isEmpty()||data.has("preview")||scope.contains("未覆盖");
    String coverage=data.has("preview")?"仅含预览或部分原件":scope.contains("未覆盖")?"部分原件":"本地原件";
    data.put("origin",scope+" · "+coverage+(gaps.isEmpty()?"":" · "+String.join("；",gaps.values())));
    var v=Local23.vector(data).put("encoder",Encoder231.MODEL).put("precision",precision).put("embedding",Encoder231.pack(Encoder231.norm(pooled)));
    v.put("pipeline",GarmentVision.PIPELINE).put("decisionsVersion",DECISIONS).set("vectors",data.get("vectors"));
    GarmentVision.resolveNeighbors(v.path("vectors"));
    var dance=Movement240.decision(v.path("vectors"));
    if(!dance.isEmpty())v.set("sequence",dance);
    long written=0;
    if(commit&&(!preserveComplete||!partial)){
      var fingerprint=UUID.nameUUIDFromBytes(json.writeValueAsBytes(data.path("palette"))).toString();
      String serialized=v.toString();
      written=db.db.runInTransaction(()->{
        if(lane!=null&&(!lane.owns()||!permitted(id,lane.gen))||db.value("SELECT revision FROM df_media WHERE work=?",id)!=revision||db.value("SELECT count(*) FROM library_works w WHERE w.id=? AND "+SAFE,id)==0)return 0L;
        long stamp=System.currentTimeMillis();
        db.write("INSERT INTO df_profile SELECT id,?,?,coalesce(sourceKey,''),?,?,0 FROM library_works WHERE id=? ON CONFLICT(work) DO UPDATE SET features=excluded.features,fingerprint=excluded.fingerprint,source=excluded.source,stamp=excluded.stamp,partial=excluded.partial",serialized,fingerprint,stamp,partial?1:0,id);
        VisualIndex.store(db,id,stamp,v);
        if(!partial)db.write("DELETE FROM df_need WHERE work=?",id);
        return stamp;
      });
    }
    return new Inspection(v,partial?coverage+(gaps.isEmpty()?"":" · "+String.join("；",gaps.values()))+" · 不自动应用":"",written);
  }
  void process(long id,long gen,AiFrames.Guard guard)throws IOException{
    // Consume a fresh result in memory; the final transaction still verifies
    // both its committed stamp and the worker's generation.
    var rows=db.rows("""
        SELECT features,stamp FROM df_profile WHERE work=? AND partial=0
          AND json_extract(features,'$.pipeline')=? AND json_extract(features,'$.precision')=?
          AND json_extract(features,'$.decisionsVersion')=?
        """,id,GarmentVision.PIPELINE,lane.precision(),DECISIONS);
    var inspection=rows.isEmpty()?collect(id,guard,true):
        new Inspection((ObjectNode)json.readTree((String)rows.get(0).get("features")),"",(long)rows.get(0).get("stamp"));
    if(inspection.stamp()==0)throw new AiLibrary.Halt("媒体已变化");
    boolean weak=!inspection.reason().isEmpty();
    var v=inspection.data();
    guard.check();
    var book=ai.book();
    var result=restricted?null:model.evaluate(id,v,false,weak);
    guard.check();
    db.db.runInTransaction(()->{
      if(!lane.owns()||!permitted(id,gen)||db.value("SELECT count(*) FROM ai_state s JOIN library_works w ON w.id=s.work JOIN df_profile p ON p.work=s.work WHERE w.id=? AND s.generation=? AND s.status='提取中' AND s.provider='本机' AND p.stamp=? AND "+SAFE,id,gen,inspection.stamp())==0)return;
      lane.point("写入","frames",v.path("vectors").size());
      var tags=facts(id,v,book,false,!weak);
      if(!restricted)model.persist(id,result,Encoder231.MODEL,0);
      lane.point("提交","ended",now());
      db.write("UPDATE ai_state SET status=?,version=?,summary=CASE WHEN version<>? AND length(summary)>0 THEN summary||char(10) ELSE '' END||? WHERE work=? AND generation=? AND provider='本机'",weak?"部分完成":"完成",Encoder231.MODEL,Encoder231.MODEL,
          v.path("origin").asText()+" · "+(tags.isEmpty()?"暂无可靠画面标签":String.join("、",tags)),id,gen);
      db.write("DELETE FROM df_issue WHERE work=? AND provider='本机'",id);
    });
    if(lane.owns())lane.release("素材已变化，请重新复核","旧代次未提交");
  }
  private static Map<String,com.fasterxml.jackson.databind.JsonNode> eligible(
      com.fasterxml.jackson.databind.JsonNode f,AiRules book,Tune241 tune,String kind,Set<String> blocked){
      var eligible=new LinkedHashMap<String,com.fasterxml.jackson.databind.JsonNode>();
      for(var hit:f.path("matches")){
        String tag=hit.path("tag").asText();var rule=book.rules.path(tag);
        if(!book.disabled.contains(tag)&&rule.path("mode").asText().equals("visual")&&rule.path("minEvidence").asInt()<=1
            &&!blocked.contains(tag)&&tune.rank(hit,true,kind)==2)eligible.put(tag,hit);
      }
      return eligible;
  }
  // Never make provisional labels part of the catalogue, training set or a cloud request.
  // A live lease binds the immutable preview to the current work, generation and media.
  private record First(Run240 owner,ObjectNode frame){}
  private static volatile First first;
  static Set<String> preview(AiLibrary ai,long id)throws IOException{
    var current=first;
    if(current==null||current.owner.work!=id||LibraryLock.blocked(ai.context))return Set.of();
    var db=ai.index;
    var result=db.rows("SELECT w.kind FROM library_works w JOIN ai_state s ON s.work=w.id JOIN df_run r USING(work,generation,provider) WHERE w.id=? AND s.provider='本机' AND s.generation=? AND s.status='提取中' AND r.lease=? AND r.revision=coalesce((SELECT revision FROM df_media WHERE work=w.id),0) AND "+SAFE,id,current.owner.gen,current.owner.token);
    if(result.isEmpty())return Set.of();
    var blocked=new HashSet<String>();
    for(var r:db.rows("SELECT tag FROM ai_hit WHERE work=? UNION SELECT tag FROM df_limited",id))
      blocked.add((String)r.get("tag"));
    var hits=eligible(current.frame,ai.book(),new Tune241(db),(String)result.get(0).get("kind"),blocked);
    return current==first?AiRules.visible(hits.keySet()):Set.of();
  }
  Set<String> facts(long id,com.fasterxml.jackson.databind.JsonNode v,AiRules book,boolean supplement){
    return facts(id,v,book,supplement,!supplement);
  }
  private Set<String> facts(long id,com.fasterxml.jackson.databind.JsonNode v,AiRules book,boolean supplement,boolean corrected){
    var blocked=new HashSet<String>();
    for(var r:db.rows("SELECT DISTINCT tag FROM ai_hit WHERE work=?"+(supplement?"":" AND manual<>0"),id))
      blocked.add((String)r.get("tag"));
    var tags=new LinkedHashSet<String>();
    var tune=new Tune241(db);
    var media=db.rows("SELECT kind FROM library_works WHERE id=?",id);
    String kind=media.isEmpty()?"":(String)media.get(0).get("kind");
    String priorSubject="";
    com.fasterxml.jackson.databind.JsonNode priorFrame=null;
    var subjects=new HashMap<String,String>();
    db.write("DELETE FROM df_suspect WHERE work=?",id);
    for(var f:v.path("vectors"))if(!AiRules.weak(f.path("track").asText()))for(var h:f.path("decisions")){
      String tag=h.path("tag").asText();
      // Only an actual contradiction on this very anchor replaces an old
      // local observation. Empty, partial and supplemental runs are additive.
      if(corrected&&h.path("corrected").asBoolean()&&!book.disabled.contains(tag))
        db.write("DELETE FROM ai_hit WHERE work=? AND item=? AND manual=0 AND tag=? AND frame=?",
            id,f.path("item").asLong(),tag,"local:"+f.path("item").asText()+":"+f.path("anchor").asText());
      if(!blocked.contains(tag)&&tune.rank(h,false,kind)==1&&!book.disabled.contains(tag)&&book.rules.path(tag).path("mode").asText().equals("visual"))
        db.write("INSERT OR IGNORE INTO df_suspect VALUES(?,?,?,?)",id,tag,f.path("item").asText()+":"+f.path("anchor").asText(),h.path("why").asText());
    }
    for(var f:v.path("vectors"))if(!AiRules.weak(f.path("track").asText())){
      priorSubject=Evidence250.subject(f,priorFrame,priorSubject);
      priorFrame=f;
      subjects.put(f.path("item").asText()+":"+f.path("anchor").asText(),priorSubject);
      var eligible=eligible(f,book,tune,kind,blocked);
      long item=f.path("item").asLong(),ms=f.path("ms").asLong();
      String anchor="local:"+item+":"+f.path("anchor").asText();
      if(!eligible.isEmpty())Evidence250.store(db,id,anchor,f,null,priorSubject);
      for(String tag:AiRules.visible(eligible.keySet())){
        var hit=eligible.get(tag);
        tags.add(tag);
        db.write("INSERT INTO ai_hit VALUES(?,?,?,?,0,?,?,?) ON CONFLICT(work,tag,frame) DO UPDATE SET basis=excluded.basis,slot=excluded.slot WHERE manual=0",id,item,f.path("slot").asInt(),ms,tag,anchor,String.format(Locale.ROOT,"%s · %s · 余弦 %.3f · 对照差 %+.3f",hit.path("model").asText("SigLIP"),hit.path("scope").asText("全图"),hit.path("cos").asDouble(),hit.path("margin").asDouble()));
      }
    }
    var moves=Movement240.all(v.path("sequence"));
    var specific=new HashSet<String>();
    for(var motion:moves){
      String tag=motion.path("tag").asText();
      if(book.disabled.contains(tag)||!book.rules.path(tag).path("mode").asText().equals("sequence")
          ||blocked.contains(tag)||tune.rank(motion,true,kind)!=2)continue;
      String point=motion.path("item").asText()+":"+motion.path("window").path("shot").asText();
      if(tag.equals("手势舞"))specific.add(point);
      else if(specific.contains(point))continue;
      tags.add(tag);
      String itemKey=motion.path("item").asText()+":";
      var anchor="seq:local:"+itemKey+motion.path("startAnchor").asText()+":"+tag;
      String subject=subjects.getOrDefault(itemKey+motion.path("startAnchor").asText(),"");
      if(!subject.equals(subjects.get(itemKey+motion.path("endAnchor").asText())))subject="";
      Evidence250.store(db,id,anchor,motion,motion.path("end").asLong(),subject);
      db.write("INSERT INTO ai_hit VALUES(?,?,?,?,0,?,?,?) ON CONFLICT(work,tag,frame) DO UPDATE SET basis=excluded.basis WHERE manual=0",
          id,motion.path("item").asLong(),motion.path("slot").asInt(),motion.path("ms").asLong(),tag,anchor,
          String.format(Locale.ROOT,"%s · %.1f 至 %.1f 秒 · %d 次局部变化 · 余弦 %.3f",
              motion.path("basis").asText("连续动作"),
              motion.path("ms").asLong()/1000d,motion.path("end").asLong()/1000d,
              motion.path("window").path("changes").asInt(),motion.path("cos").asDouble()));
    }
    return tags;
  }
}
