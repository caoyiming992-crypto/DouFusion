package com.hhst.dydownloader.downloader;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.util.concurrent.TimeUnit;

/** Read-only view of a growing staging file; never report unwritten bytes as EOF. */
final class DownloadWindow implements Closeable {
  final long length;
  private final RandomAccessFile reader;
  private final long deadline;
  private long available;
  private long nextReadEnd = Long.MAX_VALUE;
  private boolean closed;

  DownloadWindow(File file, long length, int waitMillis) throws IOException {
    this.length = length;
    reader = new RandomAccessFile(file, "r");
    deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
  }

  synchronized void advance(long bytes) {
    available = bytes;
    if (available >= nextReadEnd) {
      nextReadEnd = Long.MAX_VALUE;
      notifyAll();
    }
  }

  synchronized int read(long at, byte[] data, int offset, int size) throws IOException {
    if (size == 0) return 0;
    if (at >= length) return -1;
    if (at < 0 || size < 0) throw new IOException("Invalid video read");
    int n = (int) Math.min(size, length - at);
    while (at + n > available && !closed) {
      long left = deadline - System.nanoTime();
      if (left <= 0) throw new InterruptedIOException("Await complete file");
      // A decoder seeking the tail can sleep through all earlier chunks.
      nextReadEnd = Math.min(nextReadEnd, at + n);
      try {
        TimeUnit.NANOSECONDS.timedWait(this, left);
      } catch (InterruptedException stop) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException();
      }
    }
    if (closed) throw new InterruptedIOException();
    reader.seek(at);
    reader.readFully(data, offset, n);
    return n;
  }

  @Override public synchronized void close() throws IOException {
    closed = true;
    notifyAll();
    reader.close();
  }
}
