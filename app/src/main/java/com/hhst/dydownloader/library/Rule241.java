package com.hhst.dydownloader.library;

import java.io.IOException;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.flutter.plugin.common.MethodCall;
import static com.hhst.dydownloader.library.Vision.*;

/** Immutable condition revisions. The selected revision is independent of a saved draft. */
final class Rule241 {
  final AiLibrary ai;
  final AiIndex db;
  final AiRules book;
  final Set<String> custom=new HashSet<>();
  static final String TODO="SELECT 1 FROM df_regrade UNION ALL SELECT 1 FROM df_adapt UNION ALL SELECT 1 FROM df_rejudge UNION ALL SELECT 1 FROM df_dry WHERE state='等待' LIMIT 1";
  static final String LINKS="SELECT l.*,r.enabled FROM df_link l JOIN df_rule r USING(id) ";
  Rule241(AiLibrary ai)throws IOException{
    this.ai=ai;db=ai.index;book=ai.book();
    for(var p:db.rows("SELECT tag FROM df_private"))custom.add((String)p.get("tag"));
  }
  String problem(String word){
    var rule=book.rules.path(word);
    if(!word.equals(AiRules.canonical(word,ai.vocab.path("别名"))))return "请选用规范词，不能用别名覆盖";
    if(ACCOUNT.contains(word)||PRIVATE.contains(word)||word.equals("限制展示")||
        Set.of("behavior","manual","account","adult").contains(rule.path("mode").asText())
        ||db.value("SELECT 1 FROM df_limited WHERE tag=?",word)>0)return "该条件属于专用或受保护范围";
    if(book.disabled.contains(word))return "此条件已停用，请先恢复";
    if(rule.isMissingNode()&&!custom.contains(word))return "找不到标签，请先创建";
    return "";
  }
  private String check(JsonNode t,int depth,Set<String> leaves,Set<String> outputs){
    if(depth>5||leaves.size()>=32)return "条件过多或嵌套过深";
    if(t.isTextual()){
      String key=t.asText();
      if(key.length()<3||key.charAt(1)!='|'||"vkmtsb".indexOf(key.charAt(0))<0)return "未选择条件来源";
      String name=key.substring(2);
      if(outputs.contains(name))return "不能用输出词作为自身条件";
      leaves.add(key);
      return problem(name);
    }
    if(!t.isArray()||t.size()<2||t.size()>17||!Set.of("all","any","not").contains(t.path(0).asText()))return "请补全条件";
    if(t.get(0).asText().equals("not")&&t.size()!=2)return "排除只能指定一个条件或条件组";
    for(int n=1;n<t.size();n++){
      String error=check(t.get(n),depth+1,leaves,outputs);
      if(!error.isEmpty())return error;
    }
    return "";
  }
  static void inputs(JsonNode tree,Set<String> keys){
    if(tree.isTextual())keys.add(tree.asText());
    else for(int n=1;n<tree.size();n++)inputs(tree.get(n),keys);
  }
  String validate(JsonNode s,boolean cycles){
    if(!s.path("id").asText().matches("[a-zA-Z0-9_-]{1,48}")||s.path("name").asText().isBlank()||s.path("name").asText().length()>48)return "请填写规则名称";
    if(!s.path("tags").isArray()||s.path("tags").isEmpty()||s.path("tags").size()>12)return "请选择输出标签";
    var targets=new LinkedHashSet<String>();
    for(var output:s.path("tags")){
      String tag=output.asText(),failure=problem(tag);
      if(!failure.isEmpty())return failure;
      if(!targets.add(tag))return "重复的输出标签";
      if(s.path("auto").asBoolean()&&Set.of("personal","sequence","style").contains(book.rules.path(tag).path("mode").asText()))
        return "此词需要独立验证或时序依据，请改为仅建议";
    }
    String scope=s.path("scope").asText();
    int min=s.path("min").asInt(1),gap=s.path("gap").asInt(0);
    if(!Set.of("work","frame","person").contains(scope)||!Set.of("全部","实况","图片","视频").contains(s.path("media").asText()))return "请选择判断范围";
    if(min<1||min>32||gap<0||gap>10000||gap>0&&min<2||scope.equals("work")&&(min>1||gap>0))return "请按画面设置帧数及间隔";
    var keys=new HashSet<String>();
    String err=check(s.path("tree"),0,keys,targets);
    if(!err.isEmpty()||!cycles)return err;
    if(!scope.equals("work")&&keys.stream().anyMatch(k->"mts".indexOf(k.charAt(0))>=0))return "作品级条件无法证明同框，请选画面或框选条件";
    // Include every live revision and draft in the dependency check, even though derived hits never feed back.
    var edges=new HashMap<String,Set<String>>();
    for(var r:db.rows("SELECT DISTINCT f.spec FROM df_formula f JOIN df_rule r ON f.id=r.id WHERE f.id<>? AND (r.rev=f.rev OR r.live=f.rev OR EXISTS(SELECT 1 FROM df_link WHERE id=f.id AND rev=f.rev))",s.path("id").asText())){
      var other=obj((String)r.get("spec"));var src=new HashSet<String>();
      inputs(other.get("tree"),src);
      for(var out:other.path("tags"))for(var x:src)edges.computeIfAbsent(out.asText(),k->new HashSet<>()).add(x.substring(2));
    }
    var seen=new HashSet<String>();var q=new ArrayDeque<String>();
    for(String k:keys)q.offer(k.substring(2));
    while(!q.isEmpty()){
      var x=q.remove();
      if(targets.contains(x))return "条件与其他规则构成循环";
      if(seen.add(x))q.addAll(edges.getOrDefault(x,Set.of()));
    }
    return "";
  }
  static ObjectNode obj(String value){
    try{return (ObjectNode)json.readTree(value);}
    catch(IOException e){throw new IllegalStateException("无法读取本机规则",e);}
  }
  long revision(String id){return db.value("SELECT rev FROM df_rule WHERE id=?",id);}
  boolean stale(JsonNode spec){
    return spec.has("base")&&spec.path("base").asLong()!=revision(spec.path("id").asText());
  }
  static final String CHANGED="规则版本已变，请重新打开";
  boolean requiresEnable(String id){
    return db.value("SELECT 1 FROM df_rule WHERE id=? AND enabled=0 AND (live>0 OR EXISTS(SELECT 1 FROM df_link WHERE id=df_rule.id))",id)>0;
  }
  static final String STOPPED="规则已停用，请先启用或另建规则";
  String command(MethodCall call,String action){
    if(LibraryLock.blocked(ai.context))return "请解锁媒体库";
    ObjectNode s=json.valueToTree(call.argument("spec"));
    String id=s.path("id").asText();
    if(!id.matches("[a-zA-Z0-9_-]{1,48}"))return "请重新选择规则";
    return db.db.runInTransaction(()->{
      if(stale(s))return CHANGED;
      if(Set.of("new","draft").contains(action)){
        var err=validate(s,true);
        if(!err.isEmpty())return err;
        if(action.equals("new")&&requiresEnable(id))return STOPPED;
        long rev=store(s);
        if(action.equals("draft"))return "已保存草稿";
        db.write("UPDATE df_rule SET live=?,enabled=1,watermark=(SELECT coalesce(max(id),0) FROM resources) WHERE id=?",rev,id);
        return "仅对新作品启用，既有结果不变";
      }
      var all=db.rows("SELECT live,rev FROM df_rule WHERE id=?",id);
      if(all.isEmpty())return CHANGED;
      if(action.equals("delete")){
        withdraw(id);
        db.write("DELETE FROM df_rule WHERE id=?",id);
        db.write("DELETE FROM df_dry WHERE id=?",id);
      }else if((long)all.get(0).get("live")==0&&db.value("SELECT 1 FROM df_link WHERE id=? LIMIT 1",id)==0)
        return "草稿还没有启用，请编辑后选择新作或试运行";
      else if(action.equals("off")){
        db.write("UPDATE df_rule SET enabled=0 WHERE id=?",id);
        withdraw(id);
      }else if(action.equals("on")){
        var versions=effective(id);
        String summary=resume(versions,(long)all.get(0).get("rev"));
        if(!summary.equals(s.path("resume").asText("")))return "请确认实际生效的版本后再启用";
        for(var version:versions){
          var err=validate(obj((String)version.get("spec")),true);
          if(!err.isEmpty())return "v"+version.get("rev")+" · "+err;
        }
        db.write("UPDATE df_rule SET enabled=1 WHERE id=?",id);
        dirty(id);
      }else return "无法执行此操作";
      tick();
      return action.equals("on")?"已启用，正在复核":action.equals("off")?"已停用并撤回此规则来源":"已删除规则，原始标注保留";
    });
  }
  long store(JsonNode s){
    String id=s.path("id").asText();
    long stamp=System.currentTimeMillis();
    db.write("INSERT INTO df_rule(id,rev,updated) VALUES(?,1,?) ON CONFLICT(id) DO UPDATE SET rev=rev+1,updated=excluded.updated",id,stamp);
    long rev=db.value("SELECT rev FROM df_rule WHERE id=?",id);
    db.write("INSERT INTO df_formula VALUES(?,?,?,?)",id,rev,s.toString(),stamp);
    tick();
    return rev;
  }
  void tick(){db.write("UPDATE df_conditions SET n=n+1");}
  private void withdraw(String id){
    db.write("DELETE FROM ai_hit WHERE frame GLOB ?", "rule:"+id+":*");
  }
  void dirty(String id){
    db.write("INSERT INTO df_rejudge SELECT work,1 FROM df_link WHERE id=? ON CONFLICT(work) DO UPDATE SET seq=seq+1",id);
  }
  static void refresh(AiIndex db){
    db.write("UPDATE df_conditions SET n=n+1");
    db.write("INSERT INTO df_rejudge SELECT DISTINCT l.work,1 FROM df_link l JOIN df_rule r USING(id) WHERE enabled=1 ON CONFLICT(work) DO UPDATE SET seq=seq+1");
  }
  ObjectNode evaluate(Facts241 facts,JsonNode s){
    String id=s.path("id").asText();
    facts.split(id);
    String err=validate(s,false);
    var result=json.createObjectNode();
    var decision=err.isEmpty()?facts.decide(s):new Pattern241.Decision(Pattern241.Truth.UNKNOWN,false,false,Set.of(),err);
    boolean auto=decision.confirmed()&&s.path("auto").asBoolean();
    String why=decision.reason();
    var add=new LinkedHashSet<String>();var conflicts=new LinkedHashSet<String>();
    var hits=result.putArray("hits");var hints=result.putArray("hints");
    Set<String> anchors=decision.frames().isEmpty()?Set.of(""):decision.frames();
    var proof=result.putArray("proof");
    for(String point:anchors){
      var anchor=facts.anchors.get(point);
      if(anchor!=null)proof.addObject().put("point",point).put("item",anchor.item()).put("slot",anchor.slot()).put("ms",anchor.ms());
    }
    for(var t:s.path("tags")){
      String tag=t.asText();
      if(facts.rejected.contains(tag)){
        if(decision.match()||decision.suggest())conflicts.add(tag);
        continue;
      }
      if(!auto){
        if((decision.match()||decision.suggest())&&!facts.fixed.contains(tag))hints.add(tag);
        continue;
      }
      add.add(tag);
      for(var point:anchors){
        var a=facts.anchors.getOrDefault(point,new Facts241.Anchor(0,0,-1));
        hits.addObject().put("tag",tag).put("item",a.item()).put("slot",a.slot()).put("ms",a.ms()).put("point",point);
      }
    }
    var absent=new LinkedHashSet<>(facts.own);absent.removeAll(add);
    String state=facts.isolated?"不可读":!conflicts.isEmpty()?"冲突":!absent.isEmpty()?"撤回":
      !add.isEmpty()?facts.own.containsAll(add)?"保持":"新增":
      decision.match()||decision.suggest()?"保持":decision.truth()==Pattern241.Truth.FALSE?"未命中":"证据不足";
    result.put("state",state).put("reason",conflicts.isEmpty()?why:"尊重人工排除 · "+String.join("、",conflicts))
        .put("truth",decision.truth().name()).put("authorized",auto);
    add.removeAll(facts.visible);
    boolean retained=absent.removeAll(facts.shared);
    result.put("retained",retained);
    result.set("plus",json.valueToTree(add));result.set("minus",json.valueToTree(absent));
    return result;
  }
  void put(long work,long rev,long batch,JsonNode spec,JsonNode result){
    String id=spec.path("id").asText(),prefix="rule:"+id+":";
    db.write("DELETE FROM ai_hit WHERE work=? AND frame GLOB ?",work,prefix+"*");
    for(var row:result.path("hits")){
      String note="组合规则 · "+spec.path("name").asText()+" · 版本 "+rev+" · "+result.path("reason").asText();
      db.write("INSERT INTO ai_hit VALUES(?,?,?,?,0,?,?,?)",work,row.path("item").asLong(),row.path("slot").asInt(),
        row.path("ms").asLong(),row.path("tag").asText(),prefix+row.path("point").asText(),note);
    }
    db.write("INSERT OR REPLACE INTO df_link VALUES(?,?,?,?,?)",id,work,rev,batch,result.toString());
    AnalysisJob.ruleWrites.set(true);
  }
  // All inference happened before this step. Bound lock time to one work and re-check the version inside the write.
  boolean refreshOne()throws IOException{
    var keys=db.rows("SELECT work,seq,(SELECT n FROM df_conditions) epoch FROM df_rejudge ORDER BY work DESC LIMIT 1");
    if(keys.isEmpty())return false;
    var key=keys.get(0);
    long work=(long)key.get("work");
    var matches=db.rows("""
        SELECT f.id,f.rev,f.spec,coalesce(l.batch,0) batch,json_extract(l.result,'$.observation') observation FROM df_rule r
        LEFT JOIN df_link l ON l.id=r.id AND l.work=?
        JOIN df_formula f ON f.id=r.id AND f.rev=coalesce(l.rev,r.live)
        WHERE r.enabled=1 AND (l.rev IS NOT NULL OR (r.live>0 AND r.watermark<?))
        ORDER BY r.id""",work,work);
    if(!matches.isEmpty()){
      var facts=new Facts241(ai,work,null);
      for(var row:matches){
        var s=obj((String)row.get("spec"));
        var evidence=row.get("observation") instanceof String text&&!facts.local?obj(text):null;
        var proof=evaluate(evidence==null?facts:new Facts241(ai,work,evidence),s);
        if(evidence!=null)proof.set("observation",evidence);
        row.put("proof",proof);row.put("data",s);
      }
    }
    db.db.runInTransaction(()->{
      if(db.value("SELECT 1 FROM df_rejudge WHERE work=? AND seq=? AND (SELECT n FROM df_conditions)=?",work,key.get("seq"),key.get("epoch"))==0)return;
      for(var row:matches)put(work,(long)row.get("rev"),(long)row.get("batch"),(JsonNode)row.get("data"),(JsonNode)row.get("proof"));
      db.write("DELETE FROM df_rejudge WHERE work=?",work);
    });
    return true;
  }
  Map<String,Object> hint(String type,String tag)throws IOException{
    String problem=problem(tag);
    if(!problem.isEmpty())return Map.of("note",problem);
    String note=switch(type){
      case "v"-> Encoder231.supports(ai.context,tag)?"按本机视觉证据判断":"没有直接识别能力，请改用人工或示例";
      case "k"-> "只使用已确认的画面依据，标题和人工标注不计";
      case "b"-> db.value("SELECT 1 FROM df_box WHERE tag=? AND vote=1 AND state='完成' LIMIT 1",tag)>0?"已有框选，需要同主体时还需明确归属":"需先在作品里框选教学";
      case "m"-> "仅作品级 · 只认你的明确决定";
      case "s"->new Local23(ai).validation(tag).get("auto").equals(true)?"仅作品级 · 个人预测已授权":"仅作品级 · 需示例，未达标时只给建议";
      case "t"-> ai.shared.getBoolean("title231",false)?"仅作品级 · 标题已开启":"尚未开启标题识别，结果为未知";
      default->"请选择条件来源";
    };
    return Map.of("note",note);
  }
  // A new draft need not be the version attached to older works.
  private List<Map<String,Object>> effective(String id){
    return db.rows("""
        SELECT f.id,f.rev,f.spec,(r.live=f.rev) future FROM df_formula f JOIN df_rule r ON r.id=f.id
        WHERE """+" "+(id.isEmpty()?"":"f.id=? AND ")+"""
          (f.rev=r.live OR EXISTS(SELECT 1 FROM df_link l WHERE l.id=f.id AND l.rev=f.rev))
        ORDER BY f.rev""",id.isEmpty()?new Object[0]:new Object[]{id});
  }
  private static String resume(List<Map<String,Object>> versions,long latest){
    if(versions.size()==1&&(long)versions.get(0).get("rev")==latest)return "";
    var lines=new StringJoiner("\n");
    for(var v:versions){
      var s=obj((String)v.get("spec"));
      lines.add(((long)v.get("future")==1?"新作":"已关联")+" v"+v.get("rev")+" · "+s.path("name").asText()
          +" · "+(s.path("auto").asBoolean()?"自动添加":"仅建议"));
    }
    return lines.toString();
  }

