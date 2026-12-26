package com.hhst.dydownloader.share;

import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.util.HostAllowList;
import com.hhst.dydownloader.util.ShareUrls;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

public final class ShareLinkResolver {
  private static final List<String> DOUYIN_HOST_SUFFIXES = List.of("douyin.com", "iesdouyin.com");
  private static final List<String> TIKTOK_HOST_SUFFIXES = List.of("tiktok.com");

  private ShareLinkResolver() {}

  public static Result resolve(String text) {
    Optional<String> firstUrl = ShareUrls.firstUrl(text);
    if (firstUrl.isEmpty()) {
      return Result.unsupported();
    }
    String url = firstUrl.get();
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException malformed) {
      return Result.unsupported();
    }
    if (HostAllowList.matchesParsed(uri, TIKTOK_HOST_SUFFIXES)) {
      LinkKind kind = inferTikTokKind(uri);
      return kind == LinkKind.UNKNOWN ? Result.unsupported() : new Result(Platform.TIKTOK, kind, url);
    }
    if (HostAllowList.matchesParsed(uri, DOUYIN_HOST_SUFFIXES)) {
      LinkKind kind = inferDouyinKind(uri);
      return kind == LinkKind.UNKNOWN ? Result.unsupported() : new Result(Platform.DOUYIN, kind, url);
    }
    return Result.unsupported();
  }

  public static boolean containsSupportedLink(String text) {
    return resolve(text).supported();
  }

  private static final class Douyin {
    static final Pattern WORK = Pattern.compile("^/(?:video|note|slides|share/video|share/note|share/slides)/\\d{19}(?:/.*)?$");
    static final Pattern MIX = Pattern.compile("^/(?:share/)?collection/\\d{5,25}/?$");
    static final Pattern ACCOUNT = Pattern.compile("^/(?:share/)?user/[^/]+/?$");
    static final Pattern WORK_QUERY = Pattern.compile("(?:^|&)(?:modal_id|aweme_id)=\\d{19}(?:&|$)");
    static final Pattern MIX_QUERY = Pattern.compile("(?:^|&)(?:mix_id|mixid|collectionid)=\\d{5,25}(?:&|$)");
    static final Pattern ACCOUNT_QUERY = Pattern.compile("(?:^|&)(?:sec_user_id|secuid)=[^&]+(?:&|$)");
  }

  private static LinkKind inferDouyinKind(URI uri) {
    String host = normalize(uri.getHost());
    String path = normalize(uri.getPath());
    String query = normalize(uri.getRawQuery());
    if (Douyin.WORK.matcher(path).matches()
        || (!query.isEmpty() && Douyin.WORK_QUERY.matcher(query).find())) {
      return LinkKind.WORK;
    }
    if (Douyin.MIX.matcher(path).matches()
        || (!query.isEmpty() && Douyin.MIX_QUERY.matcher(query).find())) {
      return LinkKind.MIX;
    }
    if (Douyin.ACCOUNT.matcher(path).matches()
        || (!query.isEmpty() && Douyin.ACCOUNT_QUERY.matcher(query).find())) {
      return LinkKind.ACCOUNT;
    }
    if (host.equals("v.douyin.com") && path.length() > 1) {
      return LinkKind.WORK;
    }
    return LinkKind.UNKNOWN;
  }

  private static final class TikTok {
    static final Pattern MIX = Pattern.compile("^/@[^/]+/(?:collection|playlist)/.+");
    static final Pattern ACCOUNT = Pattern.compile("^/@[^/]+/?$");
    static final Pattern SHORT = Pattern.compile("^/t/[^/]+/?$");
    static final Pattern WORK = Pattern.compile("^/@[^/]+/(?:video|photo)/\\d{19}(?:/.*)?$");
    static final Pattern MIX_QUERY = Pattern.compile("(?:^|&)(?:collectionid|playlistid)=\\d{5,25}(?:&|$)");
  }

  private static LinkKind inferTikTokKind(URI uri) {
    String host = normalize(uri.getHost());
    String path = normalize(uri.getPath());
    String query = normalize(uri.getRawQuery());
    if (TikTok.MIX.matcher(path).matches()
        || (!query.isEmpty() && TikTok.MIX_QUERY.matcher(query).find())) {
      return LinkKind.MIX;
    }
    if (TikTok.ACCOUNT.matcher(path).matches()) {
      return LinkKind.ACCOUNT;
    }
    if (((host.equals("vm.tiktok.com") || host.equals("vt.tiktok.com")) && path.length() > 1)
        || TikTok.SHORT.matcher(path).matches()
        || TikTok.WORK.matcher(path).matches()) {
      return LinkKind.WORK;
    }
    return LinkKind.UNKNOWN;
  }

  private static String normalize(String text) {
    return text == null ? "" : text.toLowerCase(Locale.ROOT);
  }

  public enum LinkKind {
    WORK,
    ACCOUNT,
    MIX,
    UNKNOWN
  }

  public record Result(Platform platform, LinkKind kind, String url) {
    public static Result unsupported() {
      return new Result(null, LinkKind.UNKNOWN, "");
    }

    public boolean supported() {
      return platform != null && kind != LinkKind.UNKNOWN && url != null && !url.isBlank();
    }
  }
}
