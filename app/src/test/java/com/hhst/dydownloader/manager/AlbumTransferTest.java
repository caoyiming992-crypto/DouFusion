package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class AlbumTransferTest {
  @Test public void firstThreeLiveStillsCanStartEarlyWithoutReorderingResults() throws Exception {
    var workers = Executors.newSingleThreadExecutor();
    var started = new java.util.ArrayList<Integer>();
    try {
      var results = DownloadManager.runIndexedTasks(8, workers, true, i -> {
        started.add(i);
        return i;
      });
      assertEquals(List.of(1, 3, 5, 0, 2, 4, 6, 7), started);
      assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7), results);
    } finally {
      workers.shutdownNow();
    }
  }

  @Test public void parallelProgressTracksEveryAssetAndDoesNotRegressOnRetry() throws Exception {
    var announcements = new java.util.ArrayList<Integer>();
    var progress = new AlbumProgress(901, announcements::add);
    var workers = Executors.newFixedThreadPool(4);
    try {
      DownloadManager.runIndexedTasks(901, workers, index -> {
        progress.update(index, 37);
        progress.update(index, 12);
        progress.update(index, 100);
        return index;
      });
      assertEquals(100, announcements.size());
      for (int i = 1; i <= 100; i++) assertEquals(i, announcements.get(i - 1).intValue());
    } finally {
      workers.shutdownNow();
    }
  }

  @Test public void laterFailureAbortsEvenWhileFirstAssetWaits() throws Exception {
    var assets = Executors.newFixedThreadPool(2);
    var coordinator = Executors.newSingleThreadExecutor();
    var firstStarted = new CountDownLatch(1);
    var firstExited = new CountDownLatch(1);
    var holdFirst = new CountDownLatch(1);
    try {
      var round = coordinator.submit(() -> DownloadManager.runIndexedTasks(2, assets, index -> {
        if (index == 1) {
          try { firstStarted.await(); }
          catch (InterruptedException stopped) { throw new IOException(stopped); }
          throw new IOException("second asset failed");
        }
        firstStarted.countDown();
        try { holdFirst.await(); }
        catch (InterruptedException stopped) { throw new IOException(stopped); }
        finally { firstExited.countDown(); }
        return index;
      }));
      var failure = assertThrows(ExecutionException.class, () -> round.get(900, TimeUnit.MILLISECONDS));
      assertEquals("second asset failed", failure.getCause().getMessage());
      assertTrue(firstExited.await(900, TimeUnit.MILLISECONDS));
    } finally {
      holdFirst.countDown();
      coordinator.shutdownNow();
      assets.shutdownNow();
    }
  }

  @Test public void writesResultsInAlbumOrderWhenResourcesFinishOutOfOrder() throws Exception {
    var assets = Executors.newFixedThreadPool(2);
    var secondFinished = new CountDownLatch(1);
    try {
      var list = DownloadManager.runIndexedTasks(2, assets, index -> {
        if (index == 1) secondFinished.countDown();
        else try { assertTrue(secondFinished.await(2, TimeUnit.SECONDS)); }
        catch (InterruptedException stopped) { throw new IOException(stopped); }
        return index;
      });
      assertEquals(List.of(0, 1), list);
    } finally {
      assets.shutdownNow();
    }
  }
}
