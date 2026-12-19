package com.hhst.dydownloader.util;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import com.hhst.dydownloader.DYDownloaderApp;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

public final class StorageReferenceUtils {
  private static final Pattern PUBLIC_ITEM = Pattern.compile(
      "content://media/external(?:_primary)?/(?:images/media|video/media|downloads)/[1-9][0-9]{0,18}");

  private StorageReferenceUtils() {}

  public static boolean isContentReference(@Nullable String reference) {
    return reference != null && reference.startsWith("content://");
  }

  public static boolean isRemoteReference(@Nullable String reference) {
    return reference != null
        && (reference.startsWith("http://") || reference.startsWith("https://"));
  }

  public static Uri parseReference(@Nullable String reference) {
    if (reference == null || reference.isBlank()) {
      return Uri.EMPTY;
    }
    if (isContentReference(reference) || isRemoteReference(reference)) {
      return Uri.parse(reference);
    }
    return Uri.fromFile(new File(reference));
  }

  public static Uri buildPublicDownloadDirectoryUri(@Nullable String relativeDir) {
    String relativePath =
        Environment.DIRECTORY_DOWNLOADS + "/" + StoragePathUtils.PUBLIC_DOWNLOADS_DIRECTORY_NAME;
    String normalizedRelativeDir = StoragePathUtils.normalizeRelativeDir(relativeDir);
    if (!normalizedRelativeDir.isBlank()) {
      relativePath += "/" + normalizedRelativeDir;
    }
    return DocumentsContract.buildDocumentUri(
        "com.android.externalstorage.documents", "primary:" + relativePath);
  }

  public static File buildPublicDownloadDirectoryFile(@Nullable String relativeDir) {
    File rootDirectory = publicDownloadsRootDirectory();
    String normalizedRelativeDir = StoragePathUtils.normalizeRelativeDir(relativeDir);
    return normalizedRelativeDir.isBlank()
        ? rootDirectory
        : new File(rootDirectory, normalizedRelativeDir);
  }

  public static Uri buildPublicDownloadDirectoryShareUri(
      @NonNull Context context, @Nullable String relativeDir) {
    return FileProvider.getUriForFile(
        context,
        context.getPackageName() + ".fileprovider",
        buildPublicDownloadDirectoryFile(relativeDir));
  }

  public static String resolvePublicDownloadRelativeDir(
      @Nullable Context context, @Nullable String reference) {
    if (reference == null || reference.isBlank()) {
      return "";
    }
    if (!isContentReference(reference)) {
      return relativeDirFromFileReference(reference);
    }

    Context safeContext = context != null ? context : DYDownloaderApp.getInstance();
    if (safeContext == null) {
      return "";
    }
    try (Cursor cursor =
        safeContext
            .getContentResolver()
            .query(
                Uri.parse(reference),
                new String[] {android.provider.MediaStore.MediaColumns.RELATIVE_PATH},
                null,
                null,
                null)) {
      if (cursor == null || !cursor.moveToFirst()) {
        return "";
      }
      int columnIndex =
          cursor.getColumnIndex(android.provider.MediaStore.MediaColumns.RELATIVE_PATH);
      if (columnIndex < 0) {
        return "";
      }
      return normalizePublicDownloadsRelativePath(cursor.getString(columnIndex));
    } catch (Exception ignored) {
      return "";
    }
  }

  public static boolean exists(@Nullable Context context, @Nullable String reference) {
    if (reference == null || reference.isBlank()) {
      return false;
    }
    if (!isContentReference(reference)) {
      File file = new File(reference);
      return file.exists() && file.isFile();
    }
    Context safeContext = context != null ? context : DYDownloaderApp.getInstance();
    if (safeContext == null) {
      return false;
    }
    try (InputStream inputStream =
        safeContext.getContentResolver().openInputStream(Uri.parse(reference))) {
      return inputStream != null;
    } catch (Exception ignored) {
      return false;
    }
  }

  public static boolean delete(@Nullable Context context, @Nullable String reference) {
    if (reference == null || reference.isBlank()) {
      return false;
    }
    Context safeContext = context != null ? context : DYDownloaderApp.getInstance();
    if (!isContentReference(reference)) {
      File file = new File(reference);
      return !file.exists() || file.delete();
    }
    if (safeContext == null) return false;
    try {
      return safeContext.getContentResolver().delete(Uri.parse(reference), null, null) > 0;
    } catch (Exception ignored) {
      return false;
    }
  }

