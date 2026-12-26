package com.hhst.dydownloader.library;

import android.content.Context;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.io.IOException;
import java.util.*;
import static com.hhst.dydownloader.library.Vision.json;

/** Review consent is attached to a work, independent of any local or paid attempt. */
public final class ReviewScope {
  private ReviewScope(){}
  static final String VISIBLE="(h.tag<>'限制展示' OR EXISTS(SELECT 1 FROM df_rating_open)) AND (h.tag NOT IN (SELECT tag FROM df_limited) OR h.work IN (SELECT work FROM df_scope WHERE active=1))";
  public static void create(SupportSQLiteDatabase db,Context c,boolean upgrading) {
    db.execSQL("CREATE TABLE df_scope(work INTEGER PRIMARY KEY REFERENCES resources(id) ON DELETE CASCADE,source INTEGER NOT NULL,active INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE df_limited(tag TEXT PRIMARY KEY NOT NULL)");
    if(c==null)return;
    try {
      // Use the same canonical keys as the editor, including legacy aliases.
      var restricted=new LinkedHashSet<String>();
      var terms=AiLibrary.readTerms(c);
      var book=AiLibrary.rules(c,terms);
      book.rules.fields().forEachRemaining(e->{
        if(e.getValue().path("mode").asText().equals("adult"))restricted.add(e.getKey());
      });
      var aliases=terms.words().path("别名");
      aliases.fieldNames().forEachRemaining(k->{
        if(restricted.contains(AiRules.canonical(k,aliases)))restricted.add(k);
      });
      for(var key:restricted)db.execSQL("INSERT INTO df_limited VALUES(?)",new Object[]{key});
    }catch(IOException e){throw new IllegalStateException("无法读取复核词表",e);}
    if(upgrading){
      boolean active=AiLibrary.prefs(c).getBoolean("mature",false)&&PreviewJob.prefs(c).getBoolean("libraryLock",false);
      db.execSQL("INSERT INTO df_scope SELECT work,max(adult),? FROM ai_state WHERE adult IN(2,3) GROUP BY work",new Object[]{active?1:0});
      db.execSQL("UPDATE ai_state SET adult=0 WHERE adult<>0");
      db.execSQL("DELETE FROM ai_hit WHERE manual=0 AND frame='work:personal' AND tag IN (SELECT tag FROM df_limited)");
    }
  }
  public static void syncRating(SupportSQLiteDatabase db,Context c){
    boolean on=PreviewJob.prefs(c).getBoolean("libraryLock",false);
    try(var state=db.query("SELECT 1 FROM df_rating_open")){
      if(state.moveToFirst()==on)return;
    }
    db.execSQL(on?"INSERT OR IGNORE INTO df_rating_open VALUES(1)":"DELETE FROM df_rating_open");
  }
  static Set<String> hidden(AiLibrary ai) {
    if(enabled(ai)&&!LibraryLock.blocked(ai.context))return Set.of();
    var hidden=new HashSet<String>();
    if(!PreviewJob.prefs(ai.context).getBoolean("libraryLock",false))hidden.add("限制展示");
    for(var r:ai.index.rows("SELECT tag FROM df_limited"))hidden.add((String)r.get("tag"));
    return hidden;
  }
  // Only filter the copy sent to the foreground. The personal dictionary is never rewritten here.
  static Map<String,Object> present(com.fasterxml.jackson.databind.JsonNode source,Set<String> hidden){
    Map<String,Object> values=json.convertValue(source,Map.class);
    if(hidden.isEmpty())return values;
    values.remove("受限风格");
    values.entrySet().removeIf(e->hidden.contains(e.getKey())||e.getValue() instanceof String s&&hidden.contains(s));
    for(var v:values.values()){
      if(v instanceof Map<?,?> m)m.entrySet().removeIf(e->hidden.contains(e.getKey())||hidden.contains(e.getValue()));
      if(v instanceof List<?> l)l.removeIf(hidden::contains);
    }
    return values;
  }
  static boolean enabled(AiLibrary ai) {
    return ai.shared.getBoolean("mature",false)&&PreviewJob.prefs(ai.context).getBoolean("libraryLock",false);
  }
  static boolean allowed(AiLibrary ai,long work) {
    return work>0&&enabled(ai)&&!LibraryLock.blocked(ai.context)
        &&ai.index.value("SELECT active FROM df_scope WHERE work=?",work)==1;
  }
  // A skip from *any* lane belongs to the work. Do not keep a partial batch,
  // feature, prior prediction or raw answer which could reintroduce it later.
  // Manual labels, the user's decisions, downloads and billing remain intact.
  static final String CLEAR="NOT EXISTS(SELECT 1 FROM df_scope scope WHERE scope.work=w.id AND scope.source=-1)";
  static boolean stopped(AiIndex db,long id){
    return db.value("SELECT 1 FROM df_scope WHERE work=? AND source=-1",id)>0;
  }
  static void stop(AiIndex db,long id){
    if(id==0)return;
    db.db.runInTransaction(()->{
      db.write("INSERT OR REPLACE INTO df_scope SELECT id,-1,0 FROM resources WHERE id=?",id);
      db.write("UPDATE ai_state SET status='已忽略',adult=0,summary=?,checkpoint='' WHERE work=?",Observe241.STOP,id);
      db.write("UPDATE df_run SET lease='',reason=?,stage='已跳过',frames=0 WHERE work=?",Observe241.UNCERTAIN,id);
      db.write("DELETE FROM ai_hit WHERE work=? AND manual=0",id);
      // A late skip can arrive after a previous lesson already contributed to
      // another work. Invalidate only derivatives of this example, including
      // rollback entries. Keep the person's manual decisions and receipts.
      if(db.value("SELECT 1 FROM ai_feedback WHERE work=? UNION ALL SELECT 1 FROM df_box WHERE work=? LIMIT 1",id,id)!=0){
        db.write("DELETE FROM df_answer WHERE feedback IN(SELECT id FROM ai_feedback WHERE work=?)",id);
        db.write("""
          DELETE FROM df_prediction WHERE EXISTS(SELECT 1 FROM json_each(detail,'$.examples') WHERE value=?)
          OR EXISTS(SELECT 1 FROM json_each(detail,'$.regions') r JOIN df_box b ON b.id=json_extract(r.value,'$.box') WHERE b.work=?)
          """,id,id);
        db.write("""
          UPDATE df_restore SET previous=NULL WHERE previous IS NOT NULL AND (
            EXISTS(SELECT 1 FROM json_each(json_extract(previous,'$.detail'),'$.examples') WHERE value=?)
            OR EXISTS(SELECT 1 FROM json_each(json_extract(previous,'$.detail'),'$.regions') r
              JOIN df_box b ON b.id=json_extract(r.value,'$.box') WHERE b.work=?))
          """,id,id);
      }
      for(var table:List.of("df_local_resume","df_profile","df_need","df_prior","df_restore","df_issue","df_compare","df_audit",
          "df_link","df_displaced","df_reply","ai_review","df_inbox","df_suspect","df_rejudge","df_dry_item"))
        db.write("DELETE FROM "+table+" WHERE work=?",id);
      db.write("UPDATE df_box SET state='已跳过',reason=?,body=NULL,wear=NULL,moving=NULL WHERE work=?",Observe241.UNCERTAIN,id);
      db.write("UPDATE ai_trial SET results='{}' WHERE work=?",id);
      db.write("UPDATE df_revision SET n=n+1");
    });
  }
  static void update(AiIndex db,long id,int source){
    if(stopped(db,id))return;
    if(source==0){
      db.write("DELETE FROM df_scope WHERE work=?",id);
      db.write("UPDATE ai_state SET adult=0 WHERE work=? AND adult<>0",id);
      ReplyVault.revoke(db,id);
    }else db.write("INSERT OR REPLACE INTO df_scope VALUES(?,?,1)",id,source);
  }
  static void setActive(AiIndex db,boolean on) {
    db.db.runInTransaction(()->{
      db.write("UPDATE df_scope SET active=? WHERE source>0",on?1:0);
      if(!on)ReplyVault.revoke(db,0);
    });
  }
}
