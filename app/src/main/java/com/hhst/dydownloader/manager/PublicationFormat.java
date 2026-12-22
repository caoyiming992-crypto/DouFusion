package com.hhst.dydownloader.manager;

import java.io.IOException;

final class PublicationFormat {
  private PublicationFormat() {}

  // Advisory only. The verified payload, never the URL, decides the published MIME.
  static String hint(String path, boolean image) {
    int dot = path.lastIndexOf('.');
    if (dot < 0 || path.length() - dot > 5) return "";
    String suffix = path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    if (!image) return switch (suffix) {
      case "mp4" -> "video/mp4";
      case "mov" -> "video/quicktime";
      default -> "";
    };
    return switch (suffix) {
      case "jpg", "jpeg" -> "image/jpeg";
      case "png", "webp", "heic", "heif", "avif", "gif" -> "image/" + suffix;
      default -> "";
    };
  }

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
