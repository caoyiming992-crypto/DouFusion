package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;

import com.hhst.dydownloader.util.LocalImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AlbumImageChecksTest {
  @Rule public final TemporaryFolder files = new TemporaryFolder();

  private File still(int end) throws IOException {
    var data = new byte[131073];
    data[data.length - 1] = (byte) end;
    return Files.write(files.newFile().toPath(), data).toFile();
  }

  @Test public void onlyIdenticalBytesWithinOneTaskShareValidation() throws Exception {
    var checks = new AlbumImageChecks();
    var calls = new AtomicInteger();
    var inputs = List.of(still(1), still(1), still(1));
    AlbumImageChecks.Inspector inspect = f -> {
      calls.incrementAndGet();
      int last = Files.readAllBytes(f.toPath())[131072];
      if (last == 0) throw new IOException("broken");
      return new LocalImage.Details("image/jpeg", last, 1);
    };
    var pool = Executors.newFixedThreadPool(3);
    try {
      assertEquals(List.of(1, 1, 1), DownloadManager.runIndexedTasks(3, pool, i ->
          checks.check(inputs.get(i), inspect).width()));
    } finally { pool.shutdownNow(); }
    assertEquals(1, calls.get());
    assertEquals(2, checks.check(still(2), inspect).width());
    assertThrows(IOException.class, () -> checks.check(still(0), inspect));
    assertEquals(3, calls.get());
    var next = new AlbumImageChecks();
    assertThrows(IOException.class, () -> next.check(still(0), inspect));
    assertEquals(1, next.check(inputs.get(2), inspect).width());
    assertEquals(5, calls.get());
  }
}
