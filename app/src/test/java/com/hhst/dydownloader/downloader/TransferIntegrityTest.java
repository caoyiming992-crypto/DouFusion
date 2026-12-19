package com.hhst.dydownloader.downloader;

import static com.hhst.dydownloader.downloader.HttpDownloader.ExpectedContent.PLAYABLE_VIDEO;
import static org.junit.Assert.*;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class TransferIntegrityTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private static final String ENTRY = "https://example.test/entry";
  private static final String A = "https://a.example.test/clip?sig=private";
  private static final String B = "https://b.example.test/clip?sig=second";
  private final byte[] data = new byte[48_000];

  public TransferIntegrityTest() {
    byte[] prefix = {0,0,0,20,'f','t','y','p','i','s','o','m',0,0,0,0,'m','p','4','2'};
    System.arraycopy(prefix, 0, data, 0, prefix.length);
    for (int i = 20; i < data.length; i++) data[i] = (byte) i;
  }

  private static Response.Builder reply(Request request, String effective, int code, byte[] bytes) {
    return new Response.Builder().request(request.newBuilder().url(effective).build())
        .protocol(Protocol.HTTP_1_1).code(code).message("OK")
        .header("Content-Type", "video/mp4").header("ETag", "\"v1\"")
        .header("Accept-Ranges", "bytes").body(ResponseBody.create(bytes, null));
  }

  private Response interrupted(Request request, int cut) {
    var source = okio.Okio.buffer(new okio.ForwardingSource(new okio.Buffer().write(data, 0, cut)) {
      @Override public long read(okio.Buffer sink, long n) throws IOException {
        long read = super.read(sink, n);
        if (read < 0) throw new EOFException("cut");
        return read;
      }
    });
    return reply(request, A, 200, data).body(ResponseBody.create(source, null, data.length)).build();
  }

  private Response.Builder tail(Request request, String effective, int cut) {
    assertEquals("bytes=" + cut + "-", request.header("Range"));
    assertEquals("\"v1\"", request.header("If-Range"));
    return reply(request, effective, 206, Arrays.copyOfRange(data, cut, data.length))
        .header("Content-Range", "bytes " + cut + "-47999/48000");
  }

  private File checkpoint() throws Exception {
    var file = new File(folder.getRoot(), "cached");
    var first = new OkHttpClient.Builder().addInterceptor(chain -> reply(chain.request(), A, 200, data).build()).build();
    assertThrows(CancellationException.class, () -> new HttpDownloader(first, null).downloadResumable(
        ENTRY, file, (p, n, total) -> { if (n > 0) throw new CancellationException(); }, PLAYABLE_VIDEO));
    assertEquals(16_384, new File(file + ".part").length());
    assertFalse(new String(Files.readAllBytes(new File(file + ".resume").toPath()), java.nio.charset.StandardCharsets.UTF_8).contains("private"));
    return file;
  }

  @Test public void redirectToDifferentResourceWithSameValidatorCannotJoinOriginal() throws Exception {
    var file = folder.newFile("original");
    Files.write(file.toPath(), new byte[]{7, 8, 9});
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      if (request.header("Range") == null) return interrupted(request, 19_000);
      data[20_000] ^= 1;
      return tail(request, B, 19_000).build();
    }).build();
    assertThrows(IOException.class, () -> new HttpDownloader(client, null)
        .downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO));
    assertArrayEquals(new byte[]{7, 8, 9}, Files.readAllBytes(file.toPath()));
  }

  @Test public void changedRedirectAfterRestartRequiresCompleteReplacement() throws Exception {
    File file = checkpoint();
    data[100] ^= 1;
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      return request.header("Range") == null ? reply(request, B, 200, data).build()
          : tail(request, B, 16_384).build();
    }).build();
    new HttpDownloader(client, null).downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
    assertArrayEquals(data, Files.readAllBytes(file.toPath()));
  }

  @Test public void legacyCheckpointWithoutTargetRestartsWithoutRange() throws Exception {
    File file = new File(folder.getRoot(), "old");
    Files.write(new File(file + ".part").toPath(), new byte[8192]);
    Files.write(new File(file + ".resume").toPath(), "48000\n\"v1\"".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      assertNull(chain.request().header("Range"));
      return reply(chain.request(), A, 200, data).build();
    }).build();
    new HttpDownloader(client, null).downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
    assertArrayEquals(data, Files.readAllBytes(file.toPath()));
  }

  @Test public void inconsistentRangeHeadersNeverContaminateSavedPrefix() throws Exception {
    for (String problem : new String[]{"short", "encoding", "mime", "etag", "range"}) {
      File file = checkpoint();
      data[123] ^= 1;
      var client = new OkHttpClient.Builder().addInterceptor(chain -> {
        var req = chain.request();
        if (req.header("Range") == null) return reply(req, A, 200, data).build();
        var response = tail(req, A, 16_384);
        return switch (problem) {
          case "short" -> response.body(ResponseBody.create(new byte[31_615], null)).build();
          case "encoding" -> response.header("Content-Encoding", "gzip").build();
          case "mime" -> response.header("Content-Type", "text/html").build();
          case "etag" -> response.header("ETag", "\"other\"").addHeader("ETag", "\"v1\"").build();
          default -> response.header("Content-Range", "bytes 0-2/3")
              .addHeader("Content-Range", "bytes 16384-47999/48000").build();
        };
      }).build();
      new HttpDownloader(client, null).downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
      assertArrayEquals(problem, data, Files.readAllBytes(file.toPath()));
    }
  }

  @Test public void resumeDuringVideoPrefixPreservesExactBytes() throws Exception {
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      return req.header("Range") == null ? interrupted(req, 8192) : tail(req, A, 8192).build();
    }).build();
    File file = new File(folder.getRoot(), "video");
    new HttpDownloader(client, null).downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
    assertArrayEquals(data, Files.readAllBytes(file.toPath()));
  }

  @Test public void ambiguousFreshResponseNeverReplacesAnOriginal() throws Exception {
    var file = folder.newFile("complete");
    Files.write(file.toPath(), new byte[]{7, 8, 9});
    for (String problem : new String[]{"encoding", "length", "lengthDuplicate", "lengthInvalid", "both"}) {
      var client = new OkHttpClient.Builder().addInterceptor(chain -> {
        var response = reply(chain.request(), A, 200, data);
        return switch (problem) {
          case "encoding" -> response.header("Content-Encoding", "gzip").build();
          case "length" -> response.header("Content-Length", "47000").build();
          case "lengthDuplicate" -> response.header("Content-Length", "47000")
              .addHeader("Content-Length", "48000").build();
          case "lengthInvalid" -> response.header("Content-Length", "oops").build();
          default -> response.header("Content-Length", "48000").header("Transfer-Encoding", "chunked").build();
        };
      }).build();
      var error = assertThrows(problem, IOException.class, () -> new HttpDownloader(client, null)
          .downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO));
      assertTrue(error.toString(), error.getMessage().contains(problem.equals("encoding") ? "Content-Encoding" : "Content-Length"));
      assertArrayEquals(problem, new byte[]{7, 8, 9}, Files.readAllBytes(file.toPath()));
      assertFalse(new File(file + ".part").exists());
      assertFalse(new File(file + ".resume").exists());
    }
  }

  @Test public void rangeWithoutContentLengthDoesNotReadPastFirstExcessBlock() throws Exception {
    var file = checkpoint();
    var network = new okio.Buffer().write(new byte[256 << 10]);
    var client = new OkHttpClient.Builder().addInterceptor(chain -> tail(chain.request(), A, 16_384)
        .body(ResponseBody.create(network, null, -1)).build()).build();
    assertThrows(IOException.class, () -> new HttpDownloader(client, null)
        .downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO));
    assertTrue("unbounded excess body", network.size() >= (224 << 10));
    assertFalse(file.exists());
    assertEquals(16_384, new File(file + ".part").length());
  }

  @Test public void cleanEofInsideSignatureCanStillResumeAnIdentifiedVideo() throws Exception {
    var file = folder.newFile("clean-eof");
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      if (req.header("Range") == null) return reply(req, A, 200, data)
          .body(ResponseBody.create(new okio.Buffer().write(data, 0, 6), null, data.length)).build();
      return tail(req, A, 6).build();
    }).build();
    new HttpDownloader(client, null).downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
    assertArrayEquals(data, Files.readAllBytes(file.toPath()));
  }

  @Test public void changedPrefixLengthDuringRequestRestartsFromScratch() throws Exception {
    var file = checkpoint();
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      if (req.header("Range") == null) return reply(req, A, 200, data).build();
      Files.write(new File(file + ".part").toPath(), new byte[]{9});
      return tail(req, A, 16_384).build();
    }).build();
    new HttpDownloader(client, null).downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
    assertArrayEquals(data, Files.readAllBytes(file.toPath()));
  }

  @Test public void resumedPrefixStillRejectsBvc2AcrossCut() throws Exception {
    byte[] config = {0,0,0,12,'b','v','2','C',1,0,0,0};
    System.arraycopy(config, 0, data, 8187, config.length);
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      var req = chain.request();
      return req.header("Range") == null ? interrupted(req, 8192) : tail(req, A, 8192).build();
    }).build();
    File file = new File(folder.getRoot(), "bvc");
    var failure = assertThrows(IOException.class, () -> new HttpDownloader(client, null)
        .downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO));
    assertTrue(failure.toString(), failure.getMessage().contains("BVC2"));
    assertFalse(file.exists());
  }

  @Test public void diskWriteFailureNeverRequestsNetworkResume() throws Exception {
    var calls = new AtomicInteger();
    var client = new OkHttpClient.Builder().addInterceptor(chain -> {
      calls.incrementAndGet();
      return reply(chain.request(), A, 200, data).build();
    }).build();
    var diskFailure = new IOException("quota reached");
    var downloader = new HttpDownloader(client, null) {
      @Override OutputStream openStaging(File file, long offset) throws IOException {
        return new FileOutputStream(file, offset > 0) {
          @Override public void write(byte[] bytes, int off, int len) throws IOException {
            if (getChannel().position() > 0) throw diskFailure;
            super.write(bytes,off,len);
          }
        };
      }
    };
    var file = new File(folder.getRoot(), "disk");
    assertSame(diskFailure, assertThrows(IOException.class,
        () -> downloader.downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO)));
    assertEquals(1, calls.get());
    assertFalse(file.exists());
  }

  @Test public void staleTimeoutCannotCancelAReadThatReplacedTheOldOne() {
    var watched = new AtomicReference<MediaReadTimeout.Watch>();
    var samples = new AtomicInteger();
    var cancellations = new AtomicInteger();
    try (var watch = new MediaReadTimeout.Watch(100, cancellations::incrementAndGet, () -> {
      if (samples.incrementAndGet() == 1) return 1;
      if (samples.get() == 2) {
        watched.get().endRead();
        watched.get().beginRead();
      }
      return 101;
    })) {
      watched.set(watch);
      watch.beginRead();
      assertTrue(watch.review() > 0);
      assertEquals(0, cancellations.get());
    }
  }
}
