package com.hhst.dydownloader.manager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.hhst.dydownloader.douyin.AwemeProfile;
import com.hhst.dydownloader.douyin.MediaType;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class DownloadPayloadFactoryTest {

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
