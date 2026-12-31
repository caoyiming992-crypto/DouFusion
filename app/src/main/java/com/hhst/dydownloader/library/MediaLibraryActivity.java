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
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

/** UI-only adapter. The Flutter engine lives in this launcher's activity lifecycle. */
public final class MediaLibraryActivity extends FlutterActivity {
  private final ExecutorService copies = idleExecutor(1);
  private volatile SmartGroups.Availability availability = new SmartGroups.Availability();
  private volatile int previewSerial;
  private volatile String cancelClip="";
  @Override protected void onResume(){
    availability = new SmartGroups.Availability();
    super.onResume();
  }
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
  private volatile TasteStore taste;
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
      "resources", "library_collections", "library_memberships", "library_creator_state", "download_tasks", "ai_hit", "ai_state", "preview_frames") {
    @Override public void onInvalidated(@NonNull Set<String> tables) {
      if(tables.size()==1&&tables.contains("preview_frames")&&PreviewJob.backfill(PreviewJob.prefs(MediaLibraryActivity.this)))return;
      synchronized (changes) {
        if(tables.contains("resources")) availability = new SmartGroups.Availability();
        if(tables.contains("resources")||tables.contains("ai_hit")||tables.contains("library_memberships"))taste=null;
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

  private boolean backgroundBackfill;
  private final java.util.function.Consumer<Set<String>> previewBatch=dataObserver::onInvalidated;
  private final android.content.SharedPreferences.OnSharedPreferenceChangeListener previewUpdates=(p,key)->{
    if("backfill".equals(key)||"previewPaused".equals(key)||"previews".equals(key)){
      dataObserver.onInvalidated(Set.of("preview_progress","preview_summary"));
    }else if("previewDone".equals(key)||"previewWait".equals(key)||"previewWarning".equals(key)){
      dataObserver.onInvalidated(Set.of("preview_progress"));
    }
  };
  private final Runnable lessonUpdates=()->dataObserver.onInvalidated(AnalysisJob.ruleWrites.getAndSet(false)?Set.of("learning","rules"):Set.of("learning"));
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
    AnalysisJob.observe(lessonUpdates);
    AnalysisJob.visible(this,true);
    PreviewJob.observe(previewBatch,true);
    PreviewJob.prefs(this).registerOnSharedPreferenceChangeListener(previewUpdates);
    PreviewJob.resume(this);
    libraryVisible = true;
    if(backgroundBackfill){
      backgroundBackfill=false;
      dataObserver.onInvalidated(Set.of("preview_ready","preview_progress"));
    }
    syncQueueVisibility();
    synchronized (changes) {
      if (!changes.isEmpty()) main.post(notifyUi);
    }
  }

  @Override protected void onStop() {
    libraryVisible = false;
    backgroundBackfill=PreviewJob.backfill(PreviewJob.prefs(this));
    PreviewJob.observe(previewBatch,false);
    PreviewJob.prefs(this).unregisterOnSharedPreferenceChangeListener(previewUpdates);
    syncQueueVisibility();
    cancelLink();
    linksHttp.connectionPool().evictAll();
    main.removeCallbacks(notifyUi);
    covers.evictAll();
    AnalysisJob.visible(this,false);
    taste=null;
    super.onStop();
  }

  @Override public void onPostResume() {
    super.onPostResume();
    if (renderTarget != null) renderTarget.afterFirstFrame();
    finishExport();
  }

  @Override protected void onDestroy() {
    libraryVisible = false;
    queueMounted = false;
    syncQueueVisibility();
    if (renderTarget != null) renderTarget.closing();
    copies.shutdownNow();
    queries.shutdown();
    thumbnails.shutdownNow();
    if(exporting!=null)cancelExport();
    links.shutdownNow();
    super.onDestroy();
    if (renderTarget != null) renderTarget.release();
  }

  private static final class OperationFailed extends IllegalStateException {
    OperationFailed(String message) { super(message); }
  }

  private void call(MethodCall call, MethodChannel.Result result) {
    switch (call.method) {
      case "exportBlind","export231" -> {
        if(exporting!=null||LibraryLock.blocked(this)){result.success(false);return;}
        exporting=result;
        exportSpec=call;
        try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,call.method.equals("export231")?"DouFusion-diagnostics.zip":"blind.jsonl"),call.method.equals("export231")?3220:3218);}
        catch(android.content.ActivityNotFoundException e){exporting=null;exportSpec=null;result.success(false);}
      }
      case "queueVisibility" -> {
        queueMounted = flag(call, "visible");
        syncQueueVisibility();
        result.success(null);
      }
      case "libraryLock" -> LibraryLock.configure(this,flag(call,"value"),result);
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
          if (setting.getValue()==null) edit.remove((String)setting.getKey());
          else if (setting.getValue() instanceof Boolean value) edit.putBoolean((String) setting.getKey(), value);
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
          case "thumb","aiFrame","avatar" -> thumbnails;
          case "miss250","region250","save250","boxFrame","tune241","study241","duel23","blind","quote23","similar23","matches240","recalc23","train23" -> links;
          case "aiAction" -> Set.of("box241","compare","models","test").contains(str(call,"action"))?links:queries;
          case "retainOriginals", "clearOriginals" -> copies;
          default -> queries;
        };
        int request = call.method.equals("groupPreview") ? ++previewSerial : 0;
        executor.execute(() -> {
          try {
            if(request!=0 && (request!=previewSerial || !libraryVisible)){result.success(null);return;}
            result.success(!libraryVisible && (call.method.equals("thumb")||call.method.equals("aiFrame")) ? null : query(call, selected));
          } catch (DownloadQueue.ScheduleUnavailable denied) {
            result.error("schedule", "系统拒绝调度，未加入下载队列。请检查后台权限后重试。", null);
          } catch (AiLibrary.Halt rejected) { result.error("analysis",rejected.getMessage(),null);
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
      case "previewSettings" -> {
        var settings=PreviewJob.settings(this,Boolean.TRUE.equals(call.argument("progress")));
        settings.put("lockedDevice",LibraryLock.localConsent(this));
        return settings;
      }
      case "previewAction" -> {
        String command=str(call,"action");
        if(command.equals("lockedDevice")){
          if(!libraryVisible||LibraryLock.blocked(this)||!PreviewJob.prefs(this).getBoolean("libraryLock",false))
            throw new IllegalStateException("请先解锁媒体库");
          if(!PreviewJob.prefs(this).edit().putBoolean("lockedDevice",number(call,"value")==1).commit())
            throw new IllegalStateException("设置未保存");
          AnalysisJob.reconcile(this);
          return true;
        }
        PreviewJob.command(this,command,(int)number(call,"value"));
        if(command.equals("clear")||command.equals("mode"))refreshCopies();
        if(command.equals("clear"))dataObserver.onInvalidated(Set.of("preview_ready","preview_summary"));
        return true;
      }
      case "avatar" -> {
        String url=str(call,"url");
        if(!url.startsWith("https://"))return null;
        var idx=new AiIndex(database);
        long work=idx.value("SELECT id FROM resources WHERE avatar=? AND parentId=0 ORDER BY id DESC LIMIT 1",url);
        if(work==0)return null;
        var row=resources.getById(work);
        if(row==null)return null;
        byte[] bytes=call.argument("bytes");
        if(bytes==null)return PreviewJob.read(this,work,-2);
        if(bytes.length>0&&bytes.length<=2097152&&PreviewJob.keep(this)){
          var image=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)),
            (decoder,info,source)->{
              var size=info.getSize();decoder.setTargetSampleSize(Math.max(1,Math.max(size.getWidth(),size.getHeight())/144));
              decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
            });
          PreviewJob.save(this,row,-2,0,image,PreviewJob.prefs(this).getLong("previewEpoch",0));
        }
        return null;
      }
      case "aiAction" -> {
        taste=null;
        var ai=new AiLibrary(this);
        var result=ai.post(call,ids(call));
        if("edit231".equals(call.argument("action"))&&Boolean.TRUE.equals(call.argument("receipt")))
          return Map.of("message",result,"items",ai.decisions,"saved",ai.committedEdit!=null,"batch",Objects.requireNonNullElse(ai.committedEdit,0L));
        return result;
      }
      case "privateTaste" -> {
        var view=taste;
        if(view==null||!view.today.equals(java.time.LocalDate.now())||!view.zone.equals(java.time.ZoneId.systemDefault()))
          taste=view=new TasteStore(new AiLibrary(this));
        return view.page(call,()->libraryVisible);
      }
      case "ruleInfo" -> {return new AiLibrary(this).ruleInfo();}
      case "blind" -> {
        var owner=new AiLibrary(this);
        return new Blind(owner,()->{
          if(!libraryVisible||LibraryLock.blocked(this)||owner.index.busy())throw new AiLibrary.Halt("请解锁，并在下载结束后于前台操作");
        }).page(call);
      }
      case "duel23" -> {
        var owner=new AiLibrary(this);
        return Duel23.run(owner,call,ids(call),()->{
          if(!libraryVisible||LibraryLock.blocked(this)||owner.index.busy())throw new AiLibrary.Halt("已暂停 · 下载优先或页面已关闭");
        });
      }
      case "stop23" -> {Duel23.cancelled=str(call,"trial");return true;}
      case "aiSettings" -> {
        var ai=new AiLibrary(this);
        var info=ai.settings();
        if(flag(call,"queue")&&(long)info.get("remaining")>0){
          var quote=new Quote23(ai).quote(0,false,false,List.of());
          if((boolean)quote.get("valid")){info.put("estimate",quote.get("cost"));info.put("estimateFrames",quote.get("frames"));}
        }
        return info;
      }
      case "tagShelf" -> {return new SmartGroups(new AiLibrary(this),availability).shelf();}
      case "usedTag" -> {
        AiLibrary.prefs(this).edit().putLong("used."+str(call,"tag"),System.currentTimeMillis()).apply();
        return null;
      }
      case "proposals241" -> {return new Study241(new AiLibrary(this)).proposals(offset(call));}
      case "dryScope" -> {return new Trial241(new AiLibrary(this)).scope(call);}
      case "dry241" -> {return new Trial241(new AiLibrary(this)).page(call);}
      case "region250" -> {return new Find250(new AiLibrary(this)).region(call);}
      case "perf250" -> {
        return new AiLibrary(this).index.rows("""
          SELECT ended-started elapsed,frames,attempt FROM df_run
          WHERE provider='本机' AND status IN ('完成','部分完成')
            AND started>0 AND ended>=started AND frames>0
          ORDER BY changed DESC LIMIT 100
          """);
      }
      case "miss250" -> {return new Find250(new AiLibrary(this)).misses(str(call,"tag"));}
      case "save250" -> {
        String token=str(call,"token");
        return Clip250.save(new AiLibrary(this),call.argument("box"),Boolean.TRUE.equals(call.argument("movie")),()->{
          if(!libraryVisible||token.equals(cancelClip))throw new AiLibrary.Halt("已取消另存");
        });
      }
      case "cancelClip" -> {cancelClip=str(call,"token");return true;}
      case "boxFrame" -> {return new Region241(new AiLibrary(this)).frame(call);}
      case "boxes241" -> {return new Boxes241(new AiLibrary(this)).list(id);}
      case "tune241" -> {return Tune241.status(new AiLibrary(this),str(call,"tag"),str(call,"mode"));}
      case "ruleHint241" -> {return new Rule241(new AiLibrary(this)).hint(str(call,"type"),str(call,"tag"));}
      case "rules241" -> {return new Rule241(new AiLibrary(this)).page(call.argument("work") instanceof Number n?n.longValue():0);}
      case "study241" -> {return new Study241(new AiLibrary(this)).inspect();}
      case "phase241" -> {return new Study241(new AiLibrary(this)).status();}
      case "summary240" -> {return new Catalog231(new AiLibrary(this)).learning(offset(call));}
      case "saveShortcuts" -> {return new SmartGroups(new AiLibrary(this)).saveShortcuts(call.arguments);}
      case "creatorGroups" -> {return new SmartGroups(new AiLibrary(this)).people(call);}
      case "groupCenter", "groupPreview", "groupEdit", "wordImpact" -> {
        var groups=new SmartGroups(new AiLibrary(this),availability);
        return switch(call.method){
          case "groupCenter" -> groups.center(call);
          case "groupPreview" -> groups.preview(call);
          case "wordImpact" -> Map.of("rules",groups.references(str(call,"key")),"works",groups.matches(str(call,"key")));
          default -> groups.edit(call);
        };
      }
      case "mode240" -> {return new AiLibrary(this).mode();}
      case "overview240" -> {return Catalog231.overview(new AiIndex(database));}
      case "brief231" -> {return new AiIndex(database).value("SELECT count(*) FROM ai_state WHERE status IN ('待分析','分析中','提取中','限流')");}
      case "replies231" -> {return Reply231.detail(new AiLibrary(this),id,offset(call),false);}
      case "finalText240" -> {return Reply231.saved(new AiLibrary(this),id,str(call,"request"));}
      case "why240" -> {return Reply231.explain(new AiLibrary(this),id,str(call,"request"),str(call,"tag"));}
      case "parseReply" -> {return Reply231.reparse(new AiLibrary(this),id,str(call,"request"));}
      case "safeReply" -> {return Diagnostics240.snippet(new AiLibrary(this),id,str(call,"request"));}
      case "catalog231" -> {return new Catalog231(new AiLibrary(this)).catalog(id,ids(call));}
      case "events231" -> {return new Catalog231(new AiLibrary(this)).events(offset(call));}
      case "tasks231" -> {return new Catalog231(new AiLibrary(this)).tasks(offset(call),str(call,"tab"));}
      case "plan231" -> {return new Order231(new AiLibrary(this)).preview(Order231.scope(call));}
      case "train23" -> {
        return new Training23(new AiLibrary(this)).page(id,()->{
          if(!libraryVisible||LibraryLock.blocked(this)||new AiIndex(database).busy()||getSystemService(android.os.PowerManager.class).getCurrentThermalStatus()>=android.os.PowerManager.THERMAL_STATUS_MODERATE)
            throw new AiLibrary.Halt("已暂停");
        });
      }
      case "local23" -> {
        if(Boolean.TRUE.equals(call.argument("learnOnly"))){
          var p=AiLibrary.prefs(this);
          return Map.of("learn",p.getBoolean("learn",false),"learnChosen",p.contains("learn"));
        }
        var ai=new AiLibrary(this);var local=new Local23(ai);
        var checks=new ArrayList<Map<String,Object>>();
        for(var r:ai.index.rows("SELECT tag FROM df_private UNION SELECT tag FROM ai_feedback WHERE learn=1 UNION SELECT tag FROM df_prediction EXCEPT SELECT tag FROM df_limited"))
          checks.add(local.validation((String)r.get("tag")));
        return Map.of("checks",checks,"learn",ai.shared.getBoolean("learn",false),"personal",ai.shared.getBoolean("personal",true),
          "stats",new AiReview(ai).stats(),"revision",local.revision(),"history",new Training23(ai).status());
      }
      case "recalc23" -> {return new Local23(new AiLibrary(this)).recalc(ids(call),Boolean.TRUE.equals(call.argument("apply")),number(call,"revision"));}
      case "quote23" -> {
        var ai=new AiLibrary(this);
        var selection=ids(call);
        boolean exact=Boolean.TRUE.equals(call.argument("exact"));
        return new Quote23(ai).quote(offset(call),Boolean.TRUE.equals(call.argument("video")),exact,selection);
      }
      case "matches240" -> {
        var result=new Local23(new AiLibrary(this)).neighbors(id,str(call,"focus"));
        return Map.of("ids",result.ids(),"basis",result.basis(),"indexed",result.indexed(),"pending",result.pending(),"interrupted",result.interrupted());
      }
      case "similar23" -> {return new Local23(new AiLibrary(this)).similar(id,str(call,"focus"));}
      case "aiDetail" -> {
        var ai=new AiIndex(database);
        var state=ai.rows("""
            SELECT s.provider,s.target,s.version,s.status,s.summary,coalesce(v.source,0) adult
            FROM ai_state s LEFT JOIN df_scope v ON v.work=s.work AND v.active=1
            WHERE s.work=? ORDER BY CASE s.provider WHEN ? THEN 0 WHEN '本机' THEN 1 ELSE 2 END,s.generation DESC
            """,id,AiLibrary.current(this));
        var hits=ai.evidence(id);
        var tags=new LinkedHashSet<String>();
        for(var h:hits)if((long)h.get("manual")>=0)tags.add((String)h.get("tag"));
        return Map.of("issues",ai.rows("""
            SELECT i.*,s.status taskStatus,i.provider=? selected FROM df_issue i JOIN ai_state s
            ON i.work=s.work AND i.provider=s.provider AND i.task=s.generation
            WHERE i.work=? AND s.status NOT IN ('已取消','已忽略','完成','待分析','提取中','分析中','手动设置')
            ORDER BY selected DESC,i.stamp DESC
            """,AiLibrary.current(this),id),"visible",new ArrayList<>(AiRules.visible(tags)),"lanes",state,"source",ai.value("SELECT source FROM df_scope WHERE work=? AND (active=1 OR source=-1)",id),"state",state.isEmpty()?Map.of():state.get(0),"hits",hits,"first",new ArrayList<>(Device231.preview(new AiLibrary(this),id)),"review",new AiReview(new AiLibrary(this)).detail(id),
            "calls",ai.rows("SELECT provider,model,stamp,input+output tokens,amount,pending FROM ai_usage WHERE work=? ORDER BY stamp DESC LIMIT 12",id));
      }
      case "aiFrame" -> {
        var row=resources.getById(id);
        if(row==null||row.downloadPath==null||StorageReferenceUtils.isRemoteReference(row.downloadPath))return null;
        long ms=number(call,"atMs");
        if(Boolean.TRUE.equals(call.argument("practice"))){
          try{return AiFrames.thumb(this,row,ms,896);}
          catch(IOException|SecurityException gone){
            var saved=PreviewJob.read(this,id,ms);
            if(saved!=null)return saved;
            throw gone;
          }
        }
        var bytes=PreviewJob.read(this,id,ms);
        return bytes!=null?bytes:AiFrames.thumb(this,row,ms,368);
      }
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
      case "previewDurations" -> { return previewDurations(database,ids(call).toArray()); }
      case "works" -> {
        if(!str(call,"q").isBlank()||call.hasArgument("all")||call.hasArgument("rule")||call.hasArgument("orderIds")||number(call,"days")>0){
          var ai=new AiLibrary(this);
          var aliases=ai.vocab.path("别名");
          var prepared=new SmartGroups(ai,availability).prepare(call.arguments);
          var page=works(database,library.filtered(AiIndex.filter(prepared,offset(call),aliases)));
          ai.index.attach(page,prepared,aliases);
          return page;
        }
        return works(database,library.works(str(call, "kind"), str(call, "author"),
            number(call, "since"), number(call, "collection"), str(call, "q"),
            str(call, "sort"), 40, offset(call)));
      }
      case "creators" -> {
        String group=str(call,"creatorGroup");
        String members=group.isEmpty()?"":new SmartGroups(new AiLibrary(this)).members(group);
        var people=library.creatorsIn(str(call,"q"),str(call,"sort"),str(call,"filter"),Boolean.TRUE.equals(call.argument("home"))?10:40,offset(call),members).stream()
            .map(MediaLibraryActivity::creator).toList();
        if(!people.isEmpty()&&Boolean.TRUE.equals(call.argument("covers"))){
          var keys=people.stream().map(x->x.get("key")).toArray();
          var covers=new HashMap<String,List<Long>>();
          for(var cover:new AiIndex(database).rows("SELECT accountKey,id FROM (SELECT accountKey,id,"
              +"row_number() OVER(PARTITION BY accountKey ORDER BY savedAt DESC,id DESC) pos FROM library_works WHERE accountKey IN ("
              +AiIndex.marks(keys.length)+")) WHERE pos<=3 ORDER BY pos",keys))
            covers.computeIfAbsent((String)cover.get("accountKey"),k->new ArrayList<>()).add((Long)cover.get("id"));
          for(var person:people) person.put("covers",covers.get(person.get("key")));
        }
        return people;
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
        var root = resources.getById(id);
        var work = root!=null && Boolean.TRUE.equals(call.argument("whole")) && !root.isLeaf
            ? localSlides(resources.getByParentId(id)).stream().filter(row->row.type==com.hhst.dydownloader.model.CardType.VIDEO).findFirst().orElse(root)
            : root;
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
        boolean paused=Boolean.TRUE.equals(call.argument("paused")),training=Boolean.TRUE.equals(call.argument("training"));
        onUi(() -> PreviewActivity.launch(this, item, siblings,call.hasArgument("seekMs")?(int)number(call,"seekMs"):-2,work.parentId>0?work.parentId:work.id,paused,training,(int)number(call,"loopEndMs")));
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
  private MethodChannel.Result picking,exporting;
  private MethodCall exportSpec;
  private Uri destination;

  private void cancelExport(){
    var reply=exporting;exporting=null;exportSpec=null;destination=null;
    reply.success(false);
  }
  void finishExport(){
    if(exporting==null||destination==null||LibraryLock.blocked(this))return;
    var reply=exporting;var target=destination;var spec=exportSpec;
    exporting=null;destination=null;exportSpec=null;
    links.execute(()->{
      try{
        var ai=new AiLibrary(this);
        if(LibraryLock.blocked(this)){reply.success(false);return;}
        try(var stream=getContentResolver().openOutputStream(target,"wt")){
          if(stream==null)throw new IOException();
          if(spec.method.equals("export231")){
            Diagnostics240.pack(ai,stream,str(spec,"mode"),number(spec,"id"),str(spec,"batch"),str(spec,"request"),str(spec,"confirmed"));
          }else stream.write(new Blind(ai,()->{}).export().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        reply.success(true);
      }catch(IOException|SecurityException|android.database.sqlite.SQLiteException failure){
        // No local plaintext spool. This URI was newly created by ACTION_CREATE_DOCUMENT.
        try{android.provider.DocumentsContract.deleteDocument(getContentResolver(),target);}
        catch(java.io.FileNotFoundException|SecurityException|UnsupportedOperationException cleanup){
          reply.error("write","导出失败，请在所选目录检查未写完的文件",null);return;
        }
        reply.error("write","导出失败，请检查可用空间或重新解锁",null);
      }
    });
  }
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
    if(code==3219){
      if(status==RESULT_OK&&data!=null&&channel!=null&&data.getBooleanExtra("trainingNext",false)){channel.invokeMethod("trainingNext",null);return;}
      if(status==RESULT_OK&&data!=null&&channel!=null){
        if(data.hasExtra("lesson"))channel.invokeMethod("teach241",Map.of("id",data.getLongExtra("lesson",0),"item",data.getLongExtra("item",0),
          "seekMs",data.getIntExtra("seek",-1),"paused",data.getBooleanExtra("video",false),"training",data.getBooleanExtra("training",false)));
        else channel.invokeMethod("inspect23",data.getLongExtra("editWork",0));
      }
      return;
    }
    if((code==3218||code==3220)&&exporting!=null){
      if(status!=RESULT_OK||data==null||data.getData()==null){cancelExport();return;}
      destination=data.getData();
      // Returning from a system picker may require re-authentication first.
      finishExport();
      return;
    }
    if (code != PICK_ORIGINAL || picking == null) { super.onActivityResult(code, status, data); return; }
    var result = picking;
    long id = pickedId;
    picking = null;
    Uri source = data == null ? null : data.getData();
    if (status != RESULT_OK || source == null) { result.success(null); return; }
    copies.execute(() -> {
      try {
        String message = LibraryCopies.importPicked(this, id, source);
        var row=AppDatabase.getDatabase(this).resourceDao().getById(id);
        if(row!=null){
          PreviewJob.saved(this,java.util.Collections.singletonMap(row.downloadPath,null));
          Training23.available(this,row.parentId>0?row.parentId:id);
        }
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
    var frames=PreviewJob.frames(this,row);
    boolean ok=copy!=null||StorageReferenceUtils.exists(this,row.downloadPath);
    var value=new HashMap<String,Object>();
    value.put("frames",frames);
    value.put("state",copy!=null?"副本可用":ok?"原件可用":frames.isEmpty()?"无预览 · 需关联":"仅预览");
    value.putAll(Map.of("id", row.id, "width", row.width, "height", row.height,
        "bytes", row.sizeBytes, "kept", copy != null,
        "available",ok,
        "video", row.type == com.hhst.dydownloader.model.CardType.VIDEO, "type", LibraryCopies.label(row)));
    return value;
  }

  private Map<String, Object> localDetail(ResourceDao dao, ResourceEntity work) {
    var rows = dao.getByParentId(work.id);
    var slides = localSlides(rows);
    if (work.downloadPath != null) {
      if(slides.isEmpty())slides=List.of(work);
      else if(coverOnly(work,rows)){
        slides=new ArrayList<>(slides);
        slides.add(0,work);
      }
    }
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

  private static boolean coverOnly(ResourceEntity work,List<ResourceEntity> children){
    return work.type==com.hhst.dydownloader.model.CardType.VIDEO && !children.isEmpty()
        && children.stream().allMatch(c->c.sourceKey!=null&&c.sourceKey.endsWith("#cover"));
  }

  private byte[] thumbnail(ResourceDao dao, long id) throws IOException {
    var row = dao.getById(id);
    if (row == null) return null;
    var candidates = row.isLeaf ? List.of(row) : dao.getByParentId(id);
    if (candidates.isEmpty()) candidates = List.of(row);
    else if(!row.isLeaf&&coverOnly(row,candidates)){
      candidates=new ArrayList<>(candidates);
      candidates.add(row);
    }
    IOException failure = null;
    for (var child : candidates) {
      if (!libraryVisible) return null;
      var frames=PreviewJob.frames(this,child);
      if(!frames.isEmpty()){
        for(var frame:frames){
          var local=PreviewJob.read(this,(long)frame.get("item"),(long)frame.get("atMs"));
          if(local!=null&&local.length>0){
            var bounds=new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            android.graphics.BitmapFactory.decodeByteArray(local,0,local.length,bounds);
            if(bounds.outWidth>0&&bounds.outHeight>0)return local;
          }
        }
      }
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

  private List<Map<String, Object>> recent(LibraryDao library) {
    return works(AppDatabase.getDatabase(this),library.works("", "", 0, 0, "", "", 8, 0));
  }

  private static List<Map<String,Object>> previewDurations(AppDatabase database,Object[] ids){
    if(ids.length==0)return List.of();
    // Downloads can be roots with a separate file row. Standalone imports use the root itself.
    var slots=java.util.Collections.nCopies(ids.length,"(?)");
    String sql="WITH video(root) AS (VALUES "+String.join(",",slots)+") "+
        " SELECT v.root,max(p.duration) ms FROM video v JOIN resources r ON r.id=v.root OR r.parentId=v.root "+
        " JOIN preview_frames p ON p.item=r.id AND p.atMs>=0 AND p.duration>0 GROUP BY v.root";
    return new AiIndex(database).rows(sql,ids);
  }

  private List<Map<String,Object>> works(AppDatabase database,List<LibraryWork.Snapshot> page) {
    var values=page.stream().map(MediaLibraryActivity::work).toList();
    if(!values.isEmpty()){
      var index=new AiIndex(database);
      var keys=page.stream().map(w->w.id).toArray();
      var marks=AiIndex.marks(keys.length);
      var states=new HashMap<Object,java.util.StringJoiner>();
      for(var row:index.rows("SELECT s.work,s.provider,s.status FROM ai_state s WHERE s.work IN ("+marks+") ORDER BY s.work,s.provider",keys)){
        var join=states.computeIfAbsent(row.get("work"),k->new java.util.StringJoiner(" · "));
        join.add((row.get("provider").equals(Device231.LOCAL)?"本机":"云端")+row.get("status"));
      }
      var tags=new HashMap<Object,Set<String>>();
      for(var h:index.rows("SELECT h.work,h.tag,max(h.manual) priority FROM ai_hit h WHERE h.work IN ("+marks+") AND "
            +AiIndex.ACTIVE+" GROUP BY h.work,h.tag ORDER BY priority DESC,h.tag",keys))
        tags.computeIfAbsent(h.get("work"),k->new LinkedHashSet<>()).add((String)h.get("tag"));
      var names=AiLibrary.prefs(this);
      for(var v:values){
        Object id=v.get("id");
        if(states.containsKey(id))v.put("analysis",states.get(id).toString());
        if(tags.containsKey(id))v.put("labels",AiRules.visible(tags.get(id)).stream()
            .map(k->names.getString("show."+k,k)).toList());
      }
    }
    var ids=page.stream().filter(w->"video".equals(w.kind)).map(w->w.id).toArray();
    if(ids.length>0){
      var durations=new HashMap<Object,Object>();
      for(var r:previewDurations(database,ids))durations.put(r.get("root"),r.get("ms"));
      for(var v:values)v.put("duration",durations.get(v.get("id")));
    }
    return values;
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
