package com.hhst.dydownloader.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.util.Size;
import com.hhst.dydownloader.downloader.HttpDownloader;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.IOException;

public final class LocalImage {
  private LocalImage() {}

  public static final class UnsupportedFormat extends IOException {
    UnsupportedFormat(IOException cause) { super(cause); }
  }

  public record Details(String mimeType, int width, int height) {}
  record Decoded(Bitmap bitmap, Details details) {}

  public static Bitmap decode(Context context, String reference, int maxEdge) throws IOException {
    var resolver = context.getContentResolver();
    ImageDecoder.Source source;
    android.net.Uri mediaUri = null;
    if (StorageReferenceUtils.isContentReference(reference)) {
      mediaUri = StorageReferenceUtils.parseReference(reference);
      source = ImageDecoder.createSource(resolver, mediaUri);
    } else {
      var file = new File(reference);
      if (file.isFile()) {
        source = ImageDecoder.createSource(file);
      } else {
        var replacement = findLegacyMediaUri(context, reference);
        if (replacement == null) throw new java.io.FileNotFoundException();
        mediaUri = replacement;
        source = ImageDecoder.createSource(resolver, replacement);
      }
    }
    try {
      return ImageDecoder.decodeBitmap(source,
          (decoder, info, ignored) -> configure(decoder, info.getSize(), maxEdge));
    } catch (java.io.FileNotFoundException missing) {
      throw missing;
    } catch (IOException failure) {
      try (FileInputStream input = mediaUri == null ? new FileInputStream(reference)
          : new android.os.ParcelFileDescriptor.AutoCloseInputStream(
              requireReadableDescriptor(resolver, mediaUri))) {
        var fallback = decodeClassic(input, maxEdge);
        if (fallback != null) return fallback.bitmap();
      } catch (IOException fallbackFailure) {
        failure.addSuppressed(fallbackFailure);
      }
      String mime = StorageReferenceUtils.resolveMimeType(context, reference);
      if (mime.startsWith("image/") && !ImageDecoder.isMimeTypeSupported(mime)) {
        throw new UnsupportedFormat(failure);
      }
      throw failure;
    }
  }

  private static android.os.ParcelFileDescriptor requireReadableDescriptor(
      android.content.ContentResolver resolver, android.net.Uri uri) throws IOException {
    var descriptor = resolver.openFileDescriptor(uri, "r");
    if (descriptor == null) throw new java.io.FileNotFoundException();
    return descriptor;
  }

  private static android.net.Uri findLegacyMediaUri(Context context, String path) {
    String root = android.os.Environment.getExternalStorageDirectory().getAbsolutePath() + "/";
    if (path.startsWith("/sdcard/")) path = root + path.substring("/sdcard/".length());
    if (!path.startsWith(root)) return null;
    int slash = path.lastIndexOf('/');
    if (slash < root.length()) return null;
    var collection = android.provider.MediaStore.Images.Media.getContentUri(
        android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
    try (var cursor = context.getContentResolver().query(collection, new String[]{"_id"},
        "relative_path=? AND _display_name=?",
        new String[]{path.substring(root.length(), slash + 1), path.substring(slash + 1)}, null)) {
      if (cursor == null || !cursor.moveToFirst()) return null;
      long id = cursor.getLong(0);
      return cursor.moveToNext() ? null : android.content.ContentUris.withAppendedId(collection, id);
    }
  }

  public static Details inspect(File file) throws IOException {
    try {
      return inspect(ImageDecoder.createSource(file));
    } catch (IOException primary) {
      try (var input = new FileInputStream(file)) {
        var fallback = decodeClassic(input, 64);
        if (fallback != null) {
          fallback.bitmap().recycle();
          return fallback.details();
        }
      } catch (IOException secondary) {
        primary.addSuppressed(secondary);
      }
      throw primary;
    }
  }

  /** Fallback for vendor ImageDecoder differences when framing and sampled pixels can be checked. */
  static Decoded decodeClassic(FileInputStream input, int edge) throws IOException {
    var channel = input.getChannel();
    long length = channel.size();
    if (length < 20) return null;
    byte[] head = input.readNBytes(96);
    if (head.length < 12) return null;
    String format;
    boolean iso = false;
    if (head[0] == (byte) 0xff && head[1] == (byte) 0xd8 && head[2] == (byte) 0xff) {
      channel.position(length - 2);
      if (input.read() != 0xff || input.read() != 0xd9) return null;
      format = "image/jpeg";
    } else if (head[0] == (byte) 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') {
      channel.position(length - 12);
      if (!java.util.Arrays.equals(input.readNBytes(12),
          new byte[]{0, 0, 0, 0, 'I', 'E', 'N', 'D', (byte) 0xae, 0x42, 0x60, (byte) 0x82})) return null;
      format = "image/png";
    } else if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
        && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
      long riffSize = Integer.toUnsignedLong(ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).getInt(4));
      if (riffSize + 8 != length) return null;
      format = "image/webp";
    } else {
      format = HttpDownloader.imageMime(head);
      iso = format.equals("image/avif") || format.equals("image/heic") || format.equals("image/heif");
      if (!iso || !completeIsoImage(channel, length)) return null;
    }
    channel.position(0);
    var options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    BitmapFactory.decodeStream(input, null, options);
    if (options.outWidth < 1 || options.outHeight < 1 || options.outMimeType == null
        || (iso ? !options.outMimeType.startsWith("image/") : !format.equals(options.outMimeType))) return null;
    var details = new Details(format, options.outWidth, options.outHeight);
    options.inJustDecodeBounds = false;
    options.inSampleSize = Math.max(1, Math.max(details.width(), details.height()) / edge);
    channel.position(0);
    Bitmap bitmap = BitmapFactory.decodeStream(input, null, options);
    return bitmap == null ? null : new Decoded(bitmap, details);
  }

  private static boolean completeIsoImage(java.nio.channels.FileChannel file, long length) throws IOException {
    var header = ByteBuffer.allocate(16);
    boolean metadata = false;
    for (long offset = 0; offset < length; ) {
      file.position(offset);
      header.clear().limit(8);
      while (header.hasRemaining() && file.read(header) > 0) {}
      if (header.hasRemaining()) return false;
      long size = Integer.toUnsignedLong(header.getInt(0));
      int kind = header.getInt(4);
      int headerSize = 8;
      if (size == 1) {
        header.limit(16);
        while (header.hasRemaining() && file.read(header) > 0) {}
        if (header.hasRemaining()) return false;
        size = header.getLong(8);
        headerSize = 16;
      } else if (size == 0) {
        size = length - offset;
      }
      if (size < headerSize || size > length - offset) return false;
      if (kind == 0x6d657461 && size > headerSize) metadata = true; // meta
      offset += size;
    }
    return metadata;
  }

  public static Details inspect(ImageDecoder.Source source) throws IOException {
    Details[] properties = new Details[1];
    var sample = ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
      Size size = info.getSize();
      properties[0] = new Details(info.getMimeType(), size.getWidth(), size.getHeight());
      decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
      decoder.setOnPartialImageListener(error -> false);
      decoder.setTargetSampleSize(Integer.highestOneBit(
          Math.max(1, Math.max(size.getWidth(), size.getHeight()) / 64)));
    });
    sample.recycle();
    return properties[0];
  }

  private static void configure(ImageDecoder decoder, Size size, int maxEdge) {
    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
    decoder.setOnPartialImageListener(error -> false);
    int width = size.getWidth();
    int height = size.getHeight();
    float scale = (float) maxEdge / Math.max(width, height);
    if (scale < 1f) {
      decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
          Math.max(1, Math.round(height * scale)));
    }
  }
}