  /** Explicit user deletion only. Inspect every unshared member before touching any public file. */
  public static boolean deleteOwnedFiles(@Nullable Context context, List<String> references) {
    var plan = new ArrayList<BooleanSupplier>(references.size());
    try {
      for (String ref : references) {
        if (ref == null || ref.isBlank() || isRemoteReference(ref)) return false;
        if (isContentReference(ref)) {
          if (context == null || !PUBLIC_ITEM.matcher(ref).matches()
              || !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) return false;
          if (!prepareMediaDelete(context, Uri.parse(ref), plan)) return false;
        } else {
          File file = new File(ref);
          if (!file.isAbsolute()) return false;
          var path = file.toPath();
          if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) continue;
          if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
              || !Files.isWritable(path.getParent())) return false;
          plan.add(() -> file.delete() || Files.notExists(path, LinkOption.NOFOLLOW_LINKS));
        }
      }
      for (var action : plan) if (!action.getAsBoolean()) return false;
      return true;
    } catch (SecurityException | IllegalArgumentException | IllegalStateException
        | android.database.sqlite.SQLiteException unavailable) {
      return false;
    }
  }

  private static boolean prepareMediaDelete(Context context, Uri uri, List<BooleanSupplier> plan) {
    var resolver = context.getContentResolver();
    long id = ContentUris.parseId(uri);
    var args = new Bundle();
    args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
    args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);
    args.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaColumns._ID + " = ?");
    args.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[]{Long.toString(id)});
    String[] columns = {MediaColumns._ID, MediaColumns.OWNER_PACKAGE_NAME, MediaColumns.DISPLAY_NAME,
        MediaColumns.IS_PENDING, MediaColumns.IS_TRASHED};
    // An item URI can throw even for an already removed file. Query its exact collection ID,
    // without filtering by owner, so a visible foreign row is never treated as absent.
    try (Cursor row = resolver.query(ContentUris.removeId(uri), columns, args, null)) {
      if (row == null) return false;
      if (row.getCount() == 0) return true;
      if (row.getCount() != 1 || !row.moveToFirst() || row.getLong(0) != id
          || !context.getPackageName().equals(row.getString(1))
          || row.getInt(3) != 0 || row.getInt(4) != 0) return false;
      String name = row.getString(2);
      if (name == null || name.isBlank()) return false;
      String where = MediaColumns.OWNER_PACKAGE_NAME + " = ? AND " + MediaColumns.DISPLAY_NAME
          + " = ? AND " + MediaColumns.IS_PENDING + " = 0 AND " + MediaColumns.IS_TRASHED + " = 0";
      plan.add(() -> resolver.delete(uri, where, new String[]{context.getPackageName(), name}) == 1);
      return true;
    }
  }

  public static Uri toShareableUri(Context context, String reference) {
    if (isContentReference(reference)) {
      return Uri.parse(reference);
    }
    return FileProvider.getUriForFile(
        context, context.getPackageName() + ".fileprovider", new File(reference));
  }

  public static String resolveMimeType(Context context, String reference) {
    if (reference == null || reference.isBlank()) {
      return "*/*";
    }
    Uri uri = parseReference(reference);
    String fromResolver = context.getContentResolver().getType(uri);
    if (fromResolver != null && !fromResolver.isBlank()) {
      return fromResolver;
    }
    String fileName = displayName(context, reference);
    String extension = MimeTypeMap.getFileExtensionFromUrl(fileName);
    if (extension != null && !extension.isBlank()) {
      String mimeType =
          MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase(Locale.ROOT));
      if (mimeType != null && !mimeType.isBlank()) {
        return mimeType;
      }
    }
    return "*/*";
  }

  public static String displayName(@Nullable Context context, @Nullable String reference) {
    if (reference == null || reference.isBlank()) {
      return "";
    }
    if (!isContentReference(reference)) {
      return new File(reference).getName();
    }
    Context safeContext = context != null ? context : DYDownloaderApp.getInstance();
    if (safeContext == null) {
      return "";
    }
    try (Cursor cursor =
        safeContext
            .getContentResolver()
            .query(
                Uri.parse(reference),
                new String[] {OpenableColumns.DISPLAY_NAME},
                null,
                null,
                null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int columnIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
        if (columnIndex >= 0) {
          return cursor.getString(columnIndex);
        }
      }
    } catch (Exception ignored) {
    }
    return "";
  }

  private static String relativeDirFromFileReference(@NonNull String reference) {
    File file = new File(reference);
    File directory = file.isDirectory() ? file : file.getParentFile();
    if (directory == null) {
      return "";
    }

    File downloadsRoot = publicDownloadsRootDirectory();
    String rootPath = downloadsRoot.getAbsolutePath().replace('\\', '/');
    String directoryPath = directory.getAbsolutePath().replace('\\', '/');
    if (!directoryPath.equals(rootPath) && !directoryPath.startsWith(rootPath + "/")) {
      return "";
    }
    String relative = directoryPath.substring(rootPath.length());
    if (relative.startsWith("/")) {
      relative = relative.substring(1);
    }
    return StoragePathUtils.normalizeRelativeDir(relative);
  }

  private static String normalizePublicDownloadsRelativePath(@Nullable String relativePath) {
    String normalized = relativePath == null ? "" : relativePath.replace('\\', '/').trim();
    if (normalized.isBlank()) {
      return "";
    }
    String publicRoot =
        Environment.DIRECTORY_DOWNLOADS + "/" + StoragePathUtils.PUBLIC_DOWNLOADS_DIRECTORY_NAME;
    if (normalized.startsWith(publicRoot + "/")) {
      normalized = normalized.substring(publicRoot.length() + 1);
    } else if (normalized.equals(publicRoot)) {
      normalized = "";
    }
    if (normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    return StoragePathUtils.normalizeRelativeDir(normalized);
  }

  public static File publicDownloadsRootDirectory() {
    return new File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        StoragePathUtils.PUBLIC_DOWNLOADS_DIRECTORY_NAME);
  }
}
