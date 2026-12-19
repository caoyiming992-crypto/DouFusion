package com.hhst.dydownloader.util;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/** Only newline-committed, exact MediaStore item URIs may be reconciled after a crash. */
public final class PublicationJournal {
  private static final Pattern ITEM = Pattern.compile(
      "content://media/external(?:_primary)?/(?:images/media|video/media|downloads)/([1-9][0-9]{0,18})");
  private static final String PREFIX = "published-";
  public record Item(String reference, String name) {}

  private PublicationJournal() {}

  public static File next(File directory) {
    return new File(directory, PREFIX + Long.toUnsignedString(
        java.util.concurrent.ThreadLocalRandom.current().nextLong()));
  }

  public static boolean isJournal(File f) {
    return f.getName().equals("published") || f.getName().startsWith(PREFIX);
  }

  public static boolean confirm(File journal) {
    File done = new File(journal.getParentFile(), "committed-" + journal.getName());
    return journal.renameTo(done) || journal.delete();
  }

  // A path and size alone do not bind a staged file to this publication after a retry.
  static boolean recorded(File root, File staged, String ref, boolean requireCommit) throws IOException {
    File parent = staged.getCanonicalFile().getParentFile();
    if (parent == null || !root.getCanonicalFile().equals(parent.getParentFile())) return false;
    File[] journals = parent.listFiles(f ->
        (!requireCommit && isJournal(f)) || f.getName().startsWith("committed-" + PREFIX));
    if (journals != null) for (File journal : journals) {
      for (Item item : read(journal)) if (ref.equals(item.reference())) return true;
    }
    return false;
  }

  private static boolean valid(String uri) {
    var match = ITEM.matcher(uri);
    if (!match.matches()) return false;
    try { return Long.parseLong(match.group(1)) > 0; }
    catch (NumberFormatException invalid) { return false; }
  }

  public static byte[] encode(String ref, String name) throws IOException {
    if (!valid(ref) || name == null || name.isEmpty()) throw new IOException("Invalid MediaStore receipt");
    String text = Base64.getUrlEncoder().withoutPadding().encodeToString(name.getBytes(StandardCharsets.UTF_8));
    return ("v2\t" + ref + "\t" + text + "\n").getBytes(StandardCharsets.US_ASCII);
  }

  public static List<Item> read(File journal) throws IOException {
    var data = new String(Files.readAllBytes(journal.toPath()), StandardCharsets.US_ASCII);
    var result = new ArrayList<Item>();
    int start = 0;
    for (int end; (end = data.indexOf('\n', start)) >= 0; start = end + 1) {
      String line = data.substring(start,end);
      if (valid(line)) {
        result.add(new Item(line,""));
      } else if (line.startsWith("v2\t")) {
        int split = line.indexOf('\t',3);
        if (split < 0) continue;
        String uri = line.substring(3,split);
        if (!valid(uri)) continue;
        try {
          String name = new String(Base64.getUrlDecoder().decode(line.substring(split+1)), StandardCharsets.UTF_8);
          if (!name.isEmpty()) result.add(new Item(uri,name));
        } catch (IllegalArgumentException damagedName) {
          // The next complete receipt is independent.
        }
      }
    }
    return result;
  }
}
