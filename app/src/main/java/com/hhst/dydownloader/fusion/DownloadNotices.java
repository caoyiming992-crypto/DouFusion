package com.hhst.dydownloader.fusion;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import com.hhst.dydownloader.MainActivity;
import com.hhst.dydownloader.R;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.manager.DownloadTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class DownloadNotices {
  private static final String CHANNEL = "doufusion_downloads";
  private DownloadNotices() {}

  // Android's notification service can block in Binder. Never wait inside the album progress lock.
  private static final ThreadPoolExecutor DELIVERY = new ThreadPoolExecutor(
      0, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), action -> {
        var thread = new Thread(action, "dy-notices");
        thread.setDaemon(true);
        return thread;
      });
  private static boolean channelCreated;

  static void dispatch(Runnable action, boolean wait) {
    if (wait) CompletableFuture.runAsync(action, DELIVERY).join();
    else DELIVERY.execute(action);
  }

  public static void post(Context context, DownloadTask task) {
    boolean active = task.getStatus() == DownloadTask.Status.DOWNLOADING;
    if (active && !task.progressNoticeDue(android.os.SystemClock.elapsedRealtime())) return;
    if (active && task.getProgress() > 0 && !DELIVERY.getQueue().isEmpty()) return;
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
    if (!BridgeSettings.prefs(context).getBoolean("notifications", true)
        || (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
            Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return;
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
    var open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    manager.notify(task.getKey(), 1, new NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_download).setContentTitle(title).setContentText(text)
        .setContentIntent(open).setProgress(working ? 100 : 0, working ? progress : 0, false)
        .setOngoing(working).setAutoCancel(!working).setOnlyAlertOnce(true).build());
  }

  public static void remove(Context context, DownloadTask task) {
    String key = task.getKey();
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
