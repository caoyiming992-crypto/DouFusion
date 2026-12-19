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

public final class MidReadCancelTest {
  private static final String ENTRY = "https://fixture.invalid/object";
  private final byte[] data = new byte[96 << 10];
  private final byte[] previous = {1, 8, 9};
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private File file;
  private final AtomicInteger calls = new AtomicInteger();
  private final AtomicInteger reads = new AtomicInteger();
  private final AtomicInteger signatures = new AtomicInteger();
  private final AtomicInteger staged = new AtomicInteger();
  private HttpDownloader owner;
  private int cancelAt = -1;

  @Before public void prepareFile() throws IOException {
    byte[] header = {0,0,0,20,'f','t','y','p','i','s','o','m',0,0,0,0,'m','p','4','2'};
    System.arraycopy(header, 0, data, 0, header.length);
    for (int i = header.length; i < data.length; ++i) data[i] = (byte) i;
    file = folder.newFile("original.mp4");
    Files.write(file.toPath(), previous);
    var client = new OkHttpClient.Builder().dns(host -> { throw new AssertionError("DNS forbidden"); })
        .addInterceptor(chain -> {
          calls.incrementAndGet();
          var source = okio.Okio.buffer(new okio.ForwardingSource(new okio.Buffer().write(data)) {
            @Override public long read(okio.Buffer sink, long n) throws IOException {
              long count = super.read(sink, Math.min(n, 8192));
              if (reads.incrementAndGet() == cancelAt) cancelOwner();
              return count;
            }
          });
          return new Response.Builder().request(chain.request()).code(200).message("OK")
              .protocol(Protocol.HTTP_1_1).header("Content-Type", "video/mp4")
              .header("ETag", "\"v1\"").header("Accept-Ranges", "bytes")
              .body(ResponseBody.create(source, null, data.length)).build();
        }).build();
    owner = new HttpDownloader(client, null);
  }

  private void cancelOwner() { owner.cancel(); }

  private void testCancelledAt(int index) throws Exception {
    cancelAt = index;
    assertThrows(InterruptedIOException.class,
        () -> owner.downloadResumable(ENTRY, file, new HttpDownloader.ProgressCallback() {
            @Override public void onProgress(int percent, long n, long total) {}
            @Override public void onSignature(byte[] head) { signatures.incrementAndGet(); }
            @Override public void onStaged(File stagedFile) { staged.incrementAndGet(); }
          }, PLAYABLE_VIDEO));
    var part = new File(file + ".part");
    assertArrayEquals(previous, Files.readAllBytes(file.toPath()));
    assertEquals(0, staged.get());
    assertEquals(index == 0 ? 0 : 1, calls.get());
    assertEquals(index, reads.get());
    assertEquals(index > 2 ? 1 : 0, signatures.get());
    if (index > 0) assertArrayEquals(Arrays.copyOf(data, index * 8192), Files.readAllBytes(part.toPath()));
  }

  @Test public void interruptionBeforeCallMustNotStartNetworkOrTouchStaging() throws Exception {
    Thread.currentThread().interrupt();
    try { testCancelledAt(0); }
    finally { Thread.interrupted(); }
  }
  @Test public void cancelHalfwayThroughHeader() throws Exception { testCancelledAt(1); }
  @Test public void cancelAtHeaderBoundary() throws Exception { testCancelledAt(2); }
  @Test public void cancelAfterFirstSegmentOfBody() throws Exception { testCancelledAt(3); }
}
