package com.hhst.dydownloader.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public class MotionPhotoWriterTest {
  @Test public void streamedWrapperPreservesConvertedImageAndFullVideo() throws Exception {
    var dir = Files.createTempDirectory("motion-buffer");
    var still = Files.write(dir.resolve("cover.png"), new byte[]{(byte) 0x89, 80, 78, 71});
    byte[] scan = new byte[512 * 1024 + 163];
    java.util.Arrays.fill(scan, (byte) 15);
    byte[] jpeg = buildMinimalJpeg(true, scan);
    byte[] mp4 = buildFakeMp4(31849);
    var clip = Files.write(dir.resolve("video.mp4"), mp4);
    var expected = dir.resolve("expected.jpg");
    MotionPhotoWriter.write(still.toFile(),clip.toFile(),expected.toFile(), ignored -> jpeg);
    var buffer = new okio.Buffer();
    for (int i = 0; i < jpeg.length; i += 743) {
      buffer.outputStream().write(jpeg, i, Math.min(743, jpeg.length-i));
    }
    var output = dir.resolve("wrapper.jpg");
    MotionPhotoWriter.writeEncoded(still.toFile(), clip.toFile(), output.toFile(),
        ignored -> buffer.inputStream());
    assertEquals(0L, buffer.size());
    assertArrayEquals(Files.readAllBytes(expected), Files.readAllBytes(output));
    assertEquals(mp4.length, MotionPhotoWriter.findEmbeddedMp4Range(output.toFile()).length());
  }

  @Test public void truncatedConversionCannotReplaceThePreviousWrapper() throws Exception {
    var dir = Files.createTempDirectory("motion-truncated");
    var still = Files.write(dir.resolve("cover.webp"), new byte[]{82, 73, 70, 70});
    var clip = Files.write(dir.resolve("video.mp4"), buildFakeMp4(768));
    byte[] saved = buildMinimalJpeg(false, new byte[]{2, 4, 5});
    var output = Files.write(dir.resolve("held.jpg"), saved);
    org.junit.Assert.assertThrows(java.io.IOException.class,
        () -> MotionPhotoWriter.writeEncoded(still.toFile(), clip.toFile(), output.toFile(),
            ignored -> new java.io.ByteArrayInputStream(java.util.Arrays.copyOf(saved, saved.length-2))));
    assertArrayEquals(saved, Files.readAllBytes(output));
    org.junit.Assert.assertFalse(Files.exists(dir.resolve("held.jpg.tmp")));
  }

  @Test public void failedRenameNeverDeletesAnExistingDestination() throws Exception {
    var folder = Files.createTempDirectory("motion-rename");
    var still = Files.write(folder.resolve("cover.jpg"), buildMinimalJpeg(false, new byte[]{1, 2}));
    var clip = Files.write(folder.resolve("video.mp4"), buildFakeMp4(128));
    var reserved = Files.createDirectory(folder.resolve("occupied"));
    org.junit.Assert.assertThrows(java.io.IOException.class,
        () -> MotionPhotoWriter.write(still.toFile(), clip.toFile(), reserved.toFile()));
    assertTrue(Files.isDirectory(reserved));
    org.junit.Assert.assertFalse(Files.exists(folder.resolve("occupied.tmp")));
  }


  @Test
  public void write_embedsXmpAndAppendsMp4ReadableByRangeFinder() throws Exception {
    File tempDir = Files.createTempDirectory("motion-photo-test").toFile();
    tempDir.deleteOnExit();

    byte[] jpeg = buildMinimalJpeg(true, new byte[] {0x11, (byte) 0xFF, 0x00, 0x22});
    byte[] mp4 = buildFakeMp4(256);

    File stillFile = new File(tempDir, "still.jpg");
    File videoFile = new File(tempDir, "video.mp4");
    File outFile = new File(tempDir, "motion.jpg");
    try (FileOutputStream out = new FileOutputStream(stillFile)) {
      out.write(jpeg);
    }
    try (FileOutputStream out = new FileOutputStream(videoFile)) {
      out.write(mp4);
    }

    MotionPhotoWriter.write(stillFile, videoFile, outFile, f -> jpeg);

    byte[] result = Files.readAllBytes(outFile.toPath());
    var streamed = new ByteArrayOutputStream();
    assertEquals(result.length, MotionPhotoWriter.writeJpeg(stillFile, videoFile, streamed));
    assertArrayEquals(result, streamed.toByteArray());
    assertEquals((byte) 0xFF, result[0]);
    assertEquals((byte) 0xD8, result[1]);

    String text = new String(result, StandardCharsets.UTF_8);
    assertTrue(text.contains("GCamera:MotionPhoto=\"1\""));
    assertTrue(text.contains("Item:Semantic=\"MotionPhoto\""));
    assertTrue(text.contains("Item:Length=\"" + mp4.length + "\""));

    MotionPhotoWriter.Mp4Range range = MotionPhotoWriter.findEmbeddedMp4Range(outFile);
    assertNotNull(range);
    assertEquals(mp4.length, range.length());
    assertEquals(result.length - mp4.length, range.offset());
    assertEquals((byte) 0xFF, result[(int) range.offset() - 2]);
    assertEquals((byte) 0xD9, result[(int) range.offset() - 1]);

    byte[] extractedMp4 = new byte[(int) range.length()];
    System.arraycopy(result, (int) range.offset(), extractedMp4, 0, (int) range.length());
    assertArrayEquals(mp4, extractedMp4);

    try (FileInputStream fis = new FileInputStream(outFile)) {
      MotionPhotoWriter.Mp4Range fdRange =
          MotionPhotoWriter.findEmbeddedMp4Range(fis.getFD(), outFile.length());
      assertNotNull(fdRange);
      assertEquals(range, fdRange);
    }
  }

  @Test
  public void write_transcodesNonJpegStillImageAndStripsOldXmp() throws Exception {
    File tempDir = Files.createTempDirectory("motion-photo-transcode").toFile();
    tempDir.deleteOnExit();

    byte[] fakeWebp = new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
    byte[] transcodedJpeg = buildMinimalJpeg(false, new byte[] {0x44, 0x55});
    byte[] mp4 = buildFakeMp4(128);

    File stillFile = new File(tempDir, "still.webp");
    File videoFile = new File(tempDir, "video.mp4");
    File outFile = new File(tempDir, "motion.jpg");
    Files.write(stillFile.toPath(), fakeWebp);
    Files.write(videoFile.toPath(), mp4);

    MotionPhotoWriter.write(stillFile, videoFile, outFile, f -> transcodedJpeg);

    MotionPhotoWriter.Mp4Range range = MotionPhotoWriter.findEmbeddedMp4Range(outFile);
    assertNotNull(range);
    assertEquals(mp4.length, range.length());
  }

  @Test
  public void findEmbeddedMp4Range_returnsNullForPlainJpeg() throws Exception {
    File tempDir = Files.createTempDirectory("motion-photo-plain").toFile();
    tempDir.deleteOnExit();

    File plainJpeg = new File(tempDir, "plain.jpg");
    Files.write(plainJpeg.toPath(), buildMinimalJpeg(false, new byte[] {0x01, 0x02}));

    assertNull(MotionPhotoWriter.findEmbeddedMp4Range(plainJpeg));
  }

  @Test public void largeOriginalJpegStreamsWithoutTranscoding() throws Exception {
    var dir = Files.createTempDirectory("dfp-motion-large");
    var still = dir.resolve("still.jpg");
    var clip = dir.resolve("clip.mp4");
    var result = dir.resolve("motion.jpg");
    try {
      byte[] jpeg = buildMinimalJpeg(false, new byte[]{1, 2});
      Files.write(still, java.util.Arrays.copyOf(jpeg, jpeg.length - 2));
      try (var large = new java.io.RandomAccessFile(still.toFile(), "rw")) {
        large.seek(33L * 1024 * 1024);
        large.writeShort(0xFFD9);
      }
      byte[] mp4 = buildFakeMp4(256);
      Files.write(clip, mp4);
      MotionPhotoWriter.write(still.toFile(), clip.toFile(), result.toFile(), ignored -> {
        throw new AssertionError("Original JPEG should not be transcoded");
      });
      assertEquals(mp4.length, MotionPhotoWriter.findEmbeddedMp4Range(result.toFile()).length());
      assertTrue(Files.size(result) > Files.size(still));
    } finally {
      Files.deleteIfExists(result);
      Files.deleteIfExists(clip);
      Files.deleteIfExists(still);
      Files.delete(dir);
    }
  }

  @Test public void preservesStuffedAndRestartBytesAtScanChunkBoundaries() throws Exception {
    var dir = Files.createTempDirectory("motion-scan-boundary");
    var still = dir.resolve("still.jpg");
    var clip = dir.resolve("clip.mp4");
    var result = dir.resolve("motion.jpg");
    try {
      byte[] scan = new byte[3 * 65536 + 9];
      java.util.Arrays.fill(scan, (byte) 7);
      scan[65535] = (byte) 0xFF;
      scan[65536] = 0;
      scan[2 * 65536 - 1] = (byte) 0xFF;
      scan[2 * 65536] = (byte) 0xD3;
      Files.write(still, buildMinimalJpeg(false, scan));
      Files.write(clip, buildFakeMp4(256));
      MotionPhotoWriter.write(still.toFile(), clip.toFile(), result.toFile());
      var range = MotionPhotoWriter.findEmbeddedMp4Range(result.toFile());
      assertNotNull(range);
      byte[] packed = Files.readAllBytes(result);
      int scanEnd = Math.toIntExact(range.offset()) - 2;
      assertArrayEquals(scan, java.util.Arrays.copyOfRange(packed, scanEnd - scan.length, scanEnd));
    } finally {
      Files.deleteIfExists(result);
      Files.deleteIfExists(clip);
      Files.deleteIfExists(still);
      Files.delete(dir);
    }
  }

  @Test public void progressiveScansAndMetadataAtEveryBufferBoundaryKeepOriginalBytes() throws Exception {
    var dir = Files.createTempDirectory("dfp-scans");
    var still = dir.resolve("still.jpg");
    var clip = dir.resolve("clip.mp4");
    try {
      byte[] video = buildFakeMp4(140123);
      Files.write(clip,video);
      for (int edge : new int[]{8192, 32768, 65536, 131072}) {
        for (int offset=-3; offset<=3; offset++) {
          var scan = new ByteArrayOutputStream();
          scan.write(new byte[edge - 30 + offset]);
          scan.write(new byte[]{-1,0, -1,-42, 7, -1,-2,0,5,1,2,3, -1,-38,0,8,1,1,0,0,63,0, 9,-1,0,6});
          byte[] original = buildMinimalJpeg(false,scan.toByteArray());
          Files.write(still,original);
          var output = new ByteArrayOutputStream();
          long length = MotionPhotoWriter.writeJpeg(still.toFile(),clip.toFile(),output);
          byte[] data = output.toByteArray();
          assertEquals(data.length,length);
          int position = 20;
          assertEquals(0xE1, data[position+1] & 255);
          int next = position+2+((data[position+2]&255)<<8)+(data[position+3]&255);
          assertArrayEquals(java.util.Arrays.copyOfRange(original,position,original.length),
              java.util.Arrays.copyOfRange(data,next,data.length-video.length));
          assertArrayEquals(video,java.util.Arrays.copyOfRange(data,data.length-video.length,data.length));
        }
      }
      Files.write(still,java.util.Arrays.copyOf(buildMinimalJpeg(false,new byte[65536]),65536+31));
      org.junit.Assert.assertThrows(java.io.IOException.class, () ->
          MotionPhotoWriter.writeJpeg(still.toFile(),clip.toFile(),new ByteArrayOutputStream()));
    } finally {
      Files.deleteIfExists(still);
      Files.deleteIfExists(clip);
      Files.deleteIfExists(dir);
    }
  }

  @Test public void consecutiveScanBoundariesCanEndAtTheSameOffset() throws Exception {
    var dir = Files.createTempDirectory("dfp-repeat-boundary");
    var still = dir.resolve("still.jpg");
    var clip = dir.resolve("motion.mp4");
    try {
      byte[] scan = new byte[2*65536+17];
      for (int i = 1; i <= 2; i++) {
        scan[i*65536-31] = -1;
        scan[i*65536-30] = (byte)(i == 2 ? 0xD0 : 0);
      }
      Files.write(still, buildMinimalJpeg(false,scan));
      Files.write(clip, buildFakeMp4(64));
      var output = new ByteArrayOutputStream();
      MotionPhotoWriter.writeJpeg(still.toFile(),clip.toFile(),output);
      int end = output.size()-64-2;
      assertArrayEquals(scan,java.util.Arrays.copyOfRange(output.toByteArray(),end-scan.length,end));
    } finally {
      Files.deleteIfExists(still);
      Files.deleteIfExists(clip);
      Files.deleteIfExists(dir);
    }
  }

  private static byte[] buildMinimalJpeg(boolean withOldXmp, byte[] entropyData) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(0xFF);
    out.write(0xD8);
    out.write(new byte[] {(byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0});
    if (withOldXmp) {
      byte[] oldXmp = "http://ns.adobe.com/xap/1.0/\0<old/>".getBytes(StandardCharsets.US_ASCII);
      int len = oldXmp.length + 2;
      out.write(0xFF);
      out.write(0xE1);
      out.write((len >> 8) & 0xFF);
      out.write(len & 0xFF);
      out.write(oldXmp);
    }
    out.write(new byte[] {(byte) 0xFF, (byte) 0xDA, 0x00, 0x08, 1, 1, 0, 0, 63, 0});
    out.write(entropyData);
    out.write(0xFF);
    out.write(0xD9);
    return out.toByteArray();
  }

  private static byte[] buildFakeMp4(int length) {
    byte[] mp4 = new byte[length];
    mp4[0] = 0x00;
    mp4[1] = 0x00;
    mp4[2] = 0x00;
    mp4[3] = 0x18;
    mp4[4] = 'f';
    mp4[5] = 't';
    mp4[6] = 'y';
    mp4[7] = 'p';
    mp4[8] = 'm';
    mp4[9] = 'p';
    mp4[10] = '4';
    mp4[11] = '2';
    return mp4;
  }

  @Test public void unsupportedEncodingAndDeviceWriteFailureAreDistinct() throws Exception {
    File still = Files.createTempFile("encoding", ".jpg").toFile();
    File clip = Files.createTempFile("clip", ".mp4").toFile();
    try {
      Files.write(still.toPath(), buildMinimalJpeg(true, new byte[]{0x13,0x28}));
      Files.write(clip.toPath(), buildFakeMp4(256));
      var full = new java.io.IOException("no space");
      var failing = new java.io.OutputStream() {
        public void write(int b) throws java.io.IOException { throw full; }
      };
      org.junit.Assert.assertSame(full, org.junit.Assert.assertThrows(java.io.IOException.class,
          () -> MotionPhotoWriter.writeJpeg(still, clip, failing)));
      Files.write(clip.toPath(), new byte[20]);
      org.junit.Assert.assertThrows(MotionPhotoWriter.Unsupported.class,
          () -> MotionPhotoWriter.writeJpeg(still, clip, new ByteArrayOutputStream()));
    } finally {
      still.delete();
      clip.delete();
    }
  }
}
