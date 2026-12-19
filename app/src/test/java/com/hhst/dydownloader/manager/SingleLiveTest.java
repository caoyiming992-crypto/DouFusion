package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class SingleLiveTest {
  @Test public void incompletePairNeverPublishesAndEitherOrderWorks() throws Exception {
    for (boolean photoFirst : new boolean[]{true, false}) {
      var pair = new SingleLive<String>();
      var clip = new File("motion.mp4");
      if (photoFirst) pair.still = "image"; else pair.clip = clip;
      pair.schedule(Runnable::run, (a,b) -> { throw new AssertionError(); });
      assertNull(pair.await());
      if (photoFirst) pair.clip = clip; else pair.still = "image";
      pair.schedule(Runnable::run, (a,b) -> a + "/" + b.getName());
      assertEquals("image/motion.mp4", pair.await());
    }
  }

  @Test public void racingWritersPublishOnce() throws Exception {
    var pair = new SingleLive<String>();
    var count = new AtomicInteger();
    var barrier = new CyclicBarrier(2);
    var pool = Executors.newFixedThreadPool(2);
    try {
      Callable<Void> action = () -> {
        barrier.await(3, TimeUnit.SECONDS);
        pair.schedule(Runnable::run, (a,b) -> { count.incrementAndGet(); return "saved"; });
        return null;
      };
      var first = pool.submit(() -> { pair.still = "one"; return action.call(); });
      var second = pool.submit(() -> { pair.clip = new File("one"); return action.call(); });
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
      assertEquals(1, count.get());
      assertEquals("saved", pair.await());
    } finally { pool.shutdownNow(); }
  }

  @Test public void storeFailurePropagatesWithoutRetryingOrReportingSuccess() throws Exception {
    var pair = new SingleLive<String>();
    pair.still = "image";
    pair.clip = new File("clip");
    pair.schedule(Runnable::run, (a,b) -> { throw new IOException("full"); });
    assertEquals("full", assertThrows(IOException.class, pair::await).getMessage());
    pair.schedule(Runnable::run, (a,b) -> { throw new AssertionError(); });
    assertEquals("full", assertThrows(IOException.class, pair::await).getMessage());
  }

  @Test public void lastVerifiedOriginalDoesNotWaitForPackingOrPublishTwice() throws Exception {
    var pair = new SingleLive<String>();
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      pair.clip = new File("clip");
      pair.still = "still";
      var ready = pool.submit(() -> pair.schedule(pool, (image,clip) -> {
        started.countDown();
        try { assertTrue(release.await(3,TimeUnit.SECONDS)); }
        catch (InterruptedException e) { throw new IOException(e); }
        return "packed";
      }));
      assertTrue(started.await(1, TimeUnit.SECONDS));
      ready.get(1,TimeUnit.SECONDS);
      pair.schedule(pool, (a,b) -> { throw new AssertionError(); });
      release.countDown();
      assertEquals("packed",pair.await());
    } finally {release.countDown(); pool.shutdownNow();}
  }
}
