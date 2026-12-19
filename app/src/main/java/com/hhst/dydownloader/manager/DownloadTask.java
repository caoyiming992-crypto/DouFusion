package com.hhst.dydownloader.manager;

import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.model.ResourceItem;
import java.util.UUID;

public class DownloadTask {
  private final String taskId;
  private ResourceItem resourceItem;
  private final long createdAt;
  private long enqueuedAt;
  private long clickedAtMs = -1;
  private long noticeAtMs;
  private int noticeBucket;
  private String completedKind;
  record Admission(long prepared, long scheduled, long persisted) {}
  Admission admission;
  private long hostPrepareMs = -1;
  private long hostResolveMs = -1;
  private long hostIpcMs = -1;
  private volatile Status status;
  private volatile int progress;
  private volatile String error;
  private int retries;
  private com.hhst.dydownloader.fusion.BridgeRequest hookRequest;
  // The persisted task can resolve again after process death; never retain this in history.
  AwemeProfile parsedProfile;
  long parsedAt;

  AwemeProfile takeParsedProfile(long now) {
    AwemeProfile profile = parsedProfile;
    parsedProfile = null;
    return now - parsedAt < 60_000L ? profile : null;
  }
  private volatile java.util.function.BooleanSupplier jobStopped = () -> false;

  public boolean jobStopped() { return jobStopped.getAsBoolean(); }
  void setJobStopped(java.util.function.BooleanSupplier stopped) { jobStopped = stopped; }
  public int getRetries() { return retries; }
  public void setRetries(int value) { retries = value; }
  public com.hhst.dydownloader.fusion.BridgeRequest getHookRequest() { return hookRequest; }
  public void setHookRequest(com.hhst.dydownloader.fusion.BridgeRequest value) { hookRequest = value; }

  public String mediaKind() { return hookRequest == null ? completedKind : hookRequest.mediaKind(); }

  // Call only once Room owns the result. Failed tasks still need all their signed mirrors.
  void releaseTransferData() {
    if (hookRequest != null) {
      completedKind = hookRequest.mediaKind();
      hookRequest = null;
      var item = resourceItem;
      resourceItem = new ResourceItem(item.platform(), item.id(), item.parentId(), item.imageResId(),
          item.text(), item.authorNickname(), item.type(), item.createTime(), item.childrenNum(),
          item.isLeaf(), com.hhst.dydownloader.util.StorageReferenceUtils.isRemoteReference(item.thumbnailUrl())
              ? "" : item.thumbnailUrl(), item.children(), item.sourceKey(), java.util.List.of(),
          item.imagePost(), item.downloadPath(), item.storageDir(), item.authorSecUserId());
    }
    jobStopped = () -> false;
  }

  public static final long PROGRESS_INTERVAL_MS = 500;

  public synchronized boolean progressNoticeDue(long nowMs) {
    int sample = progress;
    if (sample != 0 && (sample / 10 <= noticeBucket || nowMs - noticeAtMs < PROGRESS_INTERVAL_MS)) {
      return false;
    }
    noticeBucket = sample / 10;
    noticeAtMs = nowMs;
    return true;
  }

  public synchronized boolean delayedProgressNoticeDue(long nowMs) {
    if (nowMs - noticeAtMs < PROGRESS_INTERVAL_MS) return false;
    noticeBucket = progress / 10;
    noticeAtMs = nowMs;
    return true;
  }

  public DownloadTask(ResourceItem resourceItem) {
    this(resolveTaskId(resourceItem), resourceItem, System.currentTimeMillis());
  }

  public DownloadTask(ResourceItem resourceItem, long createdAt) {
    this(resolveTaskId(resourceItem), resourceItem, createdAt);
  }

  public DownloadTask(String taskId, ResourceItem resourceItem, long createdAt) {
    this.taskId = taskId;
    this.resourceItem = resourceItem;
    this.createdAt = createdAt;
    this.enqueuedAt = createdAt;
    this.status = Status.QUEUED;
    this.progress = 0;
  }

  private static String resolveTaskId(ResourceItem resourceItem) {
    String resourceKey = resourceItem != null ? resourceItem.key() : "";
    return resourceKey.isBlank()
        ? UUID.randomUUID().toString()
        : resourceKey;
  }

  public DownloadTask copy() {
    DownloadTask copy = new DownloadTask(taskId, resourceItem, createdAt);
    copy.status = status;
    copy.progress = progress;
    copy.error = error;
    copy.retries = retries;
    copy.hookRequest = hookRequest;
    copy.completedKind = completedKind;
    copy.enqueuedAt = enqueuedAt;
    return copy;
  }

  public ResourceItem getResourceItem() {
    return resourceItem;
  }

  public Status getStatus() {
    return status;
  }

  public void setStatus(Status status) {
    this.status = status;
  }

  public int getProgress() {
    return progress;
  }

  public void setProgress(int progress) {
    this.progress = progress;
  }

  public String getError() {
    return error;
  }

  public void setError(String error) {
    this.error = error;
  }

  public String getKey() {
    return taskId;
  }

  public String getResourceKey() {
    // Persisted legacy IDs can differ. Reuse canonical IDs without allocating in queue scans.
    if (resourceItem == null) return "";
    String source = resourceItem.sourceKey();
    String platform = resourceItem.platform().name();
    int n = platform.length();
    if (!source.isBlank() && taskId != null && taskId.length() == n + 1 + source.length()
        && taskId.charAt(n) == ':' && taskId.startsWith(platform) && taskId.endsWith(source)) {
      return taskId;
    }
    return resourceItem.key();
  }

  public long getCreatedAt() {
    return createdAt;
  }

  long getEnqueuedAt() { return enqueuedAt; }
  void markEnqueued() { admission = null; enqueuedAt = System.currentTimeMillis(); clickedAtMs = hostPrepareMs = hostResolveMs = hostIpcMs = -1; }
  long getHostPrepareMs() { return hostPrepareMs; }
  long getHostResolveMs() { return hostResolveMs; }
  long getHostIpcMs() { return hostIpcMs; }
  long getClickedAtMs() { return clickedAtMs; }
  void setHostTiming(long clickedAt, long prepare, long resolve, long ipc) {
    clickedAtMs = clickedAt;
    hostPrepareMs = prepare;
    hostResolveMs = resolve;
    hostIpcMs = ipc;
  }

  public enum Status {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED
  }
}
