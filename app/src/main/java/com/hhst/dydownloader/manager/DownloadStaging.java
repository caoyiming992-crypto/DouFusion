package com.hhst.dydownloader.manager;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.util.PublicationJournal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.stream.Collectors;

/** Private, durable checkpoints. A signed URL is never reused for a different slot or source. */
final class DownloadStaging {
  private final File directory;
  private final File journal;
  private final boolean mayHaveStagedFiles;

  DownloadStaging(Context context, String taskKey) {
    directory = new File(root(context), key(taskKey));
    journal = PublicationJournal.next(directory);
    // One serial drain owns this directory. Only a previous run can have saved a mirror.
    mayHaveStagedFiles = directory.isDirectory();
  }

  File asset(String slot, String url) {
    return new File(directory, key(slot + "\n" + url));
  }

  Iterable<String> preferStaged(String slot, Set<String> sources) {
    if (!mayHaveStagedFiles || sources.size() < 2) return sources;
    var ordered = new java.util.ArrayList<String>(sources.size());
    int staged = 0;
    for (String source : sources) {
      if (asset(slot, source).isFile()) ordered.add(staged++, source);
      else ordered.add(source);
    }
    return ordered;
  }

  void remove() { removeDirectory(directory); }

  // Once Room owns the URIs they must no longer be treated as abandoned pending writes.
  void finishPublication() {
    // Executed before the queue lock is released. A subsequent record-only deletion
    // must not turn a committed receipt into a rollback instruction on restart.
    if (!PublicationJournal.confirm(journal)) {
      android.util.Log.w("DownloadStaging", "Could not finalize publication receipt");
    }
  }

  void recordPublication(String reference, String name, DownloadTimings timings) throws IOException {
    byte[] line = PublicationJournal.encode(reference, name);
    long start = System.nanoTime();
    long entered;
    synchronized (this) {
      entered = System.nanoTime();
      if (!directory.isDirectory()) Files.createDirectories(directory.toPath());
      Files.write(journal.toPath(), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    timings.logLockNanos.add(entered - start);
    timings.logWriteNanos.add(System.nanoTime() - entered);
  }

  private static void reconcile(Context context, PublicationJournal.Item receipt) throws IOException {
    // Deleting a vanished item by URI can throw a SecurityException even for its owner.
    // Check an exact ID in the collection first. Never delete a collection or a reused row.
    Uri uri = Uri.parse(receipt.reference());
    var resolver = context.getContentResolver();
    var args = new Bundle();
    args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
    boolean legacy = receipt.name().isEmpty();
    String condition = MediaColumns.OWNER_PACKAGE_NAME + " = ? AND " + (legacy
        ? MediaColumns.IS_PENDING + " = 1" : MediaColumns.DISPLAY_NAME + " = ?");
    String[] selectionArgs = legacy ? new String[]{context.getPackageName()}
        : new String[]{context.getPackageName(), receipt.name()};
    args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaColumns._ID + " = ? AND " + condition);
    String[] values = new String[selectionArgs.length + 1];
    values[0] = Long.toString(ContentUris.parseId(uri));
    System.arraycopy(selectionArgs, 0, values, 1, selectionArgs.length);
    args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values);
    try (var cursor = resolver.query(ContentUris.removeId(uri), new String[]{MediaColumns._ID}, args, null)) {
      if (cursor == null) throw new IOException("Could not inspect pending file");
      if (!cursor.moveToFirst() || cursor.getLong(0) != ContentUris.parseId(uri)) return;
    }
    resolver.delete(uri, condition, selectionArgs);
  }

  static void prune(Context context, ResourceDao dao, Set<String> recoverableTaskKeys) {
    com.hhst.dydownloader.util.LibraryOriginals.recover(context, dao);
    var kept = recoverableTaskKeys.stream().map(DownloadStaging::key).collect(Collectors.toSet());
    File[] directories = root(context).listFiles(File::isDirectory);
    if (directories == null) return;
    for (File directory : directories) {
      File[] journals = directory.listFiles(PublicationJournal::isJournal);
      if (journals == null) continue;
      for (File journal : journals) {
        try {
          boolean complete = true;
          for (var receipt : PublicationJournal.read(journal)) {
            try {
              if (!dao.hasDownloadReference(receipt.reference())) reconcile(context, receipt);
            } catch (IOException | RuntimeException unavailable) {
              complete = false;
              android.util.Log.w("DownloadStaging", "Item recovery deferred: "
                  + unavailable.getClass().getSimpleName());
            }
          }
          if (complete) Files.deleteIfExists(journal.toPath());
        } catch (IOException | RuntimeException unreadable) {
          android.util.Log.w("DownloadStaging", "Reconciliation deferred: " + unreadable.getClass().getSimpleName());
        }
      }
      if (!kept.contains(directory.getName())) removeDirectory(directory);
    }
  }

  private static File root(Context context) { return new File(context.getFilesDir(), "download-staging"); }

  private static void removeDirectory(File directory) {
    File[] files = directory.listFiles();
    if (files == null) return;
    for (File file : files) if (!PublicationJournal.isJournal(file)) file.delete();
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
