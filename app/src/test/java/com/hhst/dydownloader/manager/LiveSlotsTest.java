package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.model.CardType;
import java.util.List;
import org.junit.Test;

public class LiveSlotsTest {
  private ResourceEntity slot(String key) {
    var e = new ResourceEntity();
    e.sourceKey = "work#" + key;
    e.type = key.startsWith("motion-") ? CardType.VIDEO : CardType.PHOTO;
    return e;
  }

  @Test public void missingWrongOrDuplicateMotionCannotSatisfyMixedAlbum() {
    var image = slot("photo:1");
    var live = slot("live:2");
    var still = slot("still-original:2");
    var clip = slot("motion-original:2");
    var kinds = List.of("image","live");
    assertTrue(DownloadQueue.completeSlots(List.of(image,live,still,clip),kinds));
    assertTrue(DownloadQueue.completeSlots(List.of(image,slot("photo:2"),clip),kinds));
    assertFalse(DownloadQueue.completeSlots(List.of(image,live,still),kinds));
    assertFalse(DownloadQueue.completeSlots(List.of(image,live,still,slot("motion-original:1")),kinds));
    assertFalse(DownloadQueue.completeSlots(List.of(image,live,still,clip,clip),kinds));
  }
}
