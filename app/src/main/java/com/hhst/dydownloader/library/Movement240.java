package com.hhst.dydownloader.library;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Local-only temporal evidence. Keep motion aggregates, never the sampled luminance planes. */
final class Movement240 {
  private record Shift(long at,int x,int y,int changed,byte[] cells){}
  private final List<Shift> steps=new ArrayList<>();
  private int[] previous;
  private long last=-1;

  boolean due(long ms){return last<0||ms-last>=185;}
  void reset(){previous=null;steps.clear();last=-1;}
  private int rotation,x0=2,x1=30,y0=2,y1=30,minChanged=12;
  // Compare motion at display coordinates, but estimate camera motion and shot
  // changes against the whole scene. Outside motion cannot teach this box.
  void window(int angle,double left,double top,double right,double bottom){
    reset();
    rotation=Math.floorMod(angle,360);
    x0=Math.max(2,(int)Math.ceil(left*32));
    x1=Math.min(30,(int)Math.ceil(right*32));
    y0=Math.max(2,(int)Math.ceil(top*32));
    y1=Math.min(30,(int)Math.ceil(bottom*32));
    minChanged=Math.max(3,Math.min(12,(x1-x0)*(y1-y0)/16));
  }
  private int[] upright(int[] samples){
    if(rotation==0)return samples;
    int[] cells=new int[1024];
    for(int i=0;i<1024;i++){
      int x=i%32,y=i/32;
      int at=switch(rotation){
        case 90->x*32+31-y;
        case 180->1023-i;
        case 270->(31-x)*32+y;
        default->i;
      };
      cells[at]=samples[i];
    }
    return cells;
  }
  void add(long ms,int[] samples){
    var now=upright(samples);
    if(previous!=null&&ms-last<=440){
      // Estimate camera translation from a sparse sample. A moving camera alone
      // should not create choreography. Distances are in upright 32x32 cells.
      int min=Integer.MAX_VALUE,offset=0;
      for(int dy=-2;dy<=2;dy++)for(int dx=-2;dx<=2;dx++){
        int shift=dy*32+dx;
        int sum=(Math.abs(dx)+Math.abs(dy))*40;
        // Stagger both axes: a regular 2px mesh aliases stripes shifted by 1px.
        for(int b=0;b<14&&sum<min;b++)for(int col=0;col<14;col++){
          int y=2+2*b+(col&1),x=2+2*col+(b&1);
          int at=y*32+x;
          sum+=Math.min(50,Math.abs(previous[at]-now[at+shift]));
        }
        if(sum<min){min=sum;offset=shift;}
      }
      int xsum=0,ysum=0,count=0,all=0;
      byte[] cells=new byte[16];
      for(int y=2;y<30;y++)for(int x=2;x<30;x++){
        int at=y*32+x;
        if(Math.abs(previous[at]-now[at+offset])<24)continue;
        all++;
        if(x<x0||x>=x1||y<y0||y>=y1)continue;
        xsum+=x;ysum+=y;count++;
        cells[(y-2)/7*4+(x-2)/7]++;
      }
      steps.add(new Shift(ms,count==0?0:xsum*4/count,count==0?0:ysum*4/count,all>450?all:count,cells));
    }else steps.add(new Shift(ms,0,0,-1,null));
    previous=now;last=ms;
  }
  void describe(long ms,ObjectNode target){
    Shift prior=null;
    int[] map=new int[16];
    int changes=0,path=0,turns=0,dx=0,dy=0;
    long start=-1,end=-1,shot=-1;
    // Four clear model views can be seconds apart. Preserve the actual
    // compensated motion between them, without decoding or uploading more.
    long activeFrom=-1,activeTo=-1,priorStep=-1;
    for(var s:steps){
      if(s.at<=ms){
        if(s.changed<0||s.changed>450){
          shot=s.at;
          activeFrom=activeTo=-1;
        }else if(s.changed>=minChanged){
          if(activeTo<0||s.at-activeTo>470)activeFrom=priorStep;
          activeTo=s.at;
        }
        priorStep=s.at;
      }
      if(s.at<ms-1400)continue;
      if(s.at>ms+1400)break;
      if(s.changed<0||s.changed>450){
        if(s.at>ms)break;
        Arrays.fill(map,0);prior=null;start=end=-1;changes=path=turns=dx=dy=0;
        continue;
      }
      if(s.changed<minChanged)continue;
      if(prior!=null){
        int a=s.x-prior.x,b=s.y-prior.y;
        int dist=Math.abs(a)+Math.abs(b);
        if(dist>=4){
          path+=dist;
          if(a*dx+b*dy<-8)turns++;
          dx=a;dy=b;
        }
      }else start=s.at;
      for(int n=0;n<16;n++)map[n]+=s.cells[n];
      changes++;
      end=s.at;prior=s;
    }
    target.put("shot",shot).put("changes",changes).put("path",path).put("turns",turns).put("span",end-start);
    if(changes>1){
      var energy=target.putArray("regions");
      for(int value:map)energy.add(5*value/changes);
    }
    if(start>=0)target.put("from",start).put("to",end);
    if(activeFrom>=0&&ms-activeTo<=440&&activeTo-activeFrom>2500)
      target.put("activeFrom",activeFrom).put("activeTo",activeTo);
  }
  static boolean ordered(JsonNode m){
    return m.path("changes").asInt()>=5&&m.path("span").asInt()>=900&&
        m.path("path").asInt()>=25&&m.path("turns").asInt()>=1;
  }
  private static boolean sustained(JsonNode m){return m.path("path").asInt()>=80&&m.path("turns").asInt()>=3;}
  // Distant ensembles and wide costumes can hide the arms. Require activity
  // in both middle and bottom bands at both instants. Motion spread uniformly
  // across the whole lower band is consistent with camera movement.
  private static boolean footwork(JsonNode m){
    var cells=m.path("regions");
    // A window at an endpoint has only the future or past half. Require
    // motion per second there, and a fully ordered partner before accepting.
    int span=m.path("span").asInt();
    if(cells.size()!=16||span<900||m.path("changes").asInt()<5||m.path("turns").asInt()<1||
        m.path("path").asInt()*1000<12*span||m.path("dance").asDouble()<=.09)return false;
    int middle=0,bottom=0,lo=Integer.MAX_VALUE,hi=0;
    for(int i=4;i<12;i++)middle+=cells.get(i).asInt();
    for(int i=12;i<16;i++){
      int n=cells.get(i).asInt();
      bottom+=n;lo=Math.min(lo,n);hi=Math.max(hi,n);
    }
    return middle>=8*25&&bottom>=4*25&&hi>=lo*2;
  }
  // In a long shot the feet may be well above the bottom of the image.
  // Look for a wide, moving formation against a quieter background. Requiring
  // two active rows distinguishes this from speakers and people posing.
  private static boolean formation(JsonNode m){
    var grid=m.path("regions");
    if(grid.size()!=16||m.path("span").asInt()<900||m.path("turns").asInt()<1||
        m.path("changes").asInt()<5||m.path("rehearse").asDouble()<.093||
        m.path("rehearse").asDouble()<=m.path("activity").asDouble()+.005)return false;
    int middle=0,sides=0,quiet=0;
    for(int i=0;i<16;i++){
      int value=grid.get(i).asInt();
      if(i<4||i>=12){if(value<20)quiet++;}
      else if(value>=38){middle++;sides|=1<<(i%4);}
    }
    return middle>=6&&Integer.bitCount(sides)>=3&&quiet>=2;
  }
  // Global motion alone fits a pan. Require an active torso plus a second
  // spatial band and either a quiet zone or substantial local contrast.
  private static boolean movingBody(JsonNode m){
    var grid=m.path("regions");
    // A short turn only corroborates another, fully ordered window. It cannot
    // replace either the direction changes or the joint scene/pose evidence.
    if(grid.size()!=16)return false;
    if(!ordered(m)&&(m.path("changes").asInt()<6||m.path("span").asInt()<1000||
        m.path("path").asInt()<20||m.path("turns").asInt()<2))return false;
    return activeBands(grid);
  }
  private static boolean activeBands(JsonNode grid){
    int rows=0,lo=Integer.MAX_VALUE,hi=0;
    for(int j=0;j<4;j++){
      int moving=0;
      for(int i=j*4;i<j*4+4;i++){
        int v=grid.get(i).asInt();
        if(v>=23)moving++;
        lo=Math.min(lo,v);hi=Math.max(hi,v);
      }
      if(moving>=2)rows|=1<<j;
    }
    return (rows&6)!=0&&Integer.bitCount(rows)>=2&&hi>=38&&hi>=2*lo;
  }
  private static boolean paired(JsonNode m,String cue,String against,double threshold,double gap){
    double value=m.path(cue).asDouble();
    return value>=threshold&&value>m.path(against).asDouble()+gap;
  }
  // A clip endpoint can contain only half a turn. Use it to support
  // a complete turn in the neighbouring window, with two independent
  // group-vs-exercise contrasts and localised motion in both.
  private static boolean troupe(JsonNode m){
    return m.path("ensemble").asDouble()>.008&&m.path("costumes").asDouble()>.012
        &&m.path("regions").size()==16&&activeBands(m.path("regions"))
        &&m.path("changes").asInt()>=5&&m.path("turns").asInt()>=1&&m.path("span").asInt()>=900
        &&m.path("path").asInt()*1000L>=14*m.path("span").asLong()
        &&paired(m,"steps","dailyMove",.070,.007)&&paired(m,"fest","crowd",.079,.003);
  }
  // The close-up of a pair of tapping shoes does not contain the body.
  // Adjacent up/down movement must be local to the feet, not a camera pan.
  private static boolean tapping(JsonNode m){
    if(!m.path("legView").asBoolean()||!(paired(m,"stepShoes","idleShoes",.093,.005)||
        paired(m,"stepShoes","idleShoes",.093,0)&&paired(m,"floorBand","walkBand",.07,.008))
        ||!paired(m,"tapStep","walkingOnly",.085,.009))return false;
    int hi=0,lo=Integer.MAX_VALUE,active=0;
    for(var v:m.path("regions")){
      int n=v.asInt();
      hi=Math.max(n,hi);lo=Math.min(n,lo);
      if(n>=24)active++;
    }
    return hi>=40&&lo<=hi/3&&active>=3&&active<=12;
  }
  // A narrow solo or a distant pair may occupy only a few cells.
  // Require contrast in two bands as well as turns in both windows.
  private static boolean focalMotion(JsonNode m){
    // Compare clipped endpoint windows at the same speed as a full 2.8 s
    // window. Require the full turn count even when the path is shorter.
    int span=m.path("span").asInt();
    if(!sustained(m)&&(span<900||m.path("turns").asInt()<3||
        2800L*m.path("path").asInt()<80L*span))return false;
    int lo=Integer.MAX_VALUE,hi=0,active=0,bands=0;
    var grid=m.path("regions");
    for(int i=0;i<16;i++){
      int v=grid.get(i).asInt();
      lo=Math.min(lo,v);hi=Math.max(hi,v);
      if(v>=22){active++;bands|=1<<(i/4);}
    }
    return hi>=2*lo&&active>=3&&Integer.bitCount(bands)>=2&&(bands&6)!=0;
  }
  private static Series sustainedPair(JsonNode a,JsonNode b){
    if(!ordered(a)||!ordered(b)||a.path("regions").size()!=16||b.path("regions").size()!=16
        ||Math.max(a.path("turns").asInt(),b.path("turns").asInt())<3)return null;
    if(tapping(a)&&tapping(b))return new Series(mean(a,b,"stepShoes"),mean(a,b,"idleShoes"),
        "同一镜头中两段鞋部局部往返，舞步强于站立或普通走路");
    if(focalMotion(a)&&focalMotion(b)){
      double retro=mean(a,b,"retroDancing"),still=mean(a,b,"retroStill");
      boolean supported=retro>still+.001||paired(a,"retroDancing","retroStill",.084,0)
          &&paired(b,"retroDancing","retroStill",.084,0)
          &&(paired(a,"retroDancing","retroStill",.084,.001)||paired(b,"retroDancing","retroStill",.084,.001));
      if(retro>.098&&supported&&mean(a,b,"dance")>.084&&mean(a,b,"perform")>.084&&
          paired(a,"retroDancing","retroStill",.084,-.001)&&paired(b,"retroDancing","retroStill",.084,-.001))
        return new Series(retro,still,"同镜头连续转动，舞步强于复古场景中的站姿表演");
      if(mean(a,b,"perform")>.099&&mean(a,b,"dance")>.085&&
          mean(a,b,"soleDancer")>mean(a,b,"soleStill")+.002&&
          mean(a,b,"showSteps")>mean(a,b,"showPose")+.005)
        return new Series(mean(a,b,"showSteps"),mean(a,b,"showPose"),"舞台主体局部多次转向，动作强于静态服饰展示");
    }
    if(!activeBands(a.path("regions"))||!activeBands(b.path("regions")))return null;
    double step=mean(a,b,"steps"),daily=mean(a,b,"dailyMove");
    if(paired(a,"openCrew","openIdle",.08,.001)&&paired(b,"openCrew","openIdle",.08,.001)
        &&mean(a,b,"streetDance")>.09&&step>daily+.004&&mean(a,b,"dance")>.06)
      return new Series(mean(a,b,"openCrew"),mean(a,b,"openIdle"),"街头表演中主体连续转向，多个区域活动，舞步强于日常活动");
    if((sustained(a)||sustained(b))&&mean(a,b,"turns")>=4&&mean(a,b,"joined")>.08&&mean(a,b,"dance")>.075&&
        mean(a,b,"joined")>mean(a,b,"unrelated")&&step>daily+.004)
      return new Series(mean(a,b,"joined"),mean(a,b,"unrelated"),"连续的群体运动和舞步，协同动作强于交谈");
    if(paired(a,"showSteps","showPose",.082,0)&&paired(b,"showSteps","showPose",.082,0)
        &&mean(a,b,"soleDancer")>mean(a,b,"soleStill")&&mean(a,b,"dance")>.088
        &&mean(a,b,"perform")>.09&&mean(a,b,"turns")>=4)
      return new Series(mean(a,b,"showSteps"),mean(a,b,"showPose"),"连续两段舞步和多次转向，表演动作强于摆姿");
    return null;
  }
  private static String routine(JsonNode a,JsonNode b){
    if((ordered(a)&&a.path("turns").asInt()>=2||ordered(b)&&b.path("turns").asInt()>=2)
        &&mean(a,b,"onStage")>.07&&mean(a,b,"fest")>mean(a,b,"crowd")+.008
        &&troupe(a)&&troupe(b))return "fest";
    if(!movingBody(a)||!movingBody(b)||Math.max(a.path("turns").asInt(),b.path("turns").asInt())<2||
       !paired(a,"steps","dailyMove",.060,.002)||!paired(b,"steps","dailyMove",.060,.002))return "";
    if(paired(a,"pairSpin","pairTalk",.077,.004)&&paired(b,"pairSpin","pairTalk",.077,.004))return "pairSpin";
    if(paired(a,"fest","crowd",.077,.008)&&paired(b,"fest","crowd",.077,.008)
        &&mean(a,b,"onStage")>=.066&&mean(a,b,"steps")>=.07)return "fest";
    // A solo fashion walk is a poor control for a group in formation.
    // Still require the same shot, local turns and two dance-vs-pose votes.
    if(!(a.path("several").asBoolean()&&b.path("several").asBoolean())
        &&mean(a,b,"rest")>mean(a,b,"dance")&&paired(a,"runwayWalk","inMotion",.086,.009)
        &&paired(b,"runwayWalk","inMotion",.086,.009))return "";
    if(paired(a,"pop","poseOnly",.076,-.004)&&paired(b,"pop","poseOnly",.076,-.004)
        &&mean(a,b,"dance")>=.081&&mean(a,b,"onStage")>=.066&&mean(a,b,"pop")>mean(a,b,"poseOnly")
        &&Math.max(a.path("turns").asInt(),b.path("turns").asInt())>=3)return "pop";
    return "";
  }
  // A wide or oblique shot can weaken the whole-frame pose score. Accumulate
  // evidence only when the same shot contains three coherent motion windows.
  private record Series(double score,double alternative,String why) {}
  // A solo performer can occupy only the centre two columns. Require a
  // stationary surround and activity on the same vertical path in all
  // three windows. Hands in an otherwise static portrait are insufficient.
  private static boolean solo(JsonNode m,boolean low){
    var grid=m.path("regions");
    int above=0,chest=0,hips=0,feet=0,edges=0;
    for(int i=0;i<16;i++){
      int level=grid.get(i).asInt();
      if(i%4==0||i%4==3)edges+=level;
      else if(i<4)above+=level;
      else if(i<8)chest+=level;
      else if(i<12)hips+=level;
      else feet+=level;
    }
    if(edges>30||feet<16||chest<20||hips<19)return false;
    if(low)return hips>=45&&feet>=30&&hips>above*3;
    return above+chest+hips>60&&m.path("onStage").asDouble()>m.path("stageControl").asDouble()+.005;
  }
  // In a vertical solo an occlusion can make a still pose outscore a
  // dance. Require sustained, localised activity along the same body axis.
  private static int dancingColumns(JsonNode m){
    if(m.path("several").asBoolean()||m.path("legView").asBoolean()||m.path("turns").asInt()<3||
        m.path("span").asInt()<1600||m.path("changes").asInt()<8||!m.has("stageStill")||
        !m.has("activity")||!m.has("wave")||m.path("perform").asDouble()<=m.path("stageStill").asDouble())return 0;
    var cells=m.path("regions");
    int mask=0;
    for(int i=0;i<4;i++){
      int top=cells.get(i+4).asInt(),middle=cells.get(i+8).asInt(),base=cells.get(i+12).asInt();
      int quiet=Math.min(cells.get((i+2)%4+4).asInt(),cells.get((i+2)%4+8).asInt());
      if(top>=80&&middle>=50&&base>=28&&quiet*3<middle)mask|=1<<i;
    }
    return mask;
  }
  private static Series repeated(JsonNode first,JsonNode mid,JsonNode last){
    if(first==null||!first.path("item").equals(last.path("item"))||mid.path("continuity").asDouble()<.80)return null;
    var a=first.path("motion");var b=mid.path("motion");var c=last.path("motion");
    long firstGap=mid.path("ms").asLong()-first.path("ms").asLong();
    if(firstGap<700||firstGap>3000||last.path("ms").asLong()-first.path("ms").asLong()<2200||
        !a.path("shot").equals(b.path("shot")))return null;
    int spread=0,body=0,turns=0,common=0xffff;
    boolean tracking=true,solo=true,floor=true;
    for(var m:List.of(a,b,c)){
      var cells=m.path("regions");
      if(!ordered(m)||cells.size()!=16||m.path("dance").asDouble()<m.path("rest").asDouble()-.014)return null;
      solo&=solo(m,false);
      floor&=solo(m,true);
      int across=0,active=0;
      for(int i=0;i<16;i++)if(cells.get(i).asInt()>=28){
        active|=1<<i;
        if(i>=4&&i<12)across|=1<<(i%4);
      }
      common&=active;
      if(Integer.bitCount(across)>=3)spread++;
      if(movingBody(m))body++;
      if(m.path("turns").asInt()>=2)turns++;
      tracking&=sustained(m)&&m.has("bodyX")&&m.path("arms").asInt()>=35&&
          Math.abs(diff(m,b,"bodyX"))<=20&&Math.abs(diff(m,b,"bodyY"))<=20;
    }
    double dance=average(a,b,c,"dance"),perform=average(a,b,c,"perform");
    if(turns<2||dance<=.07)return null;
    if(turns==3&&a.path("shot").asInt(-1)>=0&&dance>.085&&perform>.08&&
        mid.path("continuity").asDouble()>=.87&&last.path("continuity").asDouble()>=.87&&
        (dancingColumns(a)&dancingColumns(b)&dancingColumns(c))!=0){
      double still=average(a,b,c,"stageStill");
      if(perform>still+.003&&dance>average(a,b,c,"wave")+.009&&dance>average(a,b,c,"activity")+.012)
        return new Series(perform,still,"同一镜头三段均有上下联动与反复转向，表演依据强于原地摆姿和挥手");
    }
    double steps=average(a,b,c,"steps"),daily=average(a,b,c,"dailyMove");
    if(turns==3&&steps>daily+.004){
      double drill=average(a,b,c,"stepsLesson"),pose=average(a,b,c,"stageStill");
      if(solo&&drill>.093&&drill>pose+.004&&dance>.099&&perform>.098)
        return new Series(drill,pose,"同镜头三个时段都有上下连贯的转向和步伐，舞步强于静态摆姿");
      double routine=average(a,b,c,"floorRoutine"),control=average(a,b,c,"floorControl");
      // Floor routines have much weaker standing-step responses. In that
      // case require substantial travel and repeated centre reversals.
      if(floor&&routine>.058&&routine>control+.008&&(steps>.060||
          average(a,b,c,"path")>=55&&average(a,b,c,"turns")>=3))
        return new Series(routine,control,"同一区域持续低位转向，连续编排强于拉伸或静坐");
    }
    // A wide stage may occupy just one row. The same two active cells must
    // persist, with a quiet perimeter and two clear endpoints.
    if(Integer.bitCount(common&0xff0)>=2&&Integer.bitCount(common)<=4&&
        paired(a,"dance","rest",.095,.009)&&paired(c,"dance","rest",.095,.009)
        &&average(a,b,c,"steps")>average(a,b,c,"dailyMove")+.006&&perform>.09)
      return new Series(dance,average(a,b,c,"rest"),"同镜头两端可见舞步，中间活动区域连续");
    // A wide shot can concentrate an entire performer in one column.
    // In near-static shots, taking turns raising a hand can activate the
    // same cell repeatedly. Require independent evidence of steps there.
    if(turns==3&&(common&0xfff0)!=0&&Integer.bitCount(common)<=4&&perform>.10&&steps>daily+.006
        &&(Math.min(mid.path("continuity").asDouble(),last.path("continuity").asDouble())<.956
            ||average(a,b,c,"stepsLesson")>average(a,b,c,"stageStill")+.004)
        &&dance>average(a,b,c,"rest")+.006&&paired(a,"rehearse","activity",.075,.01)
        &&paired(b,"rehearse","activity",.075,.01)&&paired(c,"rehearse","activity",.075,.01))
      return new Series(dance,average(a,b,c,"rest"),"连续三段有相同活动区域且反复转向，排练和舞步强于日常活动");
    if(body<3)return null;
    if(tracking&&dance>.09&&perform>.09&&dance>average(a,b,c,"gesture")+.006
        &&movedArms(a,b)&&movedArms(b,c))
      return new Series(dance,average(a,b,c,"gesture"),"上身位置连贯，手臂相对位置连续变化，多个区域活动并反复转向");
    double rehearsal=average(a,b,c,"rehearse"),activity=average(a,b,c,"activity");
    if(turns==3&&spread>=2&&rehearsal>.06&&rehearsal>activity+.006
        &&average(a,b,c,"steps")>average(a,b,c,"dailyMove")+.003)
      return new Series(rehearsal,activity,"同一镜头三个时段持续转向，多处协同活动，排练与舞步依据均强于日常动作");
    return null;
  }
  private static boolean movedArms(JsonNode a,JsonNode b){
    return Math.abs(diff(a,b,"reachX"))+Math.abs(diff(a,b,"reachY"))>=7;
  }
  private static double average(JsonNode a,JsonNode b,JsonNode c,String key){
    return (a.path(key).asDouble()+b.path(key).asDouble()+c.path(key).asDouble())/3;
  }
  static ObjectNode decision(JsonNode frames){
    JsonNode earlier=null,previous=null,overlap=null;
    var best=json.createObjectNode();
    // Keep a representative for each actual performance, even if a more
    // specific movement wins the cover on another item or shot.
    var choices=new LinkedHashMap<String,ObjectNode>();
    for(var f:frames){
      var motion=f.path("motion");
      if(!f.path("track").asText().equals("frame")||!motion.has("dance")){overlap=earlier=previous=null;continue;}
      JsonNode nextEarlier=null,nextOverlap=null;
      if(previous!=null&&previous.path("item").equals(f.path("item"))){
        long start=previous.path("ms").asLong(),end=f.path("ms").asLong();
        boolean traced=end-start>3000&&end-start<=6000&&motion.path("shot").asLong(-1)>=0
            &&motion.path("activeFrom").asLong(Long.MAX_VALUE)<=start
            &&motion.path("activeTo").asLong(-1)>=end-440&&f.path("continuity").asDouble()>=.88
            &&ordered(motion)&&ordered(previous.path("motion"));
        if(end>start&&(end-start<=3000||traced)&&f.path("continuity").asDouble()>=.80
            &&motion.path("shot").equals(previous.path("motion").path("shot"))){
          // An extra close frame is helpful for continuity but cannot
          // replace the earlier, temporally distinct motion window.
          nextEarlier=end-start>=700?previous:earlier;
          if(end-start<700&&f.path("continuity").asDouble()>=.87)nextOverlap=previous;
          var before=previous.path("motion");
          // A fast straight pan can travel farther than a real change of
          // direction. Compare the two windows only after testing rhythm.
          boolean left=ordered(before),right=ordered(motion);
          boolean useRight=right&&(!left||sustained(motion)&&!sustained(before)||
              sustained(motion)==sustained(before)&&motion.path("path").asInt()>=before.path("path").asInt());
          var v=useRight?motion:before;
          double gesture=mean(before,motion,"gesture"),dance=mean(before,motion,"dance");
          double against=Math.max(mean(before,motion,"wave"),Math.max(mean(before,motion,"rest"),mean(before,motion,"hair")));
          boolean ordered=left||right;
          boolean apart=before.has("armSpan")&&motion.has("armSpan")&&Math.abs(diff(before,motion,"armSpan"))>=12
              &&mean(before,motion,"hands")>mean(before,motion,"ordinary")+.01;
          boolean body=before.has("x")&&motion.has("x")&&Math.abs(diff(before,motion,"x"))<20
              &&Math.abs(diff(before,motion,"y"))<22&&before.path("arms").asInt()>=40&&motion.path("arms").asInt()>=40;
          boolean upper=before.has("bodyX")&&motion.has("bodyX")&&
              Math.abs(diff(before,motion,"bodyX"))<24&&Math.abs(diff(before,motion,"bodyY"))<21&&
              before.path("arms").asInt()>=35&&motion.path("arms").asInt()>=35&&
              (apart||Math.abs(diff(before,motion,"reachX"))+Math.abs(diff(before,motion,"reachY"))>=6)&&
              mean(before,motion,"hands")>mean(before,motion,"ordinary")+.01;
          boolean hand=(upper||body&&(apart||Math.abs(diff(before,motion,"dx"))+Math.abs(diff(before,motion,"dy"))>=5))
              &&gesture>.083&&gesture>against+.009&&gesture>=dance-.012;
          boolean articulated=ordered&&end-start>=650&&motion.path("shot").asInt(-1)>=0
              &&f.path("continuity").asDouble()>=.86&&gesture>.083&&gesture>against+.006
              &&gesture>=dance-.012&&Landmarks250.articulated(before,motion);
          hand|=articulated;
          boolean rhythm=dance>.093&&dance>against+.012||
              dance>.09&&dance>against+.003&&mean(before,motion,"perform")>against+.006&&
              f.path("continuity").asDouble()<.956&&sustained(v);
          boolean feet=!hand&&!rhythm&&end-start>=1000&&dance>.093&&dance>against+.003
              &&mean(before,motion,"perform")>.10&&v.path("turns").asInt()>=2&&v.path("path").asInt()>=40
              &&footwork(before)&&footwork(motion);
          boolean group=!hand&&!rhythm&&!feet&&ordered&&end-start>=900&&v.path("turns").asInt()>=2&&
              mean(before,motion,"perform")>against+.008&&formation(before)&&formation(motion);
          String cue=!hand&&!rhythm&&!feet&&!group&&end-start>=800&&before.path("shot").asLong(-1)>=0?routine(before,motion):"";
          JsonNode middle=previous;
          Series series=null;
          if(!hand&&!rhythm&&!feet&&!group&&cue.isEmpty()&&end-start>=700&&before.path("shot").asLong(-1)>=0){
            series=repeated(earlier,middle,f);
            // Two adjacent probes can cover the same beat. Keep the first
            // as an alternative only inside an uninterrupted shot.
            if(series==null&&overlap!=null&&end-overlap.path("ms").asLong()<=3000&&
                f.path("continuity").asDouble()>=.87&&ordered(before)){
              series=repeated(earlier,overlap,f);
              if(series!=null){
                middle=overlap;
                if(!useRight)v=middle.path("motion");
              }
            }
          }
          boolean three=series!=null;
          if(!three&&!hand&&!rhythm&&!feet&&!group&&cue.isEmpty()&&end-start>=900&&motion.path("shot").asInt(-1)>=0)
            series=sustainedPair(before,motion);
          String label=hand?"手势舞":rhythm||feet||group||series!=null||!cue.isEmpty()?"舞蹈":"";
          double score=hand?gesture:group?mean(before,motion,"rehearse"):dance;
          if(group)against=Math.max(against,mean(before,motion,"activity"));
          if(!cue.isEmpty()){
            score=mean(before,motion,cue);
            against=mean(before,motion,switch(cue){case "pop"->"poseOnly";case "fest"->"crowd";default->"pairTalk";});
          }
          if(series!=null){
            if(three)start=earlier.path("ms").asLong();
            score=series.score;
            against=series.alternative;
          }
          if(ordered&&!label.isEmpty()){
            var result=json.createObjectNode().put("tag",label).put("cos",score).put("margin",score-against)
                .put("ms",start).put("end",end).put("slot",f.path("slot").asInt()).put("item",f.path("item").asLong())
                .put("model","SigLIP + motion").put("scope","连续动作")
                .put("startAnchor",(three?earlier:previous).path("anchor").asText()).put("endAnchor",f.path("anchor").asText());
            result.set("window",v);
            if(traced)result.put("continuousTo",motion.path("activeTo").asLong());
            if(!cue.isEmpty())result.put("basis","同镜头连续转向并有多处运动，"+switch(cue){
              case "pop"->"舞台编排强于站姿";case "fest"->"群体编排强于普通聚集";default->"双人舞步强于合影";});
            if(three)result.put("midAnchor",middle.path("anchor").asText());
            if(series!=null)result.put("basis",series.why);
            if(feet)result.put("basis","前后画面中部与下方均有局部活动，动作方向多次改变");
            if(articulated)result.put("model","SigLIP + Pose Lite").put("basis","同镜头连续活动，双腕相对肩部位置或手形发生变化，手势编排强于日常动作");
            if(group)result.put("basis","相邻画面中横向多处同步活动，动作多次转向，编排线索强于普通集体活动");
            String key=f.path("item").asText()+":"+v.path("shot").asText()+":"+label;
            choices.merge(key,result,(a,b)->a.path("cos").asDouble()>=b.path("cos").asDouble()?a:b);
            boolean priorHand="手势舞".equals(best.path("tag").asText());
            if(!best.has("tag")||hand&&!priorHand||hand==priorHand&&score>best.path("cos").asDouble())best=result;
          }else if(!best.has("tag")){
            best.put("why",!ordered?"未取得连续编排的运动依据":"普通手势、摆姿或其他动作不能确认舞蹈");
          }
        }
      }
      earlier=nextEarlier;overlap=nextOverlap;previous=f;
    }
    if(!choices.isEmpty())reviewPoses(frames,choices);
    for(var option:choices.values())if(option!=best)best.withArray("others").add(option);
    return best;
  }
  // Restrict the correction to the same continuous shot of the same item.
  // Static albums, a different performer after a cut and positive object
  // evidence (e.g. an actual meal) cannot inherit a motion decision.
  private static void reviewPoses(JsonNode frames,Map<String,ObjectNode> choices){
    for(var f:frames){
      if(!"frame".equals(f.path("track").asText())||!f.path("matches").isArray())continue;
      var m=f.path("motion");
      if(!m.has("shot"))continue;
      String key=f.path("item").asText()+":"+m.get("shot").asText()+":";
      if(!choices.containsKey(key+"舞蹈")&&!choices.containsKey(key+"手势舞"))continue;
      var list=f.path("matches").iterator();
      while(list.hasNext()){
        var hit=(ObjectNode)list.next();
        boolean pose=hit.path("poseOnly").asBoolean();
        if(!pose&&!hit.path("diningOnly").asBoolean())continue;
        list.remove();
        ((ObjectNode)f).withArray("decisions").add(hit.put("corrected",true).put("why",
            pose?"同段舞蹈已有连续动作，单个相似姿势不足以确认瑜伽":"同段有连续舞蹈，未见能独立确认的食物"));
      }
    }
  }
  static List<JsonNode> all(JsonNode primary){
    if(!primary.has("tag"))return List.of();
    var items=new ArrayList<JsonNode>();
    items.add(primary);
    primary.path("others").forEach(items::add);
    items.sort(Comparator.comparingInt(h->"手势舞".equals(h.path("tag").asText())?0:1));
    return items;
  }
  private static double mean(JsonNode a,JsonNode b,String key){return (a.path(key).asDouble()+b.path(key).asDouble())*.5;}
  private static int diff(JsonNode a,JsonNode b,String key){return a.path(key).asInt()-b.path(key).asInt();}
}
