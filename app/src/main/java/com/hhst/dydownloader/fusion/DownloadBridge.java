package com.hhst.dydownloader.fusion;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import com.hhst.dydownloader.manager.DownloadQueue;

/** No queryable data. Callers need the single URI grant plus the enrolled package identity. */
public final class DownloadBridge extends ContentProvider {
  @Override public boolean onCreate() { return true; }

  @Override public Bundle call(String method, String arg, Bundle extras) {
    Context context = java.util.Objects.requireNonNull(getContext());
    PackageInfo host = enforceCaller(context);
    if (arg != null) throw new IllegalArgumentException("Unexpected provider argument");
    return handle(context, host, method, extras);
  }

  static Bundle handle(Context context, PackageInfo host, String method, Bundle extras) {
    if (extras == null) throw new IllegalArgumentException("Missing request");
    int callerPid = Binder.getCallingPid();
    int callerUid = Binder.getCallingUid();
    long identity = Binder.clearCallingIdentity();
    try {
      var prefs = BridgeSettings.prefs(context);
      Bundle reply = new Bundle();
      if ("capabilities".equals(method)) {
        int flags = extras.getInt("hooks", 0) & 7;
        prefs.edit().putLong("seen_at", System.currentTimeMillis())
            .putLong("seen_code", BridgeSettings.version(host)).putInt("seen_hooks", flags).apply();
        reply.putBoolean("share", prefs.getBoolean("share", true));
        reply.putBoolean("comments", prefs.getBoolean("comments", true));
        reply.putInt("quality", prefs.getInt("quality", 0));
        return reply;
      }
      if (!"enqueue".equals(method)) throw new IllegalArgumentException("Unknown method");
      BridgeRequest request;
      try {
        request = BridgeCodec.readRequest(extras);
      } catch (android.system.ErrnoException | com.fasterxml.jackson.core.JsonProcessingException
          | IllegalArgumentException invalid) {
        reply.putString("failure", "invalid_media");
        return reply;
      }
      if (!(request.commentId().isEmpty()
          ? prefs.getBoolean("share", true) : prefs.getBoolean("comments", true))) {
        reply.putString("failure", "disabled");
        return reply;
      }
      int quality = prefs.getInt("quality", 0);
      if (request.isVideo() && extras.getInt("requestedQuality", quality) != quality) {
        reply.putString("failure", "quality_changed");
        reply.putInt("quality", quality);
        return reply;
      }
      long elapsed = android.os.SystemClock.elapsedRealtime();
      long clickedAt = extras.getLong("clickedAtElapsedMs");
      long submitAt = extras.getLong("submitAtElapsedMs");
      long ipcMs = submitAt > 0 && submitAt <= elapsed ? elapsed - submitAt : -1;
      try {
        reply.putBoolean("queued", DownloadQueue.addHook(context, request,
            clickedAt > 0 && clickedAt <= elapsed ? clickedAt : -1,
            extras.getLong("hostResolveMs", -1), ipcMs));
      } catch (DownloadQueue.ScheduleUnavailable rejected) {
        android.util.Log.w("DFPBridge", "System rejected the durable download job");
        reply.putString("failure", "schedule_unavailable");
        return reply;
      }
      if (DownloadQueue.hasWaitingTasks()) {
        reply.putParcelable("startDownload", DownloadService.wakeToken(context));
      }
      if (context.checkUriPermission(BridgeSettings.URI, callerPid, callerUid, BridgeSettings.READ_GRANT)
          != PackageManager.PERMISSION_GRANTED) {
        try {
          BridgeSettings.renewEnrolled(context, host);
        } catch (SecurityException denied) {
          android.util.Log.i("DFPBridge", "The accepted native submission could not renew the provider grant");
        }
      }
      return reply;
    } finally {
      Binder.restoreCallingIdentity(identity);
    }
  }

  private PackageInfo enforceCaller(Context context) {
    int uid = Binder.getCallingUid();
    if (!BridgeSettings.PACKAGE.equals(getCallingPackage())
        || context.checkUriPermission(BridgeSettings.URI, Binder.getCallingPid(), uid,
            BridgeSettings.READ_GRANT) != PackageManager.PERMISSION_GRANTED) {
      throw new SecurityException("DouFusion bridge caller denied");
    }
    return enforceEnrolled(context, uid);
  }

  static PackageInfo enforceEnrolled(Context context, int uid) {
    try {
      PackageInfo host = BridgeSettings.host(context);
      if (host.applicationInfo != null && host.applicationInfo.uid == uid
          && BridgeSettings.enrolled(context, host)) return host;
    } catch (PackageManager.NameNotFoundException ignored) {
      // A removed package cannot call the bridge.
    }
    throw new SecurityException("DouFusion bridge caller denied");
  }

  @Override public Cursor query(Uri u, String[] p, String s, String[] a, String sort) {
    throw new UnsupportedOperationException();
  }
  @Override public String getType(Uri u) { return null; }
  @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri u, ContentValues v, String s, String[] a) {
    throw new UnsupportedOperationException();
  }
  @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
}
