package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** A rule reads base observations only. Work, image and subject use different witnesses. */
final class Pattern241 {
  enum Truth { TRUE,FALSE,UNKNOWN }
  static final class View {
    final String frame,person,shot;
    final long ms;
    final Set<String> yes=new HashSet<>(),no=new HashSet<>(),soft=new HashSet<>();
    View(String frame,String person,String shot,long ms){
      this.frame=frame;this.person=person;this.shot=shot;this.ms=ms;
    }
  }
  record Decision(Truth truth,boolean confirmed,boolean suggest,Set<String> frames,String reason){
    boolean match(){return truth==Truth.TRUE;}
  }
  private enum Level { FAIL,UNKNOWN,MAYBE,ONLY_NEGATIVE,SURE }
  private static Level evaluate(JsonNode tree,List<View> views,boolean softNot){
    if(tree.isTextual()){
      String word=tree.asText();
      int no=0;
      boolean maybe=false;
      for(var v:views){
        boolean support=v.yes.contains(word),reject=v.no.contains(word);
        if(support&&!reject)return Level.SURE;
        if(!support&&reject)no++;
        if(!reject&&v.soft.contains(word))maybe=true;
      }
      if(maybe)return Level.MAYBE;
      // Absence at just one camera angle never proves absence in the whole work.
      return no>0&&no==views.size()?Level.FAIL:Level.UNKNOWN;
    }
    var op=tree.get(0).asText();
    if("not".equals(op)){
      return switch(evaluate(tree.get(1),views,false)){
        case SURE,ONLY_NEGATIVE -> Level.FAIL;
        case FAIL -> Level.ONLY_NEGATIVE;
        default -> softNot?Level.MAYBE:Level.UNKNOWN;
      };
    }
    boolean and=op.equals("all");
    boolean sure=false,negative=false,maybe=false,unknown=false;
    for(int k=1;k<tree.size();k++){
      var v=evaluate(tree.get(k),views,softNot);
      if(and&&v==Level.FAIL)return Level.FAIL;
      if(!and&&v==Level.SURE)return Level.SURE;
      sure|=v==Level.SURE;
      maybe|=v==Level.MAYBE;
      unknown|=v==Level.UNKNOWN;
      negative|=v==Level.ONLY_NEGATIVE;
    }
    if(and){
      if(unknown)return Level.UNKNOWN;
      if(maybe)return Level.MAYBE;
      return sure?Level.SURE:Level.ONLY_NEGATIVE;
    }
    return negative?Level.ONLY_NEGATIVE:maybe?Level.MAYBE:unknown?Level.UNKNOWN:Level.FAIL;
  }
  private record Bucket(String frame,String actor){}
  private record Hit(View view,Level level){}
  private static boolean trueAt(Level level){return level==Level.SURE||level==Level.ONLY_NEGATIVE;}
  private static Decision unknown(String reason){return new Decision(Truth.UNKNOWN,false,false,Set.of(),reason);}
  static Decision decide(JsonNode tree,String scope,List<View> views,int minimum,long gap,boolean softNot){
    if(views.isEmpty())return unknown("没有可用的基础证据");
    if(scope.equals("work")){
      var level=evaluate(tree,views,softNot);
      if(minimum>1||gap>0)return unknown("时间约束需逐帧判断");
      boolean found=trueAt(level);
      return new Decision(found?Truth.TRUE:level==Level.FAIL?Truth.FALSE:Truth.UNKNOWN,
          level==Level.SURE,level==Level.MAYBE,Set.of(),why(level));
    }
    boolean person=scope.equals("person");
    var groups=new LinkedHashMap<Bucket,List<View>>();
    boolean unassigned=false;
    for(var view:views){
      if(view.frame.isEmpty())continue;
      if(person&&view.person.isEmpty()){
        unassigned=true;
        continue;
      }
      var key=new Bucket(view.frame,person?view.person:"");
      groups.computeIfAbsent(key,k->new ArrayList<>()).add(view);
    }
    if(groups.isEmpty())return unknown(person?"缺可信主体范围":"没有可定位的原画");
    var results=new ArrayList<Hit>();
    boolean unresolved=unassigned;
    for(var bucket:groups.values()){
      Level v=evaluate(tree,bucket,softNot);
      results.add(new Hit(bucket.get(0),v));
      unresolved|=v!=Level.FAIL;
    }
    var frames=matching(results,minimum,gap,Level.SURE,person);
    if(!frames.isEmpty())return new Decision(Truth.TRUE,true,false,frames,person?"同一标定主体":"同一画面");
    frames=matching(results,minimum,gap,Level.ONLY_NEGATIVE,person);
    if(!frames.isEmpty())return new Decision(Truth.TRUE,false,false,frames,why(Level.ONLY_NEGATIVE));
    frames=matching(results,minimum,gap,Level.MAYBE,person);
    if(!frames.isEmpty())return new Decision(Truth.UNKNOWN,false,true,frames,why(Level.MAYBE));
    if(!unresolved)return new Decision(Truth.FALSE,false,false,Set.of(),why(Level.FAIL));
    return unknown(unassigned?"主体归属未确认":minimum>1?"缺少足够的独立有效帧或连续镜头":"条件证据不足");
  }
  private static String why(Level level){
    return switch(level){
      case SURE -> "满足全部必要证据";
      case ONLY_NEGATIVE -> "仅符合排除条件，不能自动添加";
      case MAYBE -> "证据有限，请确认";
      case UNKNOWN -> "缺少可确认的条件";
      case FAIL -> "与必要条件冲突";
    };
  }
  private record Run(String shot,String person){}
  private static Set<String> matching(List<Hit> results,int min,long gap,Level limit,boolean person){
    var accepted=new LinkedHashSet<String>();
    if(gap==0){
      var counts=new LinkedHashMap<String,Set<String>>();
      for(var h:results)if(h.level.ordinal()>=limit.ordinal())
        counts.computeIfAbsent(person?h.view.person:"",x->new LinkedHashSet<>()).add(h.view.frame);
      for(var lane:counts.values())if(lane.size()>=min)accepted.addAll(lane);
      return accepted;
    }
    // Frame order is decoder time, never arrival/batch order. An observed miss breaks a run.
    var runs=new LinkedHashMap<Run,List<Hit>>();
    for(var h:results)if(h.view.ms>=0&&!h.view.shot.isEmpty()){
      var k=new Run(h.view.shot,person?h.view.person:"");
      runs.computeIfAbsent(k,x->new ArrayList<>()).add(h);
    }
    for(var lane:runs.values()){
      lane.sort(Comparator.comparingLong(h->h.view.ms));
      var streak=new LinkedHashSet<String>();
      long last=-1;
      for(var h:lane){
        var v=h.view;
        if(last==v.ms)continue;
        if(last>=0&&v.ms-last>gap)streak.clear();
        last=v.ms;
        if(h.level.ordinal()<limit.ordinal()){streak.clear();continue;}
        streak.add(v.frame);
        if(streak.size()>=min)accepted.addAll(streak);
      }
    }
    return accepted;
  }
}
