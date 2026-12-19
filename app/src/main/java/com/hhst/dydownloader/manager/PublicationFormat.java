package com.hhst.dydownloader.manager;

import java.io.IOException;

final class PublicationFormat {
  private PublicationFormat() {}

  static String canonical(String mime) {
    return switch (mime) {
      case "image/jpg", "image/pjpeg" -> "image/jpeg";
      case "image/x-png" -> "image/png";
      case "image/x-webp" -> "image/webp";
      case "image/heic-sequence" -> "image/heic";
      case "image/heif-sequence" -> "image/heif";
      default -> mime;
    };
  }

  static String filename(String name, String mime) throws IOException {
    String extension = switch (mime) {
      case "image/jpeg" -> "jpg";
      case "image/heic" -> "heic";
      case "image/heif" -> "heif";
      case "image/png" -> "png";
      case "image/webp" -> "webp";
      case "image/gif" -> "gif";
      case "image/avif" -> "avif";
      case "image/bmp", "image/x-ms-bmp" -> "bmp";
      case "image/tiff" -> "tiff";
      case "video/quicktime" -> "mov";
      case "video/mp4" -> "mp4";
      default -> throw new IOException("无法保存的媒体类型 " + mime);
    };
    int dot = name.lastIndexOf('.');
    if (dot >= 0 && name.length() - dot - 1 == extension.length() && name.endsWith(extension)) return name;
    return (dot < 0 ? name : name.substring(0, dot)) + "." + extension;
  }
}
