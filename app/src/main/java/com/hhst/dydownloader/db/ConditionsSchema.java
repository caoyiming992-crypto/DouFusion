package com.hhst.dydownloader.db;

import androidx.sqlite.db.SupportSQLiteDatabase;

/** Conditions, proofs and previews have disjoint owners. Only a committed proof projects into ai_hit. */
final class ConditionsSchema {
  static void create(SupportSQLiteDatabase db){
    db.execSQL("""
        CREATE TABLE df_rule(id TEXT PRIMARY KEY,rev INTEGER NOT NULL,live INTEGER DEFAULT 0,
         enabled INTEGER DEFAULT 0,watermark INTEGER DEFAULT 0,updated INTEGER NOT NULL)""");
    db.execSQL("""
        CREATE TABLE df_formula(id TEXT REFERENCES df_rule(id) ON DELETE CASCADE,rev INTEGER,
         spec TEXT NOT NULL,stamp INTEGER NOT NULL,PRIMARY KEY(id,rev))""");
    db.execSQL("""
        CREATE TABLE df_link(id TEXT REFERENCES df_rule(id) ON DELETE CASCADE,work INTEGER REFERENCES resources(id) ON DELETE CASCADE,
         rev INTEGER,batch INTEGER,result TEXT,PRIMARY KEY(id,work))""");
    db.execSQL("CREATE INDEX df_link_work ON df_link(work)");
    db.execSQL("CREATE TABLE df_rejudge(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,seq INTEGER NOT NULL)");
    db.execSQL("""
        CREATE TABLE df_box(id INTEGER PRIMARY KEY AUTOINCREMENT,token TEXT NOT NULL,work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,
         item INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,slot INTEGER,track TEXT,us INTEGER,endUs INTEGER,
         point TEXT,media INTEGER,orientation INTEGER,mirror INTEGER,width INTEGER,height INTEGER,transform TEXT,
         x REAL,y REAL,r REAL,b REAL,tag TEXT,vote INTEGER,actor TEXT,feedback INTEGER REFERENCES ai_feedback(id) ON DELETE CASCADE,
         model TEXT,stamp INTEGER,state TEXT,reason TEXT DEFAULT '',body BLOB,wear BLOB,moving BLOB,UNIQUE(token,tag))""");
    db.execSQL("CREATE INDEX df_box_work ON df_box(work,tag)");
    db.execSQL("CREATE INDEX df_box_tag ON df_box(tag)");
    db.execSQL("CREATE INDEX df_box_todo ON df_box(state,id)");
    db.execSQL("CREATE TABLE df_region_rev(tag TEXT PRIMARY KEY,n INTEGER)");
    db.execSQL("CREATE TABLE df_conditions(n INTEGER NOT NULL)");
    db.execSQL("INSERT INTO df_conditions VALUES(0)");
    db.execSQL("""
        CREATE TABLE df_dry(batch INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT NOT NULL,spec TEXT NOT NULL,
        signature TEXT NOT NULL,expires INTEGER NOT NULL,total INTEGER NOT NULL,stage TEXT NOT NULL,state TEXT NOT NULL,
        note TEXT DEFAULT '',elapsed INTEGER DEFAULT 0,rev INTEGER DEFAULT 0,token TEXT UNIQUE NOT NULL)""");
    db.execSQL("""
        CREATE TABLE df_dry_item(batch INTEGER REFERENCES df_dry(batch) ON DELETE CASCADE,
        work INTEGER NOT NULL REFERENCES resources(id) ON DELETE CASCADE,version TEXT NOT NULL,
        result TEXT,prior TEXT,dirty INTEGER DEFAULT 0,state TEXT DEFAULT '待试',PRIMARY KEY(batch,work))""");
    db.execSQL("CREATE INDEX df_dry_todo ON df_dry_item(batch,state,work)");
    db.execSQL("CREATE INDEX df_dry_back ON df_dry_item(work)");
    db.execSQL("""
        CREATE TABLE df_tune(tag TEXT PRIMARY KEY,mode TEXT NOT NULL,rev INTEGER NOT NULL,stamp INTEGER NOT NULL)""");
    db.execSQL("""
        CREATE TABLE df_scale(tag TEXT,space TEXT,rev INTEGER,adjust INTEGER,positive INTEGER,negative INTEGER,
          beforeN INTEGER,afterN INTEGER,note TEXT,stamp INTEGER,PRIMARY KEY(tag,space,rev))""");
    db.execSQL("CREATE TABLE df_adapt(tag TEXT PRIMARY KEY,gen INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_suspect(work INTEGER REFERENCES resources(id) ON DELETE CASCADE,tag TEXT,point TEXT,reason TEXT,PRIMARY KEY(work,tag,point))");
    for(String op:new String[]{"INSERT","UPDATE"})
      db.execSQL("CREATE TRIGGER df_refresh_"+op+" AFTER "+op+" ON df_media BEGIN "+
          "DELETE FROM df_box WHERE work=NEW.work; DELETE FROM df_suspect WHERE work=NEW.work; "+
          "UPDATE df_link SET result='{}' WHERE work=NEW.work; "+
          "INSERT INTO df_rejudge SELECT NEW.work,1 WHERE EXISTS(SELECT 1 FROM df_link WHERE work=NEW.work) ON CONFLICT(work) DO UPDATE SET seq=seq+1; "+
          "UPDATE df_dry_item SET dirty=1,result=NULL,prior=json_set(prior,'$.result','{}') WHERE work=NEW.work; END");
    for(String op:new String[]{"INSERT","DELETE","UPDATE"}){
      String side=op.equals("DELETE")?"OLD":"NEW";
      db.execSQL("CREATE TRIGGER df_box_rev_"+op+" AFTER "+op+" ON df_box BEGIN "+
        "INSERT INTO df_region_rev VALUES("+side+".tag,1) ON CONFLICT(tag) DO UPDATE SET n=n+1; "+
        "UPDATE df_revision SET n=n+1; "+
        "INSERT INTO df_focus(tag) VALUES("+side+".tag) ON CONFLICT(tag) DO UPDATE SET cursor=0; "+
        "DELETE FROM df_prediction WHERE tag="+side+".tag AND work IN(SELECT DISTINCT p.work FROM df_prediction p, json_each(p.detail,'$.examples') u WHERE p.tag="+side+".tag AND u.value="+side+".work); END");
      for(var src:new String[]{"ai_feedback","df_profile","df_training"}){
        String target=src.equals("ai_feedback")?"tag="+side+".tag":"tag IN(SELECT tag FROM ai_feedback WHERE work="+side+".work AND learn=1)";
        db.execSQL("CREATE TRIGGER df_adapt_"+src+"_"+op+" AFTER "+op+" ON "+src+" WHEN EXISTS(SELECT 1 FROM df_tune WHERE mode='自适应') BEGIN "+
          "INSERT INTO df_adapt SELECT tag,1 FROM df_tune WHERE mode='自适应' AND "+target+" ON CONFLICT(tag) DO UPDATE SET gen=gen+1; END");
      }
      for(var src:new String[]{"ai_hit","df_prediction","df_profile","df_media","df_training","df_scope","ai_trial","df_box"})
        db.execSQL("CREATE TRIGGER df_expire_"+src+"_"+op+" AFTER "+op+" ON "+src+" WHEN EXISTS(SELECT 1 FROM df_dry_item WHERE work="+side+".work AND dirty=0 AND state IN ('待试','已试')) BEGIN "+
            "UPDATE df_dry_item SET dirty=1 WHERE work="+side+".work AND state IN ('待试','已试'); END");
      String ref=op.equals("DELETE")?"OLD":"NEW";
      for(String table:new String[]{"ai_hit","df_prediction","df_profile","df_training","df_box"}){
        String work=ref+".work";
        String base=table.equals("ai_hit")?ref+".frame NOT GLOB 'rule:*' AND ":"";
        db.execSQL("CREATE TRIGGER df_logic_"+table+"_"+op+" AFTER "+op+" ON "+table+" WHEN "+base+
          "EXISTS(SELECT 1 FROM df_rule WHERE enabled=1) AND EXISTS(SELECT 1 FROM resources WHERE id="+work+") "+
          "BEGIN INSERT INTO df_rejudge VALUES("+work+",1) ON CONFLICT(work) DO UPDATE SET seq=seq+1; END");
      }
    }
  }
}
