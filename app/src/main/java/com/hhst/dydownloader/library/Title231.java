package com.hhst.dydownloader.library;

import android.content.*;
import com.hhst.dydownloader.db.AppDatabase;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** The caption can support a work-level search, never a visual observation or a training vote. */
final class Title231 {
  static final String FRAME="work:title";
  private final Map<String,String> words=new LinkedHashMap<>();
  private final Set<String> known=new HashSet<>();
  private final Pattern word;
  private static final Pattern TOPIC=Pattern.compile("#([\\p{L}\\p{N}_-]{2,32})(?![\\p{L}\\p{N}_-])");
  private static final Pattern DOUBT=Pattern.compile("没|不(是|穿|戴|要|用|喜欢|选|带|想|搭|跳|会|玩)|无(?!框眼镜)|未|别穿|拒绝|告别|去掉|脱掉|脱下|想买|求推荐|还是|缺少|假装|非|吗|[?？]");
  private static final Pattern DOUBT_TOPIC=Pattern.compile("("+DOUBT.pattern()+")(?:有|穿|戴|跳)?\\s*#");
  private static final Pattern SEPARATOR=Pattern.compile("[#,。!;，；\\n]");
  private static final Pattern OTHER=Pattern.compile("[黑白灰]丝[绒带]|青椒肉丝|鱼香肉丝|肉丝(面|饭|炒|汤)|运动会|运动场|运动员");
  private static String norm(String text){return Normalizer.normalize(text,Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);}
  private void add(String name,String id,boolean allowed){
    var key=norm(name);
    if(key.isEmpty())return;
    known.add(key);
    if(allowed)words.merge(key,id,(a,b)->a.equals(b)?a:"");
  }
  Title231(AiRules book,com.fasterxml.jackson.databind.JsonNode aliases,List<String> custom,Map<String,?> settings){
    var ids=new HashSet<>(custom);
    book.rules.fields().forEachRemaining(e->{
      String id=e.getKey(),mode=e.getValue().path("mode").asText();
      if(Set.of("visual","sequence","style").contains(mode))ids.add(id);else ids.remove(id);
      known.add(norm(id));
    });
    ids.removeAll(book.disabled);ids.removeAll(Vision.PRIVATE);ids.removeAll(Vision.ACCOUNT);ids.remove("限制展示");
    for(String id:ids){
      add(id,id,true);
      if(settings.get("show."+id) instanceof String name)add(name,id,true);
    }
    aliases.fields().forEachRemaining(e->add(e.getKey(),e.getValue().asText(),ids.contains(e.getValue().asText())));
    // Extra forms that cannot be derived from the nominal tag alone.
    for(String key:List.of("黑丝","白丝","灰丝"))if(ids.contains(key))add(key+"袜",key,true);
    if(ids.contains("长靴")){add("过膝靴","长靴",true);add("长筒靴","长靴",true);}
    String alternatives=words.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed())
      .map(k->k.chars().allMatch(x->x<128)?"(?<![a-z0-9])"+Pattern.quote(k)+"(?![a-z0-9])":Pattern.quote(k))
      .collect(java.util.stream.Collectors.joining("|"));
    word=Pattern.compile(alternatives.isEmpty()?"(?!)":alternatives);
  }
  static Title231 from(AiLibrary ai)throws java.io.IOException{
    var custom=new ArrayList<String>();
    for(var row:ai.index.rows("SELECT tag FROM df_private"))custom.add((String)row.get("tag"));
    return new Title231(ai.book(),ai.vocab.path("别名"),custom,ai.shared.getAll());
  }
  Set<String> match(String title){
    var tags=new LinkedHashSet<String>();
    // Preserve the scope of “不穿 #某物” up to the next independent topic.
    String text=DOUBT_TOPIC.matcher(norm(title)).replaceAll("$1");
    for(String clause:SEPARATOR.split(text)){
      if(DOUBT.matcher(clause).find())continue;
      var m=word.matcher(OTHER.matcher(clause).replaceAll(" "));
      while(m.find()){
        String id=words.get(m.group());
        if(!id.isEmpty()&&(m.group().length()>1||m.group().equals(clause.strip())))tags.add(id);
      }
    }
    return AiRules.visible(tags);
  }
  List<String> unknown(String text){
    var tags=new LinkedHashSet<String>();var topics=TOPIC.matcher(Normalizer.normalize(text,Normalizer.Form.NFKC));
    while(topics.find()){
      var token=topics.group(1);
      if(!known.contains(norm(token))&&!word.matcher(norm(token)).find()&&!DOUBT.matcher(token).find()&&token.chars().anyMatch(Character::isLetter))tags.add(token);
    }
    return List.copyOf(tags);
  }
  static synchronized String set(Context c,boolean on,boolean history){
    var p=AiLibrary.prefs(c);
    if(LibraryLock.blocked(c))return "媒体库已锁";
    var db=new AiIndex(AppDatabase.getDatabase(c));
    if(!history){
      long max=db.value("SELECT coalesce(max(id),0) FROM resources");
      if(!p.edit().putBoolean("title231",on).putLong("titleCursor",max).commit())return "设置未保存";
      if(!on)db.write("DELETE FROM ai_hit WHERE frame='work:title'");
      return on?"已开启，仅整理新下载的标题":"已关闭并移除标题依据，保留人工与画面结果";
    }
    return scan(c,p,true);
  }
  static synchronized String scan(Context c,SharedPreferences p,boolean history){
    if(!p.getBoolean("title231",false)||LibraryLock.blocked(c))return "请先解锁并开启标题识别";
    var db=new AiIndex(AppDatabase.getDatabase(c));
    Title231 lex=null;
    long cursor=history?0:p.getLong("titleCursor",0);
    int count=0;
    while(true){
      if(LibraryLock.blocked(c)||db.busy())return "已让行 · 已处理 "+count+" 件，下载后可继续";
      var page=db.rows("SELECT id,text FROM library_works w WHERE id>? AND commentMedia=0 AND "+Device231.SAFE+" ORDER BY id LIMIT 96",cursor);
      if(page.isEmpty())break;
      if(lex==null)try{lex=from(new AiLibrary(c));}
      catch(java.io.IOException e){return "词库读取失败，未更新标题";}
      var items=new LinkedHashMap<Long,Set<String>>();
      for(var row:page){
        cursor=(long)row.get("id");
        var tags=lex.match(Objects.toString(row.get("text"),""));
        if(!tags.isEmpty()||history)items.put(cursor,tags);
        if(!tags.isEmpty())count++;
      }
      if(!items.isEmpty())db.db.runInTransaction(()->{
        for(var entry:items.entrySet()){
          long id=entry.getKey();
          if(history)db.write("DELETE FROM ai_hit WHERE work=? AND frame='work:title'",id);
          for(String tag:entry.getValue())
            db.write("INSERT OR IGNORE INTO ai_hit SELECT id,id,0,-1,0,?,'work:title','作者标题提及 · 非画面证据' FROM library_works w WHERE id=? AND "+Device231.SAFE,tag,id);
        }
      });
      if(!history)p.edit().putLong("titleCursor",cursor).apply();
      if(page.size()<96)break;
    }
    return "标题匹配 "+count+" 件 · 本机完成，无云端费用";
  }
}
