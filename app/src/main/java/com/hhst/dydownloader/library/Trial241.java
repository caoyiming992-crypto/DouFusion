package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import android.os.SystemClock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.flutter.plugin.common.MethodCall;
import static com.hhst.dydownloader.library.Vision.json;

/** A durable comparison has a fixed work set. A new save cannot silently enlarge the signed-off batch. */
final class Trial241 {
  static final long DAY=86400000L;
  final Rule241 rules;
  final AiIndex db;
  final AiLibrary ai;
  Trial241(AiLibrary ai)throws IOException{this.ai=ai;db=ai.index;rules=new Rule241(ai);}
  static final String WAITING="SELECT 1 FROM df_dry WHERE state='等待' LIMIT 1";
  static final String GONE="本次依据已变，请更新比较后重新确认";
  static final String SUBSET="SELECT count(*) FROM df_dry_item WHERE batch=?";
  static final String STAMP="""
      coalesce((SELECT revision FROM df_media m WHERE m.work=w.id),0)||':'||
      coalesce((SELECT n FROM df_edit_rev e WHERE e.work=w.id),0)||':'||
      coalesce((SELECT stamp FROM df_profile p WHERE p.work=w.id),0)
      """;
  String signature(JsonNode spec){
    var keys=new HashSet<String>();Rule241.inputs(spec.path("tree"),keys);
    return GarmentVision.PIPELINE+"/"+ai.precision()+"/"+ai.shared.getLong("dictionary",1)+"/"+
      db.value("SELECT n FROM df_conditions")+"/"+(keys.stream().anyMatch(k->k.startsWith("s|"))?db.value("SELECT n FROM df_revision"):0)
      +"/"+ai.shared.getBoolean("title231",false);
  }
  String command(MethodCall call,String key,List<Long> ids)throws IOException{
    MethodCall filter=key.equals("start")&&"筛选".equals(call.argument("range"))
      ?new SmartGroups(ai).prepare(call.argument("filter")):null;
    if(LibraryLock.blocked(ai.context))return "请解锁媒体库";
    return db.db.runInTransaction(()->{
      if(key.equals("start"))return start(call,ids,filter);
      long batch=((Number)call.argument("batch")).longValue();
      var found=db.rows("SELECT * FROM df_dry WHERE batch=?",batch);
      if(found.isEmpty())return "试运行已清理";
      var task=found.get(0);
      String state=(String)task.get("state"),stage=(String)task.get("stage");
      boolean test=stage.equals("试运行");
      var spec=Rule241.obj((String)task.get("spec"));
      String id=(String)task.get("id");
      switch(key){
        case "cancel" -> {
          if(!test)return "应用中的批次请暂停或撤销";
          db.write("DELETE FROM df_dry WHERE batch=?",batch);
          return "已取消 · 未改正式结果";
        }
        case "pause" -> {
          db.write("UPDATE df_dry SET state='暂停' WHERE batch=? AND state='等待'",batch);
          return "已暂停";
        }
        case "resume" -> {
          db.write("UPDATE df_dry SET state='等待',note='' WHERE batch=? AND state IN ('暂停','失败')",batch);
          return "已请求继续";
        }
        case "undo" -> {
          if(!stage.equals("应用"))return "没有可撤回的应用";
          db.write("UPDATE df_dry SET stage='撤销',state='等待',note='' WHERE batch=?",batch);
          return "开始撤销 · 仅移除此批仍拥有的结果";
        }
        case "update" -> {
          if(!test)return "已应用部分请先撤销或新建比较";
          if(rules.stale(spec))return Rule241.CHANGED;
          String problem=rules.validate(spec,true);
          if(!problem.isEmpty())return problem;
          boolean all=!signature(spec).equals(task.get("signature"));
          db.write("UPDATE df_dry_item SET state='待试',result=NULL,dirty=0,version=(SELECT "+STAMP+" FROM library_works w WHERE w.id=df_dry_item.work) WHERE batch=? AND (dirty=1 OR ?)",batch,all?1:0);
          db.write("UPDATE df_dry SET signature=?,expires=?,state='等待',note='',total=("+SUBSET+") WHERE batch=?",signature(spec),System.currentTimeMillis()+DAY,batch,batch);
          return "重新比较变化项";
        }
        case "apply" -> {
          if(!test)return "此批已提交，不会重复执行";
          if(!state.equals("可应用"))return "请等待比较完成";
          if(rules.requiresEnable(id))return Rule241.STOPPED;
          if(rules.stale(spec)||!signature(spec).equals(task.get("signature"))||expired(task)||missing(task)
              ||db.value(SUBSET+" AND (dirty=1 OR state<>'已试')",batch)>0)return stale(task);
          String err=rules.validate(spec,true);
          if(!err.isEmpty())return err;
          long rev=rules.store(spec);
          db.write("UPDATE df_rule SET enabled=1 WHERE id=?",id);
          db.write("UPDATE df_dry SET stage='应用',state='等待',rev=?,signature=?,note='' WHERE batch=?",rev,signature(spec),batch);
          return "开始应用 · 仅这批作品";
        }
        default -> throw new IllegalArgumentException("未知试运行操作");
      }
    });
  }
  private String start(MethodCall call,List<Long> ids,MethodCall filter){
    String token=Objects.toString(call.argument("token"),"");
    if(token.isBlank())return "请重新打开试运行";
    if(db.value("SELECT 1 FROM df_dry WHERE token=?",token)>0)return "试运行已建立";
    ObjectNode spec=json.valueToTree(call.argument("spec"));
    String err=rules.validate(spec,true);
    if(!err.isEmpty())return err;
    String id=spec.path("id").asText();
    if(rules.stale(spec))return Rule241.CHANGED;
    if(!spec.has("base"))spec.put("base",rules.revision(id));
    String range=Objects.toString(call.argument("range"),"");
    var args=new ArrayList<Object>();
    String where=switch(range){
      case "本条","选中" -> {
        args.add(json.valueToTree(ids).toString());
        yield "w.id IN(SELECT value FROM json_each(?))";
      }
      case "筛选" -> AiIndex.where(filter,ai.vocab.path("别名"),args);
      case "最近","全部" -> "1";
      default -> throw new IllegalArgumentException("请选择试运行范围");
    };
    if(range.equals("本条")&&ids.size()!=1)return "请指定单件作品";
    long now=System.currentTimeMillis();
    db.write("DELETE FROM df_dry WHERE stage='试运行' AND expires<?",now);
    db.write("INSERT INTO df_dry(id,spec,signature,expires,total,stage,state,token) VALUES(?,?,?,?,0,'试运行','等待',?)",id,spec.toString(),signature(spec),now+DAY,token);
    long batch=db.value("SELECT batch FROM df_dry WHERE token=?",token);
    args.add(0,batch);
    db.write("INSERT INTO df_dry_item(batch,work,version) SELECT ?,w.id,"+STAMP+
      " FROM library_works w WHERE "+where+(range.equals("最近")?" ORDER BY w.savedAt DESC,w.id DESC LIMIT 20":""),args.toArray());
    long n=db.value("SELECT changes()");
    if(n==0){
      db.write("DELETE FROM df_dry WHERE batch=?",batch);
      return "没有符合条件的作品";
    }
    db.write("UPDATE df_dry SET total=? WHERE batch=?",n,batch);
    return "试运行 "+n+" 件 · 不修改正式标签";
  }
  private boolean missing(Map<String,Object> t){return db.value(SUBSET,t.get("batch"))!=(long)t.get("total");}
  private boolean expired(Map<String,Object> t){
    return t.get("stage").equals("试运行")&&(long)t.get("expires")<System.currentTimeMillis();
  }
  String stale(Map<String,Object> row){
    db.write("UPDATE df_dry SET state='已变化',note=? WHERE batch=? AND state=? AND stage=? AND signature=? AND expires=?",
        GONE,row.get("batch"),row.get("state"),row.get("stage"),row.get("signature"),row.get("expires"));
    return GONE;
  }
  Map<String,Object> scope(MethodCall call)throws IOException{
    var args=new ArrayList<Object>();
    var qry="SELECT count(*) FROM library_works w";
    long all=db.value(qry);
    var answer=new HashMap<String,Object>();
    answer.put("all",all);
    if(call.hasArgument("filter")){
      var filter=new SmartGroups(ai).prepare(call.argument("filter"));
      answer.put("subset",db.value(qry+" WHERE "+AiIndex.where(filter,ai.vocab.path("别名"),args),args.toArray()));
    }
    return answer;
  }
  Map<String,Object> page(MethodCall call){
    long batch=call.argument("batch") instanceof Number n?n.longValue():0;
    String group=Objects.toString(call.argument("group"),"");
    int offset=call.argument("offset") instanceof Number n?n.intValue():0;
    String token=Objects.toString(call.argument("token"),"");
    var all=db.rows("""
        SELECT d.*, (SELECT count(*) FROM df_dry_item i WHERE i.batch=d.batch AND i.state<>'待试') tested,
        (SELECT count(*) FROM df_dry_item i WHERE i.batch=d.batch AND i.state='已用') applied,
        (SELECT count(*) FROM df_dry_item i WHERE i.batch=d.batch AND i.dirty=1 AND i.state='已试') stale
        FROM df_dry d WHERE (stage<>'试运行' OR expires>=?) AND (?=0 OR batch=?)
        AND (?='' OR token=?) ORDER BY batch DESC LIMIT 30""",System.currentTimeMillis(),batch,batch,token,token);
    if(all.isEmpty()||batch==0)return Map.of("tasks",all);
    var counts=db.rows("""
        SELECT json_extract(result,'$.state') category,count(*) n,
         sum(json_array_length(result,'$.plus')) added,sum(json_array_length(result,'$.minus')) removed
        FROM df_dry_item WHERE batch=? AND result IS NOT NULL GROUP BY category""",batch);
    var rows=db.rows("""
        SELECT work id,w.text,w.kind,i.state,json_remove(i.result,'$.observation') result,i.dirty FROM df_dry_item i JOIN library_works w ON w.id=i.work
        WHERE batch=? AND (?='' OR json_extract(result,'$.state')=?) ORDER BY work DESC LIMIT 40 OFFSET ?""",batch,group,group,offset);
    return Map.of("tasks",all,"counts",counts,"items",rows);
  }
  boolean step(AiFrames.Guard guard,Device231 driver)throws IOException{
    var all=db.rows("SELECT * FROM df_dry WHERE state='等待' ORDER BY batch LIMIT 1");
    if(all.isEmpty())return false;
    var t=all.get(0);
    long batch=(long)t.get("batch");
    var spec=Rule241.obj((String)t.get("spec"));
    String stage=(String)t.get("stage");
    boolean undo=stage.equals("撤销"),apply=stage.equals("应用");
    if(!undo&&(expired(t)||missing(t)||!signature(spec).equals(t.get("signature")))){
      stale(t);return true;
    }
    long start=SystemClock.elapsedRealtime();
    if(!undo&&!apply){
      var list=db.rows("SELECT work,dirty FROM df_dry_item WHERE batch=? AND state='待试' ORDER BY work DESC LIMIT 1",batch);
      if(!list.isEmpty()){
        long work=(long)list.get(0).get("work");
        if((long)list.get(0).get("dirty")!=0){stale(t);return true;}
        var result=inspect(work,spec,guard,driver);
        guard.check();
        db.db.runInTransaction(()->{
          if(!unchanged(t))return;
          db.write("UPDATE df_dry_item SET result=?,state='已试' WHERE batch=? AND work=? AND dirty=0",result.toString(),batch,work);
          if(db.value("SELECT changes()")==0)stale(t);
          spent(batch,start);
        });
        return true;
      }
      if(db.value(SUBSET+" AND dirty=1",batch)>0){stale(t);return true;}
    }else{
      var chunk=db.rows("SELECT * FROM df_dry_item WHERE batch=? AND state=? ORDER BY work LIMIT 12",batch,undo?"已用":"已试");
      if(!chunk.isEmpty()){
        for(var item:chunk){
          guard.check();
          boolean done=db.db.runInTransaction(()->{
            if(!unchanged(t))return false;
            if(undo)restore(t,item);
            else if(!commit(t,item,spec))return false;
            return true;
          });
          if(!done)break;
        }
        spent(batch,start);return true;
      }
    }
    db.write("UPDATE df_dry SET state=? WHERE batch=? AND state='等待' AND stage=? AND signature=? AND expires=?",undo?"已撤销":apply?"已应用":"可应用",batch,stage,t.get("signature"),t.get("expires"));
    return true;
  }
  boolean unchanged(Map<String,Object> t){
    return db.value("SELECT 1 FROM df_dry WHERE batch=? AND state='等待' AND stage=? AND signature=? AND expires=?",t.get("batch"),t.get("stage"),t.get("signature"),t.get("expires"))>0;
  }
  private void spent(long batch,long start){db.write("UPDATE df_dry SET elapsed=elapsed+? WHERE batch=?",SystemClock.elapsedRealtime()-start,batch);}
  private ObjectNode inspect(long work,JsonNode spec,AiFrames.Guard guard,Device231 driver)throws IOException{
    var keys=new HashSet<String>(); Rule241.inputs(spec.get("tree"),keys);
    boolean visual=keys.stream().anyMatch(x->x.startsWith("v|"));
    JsonNode evidence=null;
    if(visual&&db.value("SELECT 1 FROM df_profile WHERE work=? AND partial=0 AND json_extract(features,'$.pipeline')=?",work,GarmentVision.PIPELINE)==0){
      try{
        Device231.beforeStep(guard);
        var probe=driver.collect(work,guard,false);
        var mini=json.createObjectNode();
        if(probe.data().has("sequence"))mini.set("sequence",probe.data().get("sequence"));
        for(var frame:probe.data().path("vectors")){
          var a=mini.withArray("vectors").addObject();
          for(String key:List.of("item","track","anchor","ms","slot","matches","continuity"))
            if(frame.has(key))a.set(key,frame.get(key));
          if(frame.path("motion").has("shot"))a.putObject("motion").set("shot",frame.get("motion").get("shot"));
        }
        evidence=mini;
      }catch(AiLibrary.Halt h){
        if(!"已隔离".equals(h.getMessage()))throw h;
      }catch(IOException|SecurityException|IllegalArgumentException e){
        return json.createObjectNode().put("state","不可读").put("reason",e instanceof SecurityException?"读取权限已变化":"暂时无法提取画面，请检查原件").setAll(empty());
      }
    }
    var result=rules.evaluate(new Facts241(ai,work,evidence),spec);
    if(evidence!=null)result.set("observation",evidence);
    return result;
  }
  private static ObjectNode empty(){
    var n=json.createObjectNode();
    for(String k:List.of("hits","plus","minus","hints","proof"))n.putArray(k);
    return n;
  }
  private boolean commit(Map<String,Object> task,Map<String,Object> item,ObjectNode spec){
    long work=(long)item.get("work"),batch=(long)task.get("batch");
    String id=(String)task.get("id");
    if(!signature(spec).equals(task.get("signature"))||db.value("SELECT 1 FROM df_dry_item WHERE batch=? AND work=? AND dirty=0 AND state='已试' AND version=(SELECT "+STAMP+" FROM library_works w WHERE w.id=?)",batch,work,work)==0){
      stale(task);return false;
    }
    var prior=db.rows("SELECT * FROM df_link WHERE id=? AND work=?",id,work);
    db.write("UPDATE df_dry_item SET state='已用',prior=? WHERE batch=? AND work=?",prior.isEmpty()?null:json.valueToTree(prior.get(0)).toString(),batch,work);
    var result=Rule241.obj((String)item.get("result"));
    if(!result.path("state").asText().equals("不可读"))rules.put(work,(long)task.get("rev"),batch,spec,result);
    return true;
  }
  private void restore(Map<String,Object> t,Map<String,Object> item){
    long work=(long)item.get("work"),batch=(long)t.get("batch");String id=(String)t.get("id");
    db.write("UPDATE df_dry_item SET state='已撤' WHERE batch=? AND work=?",batch,work);
    if(db.value("SELECT 1 FROM df_link WHERE work=? AND id=? AND batch=?",work,id,batch)==0)return;
    db.write("DELETE FROM ai_hit WHERE work=? AND frame GLOB ?",work,"rule:"+id+":*");
    db.write("DELETE FROM df_link WHERE work=? AND id=?",work,id);
    String prior=(String)item.get("prior");
    while(prior!=null){
      var old=Rule241.obj(prior);
      long prev=old.path("batch").asLong();
      if(prev>0&&db.value("SELECT 1 FROM df_dry WHERE batch=? AND stage='撤销'",prev)>0){
        var back=db.rows("SELECT prior FROM df_dry_item WHERE work=? AND batch=?",work,prev);
        prior=back.isEmpty()?null:(String)back.get(0).get("prior");
        continue;
      }
      db.write("INSERT INTO df_link VALUES(?,?,?,?,?)",id,work,old.get("rev").asLong(),prev,old.path("result").asText());
      db.write("INSERT INTO df_rejudge VALUES(?,1) ON CONFLICT(work) DO UPDATE SET seq=seq+1",work);
      break;
    }
  }
}
