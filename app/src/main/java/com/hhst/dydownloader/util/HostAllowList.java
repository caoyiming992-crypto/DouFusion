package com.hhst.dydownloader.util;

import java.net.URI;
import java.util.Collection;
import java.util.Locale;

public final class HostAllowList {
  private HostAllowList() {}

  public static boolean matches(String url, Collection<String> suffixes) {
    if (url == null || url.isBlank()) return false;
    try {
      return matchesParsed(URI.create(url.trim()), suffixes);
    } catch (IllegalArgumentException ignored) {
      return false;
    }
  }

  public static boolean matchesParsed(URI uri, Collection<String> suffixes) {
    String host = uri.getHost();
    if (host == null || host.isBlank()) return false;
    String normalizedHost = host.toLowerCase(Locale.ROOT);
    for (String suffix : suffixes) {
      if (suffix == null || suffix.isBlank()) continue;
      String normalizedSuffix = suffix.toLowerCase(Locale.ROOT);
      int start = normalizedHost.length() - normalizedSuffix.length();
      if (normalizedHost.endsWith(normalizedSuffix)
          && (start == 0 || normalizedHost.charAt(start - 1) == '.')) return true;
    }
    return false;
  }
}