  private static final String SUGGESTED=AiIndex.NOT_EXAM+" AND "+Device231.SAFE+"""
         AND NOT EXISTS(SELECT 1 FROM df_rejudge d WHERE d.work=l.work)
         AND EXISTS(SELECT 1 FROM json_each(l.result,'$.hints') idea WHERE idea.value NOT IN (SELECT tag FROM df_limited)
           AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=l.work AND h.tag=idea.value))
      """;
  private static final String APPLIED="EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=l.work AND h.frame GLOB 'rule:'||l.id||':*' AND "+AiIndex.ACTIVE+")";
  static String filtered(boolean hints){
    return "EXISTS(SELECT 1 FROM df_link l JOIN df_rule r ON l.id=r.id WHERE l.work=w.id AND l.id=? AND r.enabled=1 AND "+
      (hints?SUGGESTED:APPLIED)+")";
  }
  Map<String,Object> page(long work){
    var list=db.rows("""
        SELECT r.*,f.spec,coalesce(t.bound,0) bound,coalesce(t.m,0) matches,coalesce(t.i,0) ideas FROM df_rule r
        JOIN df_formula f USING(id,rev) LEFT JOIN (SELECT l.id,count(*) bound,
        """+"sum(r.enabled AND "+APPLIED+") m,sum(r.enabled AND "+SUGGESTED+"""
        ) i FROM df_link l JOIN df_rule r USING(id) JOIN library_works w ON w.id=l.work
        GROUP BY l.id) t ON t.id=r.id ORDER BY r.updated DESC""");
    var versions=new HashMap<String,List<Map<String,Object>>>();
    for(var v:effective(""))versions.computeIfAbsent((String)v.get("id"),k->new ArrayList<>()).add(v);
    for(var row:list)row.put("resume",resume(versions.getOrDefault(row.get("id"),List.of()),(long)row.get("rev")));
    var info=db.rows("""
        SELECT l.id,l.rev,l.result,f.spec FROM df_link l JOIN df_formula f USING(id,rev) JOIN df_rule r USING(id)
        WHERE work=? AND r.enabled=1""",work);
    return Map.of("rules",list,"proofs",info,"title",ai.shared.getBoolean("title231",false),"pending",db.value("SELECT count(*) FROM df_rejudge"));
  }
}
