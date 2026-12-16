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
import java.nio.file.Files;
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
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;

public class DownloadManager {
  private static final String TAG = "DownloadManager";
  private static DownloadManager instance;
  private final Context context;
  private final AppDatabase database;
  private final OkHttpClient httpClient;
  private final OkHttpClient hookClient;
  private final ResourceDao resourceDao;
  private final DownloadPayloadFactory payloadFactory = new DownloadPayloadFactory();
  private final DownloadStorage downloadStorage;
  private volatile HttpDownloader activeDownload;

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
              return chain.proceed(request);
            })
            .build();
    this.hookClient = httpClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .dns(hostname -> {
          List<java.net.InetAddress> safe = new ArrayList<>();
          for (java.net.InetAddress ip : okhttp3.Dns.SYSTEM.lookup(hostname)) {
            byte[] bytes = ip.getAddress();
            boolean uniqueLocal = bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
            boolean sharedCarrier = bytes.length == 4 && bytes[0] == 100
                && (bytes[1] & 0xc0) == 0x40;
            if (!(ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isSiteLocalAddress() || ip.isMulticastAddress() || uniqueLocal || sharedCarrier)) {
              safe.add(ip);
            }
          }
          if (safe.isEmpty()) throw new java.net.UnknownHostException("No public address for " + hostname);
          return safe;
        })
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

  public static synchronized void cancelNetwork() {
    if (instance == null) return;
    var download = instance.activeDownload;
    if (download != null) download.cancel();
  }

  public void runScheduled(AtomicBoolean stopped, long serviceMs) {
    while (!stopped.get()) {
      DownloadTask task = DownloadQueue.peekNextQueuedTask();
      if (task == null) return;
      task.setJobStopped(stopped::get);
      if (!downloadTask(task, serviceMs)) return;
      serviceMs = 0;
    }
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
    File tempDir = null;
    boolean committed = false;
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

      tempDir = Files.createTempDirectory(downloadStorage.tempDirectory().toPath(), "item-").toFile();
      String relativeDir = resolveDownloadRelativeDir(item);
      String baseName = buildFileBaseName(payload.profile(), item) + "_" + tempDir.getName().substring(5);
      HttpDownloader httpDownloader = new HttpDownloader(hook == null ? httpClient : hookClient,
          PlatformRequestContexts.forPlatform(item.platform(), cookie), timings::observe, timings::listener);
      activeDownload = httpDownloader;
      DownloadQueue.requireActive(task);

      List<DownloadedAsset> assets = payload.imagePost()
          ? downloadImages(httpDownloader, staging, tempDir, relativeDir, baseName, payload, task, publication)
          : downloadVideo(httpDownloader, staging, relativeDir, baseName, payload, task, publication);

      if (assets.isEmpty()) throw new IOException("No media files were saved");
      Map<String, AssetDetails> details = publication.details();
      var replaced = new java.util.LinkedHashSet<String>();
      var previous = new LinkedHashMap<String, String>();
      long databaseBegin = android.os.SystemClock.elapsedRealtime();
      DownloadQueue.completeTask(task,
          () -> saveWorkToHome(task, payload.profile(), assets, payload.imagePost(), hook, details, replaced, previous));
      timings.committedAtMs = android.os.SystemClock.elapsedRealtime();
      timings.databaseMs = timings.committedAtMs - databaseBegin;
      committed = true;
      staging.finishPublication();
      long retention = System.nanoTime();
      replaced.removeIf(resourceDao::hasDownloadReference);
      publication.keepCopies(details, previous, replaced);
      timings.publishNanos.add(System.nanoTime() - retention);
      for (String old : replaced) StorageReferenceUtils.delete(context, old);
      recordCompletion(task, timings);
    } catch (CancellationException ignored) {
      resetAfterStop(task);
    } catch (Exception failure) {
      if (!DownloadQueue.isActive(task)) {
        resetAfterStop(task);
      } else if (isNetworkError(failure) && !hasValidatedNetwork()) {
        task.setError(previousError);
        resetAfterStop(task);
        DownloadJob.schedule(context);
        return false;
      } else {
        Log.e(TAG, "Download failed for " + describeTask(task), failure);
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
      if (!committed) publication.rollback();
      if (committed || !DownloadQueue.contains(task)) staging.remove();
      if (tempDir != null) {
        File[] files = tempDir.listFiles();
        if (files != null) for (File file : files) deleteQuietly(file);
        deleteQuietly(tempDir);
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

  private static boolean isNetworkError(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof java.net.SocketException || cause instanceof java.net.UnknownHostException
          || cause instanceof java.net.ProtocolException
          || cause instanceof java.io.InterruptedIOException) return true;
    }
    return false;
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
    if (e instanceof AlbumDownloadFailure) return cleanFailureText(message);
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

  private String describeTask(DownloadTask task) {
    if (task == null || task.getResourceItem() == null) {
      return "<unknown>";
    }
    return task.getResourceItem().key();
  }

  @FunctionalInterface
  interface IndexedTask<T> {
    T run(int index) throws IOException;
  }

  private record IndexedResult<T>(int index, T value) {}

  static <T> List<T> runIndexedTasks(int count, ExecutorService pool, IndexedTask<T> worker)
      throws IOException {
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
        final int index = i;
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
  private record CheckedMotion(File file,
      com.hhst.dydownloader.downloader.PlayableVideo.Dimensions dimensions) {}
  private record AlbumOutcome(DownloadedAsset asset, IOException error) {}

  private List<DownloadedAsset> downloadImages(
      HttpDownloader downloader, DownloadStaging staging, File tempDownloadDir,
      String relativeDir, String baseName, DownloadPayload payload, DownloadTask task,
      Publication publication) throws IOException {
    var parts = payload.transferParts();
    var progress = new AlbumProgress(parts.size(), value -> updateProgress(task, value));
    var completedLiveParts = new java.util.concurrent.atomic.AtomicIntegerArray(payload.urls().size());
    var motionFiles = new SavedMotion[payload.urls().size()];
    var stillFiles = new SavedStill[payload.urls().size()];
    int workers = Math.min(parts.size(), BridgeSettings.concurrency(context));
    ExecutorService pool = workers > 1 ? Executors.newFixedThreadPool(workers) : null;
    try {
      var outcomes = runIndexedTasks(parts.size(), pool, partIndex -> {
        DownloadQueue.requireActive(task);
        var part = parts.get(partIndex);
        int index = part.slide();
        String name = baseName + "_" + String.format(Locale.ROOT, "%02d", index + 1);
        java.util.function.IntConsumer onProgress = p -> progress.update(partIndex, p);
        try {
          if (payload.mediaTypeAt(index) != MediaType.VIDEO) {
            CheckedImage image = fetchImage(downloader, staging, task, index, "image",
                payload.urls().get(index), onProgress, publication);
            return new AlbumOutcome(new DownloadedAsset(MediaType.IMAGE,
                publication.image(image, relativeDir, name + ".jpg"), false), null);
          }
          String cover = payload.coverUrlAt(index);
          if (part.still()) {
            var still = fetchImage(downloader, staging, task, index, "still", cover, onProgress, publication);
            stillFiles[index] = new SavedStill(still,
                publication.image(still, relativeDir, name + "_original.jpg"));
          } else {
            if (cover.isEmpty() && task.getHookRequest() != null) {
              throw new IOException("Live photo original still missing");
            }
            CheckedMotion motion = downloadMotionClip(downloader, staging, index, payload.urls().get(index),
                task, onProgress, publication);
            if (cover.isEmpty()) {
              return new AlbumOutcome(new DownloadedAsset(MediaType.VIDEO,
                  publication.storeVideo(motion.file(), relativeDir, name + "_motion.mp4",
                      motion.dimensions()), false), null);
            }
            motionFiles[index] = saveMotion(motion, relativeDir, name, publication);
          }
          // Publish on the existing bounded workers. Only the second completed half packs the pair.
          DownloadedAsset saved = completedLiveParts.incrementAndGet(index) == 2
              ? publishMotionPhoto(motionFiles[index], stillFiles[index], new File(tempDownloadDir, name + ".jpg"),
                  relativeDir, publication) : null;
          return new AlbumOutcome(saved, null);
        } catch (IOException failed) {
          DownloadQueue.requireActive(task);
          return new AlbumOutcome(null, new IOException(
              "图集第 " + (index + 1) + " 项" + (part.still() ? "静态原图" : "") + "保存失败", failed));
        }
      });

      var assets = new ArrayList<DownloadedAsset>(payload.urls().size());
      var failures = new ArrayList<IOException>();
      for (var result : outcomes) {
        if (result.asset() != null) assets.add(result.asset());
        if (result.error() != null) failures.add(result.error());
      }
      if (!failures.isEmpty()) {
        var detail = new StringBuilder("有 ").append(failures.size()).append(" 个资源失败。");
        if (failures.size() < parts.size()) detail.append("已完成的资源将在重试时复用。");
        for (IOException error : failures) {
          detail.append("\n").append(getCompactErrorMessage(error));
        }
        throw new AlbumDownloadFailure(detail.toString(), failures);
      }
      return assets;
    } catch (IOException | RuntimeException failure) {
      downloader.cancel();
      throw failure;
    } finally {
      if (pool != null) pool.shutdownNow();
    }
  }

  private static final class AlbumDownloadFailure extends IOException {
    AlbumDownloadFailure(String message, List<IOException> failures) {
      super(message, failures.get(0));
      for (int index = 1; index < failures.size(); index++) addSuppressed(failures.get(index));
    }
  }

  private CheckedImage fetchImage(HttpDownloader downloader, DownloadStaging staging,
      DownloadTask task, int index, String role, String primary, java.util.function.IntConsumer progress,
      Publication publication) throws IOException {
    var sources = new java.util.LinkedHashSet<String>();
    sources.add(primary);
    if (task.getHookRequest() != null) sources.addAll(task.getHookRequest().assets().get(index).stillMirrors());
    var candidates = new ArrayList<>(sources);
    if (candidates.size() > 1) {
      candidates.sort(java.util.Comparator.comparing(url -> !staging.asset(index + "-" + role, url).isFile()));
    }
    IOException last = null;
    for (String source : candidates) {
      File file = staging.asset(index + "-" + role, source);
      DownloadQueue.requireActive(task);
      try {
        fetchAsset(downloader, source, file, progress, HttpDownloader.ExpectedContent.IMAGE);
        return publication.checkImage(file);
      } catch (IOException failed) {
        if (last == null) last = failed;
        else last.addSuppressed(failed);
      }
    }
    throw last;
  }

  private static void fetchAsset(HttpDownloader downloader, String url, File file,
      java.util.function.IntConsumer progress, HttpDownloader.ExpectedContent type) throws IOException {
    if (file.isFile() && file.length() > 0) {
      progress.accept(100);
      return;
    }
    downloader.downloadResumable(url, file, (p, bytes, total) -> progress.accept(p), type);
  }

  private static final class MotionPackingException extends IOException {
    MotionPackingException(IOException cause) { super(cause); }
  }

  private record SavedStill(CheckedImage image, String uri) {}
  private record SavedMotion(File file, String uri, boolean pack) {}

  private SavedMotion saveMotion(CheckedMotion motion, String relative, String name,
      Publication publication) throws IOException {
    boolean pack = BridgeSettings.motionPhoto(context);
    var dimensions = motion.dimensions();
    if (pack && dimensions == null) {
      try {
        dimensions = publication.verifyVideo(motion.file());
      } catch (IOException unsupported) {
        pack = false; // Keep both raw parts if the device cannot decode this clip.
      }
    }
    String uri = publication.storeVideo(motion.file(), relative, name + "_motion.mp4", dimensions);
    return new SavedMotion(motion.file(), uri, pack);
  }

  private DownloadedAsset publishMotionPhoto(SavedMotion video, SavedStill still, File motion,
      String relativeDir, Publication publication) throws IOException {
    String packed = "";
    if (video.pack()) {
      if ("image/jpeg".equals(still.image().metadata().mimeType())) {
        try {
          packed = publication.motionPhoto(still.image(), video.file(), relativeDir, motion.getName());
        } catch (MotionPackingException unsupported) {
          Log.w(TAG, "Motion Photo encoding unavailable", unsupported.getCause());
        }
      } else {
        long pack = System.nanoTime();
        try {
          MotionPhotoWriter.write(still.image().file(), video.file(), motion);
        } catch (IOException | IllegalArgumentException unsupported) {
          Log.w(TAG, "Motion Photo encoding unavailable", unsupported);
          return new DownloadedAsset(MediaType.IMAGE, still.uri(), true, "", video.uri());
        } finally {
          publication.timings.motionNanos.add(System.nanoTime() - pack);
        }
        packed = publication.image(publication.checkImage(motion), relativeDir, motion.getName());
      }
    }
    return packed.isEmpty()
        ? new DownloadedAsset(MediaType.IMAGE, still.uri(), true, "", video.uri())
        : new DownloadedAsset(MediaType.IMAGE, packed, true, still.uri(), video.uri());
  }

  private CheckedMotion downloadMotionClip(HttpDownloader downloader, DownloadStaging staging, int index,
      String primary, DownloadTask task, java.util.function.IntConsumer progress,
      Publication publication) throws IOException {
    var sources = new java.util.LinkedHashSet<String>();
    sources.add(primary);
    if (task.getHookRequest() != null) {
      for (String mirror : task.getHookRequest().assets().get(index).motionMirrors()) {
        sources.add(com.xposed.douyinhelper.util.UrlParser.INSTANCE.rewritePlayPath(mirror));
      }
    }
    var ordered = new ArrayList<>(sources);
    ordered.sort(java.util.Comparator.comparing(url -> !staging.asset(index + "-motion", url).isFile()));
    IOException last = null;
    for (String source : ordered) {
      DownloadQueue.requireActive(task);
      File file = staging.asset(index + "-motion", source);
      try {
        if (task.getHookRequest() == null) {
          fetchAsset(downloader, source, file, progress, HttpDownloader.ExpectedContent.VIDEO);
          return new CheckedMotion(file, null);
        }
        fetchAsset(downloader, source, file, progress, HttpDownloader.ExpectedContent.PLAYABLE_VIDEO);
        try {
          return new CheckedMotion(file, publication.verifyVideo(file));
        } catch (IOException unreadable) {
          deleteQuietly(file);
          throw unreadable;
        }
      } catch (IOException failure) {
        if (last == null) last = failure;
        else last.addSuppressed(failure);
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
      com.hhst.dydownloader.downloader.PlayableVideo.Dimensions dimensions;
      try {
        fetchAsset(downloader, url, file, p -> updateProgress(task, p),
            HttpDownloader.ExpectedContent.PLAYABLE_VIDEO);
        dimensions = publication.verifyVideo(file);
      } catch (IOException failure) {
        deleteQuietly(file);
        last = failure;
        continue;
      }
      String mediaReference = publication.storeVideo(file, relativeDir, baseName + ".mp4", dimensions);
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
    String expanded =
        StoragePathUtils.expandFileNameTemplate(
            AppPrefs.getFileNameTemplate(context),
            resolveAuthorNickname(profile, item),
            desc,
            new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(createTime)),
            SourceKeyUtils.baseOf(item != null ? item.sourceKey() : ""));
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
          boolean isSinglePhotoLeaf = imagePost && SourceKeyUtils.photoIndex(item.sourceKey()) >= 0;
          boolean isSingleLiveLeaf = imagePost && SourceKeyUtils.liveIndex(item.sourceKey()) >= 0;
          boolean isSingleImageLeaf = isSinglePhotoLeaf || isSingleLiveLeaf;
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
            resourceDao.update(root);
          }

          if (previousRootReference != null && !previousRootReference.isBlank()) {
            replaced.add(previousRootReference);
          }
          var oldSlots = new LinkedHashMap<String, String>();
          if (replacing) {
            for (ResourceEntity old : resourceDao.getByParentId(rootId)) {
              if (old.downloadPath == null || old.downloadPath.isBlank()) continue;
              replaced.add(old.downloadPath);
              if (old.sourceKey != null) oldSlots.put(old.sourceKey, old.downloadPath);
            }
          }

          if (isSingleImageLeaf) {
            DownloadedAsset primaryAsset = assets.get(0);
            upsertSingleImageChild(
                rootId,
                platform,
                item.sourceKey(),
                thumb,
                primaryAsset.mediaReference(),
                primaryAsset.mediaType(),
                now);
            int index = Math.max(1, SourceKeyUtils.imageLeafIndex(item.sourceKey()) + 1);
            if (primaryAsset.livePhoto()) {
              upsertOriginal(rootId, platform, normalizedSourceKey, CardType.PHOTO,
                  index, primaryAsset.originalStill(), now);
              upsertOriginal(rootId, platform, normalizedSourceKey, CardType.VIDEO,
                  index, primaryAsset.originalMotion(), now);
            }
          } else if (isVideoCoverLeaf) {
            upsertVideoAsset(
                rootId, platform, normalizedSourceKey, CardType.PHOTO,
                thumb, assets.get(0).mediaReference(), now);
          } else if (imagePost) {
            replaceChildren(rootId, platform, normalizedSourceKey, assets, now);
          } else {
            DownloadedAsset videoAsset = assets.get(0);
            upsertVideoAsset(
                rootId, platform, normalizedSourceKey, CardType.VIDEO,
                thumb, videoAsset.mediaReference(), now);
          }

          ResourceEntity updatedRoot = resourceDao.getById(rootId);
          if (updatedRoot != null) {
            var children = resourceDao.getByParentId(rootId);
            syncRootAfterSave(updatedRoot, rootType, title, thumb, assets.get(0).mediaReference(), now,
                imagePost, children);
            updatedRoot.origin = hook == null ? "link" : hook.commentId().isEmpty() ? "hook" : "comment";
            if (imagePost) updatedRoot.origin += ":original";
            updatedRoot.publishedAt = hook != null ? hook.publishedAt()
                : profile != null ? timestampMillis(profile.createTime()) : timestampMillis(item.createTime());
            updatedRoot.firstDownloadedAt = updatedRoot.firstDownloadedAt > 0
                ? updatedRoot.firstDownloadedAt : now;
            if (hook != null) {
              if (!hook.avatar().isBlank()) updatedRoot.avatar = hook.avatar();
              if (hook.authorId().equals(updatedRoot.authorSecUserId) && !hook.publicId().isBlank()) {
                updatedRoot.authorPublicId = hook.publicId();
              }
            }
            if (!isSingleImageLeaf || expectedChildren >= updatedRoot.childrenNum) {
              boolean live = assets.stream().anyMatch(DownloadedAsset::livePhoto);
              updatedRoot.mediaKind = hook != null ? hook.mediaKind() : !imagePost ? "video"
                  : expectedChildren > 1 ? live ? "mixed" : "album" : live ? "live" : "image";
            }
            long size = 0L;
            replaced.remove(updatedRoot.downloadPath);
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
                child.origin = updatedRoot.origin;
                child.publishedAt = updatedRoot.publishedAt;
                child.firstDownloadedAt = child.firstDownloadedAt > 0 ? child.firstDownloadedAt : now;
                resourceDao.update(child);
              }
              size += child.sizeBytes;
            }
            updatedRoot.sizeBytes = size;
            AssetDetails primary = details.get(updatedRoot.downloadPath);
            if (primary != null) {
              updatedRoot.width = primary.width();
              updatedRoot.height = primary.height();
            }
            resourceDao.update(updatedRoot);
          }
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

  private void upsertVideoAsset(
      long rootId,
      Platform platform,
      String rootSourceKey,
      CardType type,
      String thumb,
      String reference,
      long now) {
    String safeRootSourceKey = rootSourceKey == null ? "" : rootSourceKey.trim();
    String sourceKey =
        safeRootSourceKey.isBlank()
            ? ""
            : safeRootSourceKey + (type == CardType.VIDEO ? "#video" : "#cover");
    ResourceEntity child =
        sourceKey.isBlank()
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
    if (child.id == 0) {
      resourceDao.insert(child);
    } else {
      resourceDao.update(child);
    }
  }

  private void replaceChildren(
      long rootId,
      Platform platform,
      String rootSourceKey,
      List<DownloadedAsset> assets,
      long now) {
    resourceDao.deleteByParentId(rootId);
    for (int i = 0; i < assets.size(); i++) {
      DownloadedAsset asset = assets.get(i);
      if (asset == null || asset.mediaReference().isBlank()) {
        continue;
      }
      int index = i + 1;
      CardType childType = asset.mediaType() == MediaType.VIDEO ? CardType.VIDEO : CardType.PHOTO;
      String marker = asset.livePhoto() && asset.originalStill().isBlank() ? "#photo:"
          : asset.livePhoto() ? "#live:" : asset.mediaType() == MediaType.VIDEO ? "#clip:" : "#photo:";
      insertMediaChild(
          rootId,
          platform,
          childType,
          "",
          asset.mediaReference(),
          context.getString(R.string.download_child_photo, index),
          composeChildSourceKey(rootSourceKey, marker, index),
          now);
      if (!asset.originalStill().isBlank()) {
        upsertOriginal(rootId, platform, rootSourceKey, CardType.PHOTO, index, asset.originalStill(), now);
      }
      if (!asset.originalMotion().isBlank()) {
        upsertOriginal(rootId, platform, rootSourceKey, CardType.VIDEO, index, asset.originalMotion(), now);
      }
    }
  }

  private void upsertOriginal(long rootId, Platform platform, String rootKey, CardType type,
      int index, String path, long now) {
    boolean still = type == CardType.PHOTO;
    String key = composeChildSourceKey(rootKey, still ? "#still-original:" : "#motion-original:", index);
    ResourceEntity previous = resourceDao.getByParentIdAndSourceKey(rootId, platform, key);
    if (previous == null) {
      if (!path.isBlank()) insertMediaChild(rootId, platform, type, "", path,
          still ? "实况原始静态图" : "实况原始动态片段", key, now);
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

  private void insertMediaChild(
      long rootId,
      Platform platform,
      CardType type,
      String thumb,
      String reference,
      String text,
      String sourceKey,
      long now) {
    if (reference == null || reference.isBlank()) {
      return;
    }
    ResourceEntity child =
        new ResourceEntity(
            platform, rootId, type.getIconResId(), text, type, now, 0, true);
    child.thumbnailUrl = thumb;
    child.downloadPath = reference;
    child.sourceKey = sourceKey;
    resourceDao.insert(child);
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

  private final class Publication {
    private final DownloadTask task;
    private final DownloadTimings timings;
    private final DownloadStaging staging;
    private final Map<String, AssetDetails> assets = new LinkedHashMap<>();
    private final AlbumImageChecks images = new AlbumImageChecks();
    private final long copyEpoch = com.hhst.dydownloader.util.LibraryOriginals.generation();
    private boolean closed;

    Publication(DownloadTask task, DownloadTimings timings, DownloadStaging staging) {
      this.task = task;
      this.timings = timings;
      this.staging = staging;
    }

    com.hhst.dydownloader.downloader.PlayableVideo.Dimensions verifyVideo(File file) throws IOException {
      long start = System.nanoTime();
      try {
        return com.hhst.dydownloader.downloader.PlayableVideo.verify(file);
      } finally {
        timings.validateNanos.add(System.nanoTime() - start);
      }
    }

    CheckedImage checkImage(File file) throws IOException {
      com.hhst.dydownloader.util.LocalImage.Details image;
      long start = System.nanoTime();
      try {
        image = images.check(file, com.hhst.dydownloader.util.LocalImage::inspect);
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
      String mime = switch (image.mimeType()) {
        case "image/jpg", "image/pjpeg" -> "image/jpeg";
        case "image/x-png" -> "image/png";
        case "image/x-webp" -> "image/webp";
        case "image/heic-sequence" -> "image/heic";
        case "image/heif-sequence" -> "image/heif";
        default -> image.mimeType();
      };
      String extension = switch (mime) {
        case "image/jpeg" -> "jpg";
        case "image/heic" -> "heic";
        case "image/heif" -> "heif";
        case "image/png" -> "png";
        case "image/webp" -> "webp";
        case "image/gif" -> "gif";
        case "image/avif" -> "avif";
        case "image/bmp", "image/x-ms-bmp" -> "bmp";
        case "image/tiff" -> "tiff";
        default -> throw new IOException("Unsupported image format " + mime);
      };
      int dot = name.lastIndexOf('.');
      String filename = (dot < 0 ? name : name.substring(0, dot)) + "." + extension;
      return publish(file, relative, filename, mime,
          new AssetDetails(file.length(), image.width(), image.height(), file, false));
    }

    String storeVideo(File file, String relative, String name,
        com.hhst.dydownloader.downloader.PlayableVideo.Dimensions dimensions) throws IOException {
      String mime = "video/mp4";
      try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
        byte[] header = input.readNBytes(12);
        if (header.length == 12 && header[8] == 'q' && header[9] == 't'
            && header[10] == ' ' && header[11] == ' ') {
          mime = "video/quicktime";
          name = name.substring(0, name.lastIndexOf('.')) + ".mov";
        }
      }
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

    String motionPhoto(CheckedImage still, File video, String relative, String name)
        throws IOException {
      DownloadQueue.requireActive(task);
      long start = System.nanoTime();
      long[] packNanos = {0};
      DownloadStorage.StoredFile stored;
      try {
        stored = downloadStorage.storeMotionPhoto(relative, name, BridgeSettings.gallery(context),
            staging::recordPublication, out -> {
              long pack = System.nanoTime();
              try {
                return MotionPhotoWriter.writeJpeg(still.file(), video, out);
              } catch (IOException failure) {
                throw new MotionPackingException(failure);
              } finally {
                packNanos[0] = System.nanoTime() - pack;
              }
            });
      } finally {
        timings.motionNanos.add(packNanos[0]);
        timings.publishNanos.add(System.nanoTime() - start - packNanos[0]);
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
      try {
        reference = downloadStorage.storeDownloadedFile(file, relative, name, mime,
            BridgeSettings.gallery(context), staging::recordPublication);
      } finally {
        timings.publishNanos.add(System.nanoTime() - start);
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

    void keepCopies(Map<String, AssetDetails> details, Map<String, String> previous,
        java.util.Set<String> replaced) {
      boolean keep = BridgeSettings.prefs(context).getBoolean("keepOriginals", false);
      if (!keep && previous.isEmpty()) return;
      details.forEach((ref, asset) -> {
        String old = previous.get(ref);
        com.hhst.dydownloader.util.LibraryOriginals.afterCommit(context, ref, asset.bytes(),
            asset.video(), asset.staged(), replaced.contains(old) ? old : null, keep, copyEpoch);
      });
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
