package com.hhst.dydownloader.library;

import io.flutter.plugin.common.MethodCall;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Region241.num;
import static com.hhst.dydownloader.library.Vision.json;

/** Read-only local retrieval. A search never creates a training example. */
final class Find250 {
  final AiLibrary ai;
  final AiIndex db;
  final Region241 media;
  final Set<String> hidden,excluded;
  Find250(AiLibrary ai){
    this.ai=ai;db=ai.index;media=new Region241(ai);
    var prefs=TasteStore.prefs(ai.context);
    hidden=prefs.getStringSet("hidden",Set.of());excluded=prefs.getStringSet("excluded",Set.of());
  }
  boolean omit(long work,Object who){
    return hidden.contains(""+work)||excluded.contains(Objects.toString(who,""));
  }
  private record Match(long work,long item,long ms,String source,String why,double score){}
  private final Map<String,Match> best=new HashMap<>();
  private void offer(Match hit){
    if(!Double.isFinite(hit.score))return;
    best.merge(hit.source.isEmpty()?"#"+hit.work:hit.source,hit,(a,b)->a.score>=b.score?a:b);
  }
  Map<String,Object> results(int scanned,int pending,int positives,int negatives,String tag)throws IOException{
    media.guard();
    var rows=new ArrayList<Map<String,Object>>();
    for(var m:best.values().stream().sorted(Comparator.comparingDouble(Match::score).reversed()
        .thenComparingLong(Match::work)).limit(20).toList()){
      long item=m.item,at=m.ms;
      if(!tag.isEmpty()){
        // Resolve only the top page. Work IDs are not playable asset IDs for albums.
        var points=db.rows("""
          SELECT json_extract(v.value,'$.item') item,json_extract(v.value,'$.ms') ms,
                 s.point IS NOT NULL AS preferred
          FROM df_profile p CROSS JOIN json_each(p.features,'$.vectors') v
          LEFT JOIN df_suspect s ON s.work=p.work AND s.tag=?
            AND s.point=json_extract(v.value,'$.item')||':'||json_extract(v.value,'$.anchor')
          WHERE p.work=? AND p.partial=0 AND json_extract(v.value,'$.track') IN ('frame','still')
          ORDER BY preferred DESC,v.key LIMIT 1
          """,tag,m.work);
        if(points.isEmpty())continue;
        item=num(points.get(0),"item");at=num(points.get(0),"ms");
      }
      var revision=new Catalog231(ai).revision(List.of(m.work));
      if(!revision.equals("missing"))rows.add(Map.of("id",m.work,"item",item,"atMs",at,"why",m.why,"score",m.score,"revision",revision));
    }
    return Map.of("rows",rows,"scanned",scanned,"pending",pending,"positive",positives,"negative",negatives);
  }
  Map<String,Object> misses(String tag)throws IOException{
    media.guard();
    if(tag.isBlank()||db.value("SELECT 1 FROM df_limited WHERE tag=?",tag)>0||tag.equals("限制展示")||ai.book().disabled.contains(tag))
      throw new AiLibrary.Halt("这个标签未启用或受保护");
    var yes=new ArrayList<VisualIndex.Sample>();var no=new ArrayList<VisualIndex.Sample>();
    if(ai.shared.getBoolean("learn",false)){
      for(var r:db.rows("SELECT "+VisualIndex.FIELDS+",f.vote"+Local23.VOTE_FROM+
          " AND f.tag=? AND "+Device231.SAFE+" AND p.work NOT IN(SELECT work FROM df_need) ORDER BY f.id DESC LIMIT 128",tag)){
        if(omit((long)r.get("work"),r.get("accountKey")))continue;
        var s=VisualIndex.Sample.from(r);
        if(s.usable())(((long)r.get("vote"))>0?yes:no).add(s);
      }
    }
    int count=0,pending=0;
    long cursor=0;
    do{
      media.guard();
      var page=db.rows("SELECT w.id,w.accountKey,p.work,p.fingerprint,p.source,p.stamp,e.body,e.model,e.preset,"+
          "CASE WHEN e.body IS NULL THEN p.features END features,"+
          "EXISTS(SELECT 1 FROM df_suspect b WHERE b.work=w.id AND b.tag=?) edge "+
          "FROM library_works w LEFT JOIN df_profile p ON p.work=w.id AND p.partial=0 "+
          "LEFT JOIN df_vector e ON e.work=w.id AND e.stamp=p.stamp WHERE w.id>? AND "+Device231.SAFE+
          " AND NOT EXISTS(SELECT 1 FROM ai_hit h WHERE h.work=w.id AND h.tag=?) "+
          "AND NOT EXISTS(SELECT 1 FROM df_training t WHERE t.work=w.id AND t.verify=1) ORDER BY w.id LIMIT 128",tag,cursor,tag);
      for(var r:page){
        cursor=(long)r.get("id");
        if(omit(cursor,r.get("accountKey")))continue;
        if(r.get("work")==null){pending++;continue;}
        var vec=VisualIndex.Sample.from(r);
        if(!vec.usable()){pending++;continue;}
        count++;
        double pos=nearest(vec,yes),neg=nearest(vec,no);
        boolean edge=(long)r.get("edge")==1;
        if(!edge&&pos<.65||neg>0&&neg>=pos)continue;
        offer(new Match(cursor,cursor,-1,Objects.toString(r.get("fingerprint"),""),
          edge?"原判定接近阈值":"接近已学正例"+(neg>0?" · 已扣除反例相似度":""),
          Math.max(pos,edge?.65:0)-neg*.25+(edge?.04:0)));
      }
      if(page.size()<128)break;
    }while(true);
    var found=new HashMap<>(results(count,pending,yes.size(),no.size(),tag));
    found.put("learning",ai.shared.getBoolean("learn",false));
    found.put("history",db.rows("""
      SELECT count(DISTINCT CASE WHEN t.verify=1 THEN f.work END) held,
             count(DISTINCT CASE WHEN n.work IS NOT NULL AND f.learn=1 THEN f.work END) waiting,
             max(e.stamp) stamp
      FROM ai_feedback f JOIN library_works w ON w.id=f.work
      LEFT JOIN df_edits e ON e.feedback=f.id LEFT JOIN df_training t ON t.work=f.work LEFT JOIN df_need n ON n.work=f.work
      WHERE f.tag=? AND f.id=(SELECT max(v.id) FROM ai_feedback v WHERE v.work=f.work AND v.tag=f.tag)
      AND """+" "+Device231.SAFE,tag).get(0));
    media.guard();
    return found;
  }
  private static double nearest(VisualIndex.Sample v,List<VisualIndex.Sample> refs){
    double max=0;
    for(var a:refs){double s=v.cosine(a);if(Double.isFinite(s))max=Math.max(s,max);}
    return max;
  }

