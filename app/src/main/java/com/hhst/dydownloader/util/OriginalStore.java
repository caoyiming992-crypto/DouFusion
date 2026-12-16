package com.hhst.dydownloader.util;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** A separate, non-cache copy of the exact bytes. A database reference never becomes a path. */
public final class OriginalStore {
  private static final Pattern OWNED = Pattern.compile("[0-9a-f]{64}[.](mp4|img)");
  private static final long RESERVE = 64L << 20;
  private final File directory;
  private final java.util.function.Predicate<String> stillReferenced;
  private long generation;
  private long clearedAt;

  OriginalStore(File directory) { this(directory, ref -> false); }

  OriginalStore(File directory, java.util.function.Predicate<String> stillReferenced) {
    this.directory = directory;
    this.stillReferenced = stillReferenced;
    File[] abandoned = directory.listFiles((dir, name) -> name.startsWith("saving-") && name.endsWith(".part"));
    if (abandoned != null) for (File part : abandoned) part.delete();
  }

  private File file(String reference, boolean video) {
    try {
      byte[] key = MessageDigest.getInstance("SHA-256").digest(reference.getBytes(StandardCharsets.UTF_8));
      return new File(directory, HexFormat.of().formatHex(key) + (video ? ".mp4" : ".img"));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  public File find(String ref, boolean video, long expected) {
    if (ref == null || ref.isBlank()) return null;
    File original = file(ref, video);
    long size = original.length();
    return size > 0 && (expected <= 0 || size == expected) ? original : null;
  }

  public synchronized long generation() { return generation; }

  public File archived(String id) {
    if (id == null || !OWNED.matcher(id).matches()) return null;
    File file = new File(directory, id);
    return file.isFile() && !Files.isSymbolicLink(file.toPath()) ? file : null;
  }

  private void prepare() throws IOException {
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new Rejected("无法创建应用内原件目录");
  }

  private synchronized void publish(File source, String ref, boolean video, long epoch) throws IOException {
    // A deletion may race the post-commit write. Only consult Room when an explicit deletion intervened.
    if (epoch < clearedAt || (epoch != generation && !stillReferenced.test(ref)))
      throw new Rejected("应用内副本已清理");
    File dest = file(ref, video);
    // A recycled URI or manual repair must never overwrite the last copy.
    File previous = null;
    if (dest.exists()) {
      previous = file(java.util.UUID.randomUUID().toString(), dest.getName().endsWith(".mp4"));
      Files.move(dest.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }
    try {
      Files.move(source.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException failure) {
      if (previous != null) Files.move(previous.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE);
      throw failure;
    }
  }

  /** Only called on verified, app-owned temporary files after the Room commit. */
  public void adopt(String ref, boolean video, long expected, File staged, long epoch) throws IOException {
    if (expected <= 0 || staged.length() != expected || !staged.isFile())
      throw new Rejected("暂存文件不完整");
    prepare();
    if (directory.getUsableSpace() < RESERVE) throw new NoSpace();
    publish(staged, ref, video, epoch);
  }

  /** The same work/slot may now serve a different encode. Compare the entire body before rebinding. */
  boolean rebind(File old, String ref, boolean video, InputStream current, long epoch) throws IOException {
    try (var prior = new java.io.FileInputStream(old)) {
      if (!identical(prior, current)) return false;
    }
    publish(old, ref, video, epoch);
    return true;
  }

  public static boolean identical(InputStream a, InputStream b) throws IOException {
    byte[] left = new byte[32768], right = new byte[left.length];
    for (;;) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
      int n = a.readNBytes(left, 0, left.length);
      if (b.readNBytes(right, 0, right.length) != n || !java.util.Arrays.equals(left, right)) return false;
      if (n < left.length) return true;
    }
  }

  public interface Check { void verify(File file) throws IOException; }

  public static class Rejected extends IOException {
    public Rejected(String reason) { super(reason); }
  }

  public static final class NoSpace extends Rejected {
    NoSpace() { super("应用可用空间不足"); }
  }

  public void save(String ref, boolean video, long expected, InputStream input, Check check)
      throws IOException {
    save(ref, video, expected, input, check, () -> true);
  }

  /** Caller owns the stream. No reader sees an incomplete or rejected file. */
  public void save(String ref, boolean video, long expected, InputStream input, Check check,
      java.util.function.BooleanSupplier active) throws IOException {
    save(ref, video, expected, input, check, active, generation());
  }

  void save(String ref, boolean video, long expected, InputStream input, Check check,
      java.util.function.BooleanSupplier active, long epoch) throws IOException {
    if (input == null || ref == null || ref.isBlank()) throw new Rejected("没有可读的原件");
    prepare();
    if (directory.getUsableSpace() - RESERVE < expected) throw new NoSpace();
    File temp = File.createTempFile("saving-", ".part", directory);
    try {
      long total = 0;
      try (var out = new FileOutputStream(temp)) {
        byte[] block = new byte[64 * 1024];
        for (int n; (n = input.read(block)) != -1;) {
          if (Thread.currentThread().isInterrupted() || !active.getAsBoolean())
            throw new InterruptedIOException("已暂停保留");
          total += n;
          if (expected > 0 && total > expected) throw new Rejected("文件大小与保存记录不符");
          if ((total >> 23) != ((total-n) >> 23) && directory.getUsableSpace() < RESERVE)
            throw new NoSpace();
          out.write(block, 0, n);
        }
      }
      if (total == 0 || expected > 0 && expected != total) throw new Rejected("文件大小与保存记录不符");
      check.verify(temp);
      if (Thread.currentThread().isInterrupted() || !active.getAsBoolean())
        throw new InterruptedIOException("已暂停保留");
      publish(temp, ref, video, epoch);
    } finally {
      temp.delete();
    }
  }

  // Detach an unreadable legacy copy on explicit verification. Keep its bytes in the archive.
  public synchronized void detach(File original, long modified) throws IOException {
    if (original.isFile() && original.lastModified() == modified) {
      File archived = file(java.util.UUID.randomUUID().toString(), original.getName().endsWith(".mp4"));
      Files.move(original.toPath(), archived.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }
  }

  public synchronized void remove(String ref) {
    if (ref == null || ref.isBlank()) return;
    generation++;
    file(ref, false).delete();
    file(ref, true).delete();
  }

  public File[] files() {
    File[] saved = directory.listFiles((dir, name) -> OWNED.matcher(name).matches());
    return saved == null ? new File[0] : saved;
  }

  public long bytes() {
    long size = 0;
    for (File entry : files()) size += entry.length();
    return size;
  }

  public synchronized void clear() throws IOException {
    clearedAt = ++generation;
    for (File entry : files()) Files.deleteIfExists(entry.toPath());
  }
}
