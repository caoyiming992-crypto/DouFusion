package com.hhst.dydownloader.library;

import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import io.flutter.plugin.common.MethodCall;

/** Each group is evaluated at a real point or at the beginning of one
 * interval. A common intersection must contain the greatest start. */
public final class Evidence250 {
  public static String select(){
    return AiIndex.POINT+" AS point, e.shot, e.finish,coalesce(e.subject,'') subject FROM ai_hit h "+
        "LEFT JOIN df_anchor250 e ON e.work=h.work AND e.frame=h.frame WHERE "+AiIndex.ACTIVE+
        " AND (h.manual=0 OR e.work IS NOT NULL) AND (("+AiIndex.ANCHORED+
        ") OR (h.frame LIKE 'seq:%' AND e.finish>h.atMs AND h.atMs>=0))";
  }
  static String scope(MethodCall call){
    String s=Objects.toString(call.argument("scope250"),"");
    return Set.of("frame","time","subject","work").contains(s)?s:
        Boolean.TRUE.equals(call.argument("same"))?"frame":"work";
  }
  private static final String EXACT="a.point=h.point AND a.atMs=h.atMs AND a.finish IS NULL AND h.finish IS NULL";
  private static final String COINCIDE="""
      a.atMs>=0 AND h.atMs>=0 AND a.shot>=0 AND h.shot=a.shot
      AND ((h.finish IS NULL AND h.atMs=a.atMs) OR (h.atMs<=a.atMs AND h.finish>a.atMs))
      """;
  static String groups(String scope,String works,List<String> all,List<String> any,List<String> no,List<Object> args){
    String link=switch(scope){
      case "time" -> COINCIDE;
      case "subject" -> "a.subject<>'' AND (h.subject=a.subject OR h.subject='scene') AND a.subject<>'scene' AND (("+EXACT+") OR ("+COINCIDE+"))";
      default -> EXACT;
    };
    var sql=new StringBuilder(" FROM df_visible250 a JOIN df_visible250 h ON h.work=a.work AND h.item=a.item AND ("+link+
        ") WHERE "+works+" GROUP BY a.work,a.tag,a.frame HAVING 1");
    for(String tag:all)sql.append(" AND max(").append(AiIndex.condition(List.of(tag),args)).append(")=1");
    if(!any.isEmpty())sql.append(" AND max(").append(AiIndex.condition(any,args)).append(")=1");
    if(!no.isEmpty())sql.append(" AND max(").append(AiIndex.condition(no,args)).append(")=0");
    return sql.toString();
  }
  static void attach(AiIndex db,List<Map<String,Object>> page,String scope,List<String> all,List<String> any,List<String> no){
    var args=new ArrayList<Object>();
    for(var w:page)args.add(w.get("id"));
    var sql=groups(scope,"a.work IN ("+AiIndex.marks(args.size())+")",all,any,no,args);
    var hits=new HashMap<Object,Map<String,Object>>();
    for(var r:db.rows("SELECT a.work,a.item,a.slot,a.frame,a.atMs,a.tag,min(h.finish) endMs"+sql+
        " ORDER BY a.slot,a.atMs,a.tag",args.toArray()))hits.putIfAbsent(r.get("work"),r);
    for(var row:page){
      var hit=hits.get(row.get("id"));
      if(hit!=null)row.put("match",hit);
    }
  }
  static void store(AiIndex db,long id,String key,JsonNode observation,Long end,String subject){
    var m=observation.path(end==null?"motion":"window");
    db.write("""
        INSERT OR REPLACE INTO df_anchor250(work,frame,shot,finish,subject)
        VALUES(?,?,?,?,?)
        """,id,key,m.path("shot").asLong(-1),end,subject);
  }
  // A confident single-person observation can bind clothes within this frame.
  // A crossing, cut or ambiguity breaks the local track. Never link other works.
  static String subject(JsonNode f,JsonNode prior,String current){
    if(!f.path("singleTop").asBoolean())return "";
    if(!current.isEmpty()&&prior!=null&&f.path("item").equals(prior.path("item"))&&
        f.path("motion").path("shot").asLong(-1)>=0&&
        f.path("motion").path("shot").equals(prior.path("motion").path("shot"))&&
        f.path("continuity").asDouble()>=.9&&Landmarks250.linked(prior.path("motion"),f.path("motion")))return current;
    return f.path("anchor").asText();
  }
}
