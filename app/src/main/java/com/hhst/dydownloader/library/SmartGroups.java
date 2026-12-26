package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import io.flutter.plugin.common.MethodCall;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Saved predicates only. The media, memberships and frame evidence stay in Room. */
final class SmartGroups {
  static final String KEY="smartRules";
  final AiLibrary ai;
  final AiIndex index;
  final JsonNode aliases;
  final List<Map<String,Object>> rules;
  // One lazy snapshot per foreground media revision. No open file handles.
  static final class Availability { List<Long> missing; }
  private final Availability availability;
  @SuppressWarnings("unchecked")
  private Map<String,Map<String,Object>> people()throws IOException{
    return json.readValue(ai.shared.getString("creatorGroups","{}"),Map.class);
  }
  Object people(MethodCall call)throws IOException{
    var assignments=people();
    String key=Objects.toString(call.argument("key"),"");
    if(call.hasArgument("data")){
      if(key.isBlank())throw new IllegalArgumentException();
      var data=map(call.argument("data"));
      if(data.isEmpty())assignments.remove(key);else assignments.put(key,data);
      return ai.shared.edit().putString("creatorGroups",json.writeValueAsString(assignments)).commit();
    }
    var ref=ai.asset("vocabulary.json");
    var counts=new TreeMap<String,Integer>();
    if(key.isEmpty()&&!assignments.isEmpty()){
      for(var r:index.rows("SELECT DISTINCT accountKey FROM library_works WHERE accountKey<>''")){
        var info=assignments.get(r.get("accountKey"));
        if(info==null)continue;
        var set=creatorTags(info);
        if(info.get("main") instanceof String main&&!main.isBlank())set.add(main);
        for(var k:set)counts.merge(k,1,Integer::sum);
      }
    }
    return Map.of("names",json.convertValue(ref.path("主分组"),List.class),"tags",json.convertValue(ref.path("标签"),List.class),
      "counts",counts,"current",assignments.getOrDefault(key,Map.of()));
  }
  private Set<String> creatorTags(Map<String,Object> info){
    var set=new HashSet<String>();
    if(info.get("tags") instanceof List<?> tags)
      for(Object tag:tags)if(tag instanceof String label&&!label.isBlank())set.add(aliases.path(label).asText(label));
    return set;
  }
  String members(String group)throws IOException{
    var keys=new StringBuilder("\n");
    people().forEach((key,v)->{
      if(group.equals(v.get("main"))||creatorTags(v).contains(group))keys.append(key).append('\n');
    });
    return keys.toString();
  }

  SmartGroups(AiLibrary ai)throws IOException {
    this(ai,new Availability());
  }
  @SuppressWarnings("unchecked")
  SmartGroups(AiLibrary ai,Availability availability)throws IOException{
    this.availability=availability;
    this.ai=ai;
    index=ai.index;
    aliases=ai.vocab.path("别名");
    rules=json.readValue(ai.shared.getString(KEY,"[]"),List.class);
  }

  // A work is complete only if each of its local components can be read.
  // Probe only for an explicit availability predicate. Never inspect files on the Hook thread.
  private List<Long> missing(){
    if(availability.missing!=null)return availability.missing;
    var lost=new LinkedHashSet<Long>();
    long after=0;
    for(;;){
      var batch=index.db.libraryDao().originalPage(after);
      if(batch.isEmpty())break;
      for(var row:batch){
        after=row.id;
        long work=row.parentId>0?row.parentId:row.id;
        if(!lost.contains(work)&&LibraryCopies.copy(ai.context,row)==null
            &&!StorageReferenceUtils.exists(ai.context,row.downloadPath))lost.add(work);
      }
    }
    return availability.missing=List.copyOf(lost);
  }

  static Map<String,Object> map(Object raw){
    var result=new HashMap<String,Object>();
    if(raw instanceof Map<?,?> entries)entries.forEach((k,v)->result.put((String)k,v));
    return result;
  }
  MethodCall prepare(Object raw){
    var m=map(raw);
    String query=Objects.toString(m.get("q"),"").strip().toLowerCase(Locale.ROOT);
    if(!query.isEmpty()){
      var display=new ArrayList<String>();
      ai.shared.getAll().forEach((k,v)->{
        if(k.startsWith("show.")&&v instanceof String label&&label.toLowerCase(Locale.ROOT).contains(query))display.add(k.substring(5));
      });
      m.put("_display",display);
    }
    if(m.get("available") instanceof Boolean)m.put("_missing",missing());
    if(m.get("rule")!=null)m.put("rule",prepare(m.get("rule")).arguments);
    return new MethodCall("works",m);
  }

