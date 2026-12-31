package com.hhst.dydownloader.db;

import android.content.Context;
import androidx.sqlite.db.SupportSQLiteDatabase;

/** The current lane is replaceable. Its receipt, order members and their terminal states are not. */
final class AnalysisSchema {
  private AnalysisSchema() {}
  private static final String CLOCK="CAST((julianday('now')-2440587.5)*86400000 AS INTEGER)";
  static void create(SupportSQLiteDatabase db, Context context, boolean upgrading) {
    for (String name : new String[]{"df_media_INSERT","df_media_UPDATE","df_media_DELETE",
        "df_media_NEWU","df_media_NEWI","df_media_OLDD","df_profile_change","df_review_invalid","df_compare_change"})
      db.execSQL("DROP TRIGGER IF EXISTS "+name);
    if (upgrading) {
      migrateState(db);
      com.hhst.dydownloader.library.ReplyVault.upgrade(db);
    }
    com.hhst.dydownloader.library.ReviewScope.create(db,context,upgrading);
    // v17 stored just one diagnostic per work. Two independent providers must
    // retain distinct settled/unknown guards through a retry and an upgrade.
    db.execSQL("ALTER TABLE df_issue RENAME TO issue17");
    db.execSQL("CREATE TABLE df_issue(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,task INTEGER,provider TEXT NOT NULL,model TEXT,stage TEXT,code TEXT,reason TEXT,stamp INTEGER,finished INTEGER,scope TEXT,billing TEXT,advice TEXT,PRIMARY KEY(work,provider))");
    db.execSQL("INSERT INTO df_issue SELECT work,task,coalesce(provider,''),model,stage,code,reason,stamp,finished,scope,billing,advice FROM issue17");
    db.execSQL("DROP TABLE issue17");
    db.execSQL("CREATE INDEX df_order_members ON df_order(scope,work)");
    // Mode at commit time. An older work may never become cloud-eligible by turning auto on later.
    db.execSQL("CREATE TABLE df_mode(singleton INTEGER PRIMARY KEY,device INTEGER NOT NULL,cloud TEXT NOT NULL,target TEXT NOT NULL,notice TEXT NOT NULL,installed INTEGER NOT NULL)");
    int local=upgrading?0:1;
    String service="",model="",notice="";
    if (upgrading && context!=null) {
      var shared=context.getSharedPreferences("ai_library",0);
      String provider=shared.getString("provider","OpenAI");
      var p=context.getSharedPreferences("ai_library_"+provider,0);
      boolean authorized=p.getBoolean("auto",false)&&p.getBoolean("enabled",false)&&p.contains("sealed");
      boolean device=shared.getBoolean("deviceAuto",false);
      boolean both=authorized&&shared.getBoolean("duo231",false);
      if(device||both)local=1;
      if(authorized&&(!device||both)){
        service=provider;
        model="DeepSeek".equals(provider)?"deepseek-flash":p.getString("model","gpt-6-luna");
      }else if(p.getBoolean("auto",false))notice="旧云设置不一致，自动上传已暂停，请重新确认";
    }
    // DownloadManager inserts roots as pending inside the publication transaction.
    // Restored history can have an older timestamp with no publication marker.
    long installed=0;
    if(context!=null)try{
      installed=context.getPackageManager().getPackageInfo(context.getPackageName(),0).lastUpdateTime;
    }catch(android.content.pm.PackageManager.NameNotFoundException e){throw new IllegalStateException(e);}
    db.execSQL("INSERT INTO df_mode VALUES(1,?,?,?,?,?)",new Object[]{local,service,model,notice,installed});
    db.execSQL("CREATE TABLE df_inbox(seq INTEGER PRIMARY KEY AUTOINCREMENT,work INTEGER UNIQUE NOT NULL REFERENCES resources(id) ON DELETE CASCADE,device INTEGER NOT NULL,cloud TEXT NOT NULL,target TEXT NOT NULL,origin TEXT NOT NULL)");
    db.execSQL("""
      CREATE TABLE df_run(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,generation INTEGER NOT NULL,
        provider TEXT NOT NULL,model TEXT NOT NULL,revision INTEGER NOT NULL,origin TEXT NOT NULL,status TEXT NOT NULL,
        stage TEXT NOT NULL DEFAULT '',reason TEXT NOT NULL DEFAULT '',lease TEXT NOT NULL DEFAULT '',
        attempt INTEGER NOT NULL DEFAULT 0,heartbeat INTEGER NOT NULL DEFAULT 0,wake INTEGER NOT NULL DEFAULT 0,
        changed INTEGER NOT NULL,precision TEXT NOT NULL DEFAULT '',frames INTEGER NOT NULL DEFAULT 0,
        created INTEGER NOT NULL DEFAULT 0,started INTEGER NOT NULL DEFAULT 0,decoded INTEGER NOT NULL DEFAULT 0,infer INTEGER NOT NULL DEFAULT 0,inferred INTEGER NOT NULL DEFAULT 0,ended INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(work,generation,provider))
        """);
    db.execSQL("CREATE INDEX df_run_time ON df_run(changed DESC,work)");
    db.execSQL("CREATE TABLE df_scheduler(lane TEXT PRIMARY KEY,stage TEXT NOT NULL,reason TEXT NOT NULL,stamp INTEGER NOT NULL,wake INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_local_resume(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,item INTEGER NOT NULL,anchor TEXT NOT NULL,model TEXT NOT NULL,features TEXT NOT NULL,embedding BLOB NOT NULL,PRIMARY KEY(work,item,anchor))");
    db.execSQL("""
      CREATE TABLE df_outfit(work INTEGER NOT NULL,item INTEGER NOT NULL,revision INTEGER NOT NULL,
        anchor TEXT NOT NULL,space TEXT NOT NULL,place TEXT NOT NULL,bounds TEXT NOT NULL,body BLOB NOT NULL CHECK(length(body)=512),
        PRIMARY KEY(work,item,anchor,space,place),FOREIGN KEY(work,item,anchor) REFERENCES df_local_resume(work,item,anchor) ON DELETE CASCADE)
      """);
    db.execSQL("CREATE TABLE df_vector(work INTEGER PRIMARY KEY REFERENCES df_profile(work) ON DELETE CASCADE,model TEXT NOT NULL,body BLOB NOT NULL,stamp INTEGER NOT NULL,preset TEXT NOT NULL)");
    db.execSQL("CREATE TRIGGER df_vector_change AFTER UPDATE OF features ON df_profile BEGIN DELETE FROM df_vector WHERE work=OLD.work; END");
    db.execSQL("CREATE INDEX df_personal_applied ON df_prediction(tag) WHERE applied=1");
    db.execSQL("CREATE INDEX df_training_status ON df_training(verify,work)");
    db.execSQL("CREATE TABLE df_need(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,reason TEXT NOT NULL DEFAULT '')");
    db.execSQL("CREATE TRIGGER df_split AFTER UPDATE OF verify ON df_training WHEN OLD.verify<>NEW.verify BEGIN UPDATE df_revision SET n=n+1; END");
    db.execSQL("CREATE TRIGGER df_hold AFTER INSERT ON df_training WHEN NEW.verify=1 BEGIN UPDATE df_revision SET n=n+1; END");
    db.execSQL("ALTER TABLE df_answer ADD COLUMN space TEXT NOT NULL DEFAULT ''");
    if(upgrading){
      // Keep unversioned historical answers for review. Never credit them as current evidence.
      db.execSQL("UPDATE df_answer SET space=coalesce((SELECT json_extract(p.features,'$.encoder') FROM ai_feedback f JOIN df_profile p ON p.work=f.work WHERE f.id=feedback AND p.fingerprint=df_answer.fingerprint), '')");
      db.execSQL("""
          INSERT OR IGNORE INTO df_need(work)
          SELECT f.work FROM ai_feedback f LEFT JOIN df_profile p ON p.work=f.work
          WHERE f.learn=1 AND f.vote<>0 AND f.tag NOT IN(SELECT tag FROM df_limited)
          AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
          AND NOT EXISTS(SELECT 1 FROM df_training WHERE work=f.work AND verify=1)
          AND (p.work IS NULL OR p.partial=1 OR json_extract(p.features,'$.encoder') IS NOT ?)
          """,new Object[]{com.hhst.dydownloader.library.Training23.ENCODER});
    }
    for(String op:new String[]{"INSERT","DELETE","UPDATE OF features,partial"}) {
      String side=op.equals("DELETE")?"OLD":"NEW";
      db.execSQL("CREATE TRIGGER df_teach_"+op.charAt(0)+" AFTER "+op+" ON df_profile WHEN EXISTS(SELECT 1 FROM ai_feedback WHERE work="+side+".work AND (learn=1 OR id IN (SELECT feedback FROM df_answer))) BEGIN UPDATE df_revision SET n=n+1; END");
    }
    db.execSQL("""
      CREATE TABLE df_audit(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,
        item INTEGER,slot INTEGER,atMs INTEGER,tag TEXT,frame TEXT,basis TEXT,term TEXT,stamp INTEGER,
        PRIMARY KEY(work,tag,frame))
      """);
    db.execSQL("CREATE TABLE df_displaced(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,revision INTEGER NOT NULL,tag TEXT,item INTEGER,frame TEXT,basis TEXT,atMs INTEGER,stamp INTEGER)");
    db.execSQL("CREATE INDEX df_displaced_work ON df_displaced(work)");
    db.execSQL("CREATE TABLE df_dirty(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE)");
    String cols="df_run(work,generation,provider,model,revision,origin,status,changed)";
    if(upgrading){
      db.execSQL("INSERT INTO "+cols+" SELECT s.work,s.generation,s.provider,s.target,coalesce(m.revision,0),CASE WHEN s.history=1 THEN '历史' ELSE '旧版单项' END,s.status,"+CLOCK+" FROM ai_state s LEFT JOIN df_media m ON m.work=s.work");
      db.execSQL("INSERT OR IGNORE INTO "+cols+" SELECT o.work,o.generation,coalesce(c.provider,''),coalesce(c.model,''),0,'历史','历史记录无法还原',"+CLOCK+" FROM df_order o LEFT JOIN df_consent c USING(scope) JOIN resources r ON r.id=o.work WHERE NOT EXISTS(SELECT 1 FROM df_run a WHERE a.work=o.work AND a.generation=o.generation)");
    }
    String start="INSERT OR IGNORE INTO "+cols+" VALUES(NEW.work,NEW.generation,NEW.provider,NEW.target,coalesce((SELECT revision FROM df_media WHERE work=NEW.work),0),CASE WHEN NEW.history=1 THEN '历史' ELSE '单项' END,NEW.status,"+CLOCK+");";
    db.execSQL("CREATE TRIGGER df_start AFTER INSERT ON ai_state BEGIN "+start+" END");
    db.execSQL("CREATE TRIGGER df_replace AFTER UPDATE OF generation ON ai_state WHEN OLD.generation<>NEW.generation BEGIN "
        +"UPDATE df_run SET status=CASE WHEN NEW.status LIKE '请求结果未知%' THEN NEW.status ELSE '已取消' END,lease='',changed="+CLOCK+" WHERE work=OLD.work AND generation=OLD.generation AND provider=OLD.provider AND status IN ('待分析','提取中','分析中','限流');"+start+" END");
    db.execSQL("CREATE TRIGGER df_progress AFTER UPDATE OF status ON ai_state WHEN OLD.generation=NEW.generation AND OLD.status<>NEW.status AND NOT(OLD.status IN ('完成','部分完成') AND NEW.status='素材已变化，请重新复核') BEGIN UPDATE df_run SET status=NEW.status,changed="+CLOCK+",lease=CASE WHEN NEW.status IN ('提取中','分析中') THEN lease ELSE '' END,stage=CASE WHEN NEW.status IN ('提取中','分析中') THEN stage ELSE NEW.status END WHERE work=NEW.work AND generation=NEW.generation AND provider=NEW.provider; END");
    db.execSQL("CREATE TRIGGER df_new AFTER INSERT ON resources WHEN NEW.parentId=0 AND coalesce(NEW.downloadPath,'')<>'' BEGIN "
        +"INSERT OR IGNORE INTO df_inbox(work,device,cloud,target,origin) SELECT NEW.id,device,cloud,target,'新下载' FROM df_mode WHERE (device=1 OR cloud<>'') AND (NEW.status='pending' OR NEW.createTime>=installed); END");
  }

