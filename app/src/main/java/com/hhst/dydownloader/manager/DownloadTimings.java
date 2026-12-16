package com.hhst.dydownloader.manager;

import android.content.Context;
import android.os.SystemClock;
import com.hhst.dydownloader.downloader.HttpDownloader;
import com.hhst.dydownloader.fusion.BridgeSettings;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.Handshake;
import okhttp3.Protocol;
import okhttp3.Response;

/** Stores one local timing sample and never stores a media URL or account identifier. */
final class DownloadTimings {
  private final long start = SystemClock.elapsedRealtime();
  private final long queueMs;
  private final long hostPrepareMs;
  private final long hostResolveMs;
  private final long hostIpcMs;
  private final long serviceMs;
  long resolveMs;
  long initialNoticeMs;
  long databaseMs;
  long committedAtMs;
  long finalNoticeMs;
  final LongAdder validateNanos = new LongAdder();
  final LongAdder publishNanos = new LongAdder();
  final LongAdder motionNanos = new LongAdder();
  private final LongAdder dnsNanos = new LongAdder();
  private final LongAdder tcpNanos = new LongAdder();
  private final LongAdder tlsNanos = new LongAdder();
  private final LongAdder headersNanos = new LongAdder();
  private final LongAdder bodyNanos = new LongAdder();
  private final LongAdder bodyBytes = new LongAdder();
  private final LongAdder connections = new LongAdder();
  private final LongAdder requests = new LongAdder();

  private final LongAccumulator firstRequest = new LongAccumulator(Math::min, Long.MAX_VALUE);
  private final LongAccumulator firstResponse = new LongAccumulator(Math::min, Long.MAX_VALUE);
  private final LongAccumulator lastTransfer = new LongAccumulator(Math::max, 0);

  DownloadTimings(DownloadTask task, long serviceMs) {
    this.serviceMs = serviceMs;
    hostResolveMs = task.getHostResolveMs();
    hostIpcMs = task.getHostIpcMs();
    // A retried or restored task may have been created long before this attempt.
    hostPrepareMs = task.getHostPrepareMs();
    queueMs = Math.max(0, System.currentTimeMillis() - task.getEnqueuedAt());
  }

  void observe(HttpDownloader.Stage stage) {
    long now = SystemClock.elapsedRealtime() - start;
    switch (stage) {
      case REQUEST_STARTED -> firstRequest.accumulate(now);
      case RESPONSE_HEADERS -> firstResponse.accumulate(now);
      case REQUEST_FINISHED -> lastTransfer.accumulate(now);
    }
  }

  EventListener listener(Call ignored) {
    return new EventListener() {
      long dns;
      long connect;
      long tls;
      long sent;
      long responseBody;

      @Override public void dnsStart(Call call, String domain) { dns = System.nanoTime(); }
      @Override public void dnsEnd(Call call, String domain, java.util.List<java.net.InetAddress> addresses) {
        dnsNanos.add(System.nanoTime() - dns);
      }
      @Override public void connectStart(Call call, java.net.InetSocketAddress address, java.net.Proxy proxy) {
        connect = System.nanoTime();
        tls = 0;
        connections.increment();
      }
      @Override public void secureConnectStart(Call call) {
        tls = System.nanoTime();
        tcpNanos.add(tls - connect);
      }
      @Override public void secureConnectEnd(Call call, Handshake handshake) {
        tlsNanos.add(System.nanoTime() - tls);
      }
      @Override public void connectEnd(Call call, java.net.InetSocketAddress address,
          java.net.Proxy proxy, Protocol protocol) {
        if (tls == 0) tcpNanos.add(System.nanoTime() - connect);
      }
      @Override public void requestHeadersEnd(Call call, okhttp3.Request request) {
        sent = System.nanoTime();
        requests.increment();
      }
      @Override public void responseHeadersEnd(Call call, Response response) {
        if (sent != 0) headersNanos.add(System.nanoTime() - sent);
      }
      @Override public void responseBodyStart(Call call) { responseBody = System.nanoTime(); }
      @Override public void responseBodyEnd(Call call, long bytes) {
        bodyNanos.add(System.nanoTime() - responseBody);
        bodyBytes.add(bytes);
      }
    };
  }

  private static long ms(LongAdder nanos) { return TimeUnit.NANOSECONDS.toMillis(nanos.sum()); }

  void save(Context context, DownloadTask task) {
    long total = SystemClock.elapsedRealtime() - start;
    long request = firstRequest.get();
    long response = firstResponse.get();
    long last = lastTransfer.get();
    var sample = new StringBuilder(task.getStatus() == DownloadTask.Status.COMPLETED ? "已完成" : "失败");
    if (hostPrepareMs >= 0 && committedAtMs > 0) {
      long clickedAt = task.getClickedAtMs();
      sample.append(" · 点击保存到完成 ").append(start + total - clickedAt)
          .append(" ms · 点击到入库 ").append(committedAtMs - clickedAt).append(" ms");
    }
    if (hostPrepareMs >= 0) {
      sample.append(" · 抖音准备 ").append(hostPrepareMs).append(" ms");
      if (hostResolveMs >= 0) sample.append(" · 宿主媒体解析 ").append(hostResolveMs).append(" ms");
      if (hostIpcMs >= 0) sample.append(" · 接入查询及提交 ").append(hostIpcMs).append(" ms");
    }
    sample.append(" · 排队 ").append(queueMs).append(" ms")
        .append(" · 执行 ").append(total).append(" ms");
    if (request != Long.MAX_VALUE) {
      sample.append("\n请求前 ").append(request).append(" ms");
      if (response != Long.MAX_VALUE) {
        sample.append(" · 首个响应 ").append(response - request).append(" ms");
      }
      sample.append("\n请求起止 ").append(Math.max(0, last - request)).append(" ms")
          .append(" · 末次传输后 ").append(Math.max(0, total - last)).append(" ms");
    }
    sample.append("\n后台启动到进入队列 ").append(serviceMs).append(" ms")
        .append(" · 应用解析 ").append(resolveMs).append(" ms")
        .append("\nHTTP ").append(requests.sum()).append(" 次 · 新建连接 ").append(connections.sum())
        .append(" 次 · DNS ").append(ms(dnsNanos)).append(" ms · TCP ").append(ms(tcpNanos))
        .append(" ms · TLS ").append(ms(tlsNanos)).append(" ms")
        .append("\n响应头 ").append(ms(headersNanos)).append(" ms · 读取响应体 ")
        .append(ms(bodyNanos)).append(" ms / ").append(bodyBytes.sum()).append(" 字节")
        .append("\n媒体校验 ").append(ms(validateNanos)).append(" ms · 写入发布 ")
        .append(ms(publishNanos)).append(" ms · 实况封装 ").append(ms(motionNanos)).append(" ms")
        .append("\n数据库 ").append(databaseMs).append(" ms · 首尾通知等待 ")
        .append(initialNoticeMs + finalNoticeMs).append(" ms");
    BridgeSettings.prefs(context).edit()
        .putString("last_download_timing", sample.toString())
        .putString("last_download_error", task.getError()).apply();
  }
}
