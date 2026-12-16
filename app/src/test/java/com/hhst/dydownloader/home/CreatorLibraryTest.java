package com.hhst.dydownloader.home;

import static org.junit.Assert.*;

import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import java.util.List;
import org.junit.Test;

public class CreatorLibraryTest {
  @Test public void groupsOnlyByPlatformAndIdAndReusesLatestAvailableProfileMetadata() {
    ResourceEntity latest = work(Platform.DOUYIN, "a-1", null);
    ResourceEntity older = work(Platform.DOUYIN, "a-1", "Creator");
    older.avatar = "https://p1.douyinpic.com/avatar";
    var otherPlatform = work(Platform.TIKTOK, "a-1", "Creator");
    var unknown = work(Platform.DOUYIN, "", "Creator");
    var archive = CreatorLibrary.group(List.of(latest, otherPlatform, older, unknown));
    assertEquals(2, archive.creators().size());
    assertEquals("Creator", archive.creators().get(0).nickname());
    assertEquals(older.avatar, archive.creators().get(0).avatar());
    assertEquals(List.of(latest, older), archive.creators().get(0).works());
    assertEquals(List.of(otherPlatform), archive.creators().get(1).works());
    assertEquals(List.of(unknown), archive.unknown());
  }

  @Test public void mediaFiltersHandleLegacyCoverRecordsAndMixedAlbums() {
    var oldVideo = work(Platform.DOUYIN, "x", "Creator");
    oldVideo.downloadPath = "content://media/external/video/media/12";
    oldVideo.childrenNum = 1;
    assertEquals(HomeMedia.VIDEO, HomeMedia.resolve(null, oldVideo.toResourceItem()));
    assertEquals(HomeMedia.IMAGE, HomeMedia.resolve("image", oldVideo.toResourceItem()));
    var mixed = HomeMedia.resolve("mixed", oldVideo.toResourceItem());
    assertTrue(mixed.matches("album"));
    assertTrue(mixed.matches("live"));
    assertFalse(mixed.matches("video"));
    assertTrue(HomeMedia.LIVE.matches("live"));
    assertFalse(HomeMedia.LIVE.matches("album"));
  }

  private ResourceEntity work(Platform platform, String account, String name) {
    var work = new ResourceEntity(platform, 0, 0, "work", CardType.ALBUM, 1, 1, false);
    work.authorSecUserId = account;
    work.authorNickname = name;
    work.downloadPath = "local-file";
    return work;
  }
}
