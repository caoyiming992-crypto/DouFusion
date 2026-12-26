package com.hhst.dydownloader.library;

import android.content.*;
import android.graphics.*;
import android.os.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.db.*;
import com.hhst.dydownloader.model.CardType;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

public class PrivateLibraryTest {
  private Context c;
  private AiIndex idx;
  @Before public void isolate(){
    c=InstrumentationRegistry.getInstrumentation().getTargetContext();
    Assume.assumeTrue(c.getPackageName().endsWith(".dfai01lab"));
    idx=new AiIndex(AppDatabase.getDatabase(c));
  }
  ResourceEntity add(long parent,String marker,File f,boolean video){
    var r=new ResourceEntity();
    r.sourceKey="9300000000123"+marker;
    r.authorPublicId="labUser";r.authorNickname="离线测试";
    r.parentId=parent;r.type=video?CardType.VIDEO:CardType.PHOTO;r.isLeaf=parent!=0;
    r.createTime=System.currentTimeMillis();r.downloadPath=f.getAbsolutePath();
    r.sizeBytes=f.length();r.mediaKind=parent==0?"mixed":video?"video":"image";
    r.childrenNum=parent==0?2:0;
    r.id=idx.db.resourceDao().insert(r);return r;
  }
  private void runPreview() throws Exception{
    for(int n=0;n<50&&c.getSystemService(android.app.job.JobScheduler.class).getPendingJob(PreviewJob.ID)==null;n++)Thread.sleep(100);
    try(var fd=InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(
        "cmd jobscheduler run -f "+c.getPackageName()+" "+PreviewJob.ID);
        var in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){System.out.println(new String(in.readAllBytes()));}
  }
  @Test public void backfill()throws Exception{
    var p=PreviewJob.prefs(c);
    PreviewJob.command(c,"history",0);
    PreviewJob.command(c,"pause",1);
    assertTrue(p.getBoolean("previewPaused",false));
    PreviewJob.command(c,"pause",0);
    runPreview();
    for(int part=0;part<15&&p.getBoolean("backfill",false);part++){
      if(part>0&&part%5==0)runPreview();
      long before=p.getLong("previewCursor",0);
      for(int i=0;i<180&&p.getBoolean("backfill",false)&&p.getLong("previewCursor",0)<before+256;i++)Thread.sleep(80);
      System.out.println("DF_PREVIEW "+PreviewJob.settings(c));
    }
    assertFalse(p.getBoolean("backfill",false));
    assertTrue(idx.value("SELECT count(*) FROM preview_frames WHERE atMs=-1")>=2500);
  }
  @Test public void mislinked()throws Exception{
    PreviewJob.command(c,"mode",1);
    var still=new File(c.getFilesDir(),"alternate.jpg");
    byte[][] options=new byte[2][];
    for(int n=0;n<2;n++){
      var out=new ByteArrayOutputStream();
      var bitmap=Bitmap.createBitmap(144,256,Bitmap.Config.ARGB_8888);
      bitmap.eraseColor(n==0?Color.BLUE:Color.RED);
      assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,92,out));bitmap.recycle();
      options[n]=Arrays.copyOf(out.toByteArray(),8192);
    }
    Files.write(still.toPath(),options[0]);
    var root=add(0,"",still,false);
    var row=add(root.id,"#image:0",still,false);
    PreviewJob.save(c,row,-1,0,BitmapFactory.decodeFile(still.getAbsolutePath()),PreviewJob.prefs(c).getLong("previewEpoch",0));
    idx.manual(List.of(root.id),"蓝色",1);
    Files.delete(still.toPath());
    var cv=new ContentValues();cv.put("_display_name","relate-"+UUID.randomUUID()+".jpg");cv.put("mime_type","image/jpeg");
    var resolver=c.getContentResolver();
    var picked=resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
    try{
      try(var out=resolver.openOutputStream(picked)){out.write(options[1]);}
      String refused="";
      try{LibraryCopies.importPicked(c,row.id,picked);}catch(com.hhst.dydownloader.util.OriginalStore.Rejected expected){refused=expected.getMessage();}
      boolean accepted=LibraryCopies.copy(c,row)!=null;
      Save240Test.event("linkGuard","reason",refused,"wrong",accepted,"bytes",row.sizeBytes,"preserved",PreviewJob.read(c,row.id,-1)!=null);
      assertFalse(accepted);assertFalse(refused.isBlank());
      try(var out=resolver.openOutputStream(picked,"wt")){out.write(options[0]);}
      LibraryCopies.importPicked(c,row.id,picked);
      assertArrayEquals(options[0],Files.readAllBytes(LibraryCopies.copy(c,row).toPath()));
      assertNotNull(PreviewJob.read(c,row.id,-1));
      assertEquals(1,idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND manual=1 AND tag='蓝色'",root.id));
    }finally{resolver.delete(picked,null,null);}
  }
  @Test public void sampledOriginal()throws Exception{
    PreviewJob.command(c,"mode",1);
    var original=Save240Test.fixture(Save240Test.VIDEO);
    var rootDir=new File(c.getFilesDir(),"download-staging");
    assertTrue(rootDir.isDirectory()||rootDir.mkdirs());
    var stage=new File(rootDir,"verified.mp4");
    Files.write(stage.toPath(),original);
    var target=new File(c.getFilesDir(),"unavailable.mp4");
    var parent=add(0,"",target,true);
    var row=add(parent.id,"#video:0",target,true);
    idx.write("UPDATE resources SET sizeBytes=? WHERE id=?",original.length,row.id);
    var sample=LibraryCopies.sample(stage);
    PreviewJob.saved(c,Map.of(row.downloadPath,stage));
    runPreview();
    Recovery240Test.await("stored sample",()->idx.value("SELECT 1 FROM df_source_sample WHERE item=? AND sample=?",row.id,sample)==1);
    assertFalse(stage.exists());
    var cv=new ContentValues();cv.put("_display_name","source-"+UUID.randomUUID()+".mp4");cv.put("mime_type","video/mp4");
    var resolver=c.getContentResolver();
    var picked=resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,cv);
    try{
      var other=original.clone();other[other.length/2]^=1;
      try(var out=resolver.openOutputStream(picked)){out.write(other);}
      String rejected="";
      try{LibraryCopies.importPicked(c,row.id,picked);}catch(com.hhst.dydownloader.util.OriginalStore.Rejected bad){rejected=bad.getMessage();}
      assertTrue(rejected,rejected.contains("内容不符"));
      try(var out=resolver.openOutputStream(picked,"wt")){out.write(original);}
      LibraryCopies.importPicked(c,row.id,picked);
      var linked=LibraryCopies.copy(c,idx.db.resourceDao().getById(row.id));
      assertArrayEquals(original,Files.readAllBytes(linked.toPath()));
      PreviewJob.command(c,"clear",0);
      long stamps=idx.value("SELECT count(*) FROM df_source_sample");
      Save240Test.event("sourceGuard","rejected",rejected,"original",original.length,"retained",linked.length(),"afterClear",stamps);
      assertEquals(0,stamps);assertEquals(original.length,linked.length());
    }finally{resolver.delete(picked,null,null);}
  }
  @Test public void reparent()throws Exception{
    var still=new File(c.getFilesDir(),"alt.jpg");
    var old=add(0,"",still,false);var next=add(0,"9",still,false);
    var child=add(old.id,"#image:0",still,false);
    idx.manual(List.of(old.id),"蓝色",1);
    idx.write("INSERT INTO ai_hit VALUES(?,?,0,-1,0,'汽车','local:f1','old')",old.id,child.id);
    idx.write("INSERT INTO df_dry(batch,id,spec,signature,expires,total,stage,state,token) VALUES(55,'r','{}','before',1,2,'试运行','待确认','hold')");
    for(long key:List.of(old.id,next.id))idx.write("INSERT INTO df_dry_item VALUES(55,?,'v1','{\"ok\":true}','{\"result\":\"old\"}',0,'已试')",key);
    idx.write("UPDATE resources SET parentId=? WHERE id=?",next.id,child.id);
    var values=idx.rows("SELECT work,dirty,result,prior FROM df_dry_item");
    Save240Test.event("reparent","bound",values,"visible",idx.rows("SELECT work,tag FROM ai_hit"));
    assertEquals(2,idx.value("SELECT count(*) FROM df_dry_item WHERE result IS NULL AND dirty=1 AND json_extract(prior,'$.result')='{}'"));
    assertEquals(0,idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND manual=0",old.id));
    assertEquals(1,idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='蓝色' AND manual=1",old.id));
    assertEquals(2,idx.value("SELECT count(*) FROM df_media WHERE revision=1"));
  }
  @Test public void labPolicy(){
    var extra=InstrumentationRegistry.getArguments();
    var prefs=c.getSharedPreferences("ai_library_OpenAI",0);
    if("true".equals(extra.getString("enqueue"))){
      // Simulate an offline queue with no valid credential. This must never submit to the cloud.
      prefs.edit().putBoolean("enabled",true).putBoolean("background",false).putBoolean("auto",true)
          .putLong("since",System.currentTimeMillis()).putString("sealed","").commit();
    }else prefs.edit().clear().commit();
    assertEquals(0,idx.value("SELECT count(*) FROM ai_usage WHERE provider='OpenAI'"));
  }
  @Test public void prepareMovedMedia()throws Exception{
    PreviewJob.command(c,"mode",1);
    var prefs=AiLibrary.prefs(c);
    var oa=new AiLibrary(c,"OpenAI").prefs;var ds=new AiLibrary(c,"DeepSeek").prefs;
    String ephemeral=UUID.randomUUID().toString();
    AiKey.access(oa,false,ephemeral);
    AiKey.access(ds,true,ephemeral+"1");
    assertEquals(ephemeral+"1",AiKey.access(ds,true,null));
    assertNotEquals(ephemeral,oa.getString("sealed",""));
    AiKey.access(ds,true,"");
    assertEquals(ephemeral,AiKey.access(oa,false,null));
    var source=new File(c.getFilesDir(),"sample.mp4");
    var still=new File(c.getFilesDir(),"still.jpg");
    try(var stream=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("thumbnail-fixture.mp4")){
      Files.copy(stream,source.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    try(var out=new FileOutputStream(still)){
      var bitmap=Bitmap.createBitmap(960,540,Bitmap.Config.ARGB_8888);bitmap.eraseColor(Color.GREEN);
      var stroke=new Paint();stroke.setColor(Color.WHITE);new Canvas(bitmap).drawCircle(520,275,72,stroke);
      assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,96,out));bitmap.recycle();
    }
    var root=add(0,"",still,false);
    var image=add(root.id,"#photo:1",still,false);
    var movie=add(root.id,"#motion-original:2",source,true);
    var second=new File(c.getFilesDir(),"still2.jpg");
    Files.copy(still.toPath(),second.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    add(root.id,"#photo:2",second,false);
    idx.db.libraryDao().ensureFavorites();
    idx.db.libraryDao().addMemberships(1,List.of(root.id),12);
    idx.manual(List.of(root.id),"手动测试",1);
    var sources=AiFrames.sources(root,idx.db.resourceDao().getByParentId(root.id));
    assertEquals(2,sources.size());assertEquals(movie.id,sources.get(1).video().id);
    long then=SystemClock.elapsedRealtime();
    var sampled=new ArrayList<Long>();
    AiFrames.collect(new AiLibrary(c),root.id,"均衡",false,()->{},(r,slot,ms,track,bytes)->{
      assertTrue(bytes.length>0);sampled.add(ms);
    });
    // The original thumbnail fixture has constant luma on every frame.
    assertFalse(sampled.stream().anyMatch(t->t>=0));
    try(var stream=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("ai-motion-fixture.mp4")){
      Files.copy(stream,source.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    sampled.clear();
    then=SystemClock.elapsedRealtime();
    AiFrames.collect(new AiLibrary(c),root.id,"均衡",false,()->{},(r,slot,ms,track,bytes)->{
      assertTrue(bytes.length>0);
      if(ms>=0){
        assertEquals(movie.id,r.id);
        assertTrue(ms<2000);
        assertTrue(sampled.isEmpty()||ms>sampled.get(sampled.size()-1));
        sampled.add(ms);
      }
    });
    assertTrue("adaptive frames "+sampled,sampled.size()>=2&&sampled.size()<=5);
    System.out.println("EXTRACT "+sampled+" ms="+(SystemClock.elapsedRealtime()-then));
    var staging=new File(c.getFilesDir(),"download-staging/private-test");
    staging.mkdirs();
    Map<String,File> assets=new HashMap<>();
    for(var file:List.of(still,source,second)){
      File staged=new File(staging,file.getName());
      Files.copy(file.toPath(),staged.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      assets.put(file.getPath(),staged);
    }
    PreviewJob.saved(c,assets);
    for(var f:assets.values())assertFalse("private staging not transferred",f.exists());
    Files.copy(still.toPath(),new File(c.getFilesDir(),"moved.jpg").toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    assertTrue(still.delete());assertTrue(source.delete());assertTrue(second.delete());
    runPreview();
    for(int n=0;n<140&&PreviewJob.frames(c,movie).isEmpty();n++)Thread.sleep(100);
    assertNotNull("stage "+PreviewJob.settings(c)+" db "+idx.rows("SELECT item,atMs FROM preview_frames"),PreviewJob.read(c,image.id,-1));
    assertFalse("missing frames "+PreviewJob.settings(c),PreviewJob.frames(c,movie).isEmpty());
    assertTrue(PreviewJob.frames(c,movie).get(0).get("atMs") instanceof Long);
    idx.seed(true,0,"DeepSeek","deepseek-flash");
    assertEquals("manual work excluded from history",0,idx.value("SELECT count(*) FROM ai_state WHERE work=?",root.id));
    // Explicit opt-in for the manually tagged item, then exercise deduplication and recovery.
    idx.db.runInTransaction(()->idx.write(AiIndex.INSERT+"id=?",88,0,"DeepSeek","deepseek-flash",root.id));
    idx.seed(true,0,"OpenAI","gpt-6-luna");
    assertEquals(1,idx.value("SELECT count(*) FROM ai_state WHERE work=? AND provider='DeepSeek'",root.id));
    idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status='分析中' WHERE work=?",root.id));
    AnalysisJob.recover(idx);assertEquals(1,idx.value("SELECT count(*) FROM ai_state WHERE status=?",AiIndex.UNKNOWN));
    PreviewJob.command(c,"mode",2);
    assertEquals(2,PreviewJob.settings(c).get("mode"));
    PreviewJob.command(c,"mode",1);
    prefs.edit().putLong("image",image.id).putLong("root",root.id).commit();
  }
  // No transport reaches a remote host. Exercise the real encoder, parser, transaction and billing path.
  private void offlineBatch(long id)throws Exception{
    var ai=new AiLibrary(c,"DeepSeek"){
      @Override okhttp3.Call api(com.fasterxml.jackson.databind.JsonNode body){
        assertEquals("deepseek-flash",body.path("model").asText());
        assertTrue(body.at("/messages/1/content").size()>=7);
        assertTrue(body.toString().contains("data:image/jpeg;base64,/9j"));
        var http=Vision.client.newBuilder().addInterceptor(chain->{
          var output=Vision.json.createObjectNode();
          output.putObject("usage").put("prompt_tokens",100).put("prompt_cache_hit_tokens",12).put("completion_tokens",25);
          var sample=Vision.json.createObjectNode().put("summary","测试");
          var hits=sample.putArray("hits");
          var rules=book().new Batch(Vision.json.createArrayNode().add(Vision.json.createObjectNode().put("id","f1").put("track","preview")),false);
          for(String term:rules.keys.keySet().stream().limit(30).toList())
            hits.addObject().put("tag",term).put("basis","离线测试").put("verdict","present").put("proof","visible").put("signal","fabric").put("continuity","unknown").put("subject","center").put("evidenceKind","single").putArray("frames").add("f3");
          output.putArray("choices").addObject().put("finish_reason","stop").putObject("message").put("content",sample.toString());
          return new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
              .code(200).message("OK").body(okhttp3.ResponseBody.create(output.toString(),okhttp3.MediaType.get("application/json"))).build();
        }).build();
        return http.newCall(new okhttp3.Request.Builder().url("http://127.0.0.1/").build());
      }
    };
    ai.shared.edit().putString("provider","DeepSeek").commit();
    // Never install a valid key, never register automatic work.
    ai.prefs.edit().putBoolean("enabled",true).putString("sealed","").putBoolean("fromPreview",true).commit();
    try{
      idx.db.runInTransaction(()->idx.write("UPDATE ai_state SET status='提取中' WHERE work=?",id));
      new AnalysisJob.Batch(ai,idx.rows("SELECT * FROM ai_state WHERE work=?",id).get(0),0,()->{}).process();
      assertEquals(0,idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND manual=0",id));
      assertTrue(((List<?>)new AiReview(ai).detail(id).get("candidates")).size()>=30);
      assertEquals(1,idx.value("SELECT count(*) FROM ai_usage WHERE work=? AND cached=12 AND pending=0",id));
      assertEquals(1,idx.value("SELECT count(*) FROM ai_state WHERE work=? AND summary LIKE '预览补充%'",id));
    }finally{
      ai.prefs.edit().clear().commit();ai.shared.edit().remove("provider").commit();
    }
  }
  @Test public void createGroups()throws Exception{
    var ai=new AiLibrary(c);
    long root=ai.shared.getLong("root",0);
    assertTrue(root>0);
    assertEquals(2,idx.db.resourceDao().getById(root).childrenNum);
    assertTrue(idx.db.resourceDao().getById(root).downloadPath.endsWith("still.jpg"));
    assertEquals(1,idx.value("SELECT count(*) FROM ai_state WHERE work=?",root));
    var sg=new SmartGroups(ai);
    assertEquals(0,sg.rules.size());
    var id=List.of(root);
    idx.manual(id,"长发",1);
    idx.manual(id,"眼镜",1);
    idx.manual(id,"对镜拍",1);
    var rule=Map.of("name","镜头","all",List.of("眼镜娘","对镜拍"),"no",List.of("直播带货"));
    assertEquals("",sg.edit(req("save",rule)));
    assertFalse(sg.edit(req("save",rule)).isEmpty());
    assertEquals("",sg.edit(req("save",Map.of("name","发型","all",List.of("长发")))));
    var fav=sg.rules.get(1);
    assertEquals("",sg.edit(req("pin",fav)));
    assertEquals("",sg.edit(req("move",fav)));
    assertEquals("发型",sg.rules.get(0).get("name"));
    // A missing tag on a work with an unknown request outcome is not negative evidence.
    assertEquals(0,sg.preview(new io.flutter.plugin.common.MethodCall("groupPreview",rule)).get("count"));
    idx.write("UPDATE ai_state SET status='完成' WHERE work=?",root);
    var info=sg.center(new io.flutter.plugin.common.MethodCall("groupCenter",Map.of("scope",Map.of("favorite",true))));
    var list=(List<?>)info.get("rules");
    assertEquals(2,list.size());
    for(var row:list)assertEquals(1L,((Map<?,?>)row).get("count"));
    var after=sg.preview(new io.flutter.plugin.common.MethodCall("groupPreview",Map.of("rule",rule)));
    assertEquals(1L,after.get("count"));
    idx.manual(id,"直播带货",1);
    assertEquals(0,sg.preview(new io.flutter.plugin.common.MethodCall("groupPreview",rule)).get("count"));
    idx.manual(id,"直播带货",0);
    idx.write("UPDATE ai_state SET status=? WHERE work=?",AiIndex.UNKNOWN,root);
    for(var tag:List.of("长发","眼镜","对镜拍"))idx.manual(id,tag,0);
    var who=Map.of("key","DOUYIN:demo","data",Map.of("main","美食","tags",List.of("个人账号","健身")));
    assertEquals(true,sg.people(new io.flutter.plugin.common.MethodCall("creatorGroups",who)));
    assertTrue(sg.members("健身").contains("DOUYIN:demo"));
    assertEquals(0,idx.value("SELECT count(*) FROM ai_hit WHERE tag='健身'"));
  }
  private io.flutter.plugin.common.MethodCall req(String op,Map<?,?> data){
    return new io.flutter.plugin.common.MethodCall("groupEdit",Map.of("op",op,"data",data,"to",0));
  }
  @Test public void reopenGroups() throws Exception {
    var ai=new AiLibrary(c);var sg=new SmartGroups(ai);
    assertEquals("发型",sg.rules.get(0).get("name"));
    assertEquals(true,sg.rules.get(0).get("pinned"));
    assertTrue(sg.members("个人账号").contains("DOUYIN:demo"));
    var r=sg.rules.get(1);
    assertEquals(List.of("眼镜","对镜拍"),r.get("all"));
    r.put("name","新名称");
    assertEquals("",sg.edit(req("save",r)));
    assertEquals("新名称",new SmartGroups(ai).rules.get(1).get("name"));
    for(var entry:new ArrayList<>(sg.rules))assertEquals("",sg.edit(req("delete",entry)));
    assertTrue(new SmartGroups(ai).rules.isEmpty());
    assertEquals(1,idx.value("SELECT count(*) FROM ai_hit WHERE tag='手动测试'"));
    assertEquals(1,idx.value("SELECT count(*) FROM library_memberships WHERE collectionId=1"));
  }
  @Test public void verifyAfterRestart()throws Exception{
    var p=AiLibrary.prefs(c);
    long id=p.getLong("image",-1),root=p.getLong("root",-1);
    assertTrue(id>0);
    var oa=new AiLibrary(c,"OpenAI").prefs;
    assertTrue(AiKey.access(oa,false,null).length()>0);
    AiKey.access(oa,false,"");
    assertNotNull(PreviewJob.read(c,id,-1));
    var img=PreviewJob.read(c,id,-1);var decoded=BitmapFactory.decodeByteArray(img,0,img.length);
    assertEquals(16*decoded.getHeight(),9*decoded.getWidth());
    assertTrue(idx.db.libraryDao().memberships(root).contains(1L));
    assertEquals("手动测试",idx.evidence(root).get(0).get("tag"));
    assertEquals("labUser",idx.db.resourceDao().getById(root).authorPublicId);
    offlineBatch(root);
    var cv=new ContentValues();
    cv.put("_display_name","dfai01-"+UUID.randomUUID()+".jpg");
    cv.put("mime_type","image/jpeg");
    var resolver=c.getContentResolver();
    var picked=resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
    try{
      try(var out=resolver.openOutputStream(picked)){Files.copy(new File(c.getFilesDir(),"moved.jpg").toPath(),out);}
      LibraryCopies.importPicked(c,id,picked);
    }finally{resolver.delete(picked,null,null);}
    assertTrue(LibraryCopies.copy(c,idx.db.resourceDao().getById(id)).isFile());
    Context denied=new ContextWrapper(c){
      @Override public ContentResolver getContentResolver(){throw new SecurityException("test denied");}
    };
    assertFalse(com.hhst.dydownloader.util.StorageReferenceUtils.exists(denied,picked.toString()));
    assertFalse(com.hhst.dydownloader.util.StorageReferenceUtils.exists(c,picked.toString()));
    assertNotNull(PreviewJob.read(c,id,-1));
    assertTrue(PreviewJob.frames(c,idx.db.resourceDao().getById(id)).size()>0);
    assertEquals(0,idx.value("SELECT count(*) FROM ai_hit WHERE work=? AND tag='眼镜'",root));
    PreviewJob.command(c,"mode",0);assertNotNull(PreviewJob.read(c,id,-1));
    PreviewJob.command(c,"clear",0);assertNull(PreviewJob.read(c,id,-1));
    assertNotNull(idx.db.resourceDao().getById(root));
    assertTrue(LibraryCopies.copy(c,idx.db.resourceDao().getById(id)).isFile());
    idx.db.resourceDao().deleteWork(root);
    assertTrue(idx.evidence(root).isEmpty());
    PreviewJob.command(c,"mode",1);
  }
}
