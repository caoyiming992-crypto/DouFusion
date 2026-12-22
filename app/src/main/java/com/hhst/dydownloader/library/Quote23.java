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
  String parameters(){return ai.version()+"/"+ai.prefs.getBoolean("thinking",false)+"/"+Arrays.toString(ai.rates(false))+"/"+Arrays.toString(ai.rates(true));}
  static String bucket(String v,String type,int n){return v+"/"+type+"/960/"+n;}
  static String shape(String type,long duration){return type+"/"+(duration<=0?"?":duration<=5000?"5":duration<=15000?"15":duration<=60000?"60":"long");}
  static final String DURATION="coalesce((SELECT max(duration) FROM preview_frames WHERE item IN(SELECT id FROM resources WHERE id=w.id OR parentId=w.id)),0)";
  static final String SELECT="SELECT w.id,w.kind,w.mediaCount,w.sourceKey,w.sizeBytes,"+DURATION+" duration,"+
      "(SELECT count(*) FROM resources WHERE parentId=w.id AND instr(sourceKey,'#live:')>0) live FROM library_works w WHERE ";
  static String shape(Map<String,Object> row){return shape((String)row.get("kind"),(long)row.get("duration"));}
  String shape(long work){
    var rows=db.rows(SELECT+"w.id=?",work);return rows.isEmpty()?"test":shape(rows.get(0));
  }
  record Reservation(String scope,String bucket,double estimate,double reserve,String snapshot){}
  Reservation check(long id,long gen,int n,double[] rates)throws IOException{
    var orders=db.rows("SELECT * FROM df_order WHERE work=? AND generation=?",id,gen);
    String scope=ai.batchScope.isEmpty()?ai.provider+"-"+id+"-"+gen:ai.batchScope;
    if(id==0&&ai.batchScope.isEmpty())scope=UUID.randomUUID().toString();
    double cap=ai.budget("batch");
    if(!orders.isEmpty()){
      var row=orders.get(0);
      if(!parameters().equals(row.get("parameters")))throw new AiLibrary.Halt("批次配置已改变，请重新复核");
      scope=(String)row.get("scope");cap=Math.min(cap,((Number)row.get("cap")).doubleValue());
    }
    double reserve=ceiling(n,rates);
    var prior=db.rows("SELECT coalesce(sum(u.amount),0.0) paid FROM df_cost c JOIN ai_usage u USING(request) WHERE c.scope=? AND u.provider=?",scope,ai.provider).get(0);
    if(reserve>ai.budget("single")||reserve+((Number)prior.get("paid")).doubleValue()>cap)throw new AiLibrary.Halt(AiLibrary.LIMIT);
    String currency=ai.deep?"CNY":"USD";
    String snapshot=currency+" "+Arrays.toString(rates)+" · "+LocalDate.now(BEIJING)+" Asia/Shanghai · "+ai.model()+" · "+(ai.deep&&!peak(Instant.now())?"闲":"常规")+" · 手设汇率 "+ai.prefs.getString("fx","未设")+" "+ai.prefs.getString("fxDate","");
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
      int count=Math.min(32,((Long)w.get("mediaCount")).intValue());
      long duration=(long)w.get("duration");
      int cap=ai.book().cap(duration<=0?180001:duration,ai.precision());
      for(int k=0;k<count;k++){
        int left=(48-p.frames)/(count-k);
        if(!kind.equals("video")){p.push("still",0);left--;}
        if(Set.of("liveAlbum","video","live").contains(kind)||kind.equals("mixed")&&k<(long)w.get("live"))
          for(int f=0;f<Math.min(left,cap);f++)p.push("frame",0);
      }
    }
    p.flush();return p;
  }
  Map<String,Object> quote(int limit,boolean video,boolean exact,List<Long> ids)throws IOException{
    boolean compare=!ids.isEmpty();
    String query=compare?"w.id IN ("+AiIndex.marks(ids.size())+")":
      AiIndex.QUOTABLE+(video?" AND w.kind='video'":"");
    query+=" AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag='限制展示' AND h.manual=1)";
    var rows=db.rows(SELECT+query+" ORDER BY w.savedAt DESC,w.id DESC"+(limit>0?" LIMIT "+limit:""),ids.toArray());
    var counts=new TreeMap<String,Integer>();var selected=new ArrayList<Long>();
    var rates=ai.rates(!peak(Instant.now()));var high=ai.rates(false);
    double cost=0,available=ai.budget("batch");
    BigDecimal upper=BigDecimal.ZERO;
    for(String key:List.of("day","month"))available=Math.min(available,ai.budget(key)-((Number)ai.totals(ai.day(key.equals("month"))).get("amount")).doubleValue());
    int frames=0,calls=0,can=0,unknown=0,samples=0;boolean fits=true;
    var history=new HashMap<String,List<Double>>();
    String version=parameters();
    for(var m:db.rows("SELECT c.bucket,u.amount FROM df_cost c JOIN ai_usage u USING(request) WHERE u.pending=0 AND u.input>0 AND u.provider=? ORDER BY stamp DESC LIMIT 500",ai.provider))
      history.computeIfAbsent((String)m.get("bucket"),k->new ArrayList<>()).add(((Number)m.get("amount")).doubleValue());
    for(var list:history.values())Collections.sort(list);
    var used=new HashSet<String>();
    for(var w:rows){
      var p=plan(w,exact,!compare&&ai.prefs.getBoolean("fromPreview",false));
      if(p.frames==0){unknown++;continue;}
      selected.add((long)w.get("id"));counts.merge((String)w.get("kind"),1,Integer::sum);frames+=p.frames;
      for(int n:p.sizes){
        String key=bucket(version,shape(w),n);
        var list=history.getOrDefault(key,List.of());
        if(used.add(key))samples+=list.size();
        cost+=list.size()>=3?list.get(list.size()/2):rough(n,rates);
        double reserve=ceiling(n,high);
        upper=upper.add(BigDecimal.valueOf(reserve));calls++;
        fits&=upper.doubleValue()<=available&&reserve<=ai.budget("single")&&rates[0]>0&&rates[2]>0;
      }
      if(fits)can++;
    }
    var result=new HashMap<String,Object>();
    result.put("ids",selected);result.put("skipped",unknown);result.put("counts",counts);result.put("frames",frames);
    result.put("calls",calls);result.put("cost",cost);result.put("upper",upper.doubleValue());result.put("samples",samples);
    result.put("available",Math.max(0,available));result.put("can",can);result.put("params",version);
    result.put("provider",ai.provider);result.put("model",ai.model());result.put("valid",rates[0]>0&&rates[2]>0);
    result.put("fx",ai.prefs.getString("fx","0"));return result;
  }
}
