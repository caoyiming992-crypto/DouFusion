package com.hhst.dydownloader.manager;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.stream.Collectors;

/** Private, durable checkpoints. A signed URL is never reused for a different slot or source. */
final class DownloadStaging {
  private final File directory;

  DownloadStaging(Context context, String taskKey) {
    directory = new File(root(context), key(taskKey));
  }

  File asset(String slot, String url) {
    return new File(directory, key(slot + "\n" + url));
  }

  void remove() { removeDirectory(directory); }

  // Once Room owns the URIs they must no longer be treated as abandoned pending writes.
  void finishPublication() { new File(directory, "published").delete(); }

  synchronized void recordPublication(String reference) throws IOException {
    Files.createDirectories(directory.toPath());
    Files.write(new File(directory, "published").toPath(),
        (reference + "\n").getBytes(StandardCharsets.UTF_8),
        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }

  static void prune(Context context, ResourceDao dao, Set<String> recoverableTaskKeys) {
    var kept = recoverableTaskKeys.stream().map(DownloadStaging::key).collect(Collectors.toSet());
    File[] directories = root(context).listFiles(File::isDirectory);
    if (directories == null) return;
    for (File directory : directories) {
      File journal = new File(directory, "published");
      if (journal.isFile()) {
        try {
          for (String reference : Files.readAllLines(journal.toPath())) {
            if (reference.startsWith("content://media/") && !dao.hasDownloadReference(reference)) {
              StorageReferenceUtils.delete(context, reference);
            }
          }
          journal.delete();
        } catch (IOException unreadable) {
          android.util.Log.w("DownloadStaging", "Could not read interrupted publication journal", unreadable);
        }
      }
      if (!kept.contains(directory.getName())) removeDirectory(directory);
    }
  }

  private static File root(Context context) { return new File(context.getFilesDir(), "download-staging"); }

  private static void removeDirectory(File directory) {
    File[] files = directory.listFiles();
    if (files == null) return;
    for (File file : files) file.delete();
    directory.delete();
  }

  private static String key(String input) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }
}
