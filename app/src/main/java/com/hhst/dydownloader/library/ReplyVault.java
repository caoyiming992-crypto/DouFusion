package com.hhst.dydownloader.library;

import androidx.sqlite.db.SupportSQLiteDatabase;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.regex.Pattern;

import static com.hhst.dydownloader.library.Vision.json;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Content is a private, authenticated, optional field. Clearing it never clears the bill. */
public final class ReplyVault {
  private static final long AGE=7L*86_400_000, SIZE=50L*1024*1024;
  private static final int CHARS=131072;
  private static final Pattern UNSAFE=Pattern.compile(
      "(?i)(?:authorization\\s*[:\"']|bearer\\s+|sk-[a-z0-9_-]{10,}|data:\\s*image|[a-z0-9+/]{512}|"+
          "[\"'](?:reasoning(?:_content)?|chain_of_thought|image_url|input_image|messages|api_key)[\"']\\s*:)");
  private ReplyVault(){}
  static boolean allowed(String value){
    return !value.isBlank()&&!UNSAFE.matcher(value).find();
  }
  static String binding(Object key,Object work,Object gen,Object service,Object rev,Object stamp){
    return "1/"+key+"/"+work+"/"+gen+"/"+service+"/"+rev+"/"+stamp;
  }
  static void purge(AiIndex index){
    if(index.value("SELECT 1 FROM df_reply WHERE length(content)>0 LIMIT 1")==0)return;
    trim(index.db.getOpenHelper().getWritableDatabase(),System.currentTimeMillis());
  }
  static void trim(SupportSQLiteDatabase db,long now){
    // Only read lengths, not the ciphertext. Keep the newest contiguous set.
    db.execSQL("""
        UPDATE df_reply SET content='' WHERE request IN
          (SELECT request FROM (SELECT request,stamp,
           sum(length(content)) OVER(ORDER BY stamp DESC,rowid DESC) AS total
           FROM df_reply WHERE length(content)>0) WHERE stamp<=? OR total>?)
        """,new Object[]{now-AGE,SIZE});
  }
  public static void upgrade(SupportSQLiteDatabase db){
    // 2.3.1 saved cleartext without a request manifest. Preserve recent answers
    // sealed, separately from current media. They cannot be reparsed or exported.
    trim(db,System.currentTimeMillis());
    long last=0;
    while(true){
      try(var c=db.query("SELECT r.rowid,r.request,r.work,r.generation,u.provider,r.stamp,r.content FROM df_reply r JOIN ai_usage u USING(request) WHERE r.rowid>? AND length(r.content)>0 ORDER BY r.rowid LIMIT 1",new Object[]{last})){
        if(!c.moveToFirst())break;
        last=c.getLong(0);
        var aad=binding(c.getString(1),c.getLong(2),c.getLong(3),c.getString(4),-1,c.getLong(5));
        var text=c.getString(6);
        if(!allowed(text))db.execSQL("UPDATE df_reply SET content='' WHERE rowid=?",new Object[]{last});
        else try{
          db.execSQL("UPDATE df_reply SET content=? WHERE rowid=?",new Object[]{AiKey.reply(text.getBytes(UTF_8),aad,true),last});
        }catch(GeneralSecurityException|IOException e){
          // Never commit an unprotected database. A failed upgrade rolls back.
          throw new IllegalStateException("设备密钥库不可用，旧回答未迁移。请解锁后重试",e);
        }
      }
    }
    trim(db,System.currentTimeMillis());
  }
  static String change(AiLibrary ai,String value,long work){
    if(LibraryLock.blocked(ai.context))return "请先解锁媒体库";
    var p=ai.shared;
    var edit=p.edit().putLong("rawTicket",p.getLong("rawTicket",0)+1);
    if(Set.of("off","once","keep").contains(value)){
      return edit.putString("rawMode",value).commit()?"已更新":"未能保存";
    }
    if(!"delete".equals(value)||!edit.commit())return "未能清除";
    if(work==0)ai.index.write("UPDATE df_reply SET content='' WHERE length(content)>0");
    else ai.index.write("UPDATE df_reply SET content='' WHERE work=?",work);
    return "已清除回答原文，用量与人工标记保留";
  }
  static void revoke(AiIndex db,long id){
    String filter=id==0?"":" AND work=?";
    Object[] keys=id==0?new Object[0]:new Object[]{id};
    db.write("DELETE FROM df_audit WHERE tag IN (SELECT tag FROM df_limited)"+filter,keys);
    db.write("UPDATE df_reply SET content='',trace='{\"protected\":true,\"cleared\":true}' WHERE (json_extract(trace,'$.protected')=1 OR json_extract(trace,'$.revision') IS NULL)"+filter,keys);
  }
  static boolean enableLock(android.content.Context c){
    synchronized(AiLibrary.LOCK){
      if(!PreviewJob.prefs(c).edit().putBoolean("libraryLock",true).commit())return false;
      var database=com.hhst.dydownloader.db.AppDatabase.getDatabase(c);
      ReviewScope.syncRating(database.getOpenHelper().getWritableDatabase(),c);
      return true;
    }
  }
  static boolean revokeLock(android.content.Context c){
    synchronized(AiLibrary.LOCK){
      var p=AiLibrary.prefs(c);
      var db=new AiIndex(com.hhst.dydownloader.db.AppDatabase.getDatabase(c));
      if(!p.edit().putBoolean("mature",false).putLong("rawTicket",p.getLong("rawTicket",0)+1).commit())return false;
      ReviewScope.setActive(db,false);
      db.write("DELETE FROM df_rating_open");
      return PreviewJob.prefs(c).edit().putBoolean("libraryLock",false).remove("lockedDevice").commit();
    }
  }
  static boolean take(AiLibrary ai){
    var settings=ai.shared;
    return switch(settings.getString("rawMode","off")){
      case "once" -> settings.edit().remove("rawMode").commit();
      case "keep" -> true;
      default -> false;
    };
  }
  static byte[] protect(String text,String aad,ObjectNode info){
    if(!allowed(text)){
      info.put("storage",text.isBlank()?"未取得最终正文":"正文包含敏感协议内容，已跳过");
      return null;
    }
    int n=Math.min(CHARS,text.length());
    if(n<text.length()&&Character.isHighSurrogate(text.charAt(n-1)))--n;
    try{
      var sealed=AiKey.reply(text.substring(0,n).getBytes(UTF_8),aad,true);
      info.put("truncated",n<text.length()).put("retained",true);
      return sealed;
    }catch(IOException|GeneralSecurityException failure){
      info.put("storage","设备密钥库不可用，未留存正文");return null;
    }
  }
  static String open(Map<String,Object> row,ObjectNode info){
    if(!(row.remove("content") instanceof byte[] sealed)||sealed.length<28)return "";
    try{
      var binding=binding(row.get("request"),row.get("work"),row.get("generation"),row.get("provider"),info.path("revision").asLong(-1),row.get("stamp"));
      return new String(AiKey.reply(sealed,binding,false),UTF_8);
    }catch(GeneralSecurityException|IOException e){
      row.put("storage","无法验证此回答，设备密钥或记录已变化");return "";
    }
  }
}
