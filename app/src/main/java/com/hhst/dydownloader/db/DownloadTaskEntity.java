package com.hhst.dydownloader.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;
import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.util.List;

@Entity(tableName = "download_tasks")
public class DownloadTaskEntity {
  @PrimaryKey @NonNull public String taskKey = "";

  @NonNull
  @ColumnInfo(defaultValue = "'DOUYIN'")
  public Platform platform = Platform.DOUYIN;

  public Long resourceId;
  public long parentId;
  public int imageResId;
  public String text;
  public String authorNickname;
  public String authorSecUserId;
  public com.hhst.dydownloader.model.CardType type;
  public long createTime;
  public int childrenNum;
  public boolean isLeaf;
  public String thumbnailUrl;
  public String sourceKey;
  public String downloadUrlsJson;
  public boolean imagePost;
  public String storageDir;
  public String status;
  public int progress;
  public String error;
  public long addedAt;
  @ColumnInfo(defaultValue = "0") public int retries;
  public String hookRequestJson;

  public static DownloadTaskEntity fromTask(DownloadTask task) {
    ResourceItem item = task.getResourceItem();
    DownloadTaskEntity entity = new DownloadTaskEntity();
    entity.taskKey = task.getKey();
    entity.platform = item.platform();
    entity.resourceId = item.id();
    entity.parentId = item.parentId() == null ? 0L : item.parentId();
    entity.imageResId = item.imageResId();
    entity.text = item.text();
    entity.authorNickname = item.authorNickname();
    entity.authorSecUserId = item.authorSecUserId();
    entity.type = item.type();
    entity.createTime = item.createTime();
    entity.childrenNum = item.childrenNum();
    entity.isLeaf = item.isLeaf();
    entity.thumbnailUrl = task.getStatus() == DownloadTask.Status.COMPLETED
        && com.hhst.dydownloader.util.StorageReferenceUtils.isRemoteReference(item.thumbnailUrl())
        ? "" : item.thumbnailUrl();
    entity.sourceKey = item.sourceKey();
    entity.downloadUrlsJson = serializeUrls(task.getStatus() == DownloadTask.Status.COMPLETED
        ? List.of() : item.downloadUrls());
    entity.imagePost = item.imagePost();
    entity.storageDir = item.storageDir();
    entity.status = task.getStatus().name();
    entity.progress = task.getProgress();
    entity.error = task.getError();
    entity.addedAt = task.getCreatedAt();
    entity.retries = task.getRetries();
    if (task.getHookRequest() != null && task.getStatus() != DownloadTask.Status.COMPLETED) {
      try {
        entity.hookRequestJson = com.hhst.dydownloader.fusion.BridgeCodec.write(task.getHookRequest());
      } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
        throw new IllegalStateException("Could not serialize hook request", failure);
      }
    }
    return entity;
  }

  private static String serializeUrls(List<String> urls) {
    if (urls == null || urls.isEmpty()) return "[]";
    try {
      return com.hhst.dydownloader.fusion.BridgeCodec.writeUrls(urls);
    } catch (Exception ignored) {
      return "[]";
    }
  }

  private static List<String> deserializeUrls(String json) {
    if (json == null || json.isBlank() || "[]".equals(json)) {
      return List.of();
    }
    try {
      return com.hhst.dydownloader.fusion.BridgeCodec.readUrls(json);
    } catch (Exception ignored) {
      return List.of();
    }
  }

  static Platform parsePlatformPrefix(String taskKey) {
    if (taskKey == null || taskKey.isBlank()) {
      return null;
    }
    int separatorIndex = taskKey.indexOf(':');
    if (separatorIndex <= 0) {
      return null;
    }
    try {
      return Platform.valueOf(taskKey.substring(0, separatorIndex));
    } catch (IllegalArgumentException ignored) {
      return null;
    }
  }

  public DownloadTask toTask() {
    boolean completed = "COMPLETED".equals(status);
    ResourceItem item =
        new ResourceItem(
            resolvePlatform(),
            resourceId,
            parentId,
            imageResId,
            text,
            authorNickname,
            type,
            createTime,
            childrenNum,
            isLeaf,
            thumbnailUrl,
            null,
            sourceKey,
            completed ? List.of() : deserializeUrls(downloadUrlsJson),
            imagePost,
            "",
            storageDir,
            authorSecUserId == null ? "" : authorSecUserId);
    DownloadTask task = new DownloadTask(taskKey, item, addedAt);
    task.setError(error);
    try {
      task.setStatus(DownloadTask.Status.valueOf(status));
    } catch (IllegalArgumentException | NullPointerException invalidStatus) {
      task.setStatus(DownloadTask.Status.FAILED);
      task.setError("保存的下载状态无效，请重新提交作品。");
    }
    task.setProgress(progress);
    task.setRetries(retries);
    if (!completed && hookRequestJson != null) {
      try {
        task.setHookRequest(com.hhst.dydownloader.fusion.BridgeCodec.read(hookRequestJson));
      } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException failure) {
        task.setStatus(DownloadTask.Status.FAILED);
        task.setError("保存的媒体请求无效，请在抖音重新打开作品并点击保存。");
      }
    }
    return task;
  }

  private Platform resolvePlatform() {
    Platform taskKeyPlatform = parsePlatformPrefix(taskKey);
    if (taskKeyPlatform != null) {
      return taskKeyPlatform;
    }
    return platform;
  }
}
