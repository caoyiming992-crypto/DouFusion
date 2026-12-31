package com.hhst.dydownloader.manager;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.DownloadTaskDao;
import com.hhst.dydownloader.db.DownloadTaskEntity;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.fusion.BridgeRequest;
import com.hhst.dydownloader.fusion.DownloadJob;
import com.hhst.dydownloader.fusion.DownloadService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import java.util.function.Predicate;

public final class DownloadQueue {

  // Only a visible Room-backed queue needs intermediate percentage invalidations.
  private static final java.util.concurrent.atomic.AtomicInteger visibleLibraries =
      new java.util.concurrent.atomic.AtomicInteger();

  public static void libraryVisibilityChanged(boolean visible) {
    visibleLibraries.addAndGet(visible ? 1 : -1);
  }

  public static synchronized int liveProgress(String key, int stored) {
    for (int i = TASKS.size() - 1; i >= 0; --i) {
      DownloadTask task = TASKS.get(i);
      if (task.getKey().equals(key)) return task.getProgress();
    }
    return stored;
  }

  private static final int PROGRESS_PERSIST_STEP = 20;
  private static final List<DownloadTask> TASKS = new ArrayList<>();
  private static final Map<String, DownloadTask.Status> LAST_PERSISTED_STATUS = new LinkedHashMap<>();
  private static final Map<String, Integer> LAST_PERSISTED_PROGRESS = new LinkedHashMap<>();
  private static final Set<Listener> LISTENERS = new HashSet<>();
  private static final ExecutorService DB_EXECUTOR = idleDbExecutor();

