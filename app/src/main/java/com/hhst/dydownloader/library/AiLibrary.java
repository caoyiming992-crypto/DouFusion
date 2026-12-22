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
  String batchScope="";
  long compareWork;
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
    return Quote23.amount(input,cached,output,r);
  }
  long day(boolean month){
    var zone=deep?BEIJING:ZoneId.systemDefault();LocalDate d=LocalDate.now(zone);
    return (month?d.withDayOfMonth(1):d).atStartOfDay(zone).toInstant().toEpochMilli();
  }
  Map<String,Object> totals(long since){
    return index.rows("SELECT coalesce(sum(input+output),0) tokens,coalesce(sum(amount),0.0) amount,coalesce(sum(cached),0) cached,coalesce(sum(input-cached),0) missed,coalesce(sum(pending),0) unknown,"
        +"coalesce(sum(CASE WHEN pending=1 THEN amount ELSE 0 END),0.0) held FROM ai_usage WHERE (stamp>=? OR pending=1) AND provider=?",since,provider).get(0);
  }
  double budget(String name){return Double.parseDouble(prefs.getString(name,name.equals("day")?"1":"5"));}
  static boolean enabled(SharedPreferences p){return p.getBoolean("enabled",false)&&p.contains("sealed");}
  boolean enabled(){return enabled(prefs);}
  Map<String,Object> settings(){
    Map<String,Object> m=new HashMap<>();
    for(String name:List.of("enabled","auto","mobile","paused","background","charging","unmetered","wifi","idle","thinking","fromPreview"))
      m.put(name,prefs.getBoolean(name,name.equals("background")||name.equals("charging")||name.equals("unmetered")));
    m.put("title231",shared.getBoolean("title231",false));
    m.put("duo231",shared.getBoolean("duo231",false));
    m.put("device",Encoder231.installed(context));m.put("deviceAuto",shared.getBoolean("deviceAuto",false));
    m.put("deviceCount",index.value("SELECT count(*) FROM df_profile WHERE json_extract(features,'$.encoder')=?",Encoder231.MODEL));
    m.put("personal",shared.getBoolean("personal",true));m.put("learn",shared.getBoolean("learn",false));
    m.put("mature",shared.getBoolean("mature",false));
    m.put("precision",precision());
    m.put("reserve",Quote23.ceiling(6,rates(false)));m.put("demoCost",Quote23.ceiling(1,rates(false)));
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
    m.put("words",json.convertValue(vocab,Map.class));
    m.put("status",index.rows("SELECT status,count(*) n FROM ai_state WHERE provider=? GROUP BY status ORDER BY n DESC",provider));
    m.put("reason",prefs.getString("reason",""));
    new Queue23(this).describe(m);
    m.put("single",budget("single"));m.put("batch",budget("batch"));m.put("fx",prefs.getString("fx","0"));
    m.put("recentCost",index.rows("SELECT u.amount,c.estimate,c.reserve,c.price,u.pending FROM df_cost c JOIN ai_usage u USING(request) WHERE u.provider=? ORDER BY u.stamp DESC LIMIT 3",provider));
    return m;
  }
  String post(MethodCall call,List<Long> ids)throws IOException{
    String action=call.argument("action");
    var value=dispatch(call,ids);
    if(Set.of("edit231","undo231","convert231","manual","undo","applyTag","rule","category","threshold","word","adopt","rollback").contains(action)&&shared.getBoolean("reclass",false))
      new Training23(this).start(false);
    return value;
  }
  private String dispatch(MethodCall call,List<Long> ids)throws IOException{
    String action=call.argument("action");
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
        case "submit231" -> {return new Order231(this).submit(Order231.scope(call),ids,Objects.toString(call.argument("stamp"),""));}
        case "edit231" -> {return new Catalog231(this).save(call,ids);}
        case "undo231" -> {return new Catalog231(this).undo(Long.parseLong(key));}
        case "cover231" -> {
          if(ids.isEmpty())index.write("DELETE FROM df_cover WHERE tag=?",key);
          else index.write("INSERT OR REPLACE INTO df_cover SELECT tag,work FROM ai_hit h WHERE h.tag=? AND work=? AND "+AiIndex.ACTIVE,key,ids.get(0));
          return "已更新封面";
        }
        case "convert231" -> {
          if(!shared.getBoolean("learn",false))return "请先开启从标注学习";
          var held=index.rows("SELECT work FROM df_training WHERE verify=1").stream().map(r->(long)r.get("work")).filter(id->ids.isEmpty()||ids.contains(id)).toList();
          new Training23(this).enroll(held,false);
          return "已转为学习示例 "+held.size()+" 件，原标注保留";
        }
        case "duo231" -> {
          if(!shared.edit().putBoolean("duo231",on).commit())return "配置未保存";
          return "已更新";
        }
        case "deviceAuto","devicePause" -> {
          var edit=shared.edit().putBoolean(action,on);
          if(action.equals("deviceAuto")&&on&&!shared.getBoolean("deviceAuto",false)){
            edit.putLong("deviceSince",System.currentTimeMillis());
            prefs.edit().putBoolean("auto",false).commit();
          }
          if(!edit.commit())return "保存失败";
          Device231.seed(context,shared);
          return "已更新";
        }
        case "deviceCancel" -> {
          index.write("UPDATE ai_state SET generation=?,status='已取消' WHERE provider='本机' AND status IN('待分析','提取中')"+(ids.isEmpty()?"":" AND work="+ids.get(0)),epoch);
          return "已取消本机任务";
        }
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
          if(!action.equals("learn"))e.putLong("dictionary",epoch);
          if(!e.commit())return "未能保存配置";
          if(action.equals("learn"))return "已更新";
        }
        case "privateWord" -> {
          String tag=AiRules.canonical(key,vocab.path("别名"));
          if(tag.isBlank()||tag.length()>32||book().rules.has(tag)||vocab.path("别名").has(tag)||PRIVATE.contains(tag)||ACCOUNT.contains(tag))return "请用新的私人词名";
          index.db.runInTransaction(()->index.write("INSERT OR IGNORE INTO df_private VALUES(?,1)",tag));
          return "已创建，仅在本机学习";
        }
        case "applyTag" -> {
          if(on&&!(boolean)new Local23(this).validation(key).get("pass"))return "尚未通过独立验证";
          shared.edit().putBoolean("apply."+key,on).commit();
          if(!on)new Local23(this).revoke(key);
          return "已更新";
        }
        case "enroll" -> {new Training23(this).enroll(ids,on);return "已加入";}
        case "advance" -> {index.write("UPDATE df_training SET done=? WHERE work=?",on?1:0,ids.get(0));return "已更新";}
        case "reclass","rescan","continueLocal" -> {
          if(on&&!shared.getBoolean("personal",true))return "请先开启本地预测";
          var t=new Training23(this);
          if(action.equals("reclass"))shared.edit().putBoolean("reclass",on).commit();
          if(!on||action.equals("continueLocal"))t.control(on);else t.start(true);
          return "已更新";
        }
        case "undoBatch" -> {new Training23(this).control(false);new Local23(this).undoBatch();return "已撤销最近一批";}
        case "personal" -> {if(!on)shared.edit().putBoolean("reclass",false).commit();if(!on)index.db.runInTransaction(()->new Local23(this).clearOutputs());shared.edit().putBoolean("personal",on).commit();return "已更新";}
        case "threshold" -> {shared.edit().remove("apply."+key).putInt("threshold."+key,Math.max(10,Math.min(90,Integer.parseInt(value)))).commit();new Local23(this).revoke(key);return "已更新";}
        case "forget","adopt","rollback" -> {if(action.equals("forget")){shared.edit().putBoolean("reclass",false).commit();index.write("DELETE FROM df_training");}return new AiReview(this).preference(action,key);}
        case "undo" -> {return new AiReview(this).undo(ids.get(0));}
        case "manual" -> {
          var tag=AiRules.canonical(key,vocab.path("别名"));
          if(book().rules.path(tag).path("mode").asText().equals("behavior"))return "观看行为只在本地偏好中统计";
          if(ACCOUNT.contains(tag)&&value.equals("1"))return "账号标签请在博主分类中设置";
          if(book().rules.path(tag).path("mode").asText().equals("adult")&&!value.equals("0")&&(ids.size()!=1||!new Catalog231(this).allowed(ids.get(0))))return "需要先逐项核实复核范围";
          if(tag.equals("限制展示")&&value.equals("1")&&!PreviewJob.prefs(context).getBoolean("libraryLock",false))return "请先开启媒体库锁以保护私人分级";
          boolean teach=Boolean.TRUE.equals(call.argument("teach"));
          teach=teach&&shared.getBoolean("learn",false)&&!tag.equals("限制展示");
          boolean validate=Boolean.TRUE.equals(call.argument("verify"));
          new AiReview(this).correct(ids,tag,Integer.parseInt(value),teach,validate);
          if(validate&&teach)return "已记录判断 · 仅首个独立预测计入验证";
          return teach?"已记入示例，可撤销":"已更新人工标记 · 仅本条";
        }
        case "secret" -> {
          try{AiKey.access(prefs,deep,value);editor.remove("connection");}catch(IllegalStateException e){return "密钥保存失败，请检查格式和设备密钥库";}
          if(value.isEmpty())editor.putBoolean("enabled",false).putBoolean("auto",false);
        }
        case "config" -> {
          switch(key){
            case "auto","enabled","mobile","charging","unmetered","paused","background","thinking","idle","wifi","fromPreview" -> {
              if(on&&(key.equals("enabled")||key.equals("auto"))&&!prefs.contains("sealed"))return "请先保存密钥";
              if(key.equals("auto")&&on){editor.putBoolean("enabled",true);shared.edit().putBoolean("deviceAuto",false).commit();}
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
        case "history" -> {return "请在历史分析重新报价";}
        case "cancel" -> index.db.runInTransaction(()->index.write("UPDATE ai_state SET status=CASE WHEN status='分析中' OR EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=ai_state.work AND u.pending=1) THEN ? ELSE '已取消' END,generation=? WHERE provider=? AND status IN ('待分析','分析中','限流','提取中','旧队列待报价',?)",AiIndex.UNKNOWN,epoch,provider,LIMIT));
        case "retry" -> {
          String selection=ids.isEmpty()?" AND status NOT IN ('部分完成','输出截断','响应格式不符','信息不足')":" AND work IN ("+AiIndex.marks(ids.size())+")";
          var args=new ArrayList<Object>(List.of(provider,model(),AiIndex.UNKNOWN));
          args.addAll(ids);
          index.db.runInTransaction(()->index.write("UPDATE ai_state SET status='待分析',tries=0 WHERE provider=? AND target=? AND status NOT IN ('完成','分析中','提取中','已忽略','待分析',?,'模型拒绝','手动设置','已取消','旧队列待报价','输出截断','响应格式不符','信息不足') AND NOT EXISTS(SELECT 1 FROM df_issue i WHERE i.work=ai_state.work AND i.task=ai_state.generation AND i.code LIKE 'BILLED_%') AND (history=0 OR EXISTS(SELECT 1 FROM df_order o WHERE o.work=ai_state.work AND o.generation=ai_state.generation)) AND NOT EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=ai_state.work AND u.pending=1)"+selection,args.toArray()));
        }
        case "adult","ignore","redo","high" -> {
          if(ids.isEmpty())throw new IllegalArgumentException();
          if(action.equals("adult")&&on&&(!shared.getBoolean("mature",false)||ids.size()!=1||!Set.of("official","personal").contains(key)))return "先开启受限风格复核，并逐件核实可靠上下文";
          if(action.equals("high")||action.equals("redo"))for(long id:ids)
            if(index.value("SELECT 1 FROM ai_usage WHERE work=? AND pending=1 UNION ALL SELECT 1 FROM ai_state WHERE work=? AND status IN ('模型拒绝','分析中','已取消','旧队列待报价',?) UNION ALL SELECT 1 FROM ai_hit WHERE work=? AND manual=1 AND tag='限制展示'",id,id,AiIndex.UNKNOWN,id)>0)return "已取消请到历史分析重新选择，待核账、私密或拒绝的作品不能重发";
          if((action.equals("high")||action.equals("redo"))&&!enabled())return "请先开启 AI";
          index.db.runInTransaction(()->{
            for(long id:ids){
              index.write(AiIndex.INSERT+"id=?",epoch,0,provider,model(),id);
              index.write("DELETE FROM df_order WHERE work=?",id);
              if(action.equals("ignore"))index.write("DELETE FROM df_profile WHERE work=?",id);
              if(action.equals("adult")){
                index.write("UPDATE ai_state SET adult=?,generation=?,checkpoint='',status='手动设置' WHERE work=?",on?(key.equals("official")?2:3):0,epoch,id);
                if(!on)index.write("DELETE FROM ai_hit WHERE work=? AND frame='work:personal'",id);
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
          index.db.runInTransaction(()->{index.write("DELETE FROM ai_hit WHERE manual=0");index.write("DELETE FROM ai_state");index.write("DELETE FROM ai_review");index.write("DELETE FROM df_reply");});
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
    return "几何图识别 · "+result.path("summary").asText()+" · "+result.path("bill").asText();
  }
  static final class Halt extends IOException {
    final String code;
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
    long stamp=System.currentTimeMillis();
    double[] rates=rates(!peak(Instant.ofEpochMilli(stamp)));
    String requested=model();
    // Model comparison uses id zero too, but always refers to a real work.
    boolean probe=id==0&&compareWork==0;
    var batch=probe?null:book().new Batch(frames,adult);
    synchronized(LOCK){
      if(LibraryLock.blocked(context)||!owner.enabled()||!current(context).equals(owner.provider)||owner.prefs.getLong("epoch",0)!=epoch||
          id!=0&&(prefs.getBoolean("paused",false)||index.value("SELECT generation FROM ai_state WHERE work=? AND status='提取中' AND provider=? AND target=?",id,provider,requested)!=gen))
        throw new Halt("已暂停");
      if(id==0&&compareWork>0&&owner.prefs.getBoolean("paused",false))throw new Halt("已暂停");
      if(rates[0]<=0||rates[2]<=0)throw new Halt("请设置模型价格");
      var quote=new Quote23(this).check(id,gen,frames.size(),rates);
      double reserve=quote.reserve();
      for(String period:List.of("day","month"))
        if(((Number)totals(day(period.equals("month"))).get("amount")).doubleValue()+reserve>budget(period))throw new Halt(LIMIT);
      var body=probe?geometryRequest(requested,frames,images):batch.requestBody(requested,assetText()+" 优先观察以下类别的可见证据，不改变命中标准："+new Queue23(this).focus(),asset("ai03-schema.json"),frames,images);
      if(json.writeValueAsBytes(body).length>8*1024*1024)throw new Halt("请求超过本地体积预算");
      if(index.busy())throw new Halt("已暂停");
      call=api(deep?chat(body,prefs.getBoolean("thinking",false)):body);
      index.db.runInTransaction(()->{
        if(id!=0){
          index.write("UPDATE ai_state SET status='分析中' WHERE work=? AND generation=?",id,gen);
          if(index.value("SELECT changes()")==0)throw new IllegalStateException();
        }
        index.write("INSERT INTO ai_usage(request,stamp,input,output,pending,cached,work,provider,model,amount) VALUES(?,?,0,0,1,0,?,?,?,?)",
            requestId,stamp,id==0?compareWork:id,provider,requested,reserve);
        index.write("INSERT INTO df_cost VALUES(?,?,?,?,?,?)",requestId,quote.scope(),quote.bucket(),quote.estimate(),reserve,quote.snapshot());
      });
    }
    String status=AiIndex.UNKNOWN;
    var receipt=new Reply231(this,id,gen,requestId,frames);
    try{
      var response=receipt.run(call,images,id!=0&&deep&&!adult&&!batch.weak&&shared.getBoolean("duo231",false));
      var answer=response.body();
      String problem=error(response.code(),answer);
      var u=answer.path("usage");
      double amount=0;
      String actual=answer.path("model").asText(requested);
      if(deep&&actual.equals(FLASH))actual="deepseek-flash (V4.1-Flash-1214，文档版本)";
      final String modelName=actual;
      if(input(u)>=0&&output(u)>=0&&cached(u)>=0&&cached(u)<=input(u)){
        double spent=charge(u,rates[0],rates[1],rates[2]);
        index.db.runInTransaction(()->{
          index.write("UPDATE ai_usage SET input=?,output=?,cached=?,model=?,pending=0,amount=? WHERE request=? AND pending=1",
              input(u),output(u),cached(u),modelName,spent,requestId);
          receipt.receipt(response);
        });
        amount=spent;
      }else if(response.code()>=400&&response.code()<500&&response.code()!=408)
        index.db.runInTransaction(()->index.write("DELETE FROM ai_usage WHERE request=?",requestId));
      else throw new Halt(AiIndex.UNKNOWN);
      if(!problem.isEmpty())throw new Halt(problem,(input(u)>=0?"BILLED_HTTP_":"HTTP_")+response.code());
      try{
        var data=answer(answer);
        var output=probe?gradeGeometry(data):batch.decode(data,false);
        if(!probe&&!batch.weak&&output.path("hits").isEmpty()&&output.path("summary").asText().isBlank())
          throw new Halt("信息不足","EMPTY_RESULT");
        output.put("actual",actual).put("amount",amount).put("input",input(u)).put("output",output(u)).put("cached",cached(u)).put("request",requestId);
        status=String.format(Locale.ROOT,"%s · %d Token · 估算 %s%.7f",actual,input(u)+output(u),deep?"¥":"$",amount);
        receipt.finish(output.path("partial").asInt()>0?"部分证据未采纳":"校验完成",output);
        return output.put("bill",status);
      }catch(Halt h){throw h;}
      catch(IOException|IllegalArgumentException malformed){throw new Halt("响应格式不符",malformed instanceof IOException?"JSON_INVALID":"CONTENT_STRUCTURE");}
    }catch(Halt h){status=h.getMessage();receipt.finish(status,null);throw h;}
    catch(IOException interrupted){throw new Halt(AiIndex.UNKNOWN,interrupted instanceof java.io.InterruptedIOException?"TIMEOUT":"NETWORK");}
    finally{prefs.edit().putString("last",status).apply();}
  }
  String assetText()throws IOException{try(var in=context.getAssets().open("dfai/ai03-prompt.txt")){return new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}}
}
