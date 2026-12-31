package com.hhst.dydownloader.library;

import android.content.Context;
import android.net.Uri;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.downloader.PlayableVideo;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.util.LibraryOriginals;
import com.hhst.dydownloader.util.LocalImage;
import com.hhst.dydownloader.util.OriginalStore;
import com.hhst.dydownloader.util.MotionPhotoWriter;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Read-only resolution for the UI. Never replace the gallery URI used by share or delete. */
final class LibraryCopies {
  private LibraryCopies() {}

  static File copy(Context context, ResourceEntity row) {
    return LibraryOriginals.store(context).find(row.downloadPath, row.type == CardType.VIDEO,
        row.isLeaf ? row.sizeBytes : 0);
  }

  static String resolve(Context context, ResourceEntity row) {
    File copy = copy(context, row);
    return copy == null ? row.downloadPath : copy.getAbsolutePath();
  }

  static boolean extra(ResourceEntity row) {
    return row.sourceKey != null && (row.sourceKey.contains("#still-original:")
        || row.sourceKey.contains("#motion-original:"));
  }

  static String label(ResourceEntity row) {
    if (extra(row)) {
      boolean clip = row.type == CardType.VIDEO;
      int n = SourceKeyUtils.markerIndex(row.sourceKey, clip ? "#motion-original:" : "#still-original:") + 1;
      return "第 " + n + " 项 · " + (clip ? "动态原件" : "静态原件");
    }
    return SourceKeyUtils.liveIndex(row.sourceKey) >= 0 ? "实况" : row.type == CardType.VIDEO ? "视频" : "图片";
  }

  static String retain(Context context, long id, BooleanSupplier visible) {
    var db = AppDatabase.getDatabase(context);
    var dao = db.resourceDao();
    long after = 0;
    int saved = 0, existing = 0, missing = 0;
    String error = "";
    boolean paused = false;
    pages: do {
      // A legacy video with only a platform cover child still has its movie on the root.
      List<ResourceEntity> rows = id == 0 ? db.libraryDao().previewPage(after) : dao.getByParentId(id);
      if (id != 0 && rows.stream().allMatch(r -> r.sourceKey != null && r.sourceKey.endsWith("#cover"))) {
        var work = dao.getById(id);
        if (work != null && (rows.isEmpty() || work.type == CardType.VIDEO)) {
          rows = new java.util.ArrayList<>(rows);
          rows.add(work);
        }
      }
      if (rows.isEmpty()) break;
      for (var row : rows) {
        if (!visible.getAsBoolean() || Thread.currentThread().isInterrupted()) { paused = true; break pages; }
        after = row.id;
        try {
          if (verifiedCopy(context, row)) { existing++; continue; }
          if (row.downloadPath == null || row.downloadPath.isBlank()
              || StorageReferenceUtils.isRemoteReference(row.downloadPath)) {
            missing++; error = "部分原件没有本地来源。预览不能还原高清文件，请在作品详情重新关联。";
            continue;
          }
          capture(context, row, StorageReferenceUtils.parseReference(row.downloadPath), visible, false);
          saved++;
        } catch (java.io.InterruptedIOException stopped) {
          paused = true;
          break pages;
        } catch (OriginalStore.NoSpace noSpace) {
          missing++;
          error = "空间不足，已停止，未处理的文件可稍后继续补存。";
          break pages;
        } catch (IOException | SecurityException | IllegalArgumentException unavailable) {
          missing++;
          error = "请检查可用空间，或在作品详情点选无法访问的文件，重新选择原件。";
        }
      }
    } while (id == 0);
    if (id == 0 && missing == 0 && !paused) BridgeSettings.prefs(context).edit().remove("copyWarning").apply();
    return (paused ? "已暂停，重新补存会跳过已完成的文件。\n" : "")
        + "新增 " + saved + " 份，已保留 " + existing + " 份，未能保留 " + missing + " 份。\n" + error;
  }

  static String importPicked(Context context, long id, Uri uri) throws IOException {
    if (!"content".equals(uri.getScheme()) || (context.getPackageName() + ".fileprovider").equals(uri.getAuthority()))
      throw new OriginalStore.Rejected("请选择系统文件选择器中的原件");
    var row = AppDatabase.getDatabase(context).resourceDao().getById(id);
    if (row == null || row.downloadPath == null || StorageReferenceUtils.isRemoteReference(row.downloadPath))
      throw new OriginalStore.Rejected("原下载记录已变更");
    if (verifiedCopy(context, row)) return "此文件已有应用内原件";
    capture(context, row, uri, () -> true, true);
    return "原件已保留在 DouFusion 中";
  }

  private static boolean verifiedCopy(Context context, ResourceEntity row) throws IOException {
    File stored = copy(context, row);
    if (stored == null) return false;
    long modified = stored.lastModified();
    try {
      validate(stored, row, row.type == CardType.VIDEO);
      return true;
    } catch (IOException invalid) {
      LibraryOriginals.store(context).detach(stored, modified);
      return false;
    }
  }

