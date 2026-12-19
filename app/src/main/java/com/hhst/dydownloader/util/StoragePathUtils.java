package com.hhst.dydownloader.util;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

public final class StoragePathUtils {
  public static final String PUBLIC_DOWNLOADS_DIRECTORY_NAME = "DYDownloader";
  public static final String DEFAULT_FILE_NAME_TEMPLATE = "{desc}";
  private static final int MAX_SEGMENT_LENGTH = 48;
  private static final int MAX_FILE_NAME_LENGTH = 96;
  private static final Pattern TEMPLATE_FIELD = Pattern.compile("\\{(author|desc|date|id)\\}");

  private static final Pattern UNSAFE_RUN =
      Pattern.compile("[\\\\/:*?\"<>|\\p{Cs}\\p{Cntrl}\\s]+");
  private static final Pattern UNDERSCORES = Pattern.compile("_+");
  private static final Pattern EDGE_UNDERSCORES = Pattern.compile("^_+|_+$");

  private StoragePathUtils() {}

  public static String albumBase(String baseName, int index) {
    int position = index + 1;
    return baseName + (position < 10 ? "_0" : "_") + position;
  }

  public static String expandFileNameTemplate(
      String template, String author, String desc, String date, String id) {
    String value =
        template == null || template.isBlank() ? DEFAULT_FILE_NAME_TEMPLATE : template.trim();
    if (DEFAULT_FILE_NAME_TEMPLATE.equals(value)) return normalizeSeparators(nullSafe(desc));
    Matcher matcher = TEMPLATE_FIELD.matcher(value);
    StringBuffer expanded = new StringBuffer();
    while (matcher.find()) {
      String replacement = switch (matcher.group(1)) {
        case "author" -> author;
        case "desc" -> desc;
        case "date" -> date;
        default -> id;
      };
      matcher.appendReplacement(expanded, Matcher.quoteReplacement(nullSafe(replacement)));
    }
    matcher.appendTail(expanded);
    return normalizeSeparators(expanded.toString());
  }

  private static String normalizeSeparators(String value) {
    if (value.indexOf('_') < 0) return value;
    String body = value.contains("__") ? UNDERSCORES.matcher(value).replaceAll("_") : value;
    return EDGE_UNDERSCORES.matcher(body).replaceAll("");
  }

  private static String nullSafe(String value) {
    return value == null ? "" : value.trim();
  }

  public static String joinSegments(String... segments) {
    if (segments == null || segments.length == 0) {
      return "";
    }
    List<String> normalizedSegments = new ArrayList<>();
    for (String segment : segments) {
      String normalized = sanitizeSegment(segment, "");
      if (!normalized.isBlank()) {
        normalizedSegments.add(normalized);
      }
    }
    return String.join("/", normalizedSegments);
  }

  public static String normalizeRelativeDir(String relativeDir) {
    if (relativeDir == null || relativeDir.isBlank()) return "";
    return joinSegments(relativeDir.replace('\\', '/').split("/"));
  }

  public static String sanitizeSegment(String raw, String fallback) {
    return shortenWithHash(normalizeName(raw, fallback), MAX_SEGMENT_LENGTH);
  }

  public static String sanitizeFileName(String raw, String fallback) {
    String value = normalizeName(raw, fallback);
    int extensionIndex = value.lastIndexOf('.');
    String extension =
        extensionIndex > 0 && extensionIndex < value.length() - 1
            ? value.substring(extensionIndex)
            : "";
    String baseName = extension.isEmpty() ? value : value.substring(0, extensionIndex);
    int maxBaseLength = Math.max(12, MAX_FILE_NAME_LENGTH - extension.length());
    baseName = shortenWithHash(baseName, maxBaseLength);
    return (baseName + extension).trim();
  }

  private static String normalizeName(String raw, String fallback) {
    String value = cleanName(raw);
    return value.isEmpty() ? cleanName(fallback) : value;
  }

  private static String cleanName(String raw) {
    // Use the same Unicode categories on Android as before. Runs of invalid
    // characters previously became spaces before a separate whitespace pass.
    String value = UNSAFE_RUN.matcher(nullSafe(raw)).replaceAll(" ");
    int start = 0, end = value.length();
    while (start < end && (value.charAt(start) == '.' || value.charAt(start) <= ' ')) start++;
    while (start < end && (value.charAt(end - 1) == '.' || value.charAt(end - 1) <= ' ')) end--;
    return value.substring(start, end);
  }

  public static String stableToken(String raw) {
    CRC32 crc32 = new CRC32();
    byte[] bytes = (raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8);
    crc32.update(bytes, 0, bytes.length);
    return java.util.HexFormat.of().toHexDigits((int) crc32.getValue());
  }

  public static String shortenWithHash(String value, int maxLength) {
    if (value == null) {
      return "";
    }
    String normalized = value.trim();
    if (normalized.length() <= maxLength || maxLength <= 0) {
      return normalized;
    }
    String suffix = "_" + stableToken(normalized);
    int prefixLength = Math.max(12, maxLength - suffix.length());
    if (prefixLength >= normalized.length()) {
      return normalized;
    }
    // String indices count UTF-16 code units; never keep only half of a surrogate pair.
    if (Character.isHighSurrogate(normalized.charAt(prefixLength - 1))
        && Character.isLowSurrogate(normalized.charAt(prefixLength))) {
      prefixLength--;
    }
    String prefix = normalized.substring(0, prefixLength).trim();
    return prefix.isEmpty() ? suffix.substring(1) : prefix + suffix;
  }
}
