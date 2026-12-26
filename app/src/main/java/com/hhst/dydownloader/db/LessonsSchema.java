package com.hhst.dydownloader.db;

import androidx.sqlite.db.SupportSQLiteDatabase;

/** v19 additions. No media or engine result is rewritten during upgrade. */
final class LessonsSchema {
  static void create(SupportSQLiteDatabase db, boolean upgrade){
    ConditionsSchema.create(db);
    AnalysisSchema.track(db);
    db.execSQL("CREATE TABLE df_source_sample(item INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,sample TEXT NOT NULL)");
    db.execSQL("""
        CREATE TRIGGER df_sample_update AFTER UPDATE OF downloadPath,sizeBytes,sourceKey ON resources
        WHEN OLD.downloadPath IS NOT NEW.downloadPath OR OLD.sizeBytes<>NEW.sizeBytes OR OLD.sourceKey IS NOT NEW.sourceKey
        BEGIN DELETE FROM df_source_sample WHERE item=NEW.id; END""");
    db.execSQL("CREATE TABLE df_rating_open(enabled INTEGER PRIMARY KEY CHECK(enabled=1))");
    // Use actual unsettled terms for counts, not a frame count from a feature vector.
    // A preview-only response may not have a local vector at all.
    db.execSQL("CREATE TABLE df_review_tag(work INTEGER REFERENCES ai_review(work) ON DELETE CASCADE,tag TEXT NOT NULL,PRIMARY KEY(work,tag))");
    db.execSQL("""
        CREATE TRIGGER df_reviewed AFTER INSERT ON ai_review BEGIN
          DELETE FROM df_review_tag WHERE work=NEW.work;
          INSERT OR IGNORE INTO df_review_tag SELECT NEW.work,json_extract(c.value,'$.tag')
          FROM json_each(CASE WHEN json_valid(NEW.payload) THEN NEW.payload ELSE '{}' END,'$.candidates') c WHERE c.type='object'; END""");
    if(upgrade)db.execSQL("""
        INSERT OR IGNORE INTO df_review_tag SELECT a.work,json_extract(c.value,'$.tag')
        FROM ai_review a,json_each(CASE WHEN json_valid(a.payload) THEN a.payload ELSE '{}' END,'$.candidates') c
        WHERE c.type='object'""");
    db.execSQL("ALTER TABLE df_history ADD COLUMN delta INTEGER NOT NULL DEFAULT 0");
    db.execSQL("CREATE TABLE df_focus(tag TEXT PRIMARY KEY,cursor INTEGER DEFAULT 0)");
    db.execSQL("CREATE TABLE df_mask(tag TEXT PRIMARY KEY)");
    db.execSQL("CREATE TABLE df_intent(feedback INTEGER PRIMARY KEY REFERENCES ai_feedback(id) ON DELETE CASCADE,purpose TEXT NOT NULL,origin TEXT NOT NULL,media INTEGER NOT NULL)");
    db.execSQL("""
        CREATE TABLE df_blind(work INTEGER NOT NULL REFERENCES df_profile(work) ON DELETE CASCADE,
          tag TEXT NOT NULL,stamp INTEGER NOT NULL,model TEXT NOT NULL,policy TEXT NOT NULL,threshold REAL NOT NULL,
          raw REAL NOT NULL,rev INTEGER NOT NULL,PRIMARY KEY(work,tag))""");
    db.execSQL("CREATE TABLE df_grade(feedback INTEGER PRIMARY KEY REFERENCES df_answer(feedback) ON DELETE CASCADE,policy TEXT NOT NULL)");
    db.execSQL("CREATE TABLE df_lesson_rev(n INTEGER NOT NULL)");
    db.execSQL("INSERT INTO df_lesson_rev VALUES(0)");
    db.execSQL("CREATE TABLE df_op(token TEXT PRIMARY KEY,batch INTEGER NOT NULL,stamp INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_edit_rev(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,n INTEGER NOT NULL)");
    db.execSQL("CREATE INDEX df_by_batch ON df_edits(batch)");
    db.execSQL("CREATE INDEX df_feedback_active ON ai_feedback(learn,work,tag)");
    db.execSQL("""
        CREATE TABLE df_restore(batch INTEGER,work INTEGER,tag TEXT,previous TEXT,PRIMARY KEY(batch,work,tag),
          FOREIGN KEY(batch,work) REFERENCES df_prior(batch,work) ON DELETE CASCADE)""");
    db.execSQL("CREATE INDEX df_restore_chain ON df_restore(work,tag,batch)");
    db.execSQL("CREATE TABLE df_regrade(tag TEXT PRIMARY KEY)");
    db.execSQL("CREATE TRIGGER df_grade_removed AFTER DELETE ON df_answer BEGIN INSERT OR IGNORE INTO df_regrade VALUES(OLD.tag); END");
    db.execSQL("CREATE INDEX df_predictions_by_tag ON df_prediction(tag,applied)");
    // An idempotency token must survive undo. Only the opaque token and its batch number survive.
    for(String op:new String[]{"INSERT","UPDATE","DELETE"}){
      for(String table:new String[]{"ai_feedback","df_training","df_answer"})
        db.execSQL("CREATE TRIGGER df_human_"+table+"_"+op+" AFTER "+op+" ON "+table+" BEGIN UPDATE df_lesson_rev SET n=n+1; END");
      String ref=op.equals("DELETE")?"OLD":"NEW";
      // A durable per-label cursor survives process death between saving a correction and scheduling.
      for(String table:new String[]{"ai_feedback","df_answer"})
        db.execSQL("CREATE TRIGGER df_focus_"+table+"_"+op+" AFTER "+op+" ON "+table+" BEGIN "+
            "INSERT INTO df_focus(tag) VALUES("+ref+".tag) ON CONFLICT(tag) DO UPDATE SET cursor=0; END");
      for(String table:new String[]{"df_profile","df_training"})
        db.execSQL("CREATE TRIGGER df_focus_"+table+"_"+op+" AFTER "+op+" ON "+table+" BEGIN "+
            "INSERT INTO df_focus(tag) SELECT tag FROM ai_feedback WHERE work="+ref+".work AND learn=1 "+
            "ON CONFLICT(tag) DO UPDATE SET cursor=0; END");
      db.execSQL("CREATE TRIGGER df_edited_"+op+" AFTER "+op+" ON ai_feedback WHEN EXISTS(SELECT 1 FROM resources WHERE id="+ref+".work) BEGIN "+
          "INSERT INTO df_edit_rev VALUES("+ref+".work,1) ON CONFLICT(work) DO UPDATE SET n=n+1; END");
    }
    db.execSQL("""
       CREATE TABLE df_used(feedback INTEGER NOT NULL REFERENCES ai_feedback(id) ON DELETE CASCADE,
         target INTEGER NOT NULL REFERENCES df_profile(work) ON DELETE CASCADE,score REAL NOT NULL,
         predicted INTEGER NOT NULL,revision INTEGER NOT NULL,stamp INTEGER NOT NULL,PRIMARY KEY(target,feedback))""");
    db.execSQL("CREATE INDEX df_use_tag ON df_used(feedback,stamp)");
    db.execSQL("""
        CREATE TABLE df_study(batch INTEGER PRIMARY KEY,mode TEXT,legacy INTEGER,hold INTEGER,last INTEGER,
          state TEXT,phase INTEGER DEFAULT 0,reason TEXT DEFAULT '',activeMs INTEGER DEFAULT 0,owner TEXT DEFAULT '',
          beat INTEGER DEFAULT 0,ended INTEGER DEFAULT 0,loaded INTEGER DEFAULT 0,valid INTEGER DEFAULT 0,
          revision INTEGER DEFAULT 0,seen INTEGER DEFAULT 0,notes TEXT DEFAULT '{}')""");
    db.execSQL("""
        CREATE TABLE df_roll(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,media INTEGER NOT NULL,
          teacher INTEGER DEFAULT 0,target INTEGER DEFAULT 0,held INTEGER DEFAULT 0,
          labels TEXT DEFAULT '[]',convertedRev INTEGER,ready INTEGER DEFAULT 0,enrolled INTEGER DEFAULT 0,projected INTEGER DEFAULT 0,reason TEXT DEFAULT '',added INTEGER DEFAULT 0,
          suggested INTEGER DEFAULT 0,stamp INTEGER DEFAULT 0,delta TEXT DEFAULT '[]')""");
    db.execSQL("CREATE INDEX df_roll_seed ON df_roll(teacher,ready,work)");
    db.execSQL("CREATE INDEX df_roll_register ON df_roll(teacher,enrolled,work)");
    db.execSQL("CREATE INDEX df_roll_target ON df_roll(target,projected,work)");
    db.execSQL("CREATE TABLE df_entry(feedback INTEGER PRIMARY KEY REFERENCES ai_feedback(id) ON DELETE CASCADE, batch INTEGER NOT NULL)");
    db.execSQL("""
        CREATE TABLE df_study_hit(work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,tag TEXT,frame TEXT,
          PRIMARY KEY(work,tag,frame))""");
    // A later machine result or an unrelated human edit doesn't belong to the import any more.
    for(String action:new String[]{"UPDATE","DELETE"})
      db.execSQL("CREATE TRIGGER df_unlink_"+action+" AFTER "+action+" ON ai_hit WHEN OLD.manual=0 BEGIN DELETE FROM df_study_hit WHERE work=OLD.work AND tag=OLD.tag AND frame=OLD.frame; END");
    db.execSQL("""
      CREATE TRIGGER df_forget_use AFTER DELETE ON df_prediction BEGIN
        DELETE FROM ai_hit WHERE frame='work:personal' AND work=OLD.work AND tag=OLD.tag;
        DELETE FROM df_used WHERE target=OLD.work AND feedback IN (SELECT id FROM ai_feedback WHERE tag=OLD.tag);
      END""");
    // Old predictions cannot survive a teacher withdrawal, even with background reclassification off.
    // Delete only materialized dependants. The new vote itself is not a training datum until indexed.
    for(String change:new String[]{"AFTER INSERT","BEFORE UPDATE OF learn","BEFORE DELETE"}){
      String ref=change.endsWith("INSERT")?"NEW":"OLD";
      db.execSQL("CREATE TRIGGER df_detach_"+change.split(" ")[1]+" "+change+" ON ai_feedback BEGIN "+
          "DELETE FROM df_prediction WHERE tag="+ref+".tag AND work IN ("+
          "SELECT u.target FROM ai_feedback f JOIN df_used u ON u.feedback=f.id WHERE f.work="+ref+".work AND f.tag="+ref+".tag); END");
    }
    if(upgrade){
      // The old log was a full snapshot. Tags missing from that snapshot were new.
      db.execSQL("""
          INSERT INTO df_restore SELECT b.batch,b.work,json_extract(s.value,'$.tag'),s.value
          FROM df_prior b,json_each(b.snapshot) s""");
      db.execSQL("""
          INSERT OR IGNORE INTO df_restore SELECT b.batch,b.work,p.tag,NULL
          FROM df_prior b JOIN df_prediction p ON p.work=b.work""");
      db.execSQL("""
          INSERT OR IGNORE INTO df_used
          SELECT f.id,p.work,p.score,p.eligible,(SELECT n FROM df_revision),p.stamp
          FROM df_prediction p CROSS JOIN json_each(p.detail,'$.examples') e
          JOIN ai_feedback f ON f.work=e.value AND f.tag=p.tag
          WHERE f.learn=1 AND f.id=(SELECT max(id) FROM ai_feedback WHERE work=f.work AND tag=f.tag)
          """);
      // 17/18 have no per-event opt-in provenance. Preserve all decisions verbatim.
      db.execSQL("""
        INSERT INTO df_intent SELECT id,CASE WHEN learn=1 THEN 'sample'
          WHEN EXISTS(SELECT 1 FROM df_training WHERE work=f.work AND verify=1)
            OR EXISTS(SELECT 1 FROM df_answer WHERE feedback=f.id) THEN 'hold' ELSE 'legacy' END,
          '旧版',coalesce((SELECT revision FROM df_media WHERE work=f.work),0) FROM ai_feedback f""");
    }
  }
}
