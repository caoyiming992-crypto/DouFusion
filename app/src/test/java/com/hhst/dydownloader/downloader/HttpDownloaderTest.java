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
