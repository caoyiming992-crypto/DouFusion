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
  final RegionVotes241 regions;
  Local23(AiLibrary ai){this.ai=ai;db=ai.index;regions=new RegionVotes241(db);}

  static void sample(ObjectNode saved,byte[] jpeg){sample(saved,jpeg,0,-1);}
  static void sample(ObjectNode saved,byte[] jpeg,long item,long ms){sample(saved,palette(jpeg),item,ms);}
  static void sample(ObjectNode saved,JsonNode rgb,long item,long ms){
    saved.withArray("positions").addObject().put("item",item).put("ms",ms);
    saved.withArray("palette").add(rgb);
  }
  static JsonNode palette(byte[] jpeg){
    var options=new BitmapFactory.Options();options.inSampleSize=32;
    var im=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,options);
    if(im==null)throw new IllegalArgumentException("画面解码失败");
    try{return palette(im);}finally{im.recycle();}
  }
  static JsonNode palette(android.graphics.Bitmap im){
      var frame=json.createArrayNode();
      for(int y=1;y<8;y+=2)for(int x=1;x<8;x+=2){
        int c=im.getPixel(x*im.getWidth()/8,y*im.getHeight()/8);
        for(int shift=16;shift>=0;shift-=8)frame.add((c>>shift)&255);
      }
      return frame;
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
  record Neighbor(long work,String author,String fingerprint,double similarity,int vote) implements Comparable<Neighbor>{
    @Override public int compareTo(Neighbor n){
      int byScore=Double.compare(n.similarity,similarity);
      return byScore!=0?byScore:Long.compare(work,n.work);
    }
  }
  record Score(double value,int n,int positive,List<Long> examples){}
  static Score rank(List<Neighbor> pool){
    var seen=new HashSet<String>();var authors=new HashMap<String,Integer>();
    var top=new PriorityQueue<>(pool);
    double sum=0,weight=1;int pos=0;var examples=new ArrayList<Long>();
    while(!top.isEmpty()){
      var v=top.remove();
      if(v.similarity<.63)break;
      if(v.vote==0||!seen.add(v.fingerprint)||authors.merge(v.author,1,Integer::sum)>2)continue;
      double w=v.similarity*v.similarity;sum+=w*v.vote;weight+=w;examples.add(v.work);
      if(v.vote>0)pos++;
      if(examples.size()==5)break;
    }
    return new Score(sum/weight,examples.size(),pos,examples);
  }
  // Start at the small set of decisions, not the entire library view.
  static final String SAMPLE_JOIN=" CROSS JOIN df_profile p ON p.work=f.work CROSS JOIN library_works w ON w.id=p.work"
      +" LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp ";
  static final String VOTE_FROM=" FROM ai_feedback f"+SAMPLE_JOIN+"""
      WHERE f.learn=1 AND f.vote<>0 AND f.tag NOT IN(SELECT tag FROM df_limited)
      AND NOT EXISTS(SELECT 1 FROM ai_feedback n WHERE n.work=f.work AND n.tag=f.tag AND n.id>f.id)
      AND p.partial=0 AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=f.work AND t.verify=1)
      AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback v ON v.id=a.feedback WHERE v.work=f.work)
      AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=f.work AND t.split='保留')
      AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=p.work AND h.tag='限制展示' AND h.manual=1)
      """;
  static final String VOTES="SELECT "+VisualIndex.FIELDS+",f.vote,f.tag"+VOTE_FROM+" ORDER BY f.id DESC";
  // Only compare embeddings in their own space. Below the old strong-neighbour
  // radius we require three independent views to agree. A tight cluster of near
  // identical views must stay tight (no generic weakening of the old cutoff).
  static boolean agree(double best,double second,double third,double within){
    if(!(best>=second&&second>=third))return false;
    if(third>=.8853)return true;
    return third>=.63&&(best>=.82||third>=.76)
        && (best+second+third)/3>=Math.max(.72,within-.03);
  }
  static double weight(double raw){
    if(raw>=.8853)return Math.min(1,(raw-.69)/.31);
    return .63*Math.sqrt(Math.max(0,raw-.60)/.2853);
  }
  static final String POLICY="siglip-consensus-1";
  record Choice(Vote vote,double raw){}
  record Tally(Score score,boolean ready,double closest,double agreement){}
  static Tally count(List<Choice> values){
    values.sort(Comparator.comparingDouble(Choice::raw).reversed().thenComparingLong(c->c.vote.work));
    if(values.get(0).raw<.76)return null;
    var examples=new ArrayList<Long>(5);
    var unique=new ArrayList<Vote>(5);
    Choice first=null,second=null,third=null;
    int positives=0;
    double sum=0,total=1;
    next:for(var c:values){
      var v=c.vote;
      int same=0;
      for(var prev:unique){
        if(!v.source.isEmpty()&&v.source.equals(prev.source)||v.fingerprint.equals(prev.fingerprint)
            ||v.sample.duplicate(prev.sample,v.sample.cosine(prev.sample)))continue next;
        if(v.author.equals(prev.author)&&++same>=2)continue next;
      }
      double s=weight(c.raw);
      sum+=s*s*v.vote;total+=s*s;
      unique.add(v);examples.add(v.work);
      if(v.vote>0){
        if(positives==0)first=c;
        if(positives==1)second=c;
        if(positives==2)third=c;
        positives++;
      }
      if(unique.size()==5)break;
    }
    double inside=0;
    if(third!=null){
      var a=first.vote.sample;var b=second.vote.sample;var c=third.vote.sample;
      inside=(a.cosine(b)+b.cosine(c)+a.cosine(c))/3;
    }
    var score=new Score(sum/total,examples.size(),positives,examples);
    return new Tally(score,third!=null&&agree(first.raw,second.raw,third.raw,inside),values.get(0).raw,inside);
  }
  record Vote(long work,String tag,String author,String source,String fingerprint,int vote,VisualIndex.Sample sample){}
  record Answer(String tag,VisualIndex.Sample sample){}
  List<Vote> examples;
  private final List<Answer> answers=new ArrayList<>();
  private final Set<String> privateTags=new HashSet<>();
  long examplesRevision=-1;
  int cacheHits,cacheLoads;
  void load(long version)throws IOException{
    if(examples!=null&&examplesRevision==version){cacheHits++;return;}
    var samples=new HashMap<Long,VisualIndex.Sample>();
    var votes=new ArrayList<Vote>();
    for(var r:db.rows(VOTES)){
      long work=(long)r.get("work");
      if(!samples.containsKey(work))samples.put(work,VisualIndex.Sample.from(r));
      votes.add(new Vote(work,(String)r.get("tag"),Objects.toString(r.get("accountKey"),""),
          Objects.toString(r.get("source"),""),(String)r.get("fingerprint"),((Number)r.get("vote")).intValue(),samples.get(work)));
    }
    privateTags.clear();
    for(var item:db.rows("SELECT tag FROM df_private"))privateTags.add((String)item.get("tag"));
    regions.load(votes,samples);
    answers.clear();
    for(var r:db.rows("SELECT "+VisualIndex.FIELDS+",a.tag FROM df_answer a CROSS JOIN ai_feedback f ON f.id=a.feedback"+SAMPLE_JOIN)){
      long work=(long)r.get("work");
      if(!samples.containsKey(work))samples.put(work,VisualIndex.Sample.from(r));
      answers.add(new Answer((String)r.get("tag"),samples.get(work)));
    }
    examples=votes;examplesRevision=version;cacheLoads++;
  }
  List<Map<String,Object>> suggest(long id,JsonNode current,boolean adult,boolean blind)throws IOException{
    var identity=identity(id);
    return identity.isEmpty()?List.of():suggest(id,new VisualIndex.Sample(current),identity.get(0),blind,revision(),new HashSet<>(),null);
  }
  List<Map<String,Object>> identity(long id){
    return db.rows("SELECT w.accountKey,w.sourceKey,p.stamp FROM library_works w LEFT JOIN df_profile p ON p.work=w.id WHERE w.id=?",id);
  }
  private List<Map<String,Object>> suggest(long id,VisualIndex.Sample target,Map<String,Object> root,boolean blind,long rev,Set<String> seen,Map<String,Double> tested)throws IOException{
    var out=new ArrayList<Map<String,Object>>();
    if(!ai.shared.getBoolean("personal",true)||!target.usable())return out;
    load(rev);
    if(examples.isEmpty())return out;
    var pools=new TreeMap<String,List<Neighbor>>();
    var actual=new TreeMap<String,List<Choice>>();
    var boxes=new HashMap<String,Map<Long,RegionVotes241.Score>>();
    String author=Objects.toString(root.get("accountKey"),""),source=Objects.toString(root.get("sourceKey"),"");
    var book=ai.book();
    var matched=new IdentityHashMap<VisualIndex.Sample,Double>();
    for(var row:examples){
      String tag=row.tag;
      if(book.disabled.contains(tag))continue;
      String mode=book.rules.path(tag).path("mode").asText();
      if(!AiReview.canLearn(mode)||mode.isEmpty()&&!privateTags.contains(tag))continue;
      boolean related=!source.isEmpty()&&source.equals(row.source);
      boolean creator=author.equals(row.author);
      if(related||creator||row.work==id)seen.add(tag);
      if(row.work==id||related||blind&&creator&&!author.isEmpty())continue;
      double cosine=matched.computeIfAbsent(row.sample,target::learnedCosine);
      if(target.duplicate(row.sample,cosine)){seen.add(tag);continue;}
      if(target.body!=null){
        var pick=row;
        if(mode.equals("sequence")&&!target.regions)continue;
        if(regions.any()){
          var area=regions.compare(id,root.get("stamp") instanceof Long stamp?stamp:0,row,cosine);
          if(area!=null){
            cosine=area.raw();
            // A finite below-floor regional comparison is still an observed
            // abstention for an independent answer. It cannot be a positive vote.
            if(cosine>=.63){
              if(area.sign()!=row.vote)pick=new Vote(row.work,tag,row.author,row.source,row.fingerprint,area.sign(),row.sample);
              boxes.computeIfAbsent(tag,k->new HashMap<>()).put(row.work,area);
            }
          }
        }
        if(tested!=null&&Double.isFinite(cosine))tested.merge(tag,cosine,Math::max);
        if(cosine>=.63)actual.computeIfAbsent(tag,k->new ArrayList<>()).add(new Choice(pick,cosine));
        continue;
      }
      double similarity=target.compare(row.sample,cosine,tag,"综合");
      if(similarity>=.63)pools.computeIfAbsent(tag,k->new ArrayList<>()).add(new Neighbor(row.work,row.author,row.fingerprint,similarity,row.vote));
    }
    if((tested!=null||!pools.isEmpty()||!actual.isEmpty())&&!blind)for(var a:answers){
      if(target.duplicate(a.sample,matched.computeIfAbsent(a.sample,target::learnedCosine)))seen.add(a.tag);
    }
    for(var entry:actual.entrySet()){
      var result=count(entry.getValue());
      if(result!=null){
        String tag=entry.getKey();
        var record=record(tag,result);
        if(boxes.containsKey(tag)){
          var proof=new ArrayList<Map<String,Object>>();
          for(long work:result.score.examples){
            var box=boxes.get(tag).get(work);
            if(box!=null)proof.add(Map.of("work",work,"box",box.id(),"sign",box.sign(),"cosine",box.raw(),"point",box.frame()));
          }
          record=new HashMap<>(record);
          record.put("regions",proof);
        }
        out.add(record);
      }
    }
    for(var entry:pools.entrySet()){
      var score=rank(entry.getValue());
      if(score.n>0)out.add(record(entry.getKey(),new Tally(score,score.positive>=3,0,0)));
    }
    return out;
  }
  private Map<String,Object> record(String tag,Tally tally){
    var score=tally.score;
    double threshold=threshold(tag);
    boolean eligible=tally.ready&&score.value>=threshold;
    return Map.of("threshold",threshold,"tag",tag,"n",score.n,"score",score.value,"eligible",eligible,"examples",score.examples,
        "positive",score.positive,"closest",tally.closest,"agreement",tally.agreement,
        "why",String.format(Locale.ROOT,"%s · %d 正 %d 反 · %+.2f",eligible?"本地建议":"相似示例",score.positive,score.n-score.positive,score.value));
  }
  List<Long> similar(long id,String focus)throws IOException{return neighbors(id,focus).ids;}
  record Matches(List<Long> ids,String basis,int indexed,int pending,boolean interrupted){}
  Matches neighbors(long id,String focus)throws IOException{
    var roots=db.rows("SELECT "+VisualIndex.FIELDS+VisualIndex.FROM+"WHERE p.work=?",id);
    if(roots.isEmpty())return new Matches(List.of(),"尚无本机特征，请先分析本作品",0,1,false);
    var target=VisualIndex.Sample.from(roots.get(0));
    var prefs=TasteStore.prefs(ai.context);
    var hidden=prefs.getStringSet("hidden",Set.of());var excluded=prefs.getStringSet("excluded",Set.of());
    var scores=new ArrayList<Neighbor>();
    int indexed=0,limited=0;
    int pending=(int)db.value("SELECT count(*) FROM library_works w WHERE w.id<>? AND "+Device231.SAFE
        +" AND NOT EXISTS(SELECT 1 FROM df_profile p WHERE p.work=w.id)"
        +" AND w.id NOT IN (SELECT value FROM json_each(?)) AND coalesce(w.accountKey,'') NOT IN (SELECT value FROM json_each(?))",
        id,json.writeValueAsString(hidden),json.writeValueAsString(excluded));
    boolean interrupted=false;
    long after=0;
    while(true){
      var page=db.rows(VisualIndex.SCAN,after);
      var backfill=new ArrayList<Map<String,Object>>();
      for(var row:page){
        long w=after=(long)row.get("work");String who=Objects.toString(row.get("accountKey"),"#"+w);
        if(w==id||!hidden.isEmpty()&&hidden.contains(""+w)||excluded.contains(who))continue;
        var sample=VisualIndex.Sample.from(row);
        if(row.get("body")==null&&sample.body!=null){
          row.put("model",sample.model);row.put("body",sample.body);backfill.add(row);
        }
        double score=target.compare(sample,target.cosine(sample),"",focus);
        if(!Double.isFinite(score)){pending++;continue;}
        if(focus.equals("穿搭")&&(target.clothing==0||sample.clothing==0)
            ||focus.equals("动作")&&!(target.regions&&sample.regions))limited++;
        indexed++;
        if(score>=.63)scores.add(new Neighbor(w,who,(String)row.get("fingerprint"),score,1));
      }
      if(!backfill.isEmpty()&&!db.busy())db.db.runInTransaction(()->{
        for(var row:backfill)db.write("INSERT OR IGNORE INTO df_vector SELECT work,?,?,stamp,coalesce(json_extract(features,'$.precision'),'') FROM df_profile WHERE work=? AND stamp=? AND features=?",row.get("model"),row.get("body"),row.get("work"),row.get("stamp"),row.get("features"));
      });
      if(page.size()<256)break;
      if(db.busy()){interrupted=true;break;}
    }
    String basis=switch(focus){
      case "穿搭" -> (indexed>limited?"服饰特征与全图":"全图与颜色")+(limited>0?" · "+limited+" 件仅有全图与颜色":"");
      case "动作" -> (indexed>limited?"连续画面运动区域与全图":"同轨帧间色彩变化与全图")+(limited>0?" · "+limited+" 件仅有帧间差异":"");
      default -> target.body==null?"旧版图像描述":"整幅画面";
    };
    return new Matches(rank(scores).examples,basis,indexed,pending,interrupted);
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
  private long settings=-1;
  private final Map<String,String> modes=new HashMap<>();
  // A scoring page uses one consistent calibration. The commit checks the
  // same revision so a concurrent edit invalidates the whole uncommitted page.
  private final Map<String,String> pagePolicies=new HashMap<>();
  private boolean inPage;
  long beginPage(){
    pagePolicies.clear();
    refreshModes();
    inPage=true;
    return settings;
  }
  void endPage(){inPage=false;pagePolicies.clear();}
  private void refreshModes(){
    long epoch=db.value("SELECT n FROM df_conditions");
    if(epoch!=settings){
      modes.clear();settings=epoch;
      for(var r:db.rows("SELECT tag,mode FROM df_tune"))modes.put((String)r.get("tag"),(String)r.get("mode"));
    }
  }
  private String mode(String tag){
    if(!inPage)refreshModes();
    return modes.getOrDefault(tag,Tune241.INHERIT);
  }
  double threshold(String tag){
    int base=ai.shared.getInt("threshold."+tag,30);
    return Math.max(.1,Math.min(.95,(base+4*Tune241.adjustment(mode(tag)))/100d));
  }
  private static final String LEGACY="grid4-v2";
  Map<String,Object> validation(String tag){
    boolean legacy=db.value("SELECT 1 FROM df_answer WHERE tag=? AND space=? LIMIT 1",tag,LEGACY)!=0
        &&db.value("SELECT 1 FROM df_answer WHERE tag=? AND space=? LIMIT 1",tag,Encoder231.MODEL)==0;
    return validation(tag,legacy?LEGACY:Encoder231.MODEL);
  }
  Map<String,Object> validation(String tag,String space){
    var row=db.rows("""
      SELECT count(*) n,count(CASE WHEN positive=1 THEN 1 END) predicted,
      count(CASE WHEN positive=1 AND vote=1 THEN 1 END) good,
      count(CASE WHEN positive=0 AND vote=-1 THEN 1 END) negative,
      count(CASE WHEN positive=0 AND vote=1 THEN 1 END) missed
      FROM df_answer a WHERE a.tag=? AND a.threshold=? AND a.space=?
      AND (a.space='grid4-v2' OR EXISTS(SELECT 1 FROM df_grade g WHERE g.feedback=a.feedback AND g.policy=?))
      AND EXISTS(SELECT 1 FROM ai_feedback f JOIN df_profile p ON p.work=f.work JOIN library_works w ON w.id=p.work
        WHERE f.id=a.feedback AND f.learn=0 AND f.vote=a.vote AND p.partial=0 AND p.fingerprint=a.fingerprint
        AND coalesce(json_extract(p.features,'$.encoder'),?)=a.space AND w.accountKey=a.author
        AND NOT EXISTS(SELECT 1 FROM ai_feedback n WHERE n.work=f.work AND n.tag=f.tag AND n.id>f.id)
        AND NOT EXISTS(SELECT 1 FROM ai_feedback t WHERE t.work=w.id AND t.learn=1)
        AND NOT EXISTS(SELECT 1 FROM ai_trial t WHERE t.work=w.id AND t.split='保留')
        AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag='限制展示' AND h.manual=1))
      """,tag,threshold(tag),space,policy(tag),LEGACY).get(0);
    long predicted=(long)row.get("predicted");
    boolean pass=predicted>=10&&(long)row.get("good")*10>=predicted*9&&(long)row.get("negative")>0;
    row.put("pass",pass);row.put("tag",tag);
    row.put("space",space);
    row.put("auto",pass&&ai.shared.getBoolean("apply."+tag,false)&&space.equals(ai.shared.getString("applySpace."+tag,Encoder231.MODEL)));
    row.put("threshold",threshold(tag));
    return row;
  }
  // Answers refer to a prediction already frozen before the first manual vote.
  private boolean independent(long work,String tag){
    if(db.value("SELECT 1 FROM df_answer WHERE tag=? LIMIT 1",tag)==0)return true;
    var current=db.rows("SELECT "+VisualIndex.FIELDS+VisualIndex.FROM+"WHERE p.work=?",work);
    if(current.isEmpty())return false;
    try{
      var x=VisualIndex.Sample.from(current.get(0));
      for(var other:db.rows("SELECT "+VisualIndex.FIELDS+" FROM df_answer a CROSS JOIN ai_feedback f ON f.id=a.feedback"+SAMPLE_JOIN+"WHERE a.tag=?",tag)){
        var y=VisualIndex.Sample.from(other);
        if(x.duplicate(y,x.learnedCosine(y)))return false;
      }
    }catch(IOException incompatible){
      // An unreadable legacy vector cannot be evidence for an independent grade.
      return false;
    }
    return true;
  }
  void answer(long work,String tag,int vote){
    if(vote==0||!independent(work,tag))return;
    db.write("""
      INSERT OR IGNORE INTO df_answer
      SELECT f.id,f.tag,w.accountKey,p.fingerprint,x.eligible,f.vote,x.threshold,json_extract(x.detail,'$.space')
      FROM ai_feedback f JOIN (
        SELECT work,tag,eligible,threshold,detail FROM df_prediction WHERE work=? AND tag=?
        UNION ALL SELECT b.work,b.tag,0,b.threshold,json_object('space',b.model,'independent',1,'policy',b.policy)
        FROM df_blind b JOIN df_profile c ON c.work=b.work AND c.stamp=b.stamp
        WHERE b.work=? AND b.tag=? AND NOT EXISTS(SELECT 1 FROM df_prediction x WHERE x.work=b.work AND x.tag=b.tag)
      ) x ON x.work=f.work AND x.tag=f.tag
      JOIN library_works w ON w.id=x.work JOIN df_profile p ON p.work=w.id
      WHERE f.work=? AND f.tag=? AND f.vote=? AND f.learn=0 AND w.accountKey<>'' AND p.partial=0
      AND json_extract(x.detail,'$.independent')=1
      AND json_extract(x.detail,'$.space')=coalesce(json_extract(p.features,'$.encoder'),?)
      AND NOT EXISTS(SELECT 1 FROM ai_feedback u WHERE u.work=f.work AND u.learn=1)
      AND NOT EXISTS(SELECT 1 FROM df_box b WHERE b.work=f.work)
      AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback v ON v.id=a.feedback JOIN library_works y ON y.id=v.work
        WHERE y.sourceKey<>'' AND y.sourceKey=w.sourceKey AND a.tag=x.tag)
      AND NOT EXISTS(SELECT 1 FROM ai_feedback h WHERE h.work=f.work AND h.tag=f.tag AND h.id<f.id)
      """,work,tag,work,tag,work,tag,vote,LEGACY);
    db.write("""
      INSERT OR IGNORE INTO df_grade
      SELECT a.feedback,coalesce(json_extract(p.detail,'$.policy'),b.policy)
      FROM df_answer a JOIN ai_feedback f ON f.id=a.feedback
      LEFT JOIN df_prediction p ON p.work=f.work AND p.tag=f.tag
      LEFT JOIN df_blind b ON b.work=f.work AND b.tag=f.tag
      WHERE f.work=? AND f.tag=? AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
      """,work,tag);
  }
  String policy(String tag){
    return inPage?pagePolicies.computeIfAbsent(tag,this::readPolicy):readPolicy(tag);
  }
  private String readPolicy(String tag){
    String m=mode(tag);
    long areas=db.value("SELECT n FROM df_region_rev WHERE tag=? AND EXISTS(SELECT 1 FROM df_box WHERE tag=?)",tag,tag);
    return (Tune241.adjustment(m)==0?POLICY:POLICY+"/"+m)+(areas==0?"":"/crop"+areas);
  }
  long revision(){return db.value("SELECT n FROM df_revision");}
  record Result(long revision,List<Map<String,Object>> scores){}
  Result evaluate(long work,JsonNode vector,boolean adult,boolean weak)throws IOException{
    long rev=revision();
    if(weak||LibraryLock.blocked(ai.context)||!ai.shared.getBoolean("personal",true)
        ||examples!=null&&examplesRevision==rev&&examples.isEmpty())return new Result(rev,List.of());
    // An empty collection needs neither vector unpacking nor identity resolution.
    if(db.value("SELECT 1 FROM resources w WHERE w.id=? AND "+Device231.SAFE+
        " AND (EXISTS(SELECT 1 FROM ai_feedback) OR EXISTS(SELECT 1 FROM df_box))",work)==0)
      return new Result(rev,List.of());
    var rows=identity(work);
    return rows.isEmpty()?new Result(rev,List.of()):evaluate(work,new VisualIndex.Sample(vector),rows.get(0),rev);
  }
  Result evaluate(long work,VisualIndex.Sample vector,Map<String,Object> root,long rev)throws IOException{
    return evaluate(work,vector,root,rev,null);
  }
  Result evaluate(long work,VisualIndex.Sample vector,Map<String,Object> root,long rev,Map<String,Double> tested)throws IOException{
    var seen=new HashSet<String>();
    var scores=suggest(work,vector,root,false,rev,seen,tested);
    boolean identified=!Objects.toString(root.get("accountKey"),"").isEmpty();
    if(tested!=null){
      if(!identified)tested.clear();
      tested.keySet().removeAll(seen);
      for(var row:scores)tested.remove(row.get("tag"));
    }
    if(scores.isEmpty())return new Result(rev,List.of());
    var frozen=new ArrayList<Map<String,Object>>();
    for(var s:scores){
      var row=new HashMap<>(s);String tag=(String)s.get("tag");
      row.put("independent",identified&&!seen.contains(tag));
      String space=vector.model.isEmpty()?LEGACY:vector.model;
      row.put("space",space);
      row.put("policy",policy(tag));
      row.put("apply",(boolean)s.get("eligible")&&!"非常宽松".equals(mode(tag))&&ai.shared.getBoolean("apply."+tag,false)
          &&Boolean.TRUE.equals(validation(tag,space).get("auto")));
      frozen.add(row);
    }
    return new Result(rev,frozen);
  }
  void persist(long work,Result result,String version,long batch){
    persist(work,result,version,batch,Set.of());
  }
  void persist(long work,Result result,String version,long batch,Set<String> affected){
    if(revision()!=result.revision||!ai.shared.getBoolean("personal",true)||LibraryLock.blocked(ai.context))return;
    // Practice freezes its own validation prediction before the user answers.
    // An automatic result arriving afterwards must not change the question.
    if(db.value("SELECT 1 FROM df_training WHERE work=? AND verify=1",work)!=0)return;
    persistPage(Map.of(work,result),version,batch,affected);
  }

  // The caller has checked stamps, validation holds and revision inside this
  // transaction. Freeze all previous results before applying a page of votes.
  void persistPage(Map<Long,Result> page,String version,long batch,Set<String> affected){
    if(page.isEmpty()||!ai.shared.getBoolean("personal",true)||LibraryLock.blocked(ai.context))return;
    String mask=affected.isEmpty()?"":" AND tag IN(SELECT tag FROM df_mask)";
    String ids=page.keySet().toString();
    String targets=" IN (SELECT value FROM json_each(?))";
    if(batch==0)db.write("DELETE FROM df_prior WHERE work"+targets,ids);
    else {
      db.write("INSERT OR IGNORE INTO df_prior SELECT ?,value,'[]' FROM json_each(?)",batch,ids);
      // Freeze the old decision and the exact teacher votes. A work ID can
      // survive a correction with the opposite sign. Keep the first value on a revisit.
      db.write("""
          INSERT OR IGNORE INTO df_restore
          SELECT ?,work,tag,json_object('stamp',stamp,'version',version,'score',score,'threshold',threshold,
              'eligible',eligible,'applied',applied,'detail',detail,'teachers',(
                SELECT json_group_array(f.id) FROM df_used u JOIN ai_feedback f ON f.id=u.feedback
                WHERE u.target=p.work AND f.tag=p.tag))
          FROM df_prediction p WHERE work"""+targets+mask,batch,ids);
    }
    db.write("DELETE FROM ai_hit WHERE work"+targets+" AND frame='work:personal'"+mask,ids);
    db.write("DELETE FROM df_prediction WHERE work"+targets+mask,ids);
    var manual=new HashMap<Long,Set<String>>();
    for(var m:db.rows("SELECT work,tag FROM ai_hit WHERE work"+targets+" AND manual<>0",ids))
      manual.computeIfAbsent((long)m.get("work"),k->new HashSet<>()).add((String)m.get("tag"));
    for(var entry:page.entrySet()){
      long work=entry.getKey();
      var result=entry.getValue();
      var locked=manual.getOrDefault(work,Set.of());
      for(var s:result.scores){
        String tag=(String)s.get("tag");
        if(!affected.isEmpty()&&!affected.contains(tag))continue;
        if(locked.contains(tag))continue;
        if(batch!=0)db.write("INSERT OR IGNORE INTO df_restore VALUES(?,?,?,NULL)",batch,work,tag);
        boolean apply=(boolean)s.get("apply")&&ai.shared.getBoolean("apply."+tag,false);
        db.write("INSERT INTO df_prediction VALUES(?,?,?,?,?,?,?,?,?)",work,tag,System.currentTimeMillis(),version+"/"+(s.get("policy")==null?"knn1":s.get("policy"))+"/"+result.revision,s.get("score"),s.get("threshold"),(boolean)s.get("eligible")?1:0,apply?1:0,json.valueToTree(s).toString());
        db.write("""
            INSERT OR REPLACE INTO df_used
            SELECT f.id,?,?,?,?,? FROM json_each(?) e JOIN ai_feedback f ON f.work=e.value AND f.tag=?
            WHERE f.learn=1 AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
            """,work,s.get("score"),(boolean)s.get("eligible")?1:0,result.revision,System.currentTimeMillis(),s.get("examples").toString(),tag);
        if(apply){
          db.write("INSERT OR IGNORE INTO ai_hit VALUES(?,?,0,-1,0,?,'work:personal',?)",work,work,tag,s.get("why"));
        }
      }
    }
  }
  // Called inside the transaction that changed an example or an independent answer.
  // Keep the manual and engine lanes. Invalidate only a now-unsupported derivative.
  void reviewApplied(){
    db.write("DELETE FROM df_regrade");
    for(var pair:db.rows("SELECT DISTINCT tag FROM df_prediction WHERE applied=1")){
      var tag=(String)pair.get("tag");
      var gate=validation(tag);
      if(!(boolean)gate.get("auto")){
        db.write("DELETE FROM ai_hit WHERE frame='work:personal' AND tag=?",tag);
        db.write("UPDATE df_prediction SET applied=0 WHERE tag=? AND applied=1",tag);
      }else{
        db.write("""
            DELETE FROM df_prediction WHERE tag=? AND applied=1 AND (
              coalesce(json_extract(detail,'$.space'),?)<>? OR EXISTS(
                SELECT 1 FROM json_each(detail,'$.examples') e WHERE NOT EXISTS(
                  SELECT 1 FROM df_profile p JOIN library_works w ON w.id=p.work
                  WHERE p.work=e.value AND p.partial=0 AND """+" "+Device231.SAFE+"""
                    AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=p.work AND verify=1)
                    AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback v ON v.id=a.feedback WHERE v.work=p.work)
                    AND (EXISTS(SELECT 1 FROM ai_feedback f WHERE f.work=p.work AND f.tag=df_prediction.tag
                        AND f.vote<>0 AND f.learn=1 AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag))
                      OR EXISTS(SELECT 1 FROM json_each(df_prediction.detail,'$.regions') r
                        JOIN df_box b ON b.id=json_extract(r.value,'$.box')
                        WHERE b.work=p.work AND b.tag=df_prediction.tag AND b.vote=-1 AND b.model=? AND b.state='完成'
                          AND b.media=coalesce((SELECT revision FROM df_media WHERE work=b.work),0))))))
            """,tag,Encoder231.MODEL,gate.get("space"),Boxes241.MODEL);
        db.write("DELETE FROM ai_hit WHERE frame='work:personal' AND tag=? AND work NOT IN(SELECT work FROM df_prediction WHERE applied=1 AND tag=?)",tag,tag);
      }
    }
  }
  void revoke(String tag){
    db.db.runInTransaction(()->{
      db.write("UPDATE df_revision SET n=n+1");
      db.write("DELETE FROM ai_hit WHERE frame='work:personal' AND tag=?",tag);
      db.write("DELETE FROM df_prediction WHERE tag=?",tag);
      // Do not let undo revive a prediction after its permission was withdrawn.
      db.write("DELETE FROM df_restore WHERE tag=?",tag);
    });
  }
  void clearOutputs(){
    db.write("UPDATE df_revision SET n=n+1");
    db.write("DELETE FROM ai_hit WHERE frame='work:personal'");
    db.write("DELETE FROM df_prediction");
    db.write("DELETE FROM df_prior");db.write("DELETE FROM df_history");
    db.write("DELETE FROM df_blind");db.write("DELETE FROM df_mask");db.write("DELETE FROM df_dirty");db.write("DELETE FROM df_focus");
  }
  String recalc(List<Long> ids,boolean apply,long revision)throws IOException{
    if(!ai.shared.getBoolean("personal",true))return "请先启用本地预测";
    long start=revision();if(apply&&revision!=start)return "示例有变化，请重新预览";
    if(ids.isEmpty()||ids.size()>100)return "请选 1 至 100 件";
    var plans=new LinkedHashMap<Long,Result>();
    var stamps=new HashMap<Long,Long>();
    int added=0,removed=0,unchanged=0;
    var selection=new LinkedHashSet<>(ids);
    var rows=db.rows("SELECT "+VisualIndex.FIELDS+",w.sourceKey"+VisualIndex.FROM
        +"WHERE p.work IN ("+AiIndex.marks(selection.size())+") AND p.partial=0 AND "+Device231.SAFE
        +" AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=p.work AND t.verify=1)",selection.toArray());
    for(var row:rows){
      if(db.busy())return "下载优先，请稍后重算";
      long id=(long)row.get("work");
      var vector=VisualIndex.Sample.from(row);
      if(!vector.usable())continue;
      var result=evaluate(id,vector,row,start);
      stamps.put(id,(long)row.get("stamp"));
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
      boolean committed=db.db.runInTransaction(()->{
        if(start!=revision()||LibraryLock.blocked(ai.context)||!ai.shared.getBoolean("personal",true))return false;
        for(var entry:stamps.entrySet())
          if(db.value("SELECT stamp FROM df_profile WHERE work=?",entry.getKey())!=entry.getValue())return false;
        plans.forEach((id,result)->persist(id,result,"local",batch));
        return true;
      });
      if(!committed)return "素材或示例已变化，请重新预览";
    }
    return (apply?"已更新":"预览")+" · 新增 "+added+" 个词 · 移除 "+removed+" 个词 · 不变 "+unchanged+" 件 · 跳过 "+(selection.size()-plans.size())+" 件";
  }
  void undoBatch(){
    db.db.runInTransaction(()->undoBatch(db.value("SELECT max(batch) FROM df_prior WHERE batch NOT IN(SELECT batch FROM df_study)")));
  }
  void undoBatch(long batch){
      if(batch==0)return;
      db.write("DELETE FROM df_prior WHERE batch=? AND work IN(SELECT work FROM df_training WHERE verify=1)",batch);
      // Undoing an older study must not erase a newer independent recalculation.
      // If both wrote the same label, splice out this link and leave the newer result active.
      db.write("""
          UPDATE df_restore AS later SET previous=earlier.previous FROM df_restore AS earlier
          WHERE earlier.batch=? AND later.work=earlier.work AND later.tag=earlier.tag
          AND later.batch=(SELECT min(n.batch) FROM df_restore n
            WHERE n.work=earlier.work AND n.tag=earlier.tag AND n.batch>earlier.batch)
          """,batch);
      db.write("""
          DELETE FROM df_restore WHERE batch=? AND EXISTS(SELECT 1 FROM df_restore n
            WHERE n.work=df_restore.work AND n.tag=df_restore.tag AND n.batch>df_restore.batch)
          """,batch);
      db.write("DELETE FROM df_prediction WHERE (work,tag) IN (SELECT work,tag FROM df_restore WHERE batch=?)",batch);
      db.write("""
          INSERT OR IGNORE INTO df_prediction
          SELECT d.work,d.tag,json_extract(previous,'$.stamp'),json_extract(previous,'$.version'),
            json_extract(previous,'$.score'),json_extract(previous,'$.threshold'),json_extract(previous,'$.eligible'),
            json_extract(previous,'$.applied'),json_extract(previous,'$.detail')
          FROM df_restore d JOIN df_profile p ON p.work=d.work JOIN library_works w ON w.id=d.work
          WHERE d.batch=? AND d.previous IS NOT NULL AND """+" "+Device231.SAFE+"""
            AND NOT EXISTS(SELECT 1 FROM ai_hit m WHERE m.work=d.work AND m.tag=d.tag AND m.manual<>0)
            AND NOT EXISTS(SELECT 1 FROM json_each(previous,'$.teachers') old
              WHERE NOT EXISTS(SELECT 1 FROM ai_feedback f JOIN library_works w ON w.id=f.work WHERE f.id=old.value AND f.learn=1 AND f.tag=d.tag
                AND """+" "+Device231.SAFE+"""
                AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)))
            AND NOT EXISTS(SELECT 1 FROM json_each(json_extract(previous,'$.detail'),'$.regions') region
              WHERE NOT EXISTS(SELECT 1 FROM df_box b WHERE b.id=json_extract(region.value,'$.box') AND b.tag=d.tag
                AND b.vote=json_extract(region.value,'$.sign') AND b.state='完成'))
            AND (json_type(previous,'$.teachers') IS NOT NULL OR NOT EXISTS(SELECT 1
              FROM json_each(json_extract(previous,'$.detail'),'$.examples') old JOIN df_edit_rev e ON e.work=old.value))
          """,batch);
      db.write("""
          INSERT OR IGNORE INTO ai_hit SELECT p.work,p.work,0,-1,0,p.tag,'work:personal','撤销重算'
          FROM df_prediction p JOIN df_restore d USING(work,tag) WHERE d.batch=? AND p.applied=1""",batch);
      reviewApplied();
      db.write("""
          INSERT OR IGNORE INTO df_used
          SELECT f.id,p.work,p.score,p.eligible,(SELECT n FROM df_revision),p.stamp
          FROM df_restore d JOIN df_prediction p USING(work,tag) CROSS JOIN json_each(p.detail,'$.examples') e
          JOIN ai_feedback f ON f.work=e.value AND f.tag=p.tag
          WHERE d.batch=? AND f.learn=1 AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
          """,batch);
      db.write("DELETE FROM df_prior WHERE batch=?",batch);
      db.write("UPDATE df_history SET state='已撤销' WHERE batch=?",batch);
  }
}
