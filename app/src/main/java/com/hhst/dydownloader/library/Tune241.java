package com.hhst.dydownloader.library;

import java.io.IOException;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import static com.hhst.dydownloader.library.Vision.json;

/** Model margins are compared only inside one label, tower, crop type, media kind and pipeline. */
final class Tune241 {
  static final String INHERIT="继承默认",DYNAMIC="自适应";
  static final List<String> MODES=List.of(INHERIT,"非常宽松","宽松","均衡","严格",DYNAMIC);
  final AiIndex db;
  final Map<String,Integer> fixed=new HashMap<>(),calibrated=new HashMap<>();
  static int adjustment(String mode){
    return switch(mode){case "非常宽松"->-2; case "宽松"->-1; case "严格"->2;default->0;};
  }
  static String space(JsonNode h,String kind){
    return GarmentVision.PIPELINE+" · "+h.path("model").asText()+" · "+h.path("scope").asText()+" · "+kind;
  }
  Tune241(AiIndex db){
    this.db=db;
    for(var item:db.rows("SELECT t.tag,t.mode,s.space,s.adjust FROM df_tune t LEFT JOIN df_scale s ON s.tag=t.tag AND s.rev=t.rev")){
      String tag=(String)item.get("tag"),mode=(String)item.get("mode");
      if(mode.equals(DYNAMIC)&&item.get("adjust")!=null)calibrated.put(tag+"|"+item.get("space"),((Long)item.get("adjust")).intValue());
      else fixed.put(tag,adjustment(mode));
    }
  }
  private static boolean sequence(String tag){return tag.equals("手势舞")||tag.equals("舞蹈");}
  private static final String MOVES="json_each(json_insert(coalesce(json_extract(p.features,'$.sequence.others'),'[]'),'$[#]',json_extract(p.features,'$.sequence'))) h";
  static int rank(boolean accepted,double margin,int level){
    // A counter-example never becomes a positive by turning the dial.
    if(!accepted)return level<0&&margin>=.006*level?1:0;
    return level<=0||margin>=.010*level?2:0;
  }
  int rank(JsonNode h,boolean accepted,String kind){
    if(!accepted&&!h.path("why").asText().equals("与相近物品难区分"))return 0;
    String tag=h.path("tag").asText();
    int step=calibrated.isEmpty()?fixed.getOrDefault(tag,0):calibrated.getOrDefault(tag+"|"+space(h,kind),fixed.getOrDefault(tag,0));
    return rank(accepted,h.path("margin").asDouble(),step);
  }
  record Labeled(boolean positive,double margin){}
  record Fit(int step,int pos,int neg,int before,int after,String note){}
  static Fit fit(List<Labeled> samples){
    int p=0,n=0;
    for(var sample:samples)if(sample.positive)p++;else n++;
    if(p<3||n<3)return new Fit(0,p,n,n,n,"同条件正反例各需至少 3 件，使用默认");
    // A detector can have a minimum margin above the first step. Evaluate the actual
    // decision function, and take the smallest equally effective, lossless change.
    int best=0,remaining=n;
    for(int step=1;step<=adjustment("严格");step++){
      int falsePositives=0,missed=0;
      for(var sample:samples){
        boolean kept=rank(true,sample.margin,step)==2;
        if(sample.positive&&!kept)missed++;
        if(!sample.positive&&kept)falsePositives++;
      }
      if(missed>0)break;
      if(n-falsePositives>=2&&falsePositives<remaining){
        best=step;remaining=falsePositives;
      }
    }
    return new Fit(best,p,n,n,remaining,best==0?"未发现无损收益，使用默认":
        "保留训练正例，对照差收紧 "+(best==1?"0.01":"0.02"));
  }
  static String mode(AiIndex db,String tag){
    var r=db.rows("SELECT mode FROM df_tune WHERE tag=?",tag);
    return r.isEmpty()?INHERIT:(String)r.get(0).get("mode");
  }
  static String set(AiLibrary ai,String tag,String mode)throws IOException{
    if(!MODES.contains(mode))return "请选择档位";
    var error=new Rule241(ai).problem(tag);
    if(!error.isEmpty())return error;
    var db=ai.index;
    if(mode(db,tag).equals(mode))return "档位未变";
    return db.db.runInTransaction(()->{
      if(LibraryLock.blocked(ai.context))return "请解锁媒体库";
      db.write("""
          INSERT INTO df_tune(tag,mode,rev,stamp) VALUES(?,?,1,?)
          ON CONFLICT(tag) DO UPDATE SET mode=excluded.mode,rev=rev+1,stamp=excluded.stamp""",tag,mode,System.currentTimeMillis());
      db.write("DELETE FROM df_adapt WHERE tag=?",tag);
      if(mode.equals(DYNAMIC))db.write("INSERT INTO df_adapt VALUES(?,0)",tag);
      ai.shared.edit().remove("apply."+tag).commit();
      new Local23(ai).revoke(tag);
      db.write("INSERT INTO df_focus(tag) VALUES(?) ON CONFLICT(tag) DO UPDATE SET cursor=0",tag);
      Rule241.refresh(db);
      return "已更新 · 原有人工标注不变";
    });
  }
  static boolean calibrate(AiIndex db,AiFrames.Guard guard)throws IOException{
    var tasks=db.rows("SELECT a.tag,a.gen,t.mode,t.rev FROM df_adapt a JOIN df_tune t USING(tag) LIMIT 1");
    if(tasks.isEmpty())return false;
    var task=tasks.get(0);
    String tag=(String)task.get("tag");
    var samples=new HashMap<String,List<Labeled>>();
    var seen=new HashSet<String>();
    // One strongest witness per training work and space. Never select thresholds on the holdout set.
    var candidates=db.rows("""
        SELECT p.work,p.fingerprint,w.accountKey,w.kind,f.vote FROM ai_feedback f JOIN df_profile p ON f.work=p.work
        JOIN library_works w ON p.work=w.id WHERE f.tag=? AND f.learn=1 AND p.partial=0 AND f.vote<>0
        AND json_extract(p.features,'$.pipeline')=? AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
        AND f.tag NOT IN(SELECT tag FROM df_limited)
        AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=w.id AND verify=1)
        AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback b ON a.feedback=b.id WHERE b.work=f.work)
        AND """+" "+Device231.SAFE+" ORDER BY f.id DESC",tag,GarmentVision.PIPELINE);
    for(var row:candidates){
      guard.check();
      if(!seen.add("p"+row.get("fingerprint"))||!row.get("accountKey").equals("")&&!seen.add("a"+row.get("accountKey")))continue;
      var scores=new HashMap<String,Double>();
      for(var x:db.rows(sequence(tag)?
          "SELECT h.value evidence FROM df_profile p,"+MOVES+" WHERE p.work=? AND json_extract(h.value,'$.tag')=?":"""
          SELECT h.value evidence FROM df_profile p,json_each(p.features,'$.vectors') f,json_each(f.value,'$.matches') h
          WHERE p.work=? AND json_extract(h.value,'$.tag')=? AND json_extract(f.value,'$.track') NOT IN ('cover','preview')
          """,row.get("work"),tag)){
        var h=json.readTree((String)x.get("evidence"));
        scores.merge(space(h,(String)row.get("kind")),h.path("margin").asDouble(),Math::max);
      }
      scores.forEach((key,m)->samples.computeIfAbsent(key,k->new ArrayList<>()).add(new Labeled((long)row.get("vote")>0,m)));
    }
    if(samples.isEmpty())samples.put("暂无可比依据",List.of());
    db.db.runInTransaction(()->{
      long rev=(long)task.get("rev")+1;
      if(db.value("SELECT 1 FROM df_tune t JOIN df_adapt a USING(tag) WHERE t.tag=? AND t.rev=? AND t.mode='自适应' AND a.gen=?",tag,rev-1,task.get("gen"))==0)return;
      db.write("UPDATE df_tune SET rev=?,stamp=? WHERE tag=?",rev,System.currentTimeMillis(),tag);
      samples.forEach((space,list)->{
        var x=fit(list);
        db.write("INSERT INTO df_scale VALUES(?,?,?,?,?,?,?,?,?,?)",tag,space,rev,x.step,x.pos,x.neg,x.before,x.after,x.note,System.currentTimeMillis());
      });
      db.write("DELETE FROM df_adapt WHERE tag=?",tag);
      Rule241.refresh(db);
    });
    return true;
  }
  static Map<String,Object> status(AiLibrary ai,String tag,String sample)throws IOException{
    var db=ai.index;
    var model=new Local23(ai);
    var hidden=new Rule241(ai).problem(tag);
    var info=new HashMap<String,Object>();
    info.put("blocked",hidden);
    if(!hidden.isEmpty())return info;
    info.put("available",Encoder231.supports(ai.context,tag));
    info.put("mode",mode(db,tag));info.put("grade",model.validation(tag));
    info.put("history",db.rows("SELECT * FROM df_scale WHERE tag=? ORDER BY rev DESC LIMIT 10",tag));
    info.put("learning",db.rows("""
        SELECT f.vote,count(*) n FROM ai_feedback f WHERE f.tag=? AND f.learn=1 AND f.id=(
        SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag) GROUP BY f.vote""",tag));
    if(MODES.contains(sample)){
      var next=new Tune241(db);
      if(!sample.equals(DYNAMIC)||!mode(db,tag).equals(DYNAMIC))next.calibrated.clear();
      next.fixed.put(tag,adjustment(sample));
      info.put("comparison",next.compare(tag));
    }
    return info;
  }
  private Map<String,Integer> compare(String tag)throws IOException{
    var before=new Tune241(db);
    var old=new HashSet<Object>();var after=new HashSet<Object>();var hints=new HashSet<Object>();
    for(var row:db.rows((sequence(tag)?
        "SELECT w.id,w.kind,h.value evidence,1 accepted FROM df_profile p JOIN library_works w ON w.id=p.work,"+MOVES+" WHERE ": """
        SELECT w.id,w.kind,h.value evidence,s.value='matches' accepted FROM df_profile p
        JOIN library_works w ON w.id=p.work,json_each(p.features,'$.vectors') f,
        json_each('["matches","decisions"]') s,json_each(f.value,'$.'||s.value) h
        WHERE json_extract(f.value,'$.track') NOT IN ('cover','preview') AND """+" ")+"""
        json_extract(p.features,'$.pipeline')=? AND json_extract(h.value,'$.tag')=?
        AND NOT EXISTS(SELECT 1 FROM ai_hit WHERE work=p.work AND tag=? AND manual<>0)
        AND """+" "+Device231.SAFE,GarmentVision.PIPELINE,tag,tag)){
      var h=json.readTree((String)row.get("evidence"));String kind=(String)row.get("kind");
      boolean accepted=(long)row.get("accepted")==1;
      if(before.rank(h,accepted,kind)==2)old.add(row.get("id"));
      switch(rank(h,accepted,kind)){
        case 1 -> hints.add(row.get("id"));
        case 2 -> after.add(row.get("id"));
      }
    }
    hints.removeAll(after);
    return Map.of("before",old.size(),"after",after.size(),"ideas",hints.size());
  }
}
