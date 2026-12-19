package com.hhst.dydownloader.manager;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.Network;
import android.os.CancellationSignal;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import okhttp3.Dns;

/** Use the app's default network and Android resolver, including VPN and private DNS policy. */
final class MediaDns implements Dns {
  private final ConnectivityManager connectivity;
  private record Key(Network network, String host) {}
  private final ConcurrentHashMap<Key, FutureTask<List<InetAddress>>> pending = new ConcurrentHashMap<>();

  // One active queue task owns this resolver, with one shared wait per host.
  private final java.util.HashSet<BlockingQueue<List<InetAddress>>> waiting = new java.util.HashSet<>();
  private boolean cancelled;

  synchronized void beginTask() { cancelled = false; }

  synchronized void cancelPending() {
    cancelled = true;
    for (var replies : waiting) {
      // Wake both possible family waits without interrupting the serial worker.
      replies.offer(List.of());
      replies.offer(List.of());
    }
  }

  MediaDns(Context context) {
    connectivity = context.getSystemService(ConnectivityManager.class);
  }

  @Override public List<InetAddress> lookup(String host) throws UnknownHostException {
    var key = new Key(connectivity.getActiveNetwork(), host);
    var query = new FutureTask<>(() -> resolve(key));
    var shared = pending.putIfAbsent(key, query);
    try {
      if (shared == null) query.run();
      return (shared == null ? query : shared).get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw failure(e);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof UnknownHostException unknown) throw unknown;
      throw failure(e.getCause());
    } finally {
      if (shared == null) pending.remove(key, query);
    }
  }

  private List<InetAddress> resolve(Key key) throws UnknownHostException {
    var link = key.network == null ? null : connectivity.getLinkProperties(key.network);
    // Leave single-stack and DNS64 address synthesis to getaddrinfo.
    boolean ipv4 = false, ipv6 = false;
    if (link != null) for (var route : link.getRoutes()) {
      if (!route.isDefaultRoute()) continue;
      if (route.getDestination().getAddress() instanceof java.net.Inet4Address) ipv4 = true;
      else ipv6 = true;
    }
    if (!ipv4 || !ipv6) {
      var safe = publicOnly(Dns.SYSTEM.lookup(key.host));
      if (safe.isEmpty()) throw new UnknownHostException("No public media address");
      return safe;
    }

    var replies = new LinkedBlockingQueue<List<InetAddress>>();
    var callback = new DnsResolver.Callback<List<InetAddress>>() {
      @Override public void onAnswer(List<InetAddress> addresses, int rcode) {
        replies.add(rcode == 0 ? publicOnly(addresses) : List.of());
      }
      @Override public void onError(DnsResolver.DnsException error) { replies.add(List.of()); }
    };
    var v4 = new CancellationSignal();
    var v6 = new CancellationSignal();
    synchronized (this) {
      if (cancelled) throw new UnknownHostException("Download cancelled");
      waiting.add(replies);
    }
    try {
      var resolver = DnsResolver.getInstance();
      resolver.query(key.network, key.host, DnsResolver.TYPE_A, DnsResolver.FLAG_EMPTY, Runnable::run, v4, callback);
      resolver.query(key.network, key.host, DnsResolver.TYPE_AAAA, DnsResolver.FLAG_EMPTY, Runnable::run, v6, callback);
      var addresses = collect(replies);
      synchronized (this) {
        if (cancelled) throw new UnknownHostException("Download cancelled");
      }
      return addresses;
    } finally {
      synchronized (this) { waiting.remove(replies); }
      v4.cancel();
      v6.cancel();
    }
  }

  static List<InetAddress> collect(BlockingQueue<List<InetAddress>> replies) throws UnknownHostException {
    try {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
      var first = replies.poll(15, TimeUnit.SECONDS);
      if (first != null) {
        // Preserve both families when healthy. A slow sibling must not hold up a usable answer.
        long remaining = first.isEmpty() ? deadline - System.nanoTime() : TimeUnit.MILLISECONDS.toNanos(50);
        var second = replies.poll(remaining, TimeUnit.NANOSECONDS);
        if (second != null && !second.isEmpty()) {
          var both = new ArrayList<>(first);
          both.addAll(second);
          return both;
        }
        if (!first.isEmpty()) return first;
      }
      throw new UnknownHostException("No public media address");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw failure(e);
    }
  }

  private static UnknownHostException failure(Throwable cause) {
    return (UnknownHostException) new UnknownHostException("Media DNS failed").initCause(cause);
  }

  static List<InetAddress> publicOnly(List<InetAddress> addresses) {
    var safe = new ArrayList<InetAddress>();
    for (var ip : addresses) {
      byte[] bytes = ip.getAddress();
      boolean uniqueLocal = bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
      boolean sharedCarrier = bytes.length == 4 && bytes[0] == 100 && (bytes[1] & 0xc0) == 0x40;
      if (!(ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
          || ip.isSiteLocalAddress() || ip.isMulticastAddress() || uniqueLocal || sharedCarrier)) safe.add(ip);
    }
    return safe;
  }
}
