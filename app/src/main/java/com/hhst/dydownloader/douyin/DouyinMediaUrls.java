package com.hhst.dydownloader.douyin;

import java.net.URI;
import java.util.Locale;

public final class DouyinMediaUrls {
  private DouyinMediaUrls() {}

  public static boolean hasWatermark(String url) {
    URI uri;
    try { uri = URI.create(url); }
    catch (IllegalArgumentException invalid) { return true; }
    String path = uri.getPath();
    if (path == null) return true;
    path = path.toLowerCase(Locale.ROOT);
    if (path.contains("/playwm/") || path.contains("tplv-dy-water")
        || path.contains("watermark") || path.contains("wmimage")) return true;
    String query = uri.getRawQuery();
    if (query == null) return false;
    for (String part : query.toLowerCase(Locale.ROOT).split("&")) {
      if (part.equals("watermark=1") || part.equals("watermark=true")
          || part.equals("wm=1") || part.equals("with_watermark=1")) return true;
    }
    return false;
  }
}