  // Also installed on open for existing schema-19 databases. Only a transition
  // into the readable work view is admission, not editing metadata or moving a file.
  static void ready(SupportSQLiteDatabase db){
    db.execSQL("""
        CREATE TABLE IF NOT EXISTS df_anchor250(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,
          frame TEXT NOT NULL,shot INTEGER NOT NULL,finish INTEGER,subject TEXT NOT NULL,PRIMARY KEY(work,frame))
        """);
    db.execSQL("""
        CREATE TRIGGER IF NOT EXISTS df_unlink250 AFTER DELETE ON ai_hit
        WHEN NOT EXISTS(SELECT 1 FROM ai_hit WHERE work=OLD.work AND frame=OLD.frame)
        BEGIN DELETE FROM df_anchor250 WHERE work=OLD.work AND frame=OLD.frame; END
        """);
    db.execSQL("CREATE VIEW IF NOT EXISTS df_visible250 AS SELECT h.*,"+
        com.hhst.dydownloader.library.Evidence250.select());
    // Room 19 is already deployed. Replace the old triggers together, even when no
    // Room version change is needed. The marker is committed with the triggers.
    try(var cursor=db.query("SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='df_track_I' AND instr(sql,'excluded.device')>0")){
      if(!cursor.moveToFirst()){
        db.beginTransaction();
        try{
          track(db);
          db.execSQL("""
              UPDATE df_inbox SET device=1 WHERE device=0 AND origin='新下载'
                AND (SELECT device FROM df_mode)=1
                AND EXISTS(SELECT 1 FROM ai_state WHERE work=df_inbox.work
                  AND provider='本机' AND status='素材已变化，请重新复核')
              """);
          db.setTransactionSuccessful();
        }finally{db.endTransaction();}
      }
    }
    db.execSQL("CREATE TRIGGER IF NOT EXISTS df_ready AFTER UPDATE OF downloadPath ON resources "
        +"WHEN NEW.parentId=0 AND (trim(coalesce(OLD.downloadPath,''))='' OR OLD.downloadPath LIKE 'http://%' OR OLD.downloadPath LIKE 'https://%') "
        +"AND trim(coalesce(NEW.downloadPath,''))<>'' AND NEW.downloadPath NOT LIKE 'http://%' AND NEW.downloadPath NOT LIKE 'https://%' "
        +"AND NOT EXISTS(SELECT 1 FROM ai_state WHERE work=NEW.id) BEGIN "
        +"INSERT OR IGNORE INTO df_inbox(work,device,cloud,target,origin) SELECT NEW.id,device,cloud,target,'新下载' FROM df_mode WHERE (device=1 OR cloud<>'') AND (NEW.status='pending' OR NEW.createTime>=installed); END");
  }

