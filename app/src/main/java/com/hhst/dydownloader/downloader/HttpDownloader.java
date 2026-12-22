package com.hhst.dydownloader.downloader;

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
  private static final int IO_BUFFER_SIZE = 32 * 1024;
  private static final int VIDEO_PREFIX = 16 * 1024;
  private final OkHttpClient client;
  private final PlatformRequestContext requestContext;
  private final Set<Call> activeCalls = new HashSet<>();
  private volatile boolean cancelled;
  private final java.util.concurrent.ConcurrentMap<File,com.hhst.dydownloader.util.LocalImage.Details> streamed = new java.util.concurrent.ConcurrentHashMap<>();
  private final java.util.concurrent.ConcurrentMap<File,PlayableVideo.Dimensions> videoProbes = new java.util.concurrent.ConcurrentHashMap<>();
  public PlayableVideo.Dimensions takeVideo(File file) { return videoProbes.remove(file); }
  private final java.util.concurrent.atomic.AtomicInteger stills = new java.util.concurrent.atomic.AtomicInteger();
  private java.util.function.LongConsumer probeTime;
  public void enableConcurrentInspection(int count, java.util.function.LongConsumer probeTime) {
    stills.set(count);
    this.probeTime = probeTime;
  }
  public com.hhst.dydownloader.util.LocalImage.Details takeImage(File file) { return streamed.remove(file); }
  // Only a full, fresh transfer has a digest. Partial/resumed files use normal verification.
  private final java.util.concurrent.ConcurrentMap<File,String> fingerprints =
      new java.util.concurrent.ConcurrentHashMap<>();

  public String takeFingerprint(File file) { return fingerprints.remove(file); }

  private static java.security.MessageDigest newDigest() {
    try { return java.security.MessageDigest.getInstance("SHA-256"); }
    catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
  }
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
    try (var checks = new Inspection()) {
      try {
        downloadToFile(url, outputFile, partial, metadata, callback, kind, retainPartial, checks);
      } finally {
        transferObserver.accept(Stage.REQUEST_FINISHED);
        if (checks.diskFailed) metadata.delete();
        if (checks.diskFailed || !retainPartial || !metadata.isFile()) partial.delete();
      }
      // Only the closed file after the atomic rename is safe to copy. The album
      // writer can start now, but cannot release the pending row until verified.
      if (callback != null) callback.onStaged(outputFile);
      checks.collect(outputFile);
      return outputFile;
    }
  }

  private final class Inspection implements AutoCloseable {
    final StreamedJpeg preview = new StreamedJpeg();
    final StreamedVideo video = new StreamedVideo();
    long started;
    boolean readFailed;
    boolean diskFailed;

    // A close error can be suppressed by a simultaneous network exception.
    // Never re-use the prefix after an unsuccessful storage operation.
    OutputStream guard(OutputStream disk) {
      return new java.io.FilterOutputStream(disk) {
        @Override public void write(byte[] bytes, int off, int len) throws IOException {
          try { out.write(bytes, off, len); }
          catch (IOException e) { diskFailed = true; throw e; }
        }
        @Override public void flush() throws IOException {
          try { out.flush(); }
          catch (IOException e) { diskFailed = true; throw e; }
        }
        @Override public void close() throws IOException {
          try { out.close(); }
          catch (IOException e) { diskFailed = true; throw e; }
        }
      };
    }

    void collect(File file) {
      if (started == 0) return;
      if (video.started()) {
        var dimensions = video.result();
        if (dimensions != null) videoProbes.put(file, dimensions);
      } else {
        var details = preview.result();
        if (details != null) streamed.put(file, details);
      }
      probeTime.accept(System.nanoTime() - started);
    }

    @Override public void close() {
      started = 0;
      preview.close();
      video.close();
    }
  }

  private synchronized Call registerCall(Request request) throws java.io.InterruptedIOException {
    checkActive();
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
      ExpectedContent expectedContent, boolean retainPartial, Inspection checks) throws IOException {
    if (outputFile.getParentFile() != null) {
      outputFile.getParentFile().mkdirs();
    }

    Request.Builder requestBuilder = new Request.Builder().url(url).get()
        .tag(MediaReadTimeout.class, new MediaReadTimeout())
        .tag(PlatformRequestContext.class, requestContext)
        .tag(okhttp3.EventListener.Factory.class, trace);
    applyHeaders(requestBuilder, url);

    Request request = requestBuilder.build();
    fingerprints.remove(outputFile);
    streamed.remove(outputFile);
    videoProbes.remove(outputFile);
    ResumeInfo saved = retainPartial ? readResumeInfo(tmpFile, metadata) : null;
    if (saved != null) {
      transferObserver.accept(Stage.REQUEST_STARTED);
      try {
        resume(request, tmpFile, callback, expectedContent, saved, tmpFile.length(), true, checks);
        return finish(outputFile, tmpFile, metadata, callback, expectedContent, saved.bytes());
      } catch (ResumeMismatch invalid) {
        // No bytes were appended. The selected exact URL gets one complete retry.
      }
    }
    tmpFile.delete();
    metadata.delete();
    if (callback != null) callback.onFreshRequest(request.url().encodedPath());
    var initialCall = registerCall(request);
    transferObserver.accept(Stage.REQUEST_STARTED);
    long length;
    boolean resumed = false;
    try (Response response = initialCall.execute()) {
      transferObserver.accept(Stage.RESPONSE_HEADERS);
      if (!response.isSuccessful()) {
        throw new IOException("Download failed: " + response.code());
      }
      if (response.body() == null) {
        throw new IOException("Download failed: empty body");
      }
      String headerError = responseIssue(response, expectedContent);
      if (headerError != null) throw new IOException(headerError);
      if (response.code() == 206 || response.header("Content-Range") != null) {
        throw new IOException("Unexpected partial media response");
      }

      length = response.body().contentLength();
      long usable = outputFile.getAbsoluteFile().getParentFile().getUsableSpace();
      if (usable > 0 && length > usable) throw new IOException("下载目录剩余空间不足");
      ResumeInfo checkpoint = ResumeInfo.from(response, length);
      if (retainPartial && checkpoint != null) checkpoint.save(metadata);
      try {
        var digest = retainPartial && expectedContent != null && length > 0 && length <= (probeTime == null ? (16L << 20) : 524288L)
            ? newDigest() : null;
        transfer(initialCall, response, tmpFile, callback, length, 0, expectedContent, digest, checks);
        if (digest != null) fingerprints.put(outputFile, java.util.HexFormat.of().formatHex(digest.digest()));
      } catch (IOException interrupted) {
        // Never let a partial decoder result authenticate the missing suffix.
        checks.close();
        long offset = tmpFile.length();
        if (offset == 0) metadata.delete();
        if (checks.diskFailed || !checks.readFailed || checkpoint == null
            || (initialCall.isCanceled() && !(interrupted instanceof MediaReadTimeout.ReadTimeout))
            || Thread.currentThread().isInterrupted()
            || offset <= 0 || offset >= length) throw interrupted;
        response.close();
        try {
          resume(request, tmpFile, callback, expectedContent, checkpoint, offset, false, checks);
          resumed = true;
        } catch (ResumeMismatch invalid) {
          metadata.delete();
          throw invalid;
        }
      }
    } finally { unregisterCall(initialCall); }

    return finish(outputFile, tmpFile, metadata, callback, resumed ? expectedContent : null, length);
  }

  private File finish(File outputFile, File partial, File metadata,
      ProgressCallback callback, ExpectedContent kind, long expectedBytes) throws IOException {
    checkActive();
    metadata.delete();
    long size = partial.length();
    if (expectedBytes >= 0 && size != expectedBytes) throw new IOException("暂存媒体写入不完整");
    if (kind != null) validatePrefix(kind, readHeader(partial,
        kind == ExpectedContent.PLAYABLE_VIDEO ? VIDEO_PREFIX : 96));
    java.nio.file.Files.move(partial.toPath(), outputFile.toPath(),
        java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    if (callback != null) {
      callback.onProgress(100, size, size);
    }
    return outputFile;
  }

  // A strong validator is scoped to the selected resource. A resolver URL may
  // redirect to a different file carrying the same ETag and byte count.
  private record ResumeInfo(long bytes, String etag, String target) {
    static ResumeInfo from(Response response, long length) {
      if (length <= 0 || !"bytes".equalsIgnoreCase(response.header("Accept-Ranges"))) return null;
      String validator = response.header("ETag", "");
      if (!strong(validator) || response.headers("ETag").size() != 1) return null;
      return new ResumeInfo(length, validator, targetId(response));
    }

    static boolean strong(String value) {
      return value.length() >= 2 && value.charAt(0) == '"' && value.indexOf('"', 1) == value.length() - 1;
    }

    static String targetId(Response response) {
      var url = response.request().url();
      String key = url.fragment() == null ? url.toString() : url.newBuilder().fragment(null).build().toString();
      return java.util.HexFormat.of().formatHex(newDigest().digest(
          key.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    void save(File metadata) throws IOException {
      java.nio.file.Files.write(metadata.toPath(), (bytes + "\n" + etag + "\n" + target)
          .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }
  private static final class ResumeMismatch extends IOException {
    ResumeMismatch() { super("Resume response does not match the original file"); }
    ResumeMismatch(IOException cause) { super(cause.getMessage(), cause); }
  }

  private static ResumeInfo readResumeInfo(File partial, File metadata) {
    if (!metadata.isFile()) return null;
    try {
      var lines = java.nio.file.Files.readAllLines(metadata.toPath());
      // Legacy checkpoints cannot prove which redirect target supplied the prefix.
      if (lines.size() != 3 || lines.get(2).length() != 64) return null;
      long bytes = Long.parseLong(lines.get(0));
      long offset = partial.length();
      String etag = lines.get(1);
      return offset > 0 && offset < bytes && ResumeInfo.strong(etag)
          ? new ResumeInfo(bytes, etag, lines.get(2)) : null;
    } catch (IOException | NumberFormatException invalid) {
      return null;
    }
  }

  private void resume(Request request, File partial, ProgressCallback callback,
      ExpectedContent kind, ResumeInfo checkpoint, long offset, boolean restored, Inspection inspection) throws IOException {
    long length = checkpoint.bytes();
    if (offset <= 0 || offset >= length) throw new ResumeMismatch();
    Request remaining = request.newBuilder().header("Range", "bytes=" + offset + "-")
        .tag(MediaReadTimeout.class, new MediaReadTimeout())
        .header("If-Range", checkpoint.etag()).build();
    Call call = registerCall(remaining);
    try (Response response = call.execute()) {
      transferObserver.accept(Stage.RESPONSE_HEADERS);
      String expectedRange = "bytes " + offset + "-" + (length - 1) + "/" + length;
      if (response.code() != 206 || response.body() == null
          || !response.headers("Content-Range").equals(java.util.List.of(expectedRange))
          || !response.headers("ETag").equals(java.util.List.of(checkpoint.etag()))
          || !checkpoint.target().equals(ResumeInfo.targetId(response))
          || (response.body().contentLength() >= 0 && response.body().contentLength() != length - offset)
          || responseIssue(response, kind) != null) {
        throw new ResumeMismatch();
      }
      int prefixLength = kind == ExpectedContent.PLAYABLE_VIDEO ? VIDEO_PREFIX : 96;
      // A recovered job has no draft. A cut within the first block also has
      // no checked signature. Validate and offer it once, before the payload.
      if (kind != null && (restored || offset < prefixLength)) {
        checkActive();
        int need = (int) Math.min(length, prefixLength);
        byte[] head = readHeader(partial, need);
        if (head.length != Math.min(need, offset)) throw new ResumeMismatch();
        if (head.length < need) {
          // peekBody leaves the real source intact; transfer still checks all
          // byte counts and atomically installs only the completed file.
          int missing = need - head.length;
          try (var peek = response.peekBody(missing)) {
            byte[] suffix = peek.bytes();
            if (suffix.length != missing) throw new java.io.EOFException("Incomplete media header");
            head = java.util.Arrays.copyOf(head, need);
            System.arraycopy(suffix, 0, head, need - missing, missing);
          }
        }
        try { validatePrefix(kind, head); }
        catch (IOException rejected) { throw new ResumeMismatch(rejected); }
        if (callback != null) callback.onSignature(head);
      }
      transfer(call, response, partial, callback, length, offset, kind, null, inspection);
    } finally { unregisterCall(call); }
  }

  OutputStream openStaging(File file, long offset) throws IOException {
    if (offset > 0 && file.length() != offset) throw new ResumeMismatch();
    return new FileOutputStream(file, offset > 0);
  }

  private void transfer(Call call, Response response, File file, ProgressCallback callback,
      long total, long offset, ExpectedContent kind, java.security.MessageDigest digest, Inspection inspection) throws IOException {
    // An append still needs the disk guard but cannot use a streamed probe.
    Inspection checks = offset == 0 ? inspection : null;
    long received = offset;
    int lastProgress = -1;
    if (callback != null && total > 0 && offset == 0) callback.onProgress(0, 0, total);
    try (InputStream input = MediaReadTimeout.input(call, response);
        var disk = inspection.guard(openStaging(file, offset))) {
      OutputStream output = digest == null ? disk : new java.security.DigestOutputStream(disk, digest);
      if (kind != null && offset == 0) {
        byte[] prefix = new byte[kind == ExpectedContent.PLAYABLE_VIDEO ? VIDEO_PREFIX : 96];
        int length = readBlock(input, output, prefix, checks, total);
        if (length < prefix.length && length < total) {
          // A short, clean EOF is a transport error, even before the complete
          // signature arrives. Only an identity-checked resume can publish it.
          output.write(prefix, 0, length);
          checks.readFailed = true;
          throw new java.io.EOFException("Incomplete media header");
        }
        boolean eof = length < prefix.length;
        if (eof) prefix = java.util.Arrays.copyOf(prefix, length);
        validatePrefix(kind, prefix);
        if (callback != null) callback.onSignature(prefix);
        // Only the last two JPEGs need to overlap checks with transfer. Earlier
        // items already have subsequent network requests to mask their decode.
        if (probeTime != null && kind == ExpectedContent.IMAGE && checks != null && stills.getAndDecrement() <= 2
            && total <= (16L << 20) && total > 524288 && "image/jpeg".equals(imageMime(prefix))) {
          var preview = checks.preview;
          preview.start();
          if (preview.started()) {
            output = preview.mirror(output);
            checks.started = System.nanoTime();
          }
        }
        output.write(prefix);
        received = prefix.length;
        if (callback != null && received > 0) {
          lastProgress = transferProgress(received, total);
          callback.onProgress(lastProgress, received, total);
        }
        if (eof) {
          output.flush();
          return;
        }
      }
      // Read successive Okio segments directly into a single disk block. The signature
      // above is flushed separately so cancellation can resume even the first block.
      long gate = probeTime != null && kind == ExpectedContent.PLAYABLE_VIDEO && checks != null && total >= (1L << 20)
          ? Math.max(384L << 10, total - (2L << 20)) : Long.MAX_VALUE;
      long bodyStart = System.nanoTime();
      long videoCheck = gate;
      long nextReport = lastProgress < 0 ? 0 : System.nanoTime() + 100_000_000L;
      // Fewer file writes on long transfers. Preserve one-byte overflow detection on tiny bodies.
      long left = total - received;
      int block = left >= 4L * 1024 * 1024 ? 128 * 1024 : IO_BUFFER_SIZE;
      byte[] buffer = new byte[left >= 0 && left < block ? (int) left + 1 : block];
      for (int count; (count = readBlock(input, output, buffer, checks, total - received)) != 0; ) {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
        output.write(buffer, 0, count);
        received += count;
        if (received >= videoCheck) {
          var video = checks.video;
          if (videoCheck == gate && received < total
              && (System.nanoTime() - bodyStart) * ((double) (total - received) / received) < 300_000_000L) {
            video.open(file, total);
            if (video.started()) checks.started = System.nanoTime();
          }
          if (video.started()) {
            // The disk stream has no unflushed Java buffer.
            video.advance(received);
            videoCheck = received + (128 << 10);
          } else {
            videoCheck = Long.MAX_VALUE;
          }
        }
        int progress = transferProgress(received, total);
        if (callback != null && progress != lastProgress
            && (progress == 99 || System.nanoTime() >= nextReport)) {
          nextReport = System.nanoTime() + 100_000_000L;
          lastProgress = progress;
          callback.onProgress(progress, received, total);
        }
        // Only a short readBlock has already witnessed EOF. At a full
        // boundary the next read remains mandatory to reject extra bytes.
        if (count < buffer.length) break;
      }
      if (total >= 0 && received != total) {
        if (checks != null) checks.readFailed = received < total;
        throw new IOException("Media body length does not match response");
      }
      output.flush();
      if (checks != null && checks.video.started()) checks.video.advance(received);
    }
  }

  private void checkActive() throws java.io.InterruptedIOException {
    if (cancelled || Thread.currentThread().isInterrupted()) {
      throw new java.io.InterruptedIOException("Download cancelled");
    }
  }

  /** Keep every completed read when the connection fails in the middle of a disk block. */
  private int readBlock(InputStream input, OutputStream output, byte[] buffer,
      Inspection checks, long remaining) throws IOException {
    checkActive();
    int used = 0;
    try {
      // The first excess byte already proves a bad response. Do not wait
      // for another network read to fill a 32 KiB block on an invalid tail.
      int limit = remaining >= 0 && remaining < buffer.length ? (int) remaining + 1 : buffer.length;
      while (used < limit) {
        int count = input.read(buffer, used, limit - used);
        if (count > 0) used += count;
        // Cancellation may arrive while this segment is in flight. Preserve
        // just those bytes but do not start the next read or a decoder.
        checkActive();
        if (count < 0) break;
      }
    } catch (IOException interrupted) {
      if (remaining >= 0 && used > remaining) throw new IOException("Media exceeds declared length", interrupted);
      if (used > 0) {
        try { output.write(buffer, 0, used); }
        catch (IOException diskError) {
          diskError.addSuppressed(interrupted);
          throw diskError;
        }
      }
      if (checks != null) checks.readFailed = true;
      throw interrupted;
    }
    if (remaining >= 0 && used > remaining) throw new IOException("Media exceeds declared length");
    return used;
  }

  private static int transferProgress(long received, long total) {
    return total <= 0 ? 1 : (int) Math.min(99, Math.max(1, received * 100.0 / total));
  }

  private static boolean containsBvc2Configuration(byte[] prefix, int length) {
    if (length < 12 || !isIsoMedia(prefix)) return false;
    var header = java.nio.ByteBuffer.wrap(prefix);
    for (int offset = 4; offset + 8 < length; offset++) {
      if (prefix[offset] == 0x62 && header.getInt(offset) == 0x62763243 && prefix[offset + 4] == 1) { // bv2C configuration box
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

  private static String responseIssue(Response response, ExpectedContent kind) {
    String coding = response.header("Content-Encoding");
    if (coding != null && (!"identity".equalsIgnoreCase(coding)
        || response.headers("Content-Encoding").size() != 1)) return "Unsupported media Content-Encoding";
    String length = response.header("Content-Length");
    if (length != null) {
      if (response.header("Transfer-Encoding") != null || response.headers("Content-Length").size() != 1
          || length.isEmpty() || length.charAt(0) < '0' || length.charAt(0) > '9') return "Invalid Content-Length";
      try {
        if (Long.parseLong(length) != response.body().contentLength()) return "Inconsistent Content-Length";
      } catch (NumberFormatException malformed) {
        return "Invalid Content-Length";
      }
    }
    String type = response.header("Content-Type", "");
    return kind == null || kind.isCompatibleContentType(type) ? null : "Unexpected content type: " + type;
  }

  private static void validatePrefix(ExpectedContent kind, byte[] prefix) throws IOException {
    if (!kind.matchesSignature(prefix)) throw new IOException("Unexpected file signature");
    if (kind == ExpectedContent.PLAYABLE_VIDEO && containsBvc2Configuration(prefix, prefix.length)) {
      throw new IOException("视频源使用系统不支持的 BVC2 编码");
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
    default void onFreshRequest(String path) {}
    default void onSignature(byte[] prefix) {}
    default void onStaged(File file) {}
  }
}
