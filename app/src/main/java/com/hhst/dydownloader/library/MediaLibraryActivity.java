package com.hhst.dydownloader.library;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.MotionEvent;
import androidx.annotation.NonNull;
import androidx.room.InvalidationTracker;
import com.hhst.dydownloader.DYDownloaderApp;
import com.hhst.dydownloader.PreviewActivity;
import com.hhst.dydownloader.ResourceActions;
import com.hhst.dydownloader.ResourceActivity;
import com.hhst.dydownloader.SettingsActivity;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.LibraryCreatorState;
import com.hhst.dydownloader.db.LibraryDao;
import com.hhst.dydownloader.db.LibraryWork;
import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.fusion.DownloadJob;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.share.AuthorLinks;
import com.hhst.dydownloader.util.MediaThumbnails;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import io.flutter.embedding.android.FlutterActivity;
import io.flutter.embedding.android.FlutterSurfaceView;
import io.flutter.embedding.engine.FlutterEngine;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

/** UI-only adapter. The Flutter engine lives in this launcher's activity lifecycle. */
public final class MediaLibraryActivity extends FlutterActivity {
  private final ExecutorService copies = idleExecutor(1);
  private final ExecutorService queries = idleExecutor(1);
  private final ExecutorService thumbnails = idleExecutor(2);
  private final ExecutorService links = idleExecutor(1);

  private static ExecutorService idleExecutor(int threads) {
    var executor = new ThreadPoolExecutor(threads, threads, 15, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>());
    executor.allowCoreThreadTimeOut(true);
    return executor;
  }
  private final OkHttpClient linksHttp = new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build();
  private volatile LibraryLink.ParsedWork linkedWork;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final LruCache<String, byte[]> covers = new LruCache<>(8 * 1024 * 1024) {
    @Override protected int sizeOf(String key, byte[] value) { return value.length; }
  };
  private final Object observerLock = new Object();
  private AppDatabase observedDatabase;
  private boolean keepObserver = true;
  private volatile boolean libraryVisible;
  private boolean queueMounted, reportingProgress;

  private void syncQueueVisibility() {
    boolean visible = libraryVisible && queueMounted;
    if (visible == reportingProgress) return;
    reportingProgress = visible;
    DownloadQueue.libraryVisibilityChanged(visible);
  }
  private record Original(String key, long time, long bytes) {}
  private static final java.util.Comparator<Original> ORDER = java.util.Comparator
      .comparingLong(Original::time).reversed().thenComparing(Original::key);
  private Original archive;
  private int archiveOffset;
  private volatile int linkSession;
  private long linkRequest;
  private boolean parserPrepared;
  private MethodChannel channel;
  private final Set<String> changes = new LinkedHashSet<>();
  private final Runnable notifyUi = () -> {
    if (!libraryVisible || channel == null) return;
    List<String> tables;
    synchronized (changes) {
      if (changes.isEmpty()) return;
      tables = new ArrayList<>(changes);
      changes.clear();
    }
    channel.invokeMethod("changed", tables);
  };
  private final InvalidationTracker.Observer dataObserver = new InvalidationTracker.Observer(
      "resources", "library_collections", "library_memberships", "library_creator_state", "download_tasks") {
    @Override public void onInvalidated(@NonNull Set<String> tables) {
      synchronized (changes) {
        changes.addAll(tables);
        if (libraryVisible && !main.hasCallbacks(notifyUi)) main.postDelayed(notifyUi, 180);
      }
    }
  };

  private FlutterSurfaceView startupView;
  private LibraryRenderTarget renderTarget;
  private boolean firstDisplayed;

  @Override public void onFlutterSurfaceViewCreated(@NonNull FlutterSurfaceView view) {
    super.onFlutterSurfaceViewCreated(view);
    startupView = view;
  }

