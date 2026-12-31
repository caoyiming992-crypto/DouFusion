package com.hhst.dydownloader.library;

import android.content.*;
import android.graphics.*;
import android.os.*;
import com.hhst.dydownloader.db.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.flutter.plugin.common.MethodCall;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.time.*;
import java.util.concurrent.TimeUnit;
import static com.hhst.dydownloader.library.Vision.*;

class AiLibrary {
  String batchScope="";
  long compareWork;
  String comparisonConsent;
  double comparisonLimit=Double.POSITIVE_INFINITY;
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
    var terms=readTerms(context);
    delta=terms.extra();
    vocab=terms.words();
  }
  record Terms(ObjectNode words,ObjectNode extra){}
  // Cache only shipped assets. Aliases and edits are mutable per library, never shared.
  private static volatile java.lang.ref.SoftReference<Terms> shipped=new java.lang.ref.SoftReference<>(null);
  private static volatile java.lang.ref.SoftReference<ArrayNode> ruleSource=new java.lang.ref.SoftReference<>(null);
  static Terms readTerms(Context c)throws IOException{
    String personal=prefs(c).getString("words",null);
    var base=shipped.get();
    if(personal==null&&base!=null)return new Terms(base.words.deepCopy(),base.extra.deepCopy());
    var delta=object(c,"ai04-tags.json");
    var vocab=extend(personal==null?object(c,"tags.json"):(ObjectNode)json.readTree(personal),object(c,"vocabulary.json"));
    AiRules.aliases(vocab,delta);
    if(personal==null)shipped=new java.lang.ref.SoftReference<>(new Terms(vocab.deepCopy(),delta.deepCopy()));
    return new Terms(vocab,delta);
  }
  static ObjectNode object(Context c,String name)throws IOException{
    try(var in=c.getAssets().open("dfai/"+name)){return (ObjectNode)json.readTree(in);}
  }
  ObjectNode asset(String name)throws IOException{return object(context,name);}
  static String model(boolean deep,SharedPreferences p){return deep?FLASH:p.getString("model",DEFAULT);}
  String model(){return model(deep,prefs);}
  private AiRules book;
  AiRules book()throws IOException{
    if(book==null)book=rules(context,new Terms(vocab,delta));
    return book;
  }
  static AiRules rules(Context c,Terms t)throws IOException{
    var source=ruleSource.get();
    if(source==null)try(var in=c.getAssets().open("dfai/ai03-rules.json")){
      source=(ArrayNode)json.readTree(in);
      ruleSource=new java.lang.ref.SoftReference<>(source);
    }
    // AiRules copies each rule before applying the current user's choices.
    var all=json.createArrayNode().addAll(source).addAll((ArrayNode)t.extra().get("add"));
    return new AiRules(all,object(c,"ai03-budget.json"),t.words(),prefs(c).getStringSet("disabledRules",Set.of()));
  }
  String precision(){return shared.getString("precision","均衡");}
  String version(){return provider+"/"+model()+"/"+AiRules.REV+"/"+shared.getLong("dictionary",1)+"/"+precision()+"/"+prefs.getBoolean("fromPreview",false)+(prefs.getBoolean("observe241",false)?"/observe241":"");}
  Map<String,Object> ruleInfo()throws IOException{
    var list=new ArrayList<Map<String,Object>>();
    var hidden=ReviewScope.hidden(this);
    book().rules.fields().forEachRemaining(e->{
      if(hidden.contains(e.getKey()))return;
      var r=e.getValue().deepCopy();
      ((ObjectNode)r).put("id",e.getKey()).put("active",!book.disabled.contains(e.getKey())).put("display",shared.getString("show."+e.getKey(),""));
      list.add(json.convertValue(r,Map.class));
    });
    return Map.of("aliases",ReviewScope.present(vocab.path("别名"),hidden),"categories",ReviewScope.present(delta.path("categories"),hidden),"items",list,"revision",AiRules.REV,"profile",precision(),"feedback",new AiReview(this).stats());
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
    return Quote23.amount(input,cached,output,r);
  }
  ZoneId billingZone(){return deep?BEIJING:ZoneId.systemDefault();}
  long day(boolean month){return day(month,Instant.now());}
  long day(boolean month,Instant when){
    var zone=billingZone();var date=when.atZone(zone).toLocalDate();
    return (month?date.withDayOfMonth(1):date).atStartOfDay(zone).toInstant().toEpochMilli();
  }
  // Legacy receipts use REAL. Sum their canonical decimal values, not binary
  // subtotals, so a budget equal to the remaining reservation is usable.
  record Ledger(BigDecimal paid,BigDecimal held,long input,long cached,long output,long pending){
    BigDecimal total(){return paid.add(held);}
  }
  Ledger ledger(long since){
    long in=0,cached=0,out=0,pending=0;
    var paid=BigDecimal.ZERO;var held=paid;
    try(var rows=index.db.query("SELECT input,cached,output,pending,amount FROM ai_usage WHERE provider=? AND (stamp>=? OR pending=1)",new Object[]{provider,since})){
      while(rows.moveToNext()){
        in+=rows.getLong(0);cached+=rows.getLong(1);out+=rows.getLong(2);
        var value=BigDecimal.valueOf(rows.getDouble(4));
        if(rows.getLong(3)==0)paid=paid.add(value);
        else{pending++;held=held.add(value);}
      }
    }
    return new Ledger(paid,held,in,cached,out,pending);
  }
  Map<String,Object> totals(long since){
    var l=ledger(since);
    return Map.of("tokens",l.input+l.output,"cached",l.cached,"missed",l.input-l.cached,"unknown",l.pending,
        "amount",l.total().doubleValue(),"paid",l.paid.doubleValue(),"held",l.held.doubleValue());
  }
  double budget(String name){return Double.parseDouble(prefs.getString(name,name.equals("day")?"1":"5"));}
  static boolean enabled(SharedPreferences p){return p.getBoolean("enabled",false)&&p.contains("sealed");}
  boolean enabled(){return enabled(prefs);}
  Map<String,Object> settings(){
    Map<String,Object> m=new HashMap<>();
    for(String name:List.of("enabled","auto","mobile","paused","background","charging","unmetered","wifi" ,"idle","thinking","fromPreview","observe241"))
      m.put(name,prefs.getBoolean(name,name.equals("background")||name.equals("charging")||name.equals("unmetered")));
    ReplyVault.purge(index);
    m.putAll(mode());
    m.put("rawMode",shared.getString("rawMode","off"));
    m.put("rawBytes",index.value("SELECT sum(length(content)) FROM df_reply"));
    m.put("title231",shared.getBoolean("title231",false));
    m.put("duo231",shared.getBoolean("duo231",false));
    m.put("device",Encoder231.installed(context));
    m.put("outfit",ImageTower.Model.OUTFIT.installed(context));
    m.put("segment",ImageTower.Model.REGION.installed(context));
    var models=new LinkedHashMap<String,String>();
    for(var item:ImageTower.Model.values()){
      var text=switch(item){
        case GENERAL -> "SigLIP 2 · 通用画面";
        case OUTFIT -> "Marqo FashionCLIP · 穿搭";
        case REGION -> "SegFormer B0 · 衣物区域";
      };
      models.put(text,item.installed(context)?"已内置 · "+item.state:"文件不匹配");
    }
    for(var name:List.of("pose","hand")){
      String title=name.equals("pose")?"Pose Lite · 身体关键点":"Hand · 按需手部复核";
      try(var fd=context.getAssets().openFd("offline/"+name+".tflite")){
        models.put(title,fd.getLength()==(name.equals("pose")?2818390:5478949)?"已内置 · "+Landmarks250.state.getOrDefault(name,"未加载"):"文件不匹配");
      }catch(IOException missing){models.put(title,"未内置");}
    }
    m.put("modelStates",models);
    m.put("pipeline",GarmentVision.PIPELINE);
    m.put("deviceCount",index.value("SELECT count(*) FROM df_profile WHERE json_extract(features,'$.encoder')=?",Encoder231.MODEL));
    m.put("personal",shared.getBoolean("personal",true));m.put("learn",shared.getBoolean("learn",false));
    m.put("mature",shared.getBoolean("mature",false));
    m.put("precision",precision());
    var costs=new Quote23(this);
    m.put("reserve",costs.upper(6));m.put("demoCost",costs.upper(1));
    m.put("provider",provider);m.put("connection",prefs.getString("connection","未测试"));
    m.put("last",prefs.getString("last","暂无"));m.put("demoStatus",prefs.getString("demoStatus","尚未测试几何图"));
    if(deep){
      m.put("peak",peak(Instant.now()));var idle=rates(true);
      m.put("idleInRate",idle[0]);m.put("idleCacheRate",idle[1]);m.put("idleOutRate",idle[2]);
    }
    m.put("hasKey",prefs.contains("sealed"));m.put("model",model());m.put("timeout",prefs.getInt("timeout",75));
    m.put("day",budget("day"));m.put("month",budget("month"));
    m.put("inRate",price("inRate",0));m.put("cacheRate",price("cacheRate",1));m.put("outRate",price("outRate",2));
    m.put("today",totals(day(false)));m.put("monthly",totals(day(true)));m.put("total",totals(0));
    m.put("undoAudit",index.value("SELECT count(*) FROM df_audit"));
    m.put("words",ReviewScope.present(vocab,ReviewScope.hidden(this)));
    m.put("lock",PreviewJob.prefs(context).getBoolean("libraryLock",false));
    m.put("status",index.rows("SELECT status,count(*) n FROM ai_state WHERE provider=? GROUP BY status ORDER BY n DESC",provider));
    m.put("reason",prefs.getString("reason",""));
    new Queue23(this).describe(m);
    m.put("single",budget("single"));m.put("batch",budget("batch"));m.put("fx",prefs.getString("fx","0"));
    m.put("recentCost",index.rows("SELECT u.request,u.amount,c.estimate,c.reserve,c.price,u.pending,u.input,u.output,u.cached,u.stamp FROM df_cost c JOIN ai_usage u USING(request) WHERE u.provider=? ORDER BY u.stamp DESC LIMIT 3",provider));
    return m;
  }
  Map<String,Object> mode(){
    var row=index.rows("SELECT device,cloud,notice FROM df_mode").get(0);
    boolean device=(long)row.get("device")==1;
    boolean cloud=provider.equals(row.get("cloud"));
    var selected=cloud?device?"both":"cloud":device?"local":shared.getString("choice."+provider,"local");
    row.put("provider",provider);
    row.put("model",model());
    row.put("mode",selected);
    row.put("active",device||cloud);
    String reason=shared.getString("dispatchError","");
    if(device&&shared.getBoolean("devicePause",false))reason="本机分析已暂停";
    else if(device&&reason.isEmpty()&&index.value(Device231.FRESH)>0){
      var lane=index.rows("SELECT reason FROM df_scheduler WHERE lane='本机' AND stage IN ('等待','被拒','让行')");
      if(!lane.isEmpty())reason=lane.get(0).get("reason").toString();
    }
    row.put("delivery",device||cloud?reason:"");
    row.put("deviceAuto",device);
    row.put("auto",cloud);
    row.put("allowed",enabled());
    row.put("day",budget("day"));
    row.put("month",budget("month"));
    row.put("cap",new Quote23(this).parameters()+"/"+budget("day")+"/"+budget("month")+"/"+budget("single"));
    return row;
  }
  private String setMode(MethodCall call,String key,boolean on){
    if(!Set.of("local","both","cloud").contains(key))return "请选择分析方式";
    boolean cloud=on&&!key.equals("local");
    boolean local=on&&!key.equals("cloud");
    if(cloud){
      if(!enabled())return "请先在 AI 设置授权当前云服务";
      if(!model().equals(call.argument("model"))||!mode().get("cap").equals(call.argument("cap")))
        return "模型、价格或预算已变化，请重新确认";
      if(rates(false)[0]<=0||rates(false)[2]<=0||budget("day")<=0||budget("month")<=0||budget("single")<=0)
        return "请先设置模型单价和可用预算";
    }
    if(!shared.edit().putString("choice."+provider,key).commit())return "无法保存方式";
    Run240.configure(this,local,cloud);
    AnalysisJob.reconcile(context);
    return "已更新";
  }
  // Per invocation. The UI does not infer success or undo scope from a localized message.
  Long committedEdit;
  List<Map<String,Object>> decisions=List.of();
  String post(MethodCall call,List<Long> ids)throws IOException{
    committedEdit=null;decisions=List.of();
    String action=call.argument("action");
    var changed=new LinkedHashSet<String>();
    var value=dispatch(call,ids,changed);
    if(changed.isEmpty()&&Set.of("applyTag","rule","category","threshold","word").contains(action))return value;
    if(Set.of("rule","category","word","learn","personal","threshold").contains(action)
        &&index.value("SELECT 1 FROM df_rule LIMIT 1")!=0)Rule241.refresh(index);
    if(index.value(Rule241.TODO)!=0)Training23.schedule(context,0);
    if(Set.of("box241","edit231","convert231","manual","learn","undo","undo231","retryLearning").contains(action)&&shared.getBoolean("learn",false)
       &&(index.value("SELECT 1 FROM df_need WHERE reason='' LIMIT 1")!=0||index.value(Boxes241.TODO)>0))Training23.schedule(context,0);
    if(!changed.isEmpty())index.write("""
        INSERT INTO df_focus(tag) SELECT value FROM json_each(?) WHERE true
        ON CONFLICT(tag) DO UPDATE SET cursor=0""",json.writeValueAsString(changed));
    if(Set.of("learn","tune241","box241","edit231","undo231","convert231","manual","undo","applyTag","rule","category","threshold","word","adopt","rollback","enroll").contains(action)
        &&shared.getBoolean("learn",false)&&shared.getBoolean("reclass",false))
      new Training23(this).start(false);
    return value;
  }
  private String dispatch(MethodCall call,List<Long> ids,Set<String> changed)throws IOException{
    String action=call.argument("action");
    if(action.equals("box241"))return new Boxes241(this).command(ids.get(0),call);
    if(action.equals("title231")||action.equals("titlesHistory"))return Title231.set(context,Boolean.TRUE.equals(call.argument("value")),action.equals("titlesHistory"));
    if(action.equals("models")||action.equals("test")){
      if(!provider.equals(current(context))||call.hasArgument("provider")&&!provider.equals(call.argument("provider")))return "服务商已经切换";
      if(!prefs.contains("sealed"))return "请先填写密钥";
      try{

        if(action.equals("test")){
          try{String result=demo();prefs.edit().putString("demoStatus",result).apply();return result;}
          catch(Halt h){prefs.edit().putString("demoStatus",h.getMessage()).apply();throw h;}
        }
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
        case "mode240" -> {return setMode(call,key,on);}
        case "rawMode" -> {return ReplyVault.change(this,value,ids.isEmpty()?0:ids.get(0));}
        case "startLocal" -> {return new Order231(this).history();}
        case "submit231" -> {return new Order231(this).submit(Order231.scope(call),ids,Objects.toString(call.argument("stamp"),""));}
        case "edit231" -> {return new Catalog231(this).save(call,ids);}
        case "undo231" -> {return new Catalog231(this).undo(Long.parseLong(key));}
        case "cover231" -> {
          if(ids.isEmpty())index.write("DELETE FROM df_cover WHERE tag=?",key);
          else {
            // Use the same membership predicate as the picker, including child tags and exclusions.
            var args=new ArrayList<Object>(List.of(key,ids.get(0)));
            String match=AiIndex.condition(List.of(key),args);
            boolean saved=index.db.runInTransaction(()->{
              index.write("INSERT OR REPLACE INTO df_cover SELECT ?,work FROM ai_hit h WHERE work=? AND "
                  +AiIndex.ACTIVE+" AND ("+match+") LIMIT 1",args.toArray());
              return index.value("SELECT changes()")>0;
            });
            if(!saved)return "作品已不在此标签下，请重新选择封面";
          }
          return "已更新封面";
        }
        case "retryLearning" -> {
          if(!shared.getBoolean("learn",false))return "请先开启从标注学习";
          index.write("UPDATE df_need SET reason='' WHERE reason<>''");
          return "已安排本机重试，不会调用云端";
        }
        case "tune241" -> {return Tune241.set(this,key,value);}
        case "dry241" -> {return new Trial241(this).command(call,key,ids);}
        case "rule241" -> {return new Rule241(this).command(call,key);}
        case "study241" -> {return new Study241(this).control(call,key,value);}
        case "convert231" -> {return new Training23(this).convert(ids);}
        case "duo231" -> {
          if(!shared.edit().putBoolean("duo231",on).commit())return "配置未保存";
          return "已更新";
        }
        case "deviceAuto","devicePause" -> {
          var edit=shared.edit().putBoolean(action,on);
          if(action.equals("deviceAuto")&&on&&!shared.getBoolean("deviceAuto",false)){
            edit.putLong("deviceSince",System.currentTimeMillis());
          }
          if(!edit.commit())return "保存失败";
          if(action.equals("deviceAuto"))Run240.configure(this,on,provider.equals(mode().get("cloud"))&&enabled());
          AnalysisJob.reconcile(context);
          return "已更新";
        }
        case "retryLocal" -> {return Run240.retryLocal(this,ids);}
        case "reconcile240" -> {
          AnalysisJob.reconcile(context);
          return "正在核对下载与分析队列，不会自动重试已取消或待核账的请求";
        }
        case "deviceCancel" -> {
          index.write("UPDATE ai_state SET status='已取消' WHERE provider='本机' AND status IN('待分析','提取中')"+(ids.isEmpty()?"":" AND work="+ids.get(0)));
          return "已取消本机任务";
        }
        case "undoAudit" -> {return "已恢复 "+new Queue23(this).undoAudit()+" 条依据";}
        case "audit" -> {return "已撤下 "+new Queue23(this).audit()+" 条矛盾依据，原始报告和人工决定仍保留";}
        case "focus" -> {
          if(!Queue23.FOCUS.contains(key))return "未知类别";
          var selected=new HashSet<>(new Queue23(this).focus());
          if(on)selected.add(key);else selected.remove(key);
          shared.edit().putStringSet("focus",selected).putLong("dictionary",epoch).commit();
          return "已更新";
        }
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
          if(!action.equals("learn")&&!action.equals("mature"))e.putLong("dictionary",epoch);
          if(!e.commit())return "未能保存配置";
          if(action.equals("rule")||action.equals("category")){
            var updated=shared.getStringSet("disabledRules",Set.of());
            for(String name:book.disabled)if(!updated.contains(name))changed.add(name);
            for(String name:updated)if(!book.disabled.contains(name))changed.add(name);
            book=null;
          }
          if(action.equals("mature")){ReviewScope.setActive(index,on);return "已更新";}
          if(action.equals("learn")){
            if(!on)index.write("UPDATE df_study SET state='暂停',reason='学习已关闭' WHERE state='运行'");
            return "已更新";
          }
        }
        case "privateWord" -> {
          String tag=AiRules.canonical(key,vocab.path("别名"));
          if(tag.isBlank()||tag.length()>32||book().rules.has(tag)||vocab.path("别名").has(tag)||PRIVATE.contains(tag)||ACCOUNT.contains(tag))return "请用新的私人词名";
          return index.db.runInTransaction(()->{
            index.write("INSERT OR IGNORE INTO df_private VALUES(?,1)",tag);
            return index.value("SELECT changes()")>0?"已创建，仅在本机学习":"请用新的私人词名";
          });
        }
        case "applyTag" -> {
          var score=new Local23(this).validation(key);
          if(on&&!(boolean)score.get("pass"))return "尚未通过独立验证";
          shared.edit().putBoolean("apply."+key,on).putString("applySpace."+key,(String)score.get("space")).commit();
          changed.add(key);
          if(!on)new Local23(this).revoke(key);
          return "已更新";
        }
        case "enroll" -> {return new Training23(this).enroll(ids,on);}
        case "advance" -> {index.write("UPDATE df_training SET done=? WHERE work=?",on?1:0,ids.get(0));return "已更新";}
        case "reclass","rescan","continueLocal" -> {
          if(on&&!shared.getBoolean("personal",true))return "请先开启本地预测";
          var t=new Training23(this);
          if(action.equals("reclass"))shared.edit().putBoolean("reclass",on).commit();
          if(!on||action.equals("continueLocal"))t.control(on);
          else if(action.equals("reclass")){
            index.write("INSERT OR IGNORE INTO df_focus(tag) SELECT DISTINCT tag FROM ai_feedback WHERE learn=1");
            t.start(false);
            t.control(true);
          }else t.start(true);
          return "已更新";
        }
        case "undoBatch" -> {new Training23(this).control(false);new Local23(this).undoBatch();return "已撤销最近一批";}
        case "personal" -> {if(!on)shared.edit().putBoolean("reclass",false).commit();if(!on)index.db.runInTransaction(()->new Local23(this).clearOutputs());shared.edit().putBoolean("personal",on).commit();return "已更新";}
        case "threshold" -> {shared.edit().remove("apply."+key).putInt("threshold."+key,Math.max(10,Math.min(90,Integer.parseInt(value)))).commit();changed.add(key);new Local23(this).revoke(key);return "已更新";}
        case "forget","adopt","rollback" -> {if(action.equals("forget")){shared.edit().putBoolean("reclass",false).commit();}return new AiReview(this).preference(action,key);}
        case "undo" -> {return new AiReview(this).undo(ids.get(0));}
        case "manual" -> {
          var tag=AiRules.canonical(key,vocab.path("别名"));
          if(book().rules.path(tag).path("mode").asText().equals("behavior"))return "观看行为只在本地偏好中统计";
          if(ACCOUNT.contains(tag)&&value.equals("1"))return "账号标签请在博主分类中设置";
          if(book().rules.path(tag).path("mode").asText().equals("adult")&&!value.equals("0")&&(ids.size()!=1||!new Catalog231(this).allowed(ids.get(0))))return "需要先逐项核实复核范围";
          if(tag.equals("限制展示")&&!PreviewJob.prefs(context).getBoolean("libraryLock",false))return "请先开启媒体库锁以保护私人分级";
          var review=new AiReview(this);
          String mode=book().rules.path(tag).path("mode").asText();
          index.db.runInTransaction(()->{
            review.correct(ids,tag,Integer.parseInt(value),review.defaultLearn(call),Boolean.TRUE.equals(call.argument("verify")),mode);
            if(review.changes>0)new Local23(this).reviewApplied();
          });
          return review.receipt();
        }
        case "secret" -> {
          if(SENDING.get())return "云请求正在结算，请稍后更换密钥";
          if(!value.isEmpty()&&!AiKey.valid(value))return "密钥格式不正确";
          // Remove old grants before the new credential can become visible, even across a crash.
          if(prefs.contains("sealed"))Run240.withdraw(this);
          try{AiKey.access(prefs,deep,value);}catch(IllegalStateException e){return "密钥保存失败，请检查格式和设备密钥库";}
          editor.remove("connection").remove("demoStatus").putBoolean("enabled",false).putBoolean("auto",false);
        }
        case "config" -> {
          switch(key){
            case "auto","enabled","mobile","charging","unmetered","paused","background","thinking","idle","wifi","fromPreview","observe241" -> {
              if(on&&(key.equals("enabled")||key.equals("auto"))&&!prefs.contains("sealed"))return "请先保存密钥";
              if(key.equals("auto")&&on)editor.putBoolean("enabled",true);
              if(key.equals("auto")&&on&&!prefs.getBoolean("auto",false))editor.putLong("since",System.currentTimeMillis());
              editor.putBoolean(key,on);
              if(key.equals("enabled")&&!on)editor.putBoolean("auto",false);
            }
            case "timeout" -> {if(!value.matches("[0-9]{2,3}")||Integer.parseInt(value)<15||Integer.parseInt(value)>300)return "超时范围为 15 至 300 秒";editor.putInt(key,Integer.parseInt(value));}
            case "model" -> {if(deep)return "仅支持 deepseek-flash";editor.remove("connection");if(!value.matches("[A-Za-z0-9._:-]{1,100}"))return "请填写有效模型 ID";editor.putString(key,value);}
            case "single","batch","fx","day","month","inRate","outRate","cacheRate","idleInRate","idleOutRate","idleCacheRate" -> {
              if(!value.matches("[0-9]{1,6}(\\.[0-9]{1,8})?"))return "请输入非负金额";
              if(key.equals("fx"))editor.putString("fxDate",LocalDate.now().toString());
              editor.putString(key.endsWith("Rate")?model()+"."+key:key,value);
            }
            default -> throw new IllegalArgumentException();
          }
        }
        case "word" -> {
          if(ACCOUNT.contains(key))return "账号词条请在博主分类中设置";
          if(key.isEmpty()||key.length()>32||value.length()>200||key.contains("\n"))return "标签 1 至 32 字，判据最多 200 字";
          String category=call.argument("group");
          if(category.equals("受限风格")&&(!ReviewScope.enabled(this)||LibraryLock.blocked(context)))return "请先开启受限标签复核";
          if(category.equals("别名")&&book().rules.has(key)&&!vocab.path("别名").has(key))return "内置规则的键不能改为别名";
          if(category.equals("别名")&&Set.of("adult","account","manual").contains(book().rules.path(value).path("mode").asText()))return "受限词不能用于普通别名";
          if(!Set.of("别名","受限风格","风格","自定义").contains(category))throw new IllegalArgumentException();
          if(category.equals("别名")){
            if(!value.isEmpty()&&(!book().rules.has(value)||terms(vocab,true).has(key)))return "别名需指向已有标签且不与标签同名";
          }else if(!vocab.path(category).has(key)&&(terms(vocab,true).has(key)||vocab.path("别名").has(key)))return "标签或别名已存在";
          var candidate=vocab.deepCopy();
          if(!candidate.has(category))candidate.putObject(category);
          var group=(ObjectNode)candidate.get(category);
          var groups=new SmartGroups(this);
          if(value.isEmpty()){
            if(groups.references(key)>0)return "请先修订引用该词的分组，再删除";
            if(!category.equals("别名")&&!category.equals("自定义"))return "内置判据不能为空";
            group.remove(key);
            if(category.equals("自定义")){
              var it=candidate.path("别名").fields();
              while(it.hasNext())if(it.next().getValue().asText().equals(key))it.remove();
            }
          }else group.put(key,value);
          if(candidate.toString().length()>6000)return "词表过长，请先精简";
          var words=shared.edit().putString("words",candidate.toString());
          words.putLong("dictionary",System.currentTimeMillis());
          if(category.equals("别名")&&!value.isEmpty()){
            String warning=groups.merge(key,value,words);
            if(!warning.isEmpty())return warning;
          }
          if(!words.commit())return "无法写入词典";
          vocab.setAll(candidate);
          book=null;
          changed.add(category.equals("别名")&&!value.isEmpty()?value:key);
          if(category.equals("受限风格"))index.write("INSERT OR IGNORE INTO df_limited VALUES(?)",key);
        }
        case "history" -> {return "请在历史分析重新报价";}
        case "cancel" -> index.db.runInTransaction(()->index.write("UPDATE ai_state SET status=CASE WHEN status='分析中' OR EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=ai_state.work AND u.pending=1) THEN ? ELSE '已取消' END WHERE provider=? AND status IN ('待分析','分析中','限流','提取中','旧队列待报价',?)"+(ids.isEmpty()?"":" AND work="+ids.get(0)),AiIndex.UNKNOWN,provider,LIMIT));
        case "retry" -> {
          String selection=ids.isEmpty()?" AND status NOT IN ('部分完成','输出截断','响应格式不符','信息不足')":" AND work IN ("+AiIndex.marks(ids.size())+")";
          var args=new ArrayList<Object>(List.of(provider,model(),AiIndex.UNKNOWN));
          args.addAll(ids);
          index.db.runInTransaction(()->index.write("UPDATE ai_state AS s SET status='待分析',tries=0 WHERE NOT "+AiIndex.UNAPPLIED+" AND provider=? AND target=? AND (status<>'部分完成' OR CASE WHEN json_valid(checkpoint) THEN json_array_length(checkpoint,'$.missing')>0 END) AND status NOT IN ('完成','分析中','提取中','已忽略','待分析','素材已变化，请重新复核','批次配置已改变，请重新复核',?,'模型拒绝','手动设置','已取消','旧队列待报价','已结算待复核','输出截断','响应格式不符','信息不足') AND NOT EXISTS(SELECT 1 FROM df_issue i WHERE i.work=s.work AND i.task=s.generation AND i.provider=s.provider AND i.code LIKE 'BILLED_%') AND (history=0 OR EXISTS(SELECT 1 FROM df_order o WHERE o.work=s.work AND o.generation=s.generation)) AND NOT EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=s.work AND u.pending=1)"+selection,args.toArray()));
        }
        case "skipUncertain" -> {
          if(ids.isEmpty()||!on||LibraryLock.blocked(context))return "请先解锁并确认所选作品";
          index.db.runInTransaction(()->ids.forEach(id->ReviewScope.stop(index,id)));
          AnalysisJob.changed();
          return Observe241.STOP;
        }
        case "adult","ignore","redo","high" -> {
          if(ids.isEmpty())throw new IllegalArgumentException();
          if(!action.equals("ignore"))for(long id:ids)if(ReviewScope.stopped(index,id))return Observe241.STOP;
          if(action.equals("adult")){
            if(LibraryLock.blocked(context)||on&&(!ReviewScope.enabled(this)||ids.size()!=1||!Set.of("official","personal").contains(key)))
              return "先开启受限标签复核，并逐件核实可靠依据";
            index.db.runInTransaction(()->{
              for(long id:ids)ReviewScope.update(index,id,on?(key.equals("official")?2:3):0);
            });
            return "已更新";
          }
          if(!action.equals("ignore"))for(long id:ids){
            if(index.value("SELECT 1 FROM ai_state WHERE work=? AND provider=? AND status IN ('待分析','提取中','分析中','限流')",id,provider)>0)return "已在队列，无需重复提交";
            if(index.value("SELECT 1 FROM ai_usage WHERE work=? AND pending=1 UNION ALL SELECT 1 FROM ai_state WHERE work=? AND provider<>'本机' AND status IN ('模型拒绝','分析中','已取消','旧队列待报价',?,'已结算待复核') UNION ALL SELECT 1 FROM ai_hit WHERE work=? AND manual=1 AND tag='限制展示'",id,id,AiIndex.UNKNOWN,id)>0)return "已取消请到历史分析重新选择，待核账、私密或拒绝的作品不能重发";
          }
          if((action.equals("high")||action.equals("redo"))&&!enabled())return "请先开启 AI";
          index.db.runInTransaction(()->{
            for(long id:ids){
              index.write(AiIndex.INSERT+"id=?",epoch,0,provider,model(),id);
              if(action.equals("ignore"))index.write("DELETE FROM df_profile WHERE work=?",id);
              if(action.equals("ignore")){
                index.write("DELETE FROM df_audit WHERE work=?",id);
                index.write("DELETE FROM ai_review WHERE work=?",id);
                index.write("UPDATE ai_state SET status='已忽略',generation=?,checkpoint='',summary='' WHERE work=?",epoch,id);
                index.write("DELETE FROM ai_hit WHERE work=? AND manual=0",id);
              }else index.write("UPDATE ai_state SET status='待分析',generation=?,target=?,history=0,tries=0,checkpoint=? WHERE work=? AND provider=?",epoch,model(),action.equals("high")?"{\"high\":true}":"",id,provider);
            }
          });
        }
        case "clear" -> {
          if(SENDING.get())return "云请求正在结算，请稍后清除";
          if(!context.getSharedPreferences(FILE+"_"+(deep?OPEN:DS),0).edit().putBoolean("enabled",false).putBoolean("auto",false).putLong("epoch",epoch).commit())return "未能保存配置";
          editor.putBoolean("enabled",false).putBoolean("auto",false);
          index.db.runInTransaction(()->{
            index.write("UPDATE df_mode SET cloud='',target=''");
            index.write("UPDATE df_inbox SET cloud='',target='' WHERE cloud<>''");
            index.write("DELETE FROM ai_hit WHERE manual=0 AND "+Queue23.CLOUD_FRAME);
            index.write("DELETE FROM df_displaced WHERE "+Queue23.CLOUD_FRAME);
            index.write("DELETE FROM ai_state WHERE provider<>'本机'");
            index.write("UPDATE df_run SET status='云结果已清除',stage='',reason='',lease='',wake=0 WHERE provider<>'本机'");
            index.write("UPDATE ai_trial SET results='{}' WHERE results<>'{}'");
            index.write("DELETE FROM df_issue WHERE provider<>'本机'");
            index.write("UPDATE df_profile SET candidates=0 WHERE candidates>0");
            // Local profiles carry their own terms. Older hybrid profiles also hold
            // reusable image vectors and human feedback, but no separate term source.
            index.write("UPDATE df_profile SET features=json_remove(features,'$.terms') WHERE json_extract(features,'$.pipeline') IS NULL AND json_type(features,'$.terms') IS NOT NULL");
            index.write("DELETE FROM df_scope WHERE source>=0");
            for(var table:List.of("df_audit","df_compare","ai_review","df_reply")){
              index.write("DELETE FROM "+table);
            }
            index.write("UPDATE df_revision SET n=n+1");
          });
        }
        default -> throw new IllegalArgumentException();
      }
      if(!editor.remove("reason").putLong("epoch",epoch).commit())return "未能保存配置";
      if(action.equals("config")&&key.equals("auto")){
        Run240.configure(this,index.value("SELECT device FROM df_mode")>0,on&&enabled());
      }else if(Set.of("secret","switch","clear").contains(action)
          ||action.equals("config")&&(key.equals("enabled")&&!on||key.equals("model")))
        Run240.configure(this,index.value("SELECT device FROM df_mode")>0,false);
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
    return "几何图识别 · "+result.path("summary").asText()+" · "+result.path("bill").asText();
  }
  static final class Halt extends IOException {
    final String code;
    ObjectNode usage;
    Halt(String message){this(message,Queue23.stage(message));}
    Halt(String message,String code){super(message);this.code=code;}
  }
  ObjectNode send(ArrayNode frames,List<String> images,boolean adult,long epoch,long id,long gen)throws IOException{
    return submit(frames,images,adult,epoch,id,gen,this);
  }
  ObjectNode submit(ArrayNode frames,List<String> images,boolean adult,long epoch,long id,long gen,AiLibrary owner)throws IOException{
    if(!SENDING.compareAndSet(false,true))throw new Halt("已暂停");
    try{return exchange(frames,images,adult,epoch,id,gen,owner);}
    finally{SENDING.set(false);}
  }
  static final java.util.concurrent.atomic.AtomicBoolean SENDING=new java.util.concurrent.atomic.AtomicBoolean();
  private ObjectNode exchange(ArrayNode frames,List<String> images,boolean adult,long epoch,long id,long gen,AiLibrary owner)throws IOException{
    String requestId=UUID.randomUUID().toString();
    okhttp3.Call call;
    final long bytes;
    final double[] rates;
    final long stamp;
    String requested=model();
    // Model comparison uses id zero too, but always refers to a real work.
    boolean probe=id==0&&compareWork==0;
    var batch=probe?null:book().new Batch(frames,false);
    boolean observe=!probe&&prefs.getBoolean("observe241",false)&&Observe241.singleItem(frames);
    var schema=observe?asset("frames241.json"):null;
    synchronized(LOCK){
      if(LibraryLock.blocked(context)||!owner.enabled()||!current(context).equals(owner.provider)||owner.prefs.getLong("epoch",0)!=epoch||
          id!=0&&(prefs.getBoolean("paused",false)||index.value("SELECT generation FROM ai_state WHERE work=? AND status='提取中' AND provider=? AND target=?",id,provider,requested)!=gen))
        throw new Halt("已暂停");
      if(id==0&&compareWork>0&&owner.prefs.getBoolean("paused",false))throw new Halt("已暂停");
      if(!probe){
        long work=id==0?compareWork:id;
        if(ReviewScope.stopped(index,work))throw new Halt("已忽略",Observe241.UNCERTAIN);
        if(index.value("SELECT 1 FROM ai_usage WHERE work=? AND pending=1",work)>0)throw new Halt(AiIndex.UNKNOWN);
        if(id==0){
          if(comparisonConsent!=null&&!comparisonConsent.equals(new Quote23(this).comparison(work,comparisonLimit)))
            throw new Halt("配置或素材已改变，请重新报价");
          if(index.value("SELECT 1 FROM ai_state WHERE work=? AND provider<>'本机' AND status IN ('模型拒绝','已结算待复核',?)",work,AiIndex.UNKNOWN)>0)
            throw new Halt("请先处理拒绝或待复核的任务");
        }
      }
      if(!probe && index.value("SELECT 1 FROM ai_hit WHERE work=? AND tag='限制展示' AND manual=1",id==0?compareWork:id)>0)
        throw new Halt("已忽略");
      stamp=System.currentTimeMillis();
      var now=Instant.ofEpochMilli(stamp);
      rates=rates(!peak(now));
      var quote=new Quote23(this).check(id,gen,frames.size(),rates,now);
      double reserve=quote.reserve();
      var body=probe?geometryRequest(requested,frames,images):observe?
          Observe241.request(requested,assetText("frames241.txt"),schema,frames,images):
          batch.requestBody(requested,assetText()+" 优先观察以下类别的可见证据，不改变命中标准："+new Queue23(this).focus(),asset("ai03-schema.json"),frames,images);
      if(index.busy())throw new Halt("已暂停");
      call=api(deep?chat(body,prefs.getBoolean("thinking",false)):body);
      // Measure the serialized wire body once, before recording a reservation.
      var payload=call.request().body();
      bytes=payload==null?0:payload.contentLength();
      if(bytes<0||bytes>8*1024*1024)throw new Halt("请求超过本地体积预算");
      index.db.runInTransaction(()->{
        if(id!=0){
          index.write("UPDATE ai_state SET status='分析中' WHERE work=? AND generation=? AND provider=? AND status='提取中'",id,gen,provider);
          if(index.value("SELECT changes()")==0)throw new IllegalStateException();
        }
        index.write("INSERT INTO ai_usage(request,stamp,input,output,pending,cached,work,provider,model,amount) VALUES(?,?,0,0,1,0,?,?,?,?)",
            requestId,stamp,id==0?compareWork:id,provider,requested,reserve);
        index.write("INSERT INTO df_cost VALUES(?,?,?,?,?,?)",requestId,quote.scope(),quote.bucket(),quote.estimate(),reserve,quote.snapshot());
      });
    }
    String status=AiIndex.UNKNOWN;
    ObjectNode usage=null;
    var receipt=new Reply231(this,id==0?compareWork:id,gen,requestId,frames);
    receipt.mapping(batch,adult,(int)bytes);
    if(observe)receipt.trace.put("protocol",Observe241.REV).remove("terms");
    try{
      var response=receipt.run(call,images,id!=0&&deep&&!adult&&!batch.weak&&shared.getBoolean("duo231",false)
          &&index.value("SELECT 1 FROM ai_state WHERE work=? AND provider='本机'",id)==0);
      var answer=response.body();
      String problem=error(response.code(),answer);
      if(problem.isEmpty()&&!answer.has(deep?"choices":"output"))problem="响应来源或结构冲突";
      var u=answer.path("usage");
      JsonNode parsed=null;
      if(problem.isEmpty()){
        try{parsed=answer(answer);}
        catch(IOException malformed){problem="JSON_INVALID";}
        catch(IllegalArgumentException malformed){problem="CONTENT_STRUCTURE";}
      }
      boolean skip=!probe&&Observe241.reportedSkip(parsed);
      long work=id==0?compareWork:id;
      String actual=answer.path("model").asText(requested);
      if(deep&&actual.equals(FLASH))actual="deepseek-flash (V4.1-Flash-1214，文档版本)";
      final String modelName=actual;
      if(input(u)>=0&&output(u)>=0&&cached(u)>=0&&cached(u)<=input(u)){
        double spent=charge(u,rates[0],rates[1],rates[2]);
        index.db.runInTransaction(()->{
          index.write("UPDATE ai_usage SET input=?,output=?,cached=?,model=?,pending=0,amount=? WHERE request=? AND pending=1",
              input(u),output(u),cached(u),modelName,spent,requestId);
          if(skip)ReviewScope.stop(index,work);
          else if(!ReviewScope.stopped(index,work))receipt.receipt(response);
        });
        usage=json.createObjectNode().put("actual",actual).put("amount",spent).put("input",input(u)).put("output",output(u)).put("cached",cached(u)).put("request",requestId);
      }else if(skip){
        ReviewScope.stop(index,work);
        throw new Halt(AiIndex.UNKNOWN,"NO_USAGE");
      }else if(response.code()>=400&&response.code()<500&&response.code()!=408)
        index.db.runInTransaction(()->index.write("DELETE FROM ai_usage WHERE request=?",requestId));
      else throw new Halt(AiIndex.UNKNOWN);
      if(skip||ReviewScope.stopped(index,work))throw new Halt("已忽略",Observe241.UNCERTAIN);
      if(problem.equals("JSON_INVALID")||problem.equals("CONTENT_STRUCTURE"))throw new Halt("响应格式不符",problem);
      if(!problem.isEmpty())throw new Halt(problem,(usage!=null?"BILLED_HTTP_":"HTTP_")+response.code());
      try{
        var output=probe?gradeGeometry(parsed):observe?
            Observe241.map(Observe241.unpack(parsed,schema,frames.size()),frames,book(),vocab.path("别名"),
                adult&&ReviewScope.allowed(this,id),ReviewScope.enabled(this),Observe241.floors(this)):
            batch.decode(parsed,false);
        if(!probe&&!batch.weak&&output.path("hits").isEmpty()&&output.path("summary").asText().isBlank())
          throw new Halt("信息不足","EMPTY_RESULT");
        output.setAll(usage);
        status=String.format(Locale.ROOT,"%s · %d Token · 估算 %s%.7f",actual,input(u)+output(u),deep?"¥":"$",usage.get("amount").asDouble());
        receipt.finish(output.path("partial").asInt()>0?"部分证据未采纳":"校验完成",output);
        return output.put("bill",status);
      }catch(Halt h){throw h;}
      catch(IllegalArgumentException malformed){throw new Halt("响应格式不符","CONTENT_STRUCTURE");}
    }catch(Halt h){h.usage=usage;status=h.getMessage();receipt.finish(status,null);throw h;}
    catch(IOException interrupted){throw new Halt(AiIndex.UNKNOWN,interrupted instanceof java.io.InterruptedIOException?"TIMEOUT":"NETWORK");}
    finally{prefs.edit().putString("last",status).apply();}
  }
  String assetText()throws IOException{return assetText("ai03-prompt.txt");}
  String assetText(String name)throws IOException{try(var in=context.getAssets().open("dfai/"+name)){return new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}}
}
