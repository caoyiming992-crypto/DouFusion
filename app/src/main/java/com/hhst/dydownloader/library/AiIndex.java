package com.hhst.dydownloader.library;

import com.hhst.dydownloader.db.*;
import androidx.sqlite.db.SimpleSQLiteQuery;
import java.util.*;
import java.util.regex.Pattern;
import com.fasterxml.jackson.databind.JsonNode;
import io.flutter.plugin.common.MethodCall;
import static com.hhst.dydownloader.library.Vision.json;

final class AiIndex {
  final AppDatabase db;
  AiIndex(AppDatabase db){this.db=db;}
  void write(String sql,Object... values){
    db.getOpenHelper().getWritableDatabase().execSQL(sql,values);
  }
  List<Map<String,Object>> rows(String sql,Object... args){
    var all=new ArrayList<Map<String,Object>>();
    try(var c=db.query(sql,args)){
      var names=c.getColumnNames();
      while(c.moveToNext()){
        var row=new HashMap<String,Object>();
        for(int i=0;i<names.length;i++)row.put(names[i],switch(c.getType(i)){
          case android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i);
          case android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i);
          default -> c.getString(i);
        });
        all.add(row);
      }
    }
    return all;
  }
  long value(String query,Object...args){
    try(var c=db.query(query,args)){return c.moveToFirst()?c.getLong(0):0;}
  }
  static String marks(int n){return String.join(",", Collections.nCopies(n,"?"));}
  static final String ANCHORED="h.item>0 AND h.frame NOT IN ('','*') AND h.frame NOT LIKE 'seq:%' AND h.frame NOT LIKE 'work:%' AND h.tag NOT IN ('反差','变装','妆前妆后')";
  static final String ACTIVE="h.manual>=0 AND NOT EXISTS(SELECT 1 FROM ai_hit x WHERE x.work=h.work AND x.tag=h.tag AND x.manual=-1)";
  static final String PENDING="待分析";
  static final String UNKNOWN="请求结果未知，请核账后手动重试";
  static final String INSERT="INSERT OR IGNORE INTO ai_state(work,generation,history,tries,adult,provider,target,status,summary,version,checkpoint) "
      +"SELECT id,?, ?,0,0,?,?,'待分析','','','' FROM library_works w WHERE ";
  static final String RECENT="w.id IN(SELECT r.id FROM resources r WHERE r.createTime>=? AND NOT EXISTS (SELECT 1 FROM ai_state s WHERE s.work=r.id))";
  void seed(boolean history,long since,String provider,String model){
    db.runInTransaction(()->write(INSERT+(history?"1":RECENT),
        history?new Object[]{System.nanoTime(),1,provider,model}:new Object[]{System.nanoTime(),0,provider,model,since}));
  }
  static final String BUSY="SELECT EXISTS(SELECT 1 FROM download_tasks WHERE status IN ('QUEUED','DOWNLOADING'))";
  boolean busy(){return value(BUSY)!=0;}
  void manual(List<Long> ids,String tag,int value){
    if(tag.isBlank()||tag.length()>40||ids.isEmpty()||Math.abs(value)>1)throw new IllegalArgumentException();
    db.runInTransaction(()->{
      for(long id:ids){
        write("DELETE FROM ai_hit WHERE work=? AND tag=? AND manual<>0",id,tag);
        if(value!=0)write("INSERT INTO ai_hit(work,item,slot,atMs,manual,tag,frame,basis) SELECT id,id,0,-1,?,?,'*','手动修正' FROM library_works WHERE id=?",value,tag,id);
      }
    });
  }
  List<Map<String,Object>> evidence(long id){
    return rows("SELECT h.* FROM ai_hit h WHERE work=? AND ("+ACTIVE+" OR manual<0) ORDER BY slot,atMs,tag",id);
  }
  static List<String> terms(Object raw,JsonNode aliases){
    Set<String> items=new LinkedHashSet<>();
    if(raw instanceof List<?> list)for(Object item:list){
      String text=item.toString().trim();
      if(!text.isEmpty())items.add(AiRules.canonical(text,aliases));
    }
    if(items.size()>48)throw new IllegalArgumentException();
    return List.copyOf(items);
  }
  // Keep paging, creator, membership, dates and sorting in the original query.
  static final int START=LibraryDao.WORKS.indexOf("WHERE CASE :kind");
  static final String ROOT=LibraryDao.WORKS.substring(0,START);
  private static final String ORDER=LibraryDao.WORKS.substring(LibraryDao.WORKS.indexOf("ORDER BY CASE"))
      .replace(":orderBy","?").replace(":limit","?").replace(":offset","?");
  private static final Pattern PARAM=Pattern.compile(":(\\w+)");
  static SimpleSQLiteQuery filter(MethodCall call,int offset,JsonNode aliases){
    var args=new ArrayList<Object>();
    var where=where(call,aliases,args);
    args.add(Objects.toString(call.argument("sort"),""));args.add(40);args.add(offset);
    return new SimpleSQLiteQuery(ROOT+"WHERE "+where+" "+ORDER,args.toArray());
  }
  static long since(int days,java.time.LocalDate today,java.time.ZoneId zone){
    return today.minusDays(days-1L).atStartOfDay(zone).toInstant().toEpochMilli();
  }
  static String where(MethodCall call,JsonNode aliases,List<Object> args){
    var all=terms(call.argument("all"),aliases);
    var any=terms(call.argument("any"),aliases);
    var no=terms(call.argument("no"),aliases);
    boolean same=Boolean.TRUE.equals(call.argument("same"));
    var sql=new StringBuilder();
    String q=Objects.toString(call.argument("q"),"").trim();
    String alias=AiRules.canonical(q,aliases);
    long lower=call.argument("since") instanceof Number n?n.longValue():0;
    if(call.argument("days") instanceof Number days && days.intValue()>0){
      var zone=java.time.ZoneId.systemDefault();
      lower=Math.max(lower,since(days.intValue(),java.time.LocalDate.now(zone),zone));
    }
    var params=Map.<String,Object>of("kind",Objects.toString(call.argument("kind"),""),"author",Objects.toString(call.argument("author"),""),
        "collection",Objects.requireNonNullElse(call.argument("collection"),0),"since",lower,"search",q);
    String more="";
    if(!q.isEmpty()) more=" OR EXISTS(SELECT 1 FROM resources r WHERE r.id=w.id AND instr(lower(r.authorPublicId),lower(?))>0)"
        +" OR EXISTS(SELECT 1 FROM ai_state s WHERE s.work=w.id AND instr(lower(s.summary),lower(?))>0)"
        +" OR EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND "+ACTIVE+" AND instr(lower(h.tag),lower(?))>0)";
    var template=LibraryDao.WORKS.substring(START+6).replace("OR instr(lower(coalesce(w.authorSecUserId,'')),lower(:search)) > 0",more);
    var ix=template.indexOf("ORDER BY CASE");
    var match=PARAM.matcher(template.substring(0,ix));
    int p=0;
    while(match.find()){
      if(!params.containsKey(match.group(1)))continue;
      sql.append(template,p,match.start()).append('?');args.add(params.get(match.group(1)));p=match.end();
    }
    sql.append(template,p,ix);
    if(!q.isEmpty())args.addAll(List.of(q,q,alias));
    if(call.argument("until") instanceof Number end && end.longValue()>0){sql.append(" AND w.savedAt<?");args.add(end.longValue());}
    if(Boolean.TRUE.equals(call.argument("favorite")))sql.append(" AND EXISTS(SELECT 1 FROM library_memberships m WHERE m.collectionId=1 AND m.workId=w.id)");
    sql.append(switch(Objects.toString(call.argument("state"),"")){
      case "pending" -> " AND NOT EXISTS(SELECT 1 FROM ai_state s WHERE s.work=w.id AND s.status NOT IN ('待分析','提取中','分析中'))";
      case "failed" -> " AND EXISTS(SELECT 1 FROM ai_state s WHERE s.work=w.id AND s.status NOT IN ('完成','待分析','分析中','提取中','手动设置','已忽略','已取消'))";
      case "done" -> " AND EXISTS(SELECT 1 FROM ai_state s WHERE s.work=w.id AND s.status='完成')";
      case "empty" -> " AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND "+ACTIVE+")";
      default -> "";
    });
    if(call.argument("available") instanceof Boolean wanted){
      List<? extends Number> missing=call.argument("_missing");
      if(!missing.isEmpty()){
        sql.append(wanted?" AND w.id NOT IN (":" AND w.id IN (");
        sql.append(String.join(",",missing.stream().map(v->Long.toString(v.longValue())).toList())).append(")");
      }else if(!wanted)sql.append(" AND 0");
    }
    if(call.argument("rule") instanceof Map<?,?> rule&&!rule.isEmpty())
      sql.append(" AND (").append(where(new MethodCall("works",rule),aliases,args)).append(")");
    if(!no.isEmpty()){
      sql.append(" AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND ").append(ACTIVE)
        .append(" AND h.tag IN (").append(marks(no.size())).append("))");
      args.addAll(no);
    }
    if((all.size()==1&&any.isEmpty())||(all.isEmpty()&&!any.isEmpty())){
      var wanted=all.isEmpty()?any:all;
      sql.append(" AND EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag IN (").append(marks(wanted.size())).append(") AND ").append(ACTIVE);
      if(same)sql.append(" AND h.manual=0 AND ").append(ANCHORED);
      sql.append(")");
      args.addAll(wanted);
    }else if(!all.isEmpty()){
      sql.append(" AND EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND ").append(ACTIVE);
      if(same)sql.append(" AND h.manual=0 AND "+ANCHORED+" GROUP BY h.item,h.frame,h.atMs");
      else sql.append(" GROUP BY h.work");
      sql.append(" HAVING 1");
      if(!all.isEmpty()){
        sql.append(" AND count(DISTINCT CASE WHEN h.tag IN (").append(marks(all.size())).append(") THEN h.tag END)=?");
        args.addAll(all);args.add(all.size());
      }
      if(!any.isEmpty()){
        sql.append(" AND max(h.tag IN (").append(marks(any.size())).append("))=1");args.addAll(any);
      }
      sql.append(")");
    }
    return sql.toString();
  }

  void attach(List<Map<String,Object>> page,MethodCall call,JsonNode aliases){
    if(page.isEmpty())return;
    if(call.argument("rule") instanceof Map<?,?> rule)attach(page,new MethodCall("works",rule),aliases);
    var all=terms(call.argument("all"),aliases);
    var any=terms(call.argument("any"),aliases);
    boolean same=Boolean.TRUE.equals(call.argument("same"));
    String q=Objects.toString(call.argument("q"),"").trim();
    if(all.isEmpty()&&any.isEmpty()&&q.isEmpty())return;
    String term=aliases.path(q).asText(q).toLowerCase(Locale.ROOT);
    var ids=page.stream().map(w->w.get("id")).toArray();
    var frames=new HashMap<Long,Map<String,List<Map<String,Object>>>>();
    for(var hit:rows("SELECT h.work,h.frame,h.item,h.slot,h.atMs,h.tag FROM ai_hit h WHERE h.work IN ("+marks(ids.length)+") AND h.manual=0 AND "+ACTIVE+" ORDER BY slot,atMs",ids)){
      String frame=(String)hit.get("frame");
      if(frame.isBlank()||frame.equals("*")||frame.startsWith("work:")||((long)hit.get("item"))<=0)continue;
      if(same&&(frame.startsWith("seq:")||Set.of("反差","变装","妆前妆后").contains(hit.get("tag"))))continue;
      frames.computeIfAbsent((Long)hit.get("work"),k->new LinkedHashMap<>())
          .computeIfAbsent(hit.get("item")+":"+hit.get("atMs")+":"+hit.get("frame"),k->new ArrayList<>()).add(hit);
    }
    for(var row:page){
      if(row.containsKey("match"))continue;
      var byFrame=frames.get(row.get("id"));if(byFrame==null)continue;
      for(var hits:byFrame.values()){
        var tags=hits.stream().map(h->h.get("tag")).toList();
        if(same&&(!tags.containsAll(all)||(!any.isEmpty()&&Collections.disjoint(tags,any))))continue;
        for(var hit:hits){
          String tag=hit.get("tag").toString();
          if(all.contains(tag)||any.contains(tag)||(!term.isEmpty()&&tag.toLowerCase(Locale.ROOT).contains(term))){
            row.put("match",hit);break;
          }
        }
        if(row.containsKey("match"))break;
      }
    }
  }
}