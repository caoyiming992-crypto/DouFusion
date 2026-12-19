package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

public class AlbumReplacementTest {
  @Test public void fullDownloadCannotDeleteUnreturnedSlidesOrOriginals() {
    var album = new AlbumReplacement("DOUYIN:123", -1, 2, i -> i == 0);
    assertFalse(album.obsoletePrimary("DOUYIN:123#live:1", null));
    assertFalse(album.obsoletePrimary("DOUYIN:123#photo:2", null));
    for (var old : List.of("#live:2", "#motion-original:2", "#still-original:2", "#clip:2",
        "#photo:3", "#photo:0", "#video", "#cover", "#photo:x", "#other#photo:1")) {
      assertThrows(old, IllegalStateException.class, () -> album.obsoletePrimary("DOUYIN:123" + old, null));
    }
    assertThrows(IllegalStateException.class, () -> album.obsoletePrimary("DOUYIN:456#photo:1", null));
    assertThrows(IllegalStateException.class, () -> album.obsoletePrimary(null, null));
  }

  @Test public void singleLiveSlotCanChangePackModeButMustKeepBothOriginalsAndOtherSlots() {
    var leaf = new AlbumReplacement("123", 2, 1, i -> i == 0);
    assertTrue(leaf.obsoletePrimary("123#live:3", "123#photo:3"));
    assertTrue(leaf.obsoletePrimary("123#clip:3", "123#live:3"));
    assertTrue(leaf.obsoletePrimary("123#photo:3", "123#live:3"));
    for (var key : List.of("123#photo:5", "123#motion-original:3", "123#still-original:3",
        "123#live:3", "123#live:4", "456#live:3")) {
      assertFalse(key, leaf.obsoletePrimary(key, "123#live:3"));
    }
    var still = new AlbumReplacement("123", 2, 1, i -> false);
    assertThrows(IllegalStateException.class, () -> still.obsoletePrimary("123#motion-original:3", "123#photo:3"));
    assertFalse(still.obsoletePrimary("123#live:2", "123#photo:3"));
  }
}
