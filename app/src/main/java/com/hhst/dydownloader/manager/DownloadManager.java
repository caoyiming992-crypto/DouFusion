package com.hhst.dydownloader.manager;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.util.Log;
import com.hhst.dydownloader.AppPrefs;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.fusion.BridgeRequest;
import com.hhst.dydownloader.fusion.DownloadNotices;
import com.hhst.dydownloader.fusion.DownloadJob;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.util.LinkedHashMap;
import java.util.Map;
import com.hhst.dydownloader.R;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.DouyinMediaUrls;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.downloader.HttpDownloader;
import com.hhst.dydownloader.downloader.PlatformRequestContexts;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.util.MotionPhotoWriter;
import com.hhst.dydownloader.util.StoragePathUtils;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;

public class DownloadManager {
  private static final String TAG = "DownloadManager";
  private static volatile DownloadManager instance;
  private final Context context;
  private final AppDatabase database;
  private final OkHttpClient httpClient;
  private final OkHttpClient hookClient;
  private final MediaDns mediaDns;
  private final ResourceDao resourceDao;
  private final DownloadPayloadFactory payloadFactory = new DownloadPayloadFactory();
  private final DownloadStorage downloadStorage;
  private volatile HttpDownloader activeDownload;
  // Both service and job drain on the same serial worker. Never hold a task or its media here.
  private long unvalidatedUntil;

  private DownloadManager(Context context) {
    this.context = context.getApplicationContext();
    this.database = AppDatabase.getDatabase(this.context);
    this.resourceDao = database.resourceDao();
    this.downloadStorage = new DownloadStorage(this.context);
    Dispatcher dispatcher = new Dispatcher();
    dispatcher.setMaxRequests(16);
    dispatcher.setMaxRequestsPerHost(8);
    this.httpClient =
        new OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .eventListenerFactory(call -> {
              var trace = call.request().tag(okhttp3.EventListener.Factory.class);
              return trace == null ? okhttp3.EventListener.NONE : trace.create(call);
            })
            .connectionPool(new ConnectionPool(8, 5, TimeUnit.MINUTES))
            .followRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addNetworkInterceptor(chain -> {
              okhttp3.Request request = chain.request();
              var scope = request.tag(com.hhst.dydownloader.downloader.PlatformRequestContext.class);
              if (request.header("Cookie") != null
                  && (scope == null || !scope.shouldAttachCookie(request.url().toString()))) {
                request = request.newBuilder().removeHeader("Cookie").build();
              }
              return com.hhst.dydownloader.downloader.MediaReadTimeout.observe(chain, chain.proceed(request));
            })
            .build();
    this.mediaDns = new MediaDns(this.context);
    this.hookClient = httpClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .dns(mediaDns)
        .addInterceptor(chain -> {
          okhttp3.Request request = chain.request();
          for (int redirect = 0; redirect <= 5; redirect++) {
            if (!BridgeRequest.isMediaUrl(request.url().toString(), redirect > 0)) {
              throw new IOException("不支持的抖音媒体来源 " + request.url().host());
            }
            if (DouyinMediaUrls.hasWatermark(request.url().toString())) {
              throw new IOException("来源指向带水印的媒体");
            }
            okhttp3.Response response = chain.proceed(request);
            if (!response.isRedirect()) return response;
            String location = response.header("Location");
            okhttp3.HttpUrl next = location == null ? null : request.url().resolve(location);
            response.close();
            if (next == null) throw new IOException("Invalid media redirect");
            if (next.scheme().equals("http") && next.port() == 80) {
              next = next.newBuilder().scheme("https").port(443).build();
            }
            request = request.newBuilder().url(next).build();
          }
          throw new IOException("Too many media redirects");
        }).build();
  }

  public static synchronized void init(Context context) {
    if (instance == null) {
      instance = new DownloadManager(context);
    }
  }

  public static synchronized DownloadManager getInstance() {
    if (instance == null) {
      throw new IllegalStateException("DownloadManager not initialized");
    }
    return instance;
  }

  /** Let media analysis yield before the asynchronous DOWNLOADING write reaches Room. */
  public static boolean transferring() {
    var owner = instance;
    return owner != null && owner.activeDownload != null;
  }

  public static synchronized void cancelNetwork() {
    if (instance == null) return;
    var download = instance.activeDownload;
    if (download != null) {
      download.cancel();
      instance.mediaDns.cancelPending();
    }
  }

  public boolean runScheduled(AtomicBoolean stopped, long serviceMs) {
    while (!stopped.get()) {
      DownloadTask task = DownloadQueue.nextForWorker();
      if (task == null) return true;
      if (unvalidatedUntil != 0) {
        if (android.os.SystemClock.elapsedRealtime() < unvalidatedUntil && !hasValidatedNetwork()) {
          return false;
        }
        unvalidatedUntil = 0;
      }
      task.setJobStopped(stopped::get);
      if (!downloadTask(task, serviceMs)) return false;
      serviceMs = 0;
    }
    return false;
  }