  @Override public void onFlutterUiDisplayed() {
    super.onFlutterUiDisplayed();
    if (firstDisplayed) return;
    firstDisplayed = true;
    var engine = getFlutterEngine();
    if (startupView != null && engine != null) {
      renderTarget = new LibraryRenderTarget(startupView, engine.getRenderer());
      renderTarget.afterFirstFrame();
    }
  }

  @Override protected void onCreate(Bundle savedInstanceState) {
    queries.execute(this::observeDatabase);
    super.onCreate(savedInstanceState);
  }

  private void observeDatabase() {
    var database = AppDatabase.getDatabase(getApplicationContext());
    synchronized (observerLock) {
      if (!keepObserver) return;
      database.getInvalidationTracker().addObserver(dataObserver);
      observedDatabase = database;
    }
  }

  @Override public boolean dispatchTouchEvent(MotionEvent event) {
    if (renderTarget != null) {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN -> renderTarget.setTouchActive(true);
        case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> renderTarget.setTouchActive(false);
      }
    }
    return super.dispatchTouchEvent(event);
  }

  @Override public void configureFlutterEngine(@NonNull FlutterEngine engine) {
    super.configureFlutterEngine(engine);
    channel = new MethodChannel(engine.getDartExecutor().getBinaryMessenger(), "doufusion/media-library");
    channel.setMethodCallHandler(this::call);
    DownloadJob.prepareLibrary(this);
  }

  @Override public void cleanUpFlutterEngine(@NonNull FlutterEngine engine) {
    queueMounted = false;
    syncQueueVisibility();
    synchronized (observerLock) {
      keepObserver = false;
      if (observedDatabase != null) {
        observedDatabase.getInvalidationTracker().removeObserver(dataObserver);
        observedDatabase = null;
      }
    }
    channel.setMethodCallHandler(null);
    channel = null;
    main.removeCallbacks(notifyUi);
    super.cleanUpFlutterEngine(engine);
  }

  @Override protected void onPause() {
    if (renderTarget != null) renderTarget.suspend();
    super.onPause();
  }

  @Override protected void onStart() {
    super.onStart();
    libraryVisible = true;
    syncQueueVisibility();
    synchronized (changes) {
      if (!changes.isEmpty()) main.post(notifyUi);
    }
  }

  @Override protected void onStop() {
    libraryVisible = false;
    syncQueueVisibility();
    cancelLink();
    linksHttp.connectionPool().evictAll();
    main.removeCallbacks(notifyUi);
    covers.evictAll();
    super.onStop();
  }

  @Override public void onPostResume() {
    super.onPostResume();
    if (renderTarget != null) renderTarget.afterFirstFrame();
  }

  @Override protected void onDestroy() {
    libraryVisible = false;
    queueMounted = false;
    syncQueueVisibility();
    if (renderTarget != null) renderTarget.closing();
    copies.shutdownNow();
    queries.shutdown();
    thumbnails.shutdownNow();
    links.shutdownNow();
    super.onDestroy();
    if (renderTarget != null) renderTarget.release();
  }

  private static final class OperationFailed extends IllegalStateException {
    OperationFailed(String message) { super(message); }
  }

  private void call(MethodCall call, MethodChannel.Result result) {
    switch (call.method) {
      case "queueVisibility" -> {
        queueMounted = flag(call, "visible");
        syncQueueVisibility();
        result.success(null);
      }
      case "pickOriginal" -> pickOriginal(call, result);
      case "nativeSettings" -> {
        startActivity(new Intent(this, SettingsActivity.class));
        result.success(null);
      }
      case "notificationPermission" -> {
        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 410);
        result.success(null);
      }
      case "openLink" -> {
        String link = str(call, "link").trim();
        if (link.isEmpty()) {
          result.error("link", "请输入作品分享链接", null);
          return;
        }
        startActivity(new Intent(this, ResourceActivity.class)
            .putExtra("share_link", link).putExtra(ResourceActivity.EXTRA_REFERRER, ResourceActivity.REFERRER_RESOURCE));
        result.success(null);
      }
      case "runtimeMemory" -> queries.execute(() -> {
        if (!libraryVisible) {
          result.success(null);
          return;
        }
        var memory = new Debug.MemoryInfo();
        Debug.getMemoryInfo(memory);
        result.success(memory.getTotalPss() * 1024L);
      });
      case "prepareLinkParser" -> {
        if (!parserPrepared && libraryVisible) {
          parserPrepared = true;
          links.execute(() -> {
            if (libraryVisible) com.hhst.dydownloader.douyin.DouyinDownloader.prepareLinkParser();
          });
        }
        result.success(null);
      }
      case "resolveWorkLink" -> resolveWorkLink(str(call, "link"), number(call, "request"), result);
      case "cancelWorkLink" -> {
        if (linkRequest == number(call, "request")) {
          cancelLink();
          linkedWork = null;
        }
        result.success(null);
      }
      case "workLinkRendered" -> {
        android.util.Log.i("DFPLink", "resultFrameSubmittedMs=" + number(call, "ms"));
        result.success(null);
      }
      case "appearance" -> result.success(prefs().getAll());
      case "setAppearance" -> {
        var edit = prefs().edit();
        for (var setting : ((Map<?, ?>) call.arguments).entrySet()) {
          if (setting.getValue() instanceof Boolean value) edit.putBoolean((String) setting.getKey(), value);
          else if (setting.getValue() instanceof String value) edit.putString((String) setting.getKey(), value);
        }
        edit.apply();
        result.success(null);
      }
      case "haptic" -> {
        if (prefs().getBoolean("haptic", true) && getWindow() != null) {
          getWindow().getDecorView().performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        }
        result.success(null);
      }
      default -> {
        // Snapshot before the page can be dismissed while the query executor is busy.
        var selected = call.method.equals("saveWorkLink") ? linkedWork : null;
        var executor = switch (call.method) {
          case "thumb" -> thumbnails;
          case "retainOriginals", "clearOriginals" -> copies;
          default -> queries;
        };
        executor.execute(() -> {
          try {
            result.success(!libraryVisible && call.method.equals("thumb") ? null : query(call, selected));
          } catch (DownloadQueue.ScheduleUnavailable denied) {
            result.error("schedule", "系统拒绝调度，未加入下载队列。请检查后台权限后重试。", null);
          } catch (OperationFailed rejected) {
            result.error("operation", rejected.getMessage(), null);
          } catch (java.io.FileNotFoundException missing) {
            result.error("unavailable", "原位置不可访问，打开作品重新关联", null);
          } catch (IOException error) {
            result.error("media", "无法读取本地资源", null);
          } catch (RuntimeException error) {
            android.util.Log.w("DouFusionLibrary", "UI command failed: " + call.method + " / " + error.getClass().getSimpleName());
            result.error("library", "操作未完成，请重试", null);
          }
        });
      }
    }
  }

  private void cancelLink() {
    linkSession++;
    linksHttp.dispatcher().cancelAll();
  }

  private void resolveWorkLink(String link, long request, MethodChannel.Result result) {
    cancelLink();
    linkedWork = null;
    linkRequest = request;
    int session = linkSession;
    long queued = android.os.SystemClock.elapsedRealtime();
    links.execute(() -> {
      long started = android.os.SystemClock.elapsedRealtime();
      var stages = new java.util.concurrent.ConcurrentLinkedQueue<String>();
      var client = linksHttp.newBuilder().addInterceptor(chain -> {
        if (!libraryVisible || session != linkSession) {
          chain.call().cancel();
          throw new java.io.InterruptedIOException();
        }
        var url = chain.request().url();
        String stage = url.host().equals("v.douyin.com") ? "redirect"
            : url.encodedPath().contains("device_register") ? "device" : "detail";
        long began = android.os.SystemClock.elapsedRealtime();
        try {
          return chain.proceed(chain.request());
        } finally {
          stages.add(stage + "=" + (android.os.SystemClock.elapsedRealtime() - began));
        }
      }).build();
      try {
        var work = LibraryLink.work(this, link, client);
        if (!libraryVisible || session != linkSession) {
          result.error("link", "解析已暂停，请返回后重新提交链接", null);
        } else if (work == null) {
          result.success(Map.of("advanced", true));
        } else {
          linkedWork = work;
          var item = work.item();
          result.success(Map.of("key", item.key(), "title", blank(item.text()),
              "author", blank(item.authorNickname()), "count", item.childrenNum(),
              "kind", item.imagePost() ? "图集" : "视频"));
        }
      } catch (IllegalArgumentException unsupported) {
        result.error("link", "未识别为支持的作品分享链接", null);
      } catch (Exception failure) {
        result.error("link", session != linkSession ? "解析已暂停，请返回后重新提交链接" : "解析失败，请检查链接、网络或解析设置", null);
      } finally {
        if (session == linkSession) {
          android.util.Log.i("DFPLink", "queueMs=" + (started - queued)
              + " parserMs=" + (android.os.SystemClock.elapsedRealtime() - started)
              + " responseHeadersMs=" + stages);
        }
      }
    });
  }

  private android.content.SharedPreferences prefs() { return getSharedPreferences("library_appearance", MODE_PRIVATE); }

  private Object query(MethodCall call, LibraryLink.ParsedWork selected) throws IOException {
    var database = AppDatabase.getDatabase(getApplicationContext());
    LibraryDao library = database.libraryDao();
    var resources = database.resourceDao();
    long id = number(call, "id");
    switch (call.method) {
      case "home" -> {
        return Map.of("stats", stats(library), "collections", collections(library),
            "recent", recent(library));
      }
      case "stats" -> { return stats(library); }
      case "taskStats" -> {
        var tasks = library.taskTotals();
        return Map.of("active", tasks.active, "failed", tasks.failed);
      }
      case "queue" -> {
        return database.downloadTaskDao().libraryPage(str(call, "status"), offset(call)).stream()
            .map(task -> Map.<String, Object>of(
                "task", task.taskKey, "title", blank(task.text), "author", blank(task.authorNickname),
                "status", blank(task.status), "progress", "DOWNLOADING".equals(task.status)
                    ? DownloadQueue.liveProgress(task.taskKey, task.progress) : task.progress, "error", blank(task.error),
                "saved", task.addedAt, "retries", task.retries)).toList();
      }
      case "queueAction" -> {
        DownloadQueue.initActive(this);
        Number saved = call.argument("saved"), retries = call.argument("retries");
        if (!(call.argument("retry") instanceof Boolean retry)
            || !DownloadQueue.applyLibraryAction(str(call, "task"),
                saved == null ? null : saved.longValue(), call.argument("status"),
                retries == null ? null : retries.intValue(), retry)) {
          throw new OperationFailed("下载记录已变更，请刷新。");
        }
        return true;
      }
      case "savedOriginals" -> {
        int start = offset(call);
        if (start == 0) { archive = null; archiveOffset = 0; }
        if (start != archiveOffset) throw new OperationFailed("原件列表已更新，请重新打开。");
        var next = new java.util.PriorityQueue<Original>(40, ORDER.reversed());
        com.hhst.dydownloader.util.LibraryOriginals.store(this).visit(file -> {
          long time = file.lastModified();
          if ((archive != null && time > archive.time()) || (next.size() == 40 && time < next.peek().time())) return;
          var row = new Original(file.getName(), time, file.length());
          if (archive != null && ORDER.compare(row, archive) <= 0) return;
          next.add(row);
          if (next.size() > 40) next.remove();
        });
        archive = next.peek();
        archiveOffset += next.size();
        return next.stream().sorted(ORDER)
            .map(f -> Map.of("key", f.key(), "saved", f.time(), "bytes", f.bytes())).toList();
      }
      case "closeOriginals" -> { archive = null; archiveOffset = 0; }
      case "viewOriginal" -> {
        var file = com.hhst.dydownloader.util.LibraryOriginals.store(this).archived(str(call, "key"));
        if (file == null) throw new java.io.FileNotFoundException();
        var row = new ResourceEntity();
        row.type = file.getName().endsWith(".mp4") ? com.hhst.dydownloader.model.CardType.VIDEO
            : com.hhst.dydownloader.model.CardType.PHOTO;
        row.isLeaf = true;
        row.text = "应用内原件";
        row.sourceKey = file.getName();
        row.downloadPath = file.getAbsolutePath();
        onUi(() -> PreviewActivity.launch(this, row.toResourceItem(), null));
        return true;
      }
      case "retainOriginals" -> {
        String summary = LibraryCopies.retain(this, id, () -> libraryVisible);
        refreshCopies();
        return summary;
      }
      case "clearOriginals" -> {
        com.hhst.dydownloader.util.LibraryOriginals.store(this).clear();
        BridgeSettings.prefs(this).edit().remove("copyWarning").apply();
        refreshCopies();
        return "已清除应用内副本，相册文件未修改。";
      }
      case "downloadSettings" -> { return LibraryDownloadSettings.read(this); }
      case "setDownloadSetting" -> LibraryDownloadSettings.write(this, str(call, "key"), call.argument("value"));
      case "enableBridge" -> { return BridgeSettings.enable(this, str(call, "signer")); }
      case "disableBridge" -> BridgeSettings.disable(this);
      case "saveWorkLink" -> {
        if (selected == null || !selected.item().key().equals(str(call, "key"))) return false;
        return DownloadQueue.addParsedWork(selected.item(), selected.album(), selected.parsedAt()) > 0;
      }
      case "recent" -> { return recent(library); }
      case "works" -> {
        return works(library.works(str(call, "kind"), str(call, "author"),
            number(call, "since"), number(call, "collection"), str(call, "q"),
            str(call, "sort"), 40, offset(call)));
      }
      case "creators" -> {
        return library.creators(str(call,"q"), str(call,"sort"), str(call,"filter"), 40, offset(call)).stream()
            .map(MediaLibraryActivity::creator).toList();
      }
      case "collections" -> { return collections(library); }
      case "memberships" -> { return library.memberships(id); }
      case "createCollection" -> { return library.createCollection(name(call), flag(call,"tag")); }
      case "renameCollection" -> library.renameCollection(id,name(call));
      case "deleteCollection" -> library.deleteCollection(id);
      case "reorder" -> library.reorder(ids(call));
      case "membership" -> {
        List<Long> works = ids(call);
        if (id == 1L) library.ensureFavorites();
        for (int start=0; start<works.size(); start+=400) {
          List<Long> batch = works.subList(start,Math.min(start+400,works.size()));
          if (flag(call,"add")) library.addMemberships(id,batch,System.currentTimeMillis());
          else library.removeMemberships(id,batch);
        }
      }
      case "creatorState" -> {
        LibraryCreatorState state = new LibraryCreatorState();
        state.accountKey = str(call,"key");
        state.favorite = flag(call,"favorite");
        state.pinned = flag(call,"pinned");
        if (!state.accountKey.isBlank()) library.updateCreator(state);
      }
      case "thumb" -> {
        if (id != 0) return thumbnail(resources, id);
        var file = com.hhst.dydownloader.util.LibraryOriginals.store(this).archived(str(call, "key"));
        if (file == null) throw new java.io.FileNotFoundException();
        return thumbnail(0, file.lastModified(), file.getAbsolutePath());
      }
      case "localDetail" -> {
        var work = resources.getById(id);
        return work == null ? null : localDetail(resources, work);
      }
      case "preview" -> {
        var work = resources.getById(id);
        if (work == null || work.downloadPath == null || StorageReferenceUtils.isRemoteReference(work.downloadPath)) return false;
        work.downloadPath = LibraryCopies.resolve(this, work);
        if (!StorageReferenceUtils.exists(this, work.downloadPath)) return false;
        var item = work.toResourceItem();
        if (!PreviewActivity.canPreview(item)) return false;
        var siblings = work.parentId == 0 || LibraryCopies.extra(work) ? null
            : localSlides(resources.getByParentId(work.parentId)).stream().map(row -> {
              row.downloadPath = LibraryCopies.resolve(this, row);
              return row.toResourceItem();
            }).toList();
        onUi(() -> PreviewActivity.launch(this, item, siblings));
        return true;
      }
      case "share" -> {
        Set<String> files = new LinkedHashSet<>();
        for (long workId : ids(call)) {
          var entity = resources.getById(workId);
          if (entity != null) files.addAll(ResourceActions.resolveLocalMedia(resources, entity.toResourceItem()).references());
        }
        onUi(() -> ResourceActions.share(this, new ResourceActions.LocalMedia("DouFusion", null, List.copyOf(files))));
      }
      case "delete" -> {
        var targets = ResourceActions.deletionTargets(resources, ids(call), call.argument("revisions"));
        if (targets.isEmpty() || !(call.argument("files") instanceof Boolean files)) {
          throw new OperationFailed("作品已变更，请刷新后重新选择。");
        }
        for (var target : targets) {
          if (!ResourceActions.deleteResourceEntity(resources, target, files))
            throw new OperationFailed("部分文件未能删除，请检查相册权限、下载记录及已保留原件。");
        }
      }
      case "original" -> {
        String url = originalUrl(resources.getById(id));
        if (url.isEmpty()) return false;
        openWeb(url);
        return true;
      }
      case "originalUrl" -> { return originalUrl(resources.getById(id)); }
      case "authorLink" -> {
        var key = str(call,"key").split(":", 2);
        if (key.length != 2) return false;
        openWeb(AuthorLinks.buildAuthorUrl(Platform.valueOf(key[0]),key[1]));
        return true;
      }
      default -> throw new IllegalArgumentException("Unknown library action");
    }
    return null;
  }

  private void onUi(Runnable action) {
    main.post(() -> { if (!isFinishing() && !isDestroyed()) action.run(); });
  }

  private void refreshCopies() {
    covers.evictAll();
    dataObserver.onInvalidated(Set.of("resources"));
  }

  private static final int PICK_ORIGINAL = 3217;
  private MethodChannel.Result picking;
  private long pickedId;

  private void pickOriginal(MethodCall call, MethodChannel.Result result) {
    if (picking != null) { result.error("busy", "请选择当前文件", null); return; }
    pickedId = number(call, "id");
    picking = result;
    try {
      startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
          .addCategory(Intent.CATEGORY_OPENABLE).setType(flag(call, "video") ? "video/*" : "image/*"), PICK_ORIGINAL);
    } catch (ActivityNotFoundException unavailable) {
      picking = null;
      result.error("picker", "系统文件选择器不可用", null);
    }
  }

  @Override protected void onActivityResult(int code, int status, Intent data) {
    if (code != PICK_ORIGINAL || picking == null) { super.onActivityResult(code, status, data); return; }
    var result = picking;
    long id = pickedId;
    picking = null;
    Uri source = data == null ? null : data.getData();
    if (status != RESULT_OK || source == null) { result.success(null); return; }
    copies.execute(() -> {
      try {
        String message = LibraryCopies.importPicked(this, id, source);
        refreshCopies();
        result.success(message);
      } catch (IOException | RuntimeException failure) {
        result.error("original", failure instanceof com.hhst.dydownloader.util.OriginalStore.Rejected
            ? failure.getMessage()
            : "读取失败，请选择可访问且未经编辑的原件", null);
      }
    });
  }

  private static List<ResourceEntity> localSlides(List<ResourceEntity> rows) {
    return rows.stream()
        .filter(row -> row.downloadPath != null && !row.downloadPath.isBlank()
            && !StorageReferenceUtils.isRemoteReference(row.downloadPath) && !LibraryCopies.extra(row))
        .sorted(java.util.Comparator.comparingInt(
            row -> Math.max(0, SourceKeyUtils.imageLeafIndex(blank(row.sourceKey)))))
        .toList();
  }

  private Map<String, Object> slide(ResourceEntity row) {
    var copy = LibraryCopies.copy(this, row);
    return Map.of("id", row.id, "width", row.width, "height", row.height,
        "bytes", row.sizeBytes, "kept", copy != null,
        "available", copy != null || StorageReferenceUtils.exists(this, row.downloadPath),
        "video", row.type == com.hhst.dydownloader.model.CardType.VIDEO, "type", LibraryCopies.label(row));
  }

  private Map<String, Object> localDetail(ResourceDao dao, ResourceEntity work) {
    var rows = dao.getByParentId(work.id);
    var slides = localSlides(rows);
    if (slides.isEmpty() && work.downloadPath != null) slides = List.of(work);
    return Map.of("title", blank(work.text), "author", blank(work.authorNickname),
        "saved", work.firstDownloadedAt, "bytes", work.sizeBytes,
        "slides", slides.stream().map(this::slide).toList(),
        "originals", rows.stream().filter(LibraryCopies::extra).map(this::slide).toList());
  }

  private static String blank(String value) { return value == null ? "" : value; }

  private static String originalUrl(ResourceEntity entity) {
    if (entity == null || entity.platform != Platform.DOUYIN || entity.sourceKey == null) return "";
    String workId = entity.sourceKey.split(":", 2)[0];
    if (!workId.matches("[0-9]{1,24}")) return "";
    String route = entity.type == com.hhst.dydownloader.model.CardType.VIDEO ? "video" : "note";
    return "https://www.douyin.com/" + route + "/" + workId;
  }

  private void openWeb(String url) {
    if (url.isBlank()) return;
    onUi(() -> {
      try { startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url))); }
      catch (ActivityNotFoundException noViewer) {
        android.widget.Toast.makeText(this,"没有可打开作品链接的应用",android.widget.Toast.LENGTH_SHORT).show();
      }
    });
  }

  private byte[] thumbnail(ResourceDao dao, long id) throws IOException {
    var row = dao.getById(id);
    if (row == null) return null;
    var candidates = row.isLeaf ? List.of(row) : dao.getByParentId(id);
    if (candidates.isEmpty()) candidates = List.of(row);
    IOException failure = null;
    for (var child : candidates) {
      if (!libraryVisible) return null;
      String ref = LibraryCopies.resolve(this, child);
      if (ref == null || ref.isBlank() || StorageReferenceUtils.isRemoteReference(ref)) continue;
      try {
        var bytes = thumbnail(id, row.createTime, ref);
        if (bytes != null) return bytes;
      } catch (IOException | SecurityException | IllegalArgumentException unavailable) {
        failure = StorageReferenceUtils.exists(this, ref) ? new IOException(unavailable)
            : new java.io.FileNotFoundException();
      }
    }
    if (failure != null) throw failure;
    return null;
  }

  private byte[] thumbnail(long id, long created, String ref) throws IOException {
    String key = id + ":" + created + ":" + ref;
    byte[] cached = covers.get(key);
    if (cached != null || !libraryVisible) return cached;
    ((DYDownloaderApp) getApplication()).ensurePicasso();
    Bitmap image = MediaThumbnails.localThumbnail(ref, 320).get();
    if (!libraryVisible || image == null) return null;
    var buffer = new ByteArrayOutputStream();
    image.compress(Bitmap.CompressFormat.JPEG, 86, buffer);
    byte[] bytes = buffer.toByteArray();
    if (libraryVisible) covers.put(key, bytes);
    return bytes;
  }

  private static Map<String, Object> stats(LibraryDao library) {
    var s = library.totals();
    return Map.ofEntries(Map.entry("works", s.works), Map.entry("creators", s.creators),
        Map.entry("bytes", s.bytes), Map.entry("videos", s.videos), Map.entry("images", s.images),
        Map.entry("albums", s.albums), Map.entry("lives", s.lives), Map.entry("comments", s.comments),
        Map.entry("active", s.active), Map.entry("failed", s.failed), Map.entry("videoBytes", s.videoBytes),
        Map.entry("photoWorks", s.photoWorks), Map.entry("photoBytes", s.photoBytes), Map.entry("motionBytes", s.motionBytes));
  }

  private static List<Map<String, Object>> collections(LibraryDao library) {
    library.ensureFavorites();
    return library.collections().stream().map(c -> Map.<String, Object>of(
        "id", c.id, "name", c.name, "tag", c.tag, "works", c.works, "updated", c.updatedAt,
        "covers", c.covers.isEmpty() ? List.of() : java.util.Arrays.stream(c.covers.split(","))
            .map(Long::parseLong).toList())).toList();
  }

  private static List<Map<String, Object>> recent(LibraryDao library) {
    return works(library.works("", "", 0, 0, "", "", 5, 0));
  }

  private static List<Map<String,Object>> works(List<LibraryWork.Snapshot> page) {
    return page.stream().map(MediaLibraryActivity::work).toList();
  }

  private static Map<String,Object> work(LibraryWork.Snapshot w) {
    var value = new HashMap<String,Object>();
    value.put("id",w.id);
    value.put("title",w.text);
    value.put("author",w.authorNickname);
    value.put("authorKey",w.accountKey);
    value.put("kind",w.kind);
    value.put("count",w.mediaCount);
    // Only standalone files share a decoded cover. Album covers are selected
    // from the work's own children and therefore stay keyed by work ID.
    if (w.isLeaf) value.put("coverRef",w.downloadPath);
    value.put("revision", ResourceActions.deletionRevision(w.createTime, w.downloadPath));
    value.put("comment",w.commentMedia);
    value.put("size",w.sizeBytes);
    value.put("saved",w.savedAt);
    value.put("published",w.publishedAt);
    return value;
  }

  private static Map<String,Object> creator(LibraryDao.Creator c) {
    var value = new HashMap<String,Object>();
    value.put("key",c.accountKey);
    value.put("publicId",c.publicId);
    value.put("name",c.nickname);
    value.put("avatar",c.avatar);
    value.put("works",c.works);
    value.put("bytes",c.bytes);
    value.put("first",c.firstSaved);
    value.put("last",c.lastSaved);
    value.put("favorite",c.favorite);
    value.put("pinned",c.pinned);
    value.put("videos",c.videos);
    value.put("images",c.images);
    value.put("albums",c.albums);
    value.put("lives",c.lives);
    return value;
  }

  private static String name(MethodCall call) {
    String value = str(call,"name").trim();
    if (value.isEmpty()) throw new IllegalArgumentException("Collection name is empty");
    return value;
  }
  private static String str(MethodCall call,String name) {
    Object value = call.argument(name);
    return value instanceof String str ? str : "";
  }
  private static boolean flag(MethodCall call,String name) { return Boolean.TRUE.equals(call.argument(name)); }
  private static long number(MethodCall call,String name) {
    Object value = call.argument(name);
    return value instanceof Number number ? number.longValue() : 0;
  }
  private static int offset(MethodCall call) { return (int) Math.max(0,Math.min(number(call,"offset"),Integer.MAX_VALUE)); }
  private static List<Long> ids(MethodCall call) {
    List<Number> values = call.argument("ids");
    return values == null ? List.of() : values.stream().map(Number::longValue).distinct().toList();
  }
}
