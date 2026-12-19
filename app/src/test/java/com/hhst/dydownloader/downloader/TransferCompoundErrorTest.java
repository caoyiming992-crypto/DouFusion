package com.hhst.dydownloader.downloader;

import static com.hhst.dydownloader.downloader.HttpDownloader.ExpectedContent.PLAYABLE_VIDEO;
import static org.junit.Assert.*;

import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Fully in-memory interceptor. No proceed, no socket, no resolver. */
public final class TransferCompoundErrorTest {
  private static final String ENTRY = "https://fixture.invalid/clip";
  private final byte[] data = new byte[48_000];
  private final byte[] previous = { 1, 8, 9 };
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private File file;
  private final AtomicInteger calls = new AtomicInteger();

  @Before public void prepareFile() throws IOException {
    byte[] header = {0,0,0,20,'f','t','y','p','i','s','o','m',0,0,0,0,'m','p','4','2'};
    System.arraycopy(header, 0, data, 0, header.length);
    for (int i = header.length; i < data.length; ++i) data[i] = (byte) i;
    file = folder.newFile("original.mp4");
    Files.write(file.toPath(), previous);
  }

  private Response.Builder build(Request request, int code) {
    return new Response.Builder().request(request).code(code).message("OK")
        .protocol(Protocol.HTTP_1_1).header("Content-Type", "video/mp4")
        .header("ETag", "\"v1\"").header("Accept-Ranges", "bytes");
  }

  private OkHttpClient client(int cut, ResponseBody tail) {
    return new OkHttpClient.Builder().dns(host -> { throw new AssertionError("DNS forbidden"); })
        .addInterceptor(chain -> {
      calls.incrementAndGet();
      var req = chain.request();
      if (req.header("Range") == null) {
        var source = okio.Okio.buffer(new okio.ForwardingSource(new okio.Buffer().write(data, 0, cut)) {
          @Override public long read(okio.Buffer sink, long n) throws IOException {
            long read = super.read(sink, n);
            if (read < 0) throw new EOFException("network cut");
            return read;
          }
        });
        return build(req, 200).body(ResponseBody.create(source, null, data.length)).build();
      }
      assertEquals("bytes=" + cut + "-", req.header("Range"));
      return build(req, 206).header("Content-Range", "bytes " + cut + "-47999/48000")
          .body(tail).build();
    }).build();
  }

  @Test public void neverReadAgainOnceExcessByteReceived() throws Exception {
    var reads = new AtomicInteger();
    var source = okio.Okio.buffer(new okio.ForwardingSource(new okio.Buffer().write(new byte[]{data[47999], 123})) {
      @Override public long read(okio.Buffer sink, long n) throws IOException {
        if (reads.incrementAndGet() > 1) throw new IOException("would block waiting for further bytes");
        return super.read(sink, n);
      }
    });
    var downloader = new HttpDownloader(client(47999, ResponseBody.create(source, null, -1)), null);
    var error = assertThrows(IOException.class,
      () -> downloader.downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO));
    assertTrue(error.getMessage(), error.getMessage().contains("exceeds"));
    assertArrayEquals(previous, Files.readAllBytes(file.toPath()));
    assertEquals(47999, new File(file + ".part").length());
    assertEquals("source read after receiving remaining+1 bytes", 1, reads.get());
  }

  @Test public void diskCloseFailureDuringNetworkLossBlocksResume() throws Exception {
    var tail = ResponseBody.create(Arrays.copyOfRange(data, 19000, data.length), null);
    var diskFailure = new IOException("disk close failed");
    var downloader = new HttpDownloader(client(19000, tail), null) {
      @Override OutputStream openStaging(File path, long offset) throws IOException {
        if (offset > 0) return super.openStaging(path, offset);
        return new FileOutputStream(path) {
          boolean closed;
          @Override public void close() throws IOException {
            if (closed) return;
            closed = true;
            super.close();
            throw diskFailure;
          }
        };
      }
    };
    IOException failure = null;
    try { downloader.downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO); }
    catch (IOException e) { failure = e; }
    assertEquals("failed storage must never trigger a range append", 1, calls.get());
    assertNotNull(failure);
    assertTrue("storage cause missing", failure == diskFailure || Arrays.asList(failure.getSuppressed()).contains(diskFailure));
    assertArrayEquals(previous, Files.readAllBytes(file.toPath()));
    assertFalse(new File(file + ".resume").exists());
    assertFalse(new File(file + ".part").exists());
  }

  @Test public void diskWriteFailureInvalidatesCheckpoint() throws Exception {
    var diskFailure = new IOException("write failed");
    var downloader = new HttpDownloader(client(19000, null), null) {
      @Override OutputStream openStaging(File path, long offset) throws IOException {
        return new FileOutputStream(path) {
          @Override public void write(byte[] bytes, int off, int len) throws IOException {
            if (getChannel().position() > 0) throw diskFailure;
            super.write(bytes, off, len);
          }
        };
      }
    };
    var error = assertThrows(IOException.class,
      () -> downloader.downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO));
    assertSame(diskFailure, error);
    assertArrayEquals(previous, Files.readAllBytes(file.toPath()));
    assertEquals(1, calls.get());
    assertFalse("failed write leaves untrusted resume checkpoint", new File(file + ".resume").exists());
    assertFalse(new File(file + ".part").exists());
  }

  @Test public void failedAppendAndFlushBothInvalidateCheckpoint() throws Exception {
    for (boolean failOnFlush : new boolean[]{false, true}) {
      calls.set(0);
      var tail = ResponseBody.create(Arrays.copyOfRange(data, 19000, data.length), null);
      var diskFailure = new IOException(failOnFlush ? "flush failed" : "append failed");
      var downloader = new HttpDownloader(client(19000, tail), null) {
        @Override OutputStream openStaging(File path, long offset) throws IOException {
          if (offset == 0) return super.openStaging(path, offset);
          return new FileOutputStream(path, true) {
            @Override public void write(byte[] bytes, int off, int len) throws IOException {
              super.write(bytes, off, failOnFlush ? len : Math.min(len, 128));
              if (!failOnFlush) throw diskFailure;
            }
            @Override public void flush() throws IOException {
              if (failOnFlush) throw diskFailure;
            }
          };
        }
      };
      assertSame(diskFailure, assertThrows(IOException.class,
          () -> downloader.downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO)));
      assertEquals(2, calls.get());
      assertArrayEquals(previous, Files.readAllBytes(file.toPath()));
      assertFalse(new File(file + ".part").exists());
      assertFalse(new File(file + ".resume").exists());
    }
  }

  @Test public void successWithoutContentLengthStillRequiresEofAndMatchesFullOriginal() throws Exception {
    var source = new okio.Buffer().writeByte(data[47999]);
    new HttpDownloader(client(47999, ResponseBody.create(source, null, -1)), null)
        .downloadResumable(ENTRY, file, null, PLAYABLE_VIDEO);
    assertArrayEquals(data, Files.readAllBytes(file.toPath()));
  }
}
