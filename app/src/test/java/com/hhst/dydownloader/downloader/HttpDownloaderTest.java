package com.hhst.dydownloader.downloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertNull;

import com.hhst.dydownloader.model.Platform;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class HttpDownloaderTest {
  private static final class Mirror implements HttpDownloader.ProgressCallback {
    final java.util.List<File> staged = new java.util.ArrayList<>();
    @Override public void onProgress(int progress, long received, long total) {}
    @Override public void onStaged(File file) {
      assertFalse(new File(file + ".part").exists());
      assertFalse(new File(file + ".resume").exists());
      org.junit.Assert.assertTrue(file.isFile());
      staged.add(file);
    }
  }

  @Test public void offerOnlyClosedCompleteStagingFilesToTheAlbumWriter() throws Exception {
    var data = new AtomicReference<>(jpegBytes());
    var client = new OkHttpClient.Builder().addInterceptor(chain ->
        response(chain.request(), 200, "image/jpeg", data.get(), null)).build();
    var fetcher = new HttpDownloader(client, null);
    var mirror = new Mirror();
    File file = File.createTempFile("verified-mirror", ".jpg");
    try {
      fetcher.downloadResumable("https://example.com/still.jpg", file, mirror,
          HttpDownloader.ExpectedContent.IMAGE);
      assertEquals(java.util.List.of(file), mirror.staged);
      data.set(new byte[]{0, 1, 2, 3});
      try {
        fetcher.downloadResumable("https://example.com/still.jpg", file, mirror,
            HttpDownloader.ExpectedContent.IMAGE);
        fail("Bad response must never reach the album");
      } catch (IOException rejected) {
        assertEquals(java.util.List.of(file), mirror.staged);
        org.junit.Assert.assertArrayEquals(jpegBytes(), Files.readAllBytes(file.toPath()));
      }
    } finally { Files.deleteIfExists(file.toPath()); }
  }

  @Test public void eachBufferBoundaryPreservesExactBytesAndDigestWithoutAndroidProbes() throws Exception {
    var data = new AtomicReference<byte[]>();
    var client = new OkHttpClient.Builder().addInterceptor(chain ->
        response(chain.request(), 200, "image/jpeg", data.get(), null)).build();
    var d = new HttpDownloader(client, null);
    File output = File.createTempFile("download-bounds", ".jpg");
    try {
      for (int length : new int[]{96, 97, 8191, 8192, 8193, 32767, 32768, 32769,
          32768 + 96, 65535, 65537, 524288, 524289, 4194321}) {
        var bytes = new byte[length];
        new java.util.Random(length).nextBytes(bytes);
        System.arraycopy(jpegBytes(),0,bytes,0,jpegBytes().length);
        data.set(bytes);
        d.downloadResumable("https://example.com/archive.jpg", output, null,
            HttpDownloader.ExpectedContent.IMAGE);
        org.junit.Assert.assertArrayEquals(bytes, Files.readAllBytes(output.toPath()));
        if (length <= 524288) {
          assertEquals(java.util.HexFormat.of().formatHex(
              java.security.MessageDigest.getInstance("SHA-256").digest(bytes)), d.takeFingerprint(output));
        }
      }
    } finally { Files.deleteIfExists(output.toPath()); }
  }

  @Test public void refusesUnsupportedVideoConfigAtUnalignedOffset() throws Exception {
    byte[] media = new byte[20001];
    var header = java.nio.ByteBuffer.wrap(media);
    header.putInt(24).putInt(0x66747970).putInt(0x69736f6d);
    header.position(8190);
    header.putInt(18).putInt(0x62763243).put((byte)1);
    var client = new OkHttpClient.Builder().addInterceptor(chain ->
        response(chain.request(), 200, "video/mp4", media, null)).build();
    var d = new HttpDownloader(client,null);
    var directory=Files.createTempDirectory("dfp-config");
    try {
      var rejected = org.junit.Assert.assertThrows(IOException.class,
          () -> d.downloadResumable("https://example.com/video.mp4",
              directory.resolve("movie.mp4").toFile(), null, HttpDownloader.ExpectedContent.PLAYABLE_VIDEO));
      org.junit.Assert.assertTrue(rejected.getMessage().contains("BVC2"));
      assertEquals(0, directory.toFile().list().length);
    } finally {
      for (File child : directory.toFile().listFiles()) child.delete();
      Files.delete(directory);
    }
  }

  @Test public void fingerprintMatchesSavedBytesAndIsConsumedOnce() throws Exception {
    var bytes = java.util.Arrays.copyOf(jpegBytes(), 131073);
    bytes[bytes.length - 1] = 9;
    var client = new OkHttpClient.Builder()
        .addInterceptor(chain -> response(chain.request(), 200, "image/jpeg", bytes, null)).build();
    var downloader = new HttpDownloader(client, null);
    File output = File.createTempFile("dfp-image", ".jpg");
    try {
      downloader.downloadResumable("https://example.com/image.jpg",output,null,HttpDownloader.ExpectedContent.IMAGE);
      org.junit.Assert.assertArrayEquals(bytes, Files.readAllBytes(output.toPath()));
      assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)),
          downloader.takeFingerprint(output));
      assertNull(downloader.takeFingerprint(output));
    } finally { Files.deleteIfExists(output.toPath()); }
  }


  @Test public void stopsReadingBogusBinaryBeforeDownloadingTheBody() throws Exception {
    var read = new java.util.concurrent.atomic.AtomicLong();
    int size = 4 * 1024 * 1024;
    var stream = okio.Okio.buffer(new okio.Source() {
      @Override public long read(okio.Buffer sink, long requested) {
        int bytes = (int) Math.min(Math.min(requested, 8192), size - read.get());
        if (bytes == 0) return -1;
        sink.write(new byte[bytes]);
        read.addAndGet(bytes);
        return bytes;
      }
      @Override public okio.Timeout timeout() { return okio.Timeout.NONE; }
      @Override public void close() {}
    });
    var client = new OkHttpClient.Builder().addInterceptor(chain ->
        response(chain.request(), 200, "application/octet-stream", new byte[0], null)
            .newBuilder().body(ResponseBody.create(stream, null, size)).build()).build();
    File directory = Files.createTempDirectory("invalid-prefix").toFile();
    File output = new File(directory, "image");
    try {
      IOException error = org.junit.Assert.assertThrows(IOException.class, () ->
          new HttpDownloader(client, null).downloadResumable("https://example.com/image", output,
              null, HttpDownloader.ExpectedContent.IMAGE));
      assertEquals("Unexpected file signature", error.getMessage());
      org.junit.Assert.assertTrue("Bytes read: " + read.get(), read.get() <= 8192);
      assertFalse(output.exists());
      assertFalse(new File(directory, "image.part").exists());
    } finally {
      for (File entry : directory.listFiles()) entry.delete();
      directory.delete();
    }
  }

  @Test public void oneTimeoutGuardForAnActiveStreamAndNoWorkInBetweenReads() throws Exception {
    var clock = new java.util.concurrent.atomic.AtomicLong(1);
    var fired = new java.util.concurrent.atomic.AtomicInteger();
    var t = new MediaReadTimeout.Watch(100, fired::incrementAndGet, clock::get);
    t.beginRead();
    clock.set(96);
    t.endRead();
    clock.set(200);
    assertEquals(100, t.review());
    t.beginRead();
    clock.set(299);
    assertEquals(1, t.review());
    clock.set(300);
    assertEquals(0, t.review());
    assertEquals(1, fired.get());
    t.endRead();
    t.close();
    assertEquals(0, t.review());
    assertEquals(1, fired.get());
  }

  @Test public void socketGuardSkipsMultiplexedConnectionsAndMismatchedOrExplicitTimeouts() {
    var t = new okio.ForwardingTimeout(new okio.AsyncTimeout());
    t.timeout(5, java.util.concurrent.TimeUnit.SECONDS);
    assertEquals(5_000_000_000L, MediaReadTimeout.duration(Protocol.HTTP_1_1, 5000, t));
    assertEquals(0, MediaReadTimeout.duration(Protocol.HTTP_1_1, 0, t));
    assertEquals(0, MediaReadTimeout.duration(Protocol.HTTP_1_1, 6000, t));
    assertEquals(0, MediaReadTimeout.duration(Protocol.HTTP_2, 5000, t));
    t.deadline(6, java.util.concurrent.TimeUnit.SECONDS);
    assertEquals(0, MediaReadTimeout.duration(Protocol.HTTP_1_1, 5000, t));
    t.clearDeadline();
    assertEquals(0, MediaReadTimeout.duration(Protocol.HTTP_1_1, 5000,
        new okio.Timeout().timeout(5000, java.util.concurrent.TimeUnit.MILLISECONDS)));
  }

  @Test public void resumesAtTheLastReceivedByteEvenInsideABlock() throws Exception {
    int cut = 524289;
    byte[] data = new byte[cut + 10013];
    new java.util.Random(17).nextBytes(data);
    System.arraycopy(jpegBytes(), 0, data, 0, jpegBytes().length);
    var at = new java.util.concurrent.atomic.AtomicInteger();
    var body = okio.Okio.buffer(new okio.Source() {
      @Override public long read(okio.Buffer sink, long count) throws IOException {
        int n = (int) Math.min(count, cut - at.get());
        if (n == 0) throw new java.io.EOFException("truncated within a block");
        sink.write(data, at.getAndAdd(n), n);
        return n;
      }
      @Override public okio.Timeout timeout() { return okio.Timeout.NONE; }
      @Override public void close() {}
    });
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      if (request.header("Range") == null) {
        return response(request, 200, "image/jpeg", data, null).newBuilder()
            .header("Accept-Ranges", "bytes").header("ETag", "\"exact\"")
            .body(ResponseBody.create(body, null, data.length)).build();
      }
      assertEquals("bytes=" + cut + "-", request.header("Range"));
      assertEquals("\"exact\"", request.header("If-Range"));
      return response(request, 206, "image/jpeg",
          java.util.Arrays.copyOfRange(data, cut, data.length), null).newBuilder()
          .header("ETag", "\"exact\"")
          .header("Content-Range", "bytes " + cut + "-" + (data.length - 1) + "/" + data.length)
          .build();
    }).build();
    var dir = Files.createTempDirectory("broken-socket");
    try {
      var file = dir.resolve("still.jpg").toFile();
      var downloader = new HttpDownloader(client, null);
      var mirror = new Mirror();
      downloader.downloadResumable("https://example.com/still.jpg", file, mirror,
          HttpDownloader.ExpectedContent.IMAGE);
      assertEquals(java.util.List.of(file), mirror.staged);
      org.junit.Assert.assertArrayEquals(data, Files.readAllBytes(file.toPath()));
      assertNull(downloader.takeFingerprint(file));
    } finally {
      for (File child : dir.toFile().listFiles()) child.delete();
      Files.delete(dir);
    }
  }

  @Test public void resumesCheckpointUsingFreshDownloader() throws Exception {
    byte[] complete = new byte[180_000];
    System.arraycopy(jpegBytes(), 0, complete, 0, jpegBytes().length);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      calls.incrementAndGet();
      if (request.header("Range") == null) {
        return response(request, 200, "image/jpeg", complete, null).newBuilder()
            .header("Accept-Ranges", "bytes").header("ETag", "\"known\"").build();
      }
      org.junit.Assert.assertEquals("\"known\"", request.header("If-Range"));
      int offset = Integer.parseInt(request.header("Range").substring(6).replace("-", ""));
      return response(request, 206, "image/jpeg",
          java.util.Arrays.copyOfRange(complete, offset, complete.length), null)
          .newBuilder().header("ETag", "\"known\"")
          .header("Content-Range", "bytes " + offset + "-" + (complete.length - 1) + "/" + complete.length)
          .build();
    }).build();
    File directory = Files.createTempDirectory("durable-download").toFile();
    File file = new File(directory, "media");
    String url = "https://example.com/original";
    try {
      org.junit.Assert.assertThrows(java.util.concurrent.CancellationException.class,
          () -> new HttpDownloader(client, null).downloadResumable(url, file, (percent, bytes, total) -> {
            if (bytes > 0) throw new java.util.concurrent.CancellationException();
          }, HttpDownloader.ExpectedContent.IMAGE));
      org.junit.Assert.assertTrue(new File(directory, "media.part").length() > 0);
      org.junit.Assert.assertTrue(new File(directory, "media.resume").isFile());
      new HttpDownloader(client, null).downloadResumable(url, file, null, HttpDownloader.ExpectedContent.IMAGE);
      org.junit.Assert.assertArrayEquals(complete, Files.readAllBytes(file.toPath()));
      assertEquals(2, calls.get());
      assertFalse(new File(directory, "media.resume").exists());
    } finally {
      for (File entry : directory.listFiles()) entry.delete();
      directory.delete();
    }
  }

  @Test
  public void download_cancellationRemovesPartialFile() throws Exception {
    OkHttpClient client = new OkHttpClient.Builder()
        .addInterceptor(chain -> response(chain.request(), 200, "image/jpeg", jpegBytes(), null))
        .build();
    HttpDownloader downloader =
        new HttpDownloader(client, PlatformRequestContexts.forPlatform(Platform.DOUYIN, ""));
    File output = new File(Files.createTempDirectory("cancel-download").toFile(), "image.jpg");
    try {
      downloader.download("https://example.com/image.jpg", output,
          (progress, downloaded, total) -> {
            if (downloaded > 0) throw new java.util.concurrent.CancellationException();
          }, HttpDownloader.ExpectedContent.IMAGE);
      fail("Download should be cancelled");
    } catch (java.util.concurrent.CancellationException expected) {
      assertFalse(output.exists());
      assertFalse(new File(output.getAbsolutePath() + ".part").exists());
    } finally {
      output.getParentFile().delete();
    }
  }

  @Test
  public void download_appliesPlatformHeadersToGetWithoutHeadPreflight() throws Exception {
    java.util.concurrent.atomic.AtomicInteger requestCount =
        new java.util.concurrent.atomic.AtomicInteger();
    AtomicReference<String> getMethod = new AtomicReference<>();
    AtomicReference<String> getCookie = new AtomicReference<>();
    AtomicReference<String> getReferer = new AtomicReference<>();
    AtomicReference<String> getUserAgent = new AtomicReference<>();
    OkHttpClient client =
        new OkHttpClient.Builder()
            .addInterceptor(
                chain -> {
                  requestCount.incrementAndGet();
                  Request request = chain.request();
                  getMethod.set(request.method());
                  getCookie.set(request.header("Cookie"));
                  getReferer.set(request.header("Referer"));
                  getUserAgent.set(request.header("User-Agent"));
                  return response(
                      request,
                      200,
                      "image/jpeg",
                      jpegBytes(),
                      String.valueOf(jpegBytes().length));
                })
            .build();
    HttpDownloader downloader =
        new HttpDownloader(
            client, PlatformRequestContexts.forPlatform(Platform.TIKTOK, "sessionid=1"));
    File output = Files.createTempFile("http-downloader", ".jpg").toFile();
    output.deleteOnExit();

    downloader.download(
        "https://www.tiktok.com/file.jpg",
        output,
        null,
        HttpDownloader.ExpectedContent.IMAGE);

    assertEquals(1, requestCount.get());
    assertEquals("GET", getMethod.get());
    assertEquals("sessionid=1", getCookie.get());
    assertEquals("https://www.tiktok.com/explore", getReferer.get());
    assertFalse(getUserAgent.get() == null || getUserAgent.get().isBlank());
  }

  @Test
  public void download_skipsCookieWhenHostIsOutsidePlatformAllowList() throws Exception {
    java.util.concurrent.atomic.AtomicInteger requestCount =
        new java.util.concurrent.atomic.AtomicInteger();
    AtomicReference<String> getCookie = new AtomicReference<>("unset");
    OkHttpClient client =
        new OkHttpClient.Builder()
            .addInterceptor(
                chain -> {
                  requestCount.incrementAndGet();
                  Request request = chain.request();
                  getCookie.set(request.header("Cookie"));
                  return response(request, 200, "image/jpeg", jpegBytes(), null);
                })
            .build();
    HttpDownloader downloader =
        new HttpDownloader(
            client, PlatformRequestContexts.forPlatform(Platform.TIKTOK, "sessionid=1"));
    File output = Files.createTempFile("http-downloader-no-cookie", ".jpg").toFile();
    output.deleteOnExit();

    downloader.download(
        "https://cdn.example.com/file.jpg",
        output,
        null,
        HttpDownloader.ExpectedContent.IMAGE);

    assertEquals(1, requestCount.get());
    assertNull(getCookie.get());
  }

  private static Response response(
      Request request, int code, String contentType, byte[] body, String contentLength) {
    Response.Builder builder =
        new Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(ResponseBody.create(body, okhttp3.MediaType.get(contentType)));
    if (contentLength != null) {
      builder.header("Content-Length", contentLength);
    }
    return builder.build();
  }

  private static byte[] jpegBytes() throws IOException {
    return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00};
  }
}
