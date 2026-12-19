package com.hhst.dydownloader.downloader;

import android.content.res.AssetFileDescriptor;
import android.graphics.ImageDecoder;
import android.os.ParcelFileDescriptor;
import com.hhst.dydownloader.util.LocalImage;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;

final class StreamedJpeg implements AutoCloseable {
  private static final Semaphore slots = new Semaphore(2);
  private static final int MIRROR_BUDGET_MS = 36;
  private ParcelFileDescriptor sink;
  private FutureTask<LocalImage.Details> job;

  boolean started() { return job != null; }

  void start() {
    if (!slots.tryAcquire()) return;
    ParcelFileDescriptor[] pipe = null;
    boolean launched = false;
    try {
      pipe = ParcelFileDescriptor.createSocketPair();
      sink = pipe[1];
      // An optional sample never gets to stall a slow or unavailable vendor decoder.
      android.system.Os.setsockoptTimeval(sink.getFileDescriptor(),
          android.system.OsConstants.SOL_SOCKET, android.system.OsConstants.SO_SNDTIMEO,
          android.system.StructTimeval.fromMillis(MIRROR_BUDGET_MS));
      ParcelFileDescriptor read = pipe[0];
      job = new FutureTask<>(() -> {
        try (var fd = new AssetFileDescriptor(read, 0, AssetFileDescriptor.UNKNOWN_LENGTH)) {
          return LocalImage.inspect(ImageDecoder.createSource(() -> fd));
        } finally { slots.release(); }
      });
      new Thread(job, "df-check").start();
      launched = true;
    } catch (IOException | android.system.ErrnoException unavailable) {
      // The complete file still follows the normal strict validation path.
    } finally {
      if (!launched) {
        job = null;
        close();
        if (pipe != null) try { pipe[0].close(); } catch (IOException ignored) {}
        slots.release();
      }
    }
  }

  OutputStream mirror(OutputStream disk) {
    return new java.io.FilterOutputStream(disk) {
      // SO_SNDTIMEO bounds only a single write. A slow reader can otherwise
      // delay every block. Charge the mirror only, never network or disk time.
      private long remaining = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(MIRROR_BUDGET_MS);

      @Override public void write(byte[] bytes, int offset, int count) throws IOException {
        out.write(bytes, offset, count);
        if (sink == null) return;
        if (remaining <= 0) {
          StreamedJpeg.this.close();
          return;
        }
        long before = System.nanoTime();
        try {
          if (android.system.Os.write(sink.getFileDescriptor(), bytes, offset, count) != count) {
            StreamedJpeg.this.close();
          }
        } catch (android.system.ErrnoException | java.io.InterruptedIOException unavailable) {
          StreamedJpeg.this.close();
        } finally {
          remaining -= System.nanoTime() - before;
        }
      }
    };
  }

  LocalImage.Details result() {
    if (sink == null) return null;
    close();
    try { return job.get(40, java.util.concurrent.TimeUnit.MILLISECONDS); }
    catch (InterruptedException stopped) {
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
    if (sink != null) {
      try { sink.close(); }
      catch (IOException ignored) {}
      sink = null;
    }
  }
}
