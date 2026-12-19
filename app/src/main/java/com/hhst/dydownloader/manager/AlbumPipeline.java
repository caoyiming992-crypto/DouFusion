package com.hhst.dydownloader.manager;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;

/** A network permit ends when the staged file closes, before decoding and MediaStore.
 * Allow for a still, a clip and a packed file in local I/O without raising the network limit.
 * One serial queue owner, no nested executor waits. */
final class AlbumPipeline {
  private final ThreadPoolExecutor workers;
  private final Semaphore transfers;

  AlbumPipeline(int limit, int count) {
    if (limit < 1 || limit > 6 || count < 1) throw new IllegalArgumentException();
    int width = Math.min(count, limit == 1 ? 1 : limit + Math.min(3, limit));
    transfers = width > limit ? new Semaphore(limit, true) : null;
    // Start only the first wave. Grow on hand-off, not on submission, so the
    // tail of an album cannot preempt the first cover/clip pair at startup.
    // For a single pair both workers can be held in MediaStore.update(). A local
    // slot is created on demand only when a verified pair actually needs packing.
    int local = count == 2 ? 1 : 0;
    workers = width == 1 ? null : new ThreadPoolExecutor(Math.min(limit, width), width + local,
        0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> new Thread(r, "df-media"));
  }

  ExecutorService executor() { return workers; }

  void pack(Runnable work) {
    if (workers == null) {
      work.run();
      return;
    }
    grow();
    workers.execute(work);
  }

  void finish() {
    if (workers == null) return;
    workers.shutdownNow();
    // A cancelled Future may still be publishing. Never remove staging while a writer owns it.
    boolean interrupted = false;
    while (!workers.isTerminated()) {
      try { workers.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS); }
      catch (InterruptedException stop) { interrupted = true; }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  private synchronized void grow() {
    int size = workers.getCorePoolSize();
    if (size < workers.getMaximumPoolSize()) workers.setCorePoolSize(size + 1);
  }

  // Mixed albums have two CDN pools. Start the large covers first, one
  // short clip last in the wave, and reuse its connection for the next clip.
  static java.util.function.IntUnaryOperator pairsFirst(int count, int limit,
      java.util.function.IntPredicate still) {
    int[] order = new int[count];
    int covers = 0;
    for (int i=1; i<count && covers<limit-1; i++) {
      if (still.test(i)) order[covers++] = i;
    }
    int front = covers;
    int beforeClips = Math.min(limit - 1, count - covers);
    int tail = beforeClips + covers;
    for (int i=0, pair=0; i<count; i++) {
      if (pair < covers && order[pair] == i+1) {
        order[beforeClips + pair] = i;
        pair++;
        i++;
      } else if (front < beforeClips) {
        order[front++] = i;
      } else {
        order[tail++] = i;
      }
    }
    return i -> order[i];
  }

  interface Stage<T> { T run() throws IOException; }

  <T> T fetch(Stage<T> stage) throws IOException {
    if (transfers == null) return stage.run();
    try { transfers.acquire(); }
    catch (InterruptedException stop) {
      Thread.currentThread().interrupt();
      throw new CancellationException();
    }
    try { return stage.run(); }
    finally {
      transfers.release();
      if (workers.getCorePoolSize() < workers.getMaximumPoolSize()) grow();
    }
  }
}