  Map<String,Object> region(MethodCall call)throws IOException{
    Map<String,Object> box=call.argument("box");
    String focus=call.argument("focus");
    long work=num(box,"work"),item=num(box,"item"),us=num(box,"us"),end=num(box,"endUs");
    var src=media.sources(work).stream().filter(s->Region241.owns(s,item)).findFirst()
        .orElseThrow(()->new AiLibrary.Halt("素材已变化，请重新选帧"));
    var row=media.resource(src,us<0);
    boolean motion="动作".equals(focus);
    RegionVotes241.Direction needle=null;
    int[] energy=null;
    try(var f=media.read(row,us<0,us,0,media::guard)){
      if(!f.point().equals(box.get("point"))||media.revision(work)!=num(box,"media"))throw new AiLibrary.Halt("请重新选帧");
      var rect=Region241.pixels(f.picture().getWidth(),f.picture().getHeight(),(List<Number>)box.get("rect"));
      Region241.check(f.picture(),rect);
      if(motion){
        if(us<0||end-us<600000||end-us>3000000||end>f.duration())throw new AiLibrary.Halt("请选择 0.6 至 3 秒的动作");
        var bounds=new HashMap<String,Object>();
        List<?> xy=(List<?>)box.get("rect");
        int i=0;for(String k:List.of("x","y","r","b"))bounds.put(k,((Number)xy.get(i++)).doubleValue());
        energy=RegionVotes241.energy(json.readTree(new Boxes241(ai).clip(row,us,end,bounds,media::guard)));
        if(energy==null)throw new AiLibrary.Halt("动作变化不足，请换一个片段");
      }else try(var enc=new Encoder231(ai.context)){
        var net=enc.engine(ImageTower.Model.OUTFIT);
        synchronized(net){needle=new RegionVotes241.Direction(Encoder231.quantize(net.vector(f.picture(),rect,media::guard)));}
      }
    }
    long cursor=0;
    int count=0,missing=0;
    do{
      media.guard();
      var page=db.rows("SELECT w.id,w.accountKey,p.fingerprint,p.work FROM library_works w LEFT JOIN df_profile p ON p.work=w.id AND p.partial=0 WHERE w.id>? AND w.id<>? AND "+Device231.SAFE+" ORDER BY w.id LIMIT 48",cursor,work);
      var ids=new ArrayList<Long>();
      for(var r:page){
        cursor=(long)r.get("id");
        if(omit(cursor,r.get("accountKey")))continue;
        if(r.get("work")==null){missing++;continue;}
        ids.add(cursor);
      }
      if(!ids.isEmpty()){
        String join=motion?"":" JOIN df_outfit b ON b.work=f.work AND b.item=f.item AND b.anchor=f.anchor AND b.space=? AND b.revision=coalesce((SELECT revision FROM df_media WHERE work=f.work),0) ";
        var args=new ArrayList<Object>();if(!motion)args.add(GarmentVision.SPACE);args.add(ids.toString());args.add(GarmentVision.PIPELINE);
        for(var r:db.rows("SELECT f.work,f.item,p.fingerprint,json_extract(v.value,'$.ms') ms,"+
           (motion?"json_extract(v.value,'$.motion') moving":"b.body,b.place")+
           " FROM df_profile p CROSS JOIN json_each(p.features,'$.vectors') v CROSS JOIN df_local_resume f "+join+
           " WHERE p.work IN(SELECT value FROM json_each(?)) AND f.work=p.work AND f.item=json_extract(v.value,'$.item') "+
           "AND f.anchor=json_extract(v.value,'$.anchor') AND f.model=? AND json_extract(v.value,'$.track') IN ('frame','still')",args.toArray())){
          String where=motion?"动作":(String)r.get("place");
          double score;
          if(motion){
            if(!(r.get("moving") instanceof String data))continue;
            score=RegionVotes241.movement(energy,RegionVotes241.energy(json.readTree(data)));
          }else{
            boolean lower=focus.equals("下装")||focus.equals("鞋");
            if(!where.equals(focus)&&!(lower&&where.contains("下装"))&&!where.startsWith("独立穿搭"))continue;
            if(focus.equals("鞋")&&!where.contains("下装"))continue;
            score=needle.similarity(new RegionVotes241.Direction((byte[])r.get("body")),512);
          }
          if(score>0)offer(new Match((long)r.get("work"),(long)r.get("item"),num(r,"ms"),
            Objects.toString(r.get("fingerprint"),""),focus.equals("鞋")?"鞋 · 下装区域近似":where,score));
        }
        count+=ids.size();
      }
      if(page.size()<48)break;
    }while(true);
    return results(count,missing,0,0,"");
  }
}