  private boolean downloadTask(DownloadTask task, long serviceMs) {
    var timings = new DownloadTimings(task, serviceMs);
    String previousError = task.getError();
    task.setStatus(DownloadTask.Status.DOWNLOADING);
    task.setProgress(0);
    task.setError(null);
    DownloadQueue.updateTask(task);
    long noticeBegin = android.os.SystemClock.elapsedRealtime();
    DownloadNotices.post(context, task);
    timings.initialNoticeMs = android.os.SystemClock.elapsedRealtime() - noticeBegin;

    final ResourceItem item = task.getResourceItem();
    final BridgeRequest hook = task.getHookRequest();
    var staging = new DownloadStaging(context, task.getKey());
    final Publication publication = new Publication(task, timings, staging);
    File copyPlan = null;
    boolean reserved = false;
    try {
      DownloadQueue.requireActive(task);
      if (item == null) throw new IOException("Empty task");
      String cookie = hook == null ? AppPrefs.getCookie(context, item.platform()) : "";
      long resolveBegin = android.os.SystemClock.elapsedRealtime();
      boolean refresh = hook == null && expiredAddress(previousError)
          && SourceKeyUtils.baseOf(item.sourceKey()).matches("(?:DOUYIN:|TIKTOK:)?[0-9]{1,24}");
      var parsedProfile = task.takeParsedProfile(resolveBegin);
      DownloadPayload payload = hook == null
          ? payloadFactory.build(cookie, item, refresh, parsedProfile) : hookPayload(hook);
      timings.resolveMs = android.os.SystemClock.elapsedRealtime() - resolveBegin;
      DownloadQueue.requireActive(task);

      String relativeDir = resolveDownloadRelativeDir(item);
      String baseName = buildFileBaseName(payload.profile(), item) + "_"
          + Long.toUnsignedString(java.util.concurrent.ThreadLocalRandom.current().nextLong());
      HttpDownloader httpDownloader = new HttpDownloader(hook == null ? httpClient : hookClient,
          PlatformRequestContexts.forPlatform(item.platform(), cookie), timings::observe, timings::listener);
      httpDownloader.enableConcurrentInspection(payload.imagePost() ? payload.urls().size() : 0, timings.parallelProbeNanos::add);
      publication.transfer = httpDownloader;
      mediaDns.beginTask();
      activeDownload = httpDownloader;
      DownloadQueue.requireActive(task);

      List<DownloadedAsset> assets = payload.imagePost()
          ? downloadImages(httpDownloader, staging, relativeDir, baseName, payload, task, publication)
          : downloadVideo(httpDownloader, staging, relativeDir, baseName, payload, task, publication);

      publication.copies.close();
      if (assets.isEmpty()) throw new IOException("No media files were saved");
      Map<String, AssetDetails> details = publication.details();
      var replaced = new java.util.LinkedHashSet<String>();
      var previous = new LinkedHashMap<String, String>();
      boolean keep = BridgeSettings.prefs(context).getBoolean("keepOriginals", false);
      if (keep) {
        try {
          copyPlan = com.hhst.dydownloader.util.LibraryOriginals.store(context).checkpoint(
              details.entrySet().stream().map(e -> {
                var asset = e.getValue();
                return new com.hhst.dydownloader.util.OriginalStore.Pending(e.getKey(), asset.bytes(),
                    asset.video(), asset.staged() == null ? "" : asset.staged().getAbsolutePath());
              }).toList(), publication.copyEpoch);
        } catch (IOException unavailable) {
          BridgeSettings.prefs(context).edit().putString("copyWarning", "副本恢复记录写入失败，请检查存储空间。").apply();
        }
      }
      reserved = com.hhst.dydownloader.library.AnalysisJob.reserve(context, database);
      long databaseBegin = android.os.SystemClock.elapsedRealtime();
      DownloadQueue.completeTask(task, () -> {
        saveWorkToHome(task, payload.profile(), assets, payload.imagePost(), hook, details, replaced, previous);
        publication.committed = true;
        staging.finishPublication();
      });
      timings.committedAtMs = android.os.SystemClock.elapsedRealtime();
      timings.databaseMs = timings.committedAtMs - databaseBegin;
      long retention = System.nanoTime();
      if (!replaced.isEmpty()) replaced.removeIf(resourceDao::hasDownloadReference);
      if (publication.keepCopies(details, previous, replaced, keep, copyPlan) && copyPlan != null) {
        com.hhst.dydownloader.util.LibraryOriginals.store(context).finish(copyPlan);
      }
      long retained = System.nanoTime() - retention;
      timings.retainNanos.add(retained);
      if (!replaced.isEmpty() && !StorageReferenceUtils.deleteOwnedFiles(context, new ArrayList<>(replaced))) {
        BridgeSettings.prefs(context).edit().putString("copyWarning", "新文件已保存，部分旧文件无法确认归属，未清理。").apply();
      }
      recordCompletion(task, timings);
    } catch (CancellationException ignored) {
      if (!publication.committed) resetAfterStop(task);
    } catch (Exception failure) {
      if (publication.committed) {
        // Room and the public URIs are authoritative even if retention or notification failed.
        Log.e(TAG, "Post-commit step failed: " + failure.getClass().getSimpleName());
        BridgeSettings.prefs(context).edit().putString("copyWarning",
            "原件已保存，后续处理未完成。请检查已保留原件及下载记录。").apply();
      } else if (!DownloadQueue.isActive(task)) {
        resetAfterStop(task);
      } else if (TransferFailure.isNetworkError(failure) && !hasValidatedNetwork()) {
        // Coalesce a second wake already queued by the other transport. A validated
        // network can proceed immediately, and the system retry remains independent.
        unvalidatedUntil = android.os.SystemClock.elapsedRealtime() + 10_000L;
        task.setError(previousError);
        resetAfterStop(task);
        // Leave the current wake unfinished. JobScheduler owns retry backoff.
        return false;
      } else {
        Log.e(TAG, "Transfer failed: " + failure.getClass().getSimpleName());
        task.setStatus(DownloadTask.Status.FAILED);
        String message = getCompactErrorMessage(failure);
        if (expiredAddress(message)) {
          message += hook != null
              ? "\n媒体地址可能已过期。请在抖音重新打开原作品并点击保存。"
              : "\n媒体地址可能已过期。重试会尝试重新解析原作品。";
        }
        task.setError(message);
        DownloadQueue.updateTask(task);
        recordCompletion(task, timings);
      }
    } finally {
      activeDownload = null;
      com.hhst.dydownloader.library.AnalysisJob.transferred(context, reserved, publication.committed);
      if (!publication.committed && copyPlan != null) {
        com.hhst.dydownloader.util.LibraryOriginals.store(context).finish(copyPlan);
      }
      if (!publication.committed) {
        publication.copies.close();
        publication.rollback();
      } else {
        DownloadQueue.releaseCompleted(task);
        var previews=new java.util.HashMap<String,File>();
        publication.details().forEach((ref,asset)->previews.put(ref,asset.staged()));
        com.hhst.dydownloader.library.PreviewJob.saved(context,previews);
        staging.remove();
      }
      if (task.getStatus() != DownloadTask.Status.COMPLETED
          && task.getStatus() != DownloadTask.Status.FAILED) DownloadNotices.remove(context, task);
    }
    return true;
  }

  private void recordCompletion(DownloadTask task, DownloadTimings timings) {
    long noticeBegin = android.os.SystemClock.elapsedRealtime();
    DownloadNotices.post(context, task);
    timings.finalNoticeMs = android.os.SystemClock.elapsedRealtime() - noticeBegin;
    timings.save(context, task);
  }

  static boolean expiredAddress(String error) {
    return error != null && (error.contains("Download failed: 403")
        || error.contains("Download failed: 404") || error.contains("Download failed: 410"));
  }

  private boolean hasValidatedNetwork() {
    var connectivity = context.getSystemService(ConnectivityManager.class);
    var network = connectivity.getActiveNetwork();
    var capabilities = network == null ? null : connectivity.getNetworkCapabilities(network);
    return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
  }

  private void resetAfterStop(DownloadTask task) {
    task.setProgress(0);
    task.setStatus(DownloadTask.Status.QUEUED);
    DownloadQueue.updateTask(task);
  }

  private DownloadPayload hookPayload(BridgeRequest hook) {
    List<String> urls = new ArrayList<>();
    List<String> covers = new ArrayList<>();
    List<MediaType> types = new ArrayList<>();
    for (BridgeRequest.Asset asset : hook.assets()) {
      urls.add(asset.kind().equals("image") ? asset.url()
          : com.xposed.douyinhelper.util.UrlParser.INSTANCE.rewritePlayPath(asset.url()));
      covers.add(asset.still());
      types.add(asset.kind().equals("image") ? MediaType.IMAGE : MediaType.VIDEO);
    }
    return new DownloadPayload(null, urls, !hook.isVideo(), types, covers);
  }

  private String getCompactErrorMessage(Exception e) {
    String message =
        e.getMessage() != null
            ? e.getMessage()
            : context.getString(R.string.download_error_unknown);
    if (e instanceof TransferFailure) return cleanFailureText(message);
    String className = e.getClass().getSimpleName();

    for (Throwable cause = e.getCause(); cause != null && cause.getMessage() != null;
        cause = cause.getCause()) {
      message += " · " + cause.getMessage();
    }

    return cleanFailureText(className + ": " + message);
  }

  private static String cleanFailureText(String message) {
    return message.replaceAll("(?i)https?://[^\\s]+", "[媒体地址]");
  }

  @FunctionalInterface
  interface IndexedTask<T> {
    T run(int index) throws IOException;
  }

  private record IndexedResult<T>(int index, T value) {}

  static <T> List<T> runIndexedTasks(int count, ExecutorService pool, IndexedTask<T> worker)
      throws IOException {
    return runIndexedTasks(count, pool, false, worker);
  }

  static <T> List<T> runIndexedTasks(int count, ExecutorService pool, boolean leadWithStills,
      IndexedTask<T> worker) throws IOException {
    return runIndexedTasks(count, pool, i -> leadWithStills && count >= 6 && i < 6
        ? (i < 3 ? 2 * i + 1 : 2 * (i - 3)) : i, worker);
  }

