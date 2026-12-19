package com.hhst.dydownloader.downloader;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;

/** Check the original's box boundaries without reading any video sample data.
 * A decoder may successfully read the first frame of a truncated fast-start MP4. */
public final class IsoMediaStructure {
  private IsoMediaStructure() {}

  public static String verify(File file) throws IOException {
    String mime = "video/mp4";
    boolean movie = false;
    boolean media = false;
    var header = ByteBuffer.allocate(8);
    try (var input = new RandomAccessFile(file, "r")) {
      long length = input.length();
      for (long offset = 0; offset < length; ) {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
        long remaining = length - offset;
        if (remaining < 8) throw new IOException("视频容器头不完整");
        if (offset != 0) input.seek(offset);
        input.readFully(header.array());
        long size = Integer.toUnsignedLong(header.getInt(0));
        int type = header.getInt(4);
        int base = 8;
        if (size == 1) {
          if (remaining < 16) throw new IOException("视频扩展长度字段不完整");
          input.readFully(header.array());
          size = header.getLong(0);
          base = 16;
        } else if (size == 0) {
          size = remaining;
        }
        if (type == 0x75756964) base += 16; // uuid includes a user type
        if (size < base || size > remaining) throw new IOException("视频容器段长度无效或数据不完整");
        switch (type) {
          case 0x66747970 -> { // ftyp
            if (size - base < 8) throw new IOException("视频格式信息不完整");
            if (offset == 0 && input.readInt() == 0x71742020) mime = "video/quicktime"; // qt
          }
          case 0x6d6f6f76 -> movie |= size - base >= 8; // moov
          case 0x6d646174 -> media |= size > base;      // mdat
        }
        offset += size;
      }
    }
    if (!movie || !media) throw new IOException("视频缺少元数据或媒体内容");
    return mime;
  }
}
