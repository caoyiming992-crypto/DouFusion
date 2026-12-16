package com.hhst.dydownloader.home;

import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.model.ResourceItem;

/** 资料库条目或下载任务的首页展示状态。 */
public record HomeCard(ResourceItem item, State state, int progress, String error, long queuedAt,
    HomeMedia media) {

  public HomeCard(ResourceItem item, State state, int progress, String error, long queuedAt) {
    this(item, state, progress, error, queuedAt, HomeMedia.resolve(null, item));
  }

  public enum State {
    DONE,
    QUEUED,
    DOWNLOADING,
    FAILED
  }

  public static HomeCard done(ResourceItem item) {
    return done(item, null);
  }

  public static HomeCard done(ResourceItem item, String mediaKind) {
    return new HomeCard(item, State.DONE, 100, "", 0L, HomeMedia.resolve(mediaKind, item));
  }

  public static HomeCard fromTask(DownloadTask task) {
    State state =
        switch (task.getStatus()) {
          case QUEUED -> State.QUEUED;
          case DOWNLOADING -> State.DOWNLOADING;
          case COMPLETED -> State.DONE;
          case FAILED -> State.FAILED;
        };
    int progress = state == State.DONE ? 100 : Math.max(0, Math.min(99, task.getProgress()));
    String error = state == State.FAILED ? task.getError() : "";
    if (error != null && error.startsWith("IOException: ")) error = error.substring("IOException: ".length());
    return new HomeCard(
        task.getResourceItem(),
        state,
        progress,
        error,
        task.getCreatedAt(), HomeMedia.resolve(task.mediaKind(), task.getResourceItem()));
  }

  public String key() {
    return item.key();
  }
}
