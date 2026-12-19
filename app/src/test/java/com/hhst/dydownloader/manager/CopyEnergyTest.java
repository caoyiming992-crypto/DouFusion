package com.hhst.dydownloader.manager;

import java.io.Closeable;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;
import org.junit.Test;

public final class CopyEnergyTest {
  @Test(timeout=2000) public void singleReserveAndCopy() throws Exception {
    var first = new CompletableFuture<Thread>();
    var last = new CompletableFuture<Thread>();
    var closed = new AtomicInteger();
    try (var copies = new PendingCopies<String, Closeable>()) {
      copies.start("only", () -> {
        first.complete(Thread.currentThread());
        return closed::incrementAndGet;
      });
      first.get(1,TimeUnit.SECONDS);
      copies.start("only", () -> { throw new AssertionError("duplicate reserve"); });
      copies.fill("only", row -> last.complete(Thread.currentThread()));
      try (var row = copies.take("only")) {
        assertNotNull(row);
        assertEquals(0,closed.get());
        int workers = first.get()==last.get()?1:2;
        System.out.println("single-file reserve+copy distinct worker threads = "+workers);
        assertEquals(1, workers);
      }
      assertEquals(1,closed.get());
    }
  }

  @Test(timeout=2000) public void pendingReserveStillAllowsSecondFile() throws Exception {
    var blocked = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var complete = new CountDownLatch(1);
    var first = new AtomicReference<Thread>();
    var second = new AtomicReference<Thread>();
    var closed = new AtomicInteger();
    try (var copies = new PendingCopies<String, Closeable>()) {
      try {
        copies.start("first", () -> {
          first.set(Thread.currentThread());
          blocked.countDown();
          if (!release.await(1250,TimeUnit.MILLISECONDS)) throw new AssertionError();
          return closed::incrementAndGet;
        });
        assertTrue(blocked.await(500,TimeUnit.MILLISECONDS));
        copies.fill("first", row->{});
        copies.start("second", () -> {
          second.set(Thread.currentThread());
          return closed::incrementAndGet;
        });
        copies.fill("second", row -> complete.countDown());
        assertTrue(complete.await(500,TimeUnit.MILLISECONDS));
        assertNotSame(first.get(),second.get());
        try (var row = copies.take("second")) { assertNotNull(row); }
        assertEquals(1,closed.get());
      } finally { release.countDown(); }
    }
    assertEquals(2,closed.get());
  }
}
