package com.hhst.dydownloader.library;

import java.io.*;
import java.util.*;
import java.util.stream.*;
import android.graphics.BitmapFactory;
import io.flutter.plugin.common.MethodCall;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Explicit, isolated evaluation. No writes to production hits or manual corrections. */
final class Blind {
  static final Map<String,Integer> QUOTA=Map.of("普通视频",15,"变装多场景",10,"穿搭",10,"静态",10,"图集",5,"实况",5,"易误判",5);
  final AiLibrary ai;
  final AiIndex index;
  final AiFrames.Guard guard;
  Blind(AiLibrary ai,AiFrames.Guard guard){this.ai=ai;index=ai.index;this.guard=guard;}
  static long dhash(int[] pixels){
    long bits=0;
    for(int i=0;i<72;i++)if(i%9!=8)bits=bits<<1|(pixels[i]>pixels[i+1]?1:0);
    return bits;
  }
  Long fingerprint(long id){
    var rows=index.rows("SELECT item,atMs FROM preview_frames WHERE atMs>=-1 AND item IN (SELECT id FROM resources WHERE id=? OR parentId=?) ORDER BY item,atMs LIMIT 1",id,id);
    if(rows.isEmpty())return null;
    var r=rows.get(0);
    var raw=PreviewJob.read(ai.context,(long)r.get("item"),(long)r.get("atMs"));
    if(raw==null)return null;
    var bmp=BitmapFactory.decodeByteArray(raw,0,raw.length);
    if(bmp==null)return null;
    int[] small=new int[72];
    for(int i=0;i<72;i++){
      int rgb=bmp.getPixel((i%9)*bmp.getWidth()/9,(i/9)*bmp.getHeight()/8);
      small[i]=((rgb>>16)&255)+2*((rgb>>8)&255)+(rgb&255);
    }
    bmp.recycle();return dhash(small);
  }
  void sample()throws IOException{
    if(index.value("SELECT count(*) FROM ai_trial")!=0)return;
    var pool=index.rows("""
        SELECT w.id,w.kind,w.accountKey,group_concat(h.tag,'|') tags,MAX(h.manual<0) tricky
        FROM library_works w LEFT JOIN ai_hit h ON w.id=h.work WHERE w.accountKey<>''
        AND NOT EXISTS(SELECT 1 FROM ai_hit x WHERE x.work=w.id AND x.tag='限制展示' AND x.manual>=0)
        GROUP BY w.id ORDER BY w.id""");
    Collections.shuffle(pool,new Random(220304));
    var quota=new HashMap<>(QUOTA);
    var people=new HashSet<String>();
    var seen=new ArrayList<Long>();
    var rows=new ArrayList<Object[]>();
    for(var row:pool){
      if(rows.size()==60)break;
      String who=(String)row.get("accountKey");
      if(people.contains(who))continue;
      String kind=(String)row.get("kind"),tags=Objects.toString(row.get("tags"),"");
      String group=Objects.equals(row.get("tricky"),1L)?"易误判":tags.matches(".*(变装|反差|妆前妆后).*")?"变装多场景":
        tags.matches(".*(搭配|裙|服|套装|衬衫|上衣|穿搭|外套).*")?"穿搭":switch(kind){
          case "live","liveAlbum","mixed"->"实况";case "album"->"图集";case "video"->"普通视频";case "image"->"静态";default->"";};
      if(quota.getOrDefault(group,0)==0)continue;
      guard.check();
      long id=(long)row.get("id");Long hash=fingerprint(id);
      if(hash==null||seen.stream().anyMatch(h->Long.bitCount(h^hash)<=6))continue;
      people.add(who);seen.add(hash);quota.merge(group,-1,Integer::sum);
      rows.add(new Object[]{id,"B"+(101+rows.size()),group,rows.size()%3==0?"校准":"保留"});
    }
    index.db.runInTransaction(()->{for(var args:rows)index.write("INSERT INTO ai_trial(work,code,bucket,split) VALUES(?,?,?,?)",args);});
  }
  static Set<String> words(String text){
    return Arrays.stream(text.split("[,，、\\s]+")).filter(s->!s.isBlank()).collect(Collectors.toCollection(LinkedHashSet::new));
  }
  List<Map<String,Object>> list(){return index.rows("SELECT * FROM ai_trial ORDER BY code");}
  Map<String,Object> page(MethodCall call)throws IOException{
    guard.check();
    String op=call.argument("op"),code=call.argument("code");
    if("sample".equals(op))sample();
    if("clear".equals(op))index.db.runInTransaction(()->index.write("DELETE FROM ai_trial"));
    if("label".equals(op)){
      ObjectNode labels=json.createObjectNode();
      for(String key:List.of("gold","unknown")){
        for(String tag:words(call.argument(key))){
          String id=AiRules.canonical(tag,ai.vocab.path("别名"));
          if(!scored(ai.book().rules.path(id)))throw new AiLibrary.Halt("请使用可评的标准词，人工或受限词不参与评分");
          labels.withArray(key).add(id);
        }
      }
      String points=call.argument("points");
      if(!points.matches("[0-9 :.,，、/\\-]{0,300}"))throw new AiLibrary.Halt("证据请用项号和时间标注");
      labels.put("points",points);
      index.db.runInTransaction(()->index.write("UPDATE ai_trial SET labels=? WHERE code=? AND results='{}'",labels.toString(),code));
    }
    if("run".equals(op)){
      if(index.value("SELECT count(*) FROM ai_trial WHERE labels IS NULL")>0)throw new AiLibrary.Halt("请先完成固定清单的盲标");
      if(!ai.enabled()||!new Quote23(ai).parameters().equals(call.argument("version")))throw new AiLibrary.Halt("请先启用并核对当前模型");
      var services=new ArrayList<>(List.of(ai));
      if(Boolean.TRUE.equals(call.argument("both"))){
        var other=new AiLibrary(ai.context,ai.deep?AiLibrary.OPEN:AiLibrary.DS);
        if(!other.prefs.contains("sealed")||!new Quote23(other).parameters().equals(call.argument("other")))throw new AiLibrary.Halt("请核对另一服务的模型和密钥");
        services.add(other);
      }
      var selected=index.rows("SELECT * FROM ai_trial WHERE code=?",code);
      if(selected.size()!=1)throw new AiLibrary.Halt("样本已变更");
      for(var service:services){
        var quote=new Quote23(service);
        synchronized(AiLibrary.LOCK){
          if(!quote.parameters().equals(call.argument(service==ai?"version":"other")))throw new AiLibrary.Halt("配置已修改");
          service.comparisonConsent=quote.comparison((long)selected.get(0).get("work"),service.comparisonLimit);
        }
      }
      run(selected.get(0),services);
    }
    var rows=list();
    var gaps=new TreeMap<>(QUOTA);
    for(var row:rows){
      gaps.merge((String)row.get("bucket"),-1,Integer::sum);
      long id=(long)row.get("work");
      var children=index.db.resourceDao().getByParentId(id);
      row.put("open",children.isEmpty()?id:children.get(0).id);
      row.put("done",!"{}".equals(row.get("results")));
      if("{}".equals(row.get("results")))row.remove("results");
    }
    var other=new AiLibrary(ai.context,ai.deep?AiLibrary.OPEN:AiLibrary.DS);
    return Map.of("rows",rows,"gaps",gaps,"version",new Quote23(ai).parameters(),"other",new Quote23(other).parameters());
  }
  static boolean scored(JsonNode r){return Set.of("visual","sequence","style").contains(r.path("mode").asText());}
  void run(Map<String,Object> row,List<AiLibrary> targets)throws IOException{
    long work=(long)row.get("work");
    if(index.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",work)>0)
      throw new AiLibrary.Halt("已排除私人分级作品");
    var result=(ObjectNode)json.readTree((String)row.get("results"));
    var sample=json.createObjectNode();
    long epoch=ai.prefs.getLong("epoch",0);
    class Comparison {
      final ArrayNode frames=json.createArrayNode();
      final List<String> images=new ArrayList<>();
      int count,bytes;
      void add(com.hhst.dydownloader.db.ResourceEntity r,int slot,long ms,String track,byte[] jpeg)throws IOException{
        int length=4*((jpeg.length+2)/3);
        if(Quote23.split(images.size(),bytes+length,frames.path(0).path("track").asText(),track))flush(false);
        Local23.sample(sample,jpeg);
        frames.addObject().put("id","f"+(++count)).put("item",r.id).put("slot",slot).put("timeMs",ms).put("track",track);
        images.add(Base64.getEncoder().encodeToString(jpeg));bytes+=length;
      }
      void bill(ObjectNode entry,JsonNode out){
        var batch=entry.withArray("usage").addObject();
        for(String k:List.of("actual","amount","input","output","cached"))batch.set(k,out.path(k));
        entry.put("cost",entry.path("cost").asDouble()+out.path("amount").asDouble());
      }
      void finish(ObjectNode entry)throws IOException{
        entry.set("palette",sample.path("palette"));
        var local=new Local23(ai).suggest(work,Local23.vector(entry),false,true);
        entry.remove("palette");
        var combined=new LinkedHashSet<String>();
        for(var hit:entry.path("hits"))combined.add(hit.path("tag").asText());
        for(var s:local){
          if((boolean)s.get("eligible"))combined.add((String)s.get("tag"));
          if((double)s.get("score")<-.3)combined.remove((String)s.get("tag"));
        }
        entry.set("personal",json.valueToTree(combined));
        entry.put("status",entry.path("partial").asBoolean()?"partial":"ok");
      }
      void flush(boolean last)throws IOException{
        if(images.isEmpty())return;
        for(var target:targets){
          guard.check();
          target.compareWork=work;
          var entry=(ObjectNode)result.get(target.version());
          if(entry==null)throw new AiLibrary.Halt("配置已修改");
          long start=System.nanoTime();
          try{
            var out=target.submit(frames,images,false,epoch,0,0,ai);
            bill(entry,out);
            if(out.path("partial").asInt()>0||out.path("partial").asBoolean())entry.put("partial",true);
            for(var name:out.path("raw"))entry.withArray("raw").add(name);
            for(var h:out.path("hits")){
              entry.withArray("hits").add(h);
              String tag=h.get("tag").asText();
              if(!h.path("candidate").asBoolean())entry.withArray("auto").add(tag);
              entry.withArray("points").addObject().put("tag",tag).put("slot",h.path("slot").asInt()).put("ms",h.path("timeMs").asLong());
            }
            entry.put("status","partial");
            if(last)finish(entry);
          }catch(AiLibrary.Halt e){
            if(e.usage!=null)bill(entry,e.usage);
            entry.put("status",e.getMessage().equals("模型拒绝")?"refused":e.getMessage().equals(AiIndex.UNKNOWN)?"unknown":"error");
            throw e;
          }finally{entry.put("ms",entry.path("ms").asLong()+(System.nanoTime()-start)/1000000);}
        }
        images.clear();frames.removeAll();bytes=0;
      }
    }
    for(var target:targets){
      var old=result.path(target.version());
      var entry=result.putObject(target.version()).put("status","skipped").put("currency",target.deep?"CNY":"USD");
      if(old.path("status").asText().equals("ok"))entry.set("previous",old.path("raw"));
    }
    var comp=new Comparison();
    try{
      AiFrames.collect(ai,work,ai.precision(),false,guard,comp::add);
      comp.flush(true);
    }finally{
      if(ReviewScope.stopped(index,work))row.remove("data");
      else if(row.get("trial")!=null){
        var body=json.createObjectNode();body.set("results",result);body.set("gold",json.valueToTree(row.get("gold")));
        row.put("data",body);
        index.db.runInTransaction(()->index.write("INSERT OR REPLACE INTO df_compare VALUES(?,?,?,?)",work,row.get("trial"),System.currentTimeMillis(),body.toString()));
      }else index.db.runInTransaction(()->index.write("UPDATE ai_trial SET results=? WHERE work=? AND labels=?",result.toString(),work,row.get("labels")));
    }
  }
  static Set<String> mask(JsonNode tags,JsonNode unknown,Set<String> scope){
    var out=new TreeSet<String>();
    for(var t:tags)if(scope.contains(t.asText()))out.add(t.asText());
    for(var t:unknown)out.remove(t.asText());
    return out;
  }
  String export()throws IOException{
    var rows=list();
    var versions=new TreeSet<String>();
    for(var row:rows)json.readTree((String)row.get("results")).fieldNames().forEachRemaining(versions::add);
    if(versions.isEmpty())versions.add("local");
    var lines=new StringBuilder();
    for(String version:versions)for(String mode:List.of("客观","风格")){
      var scope=new TreeSet<String>();
      ai.book().rules.fields().forEachRemaining(e->{
        var r=e.getValue();
        if(scored(r)&&!r.path("custom").asBoolean()&&!r.path("source").asText().equals("local")&&mode.equals(r.path("mode").asText().equals("style")?"风格":"客观"))scope.add(e.getKey());
      });
      for(var row:rows){
        var labels=json.readTree(Objects.toString(row.get("labels"),"{}"));
        var result=json.readTree((String)row.get("results")).path(version);
        for(String layer:List.of("raw","auto")){
          var line=json.createObjectNode().put("run",version+"/"+row.get("split")+"/"+mode+"/"+layer)
            .put("id",(String)row.get("code")).put("status",result.path("status").asText("unknown")).put("labelled",row.get("labels")!=null);
          line.set("gold",json.valueToTree(mask(labels.path("gold"),labels.path("unknown"),scope)));
          line.set("pred",json.valueToTree(mask(result.path(layer),labels.path("unknown"),scope)));
          if(layer.equals("raw")&&result.has("previous"))line.set("repeat",json.valueToTree(mask(result.path("previous"),labels.path("unknown"),scope)));
          line.set("goldPoints",labels.path("points"));
          var points=line.putArray("points");
          for(var p:result.path("points"))if(scope.contains(p.path("tag").asText()))points.add(p);
          for(String k:List.of("cost","currency","ms","usage"))if(result.has(k))line.set(k,result.get(k));
          lines.append(line).append('\n');
        }
      }
    }
    return lines.toString();
  }
}
