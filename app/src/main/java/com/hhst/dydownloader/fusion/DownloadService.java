package com.hhst.dydownloader.fusion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import com.hhst.dydownloader.library.MediaLibraryActivity;
import com.hhst.dydownloader.R;
import com.hhst.dydownloader.manager.DownloadQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs the persistent queue while a user-initiated transfer is active. */
public final class DownloadService extends Service {
  private static final String CHANNEL = "doufusion_transfer";
  private static final int NOTIFICATION = 46002;
  private final AtomicBoolean stopped = new AtomicBoolean();

  public static void startFromApp(Context context) {
    try {
      context.startForegroundService(new Intent(context, DownloadService.class));
    } catch (IllegalStateException | SecurityException denied) {
      reportDeferred(context);
      // JobScheduler already has the durable wake if the app lost foreground access.
    }
  }

  private static void reportDeferred(Context context) {
    BridgeSettings.prefs(context).edit()
        .putLong("last_foreground_denied_at", System.currentTimeMillis()).apply();
  }

  static PendingIntent wakeToken(Context context) {
    return PendingIntent.getForegroundService(context, 0, new Intent(context, DownloadService.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
  }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    long startedAt = android.os.SystemClock.elapsedRealtime();
    getSystemService(NotificationManager.class).createNotificationChannel(
        new NotificationChannel(CHANNEL, "后台下载服务", NotificationManager.IMPORTANCE_LOW));
    var open = PendingIntent.getActivity(this, 0, new Intent(this, MediaLibraryActivity.class),
        PendingIntent.FLAG_IMMUTABLE);
    var status = new Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_download).setContentTitle("DouFusion 正在下载")
        .setContentIntent(open).setOngoing(true).build();
    try {
      startForeground(NOTIFICATION, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    } catch (IllegalStateException | SecurityException denied) {
      reportDeferred(this);
      stopSelfResult(startId);
      return START_NOT_STICKY;
    }
    DownloadJob.execute(() -> {
      try {
        DownloadQueue.initForJob(this);
        DownloadJob.drain(stopped, startedAt);
        if (!stopped.get()) DownloadJob.cancelIfIdle(this);
      } catch (RuntimeException error) {
        android.util.Log.e("DFPDownloadJob", "Foreground queue worker failed" + " / " + error.getClass().getSimpleName());
      } finally {
        stopSelfResult(startId);
      }
    });
    // Redeliver only an unfinished user transfer, once. Room owns the queue and the
    // persisted network job remains the fallback if a second interruption occurs.
    return (flags & START_FLAG_REDELIVERY) == 0 ? START_REDELIVER_INTENT : START_NOT_STICKY;
  }

  @Override public void onTimeout(int startId, int fgsType) {
    DownloadJob.stop(stopped);
    stopSelf();
  }

  @Override public void onDestroy() {
    DownloadJob.stop(stopped);
    super.onDestroy();
  }

  @Override public IBinder onBind(Intent intent) { return null; }
}
