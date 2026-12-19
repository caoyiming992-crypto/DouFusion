package com.hhst.dydownloader.fusion;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;

/** On-demand submission when the host cannot reach the private provider. */
public final class BridgeConnection extends Service {
  static final String ACTION = "org.doufusion.personal.CONNECT_DOWNLOAD";

  private IDownloadBridge.Stub bridge;

  static IDownloadBridge.Stub endpoint(Context context, Runnable onHandoff) {
    return new IDownloadBridge.Stub() {
      @Override public Bundle enqueue(Bundle request) {
        try {
          int uid = Binder.getCallingUid();
          String[] packages = context.getPackageManager().getPackagesForUid(uid);
          if (packages == null || packages.length != 1 || !BridgeSettings.PACKAGE.equals(packages[0])) {
            throw new SecurityException("DouFusion bridge caller denied");
          }
          var host = DownloadBridge.enforceEnrolled(context, uid);
          return DownloadBridge.handle(context, host, "enqueue", request);
        } finally {
          // Keep the receiver or foreground handoff alive through the durable queue write.
          if (onHandoff != null) onHandoff.run();
        }
      }
    };
  }

  @Override public IBinder onBind(Intent intent) {
    if (!ACTION.equals(intent.getAction())) return null;
    if (bridge == null) bridge = endpoint(getApplicationContext(), null);
    return bridge;
  }
}