  static final String SOURCE=AiIndex.ROOT.substring(0,AiIndex.ROOT.lastIndexOf("SELECT w.*"));
  static String scoped(MethodCall call,JsonNode aliases,List<Object> args){
    return SOURCE+", scope AS (SELECT w.* FROM resolved w WHERE "+AiIndex.where(call,aliases,args)+") ";
  }
  private static final String PARENTS=AiRules.PARENT.entrySet().stream()
      .map(e->"('"+e.getKey()+"','"+e.getValue()+"')").collect(java.util.stream.Collectors.joining(","));
  static final String TAGS="""
      , parents(child,parent) AS (VALUES """+PARENTS+"""
      ), labels AS (
        SELECT tag,work FROM eligible
        UNION ALL
        SELECT parent,work FROM eligible JOIN parents ON tag=child
        WHERE NOT EXISTS(SELECT 1 FROM ai_hit b WHERE b.work=eligible.work AND b.tag=parent AND b.manual=-1)
      ), grouped AS (
        SELECT h.tag,h.work,w.savedAt,
          row_number() OVER (PARTITION BY h.tag ORDER BY coalesce(c.work=h.work,0) DESC,w.savedAt DESC,w.id DESC) n
        FROM labels h JOIN scope w ON w.id=h.work LEFT JOIN df_cover c ON h.tag=c.tag
        GROUP BY h.tag,h.work)
      SELECT tag,count(*) AS count,max(CASE WHEN n=1 THEN work END) AS cover,
        max(CASE WHEN n=2 THEN work END) AS alternate,max(CASE WHEN n=3 THEN work END) AS nextCover,
        max(savedAt) AS latest
      FROM grouped GROUP BY tag ORDER BY count DESC, latest DESC,tag
      """;
  List<Map<String,Object>> available(String sql,List<Object> params,Map<String,Object> rule){
    boolean same=Boolean.TRUE.equals(rule.get("same"));
    var args=new ArrayList<>(params);
    var filter=new StringBuilder(", eligible AS (SELECT h.work,h.tag FROM ai_hit h WHERE ").append(AiIndex.ACTIVE);
    if(same){
      filter.append(" AND h.manual=0 AND ").append(AiIndex.ANCHORED);
      for(var k:AiIndex.terms(rule.get("all"),aliases)){
        String condition=AiIndex.condition(List.of(k),args);
        String check=AiIndex.ACTIVE+" AND h.manual=0 AND "+AiIndex.ANCHORED+" AND ("+condition+")";
        filter.append(" AND EXISTS(SELECT 1 FROM ai_hit a WHERE a.work=h.work AND a.item=h.item AND a.atMs=h.atMs AND (")
            .append(AiIndex.POINT.replace("h.","a.")).append(")=(").append(AiIndex.POINT).append(") AND ")
            .append(check.replace("h.","a.")).append(")");
      }
    }
    return index.rows(sql+filter+")"+TAGS,args.toArray());
  }
  Map<String,Object> shelf() {
    var rows=available("WITH scope AS (SELECT id,savedAt FROM library_works)",List.of(),Map.of());
    for(var row:rows){
      var tag=(String)row.get("tag");
      row.put("name",ai.shared.getString("show."+tag,tag));
      row.put("last",ai.shared.getLong("used."+tag,0));
    }
    return Map.of("tags",rows,"display",rows.stream().collect(java.util.stream.Collectors.toMap(r->r.get("tag"),r->r.get("name"))),
        "aliases",ReviewScope.present(aliases,ReviewScope.hidden(ai)));
  }

