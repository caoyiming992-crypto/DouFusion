package com.hhst.dydownloader.fusion;

import android.app.Activity;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.widget.TextView;

/** One user-confirmed foreground handoff. No media or URI is accepted from the Intent. */
public final class BridgeRecovery extends Activity {
  private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
  private final Runnable close = this::finish;

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    if (state != null || android.os.Build.VERSION.SDK_INT < 35
        || !BridgeWake.CONNECT.equals(getIntent().getAction())
        || !BridgeSettings.PACKAGE.equals(getLaunchedFromPackage())) {
      finish();
      return;
    }
    ResultReceiver reply = BridgeWake.readReply(getIntent());
    if (reply == null) { finish(); return; }
    try {
      DownloadBridge.enforceEnrolled(this, getLaunchedFromUid());
    } catch (SecurityException denied) {
      reply.send(BridgeWake.DENIED, null);
      finish();
      return;
    }
    var status = new TextView(this);
    status.setText(com.hhst.dydownloader.R.string.fusion_receiving);
    status.setPadding(48, 48, 48, 48);
    setContentView(status);
    var data = new Bundle();
    data.putBinder("endpoint", BridgeConnection.endpoint(getApplicationContext(),
        () -> runOnUiThread(close)));
    main.postDelayed(close, 8000);
    reply.send(BridgeWake.READY, data);
  }

  @Override protected void onDestroy() {
    main.removeCallbacks(close);
    super.onDestroy();
  }
}
