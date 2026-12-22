package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import org.junit.Test;

public class PublicationFormatTest {
  @Test public void earlyReservationOnlyForMatchingConcretePath() {
    assertEquals("image/jpeg",PublicationFormat.hint("/a.B.JPG",true));
    assertEquals("image/webp",PublicationFormat.hint("/p.webp",true));
    assertEquals("video/mp4",PublicationFormat.hint("/video.mp4",false));
    assertEquals("",PublicationFormat.hint("/a.jpg",false));
    assertEquals("",PublicationFormat.hint("/video",true));
    assertEquals("",PublicationFormat.hint("/mp4.jpg/clip",false));
    assertEquals("",PublicationFormat.hint("/video.mp4",true));
  }

  @Test public void nameMatchesInspectedTypeEvenWithMisleadingUrl() throws Exception {
    for (String suffix : new String[] {"png", "webp", "avif", "heic", "heif", "gif", "bmp", "tiff"}) {
      assertEquals("end_02_original." + suffix, PublicationFormat.filename("end_02_original.jpg", "image/" + suffix));
    }
    assertEquals("end_02_motion.mov", PublicationFormat.filename("end_02_motion.mp4", "video/quicktime"));
    assertEquals("end_02_motion.mp4", PublicationFormat.filename("end_02_motion.mov", "video/mp4"));
    assertThrows(java.io.IOException.class, () -> PublicationFormat.filename("unsafe.jpg", "text/html"));
  }

  @Test public void normalizesAliasesAndReusesAlreadyCorrectNames() throws Exception {
    String name = new String("id_01.jpg");
    assertSame(name, PublicationFormat.filename(name, PublicationFormat.canonical("image/pjpeg")));
    assertEquals("image/webp", PublicationFormat.canonical("image/x-webp"));
    assertEquals("image/heif", PublicationFormat.canonical("image/heif-sequence"));
    assertEquals("image/heic", PublicationFormat.canonical("image/heic-sequence"));
  }
}