  // Leave room for the current filter and up to three 48-tag clauses per rule.
  static final int BATCH=4;
  static String stats(String prefix,List<MethodCall> rules,JsonNode aliases,List<Object> params){
    var sql=new StringJoiner(" UNION ALL ",prefix,"");
    for(var rule:rules){
      var where=AiIndex.where(rule,aliases,params);
      sql.add("SELECT count(*) AS count,CAST(substr(max(printf('%020d:%020d',savedAt,id)),22) AS INTEGER) AS cover FROM scope w WHERE "+where);
    }
    return sql.toString();
  }
  @SuppressWarnings("unchecked")
  Map<String,Object> shortcuts()throws IOException{
    return json.readValue(ai.shared.getString("shortcuts","{}"),Map.class);
  }
  @SuppressWarnings("unchecked")
  List<Map<String,Object>> tiles(Map<String,Object> config,String prefix,List<Object> args)throws IOException{
    var shown=new ArrayList<Map<String,Object>>();
    if(!Boolean.TRUE.equals(config.get("manual")))return shown;
    var options=(List<Map<String,Object>>)config.getOrDefault("tiles",List.of());
    int limit=((Number)config.getOrDefault("limit",8)).intValue();
    var known=new HashSet<String>();
    for(var tag:index.rows("SELECT tag FROM df_private UNION SELECT DISTINCT tag FROM ai_hit"))known.add((String)tag.get("tag"));
    var counts=new ArrayList<Map<String,Object>>();
    for(boolean pinned:List.of(true,false))for(var option:options){
      if(shown.size()>=limit||Boolean.TRUE.equals(option.get("hide"))||Boolean.TRUE.equals(option.get("pin"))!=pinned)continue;
      String id=(String)option.get("ref");
      var card=new HashMap<String,Object>(option);
      var rule=new HashMap<String,Object>();
      if(id.startsWith("g:")){
        var original=rules.stream().filter(x->id.substring(2).equals(x.get("id"))).findFirst();
        if(original.isEmpty())card.put("broken",true);
        else {rule.putAll(original.get());card.put("name",rule.get("name"));}
      }else if(id.startsWith("t:")){
        var tag=AiRules.canonical(id.substring(2),aliases);
        if(!known.contains(tag)&&!ai.book().rules.has(tag))card.put("broken",true);
        rule.put("all",List.of(tag));card.put("name",ai.shared.getString("show."+tag,tag));
      }else if(id.startsWith("s:"))rule.put("state",id.substring(2));
      else if(id.equals("fav"))rule.put("favorite",true);
      card.put("rule",rule);shown.add(card);
      if(!card.containsKey("broken")&&!id.equals("taste")&&!Boolean.FALSE.equals(card.get("show")))counts.add(card);
    }
    for(int start=0;start<counts.size();start+=BATCH){
      var part=counts.subList(start,Math.min(start+BATCH,counts.size()));
      var params=new ArrayList<>(args);
      var sql=stats(prefix,part.stream().map(x->prepare(Map.of("rule",x.get("rule"),"kind",x.getOrDefault("kind","")))).toList(),aliases,params);
      var result=index.rows(sql,params.toArray());
      for(int i=0;i<part.size();i++)part.get(i).put("count",result.get(i).get("count"));
    }
    return shown;
  }
  private Set<String> protectedRefs(Set<String> hidden){
    var refs=new HashSet<String>();
    if(!hidden.isEmpty()){
      for(var key:hidden)refs.add("t:"+key);
      for(var rule:rules){
        if(SETS.stream().anyMatch(k->rule.get(k) instanceof List<?> words&&!Collections.disjoint(words,hidden)))
          refs.add("g:"+rule.get("id"));
      }
    }
    return refs;
  }
  @SuppressWarnings("unchecked")
  boolean saveShortcuts(Object raw)throws IOException{
    var config=map(raw);
    var hidden=protectedRefs(ReviewScope.hidden(ai));
    if(!hidden.isEmpty()&&!config.isEmpty()){
      // Preserve invisible shortcuts in their original positions on a regular edit.
      var tiles=new ArrayList<>((List<Map<String,Object>>)config.getOrDefault("tiles",List.of()));
      var prior=(List<Map<String,Object>>)shortcuts().getOrDefault("tiles",List.of());
      for(int i=0;i<prior.size();i++){
        var tile=prior.get(i);
        if(hidden.contains(tile.get("ref")))tiles.add(Math.min(i,tiles.size()),tile);
      }
      config.put("tiles",tiles);
    }
    return ai.shared.edit().putString("shortcuts",json.writeValueAsString(config)).commit();
  }
  Map<String,Object> center(MethodCall call)throws IOException{
    var args=new ArrayList<Object>();
    var prefix=scoped(prepare(call.argument("scope")),aliases,args);
    boolean home=Boolean.TRUE.equals(call.argument("home"));
    var hidden=ReviewScope.hidden(ai);
    var protectedRefs=protectedRefs(hidden);
    var config=shortcuts();
    if(config.get("tiles") instanceof List<?> tiles)
      tiles.removeIf(e->protectedRefs.contains(((Map<?,?>)e).get("ref")));
    boolean pinnedOnly=home&&Boolean.TRUE.equals(config.get("manual"));
    var tags=pinnedOnly?List.of():available(prefix,args,Map.of());
    var items=new ArrayList<Map<String,Object>>();
    for(var rule:rules)if(!protectedRefs.contains("g:"+rule.get("id")))items.add(new HashMap<>(rule));
    int saved=items.size();
    if(!home){
      for(var state:List.of("pending","failed","empty","done","partial","ideas"))items.add(new HashMap<>(Map.of("state",state)));
    }
    if(!home)for(int start=0;start<items.size();start+=BATCH){
      var part=items.subList(start,Math.min(items.size(),start+BATCH));
      var params=new ArrayList<>(args);
      var sql=stats(prefix,part.stream().map(this::prepare).toList(),aliases,params);
      var rows=index.rows(sql,params.toArray());
      for(int i=0;i<part.size();i++)part.get(i).putAll(rows.get(i));
    }
    return Map.of("shortcuts",config,"tiles",home?tiles(config,prefix,args):List.of(),"tags",tags,"rules",items.subList(0,saved),"states",items.subList(saved,items.size()),
        "display",ai.shared.getAll().entrySet().stream().filter(e->e.getKey().startsWith("show.")&&!hidden.contains(e.getKey().substring(5))).collect(java.util.stream.Collectors.toMap(e->e.getKey().substring(5),e->e.getValue())),
        "outfits",home?Map.of():ReviewScope.present(ai.delta.path("categories"),hidden),
        "aliases",ReviewScope.present(aliases,hidden),
        "words",home?Map.of():ReviewScope.present(ai.vocab,hidden),
        "raw",home?List.of():ai.book().rules.findValuesAsText("tag").stream().filter(t->!Vision.ACCOUNT.contains(t)&&!hidden.contains(t)).toList());
  }

