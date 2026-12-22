package com.hhst.dydownloader.library;

import android.content.*;
import android.graphics.*;
import android.os.*;
import com.hhst.dydownloader.db.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.flutter.plugin.common.MethodCall;
import java.io.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.TimeUnit;
import static com.hhst.dydownloader.library.Vision.*;

class AiLibrary {
  final Context context;
  final AiIndex index;
  final SharedPreferences prefs,shared;
  final boolean deep;
  final String provider;
  static final String OPEN="OpenAI", DS="DeepSeek";
  static String current(Context c){return prefs(c).getString("provider",OPEN);}
  final ObjectNode vocab;
  final ObjectNode delta;
  static final Object LOCK=new Object();
  static final Map<String,double[]> PRICES=Map.of(DEFAULT,new double[]{.1,.01,.5},
      "gpt-6.1-terra",new double[]{1,.05,5},"gpt-6.2-sol",new double[]{2,.10,10},"gpt-6.3-astra",new double[]{8,.4,40});
  static final String LIMIT="预算不足，等待调整或重置";
  static final String FILE="ai_library";
  static SharedPreferences prefs(Context c){return c.getSharedPreferences(FILE,Context.MODE_PRIVATE);}
  AiLibrary(Context c)throws IOException{this(c,current(c));}
  AiLibrary(Context c,String name)throws IOException{
    context=c.getApplicationContext();
    index=new AiIndex(AppDatabase.getDatabase(context));
    provider=name;deep=DS.equals(name);
    shared=prefs(c);
    prefs=c.getSharedPreferences(FILE+"_"+name,Context.MODE_PRIVATE);
    delta=asset("ai04-tags.json");
    vocab=extend(shared.contains("words")?(ObjectNode)json.readTree(shared.getString("words","")):asset("tags.json"),asset("vocabulary.json"));
    AiRules.aliases(vocab,delta);
  }
  ObjectNode asset(String name)throws IOException{
    try(var in=context.getAssets().open("dfai/"+name)){return (ObjectNode)json.readTree(in);}
  }
  static String model(boolean deep,SharedPreferences p){return deep?FLASH:p.getString("model",DEFAULT);}
  String model(){return model(deep,prefs);}
  private AiRules book;
  AiRules book()throws IOException{
    if(book==null)try(var in=context.getAssets().open("dfai/ai03-rules.json")){
      var all=(ArrayNode)json.readTree(in);all.addAll((ArrayNode)delta.get("add"));
      book=new AiRules(all,asset("ai03-budget.json"),vocab,shared.getStringSet("disabledRules",Set.of()));
    }
    return book;
  }
  String precision(){return shared.getString("precision","均衡");}
  String version(){return provider+"/"+model()+"/"+AiRules.REV+"/"+shared.getLong("dictionary",1)+"/"+precision()+"/"+prefs.getBoolean("fromPreview",false);}
  Map<String,Object> ruleInfo()throws IOException{
    var list=new ArrayList<Map<String,Object>>();
    book().rules.fields().forEachRemaining(e->{
      var r=e.getValue().deepCopy();
      ((ObjectNode)r).put("id",e.getKey()).put("active",!book.disabled.contains(e.getKey())).put("display",shared.getString("show."+e.getKey(),""));
      list.add(json.convertValue(r,Map.class));
    });
    return Map.of("aliases",json.convertValue(vocab.path("别名"),Map.class),"categories",json.convertValue(delta.path("categories"),Map.class),"items",list,"revision",AiRules.REV,"profile",precision(),"feedback",new AiReview(this).stats());
  }
  double price(String name,int i){
    double[] rates=deep?(name.startsWith("idle")?new double[]{1,.02,4}:new double[]{2,.04,8}):PRICES.getOrDefault(model(),new double[3]);
    return Double.parseDouble(prefs.getString(model()+"."+name,String.valueOf(rates[i])));
  }
  double[] rates(boolean idle){
    return deep&&idle?new double[]{price("idleInRate",0),price("idleCacheRate",1),price("idleOutRate",2)}
      :new double[]{price("inRate",0),price("cacheRate",1),price("outRate",2)};
  }
  double cost(long input,long cached,long output){
    var r=rates(!peak(Instant.now()));
    return ((input-cached)*r[0]+cached*r[1]+output*r[2])/1e6;
  }
  long day(boolean month){
    var zone=deep?BEIJING:ZoneId.systemDefault();LocalDate d=LocalDate.now(zone);
    return (month?d.withDayOfMonth(1):d).atStartOfDay(zone).toInstant().toEpochMilli();
  }
  Map<String,Object> totals(long since){
    return index.rows("SELECT coalesce(sum(input+output),0) tokens,coalesce(sum(amount),0.0) amount,coalesce(sum(cached),0) cached,coalesce(sum(input-cached),0) missed,coalesce(sum(pending),0) unknown,"
        +"coalesce(sum(CASE WHEN pending=1 THEN amount ELSE 0 END),0.0) held FROM ai_usage WHERE stamp>=? AND provider=?",since,provider).get(0);
  }
  double budget(String name){return Double.parseDouble(prefs.getString(name,name.equals("day")?"1":"5"));}
  static boolean enabled(SharedPreferences p){return p.getBoolean("enabled",false)&&p.contains("sealed");}
  boolean enabled(){return enabled(prefs);}
  Map<String,Object> settings(){
    Map<String,Object> m=new HashMap<>();
    for(String name:List.of("enabled","auto","mobile","paused","background","charging","unmetered","wifi","idle","thinking","fromPreview"))
      m.put(name,prefs.getBoolean(name,name.equals("background")||name.equals("charging")||name.equals("unmetered")));
    m.put("learn",shared.getBoolean("learn",false));
    m.put("mature",shared.getBoolean("mature",false));
    m.put("precision",precision());
    m.put("reserve",cost(22000,0,MAX_OUT));
    m.put("provider",provider);m.put("connection",prefs.getString("connection","未测试"));
    m.put("last",prefs.getString("last","暂无"));
    if(deep){
      m.put("peak",peak(Instant.now()));var idle=rates(true);
      m.put("idleInRate",idle[0]);m.put("idleCacheRate",idle[1]);m.put("idleOutRate",idle[2]);
    }
    m.put("hasKey",prefs.contains("sealed"));m.put("model",model());m.put("timeout",prefs.getInt("timeout",75));
    m.put("day",budget("day"));m.put("month",budget("month"));
    m.put("inRate",price("inRate",0));m.put("cacheRate",price("cacheRate",1));m.put("outRate",price("outRate",2));
    m.put("today",totals(day(false)));m.put("monthly",totals(day(true)));m.put("total",totals(0));
    m.put("words",json.convertValue(vocab,Map.class));
    m.put("status",index.rows("SELECT status,count(*) n FROM ai_state WHERE provider=? GROUP BY status ORDER BY n DESC",provider));
    m.put("reason",prefs.getString("reason",""));
    var est=index.rows("SELECT count(*) works,coalesce(sum(CASE kind WHEN 'video' THEN 8 WHEN 'live' THEN 4 WHEN 'liveAlbum' THEN 4*mediaCount WHEN 'mixed' THEN 4*mediaCount ELSE mediaCount END),0) frames FROM library_works w WHERE NOT EXISTS(SELECT 1 FROM ai_state s WHERE s.work=w.id)").get(0);
    long frames=(long)est.get("frames"),works=(long)est.get("works");
    long tokens=frames*700+(works+frames/6)*6500;
    m.put("remaining",works);m.put("frames",frames);m.put("estimate",tokens+works*400);
    m.put("estimateCost",cost(tokens,0,works*400));
    return m;
  }
  String post(MethodCall call,List<Long> ids)throws IOException{
    String action=call.argument("action");
    if(action.equals("compare")||action.equals("models")||action.equals("test")){
      if(!provider.equals(current(context))||call.hasArgument("provider")&&!provider.equals(call.argument("provider")))return "服务商已经切换";
      if(!prefs.contains("sealed"))return "请先填写密钥";
      try{
        if(action.equals("compare"))return compare(ids);
        if(action.equals("test"))return demo();
        String message=testModels();
        prefs.edit().putString("connection",message).apply();
        return message;
      }catch(Halt h){return h.getMessage();}
      catch(IllegalStateException e){return "密钥不可用或尚未填写";}
      catch(IOException e){return "网络或响应异常，请检查网络和用量";}
      catch(IllegalArgumentException e){return "响应格式不符";}
    }
    synchronized(LOCK){
      if(!provider.equals(current(context))||call.hasArgument("provider")&&!provider.equals(call.argument("provider")))return "请刷新服务商";
      String key=Objects.toString(call.argument("key"),"");
      String value=Objects.toString(call.argument("value"),"").trim();
      boolean on="true".equals(value);
      var editor=prefs.edit();
      long epoch=System.nanoTime();
      switch(action){
        case "switch" -> {
          if(!Set.of(OPEN,DS).contains(value))throw new IllegalArgumentException();
          editor.putBoolean("auto",false);
          shared.edit().putString("provider",value).commit();
        }
        case "category","display","rule","precision","learn","mature" -> {
          if(action.equals("mature")&&on&&!PreviewJob.prefs(context).getBoolean("libraryLock",false))return "请先在存储设置开启媒体库锁";
          book();
          var e=shared.edit();
          if(action.equals("display")){
            if(!book().rules.has(key)||value.length()>24)return "显示名最多 24 字";
            if(value.isEmpty())e.remove("show."+key);else e.putString("show."+key,value);
            return e.commit()?"已更新":"保存失败";
          }else if(action.equals("category")){
            var set=new HashSet<>(book.disabled);
            var members=new HashSet<String>();
            for(var word:delta.path("categories").path(key))members.add(AiRules.canonical(word.asText(),vocab.path("别名")));
            book.rules.fields().forEachRemaining(entry->{
              if(key.equals(entry.getValue().path("category").asText())||members.contains(entry.getKey())){
                if(on)set.remove(entry.getKey());else set.add(entry.getKey());
              }
            });
            e.putStringSet("disabledRules",set);
          }else if(action.equals("precision")){
            if(!book().profile.path("profiles").has(value))return "未知抽帧档位";
            e.putString("precision",value);
          }else if(action.equals("rule")){
            if(!book().rules.has(key))return "未找到规则";
            var set=new HashSet<>(book.disabled);
            if(on)set.remove(key);else set.add(key);
            e.putStringSet("disabledRules",set);
          }else e.putBoolean(action,on);
          if(!action.equals("learn"))e.putLong("dictionary",epoch);
          if(!e.commit())return "未能保存配置";
          if(action.equals("learn"))return "已更新";
        }
        case "forget","adopt","rollback" -> {return new AiReview(this).preference(action,key);}
        case "undo" -> {return new AiReview(this).undo(ids.get(0));}
        case "manual" -> {
          var tag=AiRules.canonical(key,vocab.path("别名"));
          if(book().rules.path(tag).path("mode").asText().equals("behavior"))return "观看行为只在本地偏好中统计";
          if(ACCOUNT.contains(tag)&&value.equals("1"))return "账号标签请在博主分类中设置";
          if(tag.equals("限制展示")&&value.equals("1")&&!PreviewJob.prefs(context).getBoolean("libraryLock",false))return "请先开启媒体库锁以保护私人分级";
          new AiReview(this).correct(ids,tag,Integer.parseInt(value));return "已更新人工标记";
        }
        case "secret" -> {
          try{AiKey.access(prefs,deep,value);editor.remove("connection");}catch(IllegalStateException e){return "密钥保存失败，请检查格式和设备密钥库";}
          if(value.isEmpty())editor.putBoolean("enabled",false).putBoolean("auto",false);
        }
        case "config" -> {
          switch(key){
            case "auto","enabled","mobile","charging","unmetered","paused","background","thinking","idle","wifi","fromPreview" -> {
              if(on&&(key.equals("enabled")||key.equals("auto"))&&!prefs.contains("sealed"))return "请先保存密钥";
              if(key.equals("auto")&&on)editor.putBoolean("enabled",true);
              if(key.equals("auto")&&on&&!prefs.getBoolean("auto",false))editor.putLong("since",System.currentTimeMillis());
              editor.putBoolean(key,on);
              if(key.equals("enabled")&&!on)editor.putBoolean("auto",false);
            }
            case "timeout" -> {if(!value.matches("[0-9]{2,3}")||Integer.parseInt(value)<15||Integer.parseInt(value)>300)return "超时范围为 15 至 300 秒";editor.putInt(key,Integer.parseInt(value));}
            case "model" -> {if(deep)return "仅支持 deepseek-flash";editor.remove("connection");if(!value.matches("[A-Za-z0-9._:-]{1,100}"))return "请填写有效模型 ID";editor.putString(key,value);}
            case "day","month","inRate","outRate","cacheRate","idleInRate","idleOutRate","idleCacheRate" -> {
              if(!value.matches("[0-9]{1,6}(\\.[0-9]{1,8})?"))return "请输入非负金额";
              editor.putString(key.endsWith("Rate")?model()+"."+key:key,value);
            }
            default -> throw new IllegalArgumentException();
          }
        }
        case "word" -> {
          if(ACCOUNT.contains(key))return "账号词条请在博主分类中设置";
          if(key.isEmpty()||key.length()>32||value.length()>200||key.contains("\n"))return "标签 1 至 32 字，判据最多 200 字";
          String category=call.argument("group");
          if(category.equals("别名")&&book().rules.has(key)&&!vocab.path("别名").has(key))return "内置规则的键不能改为别名";
          if(category.equals("别名")&&Set.of("adult","account","manual").contains(book().rules.path(value).path("mode").asText()))return "受限词不能用于普通别名";
          if(!Set.of("别名","受限风格","风格","自定义").contains(category))throw new IllegalArgumentException();
          if(category.equals("别名")){
            if(!value.isEmpty()&&(!book().rules.has(value)||terms(vocab,true).has(key)))return "别名需指向已有标签且不与标签同名";
          }else if(!vocab.path(category).has(key)&&(terms(vocab,true).has(key)||vocab.path("别名").has(key)))return "标签或别名已存在";
          if(!vocab.has(category))vocab.putObject(category);
          var group=(ObjectNode)vocab.get(category);
          var groups=new SmartGroups(this);
          if(value.isEmpty()){
            if(groups.references(key)>0)return "请先修订引用该词的分组，再删除";
            if(!category.equals("别名")&&!category.equals("自定义"))return "内置判据不能为空";
            group.remove(key);
            if(category.equals("自定义")){
              var it=vocab.path("别名").fields();
              while(it.hasNext())if(it.next().getValue().asText().equals(key))it.remove();
            }
          }else group.put(key,value);
          if(vocab.toString().length()>6000)return "词表过长，请先精简";
          var words=shared.edit().putString("words",vocab.toString());
          words.putLong("dictionary",System.currentTimeMillis());
          if(category.equals("别名")&&!value.isEmpty()){
            String warning=groups.merge(key,value,words);
            if(!warning.isEmpty())return warning;
          }
          if(!words.commit())return "无法写入词典";
        }
        case "history" -> {
          if(!enabled())return "请先开启 AI";
          index.seed(true,0,provider,model());
        }
        case "cancel" -> index.db.runInTransaction(()->index.write("UPDATE ai_state SET status='已取消',generation=? WHERE provider=? AND status IN ('待分析','分析中','限流','提取中',?)",epoch,provider,LIMIT));
        case "retry" -> index.db.runInTransaction(()->index.write("UPDATE ai_state SET status='待分析',tries=0,generation=? WHERE provider=? AND target=? AND status NOT IN ('完成','分析中','提取中','已忽略','待分析',?,'模型拒绝','手动设置','已取消')",epoch,provider,model(),AiIndex.UNKNOWN));
        case "adult","ignore","redo","high" -> {
          if(ids.isEmpty())throw new IllegalArgumentException();
          if(action.equals("adult")&&on&&(!shared.getBoolean("mature",false)||ids.size()!=1||!Set.of("official","personal").contains(key)))return "先开启受限风格复核，并逐件核实可靠上下文";
          if((action.equals("high")||action.equals("redo"))&&!enabled())return "请先开启 AI";
          index.db.runInTransaction(()->{
            for(long id:ids){
              index.write(AiIndex.INSERT+"id=?",epoch,0,provider,model(),id);
              if(action.equals("adult")){
                index.write("UPDATE ai_state SET adult=?,generation=?,checkpoint='',status='手动设置' WHERE work=?",on?(key.equals("official")?2:3):0,epoch,id);
                index.write("DELETE FROM ai_review WHERE work=?",id);
                index.write("DELETE FROM ai_hit WHERE work=? AND manual=0",id);
              }else if(action.equals("ignore")){
                index.write("DELETE FROM ai_review WHERE work=?",id);
                index.write("UPDATE ai_state SET status='已忽略',generation=?,checkpoint='',summary='' WHERE work=?",epoch,id);
                index.write("DELETE FROM ai_hit WHERE work=? AND manual=0",id);
              }else index.write("UPDATE ai_state SET status='待分析',generation=?,provider=?,target=?,history=0,tries=0,checkpoint=? WHERE work=?",epoch,provider,model(),action.equals("high")?"{\"high\":true}":"",id);
            }
          });
        }
        case "clear" -> {
          context.getSharedPreferences(FILE+"_"+(deep?OPEN:DS),0).edit().putBoolean("enabled",false).putBoolean("auto",false).putLong("epoch",epoch).commit();
          editor.putBoolean("enabled",false).putBoolean("auto",false);
          index.db.runInTransaction(()->{index.write("DELETE FROM ai_hit WHERE manual=0");index.write("DELETE FROM ai_state");index.write("DELETE FROM ai_review");});
        }
        default -> throw new IllegalArgumentException();
      }
      if(!editor.remove("reason").putLong("epoch",epoch).commit())return "未能保存配置";
      AnalysisJob.reconcile(context);
      return "已更新";
    }
  }
  okhttp3.Call api(JsonNode body){
    var request=http(deep,AiKey.access(prefs,deep,null),body);
    var call=client.newCall(request);
    call.timeout().timeout(prefs.getInt("timeout",75),TimeUnit.SECONDS);
    return call;
  }
  static JsonNode read(okhttp3.Response r)throws IOException{
    try(var stream=r.body().byteStream()){
      byte[] bytes=stream.readNBytes(2_000_001);
      if(bytes.length>2_000_000)throw new IOException();
      return json.readTree(bytes);
    }
  }
  String testModels()throws IOException{
    try(var r=api(null).execute()){
      var root=read(r);
      if(!r.isSuccessful())return error(r.code(),root);
      if(!root.path("data").isArray())return "模型列表响应异常";
      for(var item:root.path("data"))if(model().equals(item.path("id").asText()))return "连接正常，列表包含所选模型。视觉权限需另测";
      return "连接正常，但模型列表中未找到所选 ID";
    }
  }
  String demo()throws IOException{
    if(!enabled())return "请先开启 AI";
    var bmp=Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888);
    Canvas canvas=new Canvas(bmp); canvas.drawColor(Color.WHITE);
    var paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.BLUE);canvas.drawCircle(155,205,95,paint);
    paint.setColor(Color.RED);canvas.drawRect(310,265,455,410,paint);
    var frames=json.createArrayNode();frames.addObject().put("id","f1").put("slot",0).put("timeMs",-1);
    var result=send(frames,List.of(Base64.getEncoder().encodeToString(AiFrames.encode(bmp))),false,prefs.getLong("epoch",0),0,0);
    return "实际响应 · "+result.path("summary").asText();
  }
  static final class Halt extends IOException {Halt(String message){super(message);}}
  String compare(List<Long> ids)throws IOException{
    if(ids.isEmpty()||ids.size()>6)return "请选择 1 至 6 件作品";
    var other=new AiLibrary(context,deep?OPEN:DS);
    if(!enabled()||!other.prefs.contains("sealed"))return "需开启当前服务并配置两家密钥";
    var frames=json.createArrayNode();List<String> images=new ArrayList<>();
    var dao=index.db.resourceDao();
    for(long id:ids){
      if(index.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",id)>0)return "已排除私人分级作品";
      var row=dao.getById(id);
      if(row==null||row.parentId!=0)return "作品已变化";
      var source=AiFrames.sources(row,dao.getByParentId(id)).get(0);
      byte[] jpeg=AiFrames.thumb(context,source.still()!=null?source.still():source.video(),source.still()!=null?-1:0);
      images.add(Base64.getEncoder().encodeToString(jpeg));
      frames.addObject().put("id","f"+images.size()).put("slot",images.size()-1).put("timeMs",source.still()!=null?-1:0);
    }
    StringBuilder result=new StringBuilder();
    long epoch=prefs.getLong("epoch",0);
    for(var ai:List.of(this,other)){
      long start=SystemClock.elapsedRealtime();
      result.append(ai.provider).append(" · ").append(ai.model()).append("\n");
      try{
        var output=ai.submit(frames,images,false,epoch,0,0,this);
        Set<String> tags=new LinkedHashSet<>();
        for(var hit:output.path("hits"))tags.add(hit.path("tag").asText());
        result.append(String.join("、",tags)).append("\n").append(output.path("summary").asText())
          .append("\n").append(output.path("bill").asText());
      }catch(Halt e){
        result.append(e.getMessage());
        if(e.getMessage().equals("模型拒绝"))break;
      }
      result.append(" · ").append(SystemClock.elapsedRealtime()-start).append(" ms\n");
    }
    return result.toString();
  }
  ObjectNode send(ArrayNode frames,List<String> images,boolean adult,long epoch,long id,long gen)throws IOException{
    return submit(frames,images,adult,epoch,id,gen,this);
  }
  ObjectNode submit(ArrayNode frames,List<String> images,boolean adult,long epoch,long id,long gen,AiLibrary owner)throws IOException{
    String requestId=UUID.randomUUID().toString();
    okhttp3.Call call;
    long stamp=System.currentTimeMillis();
    double[] rates=rates(!peak(Instant.ofEpochMilli(stamp)));
    String requested=model();
    var batch=book().new Batch(frames,adult);
    synchronized(LOCK){
      if(LibraryLock.blocked(context)||!owner.enabled()||!current(context).equals(owner.provider)||owner.prefs.getLong("epoch",0)!=epoch||
          id!=0&&(prefs.getBoolean("paused",false)||index.value("SELECT generation FROM ai_state WHERE work=? AND status='提取中' AND provider=? AND target=?",id,provider,requested)!=gen))
        throw new Halt("已暂停");
      if(rates[0]<=0||rates[2]<=0)throw new Halt("请设置模型价格");
      double reserve=((12000+frames.size()*1600)*Math.max(rates[0],rates[1])+MAX_OUT*rates[2])/1e6;
      for(String period:List.of("day","month"))
        if(((Number)totals(day(period.equals("month"))).get("amount")).doubleValue()+reserve>budget(period))throw new Halt(LIMIT);
      var body=batch.requestBody(requested,assetText(),asset("ai03-schema.json"),frames,images);
      if(json.writeValueAsBytes(body).length>8*1024*1024)throw new Halt("请求超过本地体积预算");
      if(index.busy())throw new Halt("已暂停");
      call=api(deep?chat(body,prefs.getBoolean("thinking",false)):body);
      index.db.runInTransaction(()->{
        if(id!=0){
          index.write("UPDATE ai_state SET status='分析中' WHERE work=? AND generation=?",id,gen);
          if(index.value("SELECT changes()")==0)throw new IllegalStateException();
        }
        index.write("INSERT INTO ai_usage(request,stamp,input,output,pending,cached,work,provider,model,amount) VALUES(?,?,0,0,1,0,?,?,?,?)",
            requestId,stamp,id,provider,requested,reserve);
      });
    }
    String status=AiIndex.UNKNOWN;
    try(var response=call.execute()){
      var answer=read(response);
      String problem=error(response.code(),answer);
      var u=answer.path("usage");
      double amount=0;
      String actual=answer.path("model").asText(requested);
      if(deep&&actual.equals(FLASH))actual="deepseek-flash (V4.1-Flash-1214，文档版本)";
      final String modelName=actual;
      if(input(u)>=0&&output(u)>=0&&cached(u)>=0&&cached(u)<=input(u)){
        double spent=charge(u,rates[0],rates[1],rates[2]);
        index.db.runInTransaction(()->index.write("UPDATE ai_usage SET input=?,output=?,cached=?,model=?,pending=0,amount=? WHERE request=?",
            input(u),output(u),cached(u),modelName,spent,requestId));
        amount=spent;
      }else if(response.code()>=400&&response.code()<500&&response.code()!=408)
        index.db.runInTransaction(()->index.write("DELETE FROM ai_usage WHERE request=?",requestId));
      else if(problem.isEmpty())throw new Halt(AiIndex.UNKNOWN);
      if(!problem.isEmpty())throw new Halt(problem);
      try{
        var data=answer(answer);
        var output=batch.validate(data);
        output.put("actual",actual).put("amount",amount).put("input",input(u)).put("output",output(u)).put("cached",cached(u)).put("request",requestId);
        status=String.format(Locale.ROOT,"%s · %d Token · 估算 %s%.7f",actual,input(u)+output(u),deep?"¥":"$",amount);
        return output.put("bill",status);
      }catch(IOException|IllegalArgumentException malformed){throw new Halt("证据不足".equals(malformed.getMessage())?"信息不足":"响应格式不符");}
    }catch(Halt h){status=h.getMessage();throw h;}
    catch(IOException interrupted){throw new Halt(AiIndex.UNKNOWN);}
    finally{prefs.edit().putString("last",status).apply();}
  }
  String assetText()throws IOException{try(var in=context.getAssets().open("dfai/ai03-prompt.txt")){return new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}}
}
