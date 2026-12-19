package com.hhst.dydownloader.fusion;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.app.Notification;
import com.hhst.dydownloader.library.MediaLibraryActivity;
import com.hhst.dydownloader.R;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.manager.DownloadTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class DownloadNotices {
  private static final String CHANNEL = "doufusion_downloads";
  private DownloadNotices() {}

  // Android's notification service can block in Binder. Never wait inside the album progress lock.
  private static final ScheduledThreadPoolExecutor DELIVERY = new ScheduledThreadPoolExecutor(
      1, action -> {
        var thread = new Thread(action, "dy-notices");
        thread.setDaemon(true);
        return thread;
      });
  static {
    DELIVERY.setRemoveOnCancelPolicy(true);
    DELIVERY.setKeepAliveTime(2, TimeUnit.SECONDS);
    DELIVERY.allowCoreThreadTimeOut(true);
  }
  private static boolean channelCreated;
  private static ScheduledFuture<?> firstProgress;
  private static DownloadTask progressOwner;

  private static synchronized void clearStart(DownloadTask task) {
    if (progressOwner == task) {
      firstProgress.cancel(false);
      progressOwner = null;
      firstProgress = null;
    }
  }

  private static synchronized void scheduleStart(Context context, DownloadTask task) {
    if (firstProgress != null) firstProgress.cancel(false);
    progressOwner = task;
    firstProgress = DELIVERY.schedule(() -> {
      if (task.getStatus() == DownloadTask.Status.DOWNLOADING && DownloadQueue.contains(task)
          && task.delayedProgressNoticeDue(android.os.SystemClock.elapsedRealtime())) {
        var snapshot = task.copy();
        if (snapshot.getStatus() == DownloadTask.Status.DOWNLOADING) deliver(context, snapshot);
      }
    }, DownloadTask.PROGRESS_INTERVAL_MS, TimeUnit.MILLISECONDS);
  }

  static void dispatch(Runnable action, boolean wait) {
    if (wait) CompletableFuture.runAsync(action, DELIVERY).join();
    else DELIVERY.execute(action);
  }

  public static void post(Context context, DownloadTask task) {
    boolean active = task.getStatus() == DownloadTask.Status.DOWNLOADING;
    if (active && !task.progressNoticeDue(android.os.SystemClock.elapsedRealtime())) return;
    if (active) {
      // Disabled progress must not spin up a delivery thread for each 10% bucket.
      // The terminal notice still runs in order to clear a previously visible entry.
      try {
        if (!BridgeSettings.prefs(context).getBoolean("notifications", true)) {
          clearStart(task);
          return;
        }
        if (task.getProgress() == 0) {
          scheduleStart(context, task);
          return;
        }
      } catch (RuntimeException unavailable) {
        android.util.Log.w("DFPNotices", "Could not schedule download notification", unavailable);
        return;
      }
    }
    clearStart(task);
    if (active && !DELIVERY.getQueue().isEmpty()) return;
    var snapshot = task.copy();
    dispatch(() -> {
      if (DownloadQueue.contains(task)) deliver(context, snapshot);
    }, !active);
  }

  private static void deliver(Context context, DownloadTask task) {
    try {
      postIfAllowed(context, task);
    } catch (RuntimeException unavailable) {
      android.util.Log.w("DFPNotices", "Could not post download notification", unavailable);
    }
  }

  private static void postIfAllowed(Context context, DownloadTask task) {
    int progress = task.getProgress();
    boolean working = task.getStatus() == DownloadTask.Status.DOWNLOADING;
    if (!BridgeSettings.prefs(context).getBoolean("notifications", true)) {
      if (!working) cancel(context, task.getKey());
      return;
    }
    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    if (Build.VERSION.SDK_INT >= 26 && !channelCreated) {
      manager.createNotificationChannel(
          new NotificationChannel(CHANNEL, "下载进度", NotificationManager.IMPORTANCE_LOW));
      channelCreated = true;
    }
    String title = working ? "正在下载" : task.getStatus() == DownloadTask.Status.COMPLETED
        ? "下载已完成" : "下载失败";
    String text = task.getResourceItem().text();
    if (text.isBlank()) text = task.getResourceItem().sourceKey();
    var open = PendingIntent.getActivity(context, 0, new Intent(context, MediaLibraryActivity.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    manager.notify(task.getKey(), 1, new Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_download).setContentTitle(title).setContentText(text)
        .setContentIntent(open).setProgress(working ? 100 : 0, working ? progress : 0, false)
        .setOngoing(working).setAutoCancel(!working).setOnlyAlertOnce(true).build());
  }

  public static void remove(Context context, DownloadTask task) {
    clearStart(task);
    removeCompleted(context, task.getKey());
  }

  public static void removeCompleted(Context context, String key) {
    dispatch(() -> cancel(context, key), false);
  }

  private static void cancel(Context context, String key) {
    try {
      context.getSystemService(NotificationManager.class).cancel(key, 1);
    } catch (RuntimeException unavailable) {
      android.util.Log.w("DFPNotices", "Could not clear download notification", unavailable);
    }
  }
}
