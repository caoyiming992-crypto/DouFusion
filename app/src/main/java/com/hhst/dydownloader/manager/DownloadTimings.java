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
  private final DownloadTask.Admission entry;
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
  final LongAdder createNanos = new LongAdder();
  final LongAdder writeNanos = new LongAdder();
  final LongAdder releaseNanos = new LongAdder();
  final LongAccumulator longestRelease = new LongAccumulator(Math::max, 0);
  private final LongAccumulator longestHeaders = new LongAccumulator(Math::max, 0);
  final LongAdder retainNanos = new LongAdder();
  final LongAdder insertNanos = new LongAdder();
  final LongAdder logLockNanos = new LongAdder();
  final LongAdder logWriteNanos = new LongAdder();
  final LongAdder openNanos = new LongAdder();
  final LongAdder pendingWait = new LongAdder();
  final LongAdder parallelProbeNanos = new LongAdder();
  final LongAdder motionNanos = new LongAdder();
  private final LongAccumulator slowestDns = new LongAccumulator(Math::max, 0);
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
    entry = task.admission;
    task.admission = null;
    hostResolveMs = task.getHostResolveMs();
    hostIpcMs = task.getHostIpcMs();
    // A retried or restored task may have been created long before this attempt.
    hostPrepareMs = task.getHostPrepareMs();
    queueMs = hostPrepareMs >= 0 && task.getClickedAtMs() > 0
        ? Math.max(0, start - task.getClickedAtMs() - hostPrepareMs)
        : Math.max(0, System.currentTimeMillis() - task.getEnqueuedAt());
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
        long elapsed = System.nanoTime() - dns;
        dnsNanos.add(elapsed);
        slowestDns.accumulate(elapsed);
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
        if (sent != 0) {
          long elapsed = System.nanoTime() - sent;
          headersNanos.add(elapsed);
          longestHeaders.accumulate(elapsed);
        }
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
    if (entry != null && hostPrepareMs >= 0 && task.getClickedAtMs() > 0) {
      sample.append("\n接入准备 ").append(entry.prepared() - task.getClickedAtMs() - hostPrepareMs)
          .append(" ms · 申请调度 ").append(entry.scheduled() - entry.prepared())
          .append(" ms · 队列落库 ").append(entry.persisted() - entry.scheduled())
          .append(" ms · 落库至执行 ").append(start - entry.persisted()).append(" ms");
    }
    if (request != Long.MAX_VALUE) {
      sample.append("\n请求前 ").append(request).append(" ms");
      if (hostPrepareMs >= 0 && task.getClickedAtMs() > 0) {
        sample.append(" · 点击至首次请求 ").append(start - task.getClickedAtMs() + request).append(" ms");
      }
      if (response != Long.MAX_VALUE) {
        sample.append(" · 首个响应 ").append(response - request).append(" ms");
      }
      sample.append("\n请求起止 ").append(Math.max(0, last - request)).append(" ms")
          .append(" · 末次传输后 ").append(Math.max(0, total - last)).append(" ms");
    }
    sample.append("\n后台启动到进入队列 ").append(serviceMs).append(" ms")
        .append(" · 应用解析 ").append(resolveMs).append(" ms")
        .append("\nHTTP ").append(requests.sum()).append(" 次 · 新建连接 ").append(connections.sum())
        .append(" 次 · DNS 累计 ").append(ms(dnsNanos))
        .append(" ms · 单次最慢 ").append(TimeUnit.NANOSECONDS.toMillis(slowestDns.get())).append(" ms · TCP ").append(ms(tcpNanos))
        .append(" ms · TLS ").append(ms(tlsNanos)).append(" ms")
        .append("\n响应头 ").append(ms(headersNanos)).append(" ms · 读取响应体 ")
        .append(ms(bodyNanos)).append(" ms / ").append(bodyBytes.sum()).append(" 字节")
        .append("\n媒体校验 ").append(ms(validateNanos)).append(" ms · 写入发布 ")
        .append(TimeUnit.NANOSECONDS.toMillis(createNanos.sum() + writeNanos.sum()
            + releaseNanos.sum() + retainNanos.sum())).append(" ms · 实况封装 ").append(ms(motionNanos)).append(" ms")
        .append("\n文件累计 · 创建及登记 ").append(ms(createNanos))
        .append(" ms · 写入含封装 ").append(ms(writeNanos))
        .append(" ms · 系统发布 ").append(ms(releaseNanos))
        .append(" ms · 保留副本 ").append(ms(retainNanos)).append(" ms")
        .append("\n其中 · 相册创建 ").append(ms(insertNanos))
        .append(" ms · 日志等锁 ").append(logLockNanos.sum() / 1000)
        .append(" µs · 日志追加 ").append(logWriteNanos.sum() / 1000)
        .append(" µs · 打开输出 ").append(ms(openNanos)).append(" ms")
        .append("\n并行校验（含等数据） ").append(ms(parallelProbeNanos))
        .append(" ms · 等待副本写入 ").append(ms(pendingWait)).append(" ms")
        .append("\n单次最长 · 发出至响应头 ").append(TimeUnit.NANOSECONDS.toMillis(longestHeaders.get()))
        .append(" ms · 相册发布 ").append(TimeUnit.NANOSECONDS.toMillis(longestRelease.get())).append(" ms")
        .append("\n数据库 ").append(databaseMs).append(" ms · 首尾通知等待 ")
        .append(initialNoticeMs + finalNoticeMs).append(" ms");
    BridgeSettings.prefs(context).edit()
        .putString("last_download_timing", sample.toString())
        .putString("last_download_error", task.getError()).apply();
  }
}
