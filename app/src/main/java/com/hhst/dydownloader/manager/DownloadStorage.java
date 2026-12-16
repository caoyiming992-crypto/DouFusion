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
    File[] abandoned = tempDirectory().listFiles((parent, name) -> name.startsWith("item-"));
    if (abandoned != null) for (File entry : abandoned) {
      File[] files = entry.listFiles();
      if (files != null) for (File file : files) file.delete();
      entry.delete();
    }
  }

  File tempDirectory() {
    File dir = new File(context.getCacheDir(), "downloads-temp");
    if (!dir.exists()) {
      dir.mkdirs();
    }
    return dir;
  }

  String storeDownloadedFile(File sourceFile, String relativeDir, String fileName, String mimeType,
      boolean gallery, PublicationRecorder recorder) throws IOException {
    if (sourceFile == null || !sourceFile.exists() || !sourceFile.isFile()) {
      throw new IOException("Source file missing");
    }
    String safeName = StoragePathUtils.sanitizeFileName(fileName, sourceFile.getName());
    String safeRelativeDir = StoragePathUtils.normalizeRelativeDir(relativeDir);
    return storeInMediaStore(safeRelativeDir, safeName, mimeType, gallery, recorder, output -> {
      try (var input = new FileInputStream(sourceFile)) {
        long copied = FileUtils.copy(input, output, null, Runnable::run, bytes -> {
          if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
        });
        if (copied != sourceFile.length()) throw new IOException("Incomplete media copy");
        return copied;
      }
    }).uri();
  }

  StoredFile storeMotionPhoto(String relativeDir, String fileName, boolean gallery,
      PublicationRecorder recorder, MediaWriter writer) throws IOException {
    return storeInMediaStore(StoragePathUtils.normalizeRelativeDir(relativeDir),
        StoragePathUtils.sanitizeFileName(fileName, "motion.jpg"), "image/jpeg", gallery, recorder, writer);
  }

  interface PublicationRecorder { void record(String uri) throws IOException; }
  interface MediaWriter { long write(OutputStream output) throws IOException; }
  record StoredFile(String uri, long bytes) {}

  private StoredFile storeInMediaStore(
      String relativeDir, String fileName, String mimeType, boolean gallery,
      PublicationRecorder recorder, MediaWriter writer)
      throws IOException {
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

    Uri uri =
        context.getContentResolver().insert(collection, values);
    if (uri == null) {
      throw new IOException("Failed to create public download item");
    }

    long bytes;
    try {
      recorder.record(uri.toString());
      try (OutputStream output = context.getContentResolver().openOutputStream(uri, "w")) {
        if (output == null) throw new IOException("Failed to open public download output");
        bytes = writer.write(output);
      }
      ContentValues publishValues = new ContentValues();
      publishValues.put(MediaStore.Downloads.IS_PENDING, 0);
      if (context.getContentResolver().update(uri, publishValues, null, null) != 1) {
        throw new IOException("Failed to publish the media file");
      }
    } catch (Exception e) {
      try { context.getContentResolver().delete(uri, null, null); }
      catch (RuntimeException cleanup) { e.addSuppressed(cleanup); }
      if (e instanceof IOException ioException) {
        throw ioException;
      }
      throw new IOException("Failed to store public download", e);
    }

    return new StoredFile(uri.toString(), bytes);
  }

  private String buildRelativePath(String relativeDir) {
    return Environment.DIRECTORY_DOWNLOADS
        + "/"
        + StoragePathUtils.PUBLIC_DOWNLOADS_DIRECTORY_NAME
        + "/"
        + (relativeDir.isBlank() ? "" : relativeDir + "/");
  }

}