  private static <T> List<T> runIndexedTasks(int count, ExecutorService pool,
      java.util.function.IntUnaryOperator order, IndexedTask<T> worker) throws IOException {
    if (count <= 0) {
      return List.of();
    }
    if (count == 1 || pool == null) {
      ArrayList<T> results = new ArrayList<>(count);
      for (int i = 0; i < count; i++) {
        results.add(worker.run(i));
      }
      return results;
    }
    var completed = new ExecutorCompletionService<IndexedResult<T>>(pool);
    var futures = new ArrayList<Future<IndexedResult<T>>>(count);
    var results = new ArrayList<T>(java.util.Collections.nCopies(count, null));
    boolean success = false;
    try {
      for (int i = 0; i < count; i++) {
        final int index = order.applyAsInt(i);
        futures.add(completed.submit(() -> new IndexedResult<>(index, worker.run(index))));
      }
      for (int i = 0; i < count; i++) {
        var result = completed.take().get();
        results.set(result.index(), result.value());
      }
      success = true;
      return results;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CancellationException("Download interrupted");
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof CancellationException cancellation) {
        throw cancellation;
      }
      if (cause instanceof IOException ioException) {
        throw ioException;
      }
      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }
      throw new IOException("Parallel asset download failed", cause);
    } finally {
      if (!success) for (var future : futures) future.cancel(true);
    }
  }

  private record CheckedImage(File file, com.hhst.dydownloader.util.LocalImage.Details metadata) {}
  private record CheckedVideo(File file, String mime,
      com.hhst.dydownloader.downloader.PlayableVideo.Dimensions dimensions) {}
  private record AlbumOutcome(DownloadedAsset asset, IOException error) {}

  private List<DownloadedAsset> downloadImages(
      HttpDownloader downloader, DownloadStaging staging,
      String relativeDir, String baseName, DownloadPayload payload, DownloadTask task,
      Publication publication) throws IOException {
    // A plain single still has no pairing, worker pool or aggregate progress.
    if (payload.urls().size() == 1 && payload.mediaTypeAt(0) != MediaType.VIDEO) {
      try {
        var image = fetchImage(downloader, staging, task, 0, "image", payload.urls().get(0),
            value -> { if (value > task.getProgress()) updateProgress(task, value); }, publication, relativeDir, baseName + "_01.jpg");
        return List.of(new DownloadedAsset(MediaType.IMAGE,
            publication.image(image, relativeDir, baseName + "_01.jpg"), false));
      } catch (IOException failure) {
        DownloadQueue.requireActive(task);
        throw new TransferFailure("图集第 1 项保存失败 · " + getCompactErrorMessage(failure),
            List.of(failure));
      }
    }
    var parts = payload.transferParts();
    var progress = new AlbumProgress(parts.size(), value -> updateProgress(task, value));
    // Only slides with a distinct cover have a paired motion resource.
    int slots = parts.size() > payload.urls().size() ? payload.urls().size() : 0;
    var pairs = new ArrayList<SingleLive<CheckedImage>>(slots);
    for (int i = 0; i < slots; i++) {
      pairs.add(payload.coverUrlAt(i).isEmpty() ? null : new SingleLive<>());
    }
    var motionFiles = slots == 0 ? null : new SavedMotion[slots];
    var stillFiles = slots == 0 ? null : new String[slots];
    int workers = Math.min(parts.size(), BridgeSettings.concurrency(context));
    var pipeline = new AlbumPipeline(workers, parts.size());
    publication.pipeline = pipeline;
    try {
      boolean leadWithStills = workers == 4 && parts.size() == 2 * payload.urls().size();
      IndexedTask<AlbumOutcome> worker = partIndex -> {
        DownloadQueue.requireActive(task);
        var part = parts.get(partIndex);
        int index = part.slide();
        String name = StoragePathUtils.albumBase(baseName, index);
        java.util.function.IntConsumer onProgress = p -> progress.update(partIndex, p);
        try {
          if (payload.mediaTypeAt(index) != MediaType.VIDEO) {
            CheckedImage image = fetchImage(downloader, staging, task, index, "image",
                payload.urls().get(index), onProgress, publication, relativeDir, name + ".jpg");
            return new AlbumOutcome(new DownloadedAsset(MediaType.IMAGE,
                publication.image(image, relativeDir, name + ".jpg"), false), null);
          }
          String cover = payload.coverUrlAt(index);
          var pair = slots > 0 ? pairs.get(index) : null;
          if (part.still()) {
            var still = fetchImage(downloader, staging, task, index, "still", cover, onProgress, publication,
                relativeDir, name + "_original.jpg");
            if (pair != null) {
              pair.still = still;
              publication.packWhenReady(pair, relativeDir, name);
            }
            stillFiles[index] = publication.image(still, relativeDir, name + "_original.jpg");
          } else {
            if (cover.isEmpty()) {
              throw new IOException("缺少对应的实况静态原图");
            }
            CheckedVideo motion = downloadMotionClip(downloader, staging, index, payload.urls().get(index),
                task, onProgress, publication, relativeDir, name + "_motion.mp4");
            motionFiles[index] = saveMotion(motion, relativeDir, name, publication, pair);
          }
          return new AlbumOutcome(null, null);
        } catch (IOException failed) {
          DownloadQueue.requireActive(task);
          return new AlbumOutcome(null, new IOException(
              "图集第 " + (index + 1) + " 项" + (part.still() ? "静态原图" : "") + "保存失败", failed));
        }
      };
      // Give the longest dependency chain (still + clip -> pack -> publish)
      // the first slots. The result array remains in the original slide order.
      var outcomes = slots > 0 && parts.size() < 2 * slots && workers < parts.size()
          ? runIndexedTasks(parts.size(), pipeline.executor(),
              AlbumPipeline.pairsFirst(parts.size(), workers, i -> parts.get(i).still()), worker)
          : runIndexedTasks(parts.size(), pipeline.executor(), leadWithStills, worker);

      var failures = new ArrayList<IOException>();
      for (var result : outcomes) {
        if (result.error() != null) failures.add(result.error());
      }
      if (!failures.isEmpty()) {
        var detail = new StringBuilder("有 ").append(failures.size()).append(" 个资源失败。");
        if (failures.size() < parts.size()) detail.append("已完成的资源将在重试时复用。");
        for (IOException error : failures) {
          detail.append("\n").append(getCompactErrorMessage(error));
        }
        throw new TransferFailure(detail.toString(), failures);
      }
      var assets = new ArrayList<DownloadedAsset>(payload.urls().size());
      for (int i = 0; i < parts.size(); i++) {
        var part = parts.get(i);
        if (part.still()) continue;
        int index = part.slide();
        var asset = outcomes.get(i).asset();
        if (asset != null) {
          assets.add(asset);
          continue;
        }
        var pair = pairs.get(index);
        var still = stillFiles[index];
        var video = motionFiles[index];
        String packed;
        try {
          packed = pair.await();
        } catch (IOException failure) {
          throw new IOException("图集第 " + (index + 1) + " 项实况保存失败", failure);
        }
        if (packed == null && video.pack()) throw new IOException("实况静态原图和动态原件未配对");
        assets.add(liveAsset(packed == null ? "" : packed, still, video.uri()));
      }
      return assets;
    } catch (IOException | RuntimeException failure) {
      downloader.cancel();
      throw failure;
    } finally {
      pipeline.finish();
    }
  }

  private CheckedImage fetchImage(HttpDownloader downloader, DownloadStaging staging,
      DownloadTask task, int index, String role, String primary, java.util.function.IntConsumer progress,
      Publication publication, String relative, String filename) throws IOException {
    var sources = new java.util.LinkedHashSet<String>();
    sources.add(primary);
    if (task.getHookRequest() != null) sources.addAll(task.getHookRequest().assets().get(index).stillMirrors());
    String slot = index + "-" + role;
    IOException last = null;
    for (String source : staging.preferStaged(slot, sources)) {
      File file = staging.asset(slot, source);
      DownloadQueue.requireActive(task);
      try {
        publication.fetch(downloader, source, file, progress, HttpDownloader.ExpectedContent.IMAGE,
            relative, filename);
        return publication.checkImage(file);
      } catch (IOException failed) {
        publication.copies.discard(file, failed);
        last = TransferFailure.combine(last, failed);
      }
    }
    throw last;
  }

  private record SavedMotion(String uri, boolean pack) {}

  private SavedMotion saveMotion(CheckedVideo motion, String relative, String name,
      Publication publication, SingleLive<CheckedImage> pair) throws IOException {
    var dimensions = motion.dimensions();
    boolean pack = dimensions != null && BridgeSettings.motionPhoto(context);
    if (pair != null && pack) {
      pair.clip = motion.file();
      publication.packWhenReady(pair, relative, name);
    }
    String uri = publication.storeVideo(motion, relative, name + "_motion.mp4");
    return new SavedMotion(uri, pack);
  }

  private static DownloadedAsset liveAsset(String packed, String still, String motion) {
    return packed.isEmpty()
        ? new DownloadedAsset(MediaType.IMAGE, still, true, "", motion)
        : new DownloadedAsset(MediaType.IMAGE, packed, true, still, motion);
  }

  private CheckedVideo downloadMotionClip(HttpDownloader downloader, DownloadStaging staging, int index,
      String primary, DownloadTask task, java.util.function.IntConsumer progress,
      Publication publication, String relative, String filename) throws IOException {
    var sources = new java.util.LinkedHashSet<String>();
    sources.add(primary);
    if (task.getHookRequest() != null) {
      for (String mirror : task.getHookRequest().assets().get(index).motionMirrors()) {
        sources.add(com.xposed.douyinhelper.util.UrlParser.INSTANCE.rewritePlayPath(mirror));
      }
    }
    String slot = index + "-motion";
    IOException last = null;
    for (String source : staging.preferStaged(slot, sources)) {
      DownloadQueue.requireActive(task);
      File file = staging.asset(slot, source);
      try {
        boolean allowRaw = task.getHookRequest() == null;
        publication.fetch(downloader, source, file, progress, allowRaw
            ? HttpDownloader.ExpectedContent.VIDEO : HttpDownloader.ExpectedContent.PLAYABLE_VIDEO,
            relative, filename);
        try {
          return publication.verifyVideo(file, allowRaw);
        } catch (IOException unreadable) {
          deleteQuietly(file);
          throw unreadable;
        }
      } catch (IOException failure) {
        publication.copies.discard(file, failure);
        last = TransferFailure.combine(last, failure);
      }
    }
    throw last;
  }

  private static void deleteQuietly(File file) {
    if (file != null && file.exists()) {
      file.delete();
    }
  }

  private List<DownloadedAsset> downloadVideo(
      HttpDownloader downloader, DownloadStaging staging, String relativeDir, String baseName,
      DownloadPayload payload, DownloadTask task, Publication publication) throws IOException {
    var candidates = new ArrayList<>(new java.util.LinkedHashSet<>(payload.urls()));
    candidates.removeIf(url -> url == null || url.isBlank());
    IOException last = null;
    for (String url : candidates) {
      DownloadQueue.requireActive(task);
      File file = staging.asset("video", url);
      CheckedVideo video;
      try {
        publication.fetch(downloader, url, file, p -> updateProgress(task, p),
            HttpDownloader.ExpectedContent.PLAYABLE_VIDEO, relativeDir, baseName + ".mp4");
        video = publication.verifyVideo(file, false);
      } catch (IOException failure) {
        publication.copies.discard(file, failure);
        deleteQuietly(file);
        last = TransferFailure.combine(last, failure);
        continue;
      }
      String mediaReference = publication.storeVideo(video, relativeDir, baseName + ".mp4");
      return List.of(new DownloadedAsset(MediaType.VIDEO, mediaReference, false));
    }
    if (last != null) throw last;
    throw new IOException("All video candidates failed");
  }

  static String resolveAuthorNickname(AwemeProfile profile, ResourceItem item) {
    if (profile != null && profile.authorNickname() != null && !profile.authorNickname().isBlank()) {
      return profile.authorNickname().trim();
    }
    return item == null ? "" : item.authorNickname().trim();
  }

  static String resolveAuthorSecUserId(AwemeProfile profile, ResourceItem item) {
    if (profile != null
        && profile.authorSecUserId() != null
        && !profile.authorSecUserId().isBlank()) {
      return profile.authorSecUserId().trim();
    }
    return item == null ? "" : item.authorSecUserId().trim();
  }

  private void updateProgress(DownloadTask task, int progress) {
    DownloadQueue.requireActive(task);
    int clamped = Math.min(99, Math.max(0, progress));
    if (task.getProgress() != clamped) {
      task.setProgress(clamped);
      DownloadQueue.updateTask(task);
      DownloadNotices.post(context, task);
    }
  }

  private String buildFileBaseName(AwemeProfile profile, ResourceItem item) {
    String genericName = context.getString(R.string.generic_media_name);
    String desc = item != null && item.text() != null ? item.text().trim() : "";
    if (desc.isEmpty() && item != null && item.sourceKey() != null) {
      desc = item.sourceKey().trim();
    }
    long createTime =
        profile != null && profile.createTime() > 0
            ? profile.createTime() * 1000L
            : item != null ? item.createTime() : 0L;
    String template = AppPrefs.getFileNameTemplate(context);
    String expanded =
        StoragePathUtils.expandFileNameTemplate(
            template,
            template != null && template.contains("{author}") ? resolveAuthorNickname(profile, item) : "",
            desc,
            template != null && template.contains("{date}")
                ? new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(createTime)) : "",
            template != null && template.contains("{id}")
                ? SourceKeyUtils.baseOf(item != null ? item.sourceKey() : "") : "");
    String normalized = StoragePathUtils.sanitizeSegment(expanded, genericName);
    if (normalized.isEmpty()) {
      normalized = genericName;
    }

    // 同名作品依靠来源哈希后缀保持文件名唯一
    if (item != null && item.sourceKey() != null && !item.sourceKey().isBlank()) {
      normalized = normalized + "_" + StoragePathUtils.stableToken(item.sourceKey());
    }

    return normalized;
  }

  private String resolveDownloadRelativeDir(ResourceItem item) {
    if (item == null) {
      return "";
    }
    if (item.storageDir() != null && !item.storageDir().isBlank()) {
      return item.storageDir().trim();
    }
    return BridgeSettings.folder(context);
  }

  private void saveWorkToHome(
      DownloadTask task, AwemeProfile profile, List<DownloadedAsset> assets, boolean imagePost,
      BridgeRequest hook, Map<String, AssetDetails> details, java.util.Set<String> replaced,
      Map<String, String> previous) {
    ResourceItem item = task.getResourceItem();
    database.runInTransaction(
        () -> {
          Platform platform = resolvePlatform(item, profile);
          long now = System.currentTimeMillis();
          int leaf = imagePost ? SourceKeyUtils.imageLeafIndex(item.sourceKey()) : -1;
          boolean isSingleImageLeaf = leaf >= 0;
          boolean isVideoCoverLeaf = isVideoCover(item.sourceKey());
          String normalizedSourceKey = SourceKeyUtils.baseOf(item.sourceKey());
          if (normalizedSourceKey.isBlank() && item.sourceKey() != null) {
            normalizedSourceKey = item.sourceKey().trim();
          }
          String title =
              profile != null && profile.desc() != null && !profile.desc().isBlank()
                  ? profile.desc().trim()
                  : deriveRootTitle(item);
          CardType rootType = normalizeRootType(item.type());
          String thumb =
              profile != null && profile.thumbnailUrl() != null && !profile.thumbnailUrl().isBlank()
                  ? profile.thumbnailUrl()
                  : item.thumbnailUrl();
          String authorNickname = resolveAuthorNickname(profile, item);
          String authorSecUserId = resolveAuthorSecUserId(profile, item);
          int expectedChildren =
              imagePost
                      && profile != null
                      && profile.thumbnailUrls() != null
                      && !profile.thumbnailUrls().isEmpty()
                  ? Math.max(profile.thumbnailUrls().size(), countExpectedChildren(assets))
                  : countExpectedChildren(assets);

          ResourceEntity root = null;
          if (!normalizedSourceKey.isBlank()) {
            root = resourceDao.getBySourceKey(platform, normalizedSourceKey);
          }
          boolean replacing = root != null;
          String previousRootReference = replacing ? root.downloadPath : null;
          long rootId;
          if (root == null) {
            root =
                new ResourceEntity(
                    platform,
                    0,
                    rootType.getIconResId(),
                    title,
                    rootType,
                    now,
                    expectedChildren,
                    false);
            root.thumbnailUrl = thumb;
            root.sourceKey = normalizedSourceKey;
            root.downloadPath = assets.get(0).mediaReference();
            root.authorNickname = authorNickname;
            root.authorSecUserId = authorSecUserId;
            rootId = resourceDao.insert(root);
            root.id = rootId;
          } else {
            rootId = root.id;
            root.platform = platform;
            root.text = title;
            root.type = rootType;
            root.imageResId = rootType.getIconResId();
            root.childrenNum = Math.max(root.childrenNum, expectedChildren);
            root.createTime = now;
            root.thumbnailUrl = thumb;
            if (!authorNickname.isBlank()) {
              root.authorNickname = authorNickname;
            }
            if (!authorSecUserId.isBlank()) {
              root.authorSecUserId = authorSecUserId;
            }
            if (root.downloadPath == null || root.downloadPath.isBlank()) {
              root.downloadPath = assets.get(0).mediaReference();
            }
          }

          if (previousRootReference != null && !previousRootReference.isBlank()) {
            replaced.add(previousRootReference);
          }
          var oldSlots = new LinkedHashMap<String, String>();
          String leafKey = isSingleImageLeaf
              ? composeChildSourceKey(normalizedSourceKey, imageMarker(assets.get(0)), leaf + 1) : null;
          if (replacing) {
            var replacement = imagePost && !isVideoCoverLeaf
                ? new AlbumReplacement(normalizedSourceKey, leaf, assets.size(), i -> assets.get(i).livePhoto())
                : null;
            for (ResourceEntity old : resourceDao.getByParentId(rootId)) {
              if (old.downloadPath == null || old.downloadPath.isBlank()) continue;
              if (replacement != null && replacement.obsoletePrimary(old.sourceKey, leafKey)) {
                resourceDao.deleteById(old.id);
              }
              replaced.add(old.downloadPath);
              if (old.sourceKey != null) oldSlots.put(old.sourceKey, old.downloadPath);
            }
          }

          List<ResourceEntity> freshChildren = null;
          if (isSingleImageLeaf) {
            DownloadedAsset primaryAsset = assets.get(0);
            upsertSingleImageChild(
                rootId,
                platform,
                leafKey,
                thumb,
                primaryAsset.mediaReference(),
                primaryAsset.mediaType(),
                now);
            int index = leaf + 1;
            if (primaryAsset.livePhoto()) {
              upsertOriginal(rootId, platform, normalizedSourceKey, CardType.PHOTO,
                  index, primaryAsset.originalStill(), now);
              upsertOriginal(rootId, platform, normalizedSourceKey, CardType.VIDEO,
                  index, primaryAsset.originalMotion(), now);
            }
          } else if (imagePost && !isVideoCoverLeaf) {
            if (replacing) resourceDao.deleteByParentId(rootId);
            freshChildren = albumChildren(rootId, platform, normalizedSourceKey, assets, now);
          } else {
            CardType type = isVideoCoverLeaf ? CardType.PHOTO : CardType.VIDEO;
            ResourceEntity child = videoChild(rootId, platform, normalizedSourceKey, type, thumb,
                assets.get(0).mediaReference(), now, replacing);
            // A new parent cannot have other children. Insert the complete row once.
            if (!replacing) freshChildren = List.of(child);
            else if (child.id == 0) resourceDao.insert(child);
            else resourceDao.update(child);
          }

          var children = freshChildren != null ? freshChildren : resourceDao.getByParentId(rootId);
          syncRootAfterSave(root, rootType, title, thumb, assets.get(0).mediaReference(), now,
              imagePost && !isVideoCoverLeaf, children);
          root.origin = hook == null ? "link" : hook.commentId().isEmpty() ? "hook" : "comment";
          if (imagePost) root.origin += ":original";
          root.publishedAt = hook != null ? hook.publishedAt()
              : profile != null ? timestampMillis(profile.createTime()) : timestampMillis(item.createTime());
          root.firstDownloadedAt = root.firstDownloadedAt > 0
              ? root.firstDownloadedAt : now;
          if (hook != null) {
            if (!hook.avatar().isBlank()) root.avatar = hook.avatar();
            if (hook.authorId().equals(root.authorSecUserId) && !hook.publicId().isBlank()) {
              root.authorPublicId = hook.publicId();
            }
            root.mediaKind = hook.mediaKind();
          } else if (!imagePost || (isVideoCoverLeaf && children.stream().anyMatch(c -> c.type == CardType.VIDEO))) {
            root.mediaKind = "video";
          } else {
            boolean live = isSingleImageLeaf
                ? children.stream().anyMatch(c -> SourceKeyUtils.liveIndex(c.sourceKey) >= 0
                    || SourceKeyUtils.markerIndex(c.sourceKey, "#motion-original:") >= 0)
                : assets.stream().anyMatch(DownloadedAsset::livePhoto);
            root.mediaKind = root.childrenNum > 1 ? live ? "mixed" : "album" : live ? "live" : "image";
          }
          long size = 0L;
          replaced.remove(root.downloadPath);
          for (ResourceEntity child : children) {
            replaced.remove(child.downloadPath);
            AssetDetails meta = details.get(child.downloadPath);
            if (meta != null) {
              String old = oldSlots.get(child.sourceKey);
              if (old == null && oldSlots.isEmpty() && children.size() == 1) old = previousRootReference;
              if (old != null) previous.put(child.downloadPath, old);
              child.sizeBytes = meta.bytes();
              child.width = meta.width();
              child.height = meta.height();
              child.origin = root.origin;
              child.publishedAt = root.publishedAt;
              child.firstDownloadedAt = child.firstDownloadedAt > 0 ? child.firstDownloadedAt : now;
              if (freshChildren == null) resourceDao.update(child);
            }
            size += child.sizeBytes;
          }
          if (freshChildren != null) resourceDao.insertAlbumChildren(freshChildren);
          root.sizeBytes = size;
          AssetDetails primary = details.get(root.downloadPath);
          if (primary != null) {
            root.width = primary.width();
            root.height = primary.height();
          }
          resourceDao.update(root);
          // Re-downloading an older, never analysed root has no INSERT trigger.
          // Admit only this explicit save, never a metadata edit or a cancelled job.
          if (replacing) database.getOpenHelper().getWritableDatabase().execSQL(
              "INSERT OR IGNORE INTO df_inbox(work,device,cloud,target,origin) "
                  + "SELECT ?1,device,cloud,target,'新下载' FROM df_mode WHERE (device=1 OR cloud<>'') "
                  + "AND NOT EXISTS(SELECT 1 FROM ai_state WHERE work=?1)", new Object[]{rootId});
          DownloadTask finished = task.copy();
          finished.setStatus(DownloadTask.Status.COMPLETED);
          finished.setProgress(100);
          database.downloadTaskDao().upsert(com.hhst.dydownloader.db.DownloadTaskEntity.fromTask(finished));
        });
  }

  private void syncRootAfterSave(
      ResourceEntity root,
      CardType rootType,
      String title,
      String thumb,
      String fallbackPath,
      long now, boolean imagePost, List<ResourceEntity> children) {
    root.text = title;
    root.type = normalizeRootType(rootType);
    root.imageResId = root.type.getIconResId();
    root.createTime = now;
    if (thumb != null && !thumb.isBlank()) {
      root.thumbnailUrl = thumb;
    }
    root.childrenNum = Math.max(1, (int) children.stream().filter(child -> child.sourceKey == null
        || (!child.sourceKey.contains("#still-original:") && !child.sourceKey.contains("#motion-original:")
            && !child.sourceKey.endsWith("#cover"))).count());
    String preferredPath = imagePost ? fallbackPath : preferredRootPath(children);
    root.downloadPath =
        preferredPath.isBlank() ? (fallbackPath == null ? "" : fallbackPath) : preferredPath;
  }

  private String preferredRootPath(List<ResourceEntity> children) {
    for (ResourceEntity child : children) {
      if (child.type == CardType.VIDEO
          && child.downloadPath != null
          && !child.downloadPath.isBlank()) {
        return child.downloadPath;
      }
    }
    for (ResourceEntity child : children) {
      if (child.downloadPath != null && !child.downloadPath.isBlank()) {
        return child.downloadPath;
      }
    }
    return "";
  }

  private String deriveRootTitle(ResourceItem item) {
    String rawTitle = item != null && item.text() != null ? item.text().trim() : "";
    if (rawTitle.isEmpty()) {
      return context.getString(R.string.generic_work_title);
    }
    String sourceKey = item.sourceKey();
    if (sourceKey != null
        && (sourceKey.endsWith("#cover")
            || sourceKey.contains("#photo:")
            || sourceKey.contains("#live:"))) {
      int separatorIndex = rawTitle.lastIndexOf(" - ");
      if (separatorIndex > 0) {
        String strippedTitle = rawTitle.substring(0, separatorIndex).trim();
        if (!strippedTitle.isEmpty()) {
          return strippedTitle;
        }
      }
    }
    return rawTitle;
  }

  private boolean isVideoCover(String sourceKey) {
    return sourceKey != null && sourceKey.endsWith("#cover");
  }

  private ResourceEntity videoChild(
      long rootId,
      Platform platform,
      String rootSourceKey,
      CardType type,
      String thumb,
      String reference,
      long now, boolean replacing) {
    String safeRootSourceKey = rootSourceKey == null ? "" : rootSourceKey.trim();
    String sourceKey =
        safeRootSourceKey.isBlank()
            ? ""
            : safeRootSourceKey + (type == CardType.VIDEO ? "#video" : "#cover");
    ResourceEntity child = !replacing ? null : sourceKey.isBlank()
            ? resourceDao.getByParentId(rootId).stream()
                .filter(existing -> existing.type == type)
                .findFirst()
                .orElse(null)
            : resourceDao.getByParentIdAndSourceKey(rootId, platform, sourceKey);
    if (child == null) {
      child =
          new ResourceEntity(
              platform,
              rootId,
              type.getIconResId(),
              context.getString(
                  type == CardType.VIDEO ? R.string.download_child_video : R.string.download_child_cover),
              type,
              now,
              0,
              true);
      child.sourceKey = sourceKey;
    } else {
      child.platform = platform;
      child.createTime = now;
    }
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    return child;
  }

  private static String imageMarker(DownloadedAsset asset) {
    return asset.livePhoto() && !asset.originalStill().isBlank() ? "#live:" : "#photo:";
  }

  private List<ResourceEntity> albumChildren(
      long rootId,
      Platform platform,
      String rootSourceKey,
      List<DownloadedAsset> assets,
      long now) {
    var rows = new ArrayList<ResourceEntity>(assets.size());
    for (int i = 0; i < assets.size(); i++) {
      DownloadedAsset asset = assets.get(i);
      if (asset == null || asset.mediaReference().isBlank()) {
        continue;
      }
      int index = i + 1;
      CardType childType = asset.mediaType() == MediaType.VIDEO ? CardType.VIDEO : CardType.PHOTO;
      String marker = imageMarker(asset);
      rows.add(mediaChild(
          rootId,
          platform,
          childType,
          "",
          asset.mediaReference(),
          context.getString(R.string.download_child_photo, index),
          composeChildSourceKey(rootSourceKey, marker, index),
          now));
      if (!asset.originalStill().isBlank()) {
        rows.add(mediaChild(rootId, platform, CardType.PHOTO, "", asset.originalStill(),
            "实况原始静态图", composeChildSourceKey(rootSourceKey, "#still-original:", index), now));
      }
      if (!asset.originalMotion().isBlank()) {
        rows.add(mediaChild(rootId, platform, CardType.VIDEO, "", asset.originalMotion(),
            "实况原始动态片段", composeChildSourceKey(rootSourceKey, "#motion-original:", index), now));
      }
    }
    return rows;
  }

  private void upsertOriginal(long rootId, Platform platform, String rootKey, CardType type,
      int index, String path, long now) {
    boolean still = type == CardType.PHOTO;
    String key = composeChildSourceKey(rootKey, still ? "#still-original:" : "#motion-original:", index);
    ResourceEntity previous = resourceDao.getByParentIdAndSourceKey(rootId, platform, key);
    if (previous == null) {
      if (!path.isBlank()) resourceDao.insert(mediaChild(rootId, platform, type, "", path,
          still ? "实况原始静态图" : "实况原始动态片段", key, now));
    } else if (path.isBlank()) {
      resourceDao.deleteById(previous.id);
    } else {
      previous.downloadPath = path;
      previous.createTime = now;
      resourceDao.update(previous);
    }
  }

  private void upsertSingleImageChild(
      long rootId,
      Platform platform,
      String childSourceKey,
      String thumb,
      String reference,
      MediaType mediaType,
      long now) {
    String safeSourceKey = childSourceKey == null ? "" : childSourceKey;
    ResourceEntity child = resourceDao.getByParentIdAndSourceKey(rootId, platform, safeSourceKey);
    int photoNumber = Math.max(1, SourceKeyUtils.imageLeafIndex(childSourceKey) + 1);
    CardType childType = mediaType == MediaType.VIDEO ? CardType.VIDEO : CardType.PHOTO;
    if (child == null) {
      child =
          new ResourceEntity(
              platform,
              rootId,
              childType.getIconResId(),
              context.getString(R.string.download_child_photo, photoNumber),
              childType,
              now,
              0,
              true);
      child.sourceKey = safeSourceKey;
    } else {
      child.platform = platform;
      child.createTime = now;
      child.type = childType;
      child.imageResId = childType.getIconResId();
      child.text = context.getString(R.string.download_child_photo, photoNumber);
    }
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    if (child.id == 0) {
      resourceDao.insert(child);
    } else {
      resourceDao.update(child);
    }
  }

  private int countExpectedChildren(List<DownloadedAsset> assets) {
    if (assets == null || assets.isEmpty()) {
      return 0;
    }
    int count = 0;
    for (DownloadedAsset asset : assets) {
      if (asset != null && !asset.mediaReference().isBlank()) {
        count += 1;
      }
    }
    return Math.max(1, count);
  }

  private ResourceEntity mediaChild(
      long rootId,
      Platform platform,
      CardType type,
      String thumb,
      String reference,
      String text,
      String sourceKey,
      long now) {
    ResourceEntity child =
        new ResourceEntity(
            platform, rootId, type.getIconResId(), text, type, now, 0, true);
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    child.sourceKey = sourceKey;
    return child;
  }

  private String composeChildSourceKey(String rootSourceKey, String marker, int number) {
    if (rootSourceKey == null || rootSourceKey.isBlank()) {
      return "";
    }
    return rootSourceKey + marker + number;
  }

  private CardType normalizeRootType(CardType type) {
    return type == CardType.COLLECTION ? CardType.COLLECTION : CardType.ALBUM;
  }

  private Platform resolvePlatform(ResourceItem item, AwemeProfile profile) {
    if (profile != null && profile.platform() != null) {
      return profile.platform();
    }
    if (item != null && item.platform() != null) {
      return item.platform();
    }
    return Platform.DOUYIN;
  }

  private static long timestampMillis(long time) {
    return time > 0 && time < 10_000_000_000L ? time * 1000L : Math.max(0, time);
  }

  private record DownloadedAsset(MediaType mediaType, String mediaReference, boolean livePhoto,
      String originalStill, String originalMotion) {
    DownloadedAsset(MediaType type, String reference, boolean live) {
      this(type, reference, live, "", "");
    }
  }

  private record AssetDetails(long bytes, int width, int height, File staged, boolean video) {}

  private final VerifiedMedia<com.hhst.dydownloader.util.LocalImage.Details> verifiedImages = new VerifiedMedia<>();
  private final VerifiedMedia<com.hhst.dydownloader.downloader.PlayableVideo.Dimensions> verifiedVideos = new VerifiedMedia<>();

  private final class Publication {
    private HttpDownloader transfer;
    private AlbumPipeline pipeline;
    private final AtomicBoolean prepareVideo = new AtomicBoolean();
    private final PendingCopies<File, DownloadStorage.Draft> copies = new PendingCopies<>();

    void fetch(HttpDownloader client, String source, File file, java.util.function.IntConsumer progress,
        HttpDownloader.ExpectedContent type, String relative, String filename) throws IOException {
      AlbumPipeline.Stage<Void> request = () -> {
        DownloadQueue.requireActive(task);
        if (file.isFile() && file.length() > 0) {
          progress.accept(100);
          return null;
        }
        client.downloadResumable(source, file, new HttpDownloader.ProgressCallback() {
          @Override public void onProgress(int p, long received, long total) {
            progress.accept(p);
          }

          private String reservation = "";
          private boolean mismatch;

          @Override public void onFreshRequest(String path) {
            reservation = PublicationFormat.hint(path, type == HttpDownloader.ExpectedContent.IMAGE);
            if (!reservation.isEmpty()) reserve(reservation);
          }

          @Override public void onSignature(byte[] prefix) {
            String mime = type == HttpDownloader.ExpectedContent.IMAGE
                ? HttpDownloader.imageMime(prefix)
                : quickTime(prefix) ? "video/quicktime" : "video/mp4";
            if (reservation.isEmpty()) {
              if (!mime.isEmpty()) reserve(mime);
            } else {
              mismatch = !mime.equals(reservation);
            }
          }

          private void reserve(String mime) {
            copies.start(file, () -> {
              DownloadQueue.requireActive(task);
              var draft = downloadStorage.reserve(relative, PublicationFormat.filename(filename, mime), mime,
                  BridgeSettings.gallery(context), staging::recordPublication, timings);
              if (type == HttpDownloader.ExpectedContent.PLAYABLE_VIDEO
                  && prepareVideo.compareAndSet(false, true)) {
                com.hhst.dydownloader.downloader.PlayableVideo.prepareDecoders();
              }
              return draft;
            });
          }

          @Override public void onStaged(File staged) {
            // A misleading extension leaves the draft empty. publish() closes it and uses the checked MIME.
            if (mismatch) return;
            copies.fill(staged, row -> row.copy(staged, () -> DownloadQueue.requireActive(task)));
          }
        }, type);
        return null;
      };
      if (pipeline == null) request.run();
      else pipeline.fetch(request);
    }

    private static boolean quickTime(byte[] header) {
      return header.length >= 12 && header[8] == 'q' && header[9] == 't'
          && header[10] == ' ' && header[11] == ' ';
    }

    private final DownloadTask task;
    private final DownloadTimings timings;
    private final DownloadStaging staging;
    private final Map<String, AssetDetails> assets = new LinkedHashMap<>();
    private final AlbumImageChecks images = new AlbumImageChecks();
    private final long copyEpoch = com.hhst.dydownloader.util.LibraryOriginals.generation();
    private boolean committed;
    private boolean closed;

    Publication(DownloadTask task, DownloadTimings timings, DownloadStaging staging) {
      this.task = task;
      this.timings = timings;
      this.staging = staging;
    }

    CheckedVideo verifyVideo(File file, boolean allowRaw) throws IOException {
      long start = System.nanoTime();
      try {
        // The first frame can be valid in a truncated fast-start movie.
        String mime = com.hhst.dydownloader.downloader.IsoMediaStructure.verify(file);
        if (allowRaw && !BridgeSettings.motionPhoto(context)) return new CheckedVideo(file, mime, null);
        var dimensions = transfer.takeVideo(file);
        try {
          var size = verifiedVideos.inspect(transfer.takeFingerprint(file),
              () -> dimensions == null ? com.hhst.dydownloader.downloader.PlayableVideo.verify(file) : dimensions);
          return new CheckedVideo(file, mime, size);
        } catch (IOException unsupported) {
          if (!allowRaw || unsupported instanceof java.io.InterruptedIOException) throw unsupported;
          // A complete clip may still require a codec unavailable on this device.
          return new CheckedVideo(file, mime, null);
        }
      } finally {
        timings.validateNanos.add(System.nanoTime() - start);
      }
    }

    CheckedImage checkImage(File file) throws IOException {
      com.hhst.dydownloader.util.LocalImage.Details image;
      long start = System.nanoTime();
      try {
        var preview = transfer.takeImage(file);
        image = verifiedImages.inspect(transfer.takeFingerprint(file),
            () -> preview != null ? preview : images.check(file, com.hhst.dydownloader.util.LocalImage::inspect));
      } catch (IOException | IllegalArgumentException invalid) {
        deleteQuietly(file);
        throw new IOException("图片校验失败", invalid);
      } finally {
        timings.validateNanos.add(System.nanoTime() - start);
      }
      return new CheckedImage(file, image);
    }

    String image(CheckedImage product, String relative, String name) throws IOException {
      var image = product.metadata();
      File file = product.file();
      String mime = PublicationFormat.canonical(image.mimeType());
      String filename = PublicationFormat.filename(name, mime);
      return publish(file, relative, filename, mime,
          new AssetDetails(file.length(), image.width(), image.height(), file, false));
    }

    String storeVideo(CheckedVideo video, String relative, String name) throws IOException {
      var file = video.file();
      var dimensions = video.dimensions();
      var mime = video.mime();
      name = PublicationFormat.filename(name, mime);
      int width = 0;
      int height = 0;
      if (dimensions != null) {
        width = dimensions.width();
        height = dimensions.height();
      } else {
        try (MediaMetadataRetriever probe = new MediaMetadataRetriever()) {
          probe.setDataSource(file.getAbsolutePath());
          width = Integer.parseInt(probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
          height = Integer.parseInt(probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
        } catch (Exception ignored) {
          // A valid original may use a codec unsupported by the system.
        }
      }
      return publish(file, relative, name, mime, new AssetDetails(file.length(), width, height, file, true));
    }

    void packWhenReady(SingleLive<CheckedImage> pair, String relative, String name) {
      pair.schedule(pipeline::pack, (image, clip) -> {
        if (!"image/jpeg".equals(image.metadata().mimeType())) {
          return convertedPhoto(image, clip, relative, name + ".jpg");
        }
        try { return motionPhoto(image, clip, relative, name + ".jpg"); }
        catch (MotionPhotoWriter.Unsupported invalid) { return ""; }
      });
    }

    // The static original remains in its native format. Only the compatible
    // wrapper needs JPEG conversion. Do this as soon as this exact pair is
    // ready, without waiting for the rest of a mixed album to be published.
    private String convertedPhoto(CheckedImage still, File clip, String relative, String name)
        throws IOException {
      DownloadQueue.requireActive(task);
      File packed = staging.asset("packed", still.file().getName());
      preparePacked(packed, relative, name, BridgeSettings.gallery(context));
      long start = System.nanoTime();
      try {
        MotionPhotoWriter.write(still.file(), clip, packed);
      } catch (MotionPhotoWriter.Unsupported | IllegalArgumentException unsupported) {
        copies.discard(packed, new IOException(unsupported));
        return "";
      } finally {
        timings.motionNanos.add(System.nanoTime() - start);
      }
      copies.fill(packed, row -> row.copy(packed, () -> DownloadQueue.requireActive(task)));
      return image(checkImage(packed), relative, name);
    }

    private void preparePacked(File packed, String relative, String name, boolean gallery) {
      copies.start(packed, () -> {
        DownloadQueue.requireActive(task);
        return downloadStorage.reserve(relative, name, "image/jpeg", gallery,
            staging::recordPublication, timings);
      });
    }

    private long scratchBudget;

    private synchronized boolean reserveScratch(long free, long bytes) {
      if (free - scratchBudget - (64L << 20) < bytes) return false;
      scratchBudget += bytes;
      return true;
    }

    private synchronized void releaseScratch(long bytes) { scratchBudget -= bytes; }

    String motionPhoto(CheckedImage still, File video, String relative, String name)
        throws IOException {
      DownloadQueue.requireActive(task);
      boolean gallery = BridgeSettings.gallery(context);
      // Packing and MediaStore creation are independent. The checked JPEG/MP4 are immutable.
      // With retention on, encode once into a file eligible for atomic private adoption.
      long room = 2 * (still.file().length() + video.length() + 4096L);
      if (BridgeSettings.prefs(context).getBoolean("keepOriginals", false)
          && reserveScratch(still.file().getParentFile().getUsableSpace(), room)) {
        File packed = staging.asset("packed", still.file().getName());
        try {
          preparePacked(packed, relative, name, gallery);
          long bytes;
          long start = System.nanoTime();
          try (var file = new java.io.FileOutputStream(packed)) {
            bytes = MotionPhotoWriter.writeJpeg(still.file(), video, file);
          } finally {
            timings.motionNanos.add(System.nanoTime() - start);
          }
          if (bytes <= 0 || bytes != packed.length()) throw new IOException("Incomplete Motion Photo");
          copies.fill(packed, row -> row.copy(packed, () -> DownloadQueue.requireActive(task)));
          return publish(packed, relative, name, "image/jpeg", new AssetDetails(bytes,
              still.metadata().width(), still.metadata().height(), packed, false));
        } catch (IOException failure) {
          copies.discard(packed, failure);
          deleteQuietly(packed);
          throw failure;
        } finally {
          releaseScratch(room);
        }
      }
      long[] packNanos = {0};
      DownloadStorage.StoredFile stored;
      try {
        stored = downloadStorage.storeMotionPhoto(relative, name, gallery,
            staging::recordPublication, timings, out -> {
              long pack = System.nanoTime();
              try {
                long written = MotionPhotoWriter.writeJpeg(still.file(), video, out);
                DownloadQueue.requireActive(task);
                return written;
              } finally {
                packNanos[0] = System.nanoTime() - pack;
              }
            });
      } finally {
        timings.motionNanos.add(packNanos[0]);
      }
      return recordAsset(stored.uri(), new AssetDetails(stored.bytes(),
          still.metadata().width(), still.metadata().height(), null, false));
    }

    private String publish(File file, String relative, String name, String mime,
        AssetDetails detail) throws IOException {
      DownloadQueue.requireActive(task);
      if (Thread.currentThread().isInterrupted()) throw new CancellationException();
      long start = System.nanoTime();
      String reference;
      try (var copy = copies.take(file)) {
        DownloadQueue.requireActive(task);
        if (copy != null && copy.matches(mime, detail.bytes())) {
          timings.pendingWait.add(System.nanoTime() - start);
          return recordAsset(copy.publish().uri(), detail);
        }
      }
      try (var direct = downloadStorage.reserve(relative, name, mime,
          BridgeSettings.gallery(context), staging::recordPublication, timings)) {
        direct.copy(file, () -> DownloadQueue.requireActive(task));
        DownloadQueue.requireActive(task);
        reference = direct.publish().uri();
      }
      return recordAsset(reference, detail);
    }

    private String recordAsset(String reference, AssetDetails detail) {
      synchronized (this) {
        if (!closed && !Thread.currentThread().isInterrupted()) {
          assets.put(reference, detail);
          return reference;
        }
      }
      StorageReferenceUtils.delete(context, reference);
      throw new CancellationException();
    }

    synchronized Map<String, AssetDetails> details() { return Map.copyOf(assets); }

    boolean keepCopies(Map<String, AssetDetails> details, Map<String, String> previous,
        java.util.Set<String> replaced, boolean keep, File copyPlan) {
      if (!keep && previous.isEmpty()) return true;
      boolean complete = true;
      for (var entry : details.entrySet()) {
        var ref = entry.getKey();
        var asset = entry.getValue();
        String old = previous.get(ref);
        complete &= com.hhst.dydownloader.util.LibraryOriginals.retain(context, copyPlan, ref, asset.bytes(),
            asset.video(), asset.staged(), replaced.contains(old) ? old : null, keep, copyEpoch);
      }
      return complete;
    }

    void rollback() {
      List<String> references;
      synchronized (this) {
        closed = true;
        references = List.copyOf(assets.keySet());
        assets.clear();
      }
      for (String reference : references) StorageReferenceUtils.delete(context, reference);
    }
  }
}
