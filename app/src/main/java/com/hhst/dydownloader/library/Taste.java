package com.hhst.dydownloader.library;

import java.time.*;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;

/** On-demand aggregation of consented local history. No writes to the media index. */
final class Taste {
  static final List<String> GROUPS=List.of("特别喜欢","高度偏好","经常关注","近期上头","长期偏好","最近发现","曾经喜欢","私人精选");
  static final List<String> FACTORS=List.of("累计下载","30天下载","不同下载日","主动收藏","重复观看","新近程度");
  static final int[] WEIGHTS={30,25,15,15,10,5};
  static final int[] LIMITS={20,5,10,3,5,5,60,10,3,10,60};
  static final List<String> CRITERIA=List.of("特别喜欢 · 件","特别喜欢 · 天","高度偏好 · 件","高度偏好 · 天","经常关注 · 件","近期上头 · 件","长期跨度 · 天","长期偏好 · 件","最近发现 · 件","曾经喜欢 · 件","曾经间隔 · 天");
  static final int UNKNOWN=Integer.MAX_VALUE;
  static int age(long time,ZoneId zone,LocalDate today){
    if(time<=0)return UNKNOWN;
    return (int)(today.toEpochDay()-Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay());
  }
  static final class Work {
    long id,at;
    String who="",name="",title="",kind="";
    int age=UNKNOWN,watchAge=UNKNOWN,views;
    boolean bulk,favorite,watchedKnown,privateItem;
    Set<String> tags=new LinkedHashSet<>();
    Map<String,Set<String>> anchors=new HashMap<>();
    Map<String,Object> tile(){
      return new HashMap<>(Map.of("id",id,"title",title,"kind",kind,"author",name,"who",who,"at",at,"tags",List.copyOf(tags),"views",views));
    }
  }
  static final class Author {
    final String id;
    String name="";
    int d,week,weekSingle,eff,month,single,bulk,oldest=-1,gap=UNKNOWN,fav,replays,unknown,span;
    long latest;
    boolean picked,playKnown=true;
    final Set<Integer> days=new HashSet<>(),weekDays=new HashSet<>();
    final Map<Integer,Integer> dailyBulk=new HashMap<>();
    final List<String> groups=new ArrayList<>();
    final List<Long> covers=new ArrayList<>();
    final Map<String,Double> contribution=new LinkedHashMap<>();
    Double score;
    Author(String id){this.id=id;}
    void add(Work w){
      d++;
      if(covers.size()<3)covers.add(w.id);
      if(w.favorite)fav++;
      if(w.views>=2)replays++;
      playKnown&=w.watchedKnown;
      if(w.at>=latest){latest=w.at;name=w.name;}
      if(w.bulk)bulk++;else single++;
      if(w.age==UNKNOWN){unknown++;eff++;return;}
      int a=w.age;
      days.add(a);oldest=Math.max(oldest,a);gap=Math.min(gap,a);
      if(a<7){week++;weekDays.add(a);if(!w.bulk)weekSingle++;}
      if(!w.bulk||dailyBulk.merge(a,1,Integer::sum)<=2){eff++;if(a<30)month++;}
    }
    void finish(int[] t,int[] weights,Integer favorites,Integer repeated){
      int a=days.size();boolean known=d>0&&unknown==0;
      span=a==0?0:oldest-gap;
      boolean[] ok={d>=t[0]&&a>=t[1],d>=t[2]&&a>=t[3],d>=t[4],
        week>=t[5]&&(weekDays.size()>1||weekSingle>0),span>=t[6]&&d>=t[7],
        known&&oldest<7&&d>=t[8]&&(a>1||single>0),known&&gap>=t[10]&&d>=t[9],picked};
      for(int i=0;i<ok.length;i++)if(ok[i])groups.add(GROUPS.get(i));
      if(d==0)return;
      double[] v={eff/20d,known?month/10d:-1,known?a/10d:-1,favorites==null?-1:favorites/5d,
        repeated==null?-1:repeated/5d,known?Math.pow(2,-gap/30d):-1};
      int denominator=0;
      for(int i=0;i<v.length;i++)if(v[i]>=0)denominator+=weights[i];
      if(denominator==0)return;
      double total=0;
      for(int i=0;i<v.length;i++)if(v[i]>=0){
        double part=100*weights[i]*Math.min(1,v[i])/denominator;
        contribution.put(FACTORS.get(i),part);total+=part;
      }
      score=Math.round(total*10)/10d;
    }
    Map<String,Object> row(){
      Map<String,Object> r=new HashMap<>();
      r.put("id",id);r.put("name",name);r.put("n",d);r.put("days",days.size());r.put("eff",eff);
      r.put("week",week);r.put("span",span);r.put("gap",gap);r.put("latest",latest);r.put("picked",picked);
      r.put("groups",groups);r.put("score",score);r.put("parts",contribution);r.put("covers",covers);r.put("unknown",unknown);
      return r;
    }
  }
  static class Profile {
    int n,total;
    final Map<String,Integer> counts=new HashMap<>();
    void add(Work w){
      total++;
      if(w.tags.isEmpty())return;
      n++;
      for(String tag:w.tags)counts.merge(tag,1,Integer::sum);
    }
    List<String> top(int size){
      return counts.keySet().stream().sorted(Comparator.<String>comparingInt(counts::get).reversed()
          .thenComparing(Comparator.naturalOrder())).limit(size).toList();
    }
  }
  static boolean nested(List<String> tags){
    for(var term:tags){
      String parent=AiRules.PARENT.get(term);
      if(parent!=null&&tags.contains(parent))return true;
    }
    return (tags.contains("丝袜")||tags.contains("穿丝袜"))&&!Collections.disjoint(tags,List.of("网袜","连裤袜","短丝袜"))
      ||tags.contains("短裙")&&tags.contains("超短裙");
  }
  record Combo(List<String> tags,Set<String> authors,Set<Long> works){}
  static List<Combo> combinations(List<Work> works,Profile profile,boolean same,Set<String> omit){
    var top=profile.top(20);
    var all=new HashMap<String,Combo>();
    for(var w:works){
      var tags=top.stream().filter(w.tags::contains).limit(8).sorted().toList();
      for(int i=0;i<tags.size();i++)for(int j=i+1;j<tags.size();j++)for(int k=j;k<tags.size();k++){
        var terms=k==j?List.of(tags.get(i),tags.get(j)):List.of(tags.get(i),tags.get(j),tags.get(k));
        if(nested(terms)||same&&w.anchors.values().stream().noneMatch(set->set.containsAll(terms)))continue;
        String key=String.join(" · ",terms);
        if(omit.contains(key))continue;
        var c=all.computeIfAbsent(key,s->new Combo(terms,new HashSet<>(),new HashSet<>()));
        if(!w.who.isEmpty())c.authors.add(w.who);
        c.works.add(w.id);
      }
    }
    return all.values().stream().filter(c->c.works.size()>=3&&c.authors.size()>=2)
        .sorted(Comparator.<Combo>comparingInt(c->-c.works.size()).thenComparingInt(c->-c.authors.size())
        .thenComparing(c->String.join(" · ",c.tags))).limit(6).toList();
  }
  record Pick(Work item,double score,String why){}
  static List<Pick> recommendations(List<Work> works,Profile profile,Map<String,Author> authors,Set<String> less,boolean recent,Predicate<Work> readable){
    var items=new ArrayList<Pick>();
    for(var w:works){
      if(w.privateItem)continue;
      var a=authors.get(w.who);
      double sum=0;int weights=0;
      var reasons=new ArrayList<String>();
      if(!recent){
        int self=w.age<90&&!w.tags.isEmpty()?1:0;
        if(profile.n>self&&!w.tags.isEmpty()){
          var tags=w.tags.stream().sorted(Comparator.<String>comparingInt(k->-profile.counts.getOrDefault(k,0)).thenComparing(s->s)).limit(3).toList();
          double affinity=tags.stream().mapToDouble(k->(profile.counts.getOrDefault(k,0)-self)/(double)(profile.n-self)).average().orElse(0);
          weights+=50;sum+=50*affinity;
          if(affinity>0)reasons.add(String.join("、",tags.stream().filter(k->profile.counts.getOrDefault(k,0)>self).toList())+" · 其余样本 "+Math.round(100*affinity)+"%");
        }
        if(a!=null&&a.score!=null){weights+=30;sum+=.3*a.score;reasons.add("博主 "+a.score+" 分");}
        if(w.watchedKnown){weights+=20;sum+=20*Math.min(1,w.watchAge/30d);reasons.add(w.views==0?"尚无主动观看":w.watchAge+" 天前观看");}
      }
      boolean penalized=!recent&&!Collections.disjoint(less,w.tags);
      if(penalized)reasons.add("少看此类 × 0.5");
      items.add(new Pick(w,weights==0?0:sum/weights*(penalized?.5:1),reasons.isEmpty()?"按首次保存时间":String.join("  ·  ",reasons)));
    }
    items.sort(recent?Comparator.<Pick>comparingLong(p->-p.item.at).thenComparingLong(p->p.item.id):
        Comparator.comparingDouble(Pick::score).reversed().thenComparingLong(p->p.item.id));
    var out=new ArrayList<Pick>();var taken=new HashMap<String,Integer>();
    for(var p:items){
      String author=p.item.who;
      if(!recent&&!author.isEmpty()&&out.size()<10&&taken.getOrDefault(author,0)>=2)continue;
      if(!readable.test(p.item))continue;
      out.add(p);taken.merge(author,1,Integer::sum);
      if(out.size()==20)break;
    }
    return out;
  }
}
