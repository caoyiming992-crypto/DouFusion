package com.hhst.dydownloader.library;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.*;

final class Quote23 {
  static double amount(long in,long cached,long out,double[] rates){
    if(in<cached||cached<0||out<0)throw new IllegalArgumentException();
    return BigDecimal.valueOf(in-cached).multiply(BigDecimal.valueOf(rates[0]))
        .add(BigDecimal.valueOf(cached).multiply(BigDecimal.valueOf(rates[1])))
        .add(BigDecimal.valueOf(out).multiply(BigDecimal.valueOf(rates[2]))).movePointLeft(6).doubleValue();
  }
  static int batches(int count){return (count+5)/6;}
  static boolean split(int n,int bytes,String before,String track){
    return n>0&&(n>=6||bytes>7*1024*1024||!before.equals(track));
  }
  static double ceiling(int n,double[] r){
    return amount(16000L+2200L*n,0,MAX_OUT,new double[]{Math.max(r[0],r[1]),0,r[2]});
  }
  static double rough(int n,double[] r){return amount(9000L+n*920L,0,300L+180L*n,r);}
  final AiLibrary ai;
  final AiIndex db;
  Quote23(AiLibrary ai){this.ai=ai;db=ai.index;}
  String parameters(){return ai.version()+"/"+ai.prefs.getBoolean("thinking",false)+"/"+Arrays.toString(ai.rates(false))+"/"+Arrays.toString(ai.rates(true))+ai.prefs.getString("grant","");}
  String comparison(long work,double cap){
    long revision=db.value("SELECT revision FROM df_media WHERE work=?",work);
    String input=parameters()+"/"+work+"/"+revision+"/"+cap;
    return UUID.nameUUIDFromBytes(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
  }
  static String bucket(String v,String type,int n){return v+"/"+type+"/960/"+n;}
  static String shape(String type,long duration){return type+"/"+(duration<=0?"?":duration<=5000?"5":duration<=15000?"15":duration<=60000?"60":"long");}
  static final String DURATION="coalesce((SELECT max(duration) FROM preview_frames WHERE item IN(SELECT id FROM resources WHERE id=w.id OR parentId=w.id)),0)";
  static final String SELECT="SELECT w.id,w.kind,w.mediaCount,w.sourceKey,w.sizeBytes,"+DURATION+" duration,"+
      "(SELECT json_group_array(sourceKey) FROM resources WHERE parentId=w.id AND sourceKey NOT LIKE '%#cover') tracks FROM library_works w WHERE ";
  static String shape(Map<String,Object> row){return shape((String)row.get("kind"),(long)row.get("duration"));}
  String shape(long work){
    var rows=db.rows(SELECT+"w.id=?",work);return rows.isEmpty()?"test":shape(rows.get(0));
  }
  record Reservation(String scope,String bucket,double estimate,double reserve,String snapshot){}
  private BigDecimal remaining(String scope,double cap,Instant when){
    var allowed=BigDecimal.valueOf(cap);
    if(!scope.isEmpty()){
      try(var rows=db.db.query("SELECT u.amount FROM df_cost c JOIN ai_usage u USING(request) WHERE c.scope=? AND u.provider=?",new Object[]{scope,ai.provider})){
        while(rows.moveToNext())allowed=allowed.subtract(BigDecimal.valueOf(rows.getDouble(0)));
      }
    }
    for(String period:List.of("day","month")){
      var used=ai.ledger(ai.day(period.equals("month"),when)).total();
      allowed=allowed.min(BigDecimal.valueOf(ai.budget(period)).subtract(used));
    }
    return allowed.max(BigDecimal.ZERO);
  }
  double upper(int n){return Math.max(ceiling(n,ai.rates(false)),ceiling(n,ai.rates(true)));}
  Reservation check(long id,long gen,int n,double[] rates,Instant now)throws IOException{
    if(rates[0]<=0||rates[2]<=0)throw new AiLibrary.Halt("请设置模型价格");
    var orders=db.rows("SELECT * FROM df_order WHERE work=? AND generation=?",id,gen);
    String scope=ai.batchScope.isEmpty()?ai.provider+"-"+id+"-"+gen:ai.batchScope;
    if(id==0&&ai.batchScope.isEmpty())scope=UUID.randomUUID().toString();
    double cap=Math.min(ai.budget("batch"),ai.comparisonLimit);
    if(!orders.isEmpty()){
      var row=orders.get(0);
      if(!parameters().equals(row.get("parameters")))throw new AiLibrary.Halt("批次配置已改变，请重新复核");
      scope=(String)row.get("scope");cap=Math.min(cap,((Number)row.get("cap")).doubleValue());
    }
    double reserve=ceiling(n,rates);
    if(reserve>ai.budget("single")||BigDecimal.valueOf(reserve).compareTo(remaining(scope,cap,now))>0)throw new AiLibrary.Halt(AiLibrary.LIMIT);
    String currency=ai.deep?"CNY":"USD";
    String snapshot=currency+" "+Arrays.toString(rates)+" · "+now.atZone(ai.billingZone())+" · "+ai.model()+" · "+(ai.deep&&!peak(now)?"闲":"常规")+" · 手设汇率 "+ai.prefs.getString("fx","未设")+" "+ai.prefs.getString("fxDate","");
    return new Reservation(scope,bucket(parameters(),shape(id==0?ai.compareWork:id),n),rough(n,rates),reserve,snapshot);
  }
  static class Plan {
    int count,bytes,frames;String track="";
    final List<Integer> sizes=new ArrayList<>();
    void push(String next,int length){
      if(split(count,bytes+length,track,next))flush();
      count++;frames++;bytes+=length;track=next;
    }
    void flush(){if(count>0)sizes.add(count);count=bytes=0;}
  }
  Plan plan(Map<String,Object> w,boolean exact,boolean allow)throws IOException{
    Plan p=new Plan();
    if(exact){
      try{
        AiFrames.collect(ai,(long)w.get("id"),ai.precision(),allow,()->{if(db.busy())throw new AiLibrary.Halt("下载优先");},
            (r,s,ms,tr,jpeg)->p.push(tr,4*((jpeg.length+2)/3)));
      }catch(AiLibrary.Halt h){throw h;}
      catch(IOException|IllegalArgumentException|SecurityException e){return new Plan();}
    }else{
      String kind=(String)w.get("kind");
      var book=ai.book();
      // Use the same ordered slots as the reader. Only project the keys here:
      // no per-work reads of full entities or media while quoting a large queue.
      var keys=(String)w.get("tracks");
      var media=new ArrayList<com.hhst.dydownloader.db.ResourceEntity>();
      if(!keys.equals("[]"))for(var key:json.readTree(keys)){
        var leaf=new com.hhst.dydownloader.db.ResourceEntity();
        leaf.sourceKey=key.asText();media.add(leaf);
      }
      var root=new com.hhst.dydownloader.db.ResourceEntity();
      root.sourceKey=(String)w.get("sourceKey");
      if(kind.equals("video"))root.type=com.hhst.dydownloader.model.CardType.VIDEO;
      var slots=AiFrames.sources(root,media);
      int count=Math.min(book.profile.path("albumMaxPerWork").asInt(),slots.size());
      long duration=(long)w.get("duration");
      int cap=book.cap(duration<=0?180001:duration,ai.precision());
      for(int k=0;k<count;k++){
        var part=slots.get(AiFrames.uniform(k,count,slots.size()));
        int left=(book.profile.path("maxTotalPerMixedWork").asInt()-p.frames)/(count-k);
        if(part.still()!=null&&left>0){p.push("still",0);left--;}
        if(part.video()!=null)
          for(int f=0;f<Math.min(left,cap);f++)p.push("frame",0);
      }
    }
    p.flush();return p;
  }
  private int motionLimit(String track,long duration)throws IOException{
    // A relink can precede preview regeneration. Query just the missing
    // clip's duration without decoding it or opening a remote reference.
    if(duration<=0&&!db.busy()){
      try{
        var row=db.db.resourceDao().getById(Long.parseLong(track.substring(0,track.indexOf(':'))));
        if(row!=null)try(var video=AiFrames.open(ai.context,row,LibraryCopies.resolve(ai.context,row))){
          duration=Long.parseLong(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
        }
      }catch(IOException|SecurityException|IllegalArgumentException ex){duration=0;} // Unknown length: quote the upper cap.
    }
    return ai.book().cap(duration<=0?180001:duration,ai.precision());
  }
  private Plan supplement(Map<String,Object> w)throws IOException{
    long id=(long)w.get("id");
    var rows=db.rows("SELECT checkpoint FROM ai_state WHERE work=? AND provider=? AND checkpoint<>''",id,ai.provider);
    if(rows.isEmpty())return plan(w,false,false);
    var saved=json.readTree((String)rows.get(0).get("checkpoint"));
    if(!saved.has("missing")&&!saved.has("repair"))return plan(w,false,false);
    Plan result=new Plan();
    long duration=(long)w.get("duration");
    for(String key:AiFrames.outstanding(ai,id,saved)){
      if(key.endsWith(":still"))result.push("still",0);
      if(key.endsWith(":motion"))for(int k=0,n=motionLimit(key,duration);k<n;k++)result.push("frame",0);
    }
    result.flush();
    return result;
  }
  Map<String,Object> quote(int limit,boolean video,boolean exact,List<Long> ids)throws IOException{
    return quote(limit,video,exact,ids,false);
  }
  Map<String,Object> quote(int limit,boolean video,boolean exact,List<Long> ids,boolean repair)throws IOException{
    boolean compare=!ids.isEmpty();
    String query=compare?"w.id IN ("+AiIndex.marks(ids.size())+")":
      AiIndex.QUOTABLE+(video?" AND w.kind='video'":"");
    query+=" AND "+ReviewScope.CLEAR+" AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag='限制展示' AND h.manual=1)";
    var rows=db.rows(SELECT+query+" ORDER BY w.savedAt DESC,w.id DESC"+(limit>0?" LIMIT "+limit:""),ids.toArray());
    var counts=new TreeMap<String,Integer>();var selected=new ArrayList<Long>();
    var now=Instant.now();
    var rates=ai.rates(!peak(now));var normal=ai.rates(false);var off=ai.rates(true);
    var available=remaining(ai.batchScope,ai.budget("batch"),now);
    boolean valid=normal[0]>0&&normal[2]>0&&off[0]>0&&off[2]>0;
    double single=ai.budget("single");
    BigDecimal upper=BigDecimal.ZERO,cost=BigDecimal.ZERO;
    int frames=0,calls=0,can=0,unknown=0,samples=0;boolean fits=true;
    var history=new HashMap<String,List<Double>>();
    String version=parameters();
    for(var m:db.rows("SELECT c.bucket,u.amount FROM df_cost c JOIN ai_usage u USING(request) WHERE u.pending=0 AND u.input>0 AND u.provider=? ORDER BY stamp DESC LIMIT 500",ai.provider))
      history.computeIfAbsent((String)m.get("bucket"),k->new ArrayList<>()).add(((Number)m.get("amount")).doubleValue());
    for(var list:history.values())Collections.sort(list);
    var used=new HashSet<String>();
    for(var w:rows){
      var p=repair?supplement(w):plan(w,exact,!compare&&ai.prefs.getBoolean("fromPreview",false));
      if(p.frames==0){unknown++;continue;}
      selected.add((long)w.get("id"));counts.merge((String)w.get("kind"),1,Integer::sum);frames+=p.frames;
      for(int n:p.sizes){
        String key=bucket(version,shape(w),n);
        var list=history.getOrDefault(key,List.of());
        if(used.add(key))samples+=list.size();
        cost=cost.add(BigDecimal.valueOf(list.size()>=3?list.get(list.size()/2):rough(n,rates)));
        double reserve=Math.max(ceiling(n,normal),ceiling(n,off));
        upper=upper.add(BigDecimal.valueOf(reserve));calls++;
        fits&=valid&&upper.compareTo(available)<=0&&reserve<=single;
      }
      if(fits)can++;
    }
    var result=new HashMap<String,Object>();
    result.put("ids",selected);result.put("skipped",unknown);result.put("counts",counts);result.put("frames",frames);
    result.put("calls",calls);result.put("cost",cost.doubleValue());result.put("upper",upper.doubleValue());result.put("samples",samples);
    result.put("available",available.doubleValue());result.put("can",can);result.put("params",version);
    result.put("provider",ai.provider);result.put("model",ai.model());result.put("valid",valid);
    result.put("window",(ai.deep&&!peak(now)?"空闲":"常规")+" · "+ai.billingZone());
    result.put("rate",Arrays.toString(rates));result.put("fxDate",ai.prefs.getString("fxDate",""));
    result.put("fx",ai.prefs.getString("fx","0"));return result;
  }
}
