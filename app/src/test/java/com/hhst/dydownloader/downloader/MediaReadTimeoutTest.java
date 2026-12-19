package com.hhst.dydownloader.downloader;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.junit.Test;

public class MediaReadTimeoutTest {
  private static final int SIZE = 300000;
  private static final byte[] HEADER = ("HTTP/1.1 200 OK\r\nContent-Length: " + SIZE
      + "\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.US_ASCII);

  private static OkHttpClient client(int millis) {
    return new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .readTimeout(millis, MILLISECONDS)
        .addNetworkInterceptor(chain -> MediaReadTimeout.observe(chain, chain.proceed(chain.request())))
        .build();
  }

  private static Request request(ServerSocket server) {
    return new Request.Builder().url("http://127.0.0.1:" + server.getLocalPort() + "/file")
        .tag(MediaReadTimeout.class, new MediaReadTimeout()).build();
  }

  private static void sendHeaders(Socket socket) throws IOException {
    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
    for (String line; (line = reader.readLine()) != null; ) {
      if (line.isEmpty()) {
        socket.getOutputStream().write(HEADER);
        socket.getOutputStream().flush();
        return;
      }
    }
    throw new IOException("No request");
  }

  private static ServerSocket listener() throws IOException {
    var s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
    s.setSoTimeout(5000);
    return s;
  }

  @Test(timeout = 15000) public void fixedBodiesReuseTheSocketWithTimeoutRestored() throws Exception {
    var client = client(4000);
    try (var server = listener()) {
      var service = new FutureTask<>(() -> {
        try (var peer = server.accept()) {
          peer.setSoTimeout(5000);
          for (int n = 0; n < 2; n++) {
            sendHeaders(peer);
            peer.getOutputStream().write(new byte[SIZE]);
          }
        }
        return true;
      });
      new Thread(service).start();
      for (int n = 0; n < 2; n++) {
        var call = client.newCall(request(server));
        try (var reply = call.execute()) {
          var timeout = reply.body().source().timeout();
          assertEquals(SECONDS.toNanos(4), timeout.timeoutNanos());
          try (var input = MediaReadTimeout.input(call, reply)) {
            assertEquals(0, timeout.timeoutNanos());
            assertArrayEquals(new byte[SIZE], input.readAllBytes());
          }
        }
      }
      assertTrue(service.get(6, SECONDS));
    } finally { client.connectionPool().evictAll(); }
  }

  @Test(timeout = 10000) public void stallsStillTimeOutAndTheWatchCannotCancelLaterCalls() throws Exception {
    var client = client(500);
    var done = new CountDownLatch(1);
    try (var server = listener()) {
      var service = new FutureTask<>(() -> {
        try (var peer = server.accept()) {
          peer.setSoTimeout(3000);
          sendHeaders(peer);
          return done.await(5, SECONDS);
        }
      });
      new Thread(service).start();
      var call = client.newCall(request(server));
      try (var reply = call.execute(); var input = MediaReadTimeout.input(call, reply)) {
        assertEquals(0, reply.body().source().timeout().timeoutNanos());
        assertThrows(SocketTimeoutException.class, () -> input.read(new byte[4096]));
      } finally { done.countDown(); }
      assertTrue(service.get(6, SECONDS));
    } finally { done.countDown(); client.connectionPool().evictAll(); }
  }

  @Test(timeout = 10000) public void idleGuardCanRearmThenCancelABlockedReadOnce() throws Exception {
    var expired = new CountDownLatch(1);
    var watch = new MediaReadTimeout.Watch(MILLISECONDS.toNanos(120), expired::countDown,
        System::nanoTime);
    try (watch) {
      watch.timeout(40, MILLISECONDS);
      watch.enter();
      assertFalse(expired.await(200, MILLISECONDS));
      watch.beginRead();
      assertTrue(expired.await(3, SECONDS));
      watch.endRead();
    }
  }
}
