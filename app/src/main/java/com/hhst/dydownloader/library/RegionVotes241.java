package com.hhst.dydownloader.library;

import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Compare a teacher's crop against the candidate's real cached frames and garment fields.
 * Collapse competing boxes to one root vote before counting independent examples. */
final class RegionVotes241 {
  record Key(long work,String tag){}

  record Direction(byte[] values,int norm){
    Direction(byte[] x){this(x,inner(x,x));}
    private static int inner(byte[] a,byte[] b){
      int v=0;
      for(int i=0;i<a.length;i++)v+=a[i]*b[i];
      return v;
    }
    double similarity(Direction b,int n){
      if(values.length!=n||b.values.length!=n)return Double.NaN;
      return inner(values,b.values)/Math.sqrt((double)norm*b.norm);
    }
  }
  record Part(long id,int sign,Direction general,Direction outfit,int[] motion){}
  private record Page(long stamp,List<Candidate> views){}
  record Candidate(String frame,Direction general,List<Direction> garments,int[] motion){}
  record Score(long id,double raw,int sign,String frame){}
  private final Map<Key,List<Part>> references=new HashMap<>();
  private final Set<Key> wholeVotes=new HashSet<>();
  private final Map<Long,Page> recent=new LinkedHashMap<>();
  private final AiIndex db;
  RegionVotes241(AiIndex db){this.db=db;}
  private static int[] energy(com.fasterxml.jackson.databind.JsonNode v){
    if(v.path("changes").asInt()<2||v.path("regions").size()!=16)return null;
    var cells=new int[16];
    for(int i=0;i<16;i++)cells[i]=v.path("regions").get(i).asInt();
    return cells;
  }
  void load(List<Local23.Vote> votes,Map<Long,VisualIndex.Sample> samples)throws IOException{
    references.clear();recent.clear();wholeVotes.clear();
    if(db.value("SELECT 1 FROM df_box LIMIT 1")==0)return;
    var byKey=new HashMap<Key,Local23.Vote>();
    for(var v:votes)byKey.put(new Key(v.work(),v.tag()),v);
    wholeVotes.addAll(byKey.keySet());
    for(var m:db.rows("SELECT b.id,b.tag,b.vote,b.state,(SELECT origin FROM df_intent WHERE feedback=b.feedback) origin,b.model version,b.body feature,b.wear,b.moving,"+VisualIndex.FIELDS+" "+"""
         FROM df_box b JOIN df_profile p ON p.work=b.work JOIN library_works w ON w.id=p.work
         LEFT JOIN df_vector e ON e.work=p.work AND e.stamp=p.stamp
         WHERE p.partial=0 AND b.media=coalesce((SELECT revision FROM df_media WHERE work=b.work),0)
         AND (b.vote=-1 OR b.feedback=(SELECT max(id) FROM ai_feedback WHERE work=b.work AND tag=b.tag))
         AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=b.work AND verify=1)
         AND NOT EXISTS(SELECT 1 FROM df_answer a JOIN ai_feedback f ON a.feedback=f.id WHERE f.work=b.work)
         AND """+" "+Device231.SAFE+" ORDER BY b.id")){
      String tag=(String)m.get("tag");long work=(long)m.get("work");
      var key=new Key(work,tag);
      int sign=((Long)m.get("vote")).intValue();
      if(sign>0&&!byKey.containsKey(key))continue;
      if("框选".equals(m.get("origin")))wholeVotes.remove(key);
      var list=references.computeIfAbsent(key,k->new ArrayList<>());
      if(!"完成".equals(m.get("state"))||!Boxes241.MODEL.equals(m.get("version")))continue;
      if(!byKey.containsKey(key)){
        if(!samples.containsKey(work))samples.put(work,VisualIndex.Sample.from(m));
        var vote=new Local23.Vote(work,tag,(String)m.get("accountKey"),(String)m.get("source"),(String)m.get("fingerprint"),-1,samples.get(work));
        byKey.put(key,vote);votes.add(vote);
      }
      var temporal=m.get("moving") instanceof byte[] raw?energy(json.readTree(raw)):null;
      list.add(new Part((long)m.get("id"),sign,new Direction((byte[])m.get("feature")),new Direction((byte[])m.get("wear")),temporal));
    }
  }
  boolean any(){return !references.isEmpty();}
  boolean affects(Set<String> labels){return references.keySet().stream().anyMatch(k->labels.contains(k.tag));}
  static final int WINDOW=8;
  void prepare(List<Map<String,Object>> rows,int start,String key)throws IOException{
    var pending=new LinkedHashMap<Long,Long>();
    for(int n=start;n<Math.min(start+WINDOW,rows.size());n++){
      var row=rows.get(n);
      if(row.get("stamp") instanceof Long stamp)pending.put((Long)row.get(key),stamp);
    }
    if(!pending.isEmpty())fetch(pending);
  }
  List<Candidate> fields(long id,long stamp)throws IOException{
    var cached=recent.get(id);
    if(cached==null||cached.stamp!=stamp)fetch(Map.of(id,stamp));
    return recent.get(id).views;
  }
  // Expand each profile once. Drive primary key lookups from the JSON slots,
  // instead of expanding the full sequence again for every cached anchor.
  private void fetch(Map<Long,Long> ids)throws IOException{
    var args=ids.keySet().toArray();
    var keys=AiIndex.marks(args.length);
    var parts=new HashMap<Long,Map<String,List<Direction>>>();
    Object[] params=Arrays.copyOf(args,args.length+1);params[args.length]=GarmentVision.SPACE;
    for(var m:db.rows("SELECT work,item,anchor,body FROM df_outfit WHERE work IN ("+keys+") AND space=? AND place<>'全图'",params))
      parts.computeIfAbsent((long)m.get("work"),k->new HashMap<>())
          .computeIfAbsent(m.get("item")+":"+m.get("anchor"),k->new ArrayList<>()).add(new Direction((byte[])m.get("body")));
    params[args.length]=GarmentVision.PIPELINE;
    var next=new LinkedHashMap<Long,Page>();
    ids.forEach((id,stamp)->next.put(id,new Page(stamp,new ArrayList<>())));
    for(var m:db.rows("""
        SELECT f.work,f.item||':'||f.anchor point,f.embedding,json_extract(v.value,'$.motion') motion
        FROM df_profile p CROSS JOIN json_each(p.features,'$.vectors') v CROSS JOIN df_local_resume f
        WHERE p.work IN ("""+keys+"""
        ) AND f.work=p.work AND f.item=json_extract(v.value,'$.item') AND f.anchor=json_extract(v.value,'$.anchor')
        AND f.model=? AND json_extract(v.value,'$.track') IN ('still','frame')
        ORDER BY f.work,f.item,f.anchor""",params)){
      long id=(long)m.get("work");
      String key=(String)m.get("point");
      next.get(id).views.add(new Candidate(key,new Direction((byte[])m.get("embedding")),
          parts.getOrDefault(id,Map.of()).getOrDefault(key,List.of()),
          m.get("motion") instanceof String s?energy(json.readTree(s)):null));
    }
    recent.putAll(next);
    while(recent.size()>WINDOW)recent.remove(recent.keySet().iterator().next());
  }
  private static double movement(int[] a,int[] b){
    if(b==null)return 0;
    long den=0,num=0;
    for(int i=0;i<16;i++){den+=a[i]*a[i]+b[i]*b[i];num+=2L*a[i]*b[i];}
    return den==0?0:num/(double)den;
  }
  Score compare(long target,long stamp,Local23.Vote row,double whole)throws IOException{
    var key=new Key(row.work(),row.tag());
    var pieces=references.get(key);
    if(pieces==null)return null;
    var best=new Score(0,Double.NEGATIVE_INFINITY,row.vote(),"");
    for(var part:pieces){
      for(var view:fields(target,stamp)){
        double relation=part.general.similarity(view.general,Encoder231.N);
        if(relation<.54)continue;
        double raw=.75*relation+.25*whole;
        for(var patch:view.garments){
          double garment=part.outfit.similarity(patch,512);
          if(garment>.65)raw=Math.max(raw,.6*relation+.4*garment);
        }
        if(part.motion!=null){
          double energy=movement(part.motion,view.motion);
          if(energy<.5)continue;
          raw=.70*raw+.30*energy;
        }
        if(raw>best.raw||raw==best.raw&&part.sign<best.sign)best=new Score(part.id,raw,part.sign,view.frame);
      }
    }
    // A local counterexample describes the crop, not the whole work. Only
    // let it win when its match is stronger than an independent whole vote.
    // No fallback when the original positive was itself created by a box.
    if(wholeVotes.contains(key)&&best.raw<whole)return null;
    return best;
  }
}
