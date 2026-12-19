package com.hhst.dydownloader.fusion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import java.util.concurrent.atomic.AtomicBoolean;

/** Authenticated receiver for cold submission and older module processes. */
public final class BridgeWake extends BroadcastReceiver {
  static final String CONNECT = "org.doufusion.personal.BOOTSTRAP_DOWNLOAD";
  static final int READY = 1;
  static final int DENIED = 2;

  static ResultReceiver readReply(Intent intent) {
    try {
      return intent.getParcelableExtra("reply", ResultReceiver.class);
    } catch (android.os.BadParcelableException incompatible) {
      android.util.Log.w("DFPBridge", "Incompatible callback; restart the host after upgrading");
      return null;
    }
  }

  @Override public void onReceive(Context context, Intent intent) {
    boolean connect = CONNECT.equals(intent.getAction());
    if (!connect && !"org.doufusion.personal.RENEW_BRIDGE".equals(intent.getAction())) return;
    if (!BridgeSettings.PACKAGE.equals(getSentFromPackage())) {
      if (connect) android.util.Log.w("DFPBridge", "Cold receiver did not receive a verified sender");
      return;
    }
    try {
      var host = BridgeSettings.host(context);
      if (host.applicationInfo == null || host.applicationInfo.uid != getSentFromUid()) return;
      var reply = readReply(intent);
      if (reply == null) return;
      if (!connect) {
        reply.send(BridgeSettings.renewEnrolled(context, host) ? READY : DENIED, null);
      } else if (BridgeSettings.enrolled(context, host)) {
        // A cold process must remain eligible to run until the verified caller enters Binder.
        PendingResult pending = goAsync();
        var main = new Handler(Looper.getMainLooper());
        var finished = new AtomicBoolean();
        Runnable finish = new Runnable() {
          @Override public void run() {
            if (!finished.compareAndSet(false, true)) return;
            main.removeCallbacks(this);
            pending.finish();
          }
        };
        main.postDelayed(finish, 8_000);
        var response = new Bundle();
        response.putBinder("endpoint", BridgeConnection.endpoint(context.getApplicationContext(), finish));
        reply.send(READY, response);
      } else {
        reply.send(DENIED, null);
      }
    } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
      // A removed or inaccessible host cannot renew its grant.
    }
  }
}
