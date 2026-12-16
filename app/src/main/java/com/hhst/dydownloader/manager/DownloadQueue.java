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

  private static final int PROGRESS_PERSIST_STEP = 20;
  private static final List<DownloadTask> TASKS = new ArrayList<>();
  private static final Map<String, DownloadTask.Status> LAST_PERSISTED_STATUS = new LinkedHashMap<>();
  private static final Map<String, Integer> LAST_PERSISTED_PROGRESS = new LinkedHashMap<>();
  private static final Set<Listener> LISTENERS = new HashSet<>();
  private static final ExecutorService DB_EXECUTOR = idleDbExecutor();

  private static ExecutorService idleDbExecutor() {
    var executor = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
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
  private static boolean progressPending;
  private static final Object INIT_LOCK = new Object();
  private static volatile boolean initialized;
  private static Context app;
  private static DownloadTaskDao downloadTaskDao;

  private DownloadQueue() {}

  public static void init(Context context) { initialize(context, true); }

  public static void initForJob(Context context) { initialize(context, false); }

  private static void initialize(Context context, boolean scheduleWaitingWork) {
    if (initialized) return;
    synchronized (INIT_LOCK) {
      if (initialized) return;
      app = context.getApplicationContext();
      progressHandler = new Handler(Looper.getMainLooper());
      listenerExecutor = progressHandler::post;
      downloadTaskDao = AppDatabase.getDatabase(app).downloadTaskDao();
      DownloadManager.init(app);
      if (!runRestoreTaskBlocking(DownloadQueue::restorePersistedTasks)) {
        throw new IllegalStateException("Could not restore download queue");
      }
      initialized = true;
      if (scheduleWaitingWork && peekNextQueuedTask() != null) DownloadJob.schedule(app);
    }
  }

  public static boolean addHook(Context context, BridgeRequest request,
      long clickedAtMs, long hostResolveMs, long hostIpcMs) {
    long received = android.os.SystemClock.elapsedRealtime();
    long prepareMs = clickedAtMs > 0 && clickedAtMs <= received ? received - clickedAtMs : -1;
    long accepted = System.currentTimeMillis();
    init(context);
    synchronized (DownloadQueue.class) {
      return addHookReady(request, accepted, clickedAtMs, prepareMs, hostResolveMs, hostIpcMs);
    }
  }

  public static final class ScheduleUnavailable extends IllegalStateException {
    private ScheduleUnavailable() { super("Could not schedule download"); }
  }

  private static boolean addHookReady(BridgeRequest request, long accepted, long clickedAtMs,
      long prepareMs, long hostResolveMs, long hostIpcMs) {
    String key = request.sourceKey();
    String queueKey = Platform.DOUYIN.name() + ":" + key;
    DownloadTask existing = TASKS.stream().filter(task -> task.getResourceKey().equals(queueKey))
        .findFirst().orElse(null);
    if (existing != null && (existing.getStatus() == DownloadTask.Status.QUEUED
        || existing.getStatus() == DownloadTask.Status.DOWNLOADING)) return false;
    var saved = dbCall(() -> AppDatabase.getDatabase(app).resourceDao()
        .getBySourceKey(Platform.DOUYIN, key));
    if (saved != null && (request.isVideo()
        ? com.hhst.dydownloader.downloader.PlayableVideo.canReadSaved(app, saved.downloadPath)
        : saved.origin != null && saved.origin.endsWith(":original") && saved.childrenNum >= request.assets().size()
            && (!request.mediaKind().matches("live|mixed") || "live".equals(saved.mediaKind)
                || "mixed".equals(saved.mediaKind))
            && dbCall(() -> albumIsReadable(saved, request.assets().size())))) {
      if (!request.publicId().isEmpty() && request.authorId().equals(saved.authorSecUserId)
          && !request.publicId().equals(saved.authorPublicId)) {
        dbCall(() -> AppDatabase.getDatabase(app).libraryDao()
            .updatePublicAccount(key, request.authorId(), request.publicId()));
      }
      return false;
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
    if (!DownloadJob.schedule(app)) throw new ScheduleUnavailable();
    dbCall(() -> { persistTask(task); return null; });
    if (existing != null) {
      TASKS.remove(existing);
      if (!existing.getKey().equals(task.getKey())) deletePersistedTaskAsync(existing.getKey());
    }
    TASKS.add(task);
    notifyListeners();
    return true;
  }

  static boolean albumIsReadable(com.hhst.dydownloader.db.ResourceEntity album, int expected) {
    var children = AppDatabase.getDatabase(app).resourceDao().getByParentId(album.id);
    long slides = children.stream().filter(child -> {
      String key = SourceKeyUtils.normalize(child.sourceKey);
      return !key.contains("#still-original:") && !key.contains("#motion-original:");
    }).count();
    if (slides < expected) return false;
    for (var child : children) {
      String path = child.downloadPath;
      if (path == null || path.isBlank()) return false;
      if (child.type == CardType.PHOTO) {
        try {
          com.hhst.dydownloader.util.LocalImage.decode(app, path, 64).recycle();
        } catch (java.io.IOException | IllegalArgumentException | SecurityException unreadable) {
          return false;
        }
      } else if (!com.hhst.dydownloader.util.StorageReferenceUtils.exists(app, path)) {
        return false;
      }
    }
    return true;
  }

  private static <T> T dbCall(java.util.concurrent.Callable<T> action) {
    try {
      return DB_EXECUTOR.submit(action).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Queue interrupted", interrupted);
    } catch (java.util.concurrent.ExecutionException failed) {
      throw new IllegalStateException("Queue database error", failed.getCause());
    }
  }

  public static void flush() { dbCall(() -> null); }

  public static synchronized boolean hasWaitingTasks() { return peekNextQueuedTask() != null; }

  public static synchronized List<DownloadTask> getTasks() {
    return copyTasks(TASKS);
  }

  static synchronized DownloadTask peekNextQueuedTask() {
    for (DownloadTask task : TASKS) {
      if (task.getStatus() == DownloadTask.Status.QUEUED) {
        return task;
      }
    }
    return null;
  }

  public static int addAll(List<ResourceItem> items) {
    return addReadyItems(items, null, 0);
  }

  public static int addParsedWork(ResourceItem item, com.hhst.dydownloader.douyin.AwemeProfile album,
      long parsedAt) {
    return addReadyItems(List.of(item), album, parsedAt);
  }

  private static int addReadyItems(List<ResourceItem> items,
      com.hhst.dydownloader.douyin.AwemeProfile parsedProfile, long parsedAt) {
    if (!initialized) init(com.hhst.dydownloader.DYDownloaderApp.getInstance());
    synchronized (DownloadQueue.class) {
      return enqueue(items, parsedProfile, parsedAt);
    }
  }

  private static int enqueue(List<ResourceItem> items,
      com.hhst.dydownloader.douyin.AwemeProfile parsedProfile, long parsedAt) {
    if (items == null || items.isEmpty()) {
      return 0;
    }
    Map<String, DownloadTask> existingTasks = new LinkedHashMap<>();
    for (DownloadTask task : TASKS) {
      existingTasks.put(task.getResourceKey(), task);
    }
    int added = 0;
    for (ResourceItem item : items) {
      if (item == null) {
        continue;
      }
      String resourceKey = item.key();
      if (resourceKey.isBlank()) {
        continue;
      }
      DownloadTask existing = existingTasks.get(resourceKey);
      if (existing != null) {
        if (existing.getStatus() == DownloadTask.Status.QUEUED
            || existing.getStatus() == DownloadTask.Status.DOWNLOADING) {
          continue;
        }
        TASKS.remove(existing);
        deletePersistedTaskAsync(existing.getKey());
      }
      DownloadTask task = new DownloadTask(item);
      task.parsedProfile = parsedProfile;
      task.parsedAt = parsedAt;
      TASKS.add(task);
      persistTaskAsync(task);
      existingTasks.put(resourceKey, task);
      added++;
    }
    if (added > 0) {
      notifyListeners();
      DownloadJob.schedule(app);
      DownloadService.startFromApp(app);
    }
    return added;
  }

  public static synchronized void updateTask(DownloadTask task) {
    if (!TASKS.contains(task)) return;
    String key = task.getKey();
    DownloadTask.Status prevStatus = LAST_PERSISTED_STATUS.get(key);
    int prevProgress = LAST_PERSISTED_PROGRESS.getOrDefault(key, -1);
    if (shouldPersist(prevStatus, prevProgress, task)) {
      LAST_PERSISTED_STATUS.put(key, task.getStatus());
      LAST_PERSISTED_PROGRESS.put(key, task.getProgress());
      if (prevStatus == DownloadTask.Status.DOWNLOADING && task.getStatus() == prevStatus
          && downloadTaskDao != null) {
        int progress = task.getProgress();
        DB_EXECUTOR.execute(() -> downloadTaskDao.updateProgress(key, progress));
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
    return TASKS.contains(task) && !task.jobStopped();
  }

  static synchronized void completeTask(DownloadTask task, Runnable commitMediaAndTask) {
    requireActive(task);
    // Earlier asynchronous progress snapshots must reach Room before the completion transaction.
    flush();
    commitMediaAndTask.run();
    task.releaseTransferData();
    task.setStatus(DownloadTask.Status.COMPLETED);
    task.setProgress(100);
    LAST_PERSISTED_STATUS.put(task.getKey(), task.getStatus());
    LAST_PERSISTED_PROGRESS.put(task.getKey(), task.getProgress());
    notifyListeners();
  }

  public static synchronized void retryTask(DownloadTask task) {
    if (task == null) {
      return;
    }
    for (DownloadTask existing : TASKS) {
      if (existing.getKey().equals(task.getKey())) {
        if (existing.getStatus() != DownloadTask.Status.FAILED) return;
        existing.setStatus(DownloadTask.Status.QUEUED);
        existing.markEnqueued();
        existing.setProgress(0);
        existing.setRetries(existing.getRetries() + 1);
        persistTaskAsync(existing);
        notifyListeners();
        DownloadJob.schedule(app);
        DownloadService.startFromApp(app);
        return;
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

  private static void removeMatchingTasks(Predicate<String> matches) {
    List<String> removedTaskKeys = new ArrayList<>();
    boolean cancelRunning = false;
    Iterator<DownloadTask> iterator = TASKS.iterator();
    while (iterator.hasNext()) {
      DownloadTask existing = iterator.next();
      if (!matches.test(existing.getResourceKey())) {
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
      deletePersistedTaskAsync(taskKey);
      if (app != null) DB_EXECUTOR.execute(() -> new DownloadStaging(app, taskKey).remove());
    }

    if (!removedTaskKeys.isEmpty()) {
      notifyListeners();
    }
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
  }

  private static void notifyListeners() {
    if (LISTENERS.isEmpty()) return;
    List<DownloadTask> snapshot = copyTasks(TASKS);
    List<Listener> listeners = new ArrayList<>(LISTENERS);
    for (Listener listener : listeners) {
      dispatchQueueChanged(listener, snapshot);
    }
  }

  private static void notifyProgress() {
    if (LISTENERS.isEmpty() || progressPending) return;
    if (progressHandler == null) {
      notifyListeners();
      return;
    }
    progressPending = true;
    progressHandler.postDelayed(() -> {
      synchronized (DownloadQueue.class) {
        progressPending = false;
        notifyListeners();
      }
    }, 100);
  }

  private static void dispatchQueueChanged(Listener listener, List<DownloadTask> snapshot) {
    listenerExecutor.execute(() -> listener.onQueueChanged(snapshot));
  }

  private static void restorePersistedTasks() {
    if (downloadTaskDao == null) {
      return;
    }

    List<DownloadTaskEntity> rows = downloadTaskDao.getAll();
    Set<String> interrupted = new HashSet<>();
    for (DownloadTaskEntity row : rows) {
      if ("DOWNLOADING".equals(row.status)) interrupted.add(row.taskKey);
    }
    RestorePlan plan = buildRestorePlan(rows);
    if (app != null) DownloadStaging.prune(app, AppDatabase.getDatabase(app).resourceDao(), plan.tasks().stream()
        .filter(task -> task.getStatus() != DownloadTask.Status.COMPLETED)
        .map(DownloadTask::getKey).collect(java.util.stream.Collectors.toSet()));
    for (DownloadTask task : plan.tasks()) {
      if (interrupted.contains(task.getKey())) persistTask(task);
    }
    for (String obsoleteTaskKey : plan.obsoleteTaskKeys()) {
      deletePersistedTask(obsoleteTaskKey);
    }
    for (String invalidTaskKey : plan.invalidTaskKeys()) {
      deletePersistedTask(invalidTaskKey);
    }
    synchronized (DownloadQueue.class) {
      clearInMemoryQueue();
      TASKS.addAll(plan.tasks());
      notifyListeners();
    }
  }

  private static void persistTask(DownloadTask task) {
    if (downloadTaskDao == null || task == null) {
      return;
    }
    downloadTaskDao.upsert(DownloadTaskEntity.fromTask(task));
  }

  private static void persistTaskAsync(DownloadTask task) {
    if (task == null) {
      return;
    }
    DownloadTask snapshot = task.copy();
    DB_EXECUTOR.execute(() -> persistTask(snapshot));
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
    DB_EXECUTOR.execute(() -> deletePersistedTask(taskKey));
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
    Future<?> future = DB_EXECUTOR.submit(restoreTask);
    try {
      future.get();
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return clearFailedRestore();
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
