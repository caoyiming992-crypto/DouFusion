package com.hhst.dydownloader.home;

import com.hhst.dydownloader.R;
import com.hhst.dydownloader.manager.SourceKeyUtils;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.ResourceItem;

public enum HomeMedia {
  VIDEO("video", R.drawable.ic_video), IMAGE("image", R.drawable.ic_photo),
  ALBUM("album", R.drawable.ic_album), LIVE("live", R.drawable.ic_live_photo),
  MIXED("mixed", R.drawable.ic_live_photo), COLLECTION("collection", R.drawable.ic_collection);

  private final String value;
  private final int icon;
  HomeMedia(String value, int icon) { this.value = value; this.icon = icon; }
  public int icon() { return icon; }

  public boolean matches(String filter) {
    return filter.isEmpty() || value.equals(filter)
        || (this == MIXED && ("album".equals(filter) || "live".equals(filter)));
  }

  public static HomeMedia resolve(String declaredKind, ResourceItem item) {
    if (declaredKind != null) for (HomeMedia kind : values()) {
      if (kind.value.equals(declaredKind)) return kind;
    }
    if (SourceKeyUtils.liveIndex(item.sourceKey()) >= 0) return LIVE;
    if (item.type() == CardType.COLLECTION) return COLLECTION;
    if (item.type() == CardType.VIDEO) return VIDEO;
    if (item.type() == CardType.PHOTO) return IMAGE;
    if (item.childrenNum() > 1) return ALBUM;
    String local = item.downloadPath() == null ? "" : item.downloadPath();
    if (local.startsWith("content://media/") && local.contains("/video/media/")) return VIDEO;
    if (local.startsWith("content://media/") && local.contains("/images/media/")) return IMAGE;
    if (local.endsWith(".mp4") || local.endsWith(".mov") || local.endsWith(".webm")) return VIDEO;
    if (item.imagePost() && item.childrenNum() == 1) return IMAGE;
    if (!item.imagePost() && !item.downloadUrls().isEmpty()) return VIDEO;
    return ALBUM;
  }
}
