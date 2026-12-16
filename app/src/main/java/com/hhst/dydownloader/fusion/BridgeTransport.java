package com.hhst.dydownloader.fusion;

import android.app.PendingIntent;
import android.app.BroadcastOptions;
import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.Process;
import android.os.ResultReceiver;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BridgeTransport {
  private static final String TAG = "DFPBridge";
  private static final String APP = "org.doufusion.personal";
  private static final Uri URI = Uri.parse("content://" + APP + ".bridge/submit");
  private static final ComponentName CONNECTION = new ComponentName(
      APP, "com.hhst.dydownloader.fusion.BridgeConnection");

  private BridgeTransport() {}

  public interface Operation<T> { T run(ContentProviderClient client) throws Exception; }
  public static final class Unavailable extends Exception {}
  private record NativeEndpoint(IBinder binder, boolean receiver) {}

  public static <T> T withClient(Context context, Operation<T> operation) throws Exception {
    ContentProviderClient client;
    try {
      client = context.getContentResolver().acquireUnstableContentProviderClient(URI);
    } catch (SecurityException blocked) {
      throw new Unavailable();
    }
    try (client) {
      if (client == null) throw new Unavailable();
      T value = operation.run(client);
      if (value == null) throw new Unavailable();
      return value;
    }
  }

  public static CompletableFuture<Bundle> submit(Context context, Bundle extras, Executor executor) throws Exception {
    try {
      var reply = withClient(context, client -> client.call("enqueue", null, extras));
      startQueuedDownload(reply);
      return CompletableFuture.completedFuture(reply);
    } catch (DeadObjectException | Unavailable lost) {
      return submitByNativeEndpoint(context, extras, executor);
    } catch (SecurityException denied) {
      if (context.checkUriPermission(URI, Process.myPid(), Process.myUid(),
          Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) throw denied;
      return submitByNativeEndpoint(context, extras, executor);
    }
  }

  private static CompletableFuture<Bundle> submitByNativeEndpoint(
      Context context, Bundle extras, Executor executor) {
    var ready = new CompletableFuture<NativeEndpoint>();
    var receiverRequested = new AtomicBoolean();
    Runnable requestReceiver = () -> {
      if (ready.isDone() || !receiverRequested.compareAndSet(false, true)) return;
      var callback = new ResultReceiver(null) {
        @Override protected void onReceiveResult(int resultCode, Bundle data) {
          if (resultCode == BridgeWake.DENIED) {
            ready.completeExceptionally(new SecurityException("DouFusion enrollment required"));
          } else if (data != null) {
            IBinder binder = data.getBinder("endpoint");
            if (binder != null) ready.complete(new NativeEndpoint(binder, true));
          }
        }
      };
      // Only the reply callback travels by broadcast. The selected endpoint receives the payload.
      var intent = new Intent(BridgeWake.CONNECT)
          .setComponent(new ComponentName(APP, "com.hhst.dydownloader.fusion.BridgeWake"))
          .addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_EXCLUDE_STOPPED_PACKAGES)
          .putExtra("reply", callback);
      try {
        context.sendBroadcast(intent, null,
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
      } catch (SecurityException unavailable) {
        android.util.Log.i(TAG, "System refused the cold submission receiver");
      }
    };
    var connection = new ServiceConnection() {
      @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (binder != null) ready.complete(new NativeEndpoint(binder, false));
        else requestReceiver.run();
      }
      @Override public void onServiceDisconnected(ComponentName name) { requestReceiver.run(); }
      @Override public void onBindingDied(ComponentName name) { requestReceiver.run(); }
      @Override public void onNullBinding(ComponentName name) { requestReceiver.run(); }
    };
    var intent = new Intent(BridgeConnection.ACTION).setComponent(CONNECTION);
    boolean registered = false;
    boolean bound = false;
    try {
      bound = context.bindService(intent, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT,
          Runnable::run, connection);
      registered = true;
    } catch (SecurityException unavailable) {
      android.util.Log.i(TAG, "System refused the submission service binding");
    }
    if (bound) CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS).execute(requestReceiver);
    else requestReceiver.run();
    boolean release = registered;
    return ready.orTimeout(14, TimeUnit.SECONDS).handleAsync((endpoint, error) -> {
      if (error instanceof SecurityException denied) throw denied;
      if (error != null) {
        android.util.Log.i(TAG, "Neither native submission endpoint completed");
        throw new CompletionException(new Unavailable());
      }
      try {
        var reply = IDownloadBridge.Stub.asInterface(endpoint.binder()).enqueue(extras);
        startQueuedDownload(reply);
        if (endpoint.receiver()) android.util.Log.i(TAG, "Native submission returned via receiver");
        return reply;
      } catch (android.os.RemoteException lost) {
        throw new CompletionException(new Unavailable());
      }
    }, executor).whenComplete((reply, error) -> {
      if (release) context.unbindService(connection);
    });
  }

  private static void startQueuedDownload(Bundle reply) {
    var wake = reply.getParcelable("startDownload", PendingIntent.class);
    if (wake == null || !APP.equals(wake.getCreatorPackage())) return;
    try {
      wake.send();
    } catch (PendingIntent.CanceledException | SecurityException | IllegalStateException denied) {
      // The durable job already owns the request.
    }
  }
}
