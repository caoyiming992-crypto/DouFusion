package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.concurrent.*;
import org.junit.Test;

public final class AlbumPipelineTest {
  @Test(timeout=5000) public void singleLivePacksBeforeEitherOriginalFinishesPublishing() throws Exception {
    var pipe = new AlbumPipeline(2, 2);
    var started = new CountDownLatch(2);
    var blocked = new CountDownLatch(1);
    var packed = new CountDownLatch(1);
    try {
      for (int i=0; i<2; i++) pipe.executor().submit(() -> {
        started.countDown();
        blocked.await();
        return 1;
      });
      assertTrue(started.await(2,TimeUnit.SECONDS));
      pipe.pack(packed::countDown);
      assertTrue(packed.await(500,TimeUnit.MILLISECONDS));
    } finally { blocked.countDown(); pipe.finish(); }
  }

  @Test public void everyConcurrencyPreservesEveryTransferExactlyOnce() {
    for (int size=1; size<=10; size++) for (int bits=0; bits<(1<<size); bits++) {
      var still = new java.util.BitSet();
      for (int i=0; i<size; i++) {
        if ((bits & (1<<i))!=0) still.set(i+1+still.cardinality());
      }
      int count = size + still.cardinality();
      for (int limit=1; limit<=Math.min(6,count); limit++) {
        int[] order = java.util.stream.IntStream.range(0,count)
            .map(AlbumPipeline.pairsFirst(count,limit,still::get)).sorted().toArray();
        assertArrayEquals(java.util.stream.IntStream.range(0,count).toArray(), order);
      }
    }
  }

  @Test public void mixedDispatchKeepsBothPartsAndOriginalResultSlots() {
    var lead = AlbumPipeline.pairsFirst(7, 4, i -> i == 2 || i == 5);
    assertArrayEquals(new int[]{2,5,0,1,4,3,6},
        java.util.stream.IntStream.range(0, 7).map(lead).toArray());
    for (int bits = 0; bits < 1024; bits++) {
      int mask = bits;
      var still = new java.util.BitSet();
      int n=10;
      for (int k=0; k<10; k++) if ((mask & (1<<k)) != 0) {
        still.set(k+1+still.cardinality()); n++;
      }
      int[] indices = java.util.stream.IntStream.range(0,n)
          .map(AlbumPipeline.pairsFirst(n, 4, still::get)).toArray();
      assertArrayEquals(java.util.stream.IntStream.range(0,n).toArray(),
          java.util.Arrays.stream(indices).sorted().toArray());
      int pairs = Math.min(3, still.cardinality());
      for (int k=0;k<pairs;k++) {
        assertTrue(still.get(indices[k]));
        assertEquals(indices[k]-1,indices[Math.max(3,pairs)+k]);
      }
    }
  }

  @Test public void queuedSlidesDoNotRaceTheFirstBatchForPermits() throws Exception {
    AlbumPipeline pipe = new AlbumPipeline(2, 4);
    var entered = new CountDownLatch(2);
    var later = new CountDownLatch(1);
    var held = new CountDownLatch(1);
    try {
      for (int i=0; i<2; i++) pipe.executor().submit(() -> {
        entered.countDown();
        held.await();
        return pipe.fetch(() -> 1);
      });
      assertTrue(entered.await(3, TimeUnit.SECONDS));
      pipe.executor().submit(() -> { later.countDown(); return pipe.fetch(() -> 1); });
      assertFalse("No transfer has yielded a local slot", later.await(150, TimeUnit.MILLISECONDS));
      held.countDown();
      assertTrue(later.await(2, TimeUnit.SECONDS));
    } finally { held.countDown(); pipe.finish(); }
  }

  @Test public void lastTransferCanBeginWhileSixMixedPartsArePublishing() throws Exception {
    var pipeline = new AlbumPipeline(4, 7);
    var staged = new CountDownLatch(6);
    var release = new CountDownLatch(1);
    try {
      for (int i = 0; i < 6; i++) {
        pipeline.executor().submit(() -> {
          pipeline.fetch(() -> 1);
          staged.countDown();
          release.await();
          return 1;
        });
      }
      assertTrue(staged.await(3, TimeUnit.SECONDS));
      var tail = pipeline.executor().submit(() -> pipeline.fetch(() -> 7));
      assertEquals(7, (int) tail.get(1, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      pipeline.finish();
    }
  }

  @Test public void localWorkSlotsDoNotIncreaseNetworkConcurrency() throws Exception {
    var pipeline = new AlbumPipeline(4, 9);
    var running = new java.util.concurrent.atomic.AtomicInteger();
    var peak = new java.util.concurrent.atomic.AtomicInteger();
    var ready = new CountDownLatch(4);
    var release = new CountDownLatch(1);
    var results = new java.util.ArrayList<Future<Integer>>();
    try {
      for (int i = 0; i < 9; i++) {
        results.add(pipeline.executor().submit(() -> pipeline.fetch(() -> {
          peak.accumulateAndGet(running.incrementAndGet(), Math::max);
          ready.countDown();
          try { release.await(); }
          catch (InterruptedException e) { throw new IOException(e); }
          finally { running.decrementAndGet(); }
          return 1;
        })));
      }
      assertTrue(ready.await(2, TimeUnit.SECONDS));
      release.countDown();
      for (var future : results) assertEquals(1, (int) future.get(2, TimeUnit.SECONDS));
      assertEquals(4, peak.get());
    } finally {
      release.countDown();
      pipeline.finish();
    }
  }

  @Test public void nextFetchOverlapsBlockedPublication() throws Exception {
    var pipeline = new AlbumPipeline(2, 3);
    var staged = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    Callable<Integer> worker = () -> {
      int value = pipeline.fetch(() -> 7);
      staged.countDown();
      try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
      catch (InterruptedException stop) { throw new IOException(stop); }
      return value;
    };
    var a = pipeline.executor().submit(worker);
    var b = pipeline.executor().submit(worker);
    try {
      assertTrue(staged.await(3, TimeUnit.SECONDS));
      assertEquals(9, (int) pipeline.executor().submit(() ->
          pipeline.fetch(() -> 9)).get(2, TimeUnit.SECONDS));
    } finally { release.countDown(); pipeline.executor().shutdown(); }
    assertEquals(14, a.get() + b.get());
  }

  @Test(timeout=3000) public void serialFailureReleasesBothPermits() throws Exception {
    var pipeline = new AlbumPipeline(1, 4);
    assertNull(pipeline.executor());
    try {
      pipeline.fetch(() -> { throw new IOException("offline"); });
      fail();
    } catch (IOException expected) { assertEquals("offline", expected.getMessage()); }
    assertEquals(1, (int) pipeline.fetch(() -> 1));
  }
}
