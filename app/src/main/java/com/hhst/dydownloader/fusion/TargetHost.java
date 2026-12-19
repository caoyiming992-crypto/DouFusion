package com.hhst.dydownloader.fusion;

/** Exact host identities enabled by this build. No fallback version range. */
public final class TargetHost {
  public static final String PACKAGE = "com.ss.android.ugc.aweme";
  public static final String VERSION = "40.6.0";
  public static final long CODE = 400601L;
  public static final String ABI = "arm64-v8a";

  public static final String NEXT = "41.6.0";
  public static final long NEXT_CODE = 410601L;

  private TargetHost() {}

  public static boolean matches(String pkg, String version, long code, boolean arm64) {
    return arm64 && PACKAGE.equals(pkg) &&
        ((VERSION.equals(version) && code == CODE) || (NEXT.equals(version) && code == NEXT_CODE));
  }
}
