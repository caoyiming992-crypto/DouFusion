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
  public static boolean afterCommit(Context context, String ref, long bytes, boolean video,
      File staged, String previous, boolean keep, long epoch) {
    if (!keep && previous == null) return true;
    var originals = store(context);
    try {
      File old = originals.find(previous, video, bytes);
      if (old != null) {
        try (var current = staged != null ? new FileInputStream(staged)
            : context.getContentResolver().openInputStream(Uri.parse(ref))) {
          if (current != null && originals.rebind(old, ref, video, current, epoch)) return true;
        }
      }
      // Different versions remain accessible in the archive even with automatic saving off.
      if (!keep) return true;
      if (staged != null) {
        try {
          originals.adopt(ref, video, bytes, staged, epoch);
          return true;
        } catch (java.nio.file.AtomicMoveNotSupportedException differentVolume) {
          // Copy from the committed URI when the volumes do not support a rename.
        }
      }
      try (var input = context.getContentResolver().openInputStream(Uri.parse(ref))) {
        originals.save(ref, video, bytes, input, file -> {}, () -> true, epoch);
      }
      return true;
    } catch (IOException | RuntimeException failure) {
      if (originals.generation() == epoch) BridgeSettings.prefs(context).edit()
          .putString("copyWarning", "部分文件未能保留应用内副本，请检查剩余空间并补存。").apply();
      return false;
    }
  }

  public static boolean retain(Context context, File job, String ref, long bytes, boolean video,
      File source, String previous, boolean keep, long epoch) {
    if (afterCommit(context, ref, bytes, video, source, previous, keep, epoch)) return true;
    if (keep && source != null) store(context).park(job, ref, video, bytes, source, epoch);
    return false;
  }

  public static void recover(Context context, com.hhst.dydownloader.db.ResourceDao dao) {
    var originals = store(context);
    long epoch = originals.generation();
    for (File job : originals.pending()) {
      try {
        boolean done = true;
        for (var item : OriginalStore.readPending(job)) {
          File input = originals.parked(job, item);
          if (input == null) {
            File existing = originals.find(item.ref(), item.video(), item.bytes());
            if (existing != null && item.staged().isEmpty()) continue;
            boolean linked = dao.hasDownloadReference(item.ref());
            if (!item.staged().isEmpty()) {
              File staged = new File(item.staged()).getCanonicalFile();
              if (staged.isFile() && staged.length() == item.bytes()
                  && PublicationJournal.recorded(new File(context.getFilesDir(), "download-staging"),
                      staged, item.ref(), !linked || existing != null)) input = staged;
            }
            // A record-only deletion can precede adoption. Only the confirmed
            // local file may survive here. Never resolve an unlinked URI.
            if (input == null && (!linked || existing != null)) continue;
            // A recycled URI and byte count can match an old, unrelated archive.
            // A confirmed local receipt lets us distinguish it from a finished rebind.
            if (existing != null) {
              try (var prior = new FileInputStream(existing); var staged = new FileInputStream(input)) {
                if (OriginalStore.identical(prior, staged)) continue;
              }
            }
          }
          done &= retain(context, job, item.ref(), item.bytes(), item.video(), input, null, true, epoch);
        }
        if (done) originals.finish(job);
      } catch (IOException | RuntimeException failed) {
        BridgeSettings.prefs(context).edit().putString("copyWarning", "副本恢复未完成，请检查保留原件。").apply();
      }
    }
  }
}
