package com.hhst.dydownloader.util;

import android.content.Context;
import android.net.Uri;
import com.hhst.dydownloader.fusion.BridgeSettings;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

public final class LibraryOriginals {
  private static OriginalStore instance;

  private LibraryOriginals() {}

  public static synchronized long generation() {
    return instance == null ? 0 : instance.generation();
  }

  public static synchronized OriginalStore store(Context context) {
    if (instance == null) {
      var app = context.getApplicationContext();
      instance = new OriginalStore(new File(app.getNoBackupFilesDir(), "library-originals"),
          ref -> com.hhst.dydownloader.db.AppDatabase.getDatabase(app).resourceDao().hasDownloadReference(ref));
    }
    return instance;
  }

  /** Called once per physical asset, only after every public file and its Room record succeeded. */
  public static void afterCommit(Context context, String ref, long bytes, boolean video,
      File staged, String previous, boolean keep, long epoch) {
    if (!keep && previous == null) return;
    var originals = store(context);
    try {
      File old = originals.find(previous, video, bytes);
      if (old != null) {
        try (var current = staged != null ? new FileInputStream(staged)
            : context.getContentResolver().openInputStream(Uri.parse(ref))) {
          if (current != null && originals.rebind(old, ref, video, current, epoch)) return;
        }
      }
      // Different versions remain accessible in the archive even with automatic saving off.
      if (!keep) return;
      if (staged != null) {
        try {
          originals.adopt(ref, video, bytes, staged, epoch);
          return;
        } catch (java.nio.file.AtomicMoveNotSupportedException differentVolume) {
          // Copy from the committed URI when the volumes do not support a rename.
        }
      }
      try (var input = context.getContentResolver().openInputStream(Uri.parse(ref))) {
        originals.save(ref, video, bytes, input, file -> {}, () -> true, epoch);
      }
    } catch (IOException | RuntimeException failure) {
      if (originals.generation() == epoch) BridgeSettings.prefs(context).edit()
          .putString("copyWarning", "部分文件未能保留应用内副本，请检查剩余空间并补存。").apply();
    }
  }
}
