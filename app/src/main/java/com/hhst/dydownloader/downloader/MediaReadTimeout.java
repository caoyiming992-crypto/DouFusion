package com.hhst.dydownloader.downloader;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.Protocol;
import okhttp3.Response;
import okio.Timeout;

/** One sliding guard per fixed-size HTTP/1.1 body, in addition to the socket's SO_TIMEOUT.
 * Don't wake the Okio watchdog for every 8 KiB when only one reader is active. */
public final class MediaReadTimeout {
  private int socketTimeout;

  public static Response observe(Interceptor.Chain chain, Response response) {
    var tag = chain.request().tag(MediaReadTimeout.class);
    if (tag == null) return response;
    tag.socketTimeout = 0;
    var connection = chain.connection();
    if (connection != null && response.protocol() == Protocol.HTTP_1_1
        && response.isSuccessful() && response.body() != null
        && response.body().contentLength() >= (256 << 10)) {
      try { tag.socketTimeout = connection.socket().getSoTimeout(); }
      catch (SocketException unavailable) { /* Leave the standard timeout intact. */ }
    }
    return response;
  }

  static long duration(Protocol protocol, int millis, Timeout timeout) {
    if (protocol != Protocol.HTTP_1_1 || millis <= 0 || timeout.hasDeadline()
        || !(timeout instanceof okio.ForwardingTimeout forwarding)
        || !(forwarding.delegate() instanceof okio.AsyncTimeout)) return 0;
    long limit = TimeUnit.MILLISECONDS.toNanos(millis);
    return timeout.timeoutNanos() == limit ? limit : 0;
  }

  static final class ReadTimeout extends SocketTimeoutException {
    ReadTimeout(IOException cause) {
      super("Media read timed out");
      if (cause != null) initCause(cause);
    }
  }

  static InputStream input(Call call, Response response) {
    var body = response.body();
    InputStream input = body.byteStream();
    var tag = call.request().tag(MediaReadTimeout.class);
    if (tag == null || tag.socketTimeout == 0 || body.contentLength() < (256 << 10)) return input;
    var timeout = body.source().timeout();
    long limit = duration(response.protocol(), tag.socketTimeout, timeout);
    if (limit == 0) return input;
    var watch = new Watch(limit, call::cancel, System::nanoTime);
    watch.schedule(limit);
    timeout.clearTimeout();
    return new FilterInputStream(input) {
      @Override public int read(byte[] bytes, int offset, int length) throws IOException {
        watch.beginRead();
        int read;
        try { read = in.read(bytes, offset, length); }
        catch (IOException error) {
          if (watch.expired) throw new ReadTimeout(error);
          throw error;
        } finally { watch.endRead(); }
        if (watch.expired) throw new ReadTimeout(null);
        return read;
      }

      @Override public void close() throws IOException {
        watch.close();
        // At EOF OkHttp has detached this forwarding timeout from the pooled socket.
        timeout.timeout(limit, TimeUnit.NANOSECONDS);
        super.close();
      }
    };
  }

  static final class Watch extends okio.AsyncTimeout implements AutoCloseable {
    private final long limit;
    private final Runnable cancel;
    private final LongSupplier now;
    private final AtomicLong started = new AtomicLong(Long.MIN_VALUE);
    private boolean closed;
    private volatile boolean expired;

    Watch(long limit, Runnable cancel, LongSupplier now) {
      this.limit = limit;
      this.cancel = cancel;
      this.now = now;
    }

    void beginRead() { started.set(now.getAsLong()); }
    void endRead() { started.set(Long.MIN_VALUE); }

    private void schedule(long delay) {
      timeout(delay, TimeUnit.NANOSECONDS);
      enter();
    }

    long review() {
      if (closed || expired) return 0;
      long since = started.get();
      if (since == Long.MIN_VALUE) return limit;
      long remaining = limit - (now.getAsLong() - since);
      if (remaining > 0) return remaining;
      // The reader may already have completed this read and started the next
      // while the watchdog was waiting for CPU. Only claim the observed read.
      if (!started.compareAndSet(since, Long.MIN_VALUE)) return limit;
      expired = true;
      cancel.run();
      return 0;
    }

    @Override protected synchronized void timedOut() {
      if (closed) return;
      exit();
      long next = review();
      if (next > 0) schedule(next);
    }

    @Override public synchronized void close() {
      closed = true;
      exit();
    }
  }
}
