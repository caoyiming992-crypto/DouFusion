package com.hhst.dydownloader.manager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import com.hhst.dydownloader.db.DownloadTaskEntity;
import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class DownloadPayloadFactoryTest {
  private static ResourceItem slide(String key, String still, String clip) {
    return new ResourceItem(Platform.DOUYIN, null, -1L, 0, "", "", CardType.PHOTO, 0, 0,
        true, still, null, key, clip.isEmpty() ? List.of() : List.of(clip), true, "", "");
  }

  private static ResourceItem album(List<ResourceItem> children, String motion) {
    return new ResourceItem(Platform.DOUYIN, null, -1L, 0, "", "", CardType.ALBUM, 0, 2,
        false, "https://example.com/first.jpg", children, "12345678",
        List.of("https://example.com/first.jpg", motion), true, "", "");
  }

  private static AwemeProfile mixed(String id, String still) {
    return new AwemeProfile(Platform.DOUYIN, id, MediaType.IMAGE, "", 0, "", "", "",
        "https://example.com/new-first.jpg", List.of("https://example.com/new-first.jpg", still),
        List.of("https://example.com/new-first.jpg", "https://example.com/new-motion"),
        List.of(MediaType.IMAGE, MediaType.VIDEO));
  }

  @Test public void restoredAlbumWithoutChildrenReacquiresBothSidesOfTheSameSlot() throws Exception {
    for (String clip : List.of("https://example.com/old.mp4", "https://example.com/opaque")) {
      var before = album(List.of(slide("12345678#live:2", "https://example.com/old.jpg", clip)), clip);
      var stored = DownloadTaskEntity.fromTask(new DownloadTask(before));
      var restored = stored.toTask().getResourceItem();
      assertEquals(before.downloadUrls(), restored.downloadUrls());
      var requests = new java.util.concurrent.atomic.AtomicInteger();
      var factory = new DownloadPayloadFactory((platform, cookie, id) -> {
        requests.incrementAndGet();
        assertEquals(Platform.DOUYIN, platform);
        assertEquals("12345678", id);
        return mixed(id, "https://example.com/new-second.jpg");
      });
      var result = factory.build("", restored);
      assertEquals("https://example.com/new-second.jpg", result.coverUrlAt(1));
      assertEquals("https://example.com/new-motion", result.urls().get(1));
      assertEquals(MediaType.VIDEO, result.mediaTypeAt(1));
      assertEquals(1, requests.get());
    }
  }

  @Test public void missingOrConflictingMotionAddressNeverSuppliesAStaleStill() throws Exception {
    String clip = "https://example.com/current.mp4";
    for (String stale : List.of("", "https://example.com/foreign.mp4")) {
      var child = slide("12345678#live:2", "https://example.com/stale.jpg", stale);
      var calls = new java.util.concurrent.atomic.AtomicInteger();
      var factory = new DownloadPayloadFactory((p, c, id) -> {
        calls.incrementAndGet();
        return mixed(id, "https://example.com/refreshed.jpg");
      });
      var payload = factory.build("", album(List.of(child), clip));
      assertEquals(1, calls.get());
      assertEquals("https://example.com/refreshed.jpg", payload.coverUrlAt(1));
      assertEquals("https://example.com/new-motion", payload.urls().get(1));
    }
  }

  @Test public void reconstructedChildCannotPairFirstSlideWithLaterMotion() throws Exception {
    String clip = "https://example.com/current.mp4";
    var child = slide("12345678#live:2", "https://example.com/first.jpg", clip);
    var factory = new DownloadPayloadFactory((p, c, id) -> mixed(id, "https://example.com/second.jpg"));
    var payload = factory.build("", album(List.of(child), clip));
    assertEquals("https://example.com/second.jpg", payload.coverUrlAt(1));
    assertEquals("https://example.com/new-motion", payload.urls().get(1));
  }

  @Test public void knownLiveChildOutranksOpaqueUrlWithoutAnotherRequest() throws Exception {
    String clip = "https://example.com/opaque";
    var album = album(List.of(slide("12345678#live:2", "https://example.com/second.jpg", clip)), clip);
    var factory = new DownloadPayloadFactory((p, c, id) -> { throw new AssertionError("extra request"); });
    var result = factory.build("", album);
    assertEquals(MediaType.VIDEO, result.mediaTypeAt(1));
    assertEquals("https://example.com/second.jpg", result.coverUrlAt(1));
    assertEquals(3, result.transferParts().size());
  }

  @Test public void ordinaryStaticAlbumDoesNotNeedAnotherRequest() throws Exception {
    var item = album(null, "https://example.com/a.webp?signature=s");
    var factory = new DownloadPayloadFactory((p, c, id) -> { throw new AssertionError("extra request"); });
    assertEquals(item.downloadUrls(), factory.build("", item).urls());
  }

  @Test public void coverOfAnotherWorkIsNeverPairedWithCurrentMotion() throws Exception {
    var item = album(List.of(slide("999#photo:2", "", "https://example.com/foreign.jpg")),
        "https://example.com/old.mp4");
    var factory = new DownloadPayloadFactory((p, c, id) -> mixed(id, "https://example.com/second.jpg"));
    var result = factory.build("", item);
    assertEquals("https://example.com/second.jpg", result.coverUrlAt(1));
    assertEquals("https://example.com/new-motion", result.urls().get(1));
  }

  @Test public void refreshedOrRestoredLiveLeafAlwaysUsesItsOwnIndex() throws Exception {
    var factory = new DownloadPayloadFactory((p, c, id) -> mixed(id, "https://example.com/second.jpg"));
    for (var item : List.of(
        slide("12345678#live:2", "", "https://example.com/old.mp4"),
        slide("12345678#live:2", "https://example.com/expired.jpg", ""))) {
      var result = factory.build("", item);
      assertEquals(List.of("https://example.com/new-motion"), result.urls());
      assertEquals("https://example.com/second.jpg", result.coverUrlAt(0));
    }
  }

  @Test public void missingOrMismatchedLiveOriginalCannotBecomeACompletedClip() {
    var item = album(null, "https://example.com/old.mp4");
    var wrongKind = new AwemeProfile(Platform.DOUYIN, "12345678", MediaType.IMAGE, "", 0,
        "", "", "", "", List.of("first.jpg", "second.jpg"), List.of("one.jpg", "two.jpg"),
        List.of(MediaType.IMAGE, MediaType.IMAGE));
    var wrongPlatform = new AwemeProfile(Platform.TIKTOK, "12345678", MediaType.IMAGE, "", 0,
        "", "", "", "", List.of("first.jpg", "second.jpg"), List.of("one.jpg", "two.mp4"),
        List.of(MediaType.IMAGE, MediaType.VIDEO));
    for (var profile : List.of(wrongKind, wrongPlatform, mixed("999", "other.jpg"),
        mixed("12345678", ""), mixed("12345678", "https://example.com/new-motion"))) {
      var factory = new DownloadPayloadFactory((p, c, id) -> profile);
      assertThrows(IOException.class, () -> factory.build("", item, true));
    }
  }

  @Test public void refreshingSelectedVideoCoverDoesNotDownloadTheVideo() throws Exception {
    var factory = new DownloadPayloadFactory((p, c, id) -> new AwemeProfile(
        p, id, MediaType.VIDEO, "", 0, "", "", "", "https://example.com/fresh.jpg", List.of(),
        List.of("https://example.com/video.mp4"), List.of()));
    var result = factory.build("", slide("12345678#cover", "", "https://example.com/old.jpg"), true);
    assertEquals(List.of("https://example.com/fresh.jpg"), result.urls());
    assertEquals(MediaType.IMAGE, result.mediaTypeAt(0));
  }

  @Test public void restoredLinkMustNotSilentlyShrinkTheAlbumSeenAtParseTime() {
    var original = new ResourceItem(Platform.DOUYIN, null, 0L, 0, "", "", CardType.ALBUM,
        0, 3, false, "https://example.com/first.jpg", null, "12345678", List.of(), true, "", "");
    var factory = new DownloadPayloadFactory((p, c, id) -> mixed(id, "https://example.com/second.jpg"));
    assertThrows(IOException.class, () -> factory.build("", original));
  }

  @Test
  public void build_imagePostUsesPhotoChildAsCoverForLiveAsset() throws Exception {
    ResourceItem liveCoverChild =
        new ResourceItem(
            null, null, 1L, CardType.PHOTO.getIconResId(), "Photo 01 - Cover", "", CardType.PHOTO,
            1L, 0, true, "https://example.com/thumb.jpg", null, "aweme123#photo:1",
            List.of("https://example.com/cover.jpg"), true, "", "");
    ResourceItem liveVideoChild =
        new ResourceItem(
            null, null, 1L, CardType.VIDEO.getIconResId(), "Photo 01", "", CardType.VIDEO, 1L, 0,
            true, "https://example.com/thumb.jpg", null, "aweme123#live:1",
            List.of("https://example.com/live.mp4"), false, "", "");
    ResourceItem rootItem =
        new ResourceItem(
            null, 1L, 0L, CardType.ALBUM.getIconResId(), "Work", "", CardType.ALBUM, 1L, 2, false,
            "https://example.com/root-thumb.jpg", List.of(liveCoverChild, liveVideoChild),
            "aweme123", List.of("https://example.com/live.mp4"), true, "", "");

    DownloadPayload payload = new DownloadPayloadFactory().build("", rootItem);

    assertEquals("https://example.com/cover.jpg", payload.coverUrlAt(0));
  }

  @Test
  public void build_videoUsesRootThumbnailAsCover() throws Exception {
    ResourceItem videoRoot =
        new ResourceItem(
            null, 1L, 0L, CardType.ALBUM.getIconResId(), "Video Work", "", CardType.ALBUM, 1L, 1,
            false, "https://example.com/video-thumb.jpg", null, "aweme456",
            List.of("https://example.com/video.mp4"), false, "", "");

    DownloadPayload payload = new DownloadPayloadFactory().build("", videoRoot);

    assertEquals("https://example.com/video-thumb.jpg", payload.coverUrlAt(0));
  }

  @Test
  public void build_liveLeafUsesThumbnailAsCover() throws Exception {
    ResourceItem liveLeaf =
        new ResourceItem(
            null, null, 1L, CardType.VIDEO.getIconResId(), "Photo 01", "", CardType.VIDEO, 1L, 0,
            true, "https://example.com/live-cover.jpg", null, "aweme789#live:1",
            List.of("https://example.com/live.mp4"), false, "", "");

    DownloadPayload payload = new DownloadPayloadFactory().build("", liveLeaf);

    assertEquals("https://example.com/live-cover.jpg", payload.coverUrlAt(0));
  }

  @Test
  public void build_nonFirstLiveLeafResolvesCoverAtIndexZero() throws Exception {
    ResourceItem liveLeaf =
        new ResourceItem(
            null, null, 1L, CardType.PHOTO.getIconResId(), "Photo 03", "", CardType.PHOTO, 1L, 0,
            true, "https://example.com/live-cover-3.jpg", null, "aweme789#live:3",
            List.of("https://example.com/live3.mp4"), true, "", "");

    DownloadPayload payload = new DownloadPayloadFactory().build("", liveLeaf);

    assertEquals("https://example.com/live-cover-3.jpg", payload.coverUrlAt(0));
  }

  @Test
  public void build_missingUrlsUsesPlatformSpecificProfileLoader() throws Exception {
    AtomicReference<Platform> requestedPlatform = new AtomicReference<>();
    AtomicReference<String> requestedSourceKey = new AtomicReference<>();
    DownloadPayloadFactory factory =
        new DownloadPayloadFactory(
            (platform, cookie, sourceKey) -> {
              requestedPlatform.set(platform);
              requestedSourceKey.set(sourceKey);
              return new AwemeProfile(
                  Platform.TIKTOK, "7345678901234567890", MediaType.VIDEO, "TikTok work", 1L,
                  "creator", "secUid", "", "https://example.com/cover.jpg",
                  List.of("https://example.com/cover.jpg"),
                  List.of("https://example.com/video.mp4"), List.of());
            });
    ResourceItem item =
        new ResourceItem(
            Platform.TIKTOK, 1L, 0L, CardType.ALBUM.getIconResId(), "TikTok work", "",
            CardType.ALBUM, 1L, 0, false, "https://example.com/cover.jpg", null,
            "7345678901234567890", List.of(), false, "", "");

    DownloadPayload payload = factory.build("cookie", item);

    assertEquals(Platform.TIKTOK, requestedPlatform.get());
    assertEquals("7345678901234567890", requestedSourceKey.get());
    assertNotNull(payload.profile());
    assertEquals(Platform.TIKTOK, payload.profile().platform());
    assertEquals("https://example.com/video.mp4", payload.urls().get(0));
  }
  @Test public void refreshingASelectedLivePhotoUsesCoverFromTheSameNewSlide() throws Exception {
    var factory = new DownloadPayloadFactory((platform, cookie, source) -> new AwemeProfile(
        platform, source, MediaType.IMAGE, "Album", 1L, "", "", "", "",
        List.of("https://example.com/fresh-slide1.jpg", "https://example.com/fresh-slide2.jpg"),
        List.of("https://example.com/fresh1.mp4", "https://example.com/fresh2.mp4"),
        List.of(MediaType.VIDEO, MediaType.VIDEO)));
    var item = new ResourceItem(Platform.DOUYIN, null, 1L, 0, "", "", CardType.PHOTO, 1L, 1,
        true, "https://example.com/expired2.jpg", null, "123456789#live:2",
        List.of("https://example.com/expired2.mp4"), true, "", "");
    var refreshed = factory.build("", item, true);
    assertEquals(List.of("https://example.com/fresh2.mp4"), refreshed.urls());
    assertEquals("https://example.com/fresh-slide2.jpg", refreshed.coverUrlAt(0));
  }
  @Test public void parsedAlbumReusesIdenticalMediaAndFallsBackWhenStaleOrMismatched() throws Exception {
    final String id = "7345678901234567890";
    final String detail = """
        {"aweme_detail":{"aweme_id":"7345678901234567890","images":[
          {"url_list":["https://p.douyinpic.com/original-image"]},
          {"url_list":["https://p.douyinpic.com/original-live-cover"],
           "video":{"play_addr":{"url_list":["https://v.douyinvod.com/original-live"]}}}
        ]}}
        """;
    var requests = new java.util.concurrent.atomic.AtomicInteger();
    var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      org.junit.Assert.assertTrue(chain.request().url().encodedPath().contains("/aweme/detail/"));
      requests.incrementAndGet();
      try {
        Thread.sleep(150); // Identical per-request delay for the A/B replay.
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new java.io.InterruptedIOException();
      }
      return new okhttp3.Response.Builder().request(chain.request())
          .protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
          .body(okhttp3.ResponseBody.create(detail, okhttp3.MediaType.get("application/json")))
          .build();
    }).build();
    var parser = new com.hhst.dydownloader.douyin.DouyinDownloader(client, "UIFID=fixture");
    var factory = new DownloadPayloadFactory((platform, cookie, key) -> parser.collectWorkInfo(key));
    var item = new ResourceItem(Platform.DOUYIN, null, 0L, 0, "Album", "", CardType.ALBUM,
        0L, 2, false, "", null, id, List.of(), true, "", "");

    for (int i = 0; i < 8; i++) {
      boolean reuse = i % 4 == 1 || i % 4 == 2;
      requests.set(0);
      long start = System.nanoTime();
      var parsed = parser.collectWorkInfo("https://www.douyin.com/note/" + id);
      var payload = reuse ? factory.build("", item, false, parsed) : factory.build("", item, false);
      long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
      assertEquals(reuse ? 1 : 2, requests.get());
      assertEquals(parsed, payload.profile());
      assertEquals(List.of("https://p.douyinpic.com/original-image",
          "https://v.douyinvod.com/original-live"), payload.urls());
      assertEquals(MediaType.IMAGE, payload.mediaTypeAt(0));
      assertEquals(MediaType.VIDEO, payload.mediaTypeAt(1));
      assertEquals("https://p.douyinpic.com/original-live-cover", payload.coverUrlAt(1));
      System.out.println("album-replay " + (reuse ? "reuse" : "baseline") + " "
          + requests.get() + " " + elapsedMs);
    }
    var parsed = parser.collectWorkInfo(id);
    var task = new DownloadTask(item);
    task.parsedProfile = parsed;
    task.parsedAt = 100;
    assertEquals(parsed, task.takeParsedProfile(60_099));
    assertEquals(null, task.takeParsedProfile(60_099));
    task.parsedProfile = parsed;
    assertEquals(null, task.takeParsedProfile(60_100));

    requests.set(0);
    factory.build("", item, true, parsed);
    assertEquals(1, requests.get());
    var wrongPlatform = new AwemeProfile(Platform.TIKTOK, id, MediaType.IMAGE, "", 0L, "", "", "",
        "", List.of(), List.of("https://example.com/wrong-work"), List.of());
    assertEquals(parsed.downloadUrls(), factory.build("", item, false, wrongPlatform).urls());
    assertEquals(2, requests.get());
  }

}
