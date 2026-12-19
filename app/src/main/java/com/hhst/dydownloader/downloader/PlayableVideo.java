package com.hhst.dydownloader.downloader;

import android.content.Context;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.io.File;
import java.io.IOException;

/** Checks the same platform demuxers and decoders that the standalone preview uses. */
public final class PlayableVideo {
  private PlayableVideo() {}

  private static MediaCodecList cachedDecoders;

  private static synchronized MediaCodecList decoders() {
    if (cachedDecoders == null) cachedDecoders = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
    return cachedDecoders;
  }

  public static void prepareDecoders() {
    try { decoders(); }
    catch (RuntimeException unavailable) {
      // Failure to warm a system service must not poison the process or the pending row.
      // verify() still requires a functioning decoder.
    }
  }

  public record Dimensions(int width, int height) {}

  public static Dimensions verify(File file) throws IOException {
    MediaExtractor extractor = new MediaExtractor();
    try (var stream = new java.io.FileInputStream(file)) {
      extractor.setDataSource(stream.getFD());
      return requireReadableVideo(extractor);
    } catch (RuntimeException error) {
      throw new IOException("系统无法读取视频编码", error);
    } finally {
      extractor.release();
    }
  }

  public static void verifyEmbedded(File file, long offset, long length) throws IOException {
    MediaExtractor extractor = new MediaExtractor();
    try (var input = new java.io.FileInputStream(file)) {
      extractor.setDataSource(input.getFD(), offset, length);
      requireReadableVideo(extractor);
    } catch (RuntimeException failure) {
      throw new IOException("无法读取实况动态片段", failure);
    } finally {
      extractor.release();
    }
  }

  public static boolean canReadSaved(Context context, String path) {
    if (path == null || path.isBlank()) return false;
    MediaExtractor extractor = new MediaExtractor();
    try {
      extractor.setDataSource(context, StorageReferenceUtils.parseReference(path), null);
      requireReadableVideo(extractor);
      return true;
    } catch (IOException | RuntimeException error) {
      return false;
    } finally {
      extractor.release();
    }
  }

  static Dimensions requireReadableVideo(MediaExtractor extractor) throws IOException {
    for (int index = 0; index < extractor.getTrackCount(); index++) {
      MediaFormat track = extractor.getTrackFormat(index);
      String mime = track.getString(MediaFormat.KEY_MIME);
      if (mime == null || !mime.startsWith("video/")) continue;
      if (decoders().findDecoderForFormat(track) == null) continue;
      extractor.selectTrack(index);
      try {
        if (extractor.getSampleSize() > 0 &&
            (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) == 0) {
          return new Dimensions(track.getInteger(MediaFormat.KEY_WIDTH, 0),
              track.getInteger(MediaFormat.KEY_HEIGHT, 0));
        }
      } finally {
        extractor.unselectTrack(index);
      }
    }
    throw new IOException("没有系统支持且可读取的视频轨道");
  }
}
