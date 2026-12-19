package com.hhst.dydownloader.manager;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;

/** Immutable staging files survive until both publications and packing have joined. */
final class SingleLive<T> {
  interface Writer<T> { String write(T still, File clip) throws IOException; }

  volatile T still;
  volatile File clip;
  private FutureTask<String> packing;

  void schedule(Executor executor, Writer<T> writer) {
    T image = still;
    File video = clip;
    if (image == null || video == null) return;
    FutureTask<String> work;
    synchronized (this) {
      if (packing != null) return;
      work = packing = new FutureTask<>(() -> writer.write(image, video));
    }
    executor.execute(work);
  }

  // Called by the coordinator only after joining both original writers.
  String await() throws IOException {
    if (packing == null) return null;
    try { return packing.get(); }
    catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new CancellationException();
    } catch (ExecutionException e) {
      if (e.getCause() instanceof IOException io) throw io;
      if (e.getCause() instanceof RuntimeException failure) throw failure;
      if (e.getCause() instanceof Error error) throw error;
      throw new IOException("Motion photo packing failed", e.getCause());
    }
  }
}
