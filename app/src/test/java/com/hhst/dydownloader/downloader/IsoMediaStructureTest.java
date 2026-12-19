package com.hhst.dydownloader.downloader;

import static org.junit.Assert.*;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class IsoMediaStructureTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  private File container(boolean movie, long mdatSize, int body, boolean extended) throws IOException {
    File file = folder.newFile();
    try (var out = new DataOutputStream(new FileOutputStream(file))) {
      out.writeInt(16);
      out.writeBytes("ftypisom");
      out.writeInt(0);
      if (movie) {
        out.writeInt(16);
        out.writeBytes("moov");
        out.writeInt(8);
        out.writeBytes("mvhd");
      }
      out.writeInt(extended ? 1 : (int) mdatSize);
      out.writeBytes("mdat");
      if (extended) out.writeLong(mdatSize);
      out.write(new byte[body]);
    }
    return file;
  }

  @Test public void identifiesActualContainerDuringBoundsCheck() throws IOException {
    File file = container(true, 12, 4, false);
    assertEquals("video/mp4", IsoMediaStructure.verify(file));
    try (var bytes = new java.io.RandomAccessFile(file, "rw")) {
      bytes.seek(8);
      bytes.writeBytes("qt  ");
    }
    assertEquals("video/quicktime", IsoMediaStructure.verify(file));
  }

  @Test public void acceptsNormalExtendedAndEndOfFileMediaBoxes() throws IOException {
    IsoMediaStructure.verify(container(true, 12, 4, false));
    IsoMediaStructure.verify(container(true, 20, 4, true));
    IsoMediaStructure.verify(container(true, 0, 4, false));
  }

  @Test public void acceptsMetadataAfterMediaAndMultipleFragments() throws IOException {
    var file = container(false, 9, 1, false);
    try (var out = new DataOutputStream(new FileOutputStream(file, true))) {
      out.writeInt(12);
      out.writeBytes("free");
      out.writeInt(0);
      out.writeInt(16);
      out.writeBytes("moov");
      out.writeInt(8);
      out.writeBytes("mvhd");
      out.writeInt(12);
      out.writeBytes("mdat");
      out.writeInt(1);
    }
    IsoMediaStructure.verify(file);
  }

  @Test public void rejectsPlausiblePrefixThatIsNotACompleteMovie() throws IOException {
    var file = folder.newFile();
    try (var out = new DataOutputStream(new FileOutputStream(file))) {
      out.writeInt(24);
      out.writeBytes("ftypisom");
    }
    assertThrows(IOException.class, () -> IsoMediaStructure.verify(file));
    var noMovie = container(false, 10, 2, false);
    var noData = container(true, 8, 0, false);
    assertThrows(IOException.class, () -> IsoMediaStructure.verify(noMovie));
    assertThrows(IOException.class, () -> IsoMediaStructure.verify(noData));
  }

  @Test public void rejectsTruncatedOrOverflowingBoxesWithoutReadingPayload() throws IOException {
    for (long size : new long[]{7, 15, 25, Long.MAX_VALUE, -1L}) {
      var file = container(true, size, 8, true);
      assertThrows(IOException.class, () -> IsoMediaStructure.verify(file));
    }
    var truncated = container(true, 100, 8, false);
    var partialHeader = container(true, 11, 4, false);
    assertThrows(IOException.class, () -> IsoMediaStructure.verify(truncated));
    assertThrows(IOException.class, () -> IsoMediaStructure.verify(partialHeader));
  }
}