  private static void capture(Context context, ResourceEntity row, Uri uri,
      BooleanSupplier active, boolean picked) throws IOException {
    var store = LibraryOriginals.store(context);
    var dao = AppDatabase.getDatabase(context).resourceDao();
    boolean video = row.type == CardType.VIDEO;
    try (var stream = context.getContentResolver().openInputStream(uri)) {
      store.save(row.downloadPath, video, row.isLeaf ? row.sizeBytes : 0, stream, file -> {
        validate(file, row, video);
        if (picked) match(context,row,file);
        var current = dao.getById(row.id);
        if (current == null || current.createTime != row.createTime || current.sizeBytes != row.sizeBytes
            || current.parentId != row.parentId || !java.util.Objects.equals(current.sourceKey,row.sourceKey)
            || !row.downloadPath.equals(current.downloadPath))
          throw new OriginalStore.Rejected("原下载记录已变更");
      }, active);
    }
  }

  // Recorded off the download path, from the private staging file. A quick
  // mismatch guard, not a claim of byte-for-byte identity for large files.
  static String sample(File file)throws IOException{
    try(var src=new java.io.RandomAccessFile(file,"r")){
      var digest=java.security.MessageDigest.getInstance("SHA-256");
      byte[] buffer=new byte[4096];
      long last=Math.max(0,src.length()-buffer.length);
      for(int n=0;n<5;n++){
        src.seek(last*n/4);
        int count=(int)Math.min(buffer.length,src.length());
        src.readFully(buffer,0,count);
        digest.update(buffer,0,count);
        if(last==0)break;
      }
      return src.length()+":"+java.util.HexFormat.of().formatHex(digest.digest());
    }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
  }

  private static void match(Context c,ResourceEntity row,File file)throws IOException{
    var db=new AiIndex(AppDatabase.getDatabase(c));
    var stamp=db.rows("SELECT sample FROM df_source_sample WHERE item=?",row.id);
    String reason="所选文件与原件内容不符，请选择未经编辑的对应原件";
    if(!stamp.isEmpty()){
      if(!stamp.get(0).get("sample").equals(sample(file)))throw new OriginalStore.Rejected(reason);
      return;
    }
    // Old libraries did not store a sample. Only compare actual local
    // thumbnails at their recorded positions, never avatars or cover URLs.
    for(var mark:db.rows("SELECT atMs FROM preview_frames WHERE item=? AND atMs>=-1 AND evidence=0 ORDER BY atMs LIMIT 2",row.id)){
      long ms=(long)mark.get("atMs");
      byte[] bytes=PreviewJob.read(c,row.id,ms);
      if(bytes==null)continue;
      var thumb=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
      if(thumb==null)continue;
      android.graphics.Bitmap probe=null;
      try{
        if(ms<0)probe=LocalImage.decode(c,file.getAbsolutePath(),640);
        else try(var r=AiFrames.open(c,row,file.getAbsolutePath())){probe=AiFrames.frame(r,ms,560);}
        if(differs(thumb,probe))throw new OriginalStore.Rejected(reason);
      }finally{thumb.recycle();if(probe!=null)probe.recycle();}
    }
  }
  private static boolean differs(android.graphics.Bitmap a,android.graphics.Bitmap b){
    var x=android.graphics.Bitmap.createScaledBitmap(a,24,24,true);
    var y=android.graphics.Bitmap.createScaledBitmap(b,24,24,true);
    int sum=0;
    for(int i=0;i<576;i++){
      int p=x.getPixel(i%24,i/24),q=y.getPixel(i%24,i/24);
      for(int k=0;k<24;k+=8)sum+=Math.abs(((p>>k)&255)-((q>>k)&255));
    }
    if(x!=a)x.recycle();if(y!=b)y.recycle();
    return sum>576*3*22;
  }

  private static void validate(File file, ResourceEntity row, boolean video) throws IOException {
    int width, height;
    if (video) {
      var info = PlayableVideo.verify(file);
      width = info.width();
      height = info.height();
    } else {
      var info = LocalImage.inspect(file);
      width = info.width();
      height = info.height();
      if (SourceKeyUtils.liveIndex(row.sourceKey) >= 0) {
        var range = MotionPhotoWriter.findEmbeddedMp4Range(file);
        if (range == null) throw new OriginalStore.Rejected("该项需要带有动态片段的实况封装原件");
        PlayableVideo.verifyEmbedded(file, range.offset(), range.length());
      }
    }
    if (row.width > 0 && row.height > 0 && (row.width != width || row.height != height))
      throw new OriginalStore.Rejected("分辨率不符，请选择这项媒体的原件");
  }
}
