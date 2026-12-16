package com.hhst.dydownloader.downloader;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class VideoBodyTest {
  @Test public void rejectsKnownBvc2BeforeReadingTheFullResponse() throws Exception {
    byte[] media = new byte[1_048_576];
    byte[] header = new byte[]{0,0,0,20,'f','t','y','p','i','s','o','m'};
    System.arraycopy(header, 0, media, 0, header.length);
    byte[] config = new byte[]{0,0,0,12,'b','v','2','C',1,0,0,0};
    System.arraycopy(config, 0, media, 3891, config.length);
    var downloaded = new java.util.concurrent.atomic.AtomicLong();
    var source = okio.Okio.buffer(new okio.ForwardingSource(new okio.Buffer().write(media)) {
      @Override public long read(okio.Buffer sink, long count) throws IOException {
        long bytes = super.read(sink, count);
        if (bytes > 0) downloaded.addAndGet(bytes);
        return bytes;
      }
    });
    var client = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(ResponseBody.create(MediaType.get("video/mp4"), media.length, source)).build()).build();
    var dir = Files.createTempDirectory("dfp-bvc2-prefix");
    var file = dir.resolve("bvc2.mp4");
    try {
      var failure = assertThrows(IOException.class, () -> new HttpDownloader(client, null)
          .download("https://example.test/video", file.toFile(), null, HttpDownloader.ExpectedContent.PLAYABLE_VIDEO));
      assertTrue(failure.getMessage().contains("BVC2"));
      assertEquals(16_384L, downloaded.get());
      assertFalse(Files.exists(file));
      assertFalse(Files.exists(dir.resolve("bvc2.mp4.part")));
    } finally {
      Files.deleteIfExists(file);
      Files.delete(dir);
    }
  }

  @Test public void resumesInterruptedBodyOnlyForMatchingEntity() throws Exception {
    verifyResume(true);
    verifyResume(false);
  }

  private void verifyResume(boolean sameEntity) throws Exception {
    byte[] original = new byte[40_000];
    byte[] ftyp = new byte[]{0,0,0,20, 'f','t','y','p','i','s','o','m',0,0,0,0,'m','p','4','2'};
    System.arraycopy(ftyp, 0, original, 0, ftyp.length);
    for (int i = ftyp.length; i < original.length; i++) original[i] = (byte) i;
    var requests = new AtomicInteger();
    var directory = Files.createTempDirectory("dfp-video-resume");
    var output = directory.resolve("resumed.mp4");
    var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
    try (var server = new ServerSocket(0, 2, java.net.InetAddress.getByName("127.0.0.1"))) {
      var fixture = executor.submit(() -> {
        for (int attempt = 1; attempt <= 2; attempt++) {
          try (var connection = server.accept()) {
            var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                connection.getInputStream(), StandardCharsets.US_ASCII));
            var headers = new java.util.HashMap<String, String>();
            for (String line; (line = reader.readLine()) != null && !line.isEmpty(); ) {
              int colon = line.indexOf(':');
              if (colon > 0) headers.put(line.substring(0, colon).toLowerCase(java.util.Locale.ROOT),
                  line.substring(colon + 1).trim());
            }
            requests.incrementAndGet();
            String response = "Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\nConnection: close\r\n";
            if (attempt == 1) {
              response = "HTTP/1.1 200 OK\r\n" + response
                  + "ETag: \"original\"\r\nContent-Length: 40000\r\n\r\n";
            } else {
              assertEquals("bytes=8192-", headers.get("range"));
              assertEquals("\"original\"", headers.get("if-range"));
              response = "HTTP/1.1 206 Partial Content\r\n" + response
                  + "ETag: " + (sameEntity ? "\"original\"" : "\"changed\"")
                  + "\r\nContent-Range: bytes 8192-39999/40000\r\nContent-Length: 31808\r\n\r\n";
            }
            connection.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
            int offset = attempt == 1 ? 0 : 8192;
            connection.getOutputStream().write(original, offset, attempt == 1 ? 8192 : original.length - offset);
          }
        }
        return null;
      });
      String url = "http://127.0.0.1:" + server.getLocalPort() + "/video";
      var client = new OkHttpClient.Builder().readTimeout(3, java.util.concurrent.TimeUnit.SECONDS).build();
      var downloader = new HttpDownloader(client, null);
      if (sameEntity) {
        downloader.download(url, output.toFile(), null, HttpDownloader.ExpectedContent.VIDEO);
        assertArrayEquals(original, Files.readAllBytes(output));
      } else {
        assertThrows(IOException.class, () -> downloader.download(url, output.toFile(), null,
            HttpDownloader.ExpectedContent.VIDEO));
        assertFalse(Files.exists(output));
      }
      assertEquals(2, requests.get());
      fixture.get(4, java.util.concurrent.TimeUnit.SECONDS);
      assertFalse(Files.exists(directory.resolve("resumed.mp4.part")));
    } finally {
      executor.shutdownNow();
      Files.deleteIfExists(output);
      Files.delete(directory);
    }
  }

  @Test public void refusesPartialBodyBeforePublishing() throws Exception {
    byte[] body = new byte[]{0,0,0,20, 'f','t','y','p','i','s','o','m',0,0,0,0,'m','p','4','2'};
    var requests = new AtomicInteger();
    OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
      requests.incrementAndGet();
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(206).message("Partial Content").header("Content-Type", "video/mp4")
          .header("Content-Range", "bytes 0-19/15000")
          .body(ResponseBody.create(body, MediaType.get("video/mp4"))).build();
    }).build();
    var temp = Files.createTempDirectory("dfp-video-body");
    var output = temp.resolve("video.mp4");
    try {
      var failure = assertThrows(IOException.class, () -> new HttpDownloader(client, null)
          .download("https://example.test/video", output.toFile(), null, HttpDownloader.ExpectedContent.VIDEO));
      assertTrue(failure.getMessage(), failure.getMessage().contains("partial"));
      assertEquals(1, requests.get());
      assertFalse(Files.exists(output));
      assertFalse(Files.exists(temp.resolve("video.mp4.part")));
    } finally {
      Files.deleteIfExists(output);
      Files.deleteIfExists(temp.resolve("video.mp4.part"));
      Files.delete(temp);
    }
  }
}