  Map<String,Object> preview(MethodCall call){
    var args=new ArrayList<Object>();
    var sql=scoped(prepare(call.arguments),aliases,args);
    var samples=index.rows(sql+"SELECT id,count(*) OVER() AS total FROM scope ORDER BY savedAt DESC,id DESC LIMIT 3",args.toArray());
    var result=new HashMap<String,Object>();
    result.put("count",samples.isEmpty()?0:samples.get(0).get("total"));
    result.put("samples",samples);
    if(Boolean.TRUE.equals(call.argument("facets"))){
      var base=map(call.arguments);
      var rule=map(call.argument("rule"));
      if(!AiIndex.terms(rule.get("any"),aliases).isEmpty()){
        rule.remove("any");
        base.put("rule",rule);
        args.clear();
        sql=scoped(prepare(base),aliases,args);
      }
      result.put("tags",available(sql,args,rule));
    }
    return result;
  }

  static final List<String> SETS=List.of("all","any","no");
  static void normalize(Map<String,Object> rule,JsonNode aliases){
    for(String k:SETS)rule.put(k,AiIndex.terms(rule.get(k),aliases));
    for(String k:List.of("all","any"))
      if(!Collections.disjoint((List<?>)rule.get(k),(List<?>)rule.get("no")))
        throw new IllegalArgumentException("包含与排除条件冲突");
  }
  String edit(MethodCall call)throws IOException{
    String op=call.argument("op");
    var r=map(call.argument("data"));
    String id=Objects.toString(r.get("id"),"");
    int pos=0;
    while(pos<rules.size()&&!id.equals(rules.get(pos).get("id")))pos++;
    if(!id.isEmpty()&&pos==rules.size())return "分组已移除，请刷新";
    if(op.equals("save")){
      String name=Objects.toString(r.get("name"),"").trim();
      if(name.isBlank())return "请填写分组名称";
      for(var item:rules)if(!id.equals(item.get("id"))&&name.equalsIgnoreCase(item.get("name").toString()))return "已有同名分组";
      try{normalize(r,aliases);}catch(IllegalArgumentException e){return "请检查标签数量及包含、排除冲突";}
      if(SETS.stream().allMatch(k->((List<?>)r.get(k)).isEmpty())&&
          List.of("kind","q","author","state","days","since","until","collection","favorite").stream()
              .noneMatch(k->!Set.of("","false","0").contains(Objects.toString(r.get(k),"")))&&!(r.get("available") instanceof Boolean))
        return "请至少选择一个条件";
      r.put("name",name);
      r.remove("count");r.remove("cover");
      if(id.isEmpty()){r.put("id",UUID.randomUUID().toString());rules.add(r);}
      else rules.set(pos,r);
    }else if(pos<rules.size()){
      var item=rules.get(pos);
      switch(op){
        case "pin" -> item.put("pinned",!Boolean.TRUE.equals(item.get("pinned")));
        case "move" -> {rules.remove(pos);rules.add(Math.min(rules.size(),Math.max(0,(int)call.argument("to"))),item);}
        case "delete" -> rules.remove(pos);
        case "use" -> item.put("used",System.currentTimeMillis());
        default -> throw new IllegalArgumentException();
      }
    }
    return ai.shared.edit().putString(KEY,json.writeValueAsString(rules)).commit()?"":"分组保存失败";
  }

