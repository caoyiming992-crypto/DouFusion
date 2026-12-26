package com.hhst.dydownloader.library;

import android.content.Context;
import android.graphics.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.fasterxml.jackson.databind.node.*;
import com.hhst.dydownloader.db.*;
import com.hhst.dydownloader.model.CardType;
import io.flutter.plugin.common.MethodCall;
import java.io.*;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

public class Learning23Test {
  static final String TAG="偏好甲";
  Context c;AiLibrary ai;AiIndex db;int serial,calls;
  @Before public void setup()throws Exception{
    c=InstrumentationRegistry.getInstrumentation().getTargetContext();
    Assume.assumeTrue(c.getPackageName().endsWith(".dfai01lab"));
    ai=new AiLibrary(c){
      @Override ObjectNode send(ArrayNode frames,List<String> images,boolean adult,long epoch,long id,long gen)throws IOException{
        calls++;assertEquals(1,images.size());
        var batch=book().new Batch(frames,false);
        assertFalse(batch.keys.containsValue(TAG));
        var answer=Vision.json.createObjectNode().put("summary","synthetic");
        var code=batch.keys.entrySet().stream().filter(e->e.getValue().equals("眼镜")).findFirst().orElseThrow().getKey();
        answer.putArray("hits").addObject().put("tag",code).put("verdict","present").put("proof","visible").put("signal","other").put("subject","center")
          .put("continuity","unknown").put("basis","synthetic").put("evidenceKind","single").putArray("frames").add("f1");
        return batch.validate(answer);
      }
    };
    db=ai.index; ai.shared.edit().putBoolean("learn",true).commit();
  }
  long resource(int red,int green,int blue)throws Exception{
    int n=++serial;
    var file=new File(c.getFilesDir(),"fixture"+n+".png");
    Bitmap image=Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888);
    image.eraseColor(Color.rgb(red,green,blue));
    Canvas canvas=new Canvas(image);Paint paint=new Paint();paint.setColor(Color.WHITE);
    canvas.drawCircle(128,128,10+n%9,paint);
    try(var stream=new FileOutputStream(file)){assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,stream));}
    image.recycle();
    var r=new ResourceEntity();r.sourceKey="synthetic-"+n;r.text="w"+n;r.authorSecUserId="author"+n;r.type=CardType.PHOTO;r.mediaKind="image";r.createTime=System.currentTimeMillis();r.downloadPath=file.getAbsolutePath();r.sizeBytes=file.length();
    return db.db.resourceDao().insert(r);
  }
  long work(int red,int green,int blue)throws Exception{
    long id=resource(red,green,blue);int n=serial;
    db.db.runInTransaction(()->db.write(AiIndex.INSERT+"id=?",800+n,0,ai.provider,ai.model(),id));
    new AnalysisJob.Batch(ai,db.rows("SELECT * FROM ai_state WHERE work=?",id).get(0),0,()->{}).process();
    assertEquals(1,db.value("SELECT count(*) FROM ai_hit WHERE tag='眼镜' AND work=?",id));
    assertEquals(0,db.value("SELECT count(*) FROM ai_review WHERE work=? AND instr(payload,?)>0",id,TAG));
    return id;
  }
  void vote(long id,int vote,boolean judge)throws Exception{
    String msg=ai.post(new MethodCall("aiAction",Map.of("action","manual","key",TAG,"value",vote,"teach",true,"verify",judge)),List.of(id));
    assertTrue(msg,msg.contains("已记"));
  }
  long found(long work)throws Exception{
    var group=new SmartGroups(ai);
    long found=db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag=? AND frame='work:personal'",work,TAG);
    var args=new ArrayList<Object>();
    var sql=SmartGroups.scoped(group.prepare(Map.of("q",TAG)),group.aliases,args);
    assertEquals(found,db.value(sql+"SELECT count(*) FROM scope WHERE id="+work,args.toArray()));
    args.clear();
    sql=SmartGroups.scoped(group.prepare(group.rules.get(0)),group.aliases,args);
    assertEquals(found,db.value(sql+"SELECT count(*) FROM scope WHERE id="+work,args.toArray()));
    return found;
  }
  long suggestion(long id){return db.value("SELECT count(*) FROM df_prediction WHERE eligible=1 AND work=? AND tag=?",id,TAG);}
  @Test public void train()throws Exception{
    assertEquals("已创建，仅在本机学习",ai.post(new MethodCall("aiAction",Map.of("action","privateWord","key",TAG)),List.of()));
    assertEquals("",new SmartGroups(ai).edit(new MethodCall("group",Map.of("op","save","data",Map.of("name","Test","all",List.of(TAG))))));
    long x=work(100,90,110);assertEquals(0,found(x));assertEquals(0,suggestion(x));
    for(int n:new int[]{80,100,120}){
      long id=work(n,n,n);vote(id,1,false);vote(id,1,false);
    }
    for(int n:new int[]{190,212,236})vote(work(n,n,n),-1,false);
    int start=calls;
    var local=new Local23(ai);
    local.recalc(List.of(x),true,local.revision());
    assertEquals(1,suggestion(x));assertEquals(0,found(x));assertEquals(start,calls);
    long y=work(196,228,208);assertEquals(0,suggestion(y));assertEquals(0,found(y));
    vote(y,-1,true);
    for(int k=0;k<10;k++){
      long id=work(48+20*(k%5),k<5?58:126,84);
      assertEquals("suggestion "+k,1,suggestion(id));
      vote(id,1,true);
    }
    var status=local.validation(TAG);
    assertTrue(status.toString(),(boolean)status.get("pass"));
    assertEquals(0,found(work(84,74,120)));
    assertEquals("已更新",ai.post(new MethodCall("aiAction",Map.of("action","applyTag","key",TAG,"value",true)),List.of()));
    long z=work(79,103,128);
    assertEquals(1,suggestion(z));assertEquals(1,found(z));
    var group=new SmartGroups(ai);
    var people=(Map<?,?>)group.people(new MethodCall("creatorGroups",Map.of()));
    assertTrue(((List<?>)people.get("tags")).get(0) instanceof String);
    String ref="g:"+group.rules.get(0).get("id");
    ai.shared.edit().putString("shortcuts",Vision.json.writeValueAsString(Map.of("manual",true,"tiles",List.of(Map.of("ref",ref,"alias","first"),Map.of("ref","g:missing"))))).commit();
    shortcuts();
    c.getSharedPreferences("regression",0).edit().putLong("z",z).commit();
    System.out.println("DF23 L1-L4 base=0 near=1 far=0 validated="+status.get("good")+" negatives="+status.get("negative")+" off=0 on=1 search=1 group=1 extra=0");
  }
  @Test public void afterRestart()throws Exception{
    long z=c.getSharedPreferences("regression",0).getLong("z",0);
    assertTrue(z>0);assertEquals(1,found(z));shortcuts();serial=100;
    var local=new Local23(ai);
    var marked=new ArrayList<Long>();
    for(int n:new int[]{62,83,106,127,145}){
      long id=work(n,96,128);marked.add(id);vote(id,-1,false);
    }
    int start=calls;
    local.recalc(List.of(z),true,local.revision());assertEquals(0,found(z));
    local.undoBatch();assertEquals(1,found(z));assertEquals(1,suggestion(z));
    for(long id:marked)new AiReview(ai).undo(id);
    local.recalc(List.of(z),true,local.revision());assertEquals(1,found(z));
    var late=local.evaluate(z,Vision.json.readTree((String)db.rows("SELECT features FROM df_profile WHERE work=?",z).get(0).get("features")),false,false);
    vote(z,-1,false);
    db.db.runInTransaction(()->local.persist(z,late,ai.version(),0));
    assertEquals(0,db.value("SELECT count(*) FROM ai_hit h WHERE "+AiIndex.ACTIVE+" AND h.work=? AND h.tag=?",z,TAG));
    new AiReview(ai).undo(z);
    new AiReview(ai).preference("forget","");
    local.recalc(List.of(z),true,local.revision());
    assertEquals(0,found(z));assertEquals(0,suggestion(z));assertEquals(start,calls);
    assertTrue(db.value("SELECT count(*) FROM ai_hit WHERE manual=1 AND tag=?",TAG)>0);
    System.out.println("DF23 L5-L6 restart=1 negative=0 undo=1 clear=0 late=blocked extra=0");
  }
  void shortcuts()throws Exception{
    var home=new SmartGroups(ai).center(new MethodCall("groupCenter",Map.of("home",true,"scope",Map.of())));
    var tiles=(List<Map<String,Object>>)home.get("tiles");
    assertEquals("first",tiles.get(0).get("alias"));
    assertTrue(tiles.toString(),((Number)tiles.get(0).get("count")).longValue()>0);
    assertEquals(true,tiles.get(1).get("broken"));
  }
  void samples(Training23 t)throws Exception{
    ai.post(new MethodCall("aiAction",Map.of("action","privateWord","key",TAG)),List.of());
    try(var device=new Device231(ai)){
      for(int n=0;n<6;n++){
        long id=n<3?image231(n):n==3?image231(6):resource(40*n,28,50);
        // Drive the same enrollment action on both sides of an in-place update.
        assertEquals("已加入",ai.post(new MethodCall("aiAction",Map.of("action","enroll","value",false)),List.of(id)));
        assertEquals(1,db.value("SELECT count(*) FROM df_training WHERE work=? AND verify=0",id));
        assertEquals("",device.encode(id,()->{}));
        assertEquals("",t.page(id,()->{}).get("source"));
        vote(id,n<3?1:-1,false);
      }
    }
  }
  @Test public void offline()throws Exception{
    var t=new Training23(ai);samples(t);
    long x=image231(3);
    t.prepare(true);t.control(false);assertFalse(t.step(()->{}));
    t.prepare(true);while(t.step(()->{})){}
    assertEquals(1,suggestion(x));
    assertEquals(0,calls);assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    db.write("INSERT INTO ai_hit VALUES(?,?,0,100,0,'变装','f1','无前后服装明显变化')",x,x);
    db.manual(List.of(x),"变装",1);
    assertEquals(1,new Queue23(ai).audit());
    assertEquals(1,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='变装' AND manual=1",x));
    db.manual(List.of(x),"变装",0);
    db.seed(true,0,ai.provider,ai.model());
    assertEquals(1,db.value("SELECT count(*) FROM ai_state"));
    System.out.println("DF23 L offline suggestion=1 paused=1 paidExclusions=6 calls=0 charges=0");
  }
  void fill(int size){
    db.db.runInTransaction(()->{
      for(int n=(int)db.value("SELECT count(*) FROM resources");n<size;n++){
        var r=new ResourceEntity();r.sourceKey="test"+n;r.authorSecUserId="user"+n;r.text="w"+n;r.mediaKind="image";r.type=CardType.PHOTO;
        r.createTime=n+10;r.downloadPath="/synthetic/"+n;r.sizeBytes=1;r.isLeaf=true;
        db.db.resourceDao().insert(r);
      }
    });
  }
  @Test public void queue()throws Exception{
    fill(568);db.seed(true,0,ai.provider,ai.model());
    db.write("UPDATE ai_state SET status=CASE WHEN work=(SELECT min(work) FROM ai_state) THEN '完成' ELSE '旧队列待报价' END");
    var q=new Quote23(ai).quote(0,false,false,List.of());
    var ids=(List<Long>)q.get("ids");
    assertEquals(567,ids.size());assertTrue(((Number)q.get("cost")).doubleValue()>0);
    var queue=new Queue23(ai);
    for(int i=0;i<2;i++)queue.submit(ids.subList(0,10),1234,(String)q.get("params"));
    assertEquals(10,db.value("SELECT count(*) FROM df_order"));
    assertEquals(557,db.value("SELECT count(*) FROM ai_state WHERE status=?",Queue23.HELD));
    assertEquals(567,db.value("SELECT count(*) FROM library_works w WHERE "+AiIndex.QUOTABLE));
    assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    System.out.println("DF23 L quote=567 frames="+q.get("frames")+" cost="+q.get("cost")+" duplicate=0 held=557 charges=0");
  }
  @Test public void scale()throws Exception{
    var t=new Training23(ai);samples(t);
    long target=image231(3);
    try(var d=new Device231(ai)){d.encode(target,()->{});}
    var v=db.rows("SELECT features FROM df_profile WHERE work=?",target).get(0).get("features");
    for(int n:new int[]{568,5000}){
      fill(n);
      long before=db.value("PRAGMA page_count")*db.value("PRAGMA page_size");
      db.write("INSERT OR IGNORE INTO df_profile SELECT id,?,id,sourceKey,1,0,0 FROM resources",v.toString());
      long start=android.os.SystemClock.elapsedRealtime(),pss=android.os.Debug.getPss(),peak=pss;
      t.prepare(true);int steps=0;
      while(t.step(()->{}))if(++steps%20==0)peak=Math.max(peak,android.os.Debug.getPss());
      long elapsed=android.os.SystemClock.elapsedRealtime()-start;
      long bytes=db.value("PRAGMA page_count")*db.value("PRAGMA page_size")-before;
      assertEquals((long)n,t.status().get("checked"));
      assertEquals(n-6,db.value("SELECT count(*) FROM df_prediction WHERE eligible=1"));
      assertEquals(0,calls);assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
      System.out.println("DF23 L n="+n+" ms="+elapsed+" PSS_KiB_start="+pss+" peakSample="+peak+" database_delta="+bytes+" calls=0 charges=0");
    }
  }

  @Test public void budget231()throws Exception{
    fill(20);
    // Isolate scope and billing, with no stored key or possible cloud dispatch.
    var local=new AiLibrary(c){ @Override boolean enabled(){return true;} };
    String model=local.model();
    local.prefs.edit().putBoolean("paused",true).putString("batch","5").putString("day","10")
        .putString("month","100").putString("single","1").putString(model+".inRate","10")
        .putString(model+".cacheRate","1").putString(model+".outRate","36.875").commit();
    assertEquals(.30,Quote23.ceiling(1,local.rates(false)),0);
    var orders=new Order231(local);
    var twenty=new Order231.Scope("未处理","全部",20,false,Set.of());
    var q=orders.preview(twenty);
    assertEquals(16,q.get("can"));assertEquals(6.0,q.get("upper"));
    assertTrue(orders.submit(twenty,orders.select(twenty).ids(),(String)q.get("stamp")).contains("预算"));
    assertEquals(0,db.value("SELECT count(*) FROM df_consent"));
    var sixteen=new Order231.Scope("未处理","全部",16,false,Set.of());
    var pick=orders.select(sixteen);
    var gate=new java.util.concurrent.CountDownLatch(1);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try{
      java.util.concurrent.Callable<String> confirm=()->{
        gate.await();return orders.submit(sixteen,pick.ids(),pick.revision());
      };
      var one=pool.submit(confirm);var two=pool.submit(confirm);gate.countDown();
      assertTrue(one.get().startsWith("已加入")^two.get().startsWith("已加入"));
    }finally{pool.shutdownNow();}
    assertEquals(16,db.value("SELECT count(*) FROM df_order"));
    assertEquals(1,db.value("SELECT count(*) FROM df_consent"));
    assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    assertEquals(0,calls);
    System.out.println("DF231 LIMIT reserve=0.30 batch=5 day=10 month=100 quote=20 allowed=16 declinedFull=true simultaneous=2 orders=1 jobs=16 calls=0");
  }
  @Test public void cancelled231()throws Exception{
    fill(571);db.seed(true,0,ai.provider,ai.model());
    db.write("UPDATE ai_state SET status=CASE WHEN work<=566 THEN '已取消' WHEN work=571 THEN '部分完成' ELSE '完成' END");
    db.write("UPDATE ai_state SET checkpoint=? WHERE work=571","{\"missing\":[\"571:motion\"]}");
    ai.shared.edit().putBoolean("devicePause",true).commit();
    var orders=new Order231(ai);
    var scope=new Order231.Scope("上次取消","全部",20,true,Set.of());
    var cloud=new Order231.Scope("上次取消","全部",20,false,Set.of());
    assertEquals(566,(int)orders.select(cloud).counts().get("上次取消"));
    assertEquals(0,orders.select(new Order231.Scope("未处理","全部",0,true,Set.of())).ids().size());
    var q=orders.preview(scope);
    var ids=(List<Long>)q.get("ids");String stamp=(String)q.get("stamp");
    assertEquals(20,ids.size());assertEquals(566,(long)ids.get(0));assertEquals(547,(long)ids.get(19));
    assertEquals(0,db.value("SELECT count(*) FROM df_order"));
    var msg=orders.submit(scope,ids,stamp);
    assertTrue(msg,msg.startsWith("已加入"));
    assertTrue(orders.submit(scope,ids,stamp).contains("重新报价"));
    assertEquals(546,(int)orders.select(scope).counts().get("上次取消"));
    assertEquals(1,db.value("SELECT count(*) FROM df_consent"));assertEquals(20,db.value("SELECT count(*) FROM df_order"));
    assertEquals(4,db.value("SELECT count(*) FROM ai_state WHERE status='完成'"));
    assertEquals(1,db.value("SELECT count(*) FROM ai_state WHERE status='部分完成'"));
    var catalog=new Catalog231(ai);
    assertEquals(20,((List<?>)catalog.tasks(0,"进行中").get("items")).size());
    var held=java.util.stream.LongStream.rangeClosed(1,25).boxed().toList();
    var t=new Training23(ai);
    ai.post(new MethodCall("aiAction",Map.of("action","privateWord","key",TAG)),List.of());
    t.enroll(held,true);vote(1,1,true);
    assertEquals(25,db.value("SELECT count(*) FROM df_training WHERE verify=1"));
    for(int k=0;k<2;k++)ai.post(new MethodCall("aiAction",Map.of("action","convert231")),held);
    assertEquals(25,db.value("SELECT count(*) FROM df_training WHERE verify=0"));
    assertEquals(1,db.value("SELECT count(*) FROM ai_feedback WHERE learn=1 AND work=1"));
    assertEquals(1,db.value("SELECT count(*) FROM ai_hit WHERE manual=1 AND work=1"));
    assertFalse(catalog.events(0).isEmpty());assertFalse(((List<?>)catalog.catalog(1).get("words")).isEmpty());
    var both=new MethodCall("aiAction",Map.of("action","edit231","changes",Map.of("眼镜",1,"黑丝",-1)));
    ai.post(both,List.of(2L,3L));ai.post(both,List.of(2L,3L));
    assertEquals(4,db.value("SELECT count(*) FROM ai_feedback WHERE work IN(2,3)"));
    assertEquals(0,calls);assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    System.out.println("DF231 cancelled=566 picked=20 left=546 done=4 gaps=1 consent=1 verify->learn=25 retained=1 multiedit=4 charges=0");
  }
  long image231(int k)throws Exception{
    var file=new File(c.getFilesDir(),"test"+k+".jpg");
    try(var in=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("df231/"+file.getName());var out=new FileOutputStream(file)){in.transferTo(out);}
    var r=new ResourceEntity();r.sourceKey="offline-"+k;r.text="No caption";r.authorSecUserId="account"+k;r.type=CardType.PHOTO;r.mediaKind="image";r.createTime=System.currentTimeMillis();r.downloadPath=file.getAbsolutePath();r.sizeBytes=file.length();
    return db.db.resourceDao().insert(r);
  }
  double score231(long work){
    var scores=db.rows("SELECT score FROM df_prediction WHERE work=? AND tag=?",work,TAG);
    return scores.isEmpty()?0:((Number)scores.get(0).get("score")).doubleValue();
  }
  @Test public void titles231()throws Exception{
    long work=image231(0);
    db.write("UPDATE resources SET text=? WHERE id=?","#OOTD #黑丝袜 #过膝袜 #靴子 #手势舞 #足球 #松弛剪裁 #眼镜娘 #眼镜 #没有长发",work);
    assertTrue(Title231.set(c,true,false).startsWith("已开启"));
    assertEquals(0,db.value("SELECT count(*) FROM ai_hit"));
    assertTrue(Title231.set(c,true,true).contains("匹配 1"));
    assertEquals(6,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND frame='work:title'",work));
    var group=new SmartGroups(ai);
    for(boolean same:List.of(true,false)){
      var args=new ArrayList<Object>();
      var sql=SmartGroups.scoped(group.prepare(Map.of("all",List.of("手势舞","黑丝"),"same",same)),group.aliases,args);
      assertEquals(same?0:1,db.value(sql+"SELECT count(*) FROM scope",args.toArray()));
    }
    var catalog=new Catalog231(ai);
    assertTrue(((List<?>)catalog.catalog(work).get("topics")).contains("松弛剪裁"));
    catalog.save(new MethodCall("edit231",Map.of("changes",Map.of("松弛剪裁",1,"黑丝",-1))),List.of(work));
    long other=image231(2);
    db.write("UPDATE resources SET text=? WHERE id=?","一段松弛剪裁 #街拍",other);
    Title231.scan(c,ai.shared,false);Title231.scan(c,ai.shared,false);
    assertEquals(2,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND frame='work:title'",other));
    assertEquals(0,db.value("SELECT count(*) FROM ai_hit h WHERE work=? AND tag='黑丝' AND "+AiIndex.ACTIVE,work));
    Title231.set(c,false,false);
    assertEquals(0,db.value("SELECT count(*) FROM ai_hit WHERE frame='work:title'"));
    assertEquals(2,db.value("SELECT count(*) FROM ai_hit WHERE manual<>0"));
    assertEquals(0,calls);
    System.out.println("DF231 title hashtags=6 sameFrame=0 work=1 customNext=1 excluded=1 off=0 manual=2 calls=0");
  }

  long piece(long parent,String suffix,String kind,File file){
    var r=new ResourceEntity();r.parentId=parent;r.sourceKey="case231-"+suffix;r.text="synthetic";r.type=kind.equals("video")?CardType.VIDEO:kind.equals("image")?CardType.PHOTO:CardType.ALBUM;
    r.mediaKind=kind;r.createTime=System.currentTimeMillis();r.downloadPath=file.getAbsolutePath();r.sizeBytes=file.length();
    return db.db.resourceDao().insert(r);
  }
  @Test public void media231()throws Exception{
    var assets=InstrumentationRegistry.getInstrumentation().getContext().getAssets();
    File still=new File(c.getFilesDir(),"item.jpg"),motion=new File(c.getFilesDir(),"item.mp4"),both=new File(c.getFilesDir(),"pair.jpg"),gone=new File(c.getFilesDir(),"absent.mp4");
    try(var in=assets.open("df231/test1.jpg");var out=new FileOutputStream(still)){in.transferTo(out);}
    try(var in=assets.open("ai-motion-fixture.mp4");var out=new FileOutputStream(motion)){in.transferTo(out);}
    com.hhst.dydownloader.util.MotionPhotoWriter.write(still,motion,both);
    try(var device=new Device231(ai)){
      for(String kind:List.of("image","album","video","live","mixed","two","missing","combined","comment")){
        long id=piece(0,kind+(kind.equals("comment")?":comment:picture":""),switch(kind){case "two","combined","missing"->"live";case "comment"->"image";default->kind;},kind.equals("video")?motion:still);
        if(kind.equals("album")||kind.equals("mixed"))piece(id,kind+"#photo:1","image",still);
        if(kind.equals("album"))piece(id,kind+"#photo:2","image",still);
        if(Set.of("live","mixed","two","missing","combined").contains(kind)){
          for(int k=kind.equals("mixed")?2:1;k<=(Set.of("mixed","two").contains(kind)?2:1);k++){
            piece(id,kind+"#live:"+k,"image",kind.equals("missing")?gone:both);
            piece(id,kind+"#still-original:"+k,"image",kind.equals("combined")?gone:still);
            piece(id,kind+"#motion-original:"+k,"video",kind.equals("missing")||kind.equals("combined")?gone:motion);
          }
        }
        db.write(AiIndex.INSERT+"id=?",12345,0,Device231.LOCAL,Encoder231.MODEL,id);
        assertTrue(device.step(()->{}));
        var row=db.rows("SELECT status,summary FROM ai_state WHERE work=?",id).get(0);
        assertEquals(kind+" "+row,kind.equals("missing")?"部分完成":"完成",row.get("status"));
        int photos=0,movies=0;var anchors=new HashSet<String>();
        for(var f:Vision.json.readTree((String)db.rows("SELECT features FROM df_profile WHERE work=?",id).get(0).get("features")).path("vectors")){
          if(f.path("ms").asLong()<0)photos++;else movies++;
          assertTrue(anchors.add(f.path("slot").asInt()+"/"+f.path("ms").asLong()));
        }
        assertEquals(kind,kind.equals("video")?0:Set.of("album","mixed","two").contains(kind)?2:1,photos);
        assertEquals(kind,Set.of("video","live","mixed","two","combined").contains(kind),movies>0);
        if(photos>0)assertEquals(kind,photos,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='汽车' AND atMs=-1",id));
        System.out.println("DF231 media="+kind+" static="+photos+" frames="+movies+" status="+row.get("status")+" cloud="+calls);
      }
    }
    // A decodable but completely flat video is not a missing source.
    File flat=new File(c.getFilesDir(),"flat.mp4");
    try(var in=assets.open("thumbnail-fixture.mp4");var out=new FileOutputStream(flat)){in.transferTo(out);}
    long blankId=piece(0,"blank","video",flat);
    db.write(AiIndex.INSERT+"id=?",54321,0,Device231.LOCAL,Encoder231.MODEL,blankId);
    try(var device=new Device231(ai)){assertTrue(device.step(()->{}));}
    assertEquals(1,db.value("SELECT count(*) FROM ai_state WHERE work=? AND status='抽帧无有效画面'",blankId));
    System.out.println("DF231 verified flat video is not a missing file");
    var bitmap=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(Color.BLUE);
    try{AiFrames.analyzeImage(bitmap);fail("blank");}catch(IOException e){assertEquals("空白画面",e.getMessage());}
    assertEquals(0,calls);assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
  }

  @Test public void auto231()throws Exception{
    ai.shared.edit().putBoolean("deviceAuto",true).putLong("deviceSince",System.currentTimeMillis()).commit();
    long id=image231(3);
    AnalysisJob.afterSave(c);AnalysisJob.afterSave(c);
    for(int k=0;k<30&&db.value("SELECT count(*) FROM ai_state")==0;k++)Thread.sleep(80);
    assertEquals(1,db.value("SELECT count(*) FROM ai_state WHERE work=?",id));
    assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    System.out.println("DF231 queued="+db.value("SELECT count(*) FROM ai_state")+" signals=2 scheduled="+(c.getSystemService(android.app.job.JobScheduler.class).getPendingJob(Training23.JOB)!=null));
  }
  // A second process checks real persisted results after the Android test runner has detached.
  @Test public void autoRead231()throws Exception{
    long id=db.value("SELECT work FROM ai_state");
    assertEquals(db.rows("SELECT status FROM ai_state").toString(),1,db.value("SELECT count(*) FROM ai_state WHERE status='完成' AND work=?",id));
    assertEquals(1,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='汽车'",id));
    var scope=new Order231.Scope("本机已识别","全部",0,false,Set.of());
    assertEquals(List.of(id),new Order231(ai).select(scope).ids());
    db.manual(List.of(id),"汽车",-1);
    assertTrue(new Order231(ai).select(scope).ids().isEmpty());
    assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    System.out.println("DF231 auto=1 signals=2 works=1 queue=completed eligibleBefore=1 afterExclude=0 bills=0");
  }
  @Test public void real231()throws Exception{
    long[] ids=new long[7];long startMemory=android.os.Debug.getPss();
    ai.post(new MethodCall("aiAction",Map.of("action","privateWord","key",TAG)),List.of());
    assertEquals("",new SmartGroups(ai).edit(new MethodCall("group",Map.of("op","save","data",Map.of("name","Test","all",List.of(TAG))))));
    var local=new Local23(ai);
    try(var device=new Device231(ai)){
      for(int k:new int[]{0,1,2,6,3,4,5}){
        if(k==6)for(int n=0;n<3;n++)vote(ids[n],1,false);
        long id=ids[k]=image231(k);
        db.write(AiIndex.INSERT+"id=?",100+k,0,Device231.LOCAL,Encoder231.MODEL,id);
        long start=android.os.SystemClock.elapsedRealtime();
        assertTrue(device.step(()->{}));
        var state=db.rows("SELECT status,summary FROM ai_state WHERE work=?",id).get(0);
        System.out.println("DF231 V index="+k+" ms="+(android.os.SystemClock.elapsedRealtime()-start)+" PSS_KiB="+android.os.Debug.getPss()+" base="+startMemory+" "+state+" predicted="+score231(id));
        assertEquals(state.toString(),"完成",state.get("status"));
      }
    }
    long x=ids[3],far=ids[6];
    assertEquals(1,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='汽车'",x));
    assertEquals(0,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='汽车'",far));
    assertEquals(1,suggestion(x));assertEquals(0,suggestion(far));assertEquals(0,found(x));
    double before=score231(x);
    vote(ids[4],-1,false);vote(ids[5],-1,false);
    local.recalc(List.of(x),true,local.revision());
    double after=score231(x);assertTrue(after<before);assertEquals(0,suggestion(x));
    new AiReview(ai).undo(ids[4]);new AiReview(ai).undo(ids[5]);
    local.recalc(List.of(x),true,local.revision());assertEquals(1,suggestion(x));assertEquals(before,score231(x),.00001);
    assertEquals(0,calls);assertEquals(0,db.value("SELECT count(*) FROM ai_usage"));
    System.out.println("DF231 L before="+before+" negative="+after+" undo="+score231(x)+" far="+score231(far)+" calls=0 charges=0");
  }

  @Test public void concurrent231()throws Exception{
    long work=image231(1);
    var local=new okhttp3.OkHttpClient.Builder().retryOnConnectionFailure(false).build();
    try(var server=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){
      server.setSoTimeout(35000);
      var client=new AiLibrary(c,AiLibrary.DS){
        @Override boolean enabled(){return true;}
        @Override okhttp3.Call api(com.fasterxml.jackson.databind.JsonNode body){
          assertEquals("deepseek-flash",body.path("model").asText());
          assertTrue(body.toString().contains("data:image/jpeg;base64,"));
          return local.newCall(new okhttp3.Request.Builder().url("http://127.0.0.1:"+server.getLocalPort()+"/chat/completions")
              .post(okhttp3.RequestBody.create(body.toString(),okhttp3.MediaType.get("application/json"))).build());
        }
      };
      client.shared.edit().putBoolean("duo231",true).putString("provider",AiLibrary.DS).commit();
      var frames=Vision.json.createArrayNode();frames.addObject().put("id","f1").put("item",work).put("timeMs",-1).put("track","still").put("slot",0);
      var mapping=client.book().new Batch(frames,false);
      String id=mapping.keys.entrySet().stream().filter(e->e.getValue().equals("汽车")).findFirst().orElseThrow().getKey();
      var body=Vision.json.createObjectNode().put("summary","synthetic-vehicle");
      var hits=body.putArray("hits");
      hits.addObject().put("tag",id).put("basis","synthetic transport").put("subject","scene").put("continuity","unknown").put("signal","other").put("verdict","present").put("proof","visible").put("evidenceKind","single").putArray("frames").add("f1");
      hits.addObject().put("tag","not-in-batch");
      var payload=Vision.json.createObjectNode().put("model",Vision.FLASH);
      payload.putObject("usage").put("prompt_tokens",740).put("completion_tokens",106).put("prompt_cache_hit_tokens",180);
      payload.putArray("choices").addObject().put("finish_reason","stop").putObject("message").put("content","```json\n"+body+"\n```");
      var worker=new java.util.concurrent.FutureTask<Integer>(()->{
        try(var s=server.accept()){
          s.setSoTimeout(20000);
          var input=new BufferedReader(new InputStreamReader(s.getInputStream(),java.nio.charset.StandardCharsets.ISO_8859_1));
          int size=0;
          for(String line;(line=input.readLine())!=null&&!line.isEmpty();)if(line.toLowerCase(Locale.ROOT).startsWith("content-length:"))size=Integer.parseInt(line.substring(15).strip());
          assertTrue(size>0);
          for(int k=0;k<size;k++)if(input.read()==-1)throw new EOFException();
          long start=android.os.SystemClock.elapsedRealtime();
          Thread.sleep(6800);
          var output=s.getOutputStream();
          byte[] json=Vision.json.writeValueAsBytes(payload);
          output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "+json.length+"\r\nConnection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
          output.write(json);output.flush();
          System.out.println("DF231 REPLAY serverStart="+start+" serverEnd="+android.os.SystemClock.elapsedRealtime());
          return size;
        }
      });
      new Thread(worker).start();
      db.write(AiIndex.INSERT+"id=?",4321,0,client.provider,client.model(),work);
      db.write("UPDATE ai_state SET status='提取中' WHERE work=?",work);
      new AnalysisJob.Batch(client,db.rows("SELECT * FROM ai_state WHERE work=?",work).get(0),0,()->{}).process();
      assertTrue(worker.get()>0);
      assertEquals(1,db.value("SELECT count(*) FROM ai_usage WHERE pending=0 AND input=740 AND output=106 AND cached=180"));
      assertEquals(1,db.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='汽车'",work));
      var detail=Reply231.detail(client,work).get(0);
      assertTrue(detail.get("content").toString().contains("synthetic-vehicle"));
      assertTrue(detail.get("why").toString().contains("不在本批允许词表"));
      String safe=Reply231.export(client);
      assertFalse(safe.contains("汽车"));assertFalse(safe.contains("synthetic-vehicle"));assertFalse(safe.contains("base64"));
      String rec=(String)db.rows("SELECT trace FROM df_reply").get(0).get("trace");
      var times=(ObjectNode)Vision.json.readTree(rec);times.remove(List.of("decisions","localTags"));
      System.out.println("DF231 DUAL realSigLIP2_mockHTTP "+times);
      assertTrue(times.toString(),times.path("overlap").asLong()>0);
      assertEquals(1,db.value("SELECT count(*) FROM df_profile WHERE json_extract(features,'$.encoder')=?",Encoder231.MODEL));
    }finally{local.connectionPool().evictAll();}
  }
}
