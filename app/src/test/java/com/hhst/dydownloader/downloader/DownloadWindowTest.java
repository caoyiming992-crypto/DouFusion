package com.hhst.dydownloader.downloader;

import static org.junit.Assert.*;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.concurrent.*;
import org.junit.Test;

public class DownloadWindowTest {
  @Test public void tailReadWaitsForActualBytes() throws Exception {
    var path = Files.createTempFile("clip", ".part");
    try (var out = new RandomAccessFile(path.toFile(),"rw");
         var window = new DownloadWindow(path.toFile(), 9, 2000)) {
      out.writeBytes("abcd");
      window.advance(4);
      byte[] bytes = new byte[10];
      assertEquals(2, window.read(2,bytes,0,2));
      assertEquals(0, window.read(9,bytes,0,0));
      assertEquals(-1, window.read(9,bytes,0,1));
      var reader = CompletableFuture.supplyAsync(() -> {
        try { return window.read(6, bytes, 2, 5); }
        catch (IOException e) { throw new CompletionException(e); }
      });
      assertThrows(TimeoutException.class, () -> reader.get(20,TimeUnit.MILLISECONDS));
      out.writeBytes("efghi");
      window.advance(9);
      assertEquals(3,reader.get(1, TimeUnit.SECONDS).intValue());
      assertEquals("cdghi",new String(bytes,0,5,java.nio.charset.StandardCharsets.US_ASCII));
    } finally { Files.deleteIfExists(path); }
  }

  @Test public void abortedWriteReleasesWaitingReader() throws Exception {
    var path = Files.createTempFile("clip", ".part");
    try (var window = new DownloadWindow(path.toFile(), 5, 2000)) {
      var reader = CompletableFuture.runAsync(() ->
          assertThrows(IOException.class, () -> window.read(3,new byte[1],0,1)));
      window.close();
      reader.get(1,TimeUnit.SECONDS);
    } finally { Files.deleteIfExists(path); }
  }

  @Test public void neverPassesTruncatedSourceOrBlocksOnAStalledServer() throws Exception {
    var path = Files.createTempFile("clip", ".part");
    try (var window = new DownloadWindow(path.toFile(), 9, 20)) {
      assertThrows(IOException.class, () -> window.read(5,new byte[1],0,1));
      window.advance(8);
      assertThrows(IOException.class, () -> window.read(3,new byte[1],0,1));
    } finally { Files.deleteIfExists(path); }
  }
}
