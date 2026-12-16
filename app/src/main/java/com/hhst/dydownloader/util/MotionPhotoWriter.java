package com.hhst.dydownloader.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MotionPhotoWriter {
  private static final byte[] XMP_HEADER =
      "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);
  private static final Pattern MOTION_PHOTO_ITEM_PATTERN =
      Pattern.compile(
          "<Container:Item\\b[^>]*Item:Semantic=\"MotionPhoto\"[^>]*Item:Length=\"(\\d+)\"|"
              + "<Container:Item\\b[^>]*Item:Length=\"(\\d+)\"[^>]*Item:Semantic=\"MotionPhoto\"",
          Pattern.DOTALL);
  private static final Pattern MICRO_VIDEO_OFFSET_PATTERN =
      Pattern.compile("GCamera:MicroVideoOffset=\"(\\d+)\"");

  private static final int INITIAL_PROBE_HEADER_BYTES = 8 * 1024;
  private static final int MAX_PROBE_HEADER_BYTES = 128 * 1024;
  private static final int IO_BUFFER_SIZE = 64 * 1024;
  private static final long MAX_RENDER_PIXELS = 10_000_000L;
  private static final long HEADER_NEEDS_MORE_DATA = -2L;

  private MotionPhotoWriter() {}

  public interface ImageTranscoder {
    byte[] toJpeg(File imageFile) throws IOException;
  }

  public record Mp4Range(long offset, long length) {}

  public static void write(File stillImageFile, File videoFile, File outputFile)
      throws IOException {
    write(stillImageFile, videoFile, outputFile, MotionPhotoWriter::androidToJpeg);
  }

  public static void write(
      File stillImageFile, File videoFile, File outputFile, ImageTranscoder transcoder)
      throws IOException {
    if (stillImageFile == null || !stillImageFile.isFile()) {
      throw new IOException("Still image file missing");
    }
    if (videoFile == null || !videoFile.isFile()) {
      throw new IOException("Motion video file missing");
    }
    byte[] header;
    try (InputStream still = new FileInputStream(stillImageFile)) {
      header = still.readNBytes(4);
    }
    boolean jpeg = isJpeg(header);
    if (outputFile.getParentFile() != null) {
      outputFile.getParentFile().mkdirs();
    }

    File tmpOutput = new File(outputFile.getAbsolutePath() + ".tmp");
    try (OutputStream out = new FileOutputStream(tmpOutput, false);
        InputStream stillIn = jpeg ? new FileInputStream(stillImageFile)
            : new ByteArrayInputStream(transcoder.toJpeg(stillImageFile))) {
      writePacked(stillIn, videoFile, out);
    } catch (Exception e) {
      if (tmpOutput.exists()) {
        tmpOutput.delete();
      }
      if (e instanceof IOException ioException) {
        throw ioException;
      }
      throw new IOException("Failed writing MotionPhoto", e);
    }

    if (outputFile.exists()) {
      outputFile.delete();
    }
    if (!tmpOutput.renameTo(outputFile)) {
      tmpOutput.delete();
      throw new IOException("Cannot finalize MotionPhoto output");
    }
  }

  /** Writes a checked JPEG without recompression. The caller owns the pending output. */
  public static long writeJpeg(File stillImage, File video, OutputStream output) throws IOException {
    try (InputStream still = new FileInputStream(stillImage)) {
      return writePacked(still, video, output);
    }
  }

  private static long writePacked(InputStream still, File video, OutputStream output) throws IOException {
    long videoLength = video.length();
    if (!isMp4File(video)) throw new IOException("Invalid MP4 video for MotionPhoto");
    var out = new CountedOutput(output);
    byte[] buffer = new byte[IO_BUFFER_SIZE];
    writeJpegWithXmp(still, buildXmpApp1Segment(videoLength), out, buffer);
    long beforeVideo = out.bytes;
    try (InputStream in = new FileInputStream(video)) {
      for (int count; (count = in.read(buffer)) != -1; ) out.write(buffer, 0, count);
    }
    if (out.bytes - beforeVideo != videoLength) throw new IOException("Incomplete motion video");
    out.flush();
    return out.bytes;
  }

  private static final class CountedOutput extends BufferedOutputStream {
    private long bytes;

    CountedOutput(OutputStream output) {
      super(output, IO_BUFFER_SIZE);
    }

    @Override public void write(int value) throws IOException {
      super.write(value);
      bytes++;
    }

    @Override public void write(byte[] value, int offset, int length) throws IOException {
      if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
      super.write(value, offset, length);
      bytes += length;
    }
  }

  public static Mp4Range findEmbeddedMp4Range(File file) {
    if (file == null || !file.isFile()) {
      return null;
    }
    long totalLength = file.length();
    if (totalLength < 32) {
      return null;
    }
    try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
      return findEmbeddedMp4Range(raf, totalLength);
    } catch (IOException ignored) {
      return null;
    }
  }

  public static Mp4Range findEmbeddedMp4Range(FileDescriptor fd, long totalLength) {
    if (fd == null || !fd.valid() || totalLength < 32) {
      return null;
    }
    try {
      FileInputStream fis = new FileInputStream(fd);
      fis.getChannel().position(0);
      byte[] header =
          readUpTo(fis, (int) Math.min(totalLength, INITIAL_PROBE_HEADER_BYTES));
      long mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
      if (mp4Length == HEADER_NEEDS_MORE_DATA && totalLength > INITIAL_PROBE_HEADER_BYTES) {
        fis.getChannel().position(0);
        header = readUpTo(fis, (int) Math.min(totalLength, MAX_PROBE_HEADER_BYTES));
        mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
      }
      if (mp4Length <= 8 || mp4Length >= totalLength) {
        return null;
      }
      long offset = totalLength - mp4Length;
      fis.getChannel().position(offset);
      byte[] ftyp = new byte[8];
      if (!readFully(fis, ftyp) || !hasFtypBox(ftyp)) {
        return null;
      }
      return new Mp4Range(offset, mp4Length);
    } catch (IOException ignored) {
      return null;
    }
  }

  private static Mp4Range findEmbeddedMp4Range(RandomAccessFile raf, long totalLength)
      throws IOException {
    raf.seek(0);
    byte[] header = new byte[(int) Math.min(totalLength, INITIAL_PROBE_HEADER_BYTES)];
    raf.readFully(header);
    long mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
    if (mp4Length == HEADER_NEEDS_MORE_DATA && totalLength > INITIAL_PROBE_HEADER_BYTES) {
      raf.seek(0);
      header = new byte[(int) Math.min(totalLength, MAX_PROBE_HEADER_BYTES)];
      raf.readFully(header);
      mp4Length = parseMp4LengthFromJpegHeaderWithStatus(header);
    }
    if (mp4Length <= 8 || mp4Length >= totalLength) {
      return null;
    }
    long offset = totalLength - mp4Length;
    raf.seek(offset);
    byte[] ftyp = new byte[8];
    raf.readFully(ftyp);
    return hasFtypBox(ftyp) ? new Mp4Range(offset, mp4Length) : null;
  }

  private static long parseMp4LengthFromJpegHeaderWithStatus(byte[] bytes) {
    if (!isJpeg(bytes)) {
      return -1L;
    }
    int pos = 2;
    while (pos + 1 < bytes.length) {
      if ((bytes[pos] & 0xFF) != 0xFF) {
        return -1L;
      }
      while (pos < bytes.length && (bytes[pos] & 0xFF) == 0xFF) {
        pos++;
      }
      if (pos >= bytes.length) {
        return HEADER_NEEDS_MORE_DATA;
      }
      int marker = bytes[pos++] & 0xFF;
      if (marker == 0xDA || marker == 0xD9) {
        return -1L;
      }
      if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
        continue;
      }
      if (pos + 1 >= bytes.length) {
        return HEADER_NEEDS_MORE_DATA;
      }
      int segmentLength = ((bytes[pos] & 0xFF) << 8) | (bytes[pos + 1] & 0xFF);
      if (segmentLength < 2) {
        return -1L;
      }
      if (pos + segmentLength > bytes.length) {
        return HEADER_NEEDS_MORE_DATA;
      }
      int payloadStart = pos + 2;
      int payloadLength = segmentLength - 2;
      if (marker == 0xE1 && startsWith(bytes, payloadStart, payloadLength, XMP_HEADER)) {
        String xmp =
            new String(
                bytes,
                payloadStart + XMP_HEADER.length,
                payloadLength - XMP_HEADER.length,
                StandardCharsets.UTF_8);
        long parsed = extractMotionPhotoLength(xmp);
        if (parsed > 0) {
          return parsed;
        }
      }
      pos += segmentLength;
    }
    return HEADER_NEEDS_MORE_DATA;
  }

  private static long extractMotionPhotoLength(String xmp) {
    Matcher itemMatcher = MOTION_PHOTO_ITEM_PATTERN.matcher(xmp);
    if (itemMatcher.find()) {
      String group1 = itemMatcher.group(1);
      String value = group1 != null ? group1 : itemMatcher.group(2);
      if (value != null) {
        return parsePositiveLong(value);
      }
    }
    Matcher legacyMatcher = MICRO_VIDEO_OFFSET_PATTERN.matcher(xmp);
    if (legacyMatcher.find()) {
      return parsePositiveLong(legacyMatcher.group(1));
    }
    return -1L;
  }

  private static long parsePositiveLong(String value) {
    try {
      long parsed = Long.parseLong(value);
      return parsed > 0 ? parsed : -1L;
    } catch (NumberFormatException ignored) {
      return -1L;
    }
  }

  private static byte[] buildXmpApp1Segment(long videoLength) throws IOException {
    String xmpXml =
        String.format(
            Locale.ROOT,
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                + "<rdf:Description rdf:about=\"\""
                + " xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\""
                + " xmlns:Container=\"http://ns.google.com/photos/1.0/container/\""
                + " xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\""
                + " GCamera:MotionPhoto=\"1\""
                + " GCamera:MotionPhotoVersion=\"1\""
                + " GCamera:MotionPhotoPresentationTimestampUs=\"0\">"
                + "<Container:Directory><rdf:Seq>"
                + "<rdf:li rdf:parseType=\"Resource\">"
                + "<Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\" Item:Length=\"0\" Item:Padding=\"0\"/>"
                + "</rdf:li>"
                + "<rdf:li rdf:parseType=\"Resource\">"
                + "<Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"%d\" Item:Padding=\"0\"/>"
                + "</rdf:li>"
                + "</rdf:Seq></Container:Directory>"
                + "</rdf:Description>"
                + "</rdf:RDF>"
                + "</x:xmpmeta>",
            videoLength);
    byte[] xmpBytes = xmpXml.getBytes(StandardCharsets.UTF_8);
    int segmentLength = 2 + XMP_HEADER.length + xmpBytes.length;
    if (segmentLength > 0xFFFF) {
      throw new IOException("XMP segment exceeds APP1 limit");
    }
    ByteArrayOutputStream segment = new ByteArrayOutputStream(segmentLength + 2);
    segment.write(0xFF);
    segment.write(0xE1);
    segment.write((segmentLength >> 8) & 0xFF);
    segment.write(segmentLength & 0xFF);
    segment.write(XMP_HEADER);
    segment.write(xmpBytes);
    return segment.toByteArray();
  }

  private static void writeJpegWithXmp(InputStream still, byte[] xmpSegment, OutputStream out, byte[] scan)
      throws IOException {
    var in = new DataInputStream(new BufferedInputStream(still, IO_BUFFER_SIZE));
    if (in.readUnsignedShort() != 0xFFD8) throw new IOException("Invalid JPEG signature");
    out.write(0xFF);
    out.write(0xD8);
    int marker = nextMarker(in);
    if (marker == 0xE0) {
      writeSegment(marker, readSegment(in), out);
      marker = nextMarker(in);
    }
    out.write(xmpSegment);
    while (marker != 0xD9) {
      byte[] segment = readSegment(in);
      if (marker != 0xE1 || !startsWith(segment, 0, segment.length, XMP_HEADER)) {
        writeSegment(marker, segment, out);
      }
      marker = marker == 0xDA ? copyScan(in, out, scan) : nextMarker(in);
    }
    out.write(0xFF);
    out.write(0xD9);
  }

  private static byte[] readSegment(DataInputStream in) throws IOException {
    int length = in.readUnsignedShort() - 2;
    if (length < 0) throw new IOException("Invalid JPEG segment length");
    byte[] segment = new byte[length];
    in.readFully(segment);
    return segment;
  }

  private static void writeSegment(int marker, byte[] segment, OutputStream out) throws IOException {
    int length = segment.length + 2;
    out.write(0xFF);
    out.write(marker);
    out.write(length >>> 8);
    out.write(length & 0xFF);
    out.write(segment);
  }

  private static int nextMarker(DataInputStream in) throws IOException {
    if (in.readUnsignedByte() != 0xFF) throw new IOException("Invalid JPEG marker");
    int marker;
    do { marker = in.readUnsignedByte(); } while (marker == 0xFF);
    return marker;
  }

  private static int copyScan(DataInputStream in, OutputStream out, byte[] scan) throws IOException {
    while (true) {
      in.mark(scan.length);
      int length = in.read(scan);
      if (length < 0) throw new java.io.EOFException("JPEG scan has no ending marker");
      int copied = 0;
      for (int index = 0; index < length; ) {
        if (scan[index++] != (byte) 0xFF) continue;
        int prefix = index - 1;
        while (index < length && scan[index] == (byte) 0xFF) index++;
        if (index == length) {
          out.write(scan, copied, prefix - copied);
          in.reset();
          in.skipNBytes(prefix);
          int marker = nextMarker(in);
          if (!isScanMarker(marker)) return marker;
          out.write(0xFF);
          out.write(marker);
          copied = length;
          break;
        }
        int marker = scan[index++] & 0xFF;
        if (!isScanMarker(marker)) {
          out.write(scan, copied, prefix - copied);
          in.reset();
          in.skipNBytes(index);
          return marker;
        }
        if (index - prefix > 2) {
          out.write(scan, copied, prefix - copied);
          out.write(0xFF);
          out.write(marker);
          copied = index;
        }
      }
      out.write(scan, copied, length - copied);
    }
  }

  private static boolean isScanMarker(int marker) {
    return marker == 0 || (marker >= 0xD0 && marker <= 0xD7);
  }

  private static synchronized byte[] androidToJpeg(File imageFile) throws IOException {
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(imageFile.getAbsolutePath(), options);
    if (options.outWidth <= 0 || options.outHeight <= 0) {
      throw new IOException("Cannot decode still image dimensions");
    }
    int sample = 1;
    while ((long) (options.outWidth / sample) * (options.outHeight / sample) > MAX_RENDER_PIXELS) {
      sample *= 2;
    }
    options.inJustDecodeBounds = false;
    options.inSampleSize = sample;
    Bitmap bitmap = BitmapFactory.decodeFile(imageFile.getAbsolutePath(), options);
    if (bitmap == null) {
      throw new IOException("Cannot decode still image");
    }
    try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
      if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, baos)) {
        throw new IOException("Cannot encode JPEG for MotionPhoto");
      }
      return baos.toByteArray();
    } finally {
      bitmap.recycle();
    }
  }

  private static boolean isJpeg(byte[] bytes) {
    return bytes != null
        && bytes.length >= 4
        && (bytes[0] & 0xFF) == 0xFF
        && (bytes[1] & 0xFF) == 0xD8;
  }

  private static boolean isMp4File(File file) throws IOException {
    if (file.length() < 12) return false;
    try (InputStream in = new FileInputStream(file)) {
      byte[] header = in.readNBytes(12);
      return header.length == 12 && hasFtypBox(header)
          && !(header[8] == 'q' && header[9] == 't' && header[10] == ' ' && header[11] == ' ');
    }
  }

  private static boolean hasFtypBox(byte[] header) {
    return header != null
        && header.length >= 8
        && header[4] == 0x66
        && header[5] == 0x74
        && header[6] == 0x79
        && header[7] == 0x70;
  }

  private static boolean startsWith(byte[] source, int offset, int length, byte[] prefix) {
    if (length < prefix.length || offset + prefix.length > source.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (source[offset + i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }


  private static byte[] readUpTo(InputStream in, int maxBytes) throws IOException {
    byte[] buffer = new byte[maxBytes];
    int total = 0;
    while (total < maxBytes) {
      int read = in.read(buffer, total, maxBytes - total);
      if (read < 0) {
        break;
      }
      total += read;
    }
    if (total == maxBytes) {
      return buffer;
    }
    byte[] exact = new byte[total];
    System.arraycopy(buffer, 0, exact, 0, total);
    return exact;
  }

  private static boolean readFully(InputStream in, byte[] target) throws IOException {
    int total = 0;
    while (total < target.length) {
      int read = in.read(target, total, target.length - total);
      if (read < 0) {
        return false;
      }
      total += read;
    }
    return true;
  }
}
