package com.hhst.dydownloader.downloader;

import android.media.MediaDataSource;
import android.media.MediaExtractor;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;

/** Optional early platform probe. A successful transfer is still mandatory. */
final class StreamedVideo implements AutoCloseable {
  private static final Semaphore slots = new Semaphore(1);
  private DownloadWindow window;
  private FutureTask<PlayableVideo.Dimensions> probe;

  boolean started() { return probe != null; }

  void open(File file, long size) {
    if (!slots.tryAcquire()) return;
    try {
      window = new DownloadWindow(file, size, 450);
    } catch (IOException failed) {
      slots.release();
      return;
    }
    probe = new FutureTask<>(() -> {
      try (var source = new MediaDataSource() {
        @Override public int readAt(long pos, byte[] data, int off, int n) throws IOException {
          return window.read(pos, data, off, n);
        }
        @Override public long getSize() { return size; }
        @Override public void close() throws IOException { window.close(); }
      }) {
        MediaExtractor extractor = new MediaExtractor();
        try {
          extractor.setDataSource(source);
          return PlayableVideo.requireReadableVideo(extractor);
        } finally { extractor.release(); }
      } finally { slots.release(); }
    });
    try {
      new Thread(probe, "df-probe").start();
    } catch (RuntimeException | Error startFailure) {
      close();
      slots.release();
      throw startFailure;
    }
  }

  void advance(long length) {
    if (window != null) window.advance(length);
  }

  PlayableVideo.Dimensions result() {
    if (window == null) return null;
    try {
      return probe.get(50, java.util.concurrent.TimeUnit.MILLISECONDS);
    } catch (InterruptedException stop) {
      Thread.currentThread().interrupt();
      throw new java.util.concurrent.CancellationException();
    } catch (java.util.concurrent.ExecutionException failed) {
      if (failed.getCause() instanceof Error fatal) throw fatal;
      return null;
    } catch (java.util.concurrent.TimeoutException late) {
      return null;
    }
  }

  @Override public void close() {
    if (window != null) {
      try { window.close(); }
      catch (IOException ignored) {}
    }
  }
}
