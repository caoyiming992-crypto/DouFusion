package com.hhst.dydownloader.manager;

import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.DouyinDownloader;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.tiktok.TikTokDownloader;
import com.hhst.dydownloader.util.MediaSourceUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class DownloadPayloadFactory {
  private final ProfileLoader profileLoader;

  DownloadPayloadFactory() {
    this(DownloadPayloadFactory::loadProfile);
  }

  DownloadPayloadFactory(ProfileLoader profileLoader) {
    this.profileLoader = profileLoader;
  }

  private static AwemeProfile loadProfile(Platform platform, String cookie, String sourceKey)
      throws Exception {
    if (platform == Platform.TIKTOK) {
      return new TikTokDownloader(cookie).collectWorkInfo(sourceKey);
    }
    return new DouyinDownloader(cookie).collectWorkInfo(sourceKey);
  }

  DownloadPayload build(String cookie, ResourceItem item) throws Exception {
    return build(cookie, item, false);
  }

  DownloadPayload build(String cookie, ResourceItem item, boolean refresh) throws Exception {
    return build(cookie, item, refresh, null);
  }

  DownloadPayload build(String cookie, ResourceItem item, boolean refresh, AwemeProfile parsed)
      throws Exception {
    List<String> urls = item.downloadUrls();
    int selected = SourceKeyUtils.imageLeafIndex(item.sourceKey());
    boolean album = item.imagePost() || selected >= 0;
    String key = SourceKeyUtils.rawSourceKey(SourceKeyUtils.baseOf(item.sourceKey()));
    boolean videoCover = item.sourceKey().endsWith("#cover");
    if (!refresh && !urls.isEmpty()) {
      if (videoCover) return image(null, urls.get(0));
      if (!album) return video(item, null, urls);
    }

    var slots = album && !urls.isEmpty() ? existingSlots(item, urls, selected) : null;
    if (!refresh && slots != null && slots.complete()) {
      return new DownloadPayload(null, urls, true, slots.types(), slots.covers());
    }

    if (key.isBlank()) throw new IOException("缺少可核对的作品标识");
    AwemeProfile profile = !refresh && matches(parsed, item.platform(), key)
        ? parsed : profileLoader.load(item.platform(), cookie, key);
    if (!matches(profile, item.platform(), key)) throw new IOException("重新解析的作品与原任务不一致");
    if (videoCover) {
      if (profile.mediaType() != MediaType.VIDEO) throw new IOException("原作品已不包含所选视频封面");
      return image(profile, profile.thumbnailUrl());
    }

    List<String> fresh = profile.downloadUrls();
    if (fresh.isEmpty()) throw new IOException("No downloadable URLs");
    if (profile.mediaType() != MediaType.IMAGE) {
      if (album) throw new IOException("原作品已不包含所选图集");
      return video(item, profile, fresh);
    }

    // Never mix a newly resolved motion with a stale leaf or the work's first thumbnail.
    // Standalone link tasks retain the logical slide count, but no signed URLs after restart.
    int expected = urls.isEmpty() && item.imagePost() && !item.isLeaf() && item.id() == null
        ? item.childrenNum() : urls.size();
    if (selected >= fresh.size() || (selected < 0 && fresh.size() < expected)) {
      throw new IOException("原作品已不包含所选图片");
    }
    boolean liveSelection = SourceKeyUtils.liveIndex(item.sourceKey()) >= 0;
    int count = selected >= 0 ? 1 : fresh.size();
    var types = new ArrayList<MediaType>(count);
    var covers = new ArrayList<String>(count);
    for (int i = 0; i < count; i++) {
      int index = selected >= 0 ? selected : i;
      MediaType type = profile.mediaTypeAt(index);
      boolean expectedMotion = liveSelection
          || (slots != null && i < slots.types().size() && slots.types().get(i) == MediaType.VIDEO);
      if (expectedMotion && type != MediaType.VIDEO) {
        throw new IOException("图集第 " + (index + 1) + " 项缺少实况动态原件");
      }
      String still = index < profile.thumbnailUrls().size() ? normalize(profile.thumbnailUrls().get(index)) : "";
      if (type == MediaType.VIDEO && (profile.thumbnailUrls().size() != fresh.size()
          || !validStill(still, fresh.get(index)))) {
        throw new IOException("图集第 " + (index + 1) + " 项缺少对应的实况静态原图");
      }
      types.add(type);
      covers.add(still);
    }
    return new DownloadPayload(profile, selected >= 0 ? List.of(fresh.get(selected)) : fresh,
        true, types, covers);
  }

  private static boolean matches(AwemeProfile profile, Platform platform, String key) {
    return profile != null && platform == profile.platform() && key.equals(profile.awemeId());
  }

  private DownloadPayload video(ResourceItem item, AwemeProfile profile, List<String> urls) {
    String cover = firstNonBlank(profile == null ? "" : profile.thumbnailUrl(),
        findVideoCoverFromChildren(item), item.thumbnailUrl());
    return new DownloadPayload(profile, urls, false,
        java.util.Collections.nCopies(urls.size(), MediaType.VIDEO), List.of(cover));
  }

  private DownloadPayload image(AwemeProfile profile, String url) throws IOException {
    if (normalize(url).isEmpty()) throw new IOException("原作品已不包含所选视频封面");
    return new DownloadPayload(profile, List.of(url), true, List.of(MediaType.IMAGE), List.of(url));
  }

  private record AlbumSlots(List<MediaType> types, List<String> covers, boolean complete) {
    static final java.util.regex.Pattern STILL_PATH = java.util.regex.Pattern.compile(
        "(?i)^[^?#]+[.](?:jpe?g|png|webp|heic|heif|avif|gif)(?:[?#].*)?$");
  }

  private AlbumSlots existingSlots(ResourceItem item, List<String> urls, int selected) {
    int size = urls.size();
    var types = new ArrayList<MediaType>(java.util.Collections.nCopies(size, null));
    var covers = new ArrayList<>(java.util.Collections.nCopies(size, ""));
    if (selected >= 0) {
      boolean live = SourceKeyUtils.liveIndex(item.sourceKey()) >= 0;
      types.set(0, live ? MediaType.VIDEO : MediaType.IMAGE);
      // ResourceFragment can reconstruct non-first leaves from only the parent's thumbnail.
      if (!live) covers.set(0, urls.get(0));
      else if (selected == 0 || item.parentId() == null || item.parentId() >= 0) {
        covers.set(0, normalize(item.thumbnailUrl()));
      }
    } else if (item.children() != null) {
      String base = SourceKeyUtils.baseOf(item.sourceKey());
      for (ResourceItem child : item.children()) {
        if (child == null || child.platform() != item.platform()
            || !base.equals(SourceKeyUtils.baseOf(child.sourceKey()))) continue;
        int index = SourceKeyUtils.imageLeafIndex(child.sourceKey());
        if (index < 0 || index >= size) continue;
        String url = firstUrl(child.downloadUrls());
        if (SourceKeyUtils.liveIndex(child.sourceKey()) >= 0) {
          if (!url.equals(urls.get(index))) continue;
          types.set(index, MediaType.VIDEO);
          // The fallback album builder can assign the first thumbnail to every live slide.
          String still = normalize(child.thumbnailUrl());
          boolean inherited = index > 0 && child.parentId() != null && child.parentId() < 0
              && still.equals(normalize(item.thumbnailUrl()));
          if (!inherited && covers.get(index).isBlank()) covers.set(index, still);
        } else if (!url.isEmpty()) {
          // Older profiles stored an explicit original still beside the motion child.
          if (url.equals(urls.get(index))) types.set(index, MediaType.IMAGE);
          covers.set(index, url);
        }
      }
    }

    boolean complete = true;
    for (int i = 0; i < size; i++) {
      String url = urls.get(i);
      if (types.get(i) == null) {
        if (MediaSourceUtils.isLikelyVideoSource(url)) types.set(i, MediaType.VIDEO);
        else {
          types.set(i, MediaType.IMAGE);
          // Room does not persist children. An opaque URL alone cannot establish its role.
          if (item.platform() == Platform.DOUYIN && !AlbumSlots.STILL_PATH.matcher(url).matches()) complete = false;
        }
      }
      if (types.get(i) == MediaType.VIDEO && !validStill(covers.get(i), url)) complete = false;
    }
    return new AlbumSlots(types, covers, complete);
  }

  private static boolean validStill(String still, String motion) {
    return !still.isBlank() && !motion.isBlank() && !still.equals(motion);
  }

  private String findVideoCoverFromChildren(ResourceItem item) {
    if (item == null || item.children() == null) {
      return "";
    }
    for (ResourceItem child : item.children()) {
      if (child == null) {
        continue;
      }
      if (child.sourceKey() != null && child.sourceKey().endsWith("#cover")) {
        String candidate = firstNonBlank(firstUrl(child.downloadUrls()), child.thumbnailUrl());
        if (!candidate.isBlank()) {
          return candidate;
        }
      }
    }
    return "";
  }

  private String firstUrl(List<String> urls) {
    if (urls == null || urls.isEmpty()) {
      return "";
    }
    for (String url : urls) {
      String normalized = normalize(url);
      if (!normalized.isBlank()) {
        return normalized;
      }
    }
    return "";
  }

  private String firstNonBlank(String... values) {
    if (values == null) {
      return "";
    }
    for (String value : values) {
      String normalized = normalize(value);
      if (!normalized.isBlank()) {
        return normalized;
      }
    }
    return "";
  }

  private String normalize(String value) {
    return value == null ? "" : value.trim();
  }

  interface ProfileLoader {
    AwemeProfile load(Platform platform, String cookie, String sourceKey) throws Exception;
  }
}
