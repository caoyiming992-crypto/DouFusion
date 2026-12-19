package com.hhst.dydownloader.fusion;

import static org.junit.Assert.*;

import com.hhst.dydownloader.manager.DownloadTask;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class DownloadNoticesTest {
  @Test public void delayedStartAndProgressShareTheSameThrottleWindow() {
    var task = new DownloadTask(null);
    assertTrue(task.progressNoticeDue(0));
    task.setProgress(9);
    assertTrue(task.delayedProgressNoticeDue(500));
    task.setProgress(10);
    assertFalse(task.progressNoticeDue(501));
    task.setProgress(19);
    assertTrue(task.progressNoticeDue(1000));
    assertFalse(task.delayedProgressNoticeDue(1001));
  }

  @Test public void reportsProgressEvenWhenSamplesSkipExactMultiplesOfTen() {
    var task = new DownloadTask(null);
    assertTrue(task.progressNoticeDue(0));
    task.setProgress(19);
    assertTrue(task.progressNoticeDue(501));
    task.setProgress(28);
    assertFalse(task.progressNoticeDue(999));
    task.setProgress(39);
    assertTrue(task.progressNoticeDue(1001));
    assertFalse(task.progressNoticeDue(1701));
  }

  @Test public void intermediateUpdatesAreThrottledAndRestartResetsTheClock() {
    var task = new DownloadTask(null);
    assertTrue(task.progressNoticeDue(10));
    task.setProgress(10);
    assertFalse(task.progressNoticeDue(509));
    task.setProgress(20);
    assertTrue(task.progressNoticeDue(510));
    task.setProgress(0);
    assertTrue(task.progressNoticeDue(511));
  }

  @Test(timeout = 5000) public void slowNotificationCannotStopTransfersOrOvertakeCompletionAndRemoval()
      throws Exception {
    var events = new ArrayList<String>();
    var started = new CountDownLatch(1);
    var unblock = new CountDownLatch(1);
    var transferContinued = new CountDownLatch(1);
    var transfer = new Thread(() -> {
      DownloadNotices.dispatch(() -> {
        started.countDown();
        try { unblock.await(); } catch (InterruptedException stop) { throw new AssertionError(stop); }
        events.add("progress");
      }, false);
      transferContinued.countDown();
      DownloadNotices.dispatch(() -> events.add("completed"), true);
      events.add("returned");
      DownloadNotices.dispatch(() -> events.add("removed"), false);
    });
    transfer.start();
    try {
      assertTrue(started.await(2, TimeUnit.SECONDS));
      assertTrue(transferContinued.await(1, TimeUnit.SECONDS));
    } finally { unblock.countDown(); }
    transfer.join();
    DownloadNotices.dispatch(() -> {}, true);
    assertEquals(List.of("progress", "completed", "returned", "removed"), events);
  }
}
