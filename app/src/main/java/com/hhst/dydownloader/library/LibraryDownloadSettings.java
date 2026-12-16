package com.hhst.dydownloader.library;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.fusion.FusionActivity;
import com.hhst.dydownloader.util.StoragePathUtils;
import java.util.HashMap;
import java.util.Map;

final class LibraryDownloadSettings {
  private LibraryDownloadSettings() {}

  static Map<String, Object> read(Activity activity) {
    var prefs = BridgeSettings.prefs(activity);
    var result = new HashMap<String, Object>();
    result.put("status", FusionActivity.status(activity));
    result.put("share", prefs.getBoolean("share", true));
    result.put("comments", prefs.getBoolean("comments", true));
    result.put("notifications", prefs.getBoolean("notifications", true));
    result.put("notificationAllowed",
        activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED);
    result.put("quality", Math.max(0, Math.min(2, prefs.getInt("quality", 0))));
    result.put("concurrency", BridgeSettings.concurrency(activity));
    result.put("gallery", BridgeSettings.gallery(activity));
    result.put("keepOriginals", prefs.getBoolean("keepOriginals", false));
    result.put("copyWarning", prefs.getString("copyWarning", ""));
    result.put("copyBytes", com.hhst.dydownloader.util.LibraryOriginals.store(activity).bytes());
    result.put("motionPhoto", BridgeSettings.motionPhoto(activity));
    result.put("folder", BridgeSettings.folder(activity));
    result.put("timing", prefs.getString("last_download_timing", ""));
    result.put("error", prefs.getString("last_download_error", ""));
    result.put("seenAt", prefs.getLong("seen_at", 0));
    result.put("seenHooks", prefs.getInt("seen_hooks", 0));
    result.put("foregroundDenied", prefs.getLong("last_foreground_denied_at", 0));
    try {
      var host = BridgeSettings.host(activity);
      result.put("enrolled", BridgeSettings.enrolled(activity, host));
      if (BridgeSettings.compatible(host)) {
        result.put("signer", BridgeSettings.signer(host));
        result.put("version", host.versionName + " (" + BridgeSettings.version(host) + ")");
      }
    } catch (PackageManager.NameNotFoundException missing) {
      result.put("enrolled", false);
    }
    return result;
  }

  static void write(Activity activity, String key, Object value) {
    var editor = BridgeSettings.prefs(activity).edit();
    switch (key) {
      case "share", "comments", "notifications", "gallery", "keepOriginals" -> editor.putBoolean(key, (Boolean) value);
      case "motionPhoto" -> editor.putBoolean("motion_photo", (Boolean) value);
      case "quality" -> editor.putInt(key, Math.max(0, Math.min(2, ((Number) value).intValue())));
      case "concurrency" -> editor.putInt(key, Math.max(1, Math.min(6, ((Number) value).intValue())));
      case "folder" -> {
        String folder = StoragePathUtils.sanitizeSegment(((String) value).trim(), "DouFusion");
        editor.putString(key, folder.isBlank() || folder.equals(".") || folder.equals("..") ? "DouFusion" : folder);
      }
      default -> throw new IllegalArgumentException("Unknown download setting");
    }
    editor.apply();
  }
}
