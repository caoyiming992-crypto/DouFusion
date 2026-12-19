package com.hhst.dydownloader.fusion;

import com.hhst.dydownloader.util.HostAllowList;
import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;

/** Inputs supplied by the hook after an explicit media save action. */
public record BridgeRequest(String workId, String commentId, String authorId, String nickname,
    String avatar, String description, long publishedAt, int commentAssetIndex, List<Asset> assets,
    String publicId) {
  public BridgeRequest(String workId, String commentId, String authorId, String nickname,
      String avatar, String description, long publishedAt, List<Asset> assets) {
    this(workId, commentId, authorId, nickname, avatar, description, publishedAt, 0, assets, "");
  }

  public BridgeRequest(String workId, String commentId, String authorId, String nickname,
      String avatar, String description, long publishedAt, int commentAssetIndex, List<Asset> assets) {
    this(workId, commentId, authorId, nickname, avatar, description, publishedAt, commentAssetIndex, assets, "");
  }

  private static final Pattern WORK_ID = Pattern.compile("[0-9]{1,24}");
  private static final Pattern COMMENT_ID = Pattern.compile("[0-9]{0,24}");
  private static final Pattern AUTHOR_ID = Pattern.compile("[a-zA-Z0-9_-]{0,180}");
  private static final Pattern PUBLIC_ID = Pattern.compile("[a-zA-Z0-9_.-]{1,32}");
  private static final List<String> PLAY_HOSTS = List.of("douyin.com", "snssdk.com", "zijieapi.com");

  public static String publicAccount(String value) {
    if (value == null) return "";
    String id = value.trim();
    return !"0".equals(id) && PUBLIC_ID.matcher(id).matches() ? id : "";
  }
  private static final List<String> CDN = List.of("douyinvod.com", "douyinpic.com",
      "douyinstatic.com", "byteimg.com", "bytevcloudcdn.com", "bytecdn.cn", "pstatp.com",
      "ibytedtos.com", "amemv.com", "douyincdn.com");
  private static final java.util.regex.Pattern CDN_EDGE =
      java.util.regex.Pattern.compile("[a-z0-9]{32,63}\\.bdcgslb\\.com",
          java.util.regex.Pattern.CASE_INSENSITIVE);
  // This shared edge is valid only after a trusted media endpoint redirects to it.
  private static final java.util.regex.Pattern VIDEO_REDIRECT =
      java.util.regex.Pattern.compile("[a-f0-9]{48}\\.v\\.smtcdns\\.com",
          java.util.regex.Pattern.CASE_INSENSITIVE);
  private static final int MAX_URL = 4096;
  public static final int MAX_VIDEO_CANDIDATES = 6;

  public record Asset(String kind, String url, String still, List<String> motionMirrors,
      List<String> stillMirrors) {
    public Asset(String kind, String url, String still) { this(kind, url, still, List.of(), List.of()); }
    public Asset(String kind, String url, String still, List<String> motionMirrors) {
      this(kind, url, still, motionMirrors, List.of());
    }
    public Asset {
      motionMirrors = List.copyOf(motionMirrors);
      stillMirrors = List.copyOf(stillMirrors);
    }
  }

  private static boolean invalidMirrors(List<String> mirrors, String still) {
    if (mirrors.isEmpty()) return false;
    if (mirrors.size() >= MAX_VIDEO_CANDIDATES) return true;
    for (String mirror : mirrors) {
      if (!isMediaUrl(mirror) || mirror.equals(still)) return true;
    }
    return false;
  }

  public BridgeRequest {
    if (workId == null || !WORK_ID.matcher(workId).matches()
        || commentId == null || !COMMENT_ID.matcher(commentId).matches()
        || commentAssetIndex < 0
        || (commentId.isEmpty() && commentAssetIndex != 0)
        || authorId == null || !AUTHOR_ID.matcher(authorId).matches()
        || !bounded(nickname, 160) || !bounded(description, 2000)
        || avatar == null || (!avatar.isEmpty() && !isMediaUrl(avatar))
        || publishedAt < 0 || publishedAt > System.currentTimeMillis() + 86_400_000L
        || assets == null || assets.isEmpty()
        || (!commentId.isEmpty() && assets.size() != 1)) {
      throw new IllegalArgumentException("Invalid DouFusion request");
    }
    boolean video = assets.get(0) != null && "video".equals(assets.get(0).kind());
    if (video && assets.size() > MAX_VIDEO_CANDIDATES) {
      throw new IllegalArgumentException("Too many video candidates");
    }
    for (Asset asset : assets) {
      if (asset == null || asset.kind == null || !isMediaUrl(asset.url)
          || video != "video".equals(asset.kind) || asset.still == null
          || invalidMirrors(asset.stillMirrors, null)
          || switch (asset.kind) {
            case "live" -> !isMediaUrl(asset.still) || asset.still.equals(asset.url)
                || invalidMirrors(asset.motionMirrors, asset.still);
            case "video" -> !commentId.isEmpty() || !asset.still.isEmpty() || !asset.motionMirrors.isEmpty()
                || !asset.stillMirrors.isEmpty();
            case "image" -> !asset.still.isEmpty() || !asset.motionMirrors.isEmpty();
            default -> true;
          }) {
        throw new IllegalArgumentException("Invalid asset");
      }
    }
    assets = List.copyOf(assets);
    publicId = authorId.isEmpty() ? "" : publicAccount(publicId);
  }

  public String sourceKey() {
    if (commentId.isEmpty()) return workId;
    String key = workId + ":comment:" + commentId;
    return commentAssetIndex == 0 ? key : key + ":asset:" + commentAssetIndex;
  }

  public boolean isVideo() {
    return assets.get(0).kind.equals("video");
  }

  public String mediaKind() {
    if (isVideo()) return "video";
    boolean live = assets.stream().anyMatch(asset -> "live".equals(asset.kind));
    return assets.size() == 1 ? live ? "live" : "image" : live ? "mixed" : "album";
  }

  private static boolean bounded(String text, int max) {
    return text != null && text.length() <= max && text.indexOf('\0') < 0;
  }

  public static boolean isMediaUrl(String value) {
    return isMediaUrl(value, false);
  }

  public static boolean isMediaUrl(String value, boolean redirected) {
    if (!bounded(value, MAX_URL)) return false;
    try {
      URI uri = URI.create(value);
      if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
          || uri.getRawFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)
          || uri.getRawPath() == null || !uri.getRawPath().startsWith("/")) return false;
      if (HostAllowList.matchesParsed(uri, CDN)) return true;
      String host = uri.getHost();
      if (host != null && (CDN_EDGE.matcher(host).matches()
          || (redirected && VIDEO_REDIRECT.matcher(host).matches()))) return true;
      return HostAllowList.matchesParsed(uri, PLAY_HOSTS)
          && (uri.getRawPath().startsWith("/aweme/v1/play/")
              || uri.getRawPath().startsWith("/aweme/v1/playwm/"));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }
}