  long references(String key){
    return rules.stream().filter(rule->SETS.stream().anyMatch(k->rule.get(k) instanceof List<?> tags&&tags.contains(key))).count();
  }
  long matches(String key){return index.value("SELECT count(DISTINCT work) FROM ai_hit WHERE tag=?",key);}
  String merge(String from,String into,android.content.SharedPreferences.Editor editor)throws IOException{
    if(references(from)>0){
      var remap=json.createObjectNode().put(from,into);
      try{for(var r:rules)normalize(r,remap);}
      catch(IllegalArgumentException e){return "合并将造成条件冲突，请先修改相关分组";}
      editor.putString(KEY,json.writeValueAsString(rules));
    }
    return index.db.runInTransaction(()->{
      if(index.value("""
          SELECT 1 FROM ai_hit a JOIN ai_hit b ON b.work=a.work
          WHERE a.tag=? AND b.tag=? AND a.manual*b.manual=-1 LIMIT 1""",from,into)!=0)
        return "两个词有相反的人工决定，请先解决冲突";
      if(index.value("SELECT 1 FROM df_box WHERE tag=? LIMIT 1",from)!=0)return "该词仍有框选教学，请先处理教学记录";
      if(index.value("""
          SELECT 1 FROM df_formula f JOIN df_rule r USING(id),json_tree(f.spec) j
          WHERE (r.rev=f.rev OR r.live=f.rev OR EXISTS(SELECT 1 FROM df_link l WHERE l.id=f.id AND l.rev=f.rev))
            AND ((j.fullkey LIKE '$.tree%' AND substr(j.atom,3)=?) OR (j.fullkey LIKE '$.tags%' AND j.atom=?)) LIMIT 1""",from,from)!=0)
        return "该词仍被识别规则引用，请先修改规则";
      if(index.value("SELECT 1 FROM df_limited WHERE tag=?",from)!=0)return "受限词不能用于普通别名";
      if(index.value("SELECT 1 FROM ai_feedback a JOIN ai_feedback b USING(work) WHERE a.tag=? AND b.tag=? LIMIT 1",from,into)!=0)
        return "同一作品有两份人工纠正记录，合并会造成撤销冲突";
      index.write("DELETE FROM df_answer WHERE tag=?",from);
      index.write("UPDATE ai_feedback SET tag=? WHERE tag=?",into,from);
      index.write("DELETE FROM df_private WHERE tag=?",from);
      index.write("DELETE FROM df_suspect WHERE tag=?",from);
      index.write("DELETE FROM df_scale WHERE tag=?",from);
      new Local23(ai).revoke(from);
      index.write("UPDATE OR IGNORE ai_hit SET tag=? WHERE tag=?",into,from);
      index.write("DELETE FROM df_audit WHERE tag IN (?,?)",from,into);
      index.write("DELETE FROM ai_hit WHERE tag=?",from);
      return "";
    });
  }
}
