package com.hhst.dydownloader.manager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.hhst.dydownloader.db.DownloadTaskEntity;
import com.hhst.dydownloader.db.DownloadTaskDao;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class DownloadQueueTest {
  @Test public void newSaveWakesWaitingAnalysisWithoutHoldingQueueLock() throws Exception {
    var current = task(Platform.DOUYIN, "burst", DownloadTask.Status.DOWNLOADING);
    var next = task(Platform.DOUYIN, "next-burst", DownloadTask.Status.QUEUED);
    clearTasks();
    var waiter = new FutureTask<>(() -> {
      DownloadQueue.awaitSaveGap(5000);
      return DownloadQueue.hasWaitingTasks();
    });
    var worker = new Thread(waiter, "local-analysis");
    try {
      currentTasks().add(current);
      DownloadQueue.completeTask(current, () -> {});
      worker.start();
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
      while (worker.getState() != Thread.State.TIMED_WAITING && !waiter.isDone() && System.nanoTime() < until)
        Thread.sleep(2);
      assertEquals(Thread.State.TIMED_WAITING, worker.getState());
      synchronized (DownloadQueue.class) {
        currentTasks().add(next);
        DownloadQueue.class.notifyAll(); // same signal as a completed admission
      }
      assertTrue(waiter.get(1, TimeUnit.SECONDS));
    } finally {
      waiter.cancel(true);
      worker.join(1000);
      clearTasks();
    }
  }

  @Test public void deletingASlideProtectsParentAndOnlyFetchesRelevantHistoryKeys() throws Exception {
    Field initialized = DownloadQueue.class.getDeclaredField("initialized");
    Field deferred = DownloadQueue.class.getDeclaredField("historyDeferred");
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    initialized.setAccessible(true);
    deferred.setAccessible(true);
    database.setAccessible(true);
    boolean wasInitialized = initialized.getBoolean(null);
    boolean old = deferred.getBoolean(null);
    var previousDao = database.get(null);
    var parent = task(Platform.DOUYIN, "album", DownloadTask.Status.QUEUED);
    var sibling = task(Platform.DOUYIN, "album#photo:2", DownloadTask.Status.QUEUED);
    var key = "DOUYIN:album#photo:1";
    var keys = Set.of(key);
    var deletes = new AtomicInteger();
    try {
      clearTasks();
      DownloadQueue.flush();
      initialized.setBoolean(null, true);
      deferred.setBoolean(null, true);
      currentTasks().addAll(List.of(parent, sibling));
      database.set(null, fakeDao((p, method, args) -> {
        if (method.getName().equals("completedKeysForDeletion")) {
          assertEquals(keys, args[0]);
          assertEquals(false, args[1]);
          return List.of(key);
        }
        assertEquals("deleteByKeys", method.getName());
        assertEquals(List.of(key), args[0]);
        deletes.incrementAndGet();
        return null;
      }));
      assertFalse(DownloadQueue.cancelForDeletion(keys, false, Set.of()));
      currentTasks().remove(parent);
      assertTrue(DownloadQueue.cancelForDeletion(keys, false, Set.of()));
      assertEquals(1, deletes.get());
      assertTrue(DownloadQueue.contains(sibling));
      assertEquals(0, DownloadQueue.addParsedWork(parent.getResourceItem(), null, 0));
      assertTrue(deferred.getBoolean(null));
    } finally {
      DownloadQueue.finishDeletion(keys, false, Set.of());
      initialized.setBoolean(null, wasInitialized);
      database.set(null, previousDao);
      deferred.setBoolean(null, old);
      clearTasks();
    }
  }

  @Test public void legacySlideProtectsTheParentWithoutRemovingSiblingsOrTheirHistory() {
    var keys = Set.of("DOUYIN:id:22");
    var parent = Set.of("DOUYIN:work", "DOUYIN:id:21");
    assertTrue(DownloadQueue.cancelForDeletion(keys, false, parent));
    try {
      assertFalse(DownloadQueue.cancelForDeletion(Set.of("DOUYIN:work"), true, Set.of()));
      assertFalse(DownloadQueue.cancelForDeletion(Set.of("DOUYIN:id:23"), false, parent));
    } finally {
      DownloadQueue.finishDeletion(keys, false, parent);
    }
    assertTrue(DownloadQueue.cancelForDeletion(Set.of("DOUYIN:work"), true, Set.of()));
    DownloadQueue.finishDeletion(Set.of("DOUYIN:work"), true, Set.of());
  }

  @Test public void admissionOwnsTheKeyDuringLookupAndReleasesItOnSkipOrFailure() {
    String key = "DOUYIN:lookup";
    assertFalse(DownloadQueue.admit(key, () -> {
      assertFalse(DownloadQueue.mayDiscardStaging(key));
      assertFalse(DownloadQueue.admit(key, () -> {
        throw new AssertionError("duplicate database lookup");
      }));
      return null;
    }));
    assertTrue(DownloadQueue.mayDiscardStaging(key));
    try {
      DownloadQueue.admit(key, () -> { throw new IllegalStateException("lookup failed"); });
      fail("lookup failure must be reported");
    } catch (IllegalStateException expected) {
      assertEquals("lookup failed", expected.getMessage());
    }
    assertTrue(DownloadQueue.mayDiscardStaging(key));
  }

  @Test public void confirmedDeletionRejectsOnlyTheMatchingAdmissionAndGuardsUntilReleased() throws Exception {
    Field initialized = DownloadQueue.class.getDeclaredField("initialized");
    initialized.setAccessible(true);
    boolean wasInitialized = initialized.getBoolean(null);
    var item = task(Platform.DOUYIN, "album#photo:1", DownloadTask.Status.FAILED);
    var other = task(Platform.TIKTOK, "album#photo:1", DownloadTask.Status.FAILED);
    Field field = DownloadQueue.class.getDeclaredField("admitting");
    field.setAccessible(true);
    @SuppressWarnings("unchecked") Set<String> admitting = (Set<String>) field.get(null);
    var keys = Set.of("DOUYIN:album");
    try {
      initialized.setBoolean(null, true);
      clearTasks();
      currentTasks().addAll(List.of(item, other));
      admitting.add(item.getResourceKey());
      assertFalse(DownloadQueue.cancelForDeletion(keys, true, Set.of()));
      assertTrue(DownloadQueue.contains(item));
      admitting.remove(item.getResourceKey());
      admitting.add(other.getResourceKey());
      assertTrue(DownloadQueue.cancelForDeletion(keys, true, Set.of()));
      assertFalse(DownloadQueue.contains(item));
      assertTrue(DownloadQueue.contains(other));
      assertFalse(DownloadQueue.cancelForDeletion(Set.of(item.getResourceKey()), false, Set.of()));
      assertEquals(0, DownloadQueue.addParsedWork(item.getResourceItem(), null, 0));
      DownloadQueue.finishDeletion(keys, true, Set.of());
      assertTrue(DownloadQueue.cancelForDeletion(keys, true, Set.of()));
    } finally {
      DownloadQueue.finishDeletion(keys, true, Set.of());
      admitting.remove(item.getResourceKey());
      admitting.remove(other.getResourceKey());
      initialized.setBoolean(null, wasInitialized);
      clearTasks();
    }
  }


  private static DownloadTaskDao fakeDao(java.lang.reflect.InvocationHandler handler) {
    return (DownloadTaskDao) java.lang.reflect.Proxy.newProxyInstance(
        DownloadTaskDao.class.getClassLoader(), new Class<?>[]{DownloadTaskDao.class}, handler);
  }

  @Test public void cancelWaitsForRoomWithoutHoldingTheQueueOrStartingTheCancelledItem() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previous = database.get(null);
    var first = task(Platform.DOUYIN, "first", DownloadTask.Status.QUEUED);
    var next = task(Platform.DOUYIN, "next", DownloadTask.Status.QUEUED);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var action = new FutureTask<>(() -> DownloadQueue.applyLibraryAction(first.getKey(), 1L, "QUEUED", 0, false));
    var caller = new Thread(action);
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().addAll(List.of(first, next));
      database.set(null, fakeDao((p, method, args) -> {
        entered.countDown();
        if (!release.await(4, TimeUnit.SECONDS)) throw new AssertionError("blocked queue");
        return method.getReturnType() == int.class ? 1 : null;
      }));
      caller.start();
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      org.junit.Assert.assertThrows(TimeoutException.class, () -> action.get(100, TimeUnit.MILLISECONDS));
      assertTrue(DownloadQueue.contains(first));
      assertEquals(next, DownloadQueue.nextForWorker());
      assertFalse(DownloadQueue.applyLibraryAction(first.getKey(), 1L, "QUEUED", 0, false));
      assertFalse(DownloadQueue.admit(first.getKey(), () -> { throw new AssertionError("replacement"); }));
      caller.interrupt();
      release.countDown();
      assertTrue(action.get(2, TimeUnit.SECONDS));
      assertEquals(List.of(next), currentTasks());
    } finally {
      release.countDown();
      caller.join(4000);
      DownloadQueue.flush();
      database.set(null, previous);
      clearTasks();
    }
  }

  @Test public void failedOrStaleCancelRetainsTheTaskAndReleasesItsReservation() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previous = database.get(null);
    var failed = task(Platform.DOUYIN, "cancel", DownloadTask.Status.FAILED);
    failed.setRetries(3);
    var writes = new AtomicInteger();
    var failure = new IllegalStateException("disk full");
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().add(failed);
      database.set(null, fakeDao((p, method, args) -> {
        if (method.getReturnType() == void.class) return null;
        assertEquals(List.of(failed.getKey(), 1L, "FAILED", 3), java.util.Arrays.asList(args));
        int attempt = writes.getAndIncrement();
        if (attempt == 0) throw failure;
        return attempt == 1 ? 0 : 1;
      }));
      var error = org.junit.Assert.assertThrows(IllegalStateException.class,
          () -> DownloadQueue.applyLibraryAction(failed.getKey(), 1L, "FAILED", 3, false));
      org.junit.Assert.assertSame(failure, error.getCause());
      assertTrue(DownloadQueue.contains(failed));
      assertFalse(DownloadQueue.applyLibraryAction(failed.getKey(), 1L, "FAILED", 3, false));
      assertTrue(DownloadQueue.contains(failed));
      assertTrue(DownloadQueue.applyLibraryAction(failed.getKey(), 1L, "FAILED", 3, false));
      assertFalse(DownloadQueue.contains(failed));
    } finally {
      DownloadQueue.flush();
      database.set(null, previous);
      clearTasks();
    }
  }

  @Test public void cancellingAnActiveTaskCannotRacePublication() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previous = database.get(null);
    var running = task(Platform.DOUYIN, "active", DownloadTask.Status.DOWNLOADING);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var publishing = new CountDownLatch(1);
    var action = new FutureTask<>(() -> DownloadQueue.applyLibraryAction(running.getKey(), 1L, "DOWNLOADING", 0, false));
    var publish = new FutureTask<>(() -> {
      publishing.countDown();
      try {
        DownloadQueue.completeTask(running, () -> fail("cancelled work reached the media transaction"));
        return false;
      } catch (CancellationException cancelled) {
        return true;
      }
    });
    var caller = new Thread(action);
    var worker = new Thread(publish);
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().add(running);
      database.set(null, fakeDao((p, method, args) -> {
        entered.countDown();
        if (!release.await(4, TimeUnit.SECONDS)) throw new AssertionError("stuck");
        return method.getReturnType() == int.class ? 1 : null;
      }));
      caller.start();
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      worker.start();
      assertTrue(publishing.await(2, TimeUnit.SECONDS));
      org.junit.Assert.assertThrows(TimeoutException.class, () -> publish.get(100, TimeUnit.MILLISECONDS));
      release.countDown();
      assertTrue(action.get(2, TimeUnit.SECONDS));
      assertTrue(publish.get(2, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      caller.join(4000);
      worker.join(4000);
      DownloadQueue.flush();
      database.set(null, previous);
      clearTasks();
    }
  }

  @Test public void cancellingALegacyAliasMustRespectBothReservedKeys() throws Exception {
    var item = task(Platform.DOUYIN, "canonical", DownloadTask.Status.FAILED);
    var alias = new DownloadTask("DOUYIN:legacy", item.getResourceItem(), 1);
    alias.setStatus(DownloadTask.Status.FAILED);
    Field field = DownloadQueue.class.getDeclaredField("admitting");
    field.setAccessible(true);
    @SuppressWarnings("unchecked") Set<String> admitting = (Set<String>) field.get(null);
    try {
      clearTasks();
      currentTasks().add(alias);
      for (String key : List.of(alias.getKey(), alias.getResourceKey())) {
        admitting.add(key);
        assertFalse(DownloadQueue.applyLibraryAction(alias.getKey(), 1L, "FAILED", 0, false));
        assertTrue(admitting.remove(key));
        assertTrue(DownloadQueue.contains(alias));
      }
    } finally {
      admitting.remove(alias.getKey());
      admitting.remove(alias.getResourceKey());
      clearTasks();
    }
  }


  @Test public void queueActionRejectsStaleRowsAndNeverLoadsAllCompletedHistory() throws Exception {
    Field deferred = DownloadQueue.class.getDeclaredField("historyDeferred");
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    deferred.setAccessible(true);
    database.setAccessible(true);
    boolean old = deferred.getBoolean(null);
    var previousDao = database.get(null);
    var row = task(Platform.DOUYIN, "single", DownloadTask.Status.FAILED);
    var deletes = new AtomicInteger();
    try {
      clearTasks();
      DownloadQueue.flush();
      currentTasks().add(row);
      deferred.setBoolean(null, true);
      database.set(null, fakeDao((p, method, args) -> {
        if ("removeCompleted".equals(method.getName())) {
          assertEquals("DOUYIN:old", args[0]);
          assertEquals(0, args[2]);
          return Long.valueOf(123).equals(args[1]) ? 1 : 0;
        }
        assertEquals("removeVersion", method.getName());
        assertEquals(row.getKey(), args[0]);
        assertEquals(List.of(row.getKey(), 1L, "FAILED", 0), java.util.Arrays.asList(args));
        deletes.incrementAndGet();
        return 1;
      }));
      assertFalse(DownloadQueue.applyLibraryAction(row.getKey(), null, null, null, false));
      assertFalse(DownloadQueue.applyLibraryAction(row.getKey(), null, null, null, true));
      assertFalse(DownloadQueue.applyLibraryAction("DOUYIN:old", null, null, null, false));
      assertFalse(DownloadQueue.applyLibraryAction(row.getKey(), 0L, "FAILED", 0, false));
      assertFalse(DownloadQueue.applyLibraryAction(row.getKey(), 1L, "FAILED", 1, true));
      assertFalse(DownloadQueue.applyLibraryAction(row.getKey(), 1L, "QUEUED", 0, false));
      assertFalse(DownloadQueue.applyLibraryAction(row.getKey(), 1L, "FAILED", null, false));
      assertTrue(DownloadQueue.contains(row));
      assertFalse(DownloadQueue.applyLibraryAction("DOUYIN:old", 0L, "COMPLETED", 0, false));
      assertTrue(DownloadQueue.applyLibraryAction("DOUYIN:old", 123L, "COMPLETED", 0, false));
      assertTrue(DownloadQueue.applyLibraryAction(row.getKey(), 1L, "FAILED", 0, false));
      DownloadQueue.flush();
      assertEquals(1, deletes.get());
      assertTrue(deferred.getBoolean(null));
      assertTrue(currentTasks().isEmpty());
    } finally {
      database.set(null, previousDao);
      deferred.setBoolean(null, old);
      clearTasks();
    }
  }

  @Test public void selectionIsDurableAsOneBatchAndKeepsPriorRowsOnFailure() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previousDao = database.get(null);
    var prior = task(Platform.DOUYIN, "one", DownloadTask.Status.FAILED);
    var other = task(Platform.DOUYIN, "two", DownloadTask.Status.QUEUED);
    var active = task(Platform.DOUYIN, "active", DownloadTask.Status.DOWNLOADING);
    var selection = List.of(prior.getResourceItem(), other.getResourceItem(),
        other.getResourceItem(), active.getResourceItem());
    var failure = new IllegalStateException("no space");
    var writes = new AtomicInteger();
    var wakes = new AtomicInteger();
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().addAll(List.of(prior, active));
      database.set(null, fakeDao((p, method, args) -> {
        if (!method.getName().equals("upsertSelection")) {
          writes.incrementAndGet();
          return null;
        }
        assertEquals(List.of(prior, active), currentTasks());
        var rows = (List<?>) args[0];
        assertEquals(2, rows.size());
        assertEquals(prior.getKey(), ((DownloadTaskEntity) rows.get(0)).taskKey);
        assertEquals(other.getKey(), ((DownloadTaskEntity) rows.get(1)).taskKey);
        if (writes.incrementAndGet() == 1) throw failure;
        return null;
      }));
      org.junit.Assert.assertThrows(DownloadQueue.ScheduleUnavailable.class,
          () -> DownloadQueue.enqueue(selection, () -> false));
      var rejected = org.junit.Assert.assertThrows(IllegalStateException.class,
          () -> DownloadQueue.enqueue(selection, () -> true));
      org.junit.Assert.assertSame(failure, rejected.getCause());
      assertEquals(List.of(prior, active), currentTasks());
      assertEquals(2, DownloadQueue.enqueue(selection, () -> wakes.incrementAndGet() == 1));
      assertEquals(0, DownloadQueue.enqueue(selection, () -> { throw new AssertionError(); }));
      assertEquals(1, wakes.get());
      assertEquals(2, writes.get());
      assertEquals(3, currentTasks().size());
      assertTrue(currentTasks().contains(active));
      assertFalse(currentTasks().contains(prior));
    } finally {
      DownloadQueue.flush();
      database.set(null, previousDao);
      clearTasks();
    }
  }

  @Test public void acceptedInsertIsVisibleToWorkerEvenIfSubmittingPageClosed() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previousDao = database.get(null);
    var inserted = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var task = task(Platform.DOUYIN, "link", DownloadTask.Status.QUEUED);
    var result = new java.util.concurrent.FutureTask<>(() -> {
      DownloadQueue.commitAdmission(task, 3L, 5L, () -> 7L);
      return Thread.currentThread().isInterrupted();
    });
    Thread caller = new Thread(result);
    try {
      clearTasks();
      DownloadQueue.flush();
      database.set(null, fakeDao((p, method, args) -> {
        assertEquals("upsert", method.getName());
        inserted.countDown();
        assertTrue(release.await(4, java.util.concurrent.TimeUnit.SECONDS));
        return null;
      }));
      caller.start();
      assertTrue(inserted.await(4, java.util.concurrent.TimeUnit.SECONDS));
      caller.interrupt();
      caller.join(50);
      release.countDown();
      assertTrue(result.get(4, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(new DownloadTask.Admission(3, 5, 7), task.admission);
      assertEquals(List.of(task), currentTasks());
    } finally {
      release.countDown();
      caller.join(4000);
      DownloadQueue.flush();
      database.set(null, previousDao);
      clearTasks();
    }
  }

  @Test public void failedLinkInsertCannotReplaceAnExistingFailedTaskOrAcknowledgeIt() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previousDao = database.get(null);
    var prior = task(Platform.DOUYIN, "link", DownloadTask.Status.FAILED);
    var replacement = task(Platform.DOUYIN, "link", DownloadTask.Status.QUEUED);
    var failure = new IllegalStateException("disk full");
    try {
      clearTasks();
      DownloadQueue.flush();
      currentTasks().add(prior);
      database.set(null, fakeDao((p, method, args) -> {
        assertEquals("upsert", method.getName());
        assertEquals("QUEUED", ((DownloadTaskEntity) args[0]).status);
        throw failure;
      }));
      try {
        DownloadQueue.commitAdmission(replacement, 0L, 0L, () -> 1L);
        fail("must propagate the failed insert");
      } catch (IllegalStateException expected) {
        org.junit.Assert.assertSame(failure, expected.getCause());
      }
      assertEquals(List.of(prior), currentTasks());
    } finally {
      database.set(null, previousDao);
      clearTasks();
    }
  }

  @Test public void aLateFailureOnlyUpdatesTheAttemptThatWasRunning() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previousDao = database.get(null);
    var task = task(Platform.DOUYIN, "replacement", DownloadTask.Status.FAILED);
    task.setRetries(3);
    task.setProgress(55);
    task.setError("partial");
    var calls = new java.util.ArrayList<List<Object>>();
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().add(task);
      database.set(null, fakeDao((p, method, args) -> {
        calls.add(List.of(method.getName(), java.util.Arrays.asList(args)));
        return null;
      }));
      DownloadQueue.updateTask(task);
      DownloadQueue.flush();
      assertEquals(List.of(List.of("markFailed", List.of(task.getKey(), 1L, 3, 55, "partial"))), calls);
    } finally {
      database.set(null, previousDao);
      clearTasks();
    }
  }

  @Test public void aStaleStartOrPauseMustNotReinsertOverTheCurrentRow() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previousDao = database.get(null);
    var active = task(Platform.DOUYIN, "replaced-start", DownloadTask.Status.DOWNLOADING);
    active.setRetries(3);
    var calls = new java.util.ArrayList<List<Object>>();
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().add(active);
      database.set(null, fakeDao((p, method, args) -> {
        calls.add(List.of(method.getName(), java.util.Arrays.asList(args)));
        return method.getReturnType() == int.class ? 0 : null;
      }));
      DownloadQueue.libraryVisibilityChanged(true);
      try {
        DownloadQueue.updateTask(active);
        active.setProgress(51);
        DownloadQueue.updateTask(active);
        active.setStatus(DownloadTask.Status.QUEUED);
        active.setProgress(0);
        active.setError("unchanged");
        DownloadQueue.updateTask(active);
      } finally {
        DownloadQueue.libraryVisibilityChanged(false);
      }
      DownloadQueue.flush();
      assertEquals(List.of(List.of("markRunning", List.of(active.getKey(), 1L, 3)),
          List.of("updateProgress", List.of(active.getKey(), 1L, 3, 51)),
          List.of("markInterrupted", List.of(active.getKey(), 1L, 3, "unchanged"))), calls);
    } finally {
      DownloadQueue.flush();
      database.set(null, previousDao);
      clearTasks();
    }
  }

  @Test public void finishingAnIdleDrainDoesNotWakeTheDatabaseWorker() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("DB_EXECUTOR");
    database.setAccessible(true);
    var executor = (java.util.concurrent.ThreadPoolExecutor) database.get(null);
    DownloadQueue.flush();
    long before = executor.getTaskCount();
    DownloadQueue.flush();
    DownloadQueue.flush();
    assertEquals(before, executor.getTaskCount());
  }

  @Test public void aPendingWriteMustFinishBeforeTheQueueCanReportDrained() throws Exception {
    Field database = DownloadQueue.class.getDeclaredField("downloadTaskDao");
    database.setAccessible(true);
    var previousDao = database.get(null);
    var active = task(Platform.DOUYIN, "pending-db-write", DownloadTask.Status.DOWNLOADING);
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var flushing = new java.util.concurrent.CountDownLatch(1);
    var written = new java.util.concurrent.atomic.AtomicBoolean(false);
    try {
      DownloadQueue.flush();
      clearTasks();
      currentTasks().add(active);
      database.set(null, fakeDao((p, method, args) -> {
        entered.countDown();
        if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("stuck");
        written.set(true);
        return method.getReturnType() == int.class ? 1 : null;
      }));
      DownloadQueue.updateTask(active);
      assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS));
      var pending = new java.util.concurrent.FutureTask<Boolean>(() -> {
        flushing.countDown();
        DownloadQueue.flush();
        return written.get();
      });
      var thread = new Thread(pending);
      thread.start();
      assertTrue(flushing.await(2, java.util.concurrent.TimeUnit.SECONDS));
      // A disabled fence can return without observing the still-blocked write.
      try {
        pending.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        fail("flush returned while a task state mutation was in flight");
      } catch (java.util.concurrent.TimeoutException expected) {}
      release.countDown();
      assertTrue(pending.get(2, java.util.concurrent.TimeUnit.SECONDS));
    } finally {
      release.countDown();
      DownloadQueue.flush();
      database.set(null, previousDao);
      clearTasks();
    }
  }

  @Test public void restoreRepairsDamagedAndInterruptedRowsOnceWithoutRewritingPayloads() {
    var broken = DownloadTaskEntity.fromTask(task(Platform.DOUYIN, "broken", DownloadTask.Status.QUEUED));
    broken.hookRequestJson = "{invalid";
    var running = DownloadTaskEntity.fromTask(task(Platform.DOUYIN, "running", DownloadTask.Status.DOWNLOADING));
    running.progress = 74;
    var waiting = DownloadTaskEntity.fromTask(task(Platform.DOUYIN, "waiting", DownloadTask.Status.QUEUED));
    var rows = List.of(broken, running, waiting);
    var updates = new AtomicInteger();
    var dao = fakeDao((p, method, args) -> {
      assertEquals("repairState", method.getName());
      var row = args[0].equals(broken.taskKey) ? broken : running;
      assertEquals(row.taskKey, args[0]);
      assertEquals(row.addedAt, args[1]);
      row.status = (String) args[2];
      row.progress = (int) args[3];
      row.error = (String) args[4];
      updates.incrementAndGet();
      return null;
    });
    for (int n = 0; n < 2; n++) {
      DownloadQueue.repairRestoredStates(dao, rows, DownloadQueue.buildRestorePlan(rows).tasks());
    }
    assertEquals(2, updates.get());
    assertEquals("FAILED", broken.status);
    assertEquals("{invalid", broken.hookRequestJson);
    org.junit.Assert.assertNotNull(broken.error);
    assertEquals("QUEUED", running.status);
    assertEquals(0, running.progress);
    assertEquals("QUEUED", waiting.status);
  }

  @Test public void deletionCannotRaceTheAdmissionOfAnotherTaskWithTheSameKey() throws Exception {
    Field field = DownloadQueue.class.getDeclaredField("admitting");
    field.setAccessible(true);
    @SuppressWarnings("unchecked") Set<String> admitting = (Set<String>) field.get(null);
    var old = task(Platform.DOUYIN, "new-submission", DownloadTask.Status.FAILED);
    try {
      clearTasks();
      currentTasks().add(old);
      admitting.add(old.getResourceKey());
      DownloadQueue.removeTasksForResource(old.getResourceItem());
      assertTrue(DownloadQueue.contains(old));
    } finally {
      admitting.remove(old.getResourceKey());
      clearTasks();
    }
  }

  @Test public void staleRetryCannotReplaceAnotherAttemptWithTheSameKey() throws Exception {
    var failed = task(Platform.DOUYIN, "same-key", DownloadTask.Status.FAILED);
    var stale = failed.copy();
    failed.setRetries(1);
    try {
      clearTasks();
      currentTasks().add(failed);
      assertFalse(DownloadQueue.retryTask(stale));
      assertEquals(DownloadTask.Status.FAILED, failed.getStatus());
    } finally {
      clearTasks();
    }
  }

  @Test
  public void deferredHistoryKeepsRetryAndDoesNotDuplicateCompletedTasks() {
    var current = task(Platform.DOUYIN, "same", DownloadTask.Status.DOWNLOADING);
    current.setProgress(67);
    var stale = task(Platform.DOUYIN, "same", DownloadTask.Status.COMPLETED);
    var old = task(Platform.DOUYIN, "old", DownloadTask.Status.COMPLETED);
    var queue = new java.util.ArrayList<>(List.of(current));
    DownloadQueue.mergeHistory(queue, List.of(old, stale));
    DownloadQueue.mergeHistory(queue, List.of(old, stale));
    assertEquals(List.of(current, old), queue);
    assertEquals(67, queue.get(0).getProgress());
    assertEquals(DownloadTask.Status.DOWNLOADING, queue.get(0).getStatus());
  }

  @Test
  public void reopenedLibraryShowsLivePercentageOnlyForMatchingTask() throws Exception {
    var downloading = task(Platform.DOUYIN, "live-progress", DownloadTask.Status.DOWNLOADING);
    downloading.setProgress(61);
    try {
      clearTasks();
      currentTasks().add(downloading);
      assertEquals(61, DownloadQueue.liveProgress(downloading.getKey(), 20));
      assertEquals(40, DownloadQueue.liveProgress("another-key", 40));
      clearTasks();
      assertEquals(20, DownloadQueue.liveProgress(downloading.getKey(), 20));
    } finally {
      clearTasks();
    }
  }

  @Test
  public void completionReleasesSignedAlbumSourcesOnlyAfterCommit() throws Exception {
    var live = new com.hhst.dydownloader.fusion.BridgeRequest.Asset("live",
        "https://v.douyinvod.com/live", "https://p.douyinpic.com/original");
    var request = new com.hhst.dydownloader.fusion.BridgeRequest(
        "1234", "", "author", "test", "", "post", 0, List.of(live));
    var item = new ResourceItem(Platform.DOUYIN, null, 0L, 0, "post", "test", CardType.ALBUM,
        1L, 1, false, live.still(), null, "1234", List.of(live.url()), true, "", "", "author");
    var task = new DownloadTask(item);
    task.setHookRequest(request);
    task.setStatus(DownloadTask.Status.DOWNLOADING);
    try {
      clearTasks();
      currentTasks().add(task);
      org.junit.Assert.assertThrows(IllegalStateException.class,
          () -> DownloadQueue.completeTask(task, () -> { throw new IllegalStateException("rollback"); }));
      assertEquals(request, task.getHookRequest());
      assertEquals(List.of(live.url()), task.getResourceItem().downloadUrls());
      DownloadQueue.completeTask(task, () -> assertEquals(request, task.getHookRequest()));
      var saved = DownloadQueue.getTasks().get(0);
      assertEquals(DownloadTask.Status.COMPLETED, saved.getStatus());
      assertEquals(item.key(), saved.getResourceKey());
      assertEquals("author", saved.getResourceItem().authorSecUserId());
      assertEquals(com.hhst.dydownloader.home.HomeMedia.LIVE,
          com.hhst.dydownloader.home.HomeCard.fromTask(saved).media());
      org.junit.Assert.assertNull(saved.getHookRequest());
      assertTrue(saved.getResourceItem().downloadUrls().isEmpty());
      assertEquals(List.of(live.url()), item.downloadUrls());
    } finally {
      clearTasks();
    }
  }


  @Test
  public void removedTaskCannotCompleteOrReplaceANewTaskWithTheSameKey() throws Exception {
    DownloadTask removed = task(Platform.DOUYIN, "same#video", DownloadTask.Status.DOWNLOADING);
    DownloadTask replacement = task(Platform.DOUYIN, "same#video", DownloadTask.Status.QUEUED);
    AtomicInteger saved = new AtomicInteger();
    try {
      clearTasks();
      currentTasks().add(removed);
      DownloadQueue.removeTasksForResource(removed.getResourceItem());
      currentTasks().add(replacement);
      try {
        DownloadQueue.completeTask(removed, saved::incrementAndGet);
        fail("Removed download must be cancelled before saving");
      } catch (java.util.concurrent.CancellationException expected) {
        assertEquals(0, saved.get());
      }
      DownloadQueue.updateTask(removed);
      assertEquals(DownloadTask.Status.QUEUED, DownloadQueue.getTasks().get(0).getStatus());
    } finally {
      clearTasks();
    }
  }

  @Test
  public void deletingOneLeafDoesNotRemoveWholeWorkOrOtherPlatforms() throws Exception {
    DownloadTask leaf = task(Platform.DOUYIN, "work#photo:1", DownloadTask.Status.QUEUED);
    DownloadTask root = task(Platform.DOUYIN, "work", DownloadTask.Status.QUEUED);
    DownloadTask other = task(Platform.TIKTOK, "work#photo:1", DownloadTask.Status.QUEUED);
    try {
      clearTasks();
      currentTasks().addAll(List.of(leaf, root, other));
      DownloadQueue.removeTasksForResource(leaf.getResourceItem());
      assertEquals(Set.of(root.getResourceKey(), other.getResourceKey()),
          DownloadQueue.getTasks().stream().map(DownloadTask::getResourceKey)
              .collect(java.util.stream.Collectors.toSet()));
    } finally {
      clearTasks();
    }
  }

  @Test
  public void retryDoesNotResetAnActiveDownload() throws Exception {
    DownloadTask active = task(Platform.DOUYIN, "work", DownloadTask.Status.DOWNLOADING);
    active.setProgress(70);
    try {
      clearTasks();
      currentTasks().add(active);
      DownloadQueue.retryTaskFor(active.getResourceItem());
      assertEquals(DownloadTask.Status.DOWNLOADING, active.getStatus());
      assertEquals(70, active.getProgress());
    } finally {
      clearTasks();
    }
  }

  @Test
  public void matchesAnyResourceKey_matchesByBaseSourceKey() {
    Set<String> targets = Set.of("TIKTOK:aweme-1234567890");
    assertTrue(
        DownloadQueue.matchesAnyResourceKey("TIKTOK:aweme-1234567890#photo:2", targets));
    assertFalse(
        DownloadQueue.matchesAnyResourceKey("DOUYIN:aweme-1234567890#photo:2", targets));
  }

  @Test
  public void matchesAnyExactResourceKey_requiresExactLeafMatch() {
    Set<String> targets = Set.of("TIKTOK:aweme-1234567890#photo:1");

    assertTrue(
        DownloadQueue.matchesAnyExactResourceKey("TIKTOK:aweme-1234567890#photo:1", targets));
    assertFalse(
        DownloadQueue.matchesAnyExactResourceKey("TIKTOK:aweme-1234567890#photo:2", targets));
    assertFalse(
        DownloadQueue.matchesAnyExactResourceKey("DOUYIN:aweme-1234567890#photo:1", targets));
  }

  @Test
  public void shouldPersist_throttlesIntermediateDownloadingTicks() {
    DownloadTask task = task(Platform.DOUYIN, "aweme-1#video", DownloadTask.Status.DOWNLOADING);
    task.setProgress(0);
    assertTrue(DownloadQueue.shouldPersist(null, -1, task));
    task.setProgress(10);
    assertFalse(DownloadQueue.shouldPersist(DownloadTask.Status.DOWNLOADING, 0, task));
    task.setProgress(20);
    assertTrue(DownloadQueue.shouldPersist(DownloadTask.Status.DOWNLOADING, 0, task));
    task.setStatus(DownloadTask.Status.COMPLETED);
    task.setProgress(100);
    assertTrue(DownloadQueue.shouldPersist(DownloadTask.Status.DOWNLOADING, 20, task));
  }

  @Test
  public void downloadTaskEntityRoundTrip_preservesPlatformAwareResourceKey() {
    DownloadTask original = task(Platform.TIKTOK, "aweme-1234567890#video", DownloadTask.Status.QUEUED);

    DownloadTask restored = DownloadTaskEntity.fromTask(original).toTask();

    assertEquals("TIKTOK:aweme-1234567890#video", restored.getResourceKey());
    assertEquals(Platform.TIKTOK, restored.getResourceItem().platform());
  }

  @Test
  public void runRestoreTaskBlocking_returnsFalseWhenRestoreFails() {
    boolean restored =
        DownloadQueue.runRestoreTaskBlocking(
            () -> {
              throw new IllegalArgumentException("bad persisted row");
            });

    assertFalse(restored);
  }

  @Test
  public void runRestoreTaskBlocking_returnsTrueWhenRestoreSucceeds() {
    boolean restored = DownloadQueue.runRestoreTaskBlocking(() -> {});
    assertTrue(restored);
  }

  @Test
  public void buildRestorePlan_restoresRowsWhenPlatformFallsBackToDefault() {
    DownloadTaskEntity valid =
        DownloadTaskEntity.fromTask(task(Platform.TIKTOK, "aweme-1#video", DownloadTask.Status.QUEUED));
    DownloadTaskEntity fallback =
        DownloadTaskEntity.fromTask(task(Platform.DOUYIN, "aweme-2#video", DownloadTask.Status.QUEUED));
    fallback.platform = null;
    fallback.taskKey = "broken-task-key";

    DownloadQueue.RestorePlan plan = DownloadQueue.buildRestorePlan(List.of(valid, fallback));

    assertEquals(2, plan.tasks().size());
    assertEquals("TIKTOK:aweme-1#video", plan.tasks().get(0).getResourceKey());
    assertEquals("DOUYIN:aweme-2#video", plan.tasks().get(1).getResourceKey());
    assertTrue(plan.invalidTaskKeys().isEmpty());
  }

  @Test
  public void addListener_dispatchesInitialSnapshotThroughListenerExecutor() throws Exception {
    RecordingExecutor recordingExecutor = new RecordingExecutor();
    Executor originalExecutor = swapListenerExecutor(recordingExecutor);
    AtomicInteger callbackCount = new AtomicInteger();
    DownloadQueue.Listener listener = tasks -> callbackCount.incrementAndGet();

    try {
      clearListeners();

      DownloadQueue.addListener(listener);

      assertEquals(0, callbackCount.get());
      assertEquals(1, recordingExecutor.pendingCount());

      recordingExecutor.runAll();

      assertEquals(1, callbackCount.get());
    } finally {
      DownloadQueue.removeListener(listener);
      clearListeners();
      setListenerExecutor(originalExecutor);
    }
  }

  @Test
  public void removeTasksByExactResourceKeys_dispatchesCallbacksThroughListenerExecutor()
      throws Exception {
    RecordingExecutor recordingExecutor = new RecordingExecutor();
    Executor originalExecutor = swapListenerExecutor(recordingExecutor);
    DownloadTask existing =
        task(Platform.DOUYIN, "aweme-delete#photo:1", DownloadTask.Status.QUEUED);
    AtomicInteger callbackCount = new AtomicInteger();
    DownloadQueue.Listener listener = tasks -> callbackCount.incrementAndGet();

    try {
      clearTasks();
      clearListeners();
      currentTasks().add(existing);
      DownloadQueue.addListener(listener);
      recordingExecutor.runAll();
      callbackCount.set(0);

      DownloadQueue.removeTasksByExactResourceKeys(Set.of(existing.getResourceKey()));

      assertEquals(0, callbackCount.get());
      assertEquals(1, recordingExecutor.pendingCount());

      recordingExecutor.runAll();

      assertEquals(1, callbackCount.get());
    } finally {
      DownloadQueue.removeListener(listener);
      clearTasks();
      clearListeners();
      setListenerExecutor(originalExecutor);
    }
  }

  private DownloadTask task(
      Platform platform, String sourceKey, DownloadTask.Status status) {
    ResourceItem item =
        new ResourceItem(
            platform, null, 0L, 0, "item", "", CardType.ALBUM, 1L, 0, true, "", null, sourceKey,
            List.of(), false, "", "");
    DownloadTask task = new DownloadTask(item.key(), item, 1L);
    task.setStatus(status);
    return task;
  }

  @SuppressWarnings("unchecked")
  private List<DownloadTask> currentTasks() throws Exception {
    Field field = DownloadQueue.class.getDeclaredField("TASKS");
    field.setAccessible(true);
    return (List<DownloadTask>) field.get(null);
  }

  @SuppressWarnings("unchecked")
  private Set<DownloadQueue.Listener> currentListeners() throws Exception {
    Field field = DownloadQueue.class.getDeclaredField("LISTENERS");
    field.setAccessible(true);
    return (Set<DownloadQueue.Listener>) field.get(null);
  }

  private void clearTasks() throws Exception {
    currentTasks().clear();
  }

  private void clearListeners() throws Exception {
    currentListeners().clear();
  }

  private Executor swapListenerExecutor(Executor replacement) throws Exception {
    Field field = listenerExecutorField();
    Executor original = (Executor) field.get(null);
    field.set(null, replacement);
    return original;
  }

  private void setListenerExecutor(Executor executor) throws Exception {
    listenerExecutorField().set(null, executor);
  }

  private Field listenerExecutorField() {
    try {
      Field field = DownloadQueue.class.getDeclaredField("listenerExecutor");
      field.setAccessible(true);
      return field;
    } catch (NoSuchFieldException e) {
      fail("DownloadQueue should route listener callbacks through listenerExecutor");
      throw new AssertionError(e);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  private static final class RecordingExecutor implements Executor {
    private final Queue<Runnable> tasks = new ArrayDeque<>();

    @Override
    public void execute(Runnable command) {
      tasks.add(command);
    }

    int pendingCount() {
      return tasks.size();
    }

    void runAll() {
      Runnable next;
      while ((next = tasks.poll()) != null) {
        next.run();
      }
    }
  }

  @Test public void cleanupAfterDrainMustNotEraseReplacementStaging() throws Exception {
    var a = task(Platform.DOUYIN, "work", DownloadTask.Status.DOWNLOADING);
    var b = task(Platform.DOUYIN, "work", DownloadTask.Status.FAILED);
    try {
      clearTasks();
      currentTasks().add(a);
      assertFalse(DownloadQueue.mayDiscardStaging(a.getKey()));
      DownloadQueue.removeTasksForResource(a.getResourceItem());
      assertTrue(DownloadQueue.mayDiscardStaging(a.getKey()));
      currentTasks().add(b);
      assertFalse(DownloadQueue.mayDiscardStaging(a.getKey()));
    } finally {
      clearTasks();
    }
  }

  @Test public void deferredQueueRetiresOnlyNotifiedSuccessAndReloadsByKey() throws Exception {
    Field feature = DownloadQueue.class.getDeclaredField("historyDeferred");
    feature.setAccessible(true);
    boolean old = feature.getBoolean(null);
    var done = task(Platform.DOUYIN, "published", DownloadTask.Status.COMPLETED);
    var retry = task(Platform.DOUYIN, "published", DownloadTask.Status.QUEUED);
    var failure = task(Platform.DOUYIN, "bad", DownloadTask.Status.FAILED);
    DownloadQueue.Listener listener = tasks -> {};
    try {
      clearTasks();
      clearListeners();
      currentTasks().addAll(List.of(done, failure));
      feature.setBoolean(null, false);
      DownloadQueue.releaseCompleted(done);
      assertTrue(DownloadQueue.contains(done));
      feature.setBoolean(null, true);
      currentListeners().add(listener);
      DownloadQueue.releaseCompleted(done);
      assertTrue(DownloadQueue.contains(done));
      clearListeners();
      DownloadQueue.releaseCompleted(failure);
      DownloadQueue.releaseCompleted(done);
      assertEquals(List.of(failure), currentTasks());
      currentTasks().add(retry);
      DownloadQueue.releaseCompleted(done);
      DownloadQueue.mergeHistory(currentTasks(), List.of(done));
      assertEquals(List.of(failure, retry), currentTasks());
    } finally {
      clearTasks();
      clearListeners();
      feature.setBoolean(null, old);
    }
  }

  @Test public void legacyTaskKeepsResourceKeySeparateFromInternalId() throws Exception {
    var original = task(Platform.DOUYIN, "work", DownloadTask.Status.QUEUED);
    assertEquals("DOUYIN:work", new DownloadTask("legacy", original.getResourceItem(), 123).getResourceKey());
    assertEquals("", new DownloadTask(null).getResourceKey());
  }
}
