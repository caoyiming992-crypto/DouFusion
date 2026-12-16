package com.hhst.dydownloader.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.Index;
import androidx.room.PrimaryKey;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;

@Entity(tableName = "resources", indices = {
    @Index(value = {"parentId", "createTime", "id"},
        orders = {Index.Order.ASC, Index.Order.DESC, Index.Order.ASC}),
    @Index(value = {"platform", "sourceKey", "parentId"})
})
public class ResourceEntity {
  @PrimaryKey(autoGenerate = true)
  public long id;

  public long parentId; // 0 for root

  @NonNull
  @ColumnInfo(defaultValue = "'DOUYIN'")
  public Platform platform = Platform.DOUYIN;

  public int imageResId;
  public String text;
  public String authorNickname;
  public String authorSecUserId;
  public String authorPublicId;
  public CardType type;
  public long createTime;
  public int childrenNum;
  public boolean isLeaf;
  public String downloadPath; // null if not downloaded
  public String thumbnailUrl; // thumbnail URL for async loading
  public String sourceKey;
  public int progress;
  public String status;
  public String origin;
  public String avatar;
  public String mediaKind;
  @ColumnInfo(defaultValue = "0") public long publishedAt;
  @ColumnInfo(defaultValue = "0") public long firstDownloadedAt;
  @ColumnInfo(defaultValue = "0") public long sizeBytes;
  @ColumnInfo(defaultValue = "0") public int width;
  @ColumnInfo(defaultValue = "0") public int height;

  public ResourceEntity() {}

  @Ignore
  public ResourceEntity(
      Platform platform,
      long parentId,
      int imageResId,
      String text,
      CardType type,
      long createTime,
      int childrenNum,
      boolean isLeaf) {
    this.platform = platform == null ? Platform.DOUYIN : platform;
    this.parentId = parentId;
    this.imageResId = imageResId;
    this.text = text;
    this.type = type;
    this.createTime = createTime;
    this.childrenNum = childrenNum;
    this.isLeaf = isLeaf;
    this.progress = 0;
    this.status = "pending";
  }

  public ResourceItem toResourceItem() {
    return new ResourceItem(
        platform,
        id,
        parentId,
        imageResId,
        text,
        authorNickname == null ? "" : authorNickname,
        type,
        createTime,
        childrenNum,
        isLeaf,
        thumbnailUrl,
        null,
        sourceKey,
        java.util.List.of(),
        type == CardType.PHOTO,
        downloadPath,
        "",
        authorSecUserId == null ? "" : authorSecUserId);
  }
}
