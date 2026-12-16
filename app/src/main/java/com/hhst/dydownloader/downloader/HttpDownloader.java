package com.hhst.dydownloader.downloader;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class HttpDownloader {
  private static final int IO_BUFFER_SIZE = 64 * 1024;
  private final OkHttpClient client;
  private final PlatformRequestContext requestContext;
  private final Set<Call> activeCalls = new HashSet<>();
  private boolean cancelled;
  private final java.util.function.Consumer<Stage> transferObserver;
  private final okhttp3.EventListener.Factory trace;

  public HttpDownloader(OkHttpClient client, PlatformRequestContext requestContext) {
    this(client, requestContext, ignored -> {}, null);
  }

  public HttpDownloader(OkHttpClient client, PlatformRequestContext requestContext,
      java.util.function.Consumer<Stage> transferObserver, okhttp3.EventListener.Factory trace) {
    this.client = client;
    this.transferObserver = transferObserver;
    this.trace = trace;
    this.requestContext =
        requestContext == null
            ? new PlatformRequestContext("", "", "", java.util.List.of())
            : requestContext;
  }

  private static byte[] readHeader(File file, int length) throws IOException {
    try (InputStream inputStream = new FileInputStream(file)) {
      return inputStream.readNBytes(length);
    }
  }

  private static boolean isIsoMedia(byte[] header) {
    return header.length >= 12 && header[4] == 'f' && header[5] == 't'
        && header[6] == 'y' && header[7] == 'p';
  }

  private static String isoImageMime(byte[] header) {
    if (!isIsoMedia(header)) return "";
    String mime = "";
    int boxLength = java.nio.ByteBuffer.wrap(header, 0, 4).getInt();
    for (int i = 8; i + 4 <= Math.min(boxLength, header.length); i += 4) {
      if (i == 12) continue; // minor version
      String brand = new String(header, i, 4, java.nio.charset.StandardCharsets.US_ASCII);
      switch (brand) {
        case "avif", "avis": return "image/avif";
        case "heic", "heix", "hevc", "hevx": mime = "image/heic"; break;
        case "mif1", "msf1": if (mime.isEmpty()) mime = "image/heif"; break;
        default: break;
      }
    }
    return mime;
  }

  private static boolean startsWith(byte[] value, byte... prefix) {
    if (value.length < prefix.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (value[i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }

  public static String imageMime(File file) throws IOException {
    return imageMime(readHeader(file, 96));
  }

  public static String imageMime(byte[] header) {
    String iso = isoImageMime(header);
    if (!iso.isEmpty()) return iso;
    if (startsWith(header, (byte) 0xFF, (byte) 0xD8, (byte) 0xFF)) return "image/jpeg";
    if (startsWith(header, (byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G')) return "image/png";
    if (startsWith(header, (byte) 'G', (byte) 'I', (byte) 'F', (byte) '8')) return "image/gif";
    if (startsWith(header, (byte) 'B', (byte) 'M')) return "image/bmp";
    if (startsWith(header, (byte) 'I', (byte) 'I', (byte) 42, (byte) 0)
        || startsWith(header, (byte) 'M', (byte) 'M', (byte) 0, (byte) 42)) return "image/tiff";
    if (startsWith(header, (byte) 'R', (byte) 'I', (byte) 'F', (byte) 'F') && header.length >= 12
        && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') return "image/webp";
    return "";
  }

  public File download(
      String url, File outputFile, ProgressCallback callback, ExpectedContent expectedContent)
      throws IOException {
    return download(url, outputFile, callback, expectedContent, false);
  }

  public File downloadResumable(
      String url, File outputFile, ProgressCallback callback, ExpectedContent expectedContent)
      throws IOException {
    return download(url, outputFile, callback, expectedContent, true);
  }

  private File download(String url, File outputFile, ProgressCallback callback,
      ExpectedContent kind, boolean retainPartial) throws IOException {
    File partial = new File(outputFile.getAbsolutePath() + ".part");
    File metadata = new File(outputFile.getAbsolutePath() + ".resume");
    try {
      return downloadToFile(url, outputFile, partial, metadata, callback, kind, retainPartial);
    } finally {
      transferObserver.accept(Stage.REQUEST_FINISHED);
      if (!retainPartial || !metadata.isFile()) partial.delete();
    }
  }

  private synchronized Call registerCall(Request request) throws java.io.InterruptedIOException {
    if (cancelled) throw new java.io.InterruptedIOException("Download cancelled");
    Call call = client.newCall(request);
    activeCalls.add(call);
    return call;
  }

  private synchronized void unregisterCall(Call call) { activeCalls.remove(call); }

  public synchronized void cancel() {
    cancelled = true;
    activeCalls.forEach(Call::cancel);
  }

  private File downloadToFile(
      String url, File outputFile, File tmpFile, File metadata, ProgressCallback callback,
      ExpectedContent expectedContent, boolean retainPartial) throws IOException {
    if (outputFile.getParentFile() != null) {
      outputFile.getParentFile().mkdirs();
    }

    Request.Builder requestBuilder = new Request.Builder().url(url).get()
        .tag(PlatformRequestContext.class, requestContext)
        .tag(okhttp3.EventListener.Factory.class, trace);
    applyHeaders(requestBuilder, url);

    Request request = requestBuilder.build();
    ResumeInfo saved = retainPartial ? readResumeInfo(tmpFile, metadata) : null;
    if (saved != null) {
      transferObserver.accept(Stage.REQUEST_STARTED);
      try {
        resume(request, tmpFile, callback, expectedContent, saved.etag(), tmpFile.length(), saved.bytes());
        return finish(outputFile, tmpFile, metadata, callback, expectedContent);
      } catch (ResumeMismatch invalid) {
        // No bytes were appended. The selected exact URL gets one complete retry.
      }
    }
    tmpFile.delete();
    metadata.delete();
    var initialCall = registerCall(request);
    transferObserver.accept(Stage.REQUEST_STARTED);
    try (Response response = initialCall.execute()) {
      transferObserver.accept(Stage.RESPONSE_HEADERS);
      if (!response.isSuccessful()) {
        throw new IOException("Download failed: " + response.code());
      }
      if (response.body() == null) {
        throw new IOException("Download failed: empty body");
      }
      validateResponseHeaders(response, expectedContent);
      if (response.code() == 206 || response.header("Content-Range") != null) {
        throw new IOException("Unexpected partial media response");
      }

      long length = response.body().contentLength();
      long usable = outputFile.getAbsoluteFile().getParentFile().getUsableSpace();
      if (usable > 0 && length > usable) throw new IOException("下载目录剩余空间不足");
      String etag = response.header("ETag", "");
      boolean supportsResume = length > 0 && etag.length() >= 2
          && etag.startsWith("\"") && etag.endsWith("\"")
          && "bytes".equalsIgnoreCase(response.header("Accept-Ranges", ""));
      if (retainPartial && supportsResume) {
        java.nio.file.Files.write(metadata.toPath(), (length + "\n" + etag).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
      try {
        transfer(response.body(), tmpFile, callback, length, 0, expectedContent);
      } catch (IOException interrupted) {
        long offset = tmpFile.length();
        if (offset == 0) metadata.delete();
        if (initialCall.isCanceled() || Thread.currentThread().isInterrupted()
            || offset <= 0 || offset >= length || !supportsResume) throw interrupted;
        response.close();
        try {
          resume(request, tmpFile, callback, expectedContent, etag, offset, length);
        } catch (ResumeMismatch invalid) {
          metadata.delete();
          throw invalid;
        }
      }
    } finally { unregisterCall(initialCall); }

    return finish(outputFile, tmpFile, metadata, callback, null);
  }

  private File finish(File outputFile, File partial, File metadata,
      ProgressCallback callback, ExpectedContent kind) throws IOException {
    metadata.delete();
    validateFileSignature(partial, kind);
    java.nio.file.Files.move(partial.toPath(), outputFile.toPath(),
        java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    if (callback != null) {
      callback.onProgress(100, outputFile.length(), outputFile.length());
    }
    return outputFile;
  }

  private record ResumeInfo(long bytes, String etag) {}
  private static final class ResumeMismatch extends IOException {
    ResumeMismatch() { super("Resume response does not match the original file"); }
  }

  private static ResumeInfo readResumeInfo(File partial, File metadata) {
    if (!metadata.isFile()) return null;
    try {
      var lines = java.nio.file.Files.readAllLines(metadata.toPath());
      if (lines.size() != 2) return null;
      long bytes = Long.parseLong(lines.get(0));
      long offset = partial.length();
      String etag = lines.get(1);
      return offset > 0 && offset < bytes && etag.length() >= 2
          && etag.startsWith("\"") && etag.endsWith("\"") ? new ResumeInfo(bytes, etag) : null;
    } catch (IOException | NumberFormatException invalid) {
      return null;
    }
  }

  private void resume(Request request, File partial, ProgressCallback callback,
      ExpectedContent kind, String etag, long offset, long length) throws IOException {
    Request remaining = request.newBuilder().header("Range", "bytes=" + offset + "-")
        .header("If-Range", etag).build();
    Call call = registerCall(remaining);
    try (Response response = call.execute()) {
      transferObserver.accept(Stage.RESPONSE_HEADERS);
      String expectedRange = "bytes " + offset + "-" + (length - 1) + "/" + length;
      if (response.code() != 206 || !expectedRange.equals(response.header("Content-Range"))
          || !etag.equals(response.header("ETag")) || response.body() == null) {
        throw new ResumeMismatch();
      }
      validateResponseHeaders(response, kind);
      transfer(response.body(), partial, callback, length, offset, kind);
    } finally { unregisterCall(call); }
  }

  private void transfer(okhttp3.ResponseBody body, File file, ProgressCallback callback,
      long total, long offset, ExpectedContent kind) throws IOException {
    long received = offset;
    int lastProgress = -1;
    if (callback != null && total > 0 && offset == 0) callback.onProgress(0, 0, total);
    try (InputStream input = body.byteStream();
        OutputStream output = new BufferedOutputStream(new FileOutputStream(file, offset > 0), IO_BUFFER_SIZE)) {
      if (kind != null && offset == 0) {
        byte[] prefix = new byte[kind == ExpectedContent.PLAYABLE_VIDEO ? 16 * 1024 : 96];
        int length = 0;
        while (length < prefix.length) {
          int count = input.read(prefix, length, prefix.length - length);
          if (count < 0) break;
          length += count;
        }
        if (length < prefix.length) prefix = java.util.Arrays.copyOf(prefix, length);
        if (!kind.matchesSignature(prefix)) throw new IOException("Unexpected file signature");
        if (kind == ExpectedContent.PLAYABLE_VIDEO && containsBvc2Configuration(prefix, prefix.length)) {
          throw new IOException("视频源使用系统不支持的 BVC2 编码");
        }
        output.write(prefix);
        received = prefix.length;
        if (callback != null && received > 0) {
          lastProgress = transferProgress(received, total);
          callback.onProgress(lastProgress, received, total);
        }
      }
      // Okio exposes one segment per read. Keep batching disk writes without a second 64 KiB array.
      byte[] buffer = new byte[8192];
      for (int count; (count = input.read(buffer)) != -1; ) {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
        output.write(buffer, 0, count);
        received += count;
        int progress = transferProgress(received, total);
        if (callback != null && progress != lastProgress) {
          lastProgress = progress;
          callback.onProgress(progress, received, total);
        }
      }
      if (total >= 0 && received != total) throw new IOException("Media body length does not match response");
    }
  }

  private static int transferProgress(long received, long total) {
    return total <= 0 ? 1 : (int) Math.min(99, Math.max(1, received * 100.0 / total));
  }

  private static boolean containsBvc2Configuration(byte[] prefix, int length) {
    if (length < 12 || !isIsoMedia(prefix)) return false;
    var header = java.nio.ByteBuffer.wrap(prefix);
    for (int offset = 4; offset + 8 < length; offset++) {
      if (header.getInt(offset) == 0x62763243 && prefix[offset + 4] == 1) { // bv2C configuration box
        int size = header.getInt(offset - 4);
        if (size > 8 && size <= length - offset + 4) return true;
      }
    }
    return false;
  }

  private void applyHeaders(Request.Builder rb, String url) {
    if (!requestContext.userAgent().isEmpty()) {
      rb.header("User-Agent", requestContext.userAgent());
    }
    if (!requestContext.referer().isEmpty()) {
      rb.header("Referer", requestContext.referer());
    }
    if (requestContext.shouldAttachCookie(url)) {
      rb.header("Cookie", requestContext.cookie());
    }
    // Avoid transparent gzip which may hide Content-Length.
    rb.header("Accept-Encoding", "identity");
  }

  private void validateResponseHeaders(Response response, ExpectedContent expectedContent)
      throws IOException {
    if (expectedContent == null) {
      return;
    }
    String contentType = response.header("Content-Type", "");
    if (!expectedContent.isCompatibleContentType(contentType)) {
      throw new IOException("Unexpected content type: " + contentType);
    }
  }

  private void validateFileSignature(File file, ExpectedContent expectedContent)
      throws IOException {
    if (expectedContent == null) {
      return;
    }
    if (!expectedContent.matchesSignature(file)) {
      throw new IOException("Unexpected file signature");
    }
  }

  public enum ExpectedContent {
    IMAGE {
      @Override
      boolean isCompatibleContentType(String contentType) {
        return isBinaryType(contentType, "image/");
      }

      @Override
      boolean matchesSignature(byte[] header) {
        return !imageMime(header).isEmpty();
      }
    },
    VIDEO,
    PLAYABLE_VIDEO;

    boolean isCompatibleContentType(String contentType) {
      return isBinaryType(contentType, "video/");
    }

    boolean matchesSignature(File file) throws IOException {
      return matchesSignature(readHeader(file, 96));
    }

    boolean matchesSignature(byte[] header) {
      return isIsoMedia(header) && isoImageMime(header).isEmpty();
    }

    static boolean isBinaryType(String contentType, String expectedPrefix) {
      if (contentType == null || contentType.isBlank()) {
        return true;
      }
      String normalized = contentType.toLowerCase(Locale.ROOT);
      if (normalized.startsWith(expectedPrefix)) {
        return true;
      }
      if (normalized.startsWith("text/")
          || normalized.contains("json")
          || normalized.contains("html")
          || normalized.contains("xml")) {
        return false;
      }
      return normalized.startsWith("application/octet-stream");
    }

  }

  public enum Stage { REQUEST_STARTED, RESPONSE_HEADERS, REQUEST_FINISHED }

  public interface ProgressCallback {
    void onProgress(int progress, long downloaded, long total);
  }
}