  // v19 installs these on creation AND replaces the older triggers on upgrade.
  static void track(SupportSQLiteDatabase db){
    for (String op:new String[]{"INSERT","DELETE","UPDATE OF downloadPath,sizeBytes,sourceKey,parentId","UPDATE OF parentId"}){
      boolean leaving=op.equals("UPDATE OF parentId");
      String trigger=leaving?"df_track_leave":"df_track_"+op.charAt(0);
      db.execSQL("DROP TRIGGER IF EXISTS "+trigger);
      String ref=op.equals("DELETE")||leaving?"OLD":"NEW";
      String key="(CASE WHEN "+ref+".parentId=0 THEN "+ref+".id ELSE "+ref+".parentId END)";
      String when=op.startsWith("UPDATE")?"OLD.downloadPath IS NOT NEW.downloadPath OR OLD.sizeBytes<>NEW.sizeBytes OR OLD.sourceKey IS NOT NEW.sourceKey OR OLD.parentId<>NEW.parentId":ref+".parentId>0";
      // A new album has no prior run: avoid per-track work on the download hot path.
      String tracked="(EXISTS(SELECT 1 FROM ai_state WHERE work="+key+") OR EXISTS(SELECT 1 FROM df_profile WHERE work="+key+") OR EXISTS(SELECT 1 FROM ai_feedback WHERE work="+key+") OR EXISTS(SELECT 1 FROM ai_trial WHERE work="+key+") OR EXISTS(SELECT 1 FROM df_training WHERE work="+key+") OR EXISTS(SELECT 1 FROM df_media WHERE work="+key+") OR EXISTS(SELECT 1 FROM df_scope WHERE work="+key+") OR EXISTS(SELECT 1 FROM df_link WHERE work="+key+") OR EXISTS(SELECT 1 FROM df_dry_item WHERE work="+key+"))";
      String affected="work="+key+" AND manual=0 AND (item="+ref+".id OR (frame LIKE 'seq:%' AND frame NOT LIKE '%:frame:%') OR frame GLOB 'rule:*' OR frame='work:personal' OR "+ref+".parentId=0)";
      // For a collection the root contains only the primary URI and total
      // bytes. Replacing one child must not invalidate every other frame.
      if(leaving)when="NEW.parentId<>OLD.parentId";
      else if(op.startsWith("UPDATE"))when="("+when+") AND (NEW.parentId<>0 OR OLD.sourceKey IS NOT NEW.sourceKey OR NOT EXISTS(SELECT 1 FROM resources WHERE parentId=NEW.id))";
      String invalidate="INSERT INTO df_displaced SELECT work,(SELECT revision FROM df_media WHERE work="+key+"),tag,item,frame,basis,atMs,"+CLOCK+" FROM ai_hit WHERE "+affected+"; DELETE FROM ai_hit WHERE "+affected+"; DELETE FROM df_local_resume WHERE work="+key+" AND (item="+ref+".id OR "+ref+".parentId=0); ";
      // Retain only paid track keys on media changes. They authorize nothing;
      // the new revision needs its own quote. Never copy an old summary or vector.
      String settled="coalesce(CASE WHEN json_valid(checkpoint) THEN json_extract(checkpoint,'$.paidTracks') END,(SELECT CASE WHEN json_valid(payload) THEN json_extract(payload,'$.paidTracks') END FROM ai_review WHERE work="+key+" AND run=ai_state.generation))";
      if(!op.equals("INSERT"))settled="json_remove("+settled+",'$.'||"+ref+".id||':still','$.'||"+ref+".id||':motion')";
      // Adding a track changes the features, not the user's work-level decision.
      // A replaced or removed track may describe different content. Retain the
      // manual decision but require review before reusing it as a training sample.
      String votes=op.equals("INSERT")
          ?"INSERT INTO df_need(work) SELECT "+key+" WHERE EXISTS(SELECT 1 FROM ai_feedback f WHERE f.work="+key+" AND f.learn=1 AND f.vote<>0 AND f.tag NOT IN(SELECT tag FROM df_limited) AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)) AND NOT EXISTS(SELECT 1 FROM df_training WHERE work="+key+" AND verify=1) ON CONFLICT(work) DO UPDATE SET reason=''; "
          :"UPDATE ai_feedback SET learn=0 WHERE learn=1 AND work="+key+"; ";
      String carry="CASE WHEN provider<>'本机' AND "+settled+" IS NOT NULL THEN json_object('repair',1,'paidTracks',json("+settled+")) ELSE '' END";
      db.execSQL("CREATE TRIGGER "+trigger+" AFTER "+op+" ON resources WHEN ("+when+") AND "+tracked+" AND EXISTS(SELECT 1 FROM resources WHERE id="+key+") BEGIN "
          +"INSERT INTO df_media VALUES("+key+",1) ON CONFLICT(work) DO UPDATE SET revision=revision+1; "+invalidate
          +"DELETE FROM df_scope WHERE work="+key+"; DELETE FROM df_audit WHERE work="+key+"; "
          +"DELETE FROM df_profile WHERE work="+key+"; DELETE FROM df_prior WHERE work="+key+"; DELETE FROM df_compare WHERE work="+key+"; "
          +"DELETE FROM df_answer WHERE feedback IN(SELECT id FROM ai_feedback WHERE work="+key+"); "+votes+"UPDATE ai_trial SET labels=NULL,results='{}' WHERE work="+key+"; "
          +"UPDATE ai_state SET status=CASE WHEN status='分析中' THEN '请求结果未知，请核账后手动重试' ELSE '素材已变化，请重新复核' END,checkpoint="+carry+",summary='' WHERE work="+key+" AND status NOT IN ('已取消','已忽略','模型拒绝','手动设置','请求结果未知，请核账后手动重试','旧队列待报价','已结算待复核'); "
          +"DELETE FROM ai_review WHERE work="+key+"; "
          +"INSERT INTO df_inbox(work,device,cloud,target,origin) SELECT "+key+",1,'','','补轨' FROM df_mode WHERE device=1 AND EXISTS(SELECT 1 FROM ai_state WHERE work="+key+" AND provider='本机' AND status='素材已变化，请重新复核') ON CONFLICT(work) DO UPDATE SET device=excluded.device; END");
    }
  }

