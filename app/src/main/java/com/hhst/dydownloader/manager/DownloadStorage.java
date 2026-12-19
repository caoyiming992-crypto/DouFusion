package com.hhst.dydownloader.manager;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.FileUtils;
import android.os.Environment;
import android.provider.MediaStore;
import com.hhst.dydownloader.util.StoragePathUtils;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

final class DownloadStorage {
  private final Context context;

  DownloadStorage(Context context) {
    this.context = context.getApplicationContext();
    // Older builds used a scratch directory in cache. New packs have the
    // same private, recoverable lifetime as both original files.
    File legacy = new File(context.getCacheDir(), "downloads-temp");
    if (!legacy.isDirectory()) return;
    File[] abandoned = legacy.listFiles((parent, name) -> name.startsWith("item-"));
    if (abandoned != null) for (File entry : abandoned) {
      File[] files = entry.listFiles();
      if (files != null) for (File file : files) file.delete();
      entry.delete();
    }
    legacy.delete();
  }

  Draft reserve(String relativeDir, String fileName, String mimeType, boolean gallery,
      PublicationRecorder recorder, DownloadTimings timings) throws IOException {
    return prepare(StoragePathUtils.normalizeRelativeDir(relativeDir),
        StoragePathUtils.sanitizeFileName(fileName, "media"), mimeType, gallery, recorder, timings);
  }

  StoredFile storeMotionPhoto(String relativeDir, String fileName, boolean gallery,
      PublicationRecorder recorder, DownloadTimings timings, MediaWriter writer) throws IOException {
    try (var draft = reserve(relativeDir, fileName, "image/jpeg", gallery, recorder, timings)) {
      draft.write(writer);
      return draft.publish();
    }
  }

  interface PublicationRecorder { void record(String uri, String fileName, DownloadTimings timings) throws IOException; }
  interface MediaWriter { long write(OutputStream output) throws IOException; }
  record StoredFile(String uri, long bytes) {}

  private Draft prepare(
      String relativeDir, String fileName, String mimeType, boolean gallery,
      PublicationRecorder recorder, DownloadTimings timings) throws IOException {
    Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
    String relativePath = buildRelativePath(relativeDir);
    if (gallery) {
      boolean video = mimeType.startsWith("video/");
      collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
          : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
      relativePath = (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES)
          + "/" + (relativeDir.isBlank() ? "DouFusion" : relativeDir) + "/";
    }

    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
    values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
    values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
    values.put(MediaStore.Downloads.IS_PENDING, 1);

    long started = System.nanoTime();
    Uri uri =
        context.getContentResolver().insert(collection, values);
    if (uri == null) {
      throw new IOException("Failed to create public download item");
    }

    try {
      timings.insertNanos.add(System.nanoTime() - started);
      recorder.record(uri.toString(), fileName, timings);
      long opened = System.nanoTime();
      timings.createNanos.add(opened - started);
      OutputStream output = context.getContentResolver().openOutputStream(uri, "w");
      if (output == null) throw new IOException("Failed to open public download output");
      long elapsed = System.nanoTime() - opened;
      timings.openNanos.add(elapsed);
      timings.writeNanos.add(elapsed);
      return new Draft(uri, output, fileName, mimeType, timings);
    } catch (Exception e) {
      try { context.getContentResolver().delete(uri, null, null); }
      catch (RuntimeException cleanup) { e.addSuppressed(cleanup); }
      if (e instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
      if (e instanceof IOException ioException) {
        throw ioException;
      }
      throw new IOException("Failed to store public download", e);
    }

  }

  // Staged rows are private until verification succeeds. A rejected mirror never
  // reaches the release update, and closing it only removes its own new row.
  final class Draft implements java.io.Closeable {
    private final Uri uri;
    private OutputStream output;
    private long bytes;
    private final String fileName;
    private final String mime;
    private final DownloadTimings timings;
    private boolean published;

    Draft(Uri uri, OutputStream output, String fileName, String mime, DownloadTimings timings) {
      this.uri = uri;
      this.output = output;
      this.fileName = fileName;
      this.mime = mime;
      this.timings = timings;
    }

    void copy(File source, Runnable checkActive) throws IOException {
      checkActive.run();
      write(sink -> {
        try (var input = new FileInputStream(source)) {
          long length = source.length();
          long copied = FileUtils.copy(input, sink, null, Runnable::run, count -> {
            checkActive.run();
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
          });
          if (length <= 0 || copied != length) throw new IOException("Incomplete media copy");
          return copied;
        }
      });
    }

    private void write(MediaWriter writer) throws IOException {
      long started = System.nanoTime();
      try (OutputStream stream = output) {
        bytes = writer.write(stream);
      } finally {
        output = null;
        timings.writeNanos.add(System.nanoTime() - started);
      }
    }

    boolean matches(String expected, long length) {
      return mime.equals(expected) && bytes == length;
    }

    StoredFile publish() throws IOException {
      if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
      if (output != null || bytes <= 0) throw new IOException("Incomplete public download");
      long written = System.nanoTime();
      ContentValues publishValues = new ContentValues();
      publishValues.put(MediaStore.Downloads.IS_PENDING, 0);
      if (context.getContentResolver().update(uri, publishValues, null, null) != 1) {
        throw new IOException("Failed to publish the media file");
      }
      long duration = System.nanoTime() - written;
      timings.releaseNanos.add(duration);
      timings.longestRelease.accumulate(duration);
      published = true;
      return new StoredFile(uri.toString(), bytes);
    }

    @Override public void close() throws IOException {
      if (published) return;
      try {
        if (output != null) output.close();
      } finally {
        try { context.getContentResolver().delete(uri, null, null); }
        catch (RuntimeException cleanup) { throw new IOException("Could not discard pending media", cleanup); }
      }
    }
  }

  private String buildRelativePath(String relativeDir) {
    return Environment.DIRECTORY_DOWNLOADS
        + "/"
        + StoragePathUtils.PUBLIC_DOWNLOADS_DIRECTORY_NAME
        + "/"
        + (relativeDir.isBlank() ? "" : relativeDir + "/");
  }

}
