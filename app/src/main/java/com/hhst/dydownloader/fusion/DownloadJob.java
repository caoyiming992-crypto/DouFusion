package com.hhst.dydownloader.fusion;

import com.hhst.dydownloader.library.AnalysisJob;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import com.hhst.dydownloader.manager.DownloadManager;
import com.hhst.dydownloader.manager.DownloadQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Room stores the queue. Persistable wake tokens keep arrivals safe while the job drains. */
public final class DownloadJob extends JobService {
  private static final int ID = 46001;
  private static final ThreadPoolExecutor WORKER =
      new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
  static { WORKER.allowCoreThreadTimeOut(true); }
  private static AtomicBoolean activeDrain;
  private final Handler main = new Handler(Looper.getMainLooper());
  private AtomicBoolean stopped;

  public static boolean schedule(Context context) {
    JobScheduler scheduler = context.getSystemService(JobScheduler.class);
    JobInfo job = new JobInfo.Builder(ID, new ComponentName(context, DownloadJob.class))
        .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPersisted(true)
        .build();
    JobWorkItem wake = new JobWorkItem.Builder().setExtras(PersistableBundle.EMPTY).build();
    try {
      return scheduler.enqueue(job, wake) == JobScheduler.RESULT_SUCCESS;
    } catch (IllegalStateException | SecurityException unavailable) {
      android.util.Log.w("DFPDownloadJob", "Wake rejected: " + unavailable.getClass().getSimpleName());
      return false;
    }
  }

  public static void ensureDelivery(Context c){
    // A token may be retiring while the service publishes. A single additional
    // durable token closes that race. The marker coalesces consecutive refusals.
    if(!schedule(c))android.util.Log.w("DFPDownloadJob","Admission token refused");
  }

  static void cancelIfIdle(Context context) {
    // The service and job drain on one worker. Serialize cancellation with new submissions.
    synchronized (DownloadQueue.class) {
      if (!DownloadQueue.hasWaitingTasks() && !AnalysisJob.owesDelivery(context)) context.getSystemService(JobScheduler.class).cancel(ID);
    }
  }

  public static void prepare(Context context) {
    prepare(context, DownloadQueue::init);
  }

  public static void prepareLibrary(Context context) {
    prepare(context, DownloadQueue::initActive);
  }

  private static void prepare(Context context, java.util.function.Consumer<Context> restore) {
    Context app = context.getApplicationContext();
    execute(() -> {
      try {
        restore.accept(app);
      } catch (RuntimeException failed) {
        android.util.Log.e("DFPDownloadJob", "Could not prepare the download queue" + " / " + failed.getClass().getSimpleName());
      }
    });
  }

  public static void execute(Runnable work) { WORKER.execute(work); }

  static boolean drain(AtomicBoolean stop, long startedAt) {
    synchronized (DownloadJob.class) {
      if (stop.get()) return false;
      activeDrain = stop;
    }
    try {
      boolean drained = DownloadManager.getInstance().runScheduled(stop,
          android.os.SystemClock.elapsedRealtime() - startedAt);
      DownloadQueue.flush();
      return drained;
    } finally {
      synchronized (DownloadJob.class) { activeDrain = null; }
    }
  }

  static synchronized void stop(AtomicBoolean stop) {
    stop.set(true);
    if (activeDrain == stop) DownloadManager.cancelNetwork();
  }

  @Override public boolean onStartJob(JobParameters params) {
    AtomicBoolean stop = new AtomicBoolean();
    stopped = stop;
    long startedAt = android.os.SystemClock.elapsedRealtime();
    execute(() -> {
      try {
        DownloadQueue.initForJob(this);
        while (!stop.get()) {
          JobWorkItem wake = params.dequeueWork();
          if (wake == null) return; // JobScheduler finishes after the final work item.
          if (!drain(stop, startedAt) || (!stop.get() && !AnalysisJob.deliverPending(this,wake.getDeliveryCount()))) {
            main.post(() -> { if (!stop.get()) jobFinished(params, true); });
            return;
          }
          if (stop.get()) return;
          params.completeWork(wake);
        }
      } catch (RuntimeException failure) {
        if (stop.get()) return;
        android.util.Log.e("DFPDownloadJob", "Queue worker failed" + " / " + failure.getClass().getSimpleName());
        main.post(() -> { if (!stop.get()) jobFinished(params, true); });
      }
    });
    return true;
  }

  @Override public boolean onStopJob(JobParameters params) {
    if (stopped != null) stop(stopped);
    return true;
  }
}
