package com.hhst.dydownloader;

import android.app.Activity;
import com.hhst.dydownloader.library.LibraryLock;
import android.app.Application;
import android.os.Bundle;
import androidx.annotation.NonNull;
import com.hhst.dydownloader.library.MediaLibraryActivity;
import com.hhst.dydownloader.douyin.DouyinMobileClient;
import com.squareup.picasso.LruCache;
import com.squareup.picasso.OkHttp3Downloader;
import com.squareup.picasso.Picasso;
import java.io.File;
import java.util.concurrent.TimeUnit;
import okhttp3.Cache;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;

public class DYDownloaderApp extends Application {
  private static DYDownloaderApp instance;
  private int startedActivities;
  private boolean clipboardCheckPending = true;
  private boolean picassoInitialized;
  private volatile LruCache imageCache;

  public static DYDownloaderApp getInstance() {
    return instance;
  }

  @Override
  public void onCreate() {
    super.onCreate();
    instance = this;
    AppLocaleManager.applySavedLocale(this);
    DouyinMobileClient.setDeviceStore(
        new DouyinMobileClient.DeviceStore() {
          @Override
          public String load() {
            return AppPrefs.getDouyinMobileDevice(DYDownloaderApp.this);
          }

          @Override
          public void save(String value) {
            AppPrefs.setDouyinMobileDevice(DYDownloaderApp.this, value);
          }
        });
    registerActivityLifecycleCallbacks(
        new ActivityLifecycleCallbacks() {
          @Override
          public void onActivityPreCreated(@NonNull Activity activity, Bundle savedInstanceState) {
            if (activity instanceof MediaLibraryActivity || activity instanceof com.hhst.dydownloader.fusion.BridgeRecovery) return;
            ensurePicasso();
          }

          @Override
          public void onActivityCreated(@NonNull Activity activity, Bundle savedInstanceState) {}

          @Override
          public void onActivityPreStarted(@NonNull Activity activity){LibraryLock.preStart(activity);}

          @Override
          public void onActivityStarted(@NonNull Activity activity) {
            if (startedActivities == 0) {
              clipboardCheckPending = true;
            }
            startedActivities++;
          }

          @Override
          public void onActivityResumed(@NonNull Activity activity) {LibraryLock.resumed(activity);}

          @Override
          public void onActivityPaused(@NonNull Activity activity) {}

          @Override
          public void onActivityStopped(@NonNull Activity activity) {
            startedActivities = Math.max(0, startedActivities - 1);
            if (startedActivities == 0 && !activity.isChangingConfigurations()) LibraryLock.background();
            if (startedActivities == 0 && imageCache != null) imageCache.clear();
          }

          @Override
          public void onActivitySaveInstanceState(
              @NonNull Activity activity, @NonNull Bundle outState) {}

          @Override
          public void onActivityDestroyed(@NonNull Activity activity) {LibraryLock.destroyed(activity);}
        });
  }

  public boolean consumeClipboardCheckPending() {
    boolean current = clipboardCheckPending;
    clipboardCheckPending = false;
    return current;
  }

  public synchronized void ensurePicasso() {
    if (picassoInitialized) return;
    initPicasso();
    picassoInitialized = true;
  }

  private void initPicasso() {
    OkHttpClient client =
        new OkHttpClient.Builder()
            .connectionPool(new ConnectionPool(6, 5, TimeUnit.MINUTES))
            .cache(new Cache(new File(getCacheDir(), "picasso-http"), 64L * 1024L * 1024L))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();
    try {
      imageCache = new LruCache(Math.min(24 * 1024 * 1024,
          (int) (Runtime.getRuntime().maxMemory() / 7)));
      Picasso.setSingletonInstance(
          new Picasso.Builder(this)
              .addRequestHandler(new com.hhst.dydownloader.util.MediaThumbnails(this))
              .downloader(new OkHttp3Downloader(client))
              .memoryCache(imageCache)
              .build());
    } catch (IllegalStateException ignored) {
    }
  }
}
