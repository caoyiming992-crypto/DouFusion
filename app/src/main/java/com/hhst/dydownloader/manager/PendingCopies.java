package com.hhst.dydownloader.manager;

import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Owns unpublished rows while the immutable staging files are being checked.
 * Only the checking thread can take a row and make it visible. */
final class PendingCopies<K, T extends Closeable> implements AutoCloseable {
  private boolean closed;
  private final HashMap<K, CompletableFuture<T>> writes = new HashMap<>();
  // The first file's reserve and copy are strictly sequential. Grow only for another row.
  private int reservations;
  private final ThreadPoolExecutor writers = new ThreadPoolExecutor(
      1, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> new Thread(r, "df-copy"));

  synchronized void start(K key, Callable<T> write) {
    if (closed) throw new CancellationException();
    writes.computeIfAbsent(key, ignored -> {
      if (++reservations == 2) writers.setCorePoolSize(2);
      return CompletableFuture.supplyAsync(() -> {
        try { return write.call(); }
        catch (Exception error) { throw new CompletionException(error); }
      }, writers);
    });
  }

  interface Writer<T> { void write(T row) throws IOException; }

  // A slow body must not occupy a writer or block an unrelated, completed file.
  synchronized void fill(K key, Writer<T> writer) {
    if (closed) throw new CancellationException();
    writes.computeIfPresent(key, (ignored, opened) -> opened.thenApplyAsync(row -> {
      try {
        writer.write(row);
        return row;
      } catch (IOException | RuntimeException e) {
        try { row.close(); }
        catch (IOException | RuntimeException cleanup) { e.addSuppressed(cleanup); }
        throw new CompletionException(e);
      }
    }, writers));
  }

  void discard(K key, IOException primary) {
    try (T unused = take(key)) {
      // Drop the failed candidate before starting its next mirror.
    } catch (IOException | RuntimeException cleanup) {
      if (cleanup != primary) primary.addSuppressed(cleanup);
    }
  }

  T take(K key) throws IOException {
    CompletableFuture<T> future;
    synchronized (this) { future = writes.remove(key); }
    if (future == null) return null;
    try {
      // A cancelled future could lose ownership of an already inserted MediaStore row.
      T copy = future.join();
      if (Thread.currentThread().isInterrupted()) {
        copy.close();
        throw new CancellationException();
      }
      return copy;
    } catch (CompletionException failure) {
      if (failure.getCause() instanceof IOException io) throw io;
      if (failure.getCause() instanceof RuntimeException e) throw e;
      if (failure.getCause() instanceof Error e) throw e;
      throw new IOException("Unable to prepare media", failure.getCause());
    }
  }

  @Override public void close() {
    java.util.List<CompletableFuture<T>> leftovers;
    synchronized (this) {
      if (closed) return;
      closed = true;
      leftovers = java.util.List.copyOf(writes.values());
      writes.clear();
    }
    // A not-yet-opened draft may still have a dependent write to enqueue.
    try {
      for (var next : leftovers) {
        try { next.join().close(); }
        catch (IOException | RuntimeException ignored) {
          // Unclaimed mirror or failed write. The publication journal also tracks this row.
        }
      }
    } finally { writers.shutdown(); }
  }
}
