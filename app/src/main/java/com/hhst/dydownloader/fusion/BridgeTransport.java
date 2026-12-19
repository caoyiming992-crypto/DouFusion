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
import android.os.Handler;
import android.os.Looper;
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
  /** No Binder handled an enqueue. Only this outcome can authorize a visible handoff. */
  public static final class NoEndpoint extends Exception {}
  public static final class Stopped extends Exception {}
  private static final int ENDPOINT_MS = 5_000;
  private static final int SERVICE_GRACE_MS = 220;
  private static final int VISIBLE_GRACE_MS = 1_200;
  private record NativeEndpoint(IBinder binder, boolean receiver) {}

  public static <T> T withClient(Context context, Operation<T> operation) throws Exception {
    ContentProviderClient client;
    try {
      client = context.getContentResolver().acquireUnstableContentProviderClient(URI);
    } catch (SecurityException blocked) {
      throw new NoEndpoint();
    }
    try (client) {
      if (client == null) throw new NoEndpoint();
      T value = operation.run(client);
      if (value == null) throw new Unavailable();
      return value;
    }
  }

  public static CompletableFuture<Bundle> submit(Context context, Bundle extras, Executor executor, boolean visible) throws Exception {
    try {
      var reply = withClient(context, client -> client.call("enqueue", null, extras));
      startQueuedDownload(reply);
      return CompletableFuture.completedFuture(reply);
    } catch (NoEndpoint missing) {
      return submitByNativeEndpoint(context, extras, executor, visible);
    } catch (DeadObjectException lost) {
      // The provider may have committed before dying. Allow only the deduplicated
      // native fallback, never an activity or an assertion that no enqueue occurred.
      return submitByNativeEndpoint(context, extras, executor, false);
    } catch (SecurityException denied) {
      if (context.checkUriPermission(URI, Process.myPid(), Process.myUid(),
          Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) throw denied;
      return submitByNativeEndpoint(context, extras, executor, visible);
    }
  }

  private static CompletableFuture<Bundle> submitByNativeEndpoint(
      Context context, Bundle extras, Executor executor, boolean visible) throws Stopped {
    boolean canShow = eligibleForVisibleHandoff(context);
    return submitByNativeEndpoint(context, extras, executor, true, visible && canShow);
  }

  private static boolean eligibleForVisibleHandoff(Context context) throws Stopped {
    // A swipe or a reclaimed process is eligible. Never launch an activity to undo a force-stop.
    try {
      var info = context.getPackageManager().getApplicationInfo(APP, 0);
      if ((info.flags & android.content.pm.ApplicationInfo.FLAG_STOPPED) != 0) throw new Stopped();
      return true;
    } catch (PackageManager.NameNotFoundException | SecurityException hidden) {
      return false;
    }
  }

  private static ResultReceiver callbackFor(CompletableFuture<NativeEndpoint> ready) {
    var local = new ResultReceiver(null) {
        @Override protected void onReceiveResult(int resultCode, Bundle data) {
          if (resultCode == BridgeWake.DENIED) {
            ready.completeExceptionally(new SecurityException("DouFusion enrollment required"));
          } else if (data != null) {
            IBinder binder = data.getBinder("endpoint");
            if (resultCode == BridgeWake.READY && binder != null) ready.complete(new NativeEndpoint(binder, true));
          }
        }
      };
    return transferable(local);
  }

  static ResultReceiver transferable(ResultReceiver local) {
    // A Bundle otherwise writes the hook's private (possibly obfuscated) subclass name.
    var parcel = android.os.Parcel.obtain();
    try {
      local.writeToParcel(parcel, 0);
      parcel.setDataPosition(0);
      return ResultReceiver.CREATOR.createFromParcel(parcel);
    } finally {
      parcel.recycle();
    }
  }

  private static CompletableFuture<Bundle> submitByNativeEndpoint(
      Context context, Bundle extras, Executor executor, boolean allowBinding, boolean visible) {
    var ready = new CompletableFuture<NativeEndpoint>();
    var receiverRequested = new AtomicBoolean();
    var servicePending = new AtomicBoolean();
    var receiverRefused = new AtomicBoolean();
    Runnable requestReceiver = () -> {
      if (ready.isDone() || !receiverRequested.compareAndSet(false, true)) return;
      var callback = callbackFor(ready);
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
        receiverRefused.set(true);
        if (!servicePending.get()) ready.completeExceptionally(new NoEndpoint());
      }
    };
    var connection = new ServiceConnection() {
      private void lostService() {
        servicePending.set(false);
        // Do not wait out the timeout once both transports have definitively refused.
        if (receiverRefused.get()) ready.completeExceptionally(new NoEndpoint());
        else requestReceiver.run();
      }
      @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (binder != null) ready.complete(new NativeEndpoint(binder, false));
        else lostService();
      }
      @Override public void onServiceDisconnected(ComponentName name) { lostService(); }
      @Override public void onBindingDied(ComponentName name) { lostService(); }
      @Override public void onNullBinding(ComponentName name) { lostService(); }
    };
    var intent = new Intent(BridgeConnection.ACTION).setComponent(CONNECTION);
    boolean registered = false;
    boolean bound = false;
    try {
      if (allowBinding) {
        bound = context.bindService(intent, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT,
            Runnable::run, connection);
        registered = true;
      }
    } catch (SecurityException unavailable) {
      android.util.Log.i(TAG, "System refused the submission service binding");
    }
    var main = new Handler(Looper.getMainLooper());
    Runnable fallback = () -> {
      if (ready.isDone()) return;
      try { executor.execute(requestReceiver); }
      catch (java.util.concurrent.RejectedExecutionException busy) {
        android.util.Log.i(TAG, "Waiting for existing binding; host queue busy");
      }
    };
    if (bound) {
      servicePending.set(true);
      if (!ready.isDone()) main.postDelayed(fallback, SERVICE_GRACE_MS);
    } else {
      requestReceiver.run();
    }
    boolean release = registered;
    int wait = visible ? VISIBLE_GRACE_MS : ENDPOINT_MS;
    return deliver(ready, extras, executor, wait).whenComplete((reply, error) -> {
      main.removeCallbacks(fallback);
      if (release) {
        try { context.unbindService(connection); }
        catch (IllegalArgumentException detached) { android.util.Log.i(TAG, "Binding already released"); }
      }
    }).handle((reply, error) -> {
      Throwable cause = error instanceof CompletionException ? error.getCause() : error;
      if (allowBinding && cause instanceof DeadObjectException) {
        android.util.Log.i(TAG, "Submission service died during handoff; requesting receiver");
        return submitByNativeEndpoint(context, extras, executor, false, false);
      }
      if (cause instanceof DeadObjectException || ((!allowBinding || !visible) && cause instanceof NoEndpoint))
        throw new CompletionException(new Unavailable());
      if (error != null) throw new CompletionException(cause);
      return CompletableFuture.completedFuture(reply);
    }).thenCompose(result -> result);
  }

  public static CompletableFuture<Bundle> submitVisible(
      android.app.Activity caller, Bundle extras, Executor executor) {
    var ready = new CompletableFuture<NativeEndpoint>();
    // Recheck after the asynchronous endpoint wait, immediately before launch.
    try {
      if (!eligibleForVisibleHandoff(caller)) return CompletableFuture.failedFuture(new NoEndpoint());
    } catch (Stopped stopped) {
      return CompletableFuture.failedFuture(stopped);
    }
    var open = new Intent(BridgeWake.CONNECT)
        .setComponent(new ComponentName(APP, "com.hhst.dydownloader.fusion.BridgeRecovery"))
        .putExtra("reply", callbackFor(ready));
    caller.startActivity(open, android.app.ActivityOptions.makeBasic()
        .setShareIdentityEnabled(true).toBundle());
    return deliver(ready, extras, executor, ENDPOINT_MS);
  }

  private static CompletableFuture<Bundle> deliver(
      CompletableFuture<NativeEndpoint> ready, Bundle extras, Executor executor, int waitMs) {
    return ready.orTimeout(waitMs, TimeUnit.MILLISECONDS).handleAsync((endpoint, error) -> {
      if (error instanceof SecurityException denied) throw denied;
      if (error != null) {
        android.util.Log.i(TAG, "No authenticated endpoint before enqueue");
        throw new CompletionException(new NoEndpoint());
      }
      try {
        var reply = IDownloadBridge.Stub.asInterface(endpoint.binder()).enqueue(extras);
        if (reply == null) throw new CompletionException(new Unavailable());
        startQueuedDownload(reply);
        if (endpoint.receiver()) android.util.Log.i(TAG, "Submission confirmed by callback endpoint");
        return reply;
      } catch (DeadObjectException lost) {
        throw new CompletionException(lost);
      } catch (android.os.RemoteException lost) {
        throw new CompletionException(new Unavailable());
      }
    }, executor);
  }

  private static void startQueuedDownload(Bundle reply) {
    try {
      var wake = reply.getParcelable("startDownload", PendingIntent.class);
      if (wake == null || !APP.equals(wake.getCreatorPackage())) return;
      wake.send();
    } catch (PendingIntent.CanceledException | SecurityException | IllegalStateException denied) {
      // The durable job already owns the request.
    }
  }
}