  private static void migrateState(SupportSQLiteDatabase db) {
    db.execSQL("CREATE TABLE df_members(work INTEGER NOT NULL,generation INTEGER NOT NULL,scope TEXT NOT NULL,parameters TEXT NOT NULL,cap REAL NOT NULL,PRIMARY KEY(work,generation))");
    db.execSQL("INSERT INTO df_members SELECT * FROM df_order");
    db.execSQL("DROP TABLE df_order");
    db.execSQL("ALTER TABLE df_members RENAME TO df_order");
    db.execSQL("CREATE TABLE state18(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,generation INTEGER NOT NULL,history INTEGER NOT NULL,tries INTEGER NOT NULL,adult INTEGER NOT NULL,provider TEXT NOT NULL,target TEXT NOT NULL,status TEXT NOT NULL,summary TEXT NOT NULL,version TEXT NOT NULL,checkpoint TEXT NOT NULL,PRIMARY KEY(work,provider))");
    db.execSQL("INSERT INTO state18 SELECT * FROM ai_state");
    db.execSQL("DROP TABLE ai_state");
    db.execSQL("ALTER TABLE state18 RENAME TO ai_state");
    db.execSQL("CREATE INDEX index_ai_state_status_history_work ON ai_state(status,history,work)");
    db.execSQL("""
      UPDATE ai_state SET status=CASE
        WHEN provider='本机' THEN '待分析'
        WHEN status='分析中' OR EXISTS(SELECT 1 FROM ai_usage u WHERE u.work=ai_state.work AND u.pending=1) THEN '请求结果未知，请核账后手动重试'
        WHEN checkpoint<>'' THEN '部分完成' ELSE '旧队列待报价' END
      WHERE status IN ('待分析','提取中','分析中','限流','预算不足，等待调整或重置')""");
  }
}
