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
      List<ResourceEntity> rows = id == 0 ? db.libraryDao().originalPage(after) : dao.getByParentId(id);
      if (rows.isEmpty() && id != 0) {
        var work = dao.getById(id);
        if (work != null) rows = List.of(work);
      }
      if (rows.isEmpty()) break;
      for (var row : rows) {
        if (!visible.getAsBoolean() || Thread.currentThread().isInterrupted()) { paused = true; break pages; }
        after = row.id;
        if (row.downloadPath == null || row.downloadPath.isBlank()
            || StorageReferenceUtils.isRemoteReference(row.downloadPath)) continue;
        try {
          if (verifiedCopy(context, row)) { existing++; continue; }
          capture(context, row, StorageReferenceUtils.parseReference(row.downloadPath), visible);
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
    capture(context, row, uri, () -> true);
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
      BooleanSupplier active) throws IOException {
    var store = LibraryOriginals.store(context);
    var dao = AppDatabase.getDatabase(context).resourceDao();
    boolean video = row.type == CardType.VIDEO;
    try (var stream = context.getContentResolver().openInputStream(uri)) {
      store.save(row.downloadPath, video, row.isLeaf ? row.sizeBytes : 0, stream, file -> {
        validate(file, row, video);
        var current = dao.getById(row.id);
        if (current == null || !row.downloadPath.equals(current.downloadPath))
          throw new OriginalStore.Rejected("原下载记录已变更");
      }, active);
    }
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
