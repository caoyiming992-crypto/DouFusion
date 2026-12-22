package com.hhst.dydownloader.library;
import java.sql.*;
import java.lang.reflect.Proxy;
import java.util.*;
import androidx.sqlite.db.*;
import androidx.room.*;
import com.hhst.dydownloader.db.*;
import io.flutter.plugin.common.MethodCall;
import static com.hhst.dydownloader.library.Vision.*;
/** Host test only. Runs actual migration and query templates against SQLite, no Android stubs for SQL. */
public class VisionDatabase {
 static Connection db;
 static Set<String> ids(Map<String,Object> m)throws Exception{
   var sql=AiIndex.filter(new MethodCall("works",m),0,json.createObjectNode().put("镜框","眼镜").put("眼镜娘","眼镜"));
   var params=new Object[sql.getArgCount()];
   sql.bindTo((SupportSQLiteProgram)Proxy.newProxyInstance(VisionDatabase.class.getClassLoader(),new Class<?>[]{SupportSQLiteProgram.class},
    (p,method,a)->{params[(int)a[0]-1]=a[1];return null;}));
   var result=new TreeSet<String>();
   try(var stmt=db.prepareStatement(sql.getSql())){
     for(int i=0;i<params.length;i++)stmt.setObject(i+1,params[i]);
     try(var r=stmt.executeQuery()){while(r.next())check(result.add(r.getString("text")));}
   }
   return result;
 }
 static void contract(Statement st,com.fasterxml.jackson.databind.JsonNode data)throws Exception{
   st.execute("DELETE FROM resources");
   st.execute("DELETE FROM library_memberships");
   var insert=db.prepareStatement("INSERT INTO ai_hit VALUES(?,?,?,?,?,?,?,'test')");
   var works=data.path("work_anchors");
   for(int id=1;id<=works.size();id++){
     st.execute("INSERT INTO resources(id,text) VALUES("+id+",'"+id+"')");
     if(id!=6)st.execute("INSERT INTO ai_state VALUES("+id+",1,0,0,0,'OpenAI','test','完成','','','')");
     for(var f:works.path(""+id)){
       String item=f.get(0).asText();
       for(var tag:f.get(4)){
         insert.setLong(1,id);insert.setLong(2,id*10L+(item.equals("a")?1:2));insert.setInt(3,0);insert.setInt(4,f.get(3).asInt());
         insert.setInt(5,0);insert.setString(6,tag.asText());insert.setString(7,item+":"+f.get(1).asText()+":"+f.get(2).asText());
         insert.executeUpdate();
       }
     }
   }
   insert.close();
   st.execute("INSERT INTO ai_hit VALUES(4,4,0,-1,1,'白衬衫','*','test'),(7,7,0,-1,-1,'眼镜','*','test')");
   int n=0;
   for(var q:data.path("queries")){
     var args=new HashMap<String,Object>();
     for(String key:List.of("all","any","exclude","sameFrame"))
       if(q.has(key))args.put(switch(key){case "exclude"->"no";case "sameFrame"->"same";default->key;},json.convertValue(q.get(key),Object.class));
     var expected=new TreeSet<String>();q.get("ids").forEach(x->expected.add(x.asText()));
     var actual=ids(args);
     System.out.println("T05 "+(++n)+" expected="+expected+" actual="+actual);
     check(actual.equals(expected));
   }
   check(n==7);
 }
 static void cases(Statement st)throws Exception{
   var data=json.readTree(new java.io.File("app/src/test/resources/dfai/cases.json"));
   var aliases=data.get("aliases");int id=0;
   st.execute("DELETE FROM library_memberships");
   for(var w:data.get("works")){
     ++id;
     String k=w.get("type").asText();
     st.execute("INSERT INTO resources(id,text,mediaKind,createTime) VALUES("+id+",'"+w.get("id").asText()+"','"+(k.equals("photo")?"image":k)+"',"+System.currentTimeMillis()+")");
     if(!w.path("locked").asBoolean())st.execute("INSERT INTO library_memberships VALUES(77,"+id+")");
     if(!w.path("available").asBoolean())check(id==3);
     int slot=0;
     for(var frame:w.get("frames")){
       ++slot;
       for(var t:frame){
         var tag=aliases.path(t.asText()).asText(t.asText());
         st.execute("INSERT INTO ai_hit VALUES("+id+","+id+","+slot+",0,0,'"+tag+"','f"+slot+"','test')");
       }
     }
     if(!w.has("state"))st.execute("INSERT INTO ai_state VALUES("+id+",1,0,0,0,'OpenAI','test','完成','','','')");
   }
   int n=0,fail=0;
   for(var q:data.get("queries")){
     var args=new HashMap<String,Object>();args.put("collection",77);
     for(var key:List.of("all","any","exclude","state","type","sameFrame","available"))
       if(q.has(key))args.put(switch(key){case "exclude"->"no";case "sameFrame"->"same";case "type"->"kind";default->key;},json.convertValue(q.get(key),Object.class));
     if(q.has("available"))args.put("_missing",List.of(3L));
     var expected=new TreeSet<>(json.convertValue(q.get("expected"),List.class));
     var actual=ids(args);if(!actual.equals(expected))fail++;
     System.out.println("G01-"+(++n)+" "+actual+" expected "+expected);
   }
   check(n==9&&fail==0);
   var scope=Map.<String,Object>of("collection",77,"all",List.of("眼镜","穿搭"),"same",true);
   st.execute("INSERT INTO library_memberships VALUES(77,6)");
   check(ids(scope).equals(Set.of("A","C","F")));
   st.execute("DELETE FROM library_memberships WHERE workId=6");
   st.execute("INSERT INTO library_memberships VALUES(1,1)");
   check(ids(Map.of("favorite",true,"rule",scope)).equals(Set.of("A")));
   st.execute("DELETE FROM library_memberships WHERE collectionId=1");
   check(ids(Map.of("favorite",true,"rule",scope)).isEmpty());
   st.execute("INSERT INTO ai_hit VALUES(1,1,0,-1,-1,'眼镜','*','manual')");
   st.execute("INSERT OR REPLACE INTO ai_hit VALUES(1,1,1,0,0,'眼镜','f1','reanalyzed')");
   check(ids(scope).equals(Set.of("C")));
   st.execute("DELETE FROM resources WHERE id=3");
   check(ids(scope).isEmpty());
   st.execute("DELETE FROM resources");
   System.out.println("PASS membership scope / manual override / deletion");
 }
 static void added(Statement st)throws Exception{
   var file=new java.io.File("app/src/main/assets/dfai");
   var ref=json.readTree(new java.io.File(file,"vocabulary.json"));
   check(ref.path("主分组").size()==9&&ref.path("标签").size()==56);
   var words=extend((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(new java.io.File(file,"tags.json")),ref);
   var safe=terms(words,false);
   check(!safe.has("限制展示")&&!safe.has("不可见")&&!safe.has("官方账号")&&!safe.has("很久没更新"));
   var rule=new HashMap<String,Object>();rule.put("all",List.of("眼镜娘","眼镜","对镜拍"));rule.put("no",List.of("直播带货"));
   SmartGroups.normalize(rule,words.path("别名"));
   check(rule.get("all").equals(List.of("眼镜","对镜拍")));
   try{SmartGroups.normalize(new HashMap<>(Map.of("all",List.of("眼镜娘"),"no",List.of("眼镜"))),words.path("别名"));throw new AssertionError();}
   catch(IllegalArgumentException expected){check(expected.getMessage().contains("冲突"));}
   for(int n=1;n<=3;n++){
     st.execute("INSERT INTO resources(id,text,mediaKind,createTime) VALUES("+n+",'"+(char)(64+n)+"','video',"+System.currentTimeMillis()+")");
     st.execute("INSERT INTO ai_state VALUES("+n+",1,0,0,0,'OpenAI','test','完成','','','')");
     st.execute("INSERT INTO ai_hit VALUES("+n+","+n+",0,100,0,'眼镜','f1','眼镜')");
     st.execute("INSERT INTO ai_hit VALUES("+n+","+n+",0,"+(n==2?200:100)+",0,'对镜拍','f"+(n==2?2:1)+"','对镜拍')");
   }
   st.execute("INSERT INTO ai_hit VALUES(1,1,0,100,0,'长发','f1','长发'),(3,3,0,200,0,'直播带货','f2','直播带货')");
   check(ids(rule).equals(Set.of("A","B")));
   rule.put("same",true);
   check(ids(rule).equals(Set.of("A")));
   check(ids(Map.of("no",List.of("直播带货"))).equals(Set.of("A","B")));
   var params=new ArrayList<Object>();
   var sql=SmartGroups.scoped(new MethodCall("works",rule),words.path("别名"),params);
   check(query(sql+"SELECT count(*) FROM scope",params.toArray())==1);
   check(query(sql+"SELECT CAST(substr(max(printf('%020d:%020d',savedAt,id)),22) AS INTEGER) FROM scope",params.toArray())==1);
   check(query("SELECT count(*) FROM ("+sql+SmartGroups.TAGS+")",params.toArray())==3);
   var day=java.time.LocalDate.of(2026,12,25);var zone=java.time.ZoneId.of("Asia/Shanghai");
   var before=AiIndex.since(7,day,zone);var after=AiIndex.since(7,day.plusDays(1),zone);
   st.execute("UPDATE resources SET createTime="+before+" WHERE id=1");
   check(ids(Map.of("since",before)).contains("A")&&!ids(Map.of("since",after)).contains("A"));
   System.out.println("PASS ADD A+B / A / exclude only / alias conflict / scoped count cover and tags / midnight");
   st.execute("DELETE FROM resources");
   st.execute("INSERT INTO resources(id,text,mediaKind) VALUES(41,'multi','video')");
   var sample=json.createObjectNode().put("summary","synthetic");
   var hits=sample.putArray("hits");
   for(int n=0;n<30;n++){String term="标签"+n;safe.put(term,"test");hits.addObject().put("tag",term).put("basis","visible").putArray("frames").add("f1");}
   hits.add(hits.get(0).deepCopy());
   var rows=parse(json.readTree(sample.toString()),json.readTree(new java.io.File("app/src/test/resources/dfai/frames.json")).get("frames"),safe);
   check(rows.size()==30);
   try(var ins=db.prepareStatement("INSERT OR IGNORE INTO ai_hit VALUES(41,41,0,?,0,?,?,?)")){
     for(int pass=0;pass<2;pass++){
       st.execute("DELETE FROM ai_hit WHERE work=41 AND manual=0");
       for(var h:rows){ins.setLong(1,h.get("timeMs").asLong());ins.setString(2,h.get("tag").asText());ins.setString(3,h.get("id").asText());ins.setString(4,h.get("basis").asText());ins.executeUpdate();}
       if(pass==0){
         check(query("SELECT count(*) FROM ai_hit")==30);
         var tmp=java.nio.file.Files.createTempFile("df22-",".sqlite");
         try{
           st.execute("VACUUM INTO '"+tmp.toString().replace("'","''")+"'");
           try(var disk=DriverManager.getConnection("jdbc:sqlite:"+tmp);var read=disk.createStatement();var rs=read.executeQuery("SELECT count(DISTINCT tag) FROM ai_hit WHERE work=41 AND atMs=2000")){
             check(rs.next()&&rs.getInt(1)==30);
           }
         }finally{java.nio.file.Files.deleteIfExists(tmp);}
         st.execute("INSERT INTO ai_hit VALUES(41,41,0,-1,-1,'标签0','*','removed'),(41,41,0,-1,1,'人工','*','added')");
       }
     }
   }
   check(ids(Map.of("all",List.of("标签0"))).isEmpty());
   check(ids(Map.of("all",List.of("标签1","人工"))).equals(Set.of("multi")));
   check(ids(Map.of("all",List.of("标签2","人工"),"same",true)).isEmpty());
   check(ids(Map.of("any",List.of("标签2","标签1","人工"))).equals(Set.of("multi")));
   check(query("SELECT count(*) FROM resources")==1);
   System.out.println("PASS ADD 30 tags + duplicate / reopen SQLite / manual add & block survive reanalysis / evidence / multi-group one work");
 }
 static void bench(Statement st)throws Exception{
   for(int size:new int[]{544,5000}){
     st.execute("DELETE FROM resources");
     st.execute("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<"+size+") INSERT INTO resources(id,text,mediaKind,authorSecUserId) SELECT n,'W'||n,'video',n%98 FROM seq");
     st.execute("INSERT INTO ai_hit SELECT id,id,0,0,0,'眼镜','f1','test' FROM resources WHERE id%2=0");
     for(String k:List.of("page","same","tags","center13")){
       var timings=new ArrayList<Long>();
       for(int i=0;i<8;i++){
         long begin=System.nanoTime();
         if(k.equals("center13")){
           var aliases=json.createObjectNode();
           var args=new ArrayList<Object>();
           String p=SmartGroups.scoped(new MethodCall("works",Map.of()),aliases,args);
           check(query("SELECT count FROM ("+p+SmartGroups.TAGS+") WHERE tag='眼镜'",args.toArray())==size/2);
           int scanned=0;
           for(int start=0;start<13;start+=SmartGroups.BATCH){
             var batch=new ArrayList<MethodCall>();
             for(int j=start;j<Math.min(13,start+SmartGroups.BATCH);j++)
               batch.add(new MethodCall("works",Map.of("all",List.of(j%2==0?"眼镜":"旅行"))));
             var params=new ArrayList<>(args);
             try(var ps=db.prepareStatement(SmartGroups.stats(p,batch,aliases,params))){
               for(int j=0;j<params.size();j++)ps.setObject(j+1,params.get(j));
               try(var rs=ps.executeQuery()){
                 while(rs.next()){
                   check(rs.getInt("count")==(scanned%2==0?size/2:0));
                   check(rs.getInt("cover")==(scanned%2==0?size:0));
                   scanned++;
                 }
               }
             }
           }
           check(scanned==13);
         }else if(k.equals("tags"))check(query("SELECT count(DISTINCT h.work) FROM ai_hit h WHERE "+AiIndex.ACTIVE+" AND tag='眼镜'")==size/2);
         else check(ids(k.equals("same")?Map.of("all",List.of("眼镜"),"same",true):Map.of()).size()==40);
         if(i!=0)timings.add((System.nanoTime()-begin)/1000);
       }
       Collections.sort(timings);System.out.println(size+" "+k+" median_us="+timings.get(3)+" samples="+timings);
     }
   }
   st.execute("DELETE FROM resources");
 }

 static void check(boolean ok){if(!ok)throw new AssertionError();}
 static long query(String sql,Object...args)throws Exception{
   try(var st=db.prepareStatement(sql)){
     for(int i=0;i<args.length;i++)st.setObject(i+1,args[i]);
     try(var rs=st.executeQuery()){return rs.next()?rs.getLong(1):0;}
   }
 }
 static void search(String q,List<String> all,List<String> any,List<String> no,boolean same,int count)throws Exception{
   var call=new MethodCall("works",Map.of("q",q,"all",all,"any",any,"no",no,"same",same));
   var sql=AiIndex.filter(call,0,json.createObjectNode().put("眼镜娘","眼镜"));
   var params=new Object[sql.getArgCount()];
   sql.bindTo((SupportSQLiteProgram)Proxy.newProxyInstance(VisionDatabase.class.getClassLoader(),new Class<?>[]{SupportSQLiteProgram.class},
    (p,m,a)->{params[(int)a[0]-1]=a[1];return null;}));
   long result=query("SELECT count(*) FROM ("+sql.getSql()+")",params);
   if(result!=count)throw new AssertionError(q+all+" count "+result+" expected "+count);
 }
 public static void main(String[] args)throws Exception{
   try(var conn=DriverManager.getConnection("jdbc:sqlite::memory:");var st=conn.createStatement()){
     db=conn;
     st.execute("PRAGMA foreign_keys=ON");
     st.execute("CREATE TABLE resources(id INTEGER PRIMARY KEY,parentId INTEGER DEFAULT 0,platform TEXT DEFAULT 'DOUYIN',sourceKey TEXT,text TEXT,authorNickname TEXT,authorSecUserId TEXT,avatar TEXT,downloadPath TEXT DEFAULT 'test',sizeBytes INTEGER,publishedAt INTEGER,childrenNum INTEGER DEFAULT 1,firstDownloadedAt INTEGER,createTime INTEGER DEFAULT 7,mediaKind TEXT,type TEXT DEFAULT 'VIDEO',isLeaf INTEGER,authorPublicId TEXT)");
     st.execute("CREATE TABLE library_memberships(collectionId INTEGER,workId INTEGER)");
     st.execute("INSERT INTO resources(id,authorPublicId) VALUES(1,'Me88')");
     st.execute("INSERT INTO library_memberships VALUES(99,1)");
     var view=LibraryWork.class.getDeclaredField("SELECT");view.setAccessible(true);
     st.execute("CREATE VIEW library_works AS "+view.get(null));
     var real=(SupportSQLiteDatabase)Proxy.newProxyInstance(VisionDatabase.class.getClassLoader(),new Class<?>[]{SupportSQLiteDatabase.class},
        (p,m,a)->{if(!m.getName().equals("execSQL"))throw new AssertionError(); st.execute((String)a[0]);return null;});
     var field=AppDatabase.class.getDeclaredField("MIGRATION_13_14");field.setAccessible(true);
     ((androidx.room.migration.Migration)field.get(null)).migrate(real);
     field=AppDatabase.class.getDeclaredField("MIGRATION_14_15");field.setAccessible(true);
     ((androidx.room.migration.Migration)field.get(null)).migrate(real);
     field=AppDatabase.class.getDeclaredField("MIGRATION_15_16");field.setAccessible(true);
     st.execute("INSERT INTO ai_hit VALUES(1,1,1,0,0,'跳舞','f1','old')");
     ((androidx.room.migration.Migration)field.get(null)).migrate(real);
     check(query("SELECT count(*) FROM ai_hit WHERE tag='舞蹈'")==1);
     field=AppDatabase.class.getDeclaredField("MIGRATION_16_17");field.setAccessible(true);
     ((androidx.room.migration.Migration)field.get(null)).migrate(real);
     check(query("SELECT count(*) FROM df_alias_log WHERE original='跳舞'")==1);
     st.execute("DELETE FROM ai_hit");
     field=AppDatabase.class.getDeclaredField("AI_INVALIDATION");field.setAccessible(true);
     ((RoomDatabase.Callback)field.get(null)).onOpen(real);
     check(query("SELECT workId FROM library_memberships")==1);
     st.execute(AiIndex.INSERT.replaceFirst("\\?","88").replaceFirst("\\?","0").replaceFirst("\\?","'DeepSeek'").replaceFirst("\\?","'deepseek-flash'")+"1");
     check(query("SELECT count(*) FROM ai_state WHERE provider='DeepSeek' AND target='deepseek-flash'")==1);
     var root=new java.io.File("app/src/test/resources/dfai");
     var frames=json.readTree(new java.io.File(root,"frames.json")).get("frames");
     for(var h:parse(json.readTree(new java.io.File(root,"sample.json")),frames,terms(json.readTree(new java.io.File("app/src/main/assets/dfai/tags.json")),false))){
       var ps=db.prepareStatement("INSERT INTO ai_hit VALUES(1,1,0,?,0,?,?,?)");
       ps.setLong(1,h.path("timeMs").asLong());ps.setString(2,h.path("tag").asText());
       ps.setString(3,h.path("id").asText());ps.setString(4,h.path("basis").asText());ps.execute();ps.close();
     }
     List<String> empty=List.of();
     search("眼镜娘",empty,empty,empty,false,1);search("me88",empty,empty,empty,false,1);
     search("",List.of("眼镜","黑丝"),empty,empty,false,1);search("",List.of("眼镜","黑丝"),empty,empty,true,0);
     search("",List.of("黑丝","短裙"),empty,empty,true,1);
     search("",List.of("眼镜"),empty,List.of("黑丝"),false,0);
     search("",empty,List.of("眼镜","短裙"),empty,false,1);
     check(query("SELECT atMs FROM ai_hit WHERE tag='黑丝'")==24000);
     st.execute("INSERT INTO ai_hit VALUES(1,1,0,-1,-1,'黑丝','*','手动')");
     search("",List.of("黑丝"),empty,empty,false,0);
     st.execute("INSERT INTO preview_frames VALUES(1,24000,40000,1,x'0001')");
     check(query("SELECT length(image) FROM preview_frames WHERE item=1 AND atMs=24000")==2);
     st.execute("INSERT INTO ai_hit VALUES(1,3,2,-1,0,'第三张眼镜','f31','第三张')");
     st.execute("INSERT INTO ai_hit VALUES(1,6,5,-1,0,'第六张短裙','f61','第六张')");
     search("",List.of("第三张眼镜","第六张短裙"),empty,empty,true,0);
     search("",List.of("第三张眼镜","第六张短裙"),empty,empty,false,1);
     st.execute("INSERT INTO ai_watch VALUES(1,3,900)");
     check(query("SELECT n FROM ("+TasteStore.PAGE+")",0)==3);
     st.execute("INSERT INTO ai_review VALUES(1,1,'trial','{}')");
     st.execute("INSERT INTO ai_feedback(work,tag,scene,vote,prev,learn) VALUES(1,'t','video',1,0,1),(1,'t','video',-1,1,1)");
     check(query("SELECT n FROM ("+AiReview.VOTES+")")==1);
     check(query("SELECT positive FROM ("+AiReview.VOTES+")")==0);
     st.execute("INSERT INTO ai_trial VALUES(1,'B101','video','保留','{}','{}')");
     check(query("SELECT count(*) FROM ("+AiReview.VOTES+")")==0);
     st.execute("INSERT INTO ai_hit VALUES(1,1,0,24000,0,'sequence','seq:f3','two')");
     search("",List.of("sequence"),empty,empty,true,0);
     search("",List.of("sequence"),empty,empty,false,1);
     st.execute("UPDATE resources SET downloadPath='other' WHERE id=1");
     check(query("SELECT count(*) FROM ai_review")==0&&query("SELECT count(*) FROM ai_feedback WHERE learn=1")==0&&query("SELECT count(*) FROM ai_feedback WHERE learn=0")==2);
     check(query("SELECT n FROM ai_watch")==3&&query("SELECT count(*) FROM ai_trial WHERE labels IS NOT NULL")==0);
     System.out.println("PASS v15 watch / scope / votes deduplication / holdout / replacement");
     check(query("SELECT count(*) FROM preview_frames")==0);
     check(query("SELECT count(*) FROM ai_state")==0&&query("SELECT count(*) FROM ai_hit")==1);
     st.execute("INSERT INTO ai_usage VALUES('r1',1,100,12,0,34,1,'DeepSeek','deepseek-flash',.1)");
     st.execute("INSERT INTO ai_usage VALUES('r2',1,0,0,1,0,1,'OpenAI','gpt-6-luna',.2)");
     check(query("SELECT sum(input-cached) FROM ai_usage WHERE provider='DeepSeek'")==66);
     st.execute("DELETE FROM resources");check(query("SELECT count(*) FROM ai_hit")==0);
     check(query("SELECT sum(pending) FROM ai_usage WHERE provider='OpenAI'")==1);
     check(query("SELECT count(*) FROM ai_watch")==0&&query("SELECT count(*) FROM ai_trial")==0);
     st.execute("CREATE TEMP TABLE download_tasks(status TEXT)");
     for(String status:List.of("QUEUED","DOWNLOADING","COMPLETED","FAILED")){
       st.execute("DELETE FROM download_tasks");
       st.execute("INSERT INTO download_tasks VALUES('"+status+"')");
       check(query(AiIndex.BUSY)==(status.equals("QUEUED")||status.equals("DOWNLOADING")?1:0));
     }
     st.execute("INSERT INTO resources(id,text,mediaKind,createTime) VALUES(101,'new','image',10),(102,'old','video',2)");
     try(var seed=db.prepareStatement(AiIndex.INSERT+AiIndex.RECENT)){
       seed.setLong(1,17);seed.setInt(2,0);seed.setString(3,"demo");seed.setString(4,"test");seed.setLong(5,5);
       seed.executeUpdate();
       check(query("SELECT count(*) FROM ai_state WHERE work IN (101,102)")==1);
       check(query("SELECT generation FROM ai_state WHERE work=101")==17);
       seed.setLong(1,18);
       check(seed.executeUpdate()==0);
     }
     st.execute("DELETE FROM resources WHERE id IN (101,102)");
     System.out.println("PASS download priority / no reseed / preserve generation");
     st.execute("WITH RECURSIVE n(x) AS(VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<568) INSERT INTO resources(id,text,mediaKind) SELECT x,'w'||x,'image' FROM n");
     st.execute("INSERT INTO ai_state VALUES(1,1,0,0,0,'OpenAI','demo','完成','','','')");
     st.execute("INSERT INTO ai_hit VALUES(1,1,0,-1,0,'双人舞','seq:f1','dance')");
     for(var e:Map.of("empty",0,"pending",567,"done",1).entrySet()){
       var params=new ArrayList<Object>();
       var prefix=SmartGroups.scoped(new MethodCall("works",Map.of("state",e.getKey())),json.createObjectNode(),params);
       check(query(prefix+"SELECT count(*) FROM scope",params.toArray())==e.getValue());
     }
     st.execute("SAVEPOINT statusCounts");
     st.execute("INSERT INTO ai_state SELECT id,2,0,0,0,'本机','test',CASE id WHEN 4 THEN '部分完成' WHEN 5 THEN '无法解码画面' ELSE '完成' END,'','','' FROM resources WHERE id BETWEEN 2 AND 6");
     st.execute("INSERT INTO df_profile VALUES(3,'{}','a','image',1,0,1),(6,'{}','b','video',1,0,0)");
     st.execute("INSERT INTO df_prediction VALUES(6,'穿搭',1,'test',0.8,0.3,1,0,'{}')");
     for(var bucket:Map.of("empty",1,"pending",562,"done",4,"ideas",2,"partial",1,"failed",1).entrySet()){
       var params=new ArrayList<Object>();
       var prefix=SmartGroups.scoped(new MethodCall("works",Map.of("state",bucket.getKey())),json.createObjectNode(),params);
       check(query(prefix+"SELECT count(*) FROM scope",params.toArray())==bucket.getValue());
       if(bucket.getKey().equals("empty"))check(query(prefix+"SELECT id FROM scope",params.toArray())==2);
     }
     st.execute("ROLLBACK TO statusCounts");
     st.execute("RELEASE statusCounts");
     System.out.println("Q12 568 works: 562 pending, done 4 (tagged 1, empty #2, model candidate 1, personal candidate 1), partial 1, failed 1");
     st.execute("INSERT INTO df_profile VALUES(2,'{}','offline','','1',0,0)");
     st.execute("INSERT INTO df_prior VALUES(1,2,'[]')");
     st.execute("UPDATE resources SET sizeBytes=182 WHERE id=2");
     check(query("SELECT count(*) FROM df_profile WHERE work=2")==0&&query("SELECT count(*) FROM df_prior WHERE work=2")==0);
     st.execute("INSERT INTO ai_state SELECT id,2,1,0,0,'OpenAI','demo','旧队列待报价','','','' FROM resources WHERE id<>1");
     check(query("SELECT count(*) FROM library_works w WHERE "+AiIndex.QUOTABLE)==567);
     System.out.println("PASS offline invalidation without ai_state / held queue 567");
     check(ids(Map.of("all",List.of("舞蹈"))).size()==1);
     check(ids(Map.of("all",List.of("舞蹈"),"same",true)).isEmpty());
     st.execute("INSERT INTO ai_hit VALUES(1,1,0,-1,-1,'舞蹈','*','blocked')");
     check(ids(Map.of("all",List.of("舞蹈"))).isEmpty());
     st.execute("DELETE FROM resources");
     System.out.println("DF23 568 pending=567 empty=0 done=1 parent works only; manual veto PASS");
     bench(st);cases(st);added(st);
     if(args.length>0)contract(st,json.readTree(new java.io.File(args[0])).path("tags"));
     System.out.println("PASS migration / membership / terms / same frame / manual / revision / cascade / usage");
   }
 }
}
