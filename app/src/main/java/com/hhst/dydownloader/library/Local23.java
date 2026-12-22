package com.hhst.dydownloader.library;

import android.graphics.BitmapFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Local examples are never added to provider prompts or to ai_hit. */
final class Local23 {
  final AiLibrary ai;
  final AiIndex db;
  Local23(AiLibrary ai){this.ai=ai;db=ai.index;}

  static void sample(ObjectNode saved,byte[] jpeg){sample(saved,jpeg,0,-1);}
  static void sample(ObjectNode saved,byte[] jpeg,long item,long ms){
    var options=new BitmapFactory.Options();options.inSampleSize=32;
    var im=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,options);
    if(im==null)return;
    try{
      saved.withArray("positions").addObject().put("item",item).put("ms",ms);
      var frame=saved.withArray("palette").addArray();
      for(int y=1;y<8;y+=2)for(int x=1;x<8;x+=2){
        int c=im.getPixel(x*im.getWidth()/8,y*im.getHeight()/8);
        for(int shift=16;shift>=0;shift-=8)frame.add((c>>shift)&255);
      }
    }finally{im.recycle();}
  }
  static ObjectNode vector(JsonNode data){
    var v=json.createObjectNode();
    var palette=data.path("palette");
    if(!palette.isEmpty())for(int i=0;i<48;i++){
      int sum=0;for(var f:palette)sum+=f.path(i).asInt();
      v.withArray("rgb").add(sum/palette.size());
    }
    v.put("frames",palette.size()).put("encoder","grid4-v2").put("rule",AiRules.REV).put("origin",data.path("origin").asText("原件或本机副本"));
    v.set("palette",palette);v.set("positions",data.path("positions"));
    var terms=v.putObject("terms");
    for(var h:data.path("hits")){
      if(h.path("candidate").asBoolean())continue;
      var tag=h.path("tag").asText();
      terms.put(tag,h.path("subject").asText()+"/"+h.path("signal").asText());
    }
    return v;
  }
  static String family(String id){return AiRules.PARENT.getOrDefault(id,id);}
  static Set<String> tokens(JsonNode v,String target,String focus){
    var keys=new HashSet<String>();
    v.path("terms").fields().forEachRemaining(e->{
      if(family(target).equals(family(e.getKey())))return;
      boolean motion=e.getValue().asText().matches(".*/(dance|duet|vocal|wardrobe|wardrobeContrast)");
      if(focus.equals("动作")&&!motion||focus.equals("穿搭")&&motion)return;
      keys.add(e.getKey());
      if(e.getValue().asText().length()>1)keys.add("@"+e.getValue().asText());
    });
    return keys;
  }
  static double similarity(JsonNode a,JsonNode b,String mask,String focus){
    if(a.has("embedding")||b.has("embedding")){
      if(!a.has("embedding")||!b.has("embedding")||!a.path("encoder").equals(b.path("encoder")))return 0;
      double sim=Encoder231.dot(Encoder231.unpack(a.get("embedding").asText()),Encoder231.unpack(b.get("embedding").asText()));
      return Math.max(0,Math.min(1,(sim-.69)/.31));
    }
    var x=tokens(a,mask,focus);var y=tokens(b,mask,focus);
    int size=x.size()*y.size();x.retainAll(y);
    double semantics=size==0?0:x.size()/Math.sqrt(size);
    if(size>0&&x.isEmpty())return 0;
    if(!a.has("rgb")||!b.has("rgb"))return semantics;
    int diff=0;
    for(int i=0;i<48;i++)diff+=Math.abs(a.path("rgb").get(i).asInt()-b.path("rgb").get(i).asInt());
    double pixels=Math.max(0,1-diff/4800d);
    return size==0?(focus.equals("综合")?pixels*.78:0):.55*semantics+.45*pixels;
  }
  record Neighbor(long work,String author,String fingerprint,double similarity,int vote){}
  record Score(double value,int n,int positive,List<Long> examples){}
  static Score rank(List<Neighbor> pool){
    var seen=new HashSet<String>();var authors=new HashMap<String,Integer>();
    pool.sort(Comparator.comparingDouble(Neighbor::similarity).reversed().thenComparingLong(Neighbor::work));
    double sum=0,weight=1;int pos=0;var examples=new ArrayList<Long>();
    for(var v:pool){
      if(v.vote==0||v.similarity<.63||!seen.add(v.fingerprint)||authors.merge(v.author,1,Integer::sum)>2)continue;
      double w=v.similarity*v.similarity;sum+=w*v.vote;weight+=w;examples.add(v.work);
      if(v.vote>0)pos++;
      if(examples.size()==5)break;
    }
    return new Score(sum/weight,examples.size(),pos,examples);
  }
  static final String FIELDS="p.work,p.features,p.fingerprint,p.source,w.accountKey";
  static final String FROM=" FROM df_profile p JOIN library_works w ON w.id=p.work ";
  static final String VOTES="SELECT "+FIELDS+",f.vote,f.tag"+FROM+"""
      JOIN ai_feedback f ON f.work=p.work WHERE f.learn=1 AND f.vote<>0
      AND NOT EXISTS(SELECT 1 FROM ai_feedback n WHERE n.work=f.work AND n.tag=f.tag AND n.id>f.id)
      AND p.partial=0 AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=f.work AND t.verify=1)
      AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback v ON v.id=a.feedback WHERE v.work=f.work)
      AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=f.work AND t.split='保留')
      AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=p.work AND h.tag='限制展示' AND h.manual=1)
      ORDER BY f.id DESC LIMIT 1500""";
  List<Map<String,Object>> examples;
  long examplesRevision=-1;
  List<Map<String,Object>> suggest(long id,JsonNode current,boolean adult,boolean blind)throws IOException{
    var out=new ArrayList<Map<String,Object>>();
    if(!ai.shared.getBoolean("personal",true)||(!current.has("rgb")&&current.path("terms").isEmpty()))return out;
    if(examples==null)examples=db.rows(VOTES);
    if(examples.isEmpty())return out;
    var pools=new TreeMap<String,List<Neighbor>>();
    String author="",source="";
    for(var w:db.rows("SELECT accountKey,sourceKey FROM library_works WHERE id=?",id)){
      author=Objects.toString(w.get("accountKey"),"");source=Objects.toString(w.get("sourceKey"),"");
    }
    var book=ai.book();
    var privateTags=new HashSet<String>();
    for(var item:db.rows("SELECT tag FROM df_private"))privateTags.add((String)item.get("tag"));
    for(var row:examples){
      long work=(long)row.get("work");String tag=(String)row.get("tag");
      if(work==id||book.disabled.contains(tag)||!source.isEmpty()&&source.equals(row.get("source"))||
          blind&&!author.isEmpty()&&author.equals(row.get("accountKey")))continue;
      String mode=book.rules.path(tag).path("mode").asText();
      if(!mode.equals("style")&&!mode.equals("personal")&&!privateTags.contains(tag)&&!(adult&&mode.equals("adult")&&current.path("rgb").size()==48&&current.path("frames").asInt()>=2))continue;
      if(!row.containsKey("parsed"))row.put("parsed",json.readTree((String)row.get("features")));
      var v=(JsonNode)row.get("parsed");
      if(duplicate(current,v))continue;
      var n=new Neighbor(work,Objects.toString(row.get("accountKey"),"#"+work),(String)row.get("fingerprint"),
          similarity(current,v,tag,"综合"),((Number)row.get("vote")).intValue());
      pools.computeIfAbsent(tag,k->new ArrayList<>()).add(n);
    }
    for(var e:pools.entrySet()){
      var score=rank(e.getValue());
      if(score.n==0)continue;
      double threshold=ai.shared.getInt("threshold."+e.getKey(),30)/100d;
      boolean eligible=score.positive>=3&&score.value>=threshold;
      out.add(Map.of("threshold",threshold,"tag",e.getKey(),"n",score.n,"score",score.value,"eligible",eligible,"examples",score.examples,
          "why",String.format(Locale.ROOT,"%s · %d 正 %d 反 · %+.2f",eligible?"本地建议":"相似示例",score.positive,score.n-score.positive,score.value)));
    }
    return out;
  }
  List<Long> similar(long id,String focus)throws IOException{
    var roots=db.rows("SELECT features FROM df_profile WHERE work=?",id);
    if(roots.isEmpty())return List.of();
    var v=json.readTree((String)roots.get(0).get("features"));
    var taste=new TasteStore(ai);var scores=new ArrayList<Neighbor>();
    var hidden=taste.set("hidden");var excluded=taste.set("excluded");
    long after=0;
    while(true){
      var page=db.rows("SELECT "+FIELDS+FROM+"WHERE p.work>? AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=p.work AND h.tag='限制展示' AND h.manual=1) ORDER BY p.work LIMIT 128",after);
      for(var row:page){
        long w=after=(long)row.get("work");String who=Objects.toString(row.get("accountKey"),"#"+w);
        if(w==id||hidden.contains(""+w)||excluded.contains(who))continue;
        double score=similarity(v,json.readTree((String)row.get("features")),"",focus);
        if(score>=.63)scores.add(new Neighbor(w,who,(String)row.get("fingerprint"),score,1));
      }
      if(page.size()<128||db.busy())break;
    }
    return rank(scores).examples;
  }
  static boolean duplicate(JsonNode a,JsonNode b){
    if(a.has("embedding")&&b.has("embedding")&&Encoder231.dot(Encoder231.unpack(a.get("embedding").asText()),Encoder231.unpack(b.get("embedding").asText()))>.997f)return true;
    var x=a.path("rgb");var y=b.path("rgb");
    if(x.size()!=48||y.size()!=48)return false;
    for(int mirror=0;mirror<2;mirror++){
      int diff=0;
      for(int i=0;i<48;i++){
        int k=mirror==0?i:i/12*12+9-i%12/3*3+i%3;
        diff+=Math.abs(x.get(i).asInt()-y.get(k).asInt());
      }
      if(diff<=48*5)return true;
    }
    return false;
  }
  double threshold(String tag){return ai.shared.getInt("threshold."+tag,30)/100d;}
  Map<String,Object> validation(String tag){
    var row=db.rows("""
      SELECT count(*) n,count(CASE WHEN positive=1 THEN 1 END) predicted,
      count(CASE WHEN positive=1 AND vote=1 THEN 1 END) good,
      count(CASE WHEN positive=0 AND vote=-1 THEN 1 END) negative,
      count(CASE WHEN positive=0 AND vote=1 THEN 1 END) missed
      FROM df_answer WHERE tag=? AND threshold=?""",tag,threshold(tag)).get(0);
    long predicted=(long)row.get("predicted");
    boolean pass=predicted>=10&&(long)row.get("good")*10>=predicted*9&&(long)row.get("negative")>0;
    row.put("pass",pass);row.put("tag",tag);
    row.put("auto",ai.shared.getBoolean("apply."+tag,false));row.put("threshold",threshold(tag));
    return row;
  }
  // Answers refer to a prediction already frozen before the first manual vote.
  void answer(long work,String tag,int vote){
    if(vote==0)return;
    db.write("""
      INSERT OR IGNORE INTO df_answer
      SELECT f.id,f.tag,w.accountKey,p.fingerprint,x.eligible,f.vote,x.threshold
      FROM ai_feedback f JOIN df_prediction x ON x.work=f.work AND x.tag=f.tag
      JOIN library_works w ON w.id=x.work JOIN df_profile p ON p.work=w.id
      WHERE f.work=? AND f.tag=? AND f.vote=? AND f.learn=0 AND w.accountKey<>'' AND p.partial=0
      AND json_extract(x.detail,'$.independent')=1
      AND NOT EXISTS(SELECT 1 FROM ai_feedback h WHERE h.work=f.work AND h.tag=f.tag AND h.id<f.id)
      """,work,tag,vote);
  }
  long revision(){return db.value("SELECT n FROM df_revision");}
  record Result(long revision,List<Map<String,Object>> scores){}
  Result evaluate(long work,JsonNode vector,boolean adult,boolean weak)throws IOException{
    long rev=revision();if(rev!=examplesRevision){examples=null;examplesRevision=rev;}
    if(weak||LibraryLock.blocked(ai.context)||db.value("SELECT count(*) FROM ai_trial WHERE work=? AND split='保留'",work)>0||
       db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",work)>0)return new Result(rev,List.of());
    var scores=suggest(work,vector,adult,false);
    if(scores.isEmpty())return new Result(rev,List.of());
    var identity=db.rows("SELECT accountKey,sourceKey FROM library_works WHERE id=?",work);
    if(identity.isEmpty())return new Result(rev,List.of());
    String author=Objects.toString(identity.get(0).get("accountKey"),"");
    String source=Objects.toString(identity.get(0).get("sourceKey"),"");
    var seen=new HashSet<String>();
    for(var f:examples)if(author.equals(f.get("accountKey"))||!source.isEmpty()&&source.equals(f.get("source"))||duplicate(vector,(JsonNode)f.computeIfAbsent("parsed",k->{
        try{return json.readTree((String)f.get("features"));}catch(IOException e){throw new IllegalStateException(e);}
    })))seen.add((String)f.get("tag"));
    for(var f:db.rows("SELECT a.tag,p.features FROM df_answer a JOIN ai_feedback f ON a.feedback=f.id JOIN df_profile p ON p.work=f.work"))
      if(duplicate(vector,json.readTree((String)f.get("features"))))seen.add((String)f.get("tag"));
    var frozen=new ArrayList<Map<String,Object>>();
    for(var s:scores){
      var row=new HashMap<>(s);String tag=(String)s.get("tag");
      row.put("independent",!author.isEmpty()&&!seen.contains(tag));
      var check=validation(tag);
      row.put("apply",(boolean)s.get("eligible")&&(boolean)check.get("pass")&&(boolean)check.get("auto"));
      frozen.add(row);
    }
    return new Result(rev,frozen);
  }
  void persist(long work,Result result,String version,long batch){
    if(revision()!=result.revision||!ai.shared.getBoolean("personal",true)||LibraryLock.blocked(ai.context))return;
    if(batch==0)db.write("DELETE FROM df_prior WHERE work=?",work);
    else db.write("INSERT OR IGNORE INTO df_prior VALUES(?,?,?)",batch,work,
      json.valueToTree(db.rows("SELECT * FROM df_prediction WHERE work=?",work)).toString());
    db.write("DELETE FROM ai_hit WHERE work=? AND frame='work:personal'",work);
    db.write("DELETE FROM df_prediction WHERE work=?",work);
    for(var s:result.scores){
      String tag=(String)s.get("tag");
      if(db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag=? AND manual<>0",work,tag)!=0)continue;
      boolean apply=(boolean)s.get("apply")&&ai.shared.getBoolean("apply."+tag,false);
      db.write("INSERT INTO df_prediction VALUES(?,?,?,?,?,?,?,?,?)",work,tag,System.currentTimeMillis(),version+"/knn1/"+result.revision,s.get("score"),s.get("threshold"),(boolean)s.get("eligible")?1:0,apply?1:0,json.valueToTree(s).toString());
      if(apply){
        db.write("INSERT OR IGNORE INTO ai_hit VALUES(?,?,0,-1,0,?,'work:personal',?)",work,work,tag,s.get("why"));
      }
    }
  }
  void revoke(String tag){
    db.db.runInTransaction(()->{
      db.write("UPDATE df_revision SET n=n+1");
      db.write("DELETE FROM ai_hit WHERE frame='work:personal' AND tag=?",tag);
      db.write("DELETE FROM df_prediction WHERE tag=?",tag);
      // Do not let undo revive a prediction after its permission was withdrawn.
      db.write("DELETE FROM df_prior WHERE EXISTS(SELECT 1 FROM json_each(snapshot) j WHERE json_extract(j.value,'$.tag')=?)",tag);
    });
  }
  void clearOutputs(){
    db.write("UPDATE df_revision SET n=n+1");
    db.write("DELETE FROM ai_hit WHERE frame='work:personal'");
    db.write("DELETE FROM df_prediction");
    db.write("DELETE FROM df_prior");db.write("DELETE FROM df_history");
  }
  String recalc(List<Long> ids,boolean apply,long revision)throws IOException{
    if(!ai.shared.getBoolean("personal",true))return "请先启用本地预测";
    long start=revision();if(apply&&revision!=start)return "示例有变化，请重新预览";
    if(ids.isEmpty()||ids.size()>100)return "请选 1 至 100 件";
    var plans=new LinkedHashMap<Long,Result>();
    int added=0,removed=0,unchanged=0;
    for(long id:ids){
      if(db.busy())return "下载优先，请稍后重算";
      var rows=db.rows("SELECT features,partial,adult FROM df_profile LEFT JOIN ai_state USING(work) WHERE work=?",id);
      if(rows.isEmpty()||(long)rows.get(0).get("partial")!=0)continue;
      var row=rows.get(0);
      boolean adult=Objects.equals(row.get("adult"),2L)&&ai.shared.getBoolean("mature",false)&&PreviewJob.prefs(ai.context).getBoolean("libraryLock",false);
      var result=evaluate(id,json.readTree((String)row.get("features")),adult,false);
      var before=new HashSet<String>();var after=new HashSet<String>();
      for(var tag:db.rows("SELECT tag FROM ai_hit WHERE work=? AND frame='work:personal'",id))before.add((String)tag.get("tag"));
      for(var s:result.scores)if((boolean)s.get("apply")&&db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,s.get("tag"))==0)after.add((String)s.get("tag"));
      if(before.equals(after))unchanged++;
      added+=after.stream().filter(t->!before.contains(t)).count();
      removed+=before.stream().filter(t->!after.contains(t)).count();plans.put(id,result);
    }
    if(start!=revision())return "样本已变化，请重新预览";
    if(apply){
      long batch=System.currentTimeMillis();
      db.db.runInTransaction(()->plans.forEach((id,result)->persist(id,result,ai.version(),batch)));
    }
    return (apply?"已更新":"预览")+" · 新增 "+added+" 个词 · 移除 "+removed+" 个词 · 不变 "+unchanged+" 件 · 跳过 "+(ids.size()-plans.size())+" 件";
  }
  void undoBatch(){
    db.db.runInTransaction(()->{
      long batch=db.value("SELECT max(batch) FROM df_prior");
      if(batch==0)return;
      db.write("DELETE FROM df_prediction WHERE work IN (SELECT work FROM df_prior WHERE batch=?)",batch);
      db.write("INSERT OR IGNORE INTO df_prediction SELECT df_prior.work,json_extract(j.value,'$.tag'),json_extract(j.value,'$.stamp'),json_extract(j.value,'$.version'),json_extract(j.value,'$.score'),json_extract(j.value,'$.threshold'),json_extract(j.value,'$.eligible'),json_extract(j.value,'$.applied'),json_extract(j.value,'$.detail') FROM df_prior,json_each(snapshot) j WHERE batch=?",batch);
      db.write("DELETE FROM ai_hit WHERE frame='work:personal' AND work IN(SELECT work FROM df_prior WHERE batch=?)",batch);
      db.write("INSERT OR IGNORE INTO ai_hit SELECT p.work,p.work,0,-1,0,p.tag,'work:personal','撤销重算' FROM df_prediction p JOIN df_prior d ON d.work=p.work WHERE d.batch=? AND p.applied=1 AND NOT EXISTS(SELECT 1 FROM ai_hit m WHERE m.work=p.work AND m.tag=p.tag AND m.manual<>0)",batch);
      db.write("DELETE FROM df_prior WHERE batch=?",batch);
      db.write("UPDATE df_history SET state='已撤销' WHERE batch=?",batch);
    });
  }
}