package com.hhst.dydownloader.fusion;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class BridgeSettings {
  public static final String PACKAGE = TargetHost.PACKAGE;
  public static final String URI_STRING = "content://org.doufusion.personal.bridge/submit";
  public static final Uri URI = Uri.parse(URI_STRING);
  public static final int READ_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION;
  private static final String SIGNER = "host_signer";

  private BridgeSettings() {}

  public static SharedPreferences prefs(Context context) {
    return context.getSharedPreferences("doufusion", Context.MODE_PRIVATE);
  }

  public static PackageInfo host(Context context) throws PackageManager.NameNotFoundException {
    int flags = Build.VERSION.SDK_INT >= 28
        ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    return context.getPackageManager().getPackageInfo(PACKAGE, flags);
  }

  public static long version(PackageInfo info) {
    return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
  }

  public static boolean compatible(PackageInfo info) {
    return TargetHost.matches(info.packageName, info.versionName, version(info),
        java.util.Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains(TargetHost.ABI));
  }

  public static String signer(PackageInfo info) {
    Signature[] signatures = Build.VERSION.SDK_INT >= 28
        ? info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners()
        : info.signatures;
    if (signatures == null || signatures.length == 0) return "";
    List<String> values = new ArrayList<>();
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (Signature signature : signatures) {
        StringBuilder value = new StringBuilder(64);
        for (byte b : digest.digest(signature.toByteArray())) {
          value.append(Character.forDigit((b & 255) >>> 4, 16))
              .append(Character.forDigit(b & 15, 16));
        }
        values.add(value.toString());
      }
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
    Collections.sort(values);
    return String.join(",", values);
  }

  public static boolean enrolled(Context context, PackageInfo host) {
    String expected = prefs(context).getString(SIGNER, "");
    return compatible(host) && !expected.isEmpty() && expected.equals(signer(host));
  }

  public static synchronized boolean enable(Context context, String reviewedSigner) {
    try {
      PackageInfo installed = host(context);
      if (!compatible(installed) || reviewedSigner.isEmpty()
          || !reviewedSigner.equals(signer(installed))) return false;
      grant(context);
      return prefs(context).edit().putString(SIGNER, reviewedSigner).commit();
    } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
      return false;
    }
  }

  static synchronized boolean renewEnrolled(Context context, PackageInfo info) {
    if (!enrolled(context, info)) return false;
    grant(context);
    return true;
  }

  public static synchronized void disable(Context context) {
    prefs(context).edit().remove(SIGNER).remove("seen_at").remove("seen_code")
        .remove("seen_hooks").apply();
    context.revokeUriPermission(URI, READ_GRANT);
  }

  private static void grant(Context context) {
    context.grantUriPermission(PACKAGE, URI,
        READ_GRANT | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
  }

  public static int concurrency(Context context) {
    return Math.max(1, Math.min(6, prefs(context).getInt("concurrency", 4)));
  }

  public static boolean gallery(Context context) {
    return prefs(context).getBoolean("gallery", true);
  }

  public static boolean motionPhoto(Context context) {
    return prefs(context).getBoolean("motion_photo", true);
  }

  public static String folder(Context context) {
    return prefs(context).getString("folder", "DouFusion");
  }
}
