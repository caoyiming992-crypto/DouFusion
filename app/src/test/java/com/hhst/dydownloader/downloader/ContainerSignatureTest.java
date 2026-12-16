package com.hhst.dydownloader.downloader;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class ContainerSignatureTest {
  @Rule public TemporaryFolder testDir = new TemporaryFolder();

  @Test public void recognizesIsoStillWithoutTreatingItAsVideo() throws Exception {
    for (String brand : List.of("heic", "avif", "mif1")) {
      File file = container(brand, "isom");
      assertTrue(HttpDownloader.ExpectedContent.IMAGE.matchesSignature(file));
      assertFalse(HttpDownloader.ExpectedContent.VIDEO.matchesSignature(file));
    }
    File compatible = container("isom", "avif");
    assertTrue(HttpDownloader.ExpectedContent.IMAGE.matchesSignature(compatible));
    assertFalse(HttpDownloader.ExpectedContent.VIDEO.matchesSignature(compatible));
    assertEquals("image/avif", HttpDownloader.imageMime(container("mif1", "avif")));
    assertEquals("image/heic", HttpDownloader.imageMime(container("mif1", "heic")));
  }

  @Test public void handlesQuickTimeAndMp4AsVideo() throws Exception {
    for (String brand : List.of("qt  ", "mp42")) {
      File file = container(brand, brand);
      assertTrue(HttpDownloader.ExpectedContent.VIDEO.matchesSignature(file));
      assertFalse(HttpDownloader.ExpectedContent.IMAGE.matchesSignature(file));
    }
  }

  @Test public void cookiesStayOnApprovedTlsHosts() {
    var scope = new PlatformRequestContext("", "", "session=test", List.of("douyin.com"));
    assertTrue(scope.shouldAttachCookie("https://www.douyin.com/file"));
    assertFalse(scope.shouldAttachCookie("https://www.douyin.com.example.org/file"));
    assertFalse(scope.shouldAttachCookie("http://www.douyin.com/file"));
  }

  private File container(String major, String compatible) throws Exception {
    File file = testDir.newFile();
    byte[] header = ByteBuffer.allocate(20).putInt(20).put("ftyp".getBytes(StandardCharsets.US_ASCII))
        .put(major.getBytes(StandardCharsets.US_ASCII)).putInt(0)
        .put(compatible.getBytes(StandardCharsets.US_ASCII)).array();
    Files.write(file.toPath(), header);
    return file;
  }
}