  private static ExecutorService idleDbExecutor() {
    var executor = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
          r -> {
            Thread t = new Thread(r, "dy-queue-db");
            t.setDaemon(true);
            return t;
          });
    executor.allowCoreThreadTimeOut(true);
    return executor;
  }
  private static volatile Executor listenerExecutor = Runnable::run;
  private static Handler progressHandler;
  private static Runnable progressPending;
  private static final Object INIT_LOCK = new Object();
  private static volatile boolean initialized;
  // A worker may wake before the insert finishes. Never hold the queue monitor during I/O.
  private static final Set<String> admitting = new HashSet<>();
  private record Deletion(Set<String> keys, boolean grouped, Set<String> parents) {
    boolean matches(String key) {
      return grouped ? matchesAnyResourceKey(key, keys) : matchesAnyExactResourceKey(key, keys);
    }
    boolean blocksAdmission(String key) {
      // Do not cancel siblings when one slide is deleted, but prevent republishing its parent.
      return matches(key) || parents.contains(key)
          || (!grouped && !key.contains("#") && matchesAnyResourceKey(key, keys));
    }
  }
  private static final Set<Deletion> deleting = new HashSet<>();

  private static boolean deleting(String key) {
    if (!deleting.isEmpty()) {
      for (var removal : deleting) if (removal.blocksAdmission(key)) return true;
    }
    return false;
  }

  static synchronized DownloadTask nextForWorker() {
    while (!admitting.isEmpty() && peekNextQueuedTask() == null) {
      awaitReservation();
    }
    return peekNextQueuedTask();
  }

  private static void awaitReservation() {
    try {
      DownloadQueue.class.wait();
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Download worker interrupted", stopped);
    }
  }
  private static Context app;
  private static DownloadTaskDao downloadTaskDao;

  private DownloadQueue() {}

  private static volatile boolean historyDeferred;

  public static void init(Context context) {
    initialize(context, true, false);
    if (historyDeferred) loadHistory();
  }

  private static synchronized void loadHistory() {
    if (!historyDeferred) return;
    var history = dbCall(() -> buildRestorePlan(downloadTaskDao.completedHistory()).tasks());
    if (!deleting.isEmpty() && !history.isEmpty()) {
      for (var removal : deleting) history.removeIf(task -> removal.matches(task.getResourceKey()));
    }
    mergeHistory(TASKS, history);
    historyDeferred = false;
    notifyListeners();
  }

  static void mergeHistory(List<DownloadTask> active, List<DownloadTask> history) {
    Set<String> seen = new HashSet<>();
    for (var task : active) seen.add(task.getResourceKey());
    for (var task : history) {
      if (task.getStatus() == DownloadTask.Status.COMPLETED && seen.add(task.getResourceKey())) {
        active.add(task);
      }
    }
    active.sort(java.util.Comparator.comparingLong(DownloadTask::getCreatedAt));
  }

  // The paged library and the bridge do not need a second in-memory copy of
  // completed history. Legacy listeners and destructive actions can still load it.
  public static void initActive(Context context) { initialize(context, true, true); }

  public static void initForJob(Context context) { initialize(context, false, true); }

  private static void initialize(Context context, boolean scheduleWaitingWork, boolean workerOnly) {
    if (initialized) return;
    synchronized (INIT_LOCK) {
      if (initialized) return;
      app = context.getApplicationContext();
      progressHandler = new Handler(Looper.getMainLooper());
      listenerExecutor = progressHandler::post;
      downloadTaskDao = AppDatabase.getDatabase(app).downloadTaskDao();
      var restore = DB_EXECUTOR.submit(() -> restorePersistedTasks(workerOnly));
      // Network client construction and queue restoration use independent resources.
      try {
        DownloadManager.init(app);
      } finally {
        if (!awaitRestore(restore)) {
          throw new IllegalStateException("Could not restore download queue");
        }
      }
      initialized = true;
      if (scheduleWaitingWork && peekNextQueuedTask() != null && !DownloadJob.schedule(app)) {
        DownloadService.startFromApp(app);
      }
    }
  }

  public static boolean addHook(Context context, BridgeRequest request,
      long clickedAtMs, long hostResolveMs, long hostIpcMs) {
    long received = android.os.SystemClock.elapsedRealtime();
    long prepareMs = clickedAtMs > 0 && clickedAtMs <= received ? received - clickedAtMs : -1;
    long accepted = System.currentTimeMillis();
    initActive(context);
    return admit(Platform.DOUYIN.name() + ":" + request.sourceKey(),
        () -> prepareHook(request, accepted, clickedAtMs, prepareMs, hostResolveMs, hostIpcMs));
  }

  public static final class ScheduleUnavailable extends IllegalStateException {
    private ScheduleUnavailable() { super("Could not schedule download"); }
  }

  private static DownloadTask prepareHook(BridgeRequest request, long accepted, long clickedAtMs,
      long prepareMs, long hostResolveMs, long hostIpcMs) {
    String key = request.sourceKey();
    var saved = dbCall(() -> AppDatabase.getDatabase(app).resourceDao()
        .getBySourceKey(Platform.DOUYIN, key));
    if (saved != null && (request.isVideo()
        ? com.hhst.dydownloader.downloader.PlayableVideo.canReadSaved(app, saved.downloadPath)
        : saved.origin != null && saved.origin.endsWith(":original") && saved.childrenNum >= request.assets().size()
            && (!request.mediaKind().matches("live|mixed") || "live".equals(saved.mediaKind)
                || "mixed".equals(saved.mediaKind))
            && albumIsReadable(saved, request))) {
      if (!request.publicId().isEmpty() && request.authorId().equals(saved.authorSecUserId)
          && !request.publicId().equals(saved.authorPublicId)) {
        dbCall(() -> AppDatabase.getDatabase(app).libraryDao()
            .updatePublicAccount(key, request.authorId(), request.publicId()));
      }
      return null;
    }

    CardType type = request.isVideo() ? CardType.VIDEO : CardType.ALBUM;
    var first = request.assets().get(0);
    String thumb = first.kind().equals("live") ? first.still()
        : first.kind().equals("image") ? first.url() : "";
    var item = new ResourceItem(Platform.DOUYIN, null, 0L, type.getIconResId(),
        request.description(), request.nickname(), type, request.publishedAt(),
        request.isVideo() ? 1 : request.assets().size(), false, thumb, null, key,
        request.assets().stream().map(BridgeRequest.Asset::url)
            .collect(java.util.stream.Collectors.toList()),
        !request.isVideo(), "", "", request.authorId());
    var task = new DownloadTask(item, accepted);
    task.setHookRequest(request);
    task.setHostTiming(clickedAtMs, prepareMs, hostResolveMs, hostIpcMs);
    return task;
  }

  // Reserve before the first Room query so a deletion cannot race the saved-media check.
  static boolean admit(String queueKey, java.util.function.Supplier<DownloadTask> prepare) {
    synchronized (DownloadQueue.class) {
      if (pending(queueKey)) return false;
      admitting.add(queueKey);
    }
    try {
      DownloadTask task = prepare.get();
      if (task == null) return false;
      long prepared = android.os.SystemClock.elapsedRealtime();
      if (!DownloadJob.schedule(app)) throw new ScheduleUnavailable();
      long scheduled = android.os.SystemClock.elapsedRealtime();
      commitAdmission(task, prepared, scheduled, android.os.SystemClock::elapsedRealtime);
      return true;
    } finally {
      synchronized (DownloadQueue.class) {
        admitting.remove(queueKey);
        DownloadQueue.class.notifyAll();
      }
    }
  }

  // Both link saves and host saves acknowledge only after the actual insert succeeds.
  static void commitAdmission(DownloadTask task, long prepared, long scheduled,
      java.util.function.LongSupplier elapsed) {
    dbCall(() -> { downloadTaskDao.upsert(DownloadTaskEntity.fromTask(task)); return null; });
    task.admission = new DownloadTask.Admission(prepared, scheduled, elapsed.getAsLong());
    synchronized (DownloadQueue.class) {
      TASKS.removeIf(old -> {
        if (!old.getResourceKey().equals(task.getResourceKey())) return false;
        if (!old.getKey().equals(task.getKey())) deletePersistedTaskAsync(old.getKey());
        return true;
      });
      TASKS.add(task);
      notifyListeners();
    }
  }

  private static boolean pending(String key) {
    return admitting.contains(key) || deleting(key) || TASKS.stream().anyMatch(t ->
        (t.getStatus() == DownloadTask.Status.QUEUED || t.getStatus() == DownloadTask.Status.DOWNLOADING)
            && t.getResourceKey().equals(key));
  }

  static boolean albumIsReadable(com.hhst.dydownloader.db.ResourceEntity album, BridgeRequest request) {
    var children = dbCall(() -> AppDatabase.getDatabase(app).resourceDao().getByParentId(album.id));
    if (!completeSlots(children, request.assets().stream().map(BridgeRequest.Asset::kind).toList())) return false;
    for (var child : children) {
      String path = child.downloadPath;
      if (path == null || path.isBlank()) return false;
      if (child.type == CardType.PHOTO) {
        try {
          com.hhst.dydownloader.util.LocalImage.decode(app, path, 64).recycle();
        } catch (java.io.IOException | IllegalArgumentException | SecurityException unreadable) {
          return false;
        }
      } else if (!com.hhst.dydownloader.downloader.PlayableVideo.canReadSaved(app, path)) {
        return false;
      }
    }
    return true;
  }

  static boolean completeSlots(List<com.hhst.dydownloader.db.ResourceEntity> children, List<String> kinds) {
    // A raw pair has a photo primary. A packed live slide also needs the separate still.
    int[] slots = new int[kinds.size()];
    for (var child : children) {
      int i = SourceKeyUtils.photoIndex(child.sourceKey), bit = 1;
      if (i < 0) { i = SourceKeyUtils.liveIndex(child.sourceKey); bit = 2; }
      if (i < 0) { i = SourceKeyUtils.markerIndex(child.sourceKey, "#still-original:"); bit = 4; }
      if (i < 0) { i = SourceKeyUtils.markerIndex(child.sourceKey, "#motion-original:"); bit = 8; }
      if (i < 0 || i >= slots.length || (slots[i] & bit) != 0
          || child.type != (bit == 8 ? CardType.VIDEO : CardType.PHOTO)) return false;
      slots[i] |= bit;
    }
    for (int i = 0; i < slots.length; i++) {
      if (kinds.get(i).equals("live") ? slots[i] != 9 && slots[i] != 14 : slots[i] != 1) return false;
    }
    return slots.length > 0;
  }

  private static <T> T dbCall(java.util.concurrent.Callable<T> action) {
    try {
      return awaitDatabase(DB_EXECUTOR.submit(action));
    } catch (java.util.concurrent.ExecutionException failed) {
      throw new IllegalStateException("Queue database error", failed.getCause());
    }
  }

  // Room may be committing when the submitting screen is destroyed. Resolve that same
  // write exactly once before releasing the reservation, then restore the caller's flag.
  private static <T> T awaitDatabase(Future<T> future) throws java.util.concurrent.ExecutionException {
    boolean interrupted = false;
    try {
      for (;;) {
        try { return future.get(); }
        catch (InterruptedException closing) { interrupted = true; }
      }
    } finally {
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  // Synchronous admissions and retries already wait for Room. Only asynchronous
  // mutations can still be pending when the worker commits or returns to Android.
  private static final java.util.concurrent.atomic.AtomicInteger pendingWrites =
      new java.util.concurrent.atomic.AtomicInteger();

  private static void postWrite(Runnable write) {
    pendingWrites.incrementAndGet();
    try {
      DB_EXECUTOR.execute(() -> {
        try { write.run(); }
        finally { pendingWrites.decrementAndGet(); }
      });
    } catch (java.util.concurrent.RejectedExecutionException failure) {
      pendingWrites.decrementAndGet();
      throw failure;
    }
  }

  public static void flush() {
    if (pendingWrites.get() != 0) dbCall(() -> null);
  }

  public static synchronized boolean hasWaitingTasks() { return !admitting.isEmpty() || peekNextQueuedTask() != null; }

  /** Background work yields from admission through address resolution, even
   * before the transfer has opened its first socket. No snapshots or DB reads. */
  private static long waitingSince;
  private static DownloadTask firstWaiting;

  public static synchronized boolean hasActiveTasks() {
    if (!admitting.isEmpty()) return true;
    DownloadTask queued = null;
    for (DownloadTask task : TASKS) {
      var state = task.getStatus();
      if (state == DownloadTask.Status.DOWNLOADING) {
        firstWaiting = null;
        return true;
      }
      if (queued == null && state == DownloadTask.Status.QUEUED) queued = task;
    }
    // Allow connection setup first. A durable queue waiting for network is
    // not an active transfer. The worker rechecks this at each decode boundary.
    long now = System.nanoTime();
    if (queued != firstWaiting) {
      firstWaiting = queued;
      waitingSince = now;
    }
    return queued != null && now - waitingSince < 3_000_000_000L;
  }

  public static synchronized List<DownloadTask> getTasks() {
    return copyTasks(TASKS);
  }

  static synchronized DownloadTask peekNextQueuedTask() {
    for (DownloadTask task : TASKS) {
      if (task.getStatus() == DownloadTask.Status.QUEUED
          && (admitting.isEmpty() || !admitting.contains(task.getResourceKey()))) {
        return task;
      }
    }
    return null;
  }

  public static int addAll(List<ResourceItem> items) {
    if (!initialized || historyDeferred) init(com.hhst.dydownloader.DYDownloaderApp.getInstance());
    int added = enqueue(items, () -> DownloadJob.schedule(app));
    if (added > 0) DownloadService.startFromApp(app);
    return added;
  }

  public static int addParsedWork(ResourceItem item, com.hhst.dydownloader.douyin.AwemeProfile album,
      long parsedAt) {
    if (!initialized) initActive(com.hhst.dydownloader.DYDownloaderApp.getInstance());
    var task = new DownloadTask(item);
    task.parsedProfile = album;
    task.parsedAt = parsedAt;
    if (!admit(task.getResourceKey(), () -> task)) return 0;
    DownloadService.startFromApp(app);
    return 1;
  }

  static int enqueue(List<ResourceItem> items, java.util.function.BooleanSupplier schedule) {
    if (items == null || items.isEmpty()) return 0;
    var batch = new LinkedHashMap<String, DownloadTask>();
    for (var item : items) {
      if (item == null) continue;
      String key = item.key();
      if (!key.isBlank()) batch.computeIfAbsent(key, ignored -> new DownloadTask(item));
    }
    synchronized (DownloadQueue.class) {
      batch.keySet().removeIf(key -> admitting.contains(key) || deleting(key));
      for (DownloadTask active : TASKS) {
        if (active.getStatus() == DownloadTask.Status.QUEUED
            || active.getStatus() == DownloadTask.Status.DOWNLOADING) batch.remove(active.getResourceKey());
      }
      if (batch.isEmpty()) return 0;
      admitting.addAll(batch.keySet());
    }
    try {
      if (!schedule.getAsBoolean()) throw new ScheduleUnavailable();
      dbCall(() -> {
        downloadTaskDao.upsertSelection(batch.values().stream().map(DownloadTaskEntity::fromTask).toList());
        return null;
      });
      synchronized (DownloadQueue.class) {
        TASKS.removeIf(old -> {
          var next = batch.get(old.getResourceKey());
          if (next == null) return false;
          if (!old.getKey().equals(next.getKey())) deletePersistedTaskAsync(old.getKey());
          return true;
        });
        TASKS.addAll(batch.values());
        notifyListeners();
      }
      return batch.size();
    } finally {
      synchronized (DownloadQueue.class) {
        admitting.removeAll(batch.keySet());
        DownloadQueue.class.notifyAll();
      }
    }
  }

  public static synchronized void updateTask(DownloadTask task) {
    if (TASKS.lastIndexOf(task) < 0) return;
    String key = task.getKey();
    DownloadTask.Status prevStatus = LAST_PERSISTED_STATUS.get(key);
    int prevProgress = LAST_PERSISTED_PROGRESS.getOrDefault(key, -1);
    if (shouldPersist(prevStatus, prevProgress, task)) {
      LAST_PERSISTED_STATUS.put(key, task.getStatus());
      LAST_PERSISTED_PROGRESS.put(key, task.getProgress());
      if (prevStatus == DownloadTask.Status.DOWNLOADING && task.getStatus() == prevStatus
          && downloadTaskDao != null) {
        if (visibleLibraries.get() > 0) {
          long saved = task.getCreatedAt();
          int progress = task.getProgress(), retries = task.getRetries();
          postWrite(() -> downloadTaskDao.updateProgress(key, saved, retries, progress));
        }
      } else {
        persistTaskAsync(task);
      }
    }
    if (prevStatus == DownloadTask.Status.DOWNLOADING && task.getStatus() == prevStatus) {
      notifyProgress();
    } else {
      notifyListeners();
    }
  }

  static boolean shouldPersist(
      DownloadTask.Status previousStatus, int previousProgress, DownloadTask task) {
    if (task == null) {
      return false;
    }
    if (previousStatus == null || previousStatus != task.getStatus()) {
      return true;
    }
    if (task.getStatus() != DownloadTask.Status.DOWNLOADING) {
      return true;
    }
    return task.getProgress() == 0
        || Math.abs(task.getProgress() - previousProgress) >= PROGRESS_PERSIST_STEP;
  }

  static synchronized void requireActive(DownloadTask task) {
    if (!isActive(task)) {
      throw new CancellationException("Download removed or job interrupted");
    }
  }

  public static synchronized boolean contains(DownloadTask task) { return TASKS.contains(task); }

  static synchronized boolean isActive(DownloadTask task) {
    return !task.jobStopped() && TASKS.lastIndexOf(task) >= 0;
  }

  private static volatile long lastCommitNanos;
  /** A live download completion already has an owner for the hand-off. */
  public static boolean hasCommittedInProcess() { return lastCommitNanos != 0; }

  /** Background analysis only. Admission already signals this monitor on commit or rollback.
   * timedWait releases it while parked. The caller rechecks Room and cancellation after waking. */
  public static void awaitSaveGap(long gapMs) throws InterruptedException {
    long last = lastCommitNanos;
    if (last == 0) return;
    long remaining = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(gapMs) - (System.nanoTime() - last);
    if (remaining <= 0) return;
    synchronized (DownloadQueue.class) {
      if (!hasWaitingTasks() && !DownloadManager.transferring() && last == lastCommitNanos) {
        java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(DownloadQueue.class, remaining);
      }
    }
  }

  static synchronized void completeTask(DownloadTask task, Runnable commitMediaAndTask) {
    // An in-flight cancellation owns this key until its Room result is known.
    while (!admitting.isEmpty() && admitting.contains(task.getResourceKey())) awaitReservation();
    requireActive(task);
    // Earlier asynchronous progress snapshots must reach Room before the completion transaction.
    flush();
    commitMediaAndTask.run();
    lastCommitNanos = System.nanoTime();
    task.releaseTransferData();
    task.setStatus(DownloadTask.Status.COMPLETED);
    task.setProgress(100);
    LAST_PERSISTED_STATUS.remove(task.getKey());
    LAST_PERSISTED_PROGRESS.remove(task.getKey());
    notifyListeners();
  }

  static synchronized void releaseCompleted(DownloadTask task) {
    if (historyDeferred && LISTENERS.isEmpty() && task.getStatus() == DownloadTask.Status.COMPLETED) {
      TASKS.remove(task); // Only after Room commit and terminal notification delivery.
    }
  }

  public static synchronized boolean retryTask(DownloadTask task) {
    if (task == null || admitting.contains(task.getResourceKey()) || deleting(task.getResourceKey())) return false;
    for (DownloadTask existing : TASKS) {
      if (!existing.getKey().equals(task.getKey())) continue;
      if (existing.getStatus() != DownloadTask.Status.FAILED
          || task.getStatus() != DownloadTask.Status.FAILED
          || task.getCreatedAt() != existing.getCreatedAt()
          || task.getRetries() != existing.getRetries()) return false;
      if (!DownloadJob.schedule(app)) throw new ScheduleUnavailable();
      var snapshot = existing.copy();
      snapshot.setStatus(DownloadTask.Status.QUEUED);
      snapshot.setProgress(0);
      snapshot.setRetries(existing.getRetries() + 1);
      dbCall(() -> { persistTask(snapshot); return null; });
      // A late callback from the failed attempt must not mutate the retry.
      snapshot.markEnqueued();
      TASKS.set(TASKS.indexOf(existing), snapshot);
      notifyListeners();
      DownloadService.startFromApp(app);
      return true;
    }
    return false;
  }

  // Validate the row shown in Flutter while holding the same lock used to admit replacements.
  public static boolean applyLibraryAction(String key, Long saved, String status,
      Integer retries, boolean retry) {
    if (key == null || key.isBlank() || saved == null || status == null || retries == null) return false;
    final DownloadTask task;
    final String resourceKey;
    final String expected;
    synchronized (DownloadQueue.class) {
      if (admitting.contains(key) || deleting(key)) return false;
      task = TASKS.stream().filter(entry -> entry.getKey().equals(key)).findFirst().orElse(null);
      resourceKey = task == null ? key : task.getResourceKey();
      if (!resourceKey.equals(key) && (admitting.contains(resourceKey) || deleting(resourceKey))) return false;
      expected = task == null ? "COMPLETED" : task.getStatus().name();
      if (!expected.equals(status)) return false;
      if (task == null) {
        if (!historyDeferred || retry) return false;
      } else {
        if (task.getCreatedAt() != saved || task.getRetries() != retries) return false;
        if (retry) return retryTask(task);
      }
      admitting.add(resourceKey);
      if (!resourceKey.equals(key)) admitting.add(key);
    }
    // The channel runs on the library query executor. Keep the row and its staged bytes
    // until the exact version has been deleted. Do not hold the queue monitor during I/O.
    boolean removed = false;
    try {
      removed = dbCall(() -> task == null
          ? downloadTaskDao.removeCompleted(key, saved, retries)
          : downloadTaskDao.removeVersion(key, task.getCreatedAt(), expected, task.getRetries())) == 1;
      return removed;
    } finally {
      synchronized (DownloadQueue.class) {
        admitting.remove(resourceKey);
        if (!resourceKey.equals(key)) admitting.remove(key);
        DownloadQueue.class.notifyAll();
        if (removed && removeLoadedTasks(resourceKey::equals, false).isEmpty() && app != null) {
          com.hhst.dydownloader.fusion.DownloadNotices.removeCompleted(app, key);
        }
      }
    }
  }

  public static synchronized void retryTaskFor(ResourceItem item) {
    if (item == null) {
      return;
    }
    for (DownloadTask existing : TASKS) {
      if (existing.getResourceKey().equals(item.key())) {
        retryTask(existing);
        return;
      }
    }
  }

  public static synchronized void removeTasksForResource(ResourceItem item) {
    if (item == null) {
      return;
    }
    removeTasksByExactResourceKeys(Set.of(item.key()));
  }

  public static synchronized void removeTasksByResourceKeys(Set<String> resourceKeys) {
    if (resourceKeys == null || resourceKeys.isEmpty()) {
      return;
    }
    Set<String> normalizedTargets = normalizeTaskKeys(resourceKeys);
    if (normalizedTargets.isEmpty()) {
      return;
    }

    removeMatchingTasks(key -> matchesAnyResourceKey(key, normalizedTargets));
  }

  public static synchronized void removeTasksByExactResourceKeys(Set<String> resourceKeys) {
    if (resourceKeys == null || resourceKeys.isEmpty()) {
      return;
    }
    Set<String> normalizedTargets = normalizeExactTaskKeys(resourceKeys);
    if (normalizedTargets.isEmpty()) {
      return;
    }

    removeMatchingTasks(key -> matchesAnyExactResourceKey(key, normalizedTargets));
  }

  // Called only after ResourceActions verified the actual work. Never wait for an admission,
  // and never hold the queue monitor across the database or file operations of a deletion.
  public static boolean cancelForDeletion(Set<String> keys, boolean grouped, Set<String> parentKeys) {
    var removal = new Deletion(normalizeExactTaskKeys(keys), grouped, normalizeExactTaskKeys(parentKeys));
    if (removal.keys().isEmpty()) return false;
    if (!initialized) {
      Context context = com.hhst.dydownloader.DYDownloaderApp.getInstance();
      if (context != null) initActive(context);
    }
    boolean reserved = false;
    boolean ready = false;
    try {
      List<String> taskKeys;
      boolean deferred;
      synchronized (DownloadQueue.class) {
        if (admitting.stream().anyMatch(removal::blocksAdmission)) return false;
        if (!grouped) {
          for (var task : TASKS) {
            if ((task.getStatus() == DownloadTask.Status.DOWNLOADING || task.getStatus() == DownloadTask.Status.QUEUED)
                && !removal.matches(task.getResourceKey()) && removal.blocksAdmission(task.getResourceKey())) return false;
          }
        }
        for (var other : deleting) {
          if (other.keys().stream().anyMatch(removal::blocksAdmission)
              || removal.keys().stream().anyMatch(other::blocksAdmission)
              || !java.util.Collections.disjoint(other.parents(), removal.parents())) return false;
        }
        deleting.add(removal);
        reserved = true;
        deferred = historyDeferred;
        taskKeys = removeLoadedTasks(removal::matches, false);
      }
      if (downloadTaskDao != null && (deferred || !taskKeys.isEmpty())) {
        var history = dbCall(() -> {
          var done = deferred ? downloadTaskDao.completedKeysForDeletion(
              grouped ? normalizeTaskKeys(keys) : removal.keys(), grouped) : List.<String>of();
          taskKeys.addAll(done);
          if (!taskKeys.isEmpty()) downloadTaskDao.deleteByKeys(taskKeys);
          return done;
        });
        if (app != null) {
          for (String key : history) com.hhst.dydownloader.fusion.DownloadNotices.removeCompleted(app, key);
        }
      }
      ready = true;
      return true;
    } finally {
      if (reserved && !ready) finishDeletion(keys, grouped, parentKeys);
    }
  }

  public static synchronized void finishDeletion(Set<String> keys, boolean grouped, Set<String> parentKeys) {
    deleting.remove(new Deletion(normalizeExactTaskKeys(keys), grouped, normalizeExactTaskKeys(parentKeys)));
  }

  private static void removeMatchingTasks(Predicate<String> matches) {
    if (historyDeferred) loadHistory();
    removeLoadedTasks(matches);
  }

  private static void removeLoadedTasks(Predicate<String> matches) {
    removeLoadedTasks(matches, true);
  }

  private static List<String> removeLoadedTasks(Predicate<String> matches, boolean deleteAsync) {
    List<String> removedTaskKeys = new ArrayList<>();
    boolean cancelRunning = false;
    Iterator<DownloadTask> iterator = TASKS.iterator();
    while (iterator.hasNext()) {
      DownloadTask existing = iterator.next();
      if (admitting.contains(existing.getResourceKey()) || !matches.test(existing.getResourceKey())) {
        continue;
      }
      cancelRunning |= existing.getStatus() == DownloadTask.Status.DOWNLOADING;
      iterator.remove();
      removedTaskKeys.add(existing.getKey());
      if (app != null) com.hhst.dydownloader.fusion.DownloadNotices.remove(app, existing);
    }

    if (cancelRunning) DownloadManager.cancelNetwork();
    for (String taskKey : removedTaskKeys) {
      LAST_PERSISTED_STATUS.remove(taskKey);
      LAST_PERSISTED_PROGRESS.remove(taskKey);
      if (deleteAsync) deletePersistedTaskAsync(taskKey);
      // The single drain owns staged bytes through publication and private-copy adoption.
      // Running deletion there also prevents erasing a replacement task's checkpoints.
      if (app != null) DownloadJob.execute(() -> {
        if (mayDiscardStaging(taskKey)) new DownloadStaging(app, taskKey).remove();
      });
    }

    if (!removedTaskKeys.isEmpty()) {
      notifyListeners();
    }
    return removedTaskKeys;
  }

  static synchronized boolean mayDiscardStaging(String key) {
    if (admitting.contains(key)) return false;
    for (var task : TASKS) if (key.equals(task.getKey())) return false;
    return true;
  }

  public static synchronized void addListener(Listener listener) {
    if (listener == null) {
      return;
    }
    LISTENERS.add(listener);
    dispatchQueueChanged(listener, getTasks());
  }

  public static synchronized void removeListener(Listener listener) {
    if (listener == null) {
      return;
    }
    LISTENERS.remove(listener);
    if (LISTENERS.isEmpty()) cancelProgress();
  }

  private static void cancelProgress() {
    if (progressPending == null) return;
    progressHandler.removeCallbacks(progressPending);
    progressPending = null;
  }

  private static void notifyListeners() {
    // The full snapshot already includes every pending progress change.
    cancelProgress();
    if (LISTENERS.isEmpty()) return;
    List<DownloadTask> snapshot = copyTasks(TASKS);
    List<Listener> listeners = new ArrayList<>(LISTENERS);
    for (Listener listener : listeners) {
      dispatchQueueChanged(listener, snapshot);
    }
  }

  private static void notifyProgress() {
    if (LISTENERS.isEmpty() || progressPending != null) return;
    if (progressHandler == null) {
      notifyListeners();
      return;
    }
    progressPending = new Runnable() {
      @Override public void run() {
        synchronized (DownloadQueue.class) {
          if (progressPending != this) return;
          progressPending = null;
          notifyListeners();
        }
      }
    };
    if (!progressHandler.postDelayed(progressPending, 100)) progressPending = null;
  }

  private static void dispatchQueueChanged(Listener listener, List<DownloadTask> snapshot) {
    listenerExecutor.execute(() -> listener.onQueueChanged(snapshot));
  }

  private static void restorePersistedTasks(boolean workerOnly) {
    if (downloadTaskDao == null) {
      return;
    }

    List<DownloadTaskEntity> rows = workerOnly ? downloadTaskDao.forWorker() : downloadTaskDao.getAll();
    RestorePlan plan = buildRestorePlan(rows);
    if (app != null) DownloadStaging.prune(app, AppDatabase.getDatabase(app).resourceDao(), plan.tasks().stream()
        .filter(task -> task.getStatus() != DownloadTask.Status.COMPLETED)
        .map(DownloadTask::getKey).collect(java.util.stream.Collectors.toSet()));
    repairRestoredStates(downloadTaskDao, rows, plan.tasks());
    for (String obsoleteTaskKey : plan.obsoleteTaskKeys()) {
      deletePersistedTask(obsoleteTaskKey);
    }
    for (String invalidTaskKey : plan.invalidTaskKeys()) {
      deletePersistedTask(invalidTaskKey);
    }
    synchronized (DownloadQueue.class) {
      clearInMemoryQueue();
      TASKS.addAll(plan.tasks());
      historyDeferred = workerOnly && rows.stream().noneMatch(row -> "COMPLETED".equals(row.status));
      notifyListeners();
    }
  }

  // Repair the status visible to paged Room queries without losing the original retry payload.
  static void repairRestoredStates(DownloadTaskDao dao, List<DownloadTaskEntity> rows,
      List<DownloadTask> tasks) {
    if (tasks.isEmpty()) return;
    Map<String, DownloadTaskEntity> unfinished = new LinkedHashMap<>();
    for (var row : rows) {
      if (!"COMPLETED".equals(row.status)) unfinished.put(row.taskKey, row);
    }
    for (var task : tasks) {
      var row = unfinished.get(task.getKey());
      if (row != null && (!task.getStatus().name().equals(row.status)
          || task.getProgress() != row.progress || !java.util.Objects.equals(task.getError(), row.error))) {
        dao.repairState(row.taskKey, row.addedAt, task.getStatus().name(), task.getProgress(), task.getError());
      }
    }
  }

  private static void persistTask(DownloadTask task) {
    if (downloadTaskDao == null || task == null) {
      return;
    }
    downloadTaskDao.upsert(DownloadTaskEntity.fromTask(task));
  }

  // The full payload was persisted at admission. Transitions must not resurrect
  // a removed row or overwrite a newer download of the same work.
  private static void persistTaskAsync(DownloadTask task) {
    var dao = downloadTaskDao;
    if (dao == null) return;
    String key = task.getKey();
    long saved = task.getCreatedAt();
    int retries = task.getRetries(), progress = task.getProgress();
    String error = task.getError();
    switch (task.getStatus()) {
      case DOWNLOADING -> postWrite(() -> dao.markRunning(key, saved, retries));
      case FAILED -> postWrite(() -> dao.markFailed(key, saved, retries, progress, error));
      case QUEUED -> postWrite(() -> dao.markInterrupted(key, saved, retries, error));
      case COMPLETED -> { /* Stored only with the media transaction. */ }
    }
  }

  private static void deletePersistedTask(String taskKey) {
    if (downloadTaskDao == null || taskKey == null || taskKey.isBlank()) {
      return;
    }
    downloadTaskDao.deleteByKey(taskKey);
  }

  private static void deletePersistedTaskAsync(String taskKey) {
    if (taskKey == null || taskKey.isBlank()) {
      return;
    }
    postWrite(() -> deletePersistedTask(taskKey));
  }

  private static void clearInMemoryQueue() {
    TASKS.clear();
    LAST_PERSISTED_STATUS.clear();
    LAST_PERSISTED_PROGRESS.clear();
  }

  static boolean runRestoreTaskBlocking(Runnable restoreTask) {
    if (restoreTask == null) {
      return true;
    }
    return awaitRestore(DB_EXECUTOR.submit(restoreTask));
  }

  private static boolean awaitRestore(Future<?> future) {
    try {
      awaitDatabase(future);
      return true;
    } catch (Exception failure) {
      java.util.logging.Logger.getLogger("DFPQueue").log(
          java.util.logging.Level.WARNING, "Failed to load persisted tasks", failure);
      return clearFailedRestore();
    }
  }

  static RestorePlan buildRestorePlan(List<DownloadTaskEntity> entities) {
    Map<String, DownloadTask> restoredTasks = new LinkedHashMap<>();
    List<String> obsoleteTaskKeys = new ArrayList<>();
    List<String> invalidTaskKeys = new ArrayList<>();
    if (entities == null || entities.isEmpty()) {
      return new RestorePlan(List.of(), List.of(), List.of());
    }
    for (DownloadTaskEntity entity : entities) {
      DownloadTask task = restoreTaskSafely(entity, invalidTaskKeys);
      if (task == null) {
        continue;
      }
      DownloadTask previousTask = restoredTasks.put(task.getResourceKey(), task);
      if (previousTask != null && !previousTask.getKey().equals(task.getKey())) {
        obsoleteTaskKeys.add(previousTask.getKey());
      }
    }
    return new RestorePlan(
        new ArrayList<>(restoredTasks.values()), obsoleteTaskKeys, invalidTaskKeys);
  }

  private static DownloadTask restoreTaskSafely(
      DownloadTaskEntity entity, List<String> invalidTaskKeys) {
    if (entity == null) {
      return null;
    }
    try {
      DownloadTask task = entity.toTask();
      return resetInterruptedTask(task);
    } catch (Exception ignored) {
      if (!entity.taskKey.isBlank()) {
        invalidTaskKeys.add(entity.taskKey);
      }
      return null;
    }
  }

  private static synchronized boolean clearFailedRestore() {
    clearInMemoryQueue();
    return false;
  }

  private static DownloadTask resetInterruptedTask(DownloadTask task) {
    if (task.getStatus() == DownloadTask.Status.DOWNLOADING) {
      task.setStatus(DownloadTask.Status.QUEUED);
      task.setProgress(0);
      task.setError(null);
    }
    return task;
  }

  private static List<DownloadTask> copyTasks(List<DownloadTask> tasks) {
    List<DownloadTask> snapshot = new ArrayList<>(tasks.size());
    for (DownloadTask task : tasks) {
      snapshot.add(task.copy());
    }
    return snapshot;
  }

  static boolean matchesAnyResourceKey(String taskResourceKey, Set<String> normalizedTargets) {
    String normalizedTaskKey = SourceKeyUtils.normalize(taskResourceKey);
    if (normalizedTaskKey.isEmpty() || normalizedTargets == null || normalizedTargets.isEmpty()) {
      return false;
    }
    for (String targetKey : normalizedTargets) {
      if (SourceKeyUtils.isSameResource(normalizedTaskKey, targetKey)) {
        return true;
      }
    }
    return false;
  }

  static boolean matchesAnyExactResourceKey(String taskResourceKey, Set<String> normalizedTargets) {
    String normalizedTaskKey = SourceKeyUtils.normalize(taskResourceKey);
    if (normalizedTaskKey.isEmpty() || normalizedTargets == null || normalizedTargets.isEmpty()) {
      return false;
    }
    return normalizedTargets.contains(normalizedTaskKey);
  }

  private static Set<String> normalizeTaskKeys(Set<String> resourceKeys) {
    Set<String> normalizedKeys = new HashSet<>();
    for (String key : resourceKeys) {
      addTaskKey(normalizedKeys, key);
    }
    return normalizedKeys;
  }

  private static Set<String> normalizeExactTaskKeys(Set<String> resourceKeys) {
    Set<String> normalizedKeys = new HashSet<>();
    for (String key : resourceKeys) {
      String normalized = SourceKeyUtils.normalize(key);
      if (!normalized.isEmpty()) {
        normalizedKeys.add(normalized);
      }
    }
    return normalizedKeys;
  }

  private static void addTaskKey(Set<String> targetKeys, String key) {
    String normalized = SourceKeyUtils.normalize(key);
    if (!normalized.isEmpty()) {
      targetKeys.add(normalized);
      String base = SourceKeyUtils.baseOf(normalized);
      if (!base.isEmpty()) {
        targetKeys.add(base);
      }
    }
  }

  public interface Listener {
    void onQueueChanged(List<DownloadTask> tasks);
  }

  record RestorePlan(
      List<DownloadTask> tasks, List<String> obsoleteTaskKeys, List<String> invalidTaskKeys) {}
}
