package com.hhst.dydownloader.db;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.TypeConverters;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(
    entities = {ResourceEntity.class, DownloadTaskEntity.class, LibraryCollection.class,
        LibraryMembership.class, LibraryCreatorState.class,AiState.class,AiHit.class,AiUsage.class,PreviewFrame.class},
    views = {LibraryWork.class},
    version = 19,
    exportSchema = false)
@TypeConverters({Converters.class})
public abstract class AppDatabase extends RoomDatabase {
  private static final String DATABASE_NAME = "dydownloader_db";
  private static final String NORMALIZED_RESOURCE_PLATFORM_SQL =
      "CASE WHEN platform = 'TIKTOK' THEN 'TIKTOK' ELSE 'DOUYIN' END";
  private static final String NORMALIZED_TASK_PLATFORM_SQL =
      "CASE "
          + "WHEN platform IN ('DOUYIN', 'TIKTOK') THEN platform "
          + "WHEN taskKey LIKE 'TIKTOK:%' THEN 'TIKTOK' "
          + "ELSE 'DOUYIN' END";
  private static final String CREATE_RESOURCES_V7_SQL =
      "CREATE TABLE IF NOT EXISTS resources_new ("
          + "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,"
          + "parentId INTEGER NOT NULL,"
          + "platform TEXT NOT NULL DEFAULT 'DOUYIN',"
          + "imageResId INTEGER NOT NULL,"
          + "text TEXT,"
          + "type TEXT,"
          + "createTime INTEGER NOT NULL,"
          + "childrenNum INTEGER NOT NULL,"
          + "isLeaf INTEGER NOT NULL,"
          + "downloadPath TEXT,"
          + "thumbnailUrl TEXT,"
          + "sourceKey TEXT,"
          + "progress INTEGER NOT NULL,"
          + "status TEXT"
          + ")";
  private static final String CREATE_DOWNLOAD_TASKS_V7_SQL =
      "CREATE TABLE IF NOT EXISTS download_tasks_new ("
          + "taskKey TEXT NOT NULL PRIMARY KEY,"
          + "platform TEXT NOT NULL DEFAULT 'DOUYIN',"
          + "resourceId INTEGER,"
          + "parentId INTEGER NOT NULL,"
          + "imageResId INTEGER NOT NULL,"
          + "text TEXT,"
          + "type TEXT,"
          + "createTime INTEGER NOT NULL,"
          + "childrenNum INTEGER NOT NULL,"
          + "isLeaf INTEGER NOT NULL,"
          + "thumbnailUrl TEXT,"
          + "sourceKey TEXT,"
          + "downloadUrlsJson TEXT,"
          + "imagePost INTEGER NOT NULL,"
          + "storageDir TEXT,"
          + "status TEXT,"
          + "progress INTEGER NOT NULL,"
          + "error TEXT,"
          + "addedAt INTEGER NOT NULL"
          + ")";
  private static final Migration MIGRATION_1_2 =
      new Migration(1, 2) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
          database.execSQL("ALTER TABLE resources ADD COLUMN thumbnailUrl TEXT");
          database.execSQL("ALTER TABLE resources ADD COLUMN progress INTEGER NOT NULL DEFAULT 0");
          database.execSQL("ALTER TABLE resources ADD COLUMN status TEXT");
        }
      };
  private static final Migration MIGRATION_2_3 =
      new Migration(2, 3) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
          database.execSQL("ALTER TABLE resources ADD COLUMN sourceKey TEXT");
        }
      };
  private static final Migration MIGRATION_3_4 =
      new Migration(3, 4) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
          database.execSQL(
              "CREATE TABLE IF NOT EXISTS download_tasks ("
                  + "taskKey TEXT NOT NULL PRIMARY KEY,"
                  + "resourceId INTEGER,"
                  + "parentId INTEGER NOT NULL,"
                  + "imageResId INTEGER NOT NULL,"
                  + "text TEXT,"
                  + "type TEXT,"
                  + "createTime INTEGER NOT NULL,"
                  + "childrenNum INTEGER NOT NULL,"
                  + "isLeaf INTEGER NOT NULL,"
                  + "thumbnailUrl TEXT,"
                  + "sourceKey TEXT,"
                  + "downloadUrlsJson TEXT,"
                  + "imagePost INTEGER NOT NULL,"
                  + "status TEXT,"
                  + "progress INTEGER NOT NULL,"
                  + "error TEXT,"
                  + "addedAt INTEGER NOT NULL"
                  + ")");
        }
      };
  private static final Migration MIGRATION_4_5 =
      new Migration(4, 5) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
          database.execSQL("ALTER TABLE download_tasks ADD COLUMN storageDir TEXT");
        }
      };
  private static final Migration MIGRATION_5_6 =
      new Migration(5, 6) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
          database.execSQL(
              "ALTER TABLE resources ADD COLUMN platform TEXT NOT NULL DEFAULT 'DOUYIN'");
          database.execSQL(
              "ALTER TABLE download_tasks ADD COLUMN platform TEXT NOT NULL DEFAULT 'DOUYIN'");
        }
      };
  private static final Migration MIGRATION_6_7 =
      new Migration(6, 7) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
          replaceTable(
              database,
              CREATE_RESOURCES_V7_SQL,
              "INSERT INTO resources_new ("
                  + "id, parentId, platform, imageResId, text, type, createTime, childrenNum, "
                  + "isLeaf, downloadPath, thumbnailUrl, sourceKey, progress, status"
                  + ") SELECT "
                  + "id, parentId, "
                  + NORMALIZED_RESOURCE_PLATFORM_SQL
                  + ", imageResId, text, type, createTime, childrenNum, isLeaf, downloadPath, "
                  + "thumbnailUrl, sourceKey, progress, status FROM resources",
              "resources",
              "resources_new");
          replaceTable(
              database,
              CREATE_DOWNLOAD_TASKS_V7_SQL,
              "INSERT INTO download_tasks_new ("
                  + "taskKey, platform, resourceId, parentId, imageResId, text, type, "
                  + "createTime, childrenNum, isLeaf, thumbnailUrl, sourceKey, "
                  + "downloadUrlsJson, imagePost, storageDir, status, progress, error, addedAt"
                  + ") SELECT "
                  + "taskKey, "
                  + NORMALIZED_TASK_PLATFORM_SQL
                  + ", resourceId, parentId, imageResId, text, type, createTime, childrenNum, "
                  + "isLeaf, thumbnailUrl, sourceKey, downloadUrlsJson, imagePost, storageDir, "
                  + "status, progress, error, addedAt FROM download_tasks",
              "download_tasks",
              "download_tasks_new");
        }
      };
  private static final Migration MIGRATION_7_8 =
      new Migration(7, 8) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
          database.execSQL("ALTER TABLE resources ADD COLUMN authorNickname TEXT");
          database.execSQL("ALTER TABLE download_tasks ADD COLUMN authorNickname TEXT");
        }
      };
  private static final Migration MIGRATION_8_9 =
      new Migration(8, 9) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
          database.execSQL("ALTER TABLE resources ADD COLUMN authorSecUserId TEXT");
          database.execSQL("ALTER TABLE download_tasks ADD COLUMN authorSecUserId TEXT");
        }
      };
  static final Migration MIGRATION_9_10 = new Migration(9, 10) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
      database.execSQL("ALTER TABLE download_tasks ADD COLUMN retries INTEGER NOT NULL DEFAULT 0");
      database.execSQL("ALTER TABLE download_tasks ADD COLUMN hookRequestJson TEXT");
      database.execSQL("ALTER TABLE resources ADD COLUMN origin TEXT");
      database.execSQL("ALTER TABLE resources ADD COLUMN avatar TEXT");
      database.execSQL("ALTER TABLE resources ADD COLUMN mediaKind TEXT");
      database.execSQL("ALTER TABLE resources ADD COLUMN publishedAt INTEGER NOT NULL DEFAULT 0");
      database.execSQL("ALTER TABLE resources ADD COLUMN firstDownloadedAt INTEGER NOT NULL DEFAULT 0");
      database.execSQL("ALTER TABLE resources ADD COLUMN sizeBytes INTEGER NOT NULL DEFAULT 0");
      database.execSQL("ALTER TABLE resources ADD COLUMN width INTEGER NOT NULL DEFAULT 0");
      database.execSQL("ALTER TABLE resources ADD COLUMN height INTEGER NOT NULL DEFAULT 0");
      database.execSQL("UPDATE resources SET firstDownloadedAt = createTime "
          + "WHERE downloadPath IS NOT NULL AND downloadPath <> ''");
    }
  };

  static final Migration MIGRATION_10_11 = new Migration(10, 11) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
      database.execSQL("CREATE INDEX IF NOT EXISTS index_resources_parentId_createTime_id "
          + "ON resources(parentId ASC, createTime DESC, id ASC)");
      database.execSQL("CREATE INDEX IF NOT EXISTS index_resources_platform_sourceKey_parentId "
          + "ON resources(platform, sourceKey, parentId)");
    }
  };

  static final Migration MIGRATION_11_12 = new Migration(11, 12) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
      database.execSQL("""
          CREATE TABLE IF NOT EXISTS library_collections (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL,
            tag INTEGER NOT NULL, position INTEGER NOT NULL)
          """);
      database.execSQL("""
          CREATE TABLE IF NOT EXISTS library_memberships (
            collectionId INTEGER NOT NULL, workId INTEGER NOT NULL, addedAt INTEGER NOT NULL,
            PRIMARY KEY(collectionId,workId),
            FOREIGN KEY(collectionId) REFERENCES library_collections(id) ON UPDATE NO ACTION ON DELETE CASCADE,
            FOREIGN KEY(workId) REFERENCES resources(id) ON UPDATE NO ACTION ON DELETE CASCADE)
          """);
      database.execSQL("CREATE INDEX IF NOT EXISTS index_library_memberships_workId ON library_memberships(workId)");
      database.execSQL("""
          CREATE TABLE IF NOT EXISTS library_creator_state (
            accountKey TEXT NOT NULL PRIMARY KEY, favorite INTEGER NOT NULL, pinned INTEGER NOT NULL)
          """);
      database.execSQL("CREATE VIEW `library_works` AS " + LibraryWork.SELECT);
    }
  };

  static final Migration MIGRATION_12_13 = new Migration(12, 13) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
      database.execSQL("ALTER TABLE resources ADD COLUMN authorPublicId TEXT");
      database.execSQL("DROP VIEW IF EXISTS library_works");
      database.execSQL("CREATE VIEW `library_works` AS " + LibraryWork.SELECT);
    }
  };

  static final Migration MIGRATION_13_14 = new Migration(13,14) {
    @Override public void migrate(@androidx.annotation.NonNull SupportSQLiteDatabase db) {
      db.execSQL("CREATE TABLE preview_frames(item INTEGER NOT NULL, atMs INTEGER NOT NULL, duration INTEGER NOT NULL, evidence INTEGER NOT NULL, image BLOB NOT NULL, PRIMARY KEY(item,atMs), FOREIGN KEY(item) REFERENCES resources(id) ON DELETE CASCADE)");
      db.execSQL("CREATE TABLE ai_state(work INTEGER NOT NULL PRIMARY KEY, generation INTEGER NOT NULL, history INTEGER NOT NULL, tries INTEGER NOT NULL, adult INTEGER NOT NULL, provider TEXT NOT NULL, target TEXT NOT NULL, status TEXT NOT NULL, summary TEXT NOT NULL, version TEXT NOT NULL, checkpoint TEXT NOT NULL, FOREIGN KEY(work) REFERENCES resources(id) ON DELETE CASCADE)");
      db.execSQL("CREATE INDEX index_ai_state_status_history_work ON ai_state(status,history,work)");
      db.execSQL("CREATE TABLE ai_hit(work INTEGER NOT NULL, item INTEGER NOT NULL, slot INTEGER NOT NULL, atMs INTEGER NOT NULL, manual INTEGER NOT NULL, tag TEXT NOT NULL, frame TEXT NOT NULL, basis TEXT NOT NULL, PRIMARY KEY(work,tag,frame), FOREIGN KEY(work) REFERENCES resources(id) ON DELETE CASCADE)");
      db.execSQL("CREATE INDEX index_ai_hit_tag_work_frame ON ai_hit(tag,work,frame)");
      db.execSQL("CREATE TABLE ai_usage(request TEXT NOT NULL PRIMARY KEY, stamp INTEGER NOT NULL, input INTEGER NOT NULL, output INTEGER NOT NULL, pending INTEGER NOT NULL, cached INTEGER NOT NULL, work INTEGER NOT NULL, provider TEXT NOT NULL, model TEXT NOT NULL, amount REAL NOT NULL)");
    }
  };

  static final Migration MIGRATION_14_15 = new Migration(14,15) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase db){
      createReview(db);
      // Old unanchored machine results remain searchable only at work level.
      db.execSQL("UPDATE ai_hit SET frame='work:'||frame WHERE manual=0 AND (item<=0 OR frame IN ('','*') OR atMs< -1)");
    }
  };
  static final Migration MIGRATION_15_16 = insightUpgrade(null);
  static Migration insightUpgrade(Context context){return new Migration(15,16) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase db){
      createInsights(db);
      db.execSQL("UPDATE ai_state SET status=CASE WHEN status='分析中' THEN '请求结果未知，请核账后手动重试' ELSE '旧队列待报价' END WHERE history=1 AND status IN ('待分析','分析中','提取中','限流','预算不足，等待调整或重置')");
      String words=context==null?"":context.getSharedPreferences("ai_library",0).getString("words","");
      for(String[] pair:new String[][]{{"跳舞","舞蹈"},{"跳舞舞蹈","舞蹈"},{"穿丝袜","丝袜"}}){
        String old=pair[0],tag=pair[1];
        if(words.matches("(?s).*\""+old+"\"\\s*:.*"))continue;
        // Keep the latest explicit decision. Record source spelling even on a collision.
        db.execSQL("INSERT INTO df_alias_log SELECT work,tag,'"+tag+"',frame,manual,basis FROM ai_hit WHERE tag='"+old+"'");
        db.execSQL("UPDATE ai_feedback SET tag='"+tag+"' WHERE tag='"+old+"'");
        db.execSQL("UPDATE OR IGNORE ai_hit SET tag='"+tag+"' WHERE tag='"+old+"'");
        db.execSQL("UPDATE ai_hit SET manual=coalesce((SELECT vote FROM ai_feedback f WHERE f.work=ai_hit.work AND f.tag='"+tag+"' AND vote<>0 ORDER BY id DESC LIMIT 1),min(manual,(SELECT manual FROM ai_hit o WHERE o.work=ai_hit.work AND o.tag='"+old+"' AND o.frame='*'))) WHERE tag='"+tag+"' AND frame='*' AND EXISTS(SELECT 1 FROM ai_hit o WHERE o.work=ai_hit.work AND o.tag='"+old+"' AND o.frame='*')");
        db.execSQL("DELETE FROM ai_hit WHERE tag='"+old+"'");
      }
    }
  };}
  private static void createInsights(SupportSQLiteDatabase db){
    db.execSQL("CREATE TABLE df_alias_log(work INTEGER REFERENCES resources(id) ON DELETE CASCADE,original TEXT,canonical TEXT,frame TEXT,manual INTEGER,basis TEXT)");
    db.execSQL("CREATE TABLE df_profile(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,features TEXT NOT NULL,fingerprint TEXT NOT NULL,source TEXT NOT NULL,stamp INTEGER NOT NULL,partial INTEGER NOT NULL,candidates INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_compare(work INTEGER REFERENCES resources(id) ON DELETE CASCADE,trial TEXT NOT NULL,stamp INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(work,trial))");
    db.execSQL("CREATE TABLE df_order(work INTEGER NOT NULL,generation INTEGER NOT NULL,scope TEXT NOT NULL,parameters TEXT NOT NULL,cap REAL NOT NULL,PRIMARY KEY(work,generation))");
    db.execSQL("CREATE TABLE df_cost(request TEXT PRIMARY KEY REFERENCES ai_usage(request) ON DELETE CASCADE,scope TEXT NOT NULL,bucket TEXT NOT NULL,estimate REAL NOT NULL,reserve REAL NOT NULL,price TEXT NOT NULL)");
    db.execSQL("CREATE INDEX df_price ON df_cost(bucket)");
    db.execSQL("CREATE INDEX df_budget ON df_cost(scope)");
    db.execSQL("CREATE INDEX IF NOT EXISTS df_usage ON ai_usage(provider,stamp)");
    db.execSQL("CREATE TABLE df_prediction(work INTEGER NOT NULL REFERENCES df_profile(work) ON DELETE CASCADE,tag TEXT NOT NULL,stamp INTEGER NOT NULL,version TEXT NOT NULL,score REAL NOT NULL,threshold REAL NOT NULL,eligible INTEGER NOT NULL,applied INTEGER NOT NULL,detail TEXT NOT NULL,PRIMARY KEY(work,tag))");
    db.execSQL("CREATE TABLE df_answer(feedback INTEGER PRIMARY KEY REFERENCES ai_feedback(id) ON DELETE CASCADE,tag TEXT NOT NULL,author TEXT NOT NULL,fingerprint TEXT NOT NULL,positive INTEGER NOT NULL,vote INTEGER NOT NULL,threshold REAL NOT NULL,UNIQUE(tag,author),UNIQUE(tag,fingerprint))");
    db.execSQL("CREATE TABLE df_private(tag TEXT PRIMARY KEY NOT NULL,enabled INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_training(seq INTEGER PRIMARY KEY,work INTEGER UNIQUE NOT NULL REFERENCES resources(id) ON DELETE CASCADE,verify INTEGER NOT NULL,done INTEGER DEFAULT 0 NOT NULL)");
    db.execSQL("CREATE TABLE df_history(batch INTEGER PRIMARY KEY,rev INTEGER,cursor INTEGER DEFAULT 0,last INTEGER,checked INTEGER DEFAULT 0,added INTEGER DEFAULT 0,removed INTEGER DEFAULT 0,same INTEGER DEFAULT 0,skipped INTEGER DEFAULT 0,state TEXT,error TEXT DEFAULT '')");
    db.execSQL("CREATE TABLE df_prior(batch INTEGER,work INTEGER REFERENCES resources(id) ON DELETE CASCADE,snapshot TEXT NOT NULL,PRIMARY KEY(batch,work))");
    db.execSQL("CREATE INDEX df_feedback_by_tag ON ai_feedback(work,tag,id)");
    db.execSQL("CREATE TABLE df_issue(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,task INTEGER,provider TEXT,model TEXT,stage TEXT,code TEXT,reason TEXT,stamp INTEGER,finished INTEGER,scope TEXT,billing TEXT,advice TEXT)");
    db.execSQL("CREATE TABLE df_elapsed(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,ms INTEGER)");
    db.execSQL("CREATE TABLE df_revision(n INTEGER NOT NULL)");
    db.execSQL("INSERT INTO df_revision VALUES(0)");
    for(String table:new String[]{"ai_feedback","df_private","df_answer"})for(String op:new String[]{"INSERT","UPDATE","DELETE"})
      db.execSQL("CREATE TRIGGER rev_"+table+"_"+op+" AFTER "+op+" ON "+table+" BEGIN UPDATE df_revision SET n=n+1; END");
    db.execSQL("CREATE INDEX df_prior_work ON df_prior(work)");
    db.execSQL("CREATE INDEX df_check ON df_answer(tag,threshold)");
    db.execSQL("CREATE TRIGGER df_profile_change AFTER DELETE ON ai_state BEGIN DELETE FROM df_profile WHERE work=OLD.work; DELETE FROM df_compare WHERE work=OLD.work; DELETE FROM df_issue WHERE work=OLD.work; DELETE FROM df_prior WHERE work=OLD.work; END");
    db.execSQL("CREATE TRIGGER df_compare_change AFTER UPDATE OF downloadPath,sizeBytes,sourceKey ON resources WHEN OLD.downloadPath IS NOT NEW.downloadPath OR OLD.sizeBytes IS NOT NEW.sizeBytes OR OLD.sourceKey IS NOT NEW.sourceKey BEGIN DELETE FROM df_compare WHERE work=CASE WHEN NEW.parentId=0 THEN NEW.id ELSE NEW.parentId END; DELETE FROM df_profile WHERE work=CASE WHEN NEW.parentId=0 THEN NEW.id ELSE NEW.parentId END; DELETE FROM df_prior WHERE work=CASE WHEN NEW.parentId=0 THEN NEW.id ELSE NEW.parentId END; END");
  }
  private static void createReview(SupportSQLiteDatabase db){
    db.execSQL("CREATE TABLE ai_review(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,run INTEGER NOT NULL,version TEXT NOT NULL,payload TEXT NOT NULL)");
    db.execSQL("CREATE TABLE ai_feedback(id INTEGER PRIMARY KEY,work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,tag TEXT NOT NULL,scene TEXT NOT NULL,vote INTEGER NOT NULL,prev INTEGER NOT NULL,learn INTEGER NOT NULL)");
    db.execSQL("CREATE INDEX feedback_lookup ON ai_feedback(tag,scene,work,id)");
    db.execSQL("CREATE TABLE ai_watch(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,n INTEGER NOT NULL,last INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE ai_trial(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,code TEXT UNIQUE NOT NULL,bucket TEXT NOT NULL,split TEXT NOT NULL,labels TEXT,results TEXT NOT NULL DEFAULT '{}')");
    db.execSQL("CREATE TRIGGER df_review_invalid AFTER DELETE ON ai_state BEGIN DELETE FROM ai_review WHERE work=OLD.work; END");
    db.execSQL("CREATE TRIGGER df_review_change AFTER UPDATE OF downloadPath,sizeBytes,sourceKey ON resources WHEN OLD.downloadPath IS NOT NEW.downloadPath OR OLD.sizeBytes<>NEW.sizeBytes OR OLD.sourceKey IS NOT NEW.sourceKey BEGIN DELETE FROM ai_feedback WHERE work=CASE WHEN NEW.parentId=0 THEN NEW.id ELSE NEW.parentId END; UPDATE ai_trial SET labels=NULL,results='{}' WHERE work=CASE WHEN NEW.parentId=0 THEN NEW.id ELSE NEW.parentId END; END");
  }

  // Preserve human corrections. A changed path or replacement cancels the old generation.
  static final Migration MIGRATION_16_17 = new Migration(16,17) {
    @Override public void migrate(@NonNull SupportSQLiteDatabase db){
      createDevice(db);
      db.execSQL("UPDATE ai_state SET status=CASE WHEN status='分析中' OR EXISTS (SELECT 1 FROM ai_usage u WHERE u.work=ai_state.work AND u.pending=1) THEN '请求结果未知，请核账后手动重试' WHEN checkpoint<>'' THEN '部分完成' ELSE '旧队列待报价' END WHERE history=1 AND status IN ('待分析','提取中','分析中','限流','预算不足，等待调整或重置')");
    }
  };
  private static void createDevice(SupportSQLiteDatabase db){
    db.execSQL("DROP TRIGGER IF EXISTS df_review_change");
    db.execSQL("CREATE TABLE df_reply(request TEXT PRIMARY KEY REFERENCES ai_usage(request) ON DELETE CASCADE,work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,generation INTEGER,stamp INTEGER,content TEXT,trace TEXT,outcome TEXT)");
    db.execSQL("CREATE INDEX df_reply_order ON df_reply(work,stamp)");
    db.execSQL("CREATE TABLE df_edits(feedback INTEGER PRIMARY KEY REFERENCES ai_feedback(id) ON DELETE CASCADE,batch INTEGER NOT NULL,stamp INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_consent(scope TEXT PRIMARY KEY,stamp INTEGER,provider TEXT,model TEXT,amount TEXT,plan TEXT)");
    db.execSQL("CREATE TABLE df_cover(tag TEXT PRIMARY KEY,work INTEGER REFERENCES resources(id) ON DELETE CASCADE)");
    db.execSQL("CREATE TABLE df_media(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,revision INTEGER NOT NULL)");
    db.execSQL("CREATE INDEX IF NOT EXISTS df_bill_work ON ai_usage(work,pending)");
    for(String op:new String[]{"INSERT","DELETE","UPDATE OF downloadPath,createTime,sizeBytes,sourceKey,parentId"}){
      String ref=op.equals("DELETE")?"OLD":"NEW";
      String when=op.startsWith("UPDATE")?"OLD.downloadPath IS NOT NEW.downloadPath OR OLD.createTime<>NEW.createTime OR OLD.sizeBytes<>NEW.sizeBytes OR OLD.sourceKey IS NOT NEW.sourceKey OR OLD.parentId<>NEW.parentId":ref+".parentId>0";
      String id="CASE WHEN "+ref+".parentId=0 THEN "+ref+".id ELSE "+ref+".parentId END";
      db.execSQL("CREATE TRIGGER df_media_"+ref+op.charAt(0)+" AFTER "+op+" ON resources WHEN ("+when+") AND EXISTS(SELECT 1 FROM resources WHERE id="+id+") AND (EXISTS(SELECT 1 FROM df_profile WHERE work="+id+") OR EXISTS(SELECT 1 FROM ai_feedback WHERE work="+id+") OR EXISTS(SELECT 1 FROM ai_trial WHERE work="+id+") OR EXISTS(SELECT 1 FROM ai_state WHERE work="+id+") OR EXISTS(SELECT 1 FROM df_training WHERE work="+id+")) BEGIN INSERT INTO df_media VALUES("+id+",1) ON CONFLICT(work) DO UPDATE SET revision=revision+1; DELETE FROM df_profile WHERE work="+id+"; DELETE FROM df_answer WHERE feedback IN(SELECT id FROM ai_feedback WHERE work="+id+"); UPDATE ai_feedback SET learn=0 WHERE learn=1 AND work="+id+"; UPDATE ai_trial SET labels=NULL,results='{}' WHERE work="+id+"; END");
    }
  }
  static final Migration MIGRATION_17_18=analysisUpgrade(null);
  static Migration analysisUpgrade(Context context){return new Migration(17,18){
    @Override public void migrate(@NonNull SupportSQLiteDatabase db){AnalysisSchema.create(db,context,true);}
  };}
  static final Migration MIGRATION_18_19 = new Migration(18,19){
    @Override public void migrate(@NonNull SupportSQLiteDatabase db){LessonsSchema.create(db,true);}
  };
  static Callback analysisCallback(Context context){return new Callback(){
    @Override public void onCreate(@NonNull SupportSQLiteDatabase db){
      createReview(db); createInsights(db); createDevice(db);
      AnalysisSchema.create(db,context,false);
      LessonsSchema.create(db,false);
      if(context!=null){
        var prefs=context.getSharedPreferences("ai_library",Context.MODE_PRIVATE);
        if(!prefs.contains("learn"))prefs.edit().putBoolean("learn",true).apply();
      }
    }
    @Override public void onOpen(@NonNull SupportSQLiteDatabase db) {
      if(context!=null)com.hhst.dydownloader.library.ReviewScope.syncRating(db,context);
      // The process may have died after saving but before enqueue. Only
      // probe persisted work on open, then defer discovery to its own lane.
      if(context!=null)try(var todo=db.query("""
          SELECT 1 FROM df_inbox
          UNION ALL SELECT 1 FROM ai_state WHERE status IN ('待分析','提取中','分析中','限流')
          UNION ALL SELECT 1 FROM df_history WHERE state='运行'
          UNION ALL SELECT 1 FROM df_study WHERE state='运行'
          UNION ALL SELECT 1 FROM df_need WHERE reason=''
          UNION ALL SELECT 1 FROM df_box WHERE state='等待'
          UNION ALL SELECT 1 FROM df_regrade
          UNION ALL SELECT 1 FROM df_adapt
          UNION ALL SELECT 1 FROM df_rejudge
          UNION ALL SELECT 1 FROM df_dry WHERE state='等待'
          UNION ALL SELECT 1 FROM df_focus WHERE ? LIMIT 1
          """,new Object[]{context.getSharedPreferences("ai_library",Context.MODE_PRIVATE).getBoolean("reclass",false)?1:0})){
        if(todo.moveToFirst())com.hhst.dydownloader.library.AnalysisJob.afterSave(context);
      }
      db.execSQL("CREATE TRIGGER IF NOT EXISTS df_preview_update AFTER UPDATE OF downloadPath,sizeBytes,sourceKey ON resources WHEN OLD.downloadPath IS NOT NEW.downloadPath OR OLD.sizeBytes<>NEW.sizeBytes OR OLD.sourceKey IS NOT NEW.sourceKey BEGIN DELETE FROM preview_frames WHERE item=NEW.id AND atMs<>-2; END");
    }
  };}

  static final Migration[] ALL_MIGRATIONS = {
    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
    MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19
  };
  private static volatile AppDatabase instance;

  static Migration[] migrations() {
    return ALL_MIGRATIONS.clone();
  }

  private static void replaceTable(
      SupportSQLiteDatabase database,
      String createSql,
      String copySql,
      String oldTableName,
      String newTableName) {
    database.execSQL(createSql);
    database.execSQL(copySql);
    database.execSQL("DROP TABLE " + oldTableName);
    database.execSQL("ALTER TABLE " + newTableName + " RENAME TO " + oldTableName);
  }

  public static AppDatabase getDatabase(final Context context) {
    if (instance == null) {
      synchronized (AppDatabase.class) {
        if (instance == null) {
          var upgrade=migrations();
          upgrade[14]=insightUpgrade(context.getApplicationContext());
          upgrade[16]=analysisUpgrade(context.getApplicationContext());
          instance =
              Room.databaseBuilder(
                      context.getApplicationContext(), AppDatabase.class, DATABASE_NAME)
                  .addMigrations(upgrade).addCallback(analysisCallback(context.getApplicationContext()))
                  .build();
        }
      }
    }
    return instance;
  }

  public abstract ResourceDao resourceDao();

  public abstract DownloadTaskDao downloadTaskDao();

  public abstract LibraryDao libraryDao();
}
