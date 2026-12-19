package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class PendingCopiesTest {
  @Test(timeout=4000) public void rejectedMirrorsReleaseDescriptorsBeforeTheNextAttempt() throws Exception {
    var closed = new AtomicInteger();
    var primary = new IOException("damaged transfer");
    try (var copies = new PendingCopies<String, Closeable>()) {
      for (int i=0; i<50; i++) {
        copies.start("slot", () -> () -> {
          closed.incrementAndGet();
          throw new IOException("disk");
        });
        copies.discard("slot", primary);
        assertEquals(i+1, closed.get());
        assertNull(copies.take("slot"));
      }
      assertEquals(50, primary.getSuppressed().length);
    }
  }


  @Test(timeout=4000) public void lateFirstFilesDoNotBlockShortTransferAndRejectionClosesItsRow()
      throws Exception {
    var closed = new AtomicInteger();
    var copied = new AtomicInteger();
    try (var copies = new PendingCopies<Integer, Closeable>()) {
      for (int i=0; i<4; i++) copies.start(i, () -> closed::incrementAndGet);
      copies.fill(3, item -> copied.incrementAndGet());
      try (var claimed = copies.take(3)) {
        assertNotNull(claimed);
        assertEquals(1, copied.get());
        assertEquals(0, closed.get());
      }
      copies.fill(2, item -> { throw new IOException("out of space"); });
      assertEquals("out of space", assertThrows(IOException.class, () -> copies.take(2)).getMessage());
      assertEquals(2, closed.get());
      copies.fill(10, item -> { throw new AssertionError("resumed files have no pending row"); });
      assertNull(copies.take(10));
    }
    assertEquals(4, closed.get());
    assertEquals(1, copied.get());
  }

  @Test(timeout=5000) public void rejectedMirrorIsDiscardedAndVerifiedCopyIsClaimedOnce() throws Exception {
    var closed = new AtomicInteger();
    var opened = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    try (var copies = new PendingCopies<String, Closeable>()) {
      for (var key : new String[]{"bad", "valid"}) {
        copies.start(key, () -> {
          opened.countDown();
          release.await(2, TimeUnit.SECONDS);
          return closed::incrementAndGet;
        });
      }
      assertTrue(opened.await(2, TimeUnit.SECONDS));
      release.countDown();
      var accepted = copies.take("valid");
      assertNotNull(accepted);
      assertNull(copies.take("valid"));
      assertEquals(0, closed.get());
    } finally { release.countDown(); }
    assertEquals(1, closed.get());
  }

  @Test(timeout=5000) public void interruptionCannotLoseUriOrClearStopFlag() throws Exception {
    var closed = new AtomicInteger();
    var copies = new PendingCopies<Integer, Closeable>();
    copies.start(1, () -> closed::incrementAndGet);
    try {
      Thread.currentThread().interrupt();
      assertThrows(CancellationException.class, () -> copies.take(1));
      copies.close();
      assertTrue(Thread.currentThread().isInterrupted());
    } finally { Thread.interrupted(); }
    assertEquals(1, closed.get());
    assertThrows(CancellationException.class, () -> copies.start(2, () -> closed::incrementAndGet));
  }

  @Test(timeout=5000) public void storageFailureReachesCallerWithoutRetryingOrLeakingOtherAsset() throws Exception {
    var closed = new AtomicInteger();
    try (var copies = new PendingCopies<String, Closeable>()) {
      copies.start("full", () -> {throw new IOException("no space");});
      copies.start("other", () -> closed::incrementAndGet);
      assertEquals("no space", assertThrows(IOException.class, () -> copies.take("full")).getMessage());
    }
    assertEquals(1, closed.get());
  }

  @Test(timeout=5000) public void cleanupStillRunsWhenAnotherProviderCallbackThrows() {
    var attempts = new AtomicInteger();
    var copies = new PendingCopies<Integer, Closeable>();
    for (int i = 0; i < 3; i++) {
      copies.start(i, () -> () -> {
        attempts.incrementAndGet();
        throw new IllegalStateException("provider died");
      });
    }
    copies.close();
    copies.close();
    assertEquals(3, attempts.get());
  }

  @Test(timeout=5000) public void cancelledFillDeletesOnceAndIsNeverPublished() {
    var closed = new AtomicInteger();
    try (var copies = new PendingCopies<Integer, Closeable>()) {
      copies.start(1, () -> closed::incrementAndGet);
      copies.fill(1, row -> { throw new CancellationException(); });
      assertThrows(CancellationException.class, () -> copies.take(1));
    }
    assertEquals(1, closed.get());
  }
}
