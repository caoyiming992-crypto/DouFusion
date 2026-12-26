package com.hhst.dydownloader.library;

import android.content.*;
import io.flutter.plugin.common.MethodCall;
import java.io.IOException;
import java.time.*;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;
import static com.hhst.dydownloader.library.Taste.*;
import static com.hhst.dydownloader.library.Vision.json;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.util.StorageReferenceUtils;

public final class TasteStore {
  static SharedPreferences prefs(Context c){return c.getSharedPreferences("taste04",0);}
  public static long session(Context c){
    var p=prefs(c);return p.getBoolean("enabled",false)?p.getLong("start",0):0;
  }
  public static void watched(Context c,long id,long start){
    if(start<=0||id<=0)return;
    var app=c.getApplicationContext();
    var db=AppDatabase.getDatabase(app);
    db.getTransactionExecutor().execute(()->{
      synchronized(TasteStore.class){
        if(session(app)==start)new AiIndex(db).write("INSERT INTO ai_watch SELECT id,1,? FROM library_works WHERE id=? ON CONFLICT(work) DO UPDATE SET n=n+1,last=excluded.last",System.currentTimeMillis(),id);
      }
    });
  }
  final AiLibrary ai;
  final SharedPreferences p;
  final AiIndex index;
  final ZoneId zone=ZoneId.systemDefault();
  final LocalDate today=LocalDate.now(zone);
  final List<Work> records=new ArrayList<>();
  final Map<Long,Boolean> playable=new HashMap<>();
  final Set<String> privateWords=new HashSet<>(),localWords=new HashSet<>();
  boolean loaded;
  static final String PAGE="""
          SELECT w.id,w.accountKey,w.authorNickname,w.text,w.kind,r.firstDownloadedAt atTime,
          EXISTS(SELECT 1 FROM library_memberships m WHERE m.collectionId=1 AND m.workId=w.id) fav,
          v.n,v.last FROM library_works w JOIN resources r ON r.id=w.id LEFT JOIN ai_watch v ON v.work=w.id
          WHERE w.id>? ORDER BY w.id LIMIT 256""";
  TasteStore(AiLibrary ai)throws IOException{
    this.ai=ai;index=ai.index;p=prefs(ai.context);
    ai.book().rules.fields().forEachRemaining(e->{
      if(Set.of("adult","manual","account","behavior").contains(e.getValue().path("mode").asText()))privateWords.add(e.getKey());
    });
    privateWords.addAll(Vision.PRIVATE);
    for(var row:index.rows("SELECT tag FROM df_private"))localWords.add((String)row.get("tag"));
  }
  static final int[] SUGGESTED={5,1,10,1,3,3,30,5,3,10,60};
  static final List<String> SETS=List.of("excluded","hidden","less","ignored","picked","off");
  Set<String> set(String k){return p.getStringSet(k,Set.of());}
  int[] settings(String name,int[] defaults){
    int[] out=defaults.clone();
    for(int i=0;i<out.length;i++)out[i]=p.getInt(name+i,out[i]);
    return out;
  }
  static boolean inside(long at,String windows,long start){
    if(at>=start)return true;
    for(String w:windows.split(",")){
      if(w.isEmpty())continue;
      var v=w.split("-");
      if(at>=Long.parseLong(v[0])&&at<Long.parseLong(v[1]))return true;
    }
    return false;
  }
  void change(MethodCall call)throws IOException{
    String op=call.argument("op"),key=Objects.toString(call.argument("key"),"");
    if(op==null)return;
    synchronized(TasteStore.class){
      var edit=p.edit();
      long now=System.currentTimeMillis(),start=session(ai.context);
      if("clear".equals(op)){
        edit.clear().putLong("floor",now);
        index.db.runInTransaction(()->index.write("DELETE FROM ai_watch"));
        loaded=false;records.clear();playable.clear();
      }else if("enable".equals(op)||"import".equals(op)){
        if(start>0&&op.equals("enable"))return;
        if(start==0)start=now;
        if("import".equals(op)){
          // Keep the current session separate. Undo removes only the imported gap.
          if(!p.contains("previousWindows"))
            edit.putString("previousWindows",p.getString("windows","")).putLong("previousFloor",p.getLong("floor",0));
          edit.putString("windows","0-"+start+",").putLong("floor",0);
        }
        edit.putBoolean("enabled",true).putLong("start",start);loaded=false;playable.clear();
      }else if("undoImport".equals(op)&&p.contains("previousWindows")){
        edit.putString("windows",p.getString("previousWindows","")).putLong("floor",p.getLong("previousFloor",0)).remove("previousWindows").remove("previousFloor");
        records.clear();loaded=false;playable.clear();
      }else if("suggested".equals(op)){
        for(int k=0;k<SUGGESTED.length;k++)edit.putInt("t"+k,SUGGESTED[k]);
      }else if("disable".equals(op)&&start>0){
        String closed=start+"-"+now+",";
        edit.putBoolean("enabled",false).putString("windows",p.getString("windows","")+closed);
        if(p.contains("previousWindows"))edit.putString("previousWindows",p.getString("previousWindows","")+closed);
        records.clear();loaded=false;
      }else if(SETS.contains(op)){
        var set=new HashSet<>(set(op));if(!set.remove(key))set.add(key);edit.putStringSet(op,set);
      }else if("sensitive".equals(op))edit.putBoolean(op,!p.getBoolean(op,true));
      else if("reset".equals(op)){
        for(int i=0;i<LIMITS.length;i++)edit.remove("t"+i);
        for(int i=0;i<WEIGHTS.length;i++)edit.remove("w"+i);
        edit.remove("off").remove("sensitive");
      }else if("w".equals(op)||"t".equals(op)){
        var v=settings(op,"w".equals(op)?WEIGHTS:LIMITS);
        int i=Integer.parseInt(key),n=((Number)call.argument("value")).intValue();
        if(n<0||n>9999||n==0&&op.equals("t"))throw new IllegalArgumentException();
        v[i]=n;if(Arrays.stream(v).sum()==0)throw new IllegalArgumentException();
        edit.putInt(op+i,n);
      }
      if(!edit.commit())throw new IOException();
    }
  }
  // No observer or work at download time. Resume history by consent intervals on next foreground visit.
  void load(BooleanSupplier visible)throws IOException{
    if(loaded)return;
    records.clear();long after=0,start=session(ai.context);
    String windows=p.getString("windows","");
    var aliases=ai.vocab.path("别名");
    while(visible.getAsBoolean()){
      if(index.busy())throw new AiLibrary.Halt("正在下载，请稍后刷新偏好");
      var rows=index.rows(PAGE,after);
      if(rows.isEmpty()){loaded=true;break;}
      var batch=new LinkedHashMap<Long,Work>();
      for(var r:rows){
        long id=after=(long)r.get("id"),at=r.get("atTime")==null?0:(long)r.get("atTime");
        if(!inside(at,windows,start))continue;
        var w=new Work();w.id=id;w.at=at;w.age=age(at,zone,today);
        w.kind=Objects.toString(r.get("kind"),"");w.who=Objects.toString(r.get("accountKey"),"");
        w.name=Objects.toString(r.get("authorNickname"),"");w.title=Objects.toString(r.get("text"),"");
        w.favorite=(long)r.get("fav")==1;
        w.watchedKnown=r.get("n")!=null||at>=start&&w.kind.equals("video");
        if(r.get("n")!=null){w.views=((Number)r.get("n")).intValue();w.watchAge=age((long)r.get("last"),zone,today);}
        batch.put(id,w);
      }
      if(batch.isEmpty())continue;
      // A revoked label still excludes the work from recommendations. Don't project the label.
      String sql="SELECT h.work,CASE WHEN h.tag NOT IN (SELECT tag FROM df_limited) THEN h.tag END tag,"
          +"CASE WHEN h.manual=0 AND "+AiIndex.ANCHORED+" THEN h.item||':'||"+AiIndex.POINT+"||':'||h.atMs END anchor"
          +" FROM ai_hit h WHERE h.work IN ("+AiIndex.marks(batch.size())+") AND "+AiIndex.NOT_REJECTED;
      for(var r:index.rows(sql,batch.keySet().toArray())){
        Work w=batch.get(r.get("work"));
        if(r.get("tag")==null){w.privateItem=true;continue;}
        String tag=AiRules.canonical((String)r.get("tag"),aliases);
        if(privateWords.contains(tag)){
          if(tag.equals("限制展示")||ai.book().rules.path(tag).path("mode").asText().equals("adult"))w.privateItem=true;
        }else if((ai.book().rules.has(tag)||localWords.contains(tag))&&!ai.book().disabled.contains(tag)){
          w.tags.add(tag);
          if(r.get("anchor")!=null)w.anchors.computeIfAbsent((String)r.get("anchor"),k->new HashSet<>()).add(tag);
        }
      }
      records.addAll(batch.values());
    }
    records.sort(Comparator.<Work>comparingLong(w->-w.at).thenComparingLong(w->w.id));
  }
  boolean readable(Work w,List<Work> pool,BooleanSupplier visible){
    if(!playable.containsKey(w.id)){
      var dao=index.db.resourceDao();
      var ids=new ArrayList<Long>();
      ids.add(w.id);
      for(var other:pool){
        if(ids.size()==24)break;
        if(other.id!=w.id&&!playable.containsKey(other.id))ids.add(other.id);
      }
      var children=dao.getByParentIds(ids).stream().collect(Collectors.groupingBy(r->r.parentId));
      for(var root:dao.getByIds(ids)){
        if(!visible.getAsBoolean())return false;
        var items=children.getOrDefault(root.id,List.of(root));
        playable.put(root.id,items.stream().allMatch(row->{
          String ref=LibraryCopies.resolve(ai.context,row);
          return ref!=null&&!StorageReferenceUtils.isRemoteReference(ref)&&StorageReferenceUtils.exists(ai.context,ref);
        }));
      }
    }
    return playable.getOrDefault(w.id,false);
  }
  Map<String,Object> page(MethodCall call,BooleanSupplier visible)throws IOException{
    if(!visible.getAsBoolean()||LibraryLock.blocked(ai.context))return Map.of();
    change(call);
    if(session(ai.context)==0)return Map.of("enabled",false,"cleared",p.contains("floor"));
    load(visible);
    if(!loaded||LibraryLock.blocked(ai.context))return Map.of();
    var map=new HashMap<String,Object>();
    int days=((Number)call.argument("days")).intValue();
    int[] wts=settings("w",WEIGHTS),thresholds=settings("t",LIMITS);
    map.put("enabled",true);map.put("weights",wts);map.put("limits",thresholds);map.put("factors",FACTORS);map.put("criteria",CRITERIA);
    for(String k:SETS)map.put(k,List.copyOf(set(k)));
    boolean sensitive=p.getBoolean("sensitive",true);
    map.put("sensitive",sensitive);
    var blocked=set("excluded");var hidden=set("hidden");var pinned=set("picked");
    var all=new LinkedHashMap<String,Author>();var period=new LinkedHashMap<String,Author>();
    var current=new Profile();var last=new Profile();var ninety=new Profile();
    var window=new ArrayList<Work>();var pool=new ArrayList<Work>();
    String author=call.argument("author");
    for(var w:records){
      if(w.age<0||blocked.contains(w.who)||hidden.contains(""+w.id)||w.privateItem&&sensitive)continue;
      if(!w.who.isEmpty())all.computeIfAbsent(w.who,Author::new).add(w);
      if(!w.privateItem){pool.add(w);if(w.age<90)ninety.add(w);}
      if(days==0||w.age<days){
        if(!w.privateItem){current.add(w);window.add(w);}else current.total++;
        if(!w.who.isEmpty())period.computeIfAbsent(w.who,Author::new).add(w);
      }else if(!w.privateItem&&w.age<days*2)last.add(w);
    }
    if(author!=null||call.hasArgument("terms")){
      List<String> terms=call.argument("terms");
      int offset=((Number)call.argument("offset")).intValue();
      return Map.of("items",(author==null?window:records).stream().filter(w->author!=null?
          w.who.equals(author)&&!blocked.contains(w.who)&&!hidden.contains(""+w.id)&&(!sensitive||!w.privateItem):
          w.tags.containsAll(terms)&&(!Boolean.TRUE.equals(call.argument("same"))||w.anchors.values().stream().anyMatch(s->s.containsAll(terms))))
          .skip(offset).limit(40).map(Work::tile).toList());
    }
    var ranks=new ArrayList<Map<String,Object>>();
    var counters=new LinkedHashMap<String,Integer>();
    map.put("imported",p.contains("previousWindows"));map.put("suggested",counters);
    for(var a:all.values()){
      a.finish(SUGGESTED,wts,a.fav,a.playKnown?a.replays:null);
      for(var name:a.groups)counters.merge(name,1,Integer::sum);
      a.groups.clear();a.contribution.clear();
      a.picked=pinned.contains(a.id);a.finish(thresholds,wts,a.fav,a.playKnown?a.replays:null);
      var slice=period.getOrDefault(a.id,new Author(a.id));
      var row=a.row();row.put("period",slice.d);row.put("active",slice.days.size());row.put("end",slice.latest);
      ranks.add(row);
    }
    ranks.sort(Comparator.<Map<String,Object>,Boolean>comparing(r->!(boolean)r.get("picked"))
        .thenComparingInt(r->-(int)r.get("period")).thenComparingInt(r->-(int)r.get("active"))
        .thenComparingLong(r->-(long)r.get("end")).thenComparing(r->r.get("id").toString()));
    var names=new HashMap<String,String>();
    for(var r:records){
      if(sensitive&&r.privateItem)continue;
      if(blocked.contains(r.who)||pinned.contains(r.who))names.putIfAbsent(r.who,r.name);
      if(hidden.contains(""+r.id))names.put(""+r.id,r.title);
    }
    map.put("names",names);
    map.put("rank",ranks);map.put("groups",GROUPS);map.put("n",current.n);map.put("total",current.total);map.put("authors",period.size());
    var profile=new ArrayList<Map<String,Object>>();
    boolean full=days>0&&last.n>0&&inside(today.minusDays(2L*days-1).atStartOfDay(zone).toInstant().toEpochMilli(),p.getString("windows",""),session(ai.context))&&p.getString("windows","").startsWith("0-");
    for(var tag:current.top(1000)){
      var r=new HashMap<String,Object>();
      r.put("tag",tag);r.put("n",current.counts.get(tag));
      r.put("category",ai.book().rules.path(tag).path("category").asText("本机风格"));
      if(full)r.put("delta",100d*(current.counts.get(tag)/(double)current.n-last.counts.getOrDefault(tag,0)/(double)last.n));
      profile.add(r);
    }
    map.put("profile",profile);
    var omit=new HashSet<>(set("ignored"));
    for(var r:new SmartGroups(ai).rules)if(r.get("all") instanceof List<?> tags&&tags.size()>1)
      omit.add(String.join(" · ",tags.stream().map(Object::toString).sorted().toList()));
    var combos=combinations(window,current,Boolean.TRUE.equals(call.argument("same")),omit);
    map.put("combos",combos.stream().map(c->Map.of("tags",c.tags(),"n",c.works().size(),"authors",c.authors().size())).toList());
    boolean recent=pool.size()<5||ninety.n==0||Boolean.TRUE.equals(call.argument("recent"));
    map.put("recent",recent);
    map.put("revisit",recommendations(pool,ninety,all,set("less"),recent,w->visible.getAsBoolean()&&readable(w,pool,visible)).stream().map(r->{
      var tile=r.item().tile();tile.put("why",r.why());return tile;
    }).toList());
    map.put("updated",System.currentTimeMillis());
    return visible.getAsBoolean()&&!LibraryLock.blocked(ai.context)?map:Map.of();
  }
}
