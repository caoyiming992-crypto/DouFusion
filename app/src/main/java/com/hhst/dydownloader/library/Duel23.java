package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import io.flutter.plugin.common.MethodCall;
import java.util.*;
import java.io.IOException;
import static com.hhst.dydownloader.library.Vision.json;

final class Duel23 {
  static volatile String cancelled="";
  static Map<String,Object> run(AiLibrary ai,MethodCall call,List<Long> ids,AiFrames.Guard guard)throws IOException{
    if(ids.isEmpty()||ids.size()>30)throw new AiLibrary.Halt("请选 1 至 30 件");
    String trial=Objects.toString(call.argument("trial"),"");
    var services=new ArrayList<AiLibrary>();
    var quotes=new ArrayList<Object>();
    boolean preview=trial.isBlank();
    for(String provider:List.of(AiLibrary.OPEN,AiLibrary.DS)){
      if(Boolean.FALSE.equals(call.argument(provider)))continue;
      var service=provider.equals(ai.provider)?ai:new AiLibrary(ai.context,provider);
      var q=new Quote23(service);
      if(preview){
        guard.check();
        var offer=q.quote(0,false,true,ids);
        if(ids.size()==1)offer.put("approval",q.comparison(ids.get(0),(double)offer.get("upper")));
        quotes.add(offer);
      }else{
        if(!ai.enabled()||!service.prefs.contains("sealed")||!q.parameters().equals(call.argument(provider+"Params")))throw new AiLibrary.Halt("请启用当前服务，核对密钥并重新报价");
        service.comparisonConsent=call.argument(provider+"Approval");
        if(service.comparisonConsent==null||!(call.argument(provider+"Upper") instanceof Number upper))
          throw new AiLibrary.Halt("请重新报价");
        service.comparisonLimit=upper.doubleValue();
        service.batchScope=trial;
      }
      services.add(service);
    }
    if(services.isEmpty())throw new AiLibrary.Halt("请选择服务");
    if(preview)return Map.of("quotes",quotes,"trial",UUID.randomUUID().toString());
    if(ids.size()!=1||ai.index.value("SELECT count(*) FROM df_compare WHERE work=? AND trial=?",ids.get(0),trial)>0)throw new AiLibrary.Halt("请重新选择，禁止重复提交");
    long work=ids.get(0);
    var row=new HashMap<String,Object>();
    row.put("work",work);row.put("trial",trial);row.put("results","{}");
    var votes=new TreeMap<String,Integer>();
    for(var m:ai.index.rows("SELECT tag,manual FROM ai_hit WHERE manual<>0 AND work=?",work))votes.put((String)m.get("tag"),((Number)m.get("manual")).intValue());
    row.put("gold",votes);
    String status="已完成";
    try{
      new Blind(ai,()->{
        guard.check();
        if(trial.equals(cancelled))throw new AiLibrary.Halt("已停止");
      }).run(row,services);
    }catch(AiLibrary.Halt e){status=e.getMessage();}
    catch(IOException|IllegalArgumentException e){status="无法读取有效画面";}
    var entries=new ArrayList<JsonNode>();
    for(var r:ai.index.rows("SELECT body FROM df_compare WHERE trial=? ORDER BY stamp",trial))entries.add(json.readTree((String)r.get("body")));
    return Map.of("status",status,"stats",statistics(entries),"current",json.convertValue(row.getOrDefault("data",Map.of()),Map.class));
  }
  static String ratio(double a,double b){return b==0?"暂无":String.format(Locale.ROOT,"%.1f%%",100*a/b);}
  static Map<String,Object> statistics(List<JsonNode> entries){
    var result=new LinkedHashMap<String,Object>();
    for(String side:List.of(AiLibrary.OPEN,AiLibrary.DS))for(String field:List.of("raw","personal")){
      int tp=0,fp=0,fn=0,pairs=0,ok=0,refused=0,unknown=0,repeat=0;
      var terms=new TreeMap<String,int[]>();
      var times=new ArrayList<Long>();double cost=0;
      for(var row:entries){
        var responses=row.path("results");
        JsonNode entry=null;boolean pair=responses.size()==2;
        for(var it=responses.fields();it.hasNext();){
          var e=it.next();if(e.getKey().startsWith(side+"/"))entry=e.getValue();
          pair&=e.getValue().path("status").asText().equals("ok");
        }
        if(entry==null)continue;
        cost+=entry.path("cost").asDouble();times.add(entry.path("ms").asLong());
        switch(entry.path("status").asText()){case "ok"->ok++;case "refused"->refused++;default->unknown++;}
        if(!pair)continue;
        pairs++;
        var names=new HashSet<String>();
        for(var label:entry.path(field))if(!names.add(label.asText()))repeat++;
        for(var it=row.path("gold").fields();it.hasNext();){
          var e=it.next();int truth=e.getValue().asInt();if(truth==0)continue;
          var s=terms.computeIfAbsent(e.getKey(),k->new int[3]);
          if(names.contains(e.getKey())){if(truth==1){s[0]++;tp++;}else{s[1]++;fp++;}}
          else if(truth==1){s[2]++;fn++;}
        }
      }
      if(times.isEmpty())continue;
      Collections.sort(times);
      double macro=0;int valid=0;
      var details=new TreeMap<String,String>();
      for(var e:terms.entrySet()){
        int[] a=e.getValue();int denom=2*a[0]+a[1]+a[2];
        if(denom>0){macro+=2d*a[0]/denom;valid++;}
        details.put(e.getKey(),ratio(a[0],a[0]+a[1])+" / "+ratio(a[0],a[0]+a[2])+" / "+ratio(2*a[0],denom));
      }
      String name=side+(field.equals("raw")?" 原始":" + 本地");
      String summary="配对 "+pairs+" · 命中 "+tp+" · 误加 "+fp+" · 漏标 "+fn+" · 重复 "+repeat+
          "\n精确 / 召回 / F1   "+ratio(tp,tp+fp)+" / "+ratio(tp,tp+fn)+" / "+ratio(2*tp,2*tp+fp+fn)+" · 宏 F1 "+ratio(macro,valid);
      if(field.equals("raw"))summary+="\n成功 "+ok+"/"+times.size()+" · 拒绝 "+refused+" · 其他 "+unknown+
          " · 中位 / P95 "+times.get((times.size()-1)/2)+"/"+times.get((int)Math.ceil(times.size()*.95)-1)+" ms"+
          String.format(Locale.ROOT," · 已知支出 %.6f · 每百件 %.4f %s",cost,100*cost/times.size(),side.equals(AiLibrary.DS)?"CNY":"USD");
      result.put(name,Map.of("summary",summary,"terms",details));
    }
    return result;
  }
}
