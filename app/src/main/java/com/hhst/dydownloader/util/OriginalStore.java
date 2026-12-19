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

  private void checkEpoch(String ref, long epoch) throws Rejected {
    if (epoch < clearedAt || (epoch != generation && !stillReferenced.test(ref)))
      throw new Rejected("应用内副本已清理");
  }

  // A confirmed commit may outlive a failed rebind. Park the exact staged inode
  // in the existing archive before cleanup, scoped to this receipt and URI.
  private File parkedFile(File job, String ref, boolean video) {
    return file("recovery/" + job.getName() + "/" + ref, video);
  }

  File parked(File job, Pending item) {
    var held = parkedFile(job, item.ref(), item.video());
    return held.isFile() && held.length() == item.bytes() && !Files.isSymbolicLink(held.toPath())
        ? held : null;
  }

  synchronized boolean park(File job, String ref, boolean video, long size, File source, long epoch) {
    if (job == null || !job.isFile() || source == null || !source.isFile() || size <= 0
        || size != source.length() || Files.isSymbolicLink(source.toPath())) return false;
    try {
      // A different deletion can advance the epoch while this committed row is
      // removed record-only. remove(ref) revokes its exact entry under this lock.
      if (epoch < clearedAt || (epoch != generation
          && !readPending(job).contains(new Pending(ref, size, video, source.getAbsolutePath())))) return false;
      File held = parkedFile(job, ref, video);
      if (held.equals(source)) return true;
      if (held.exists()) return false;
      Files.move(source.toPath(), held.toPath(), StandardCopyOption.ATOMIC_MOVE);
      return true;
    } catch (IOException | SecurityException failed) {
      return false; // Keep the checkpoint so a later open can recover from the committed URI.
    }
  }

  private synchronized void publish(File source, String ref, boolean video, long epoch) throws IOException {
    checkEpoch(ref, epoch);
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
    // ATOMIC_MOVE adopts existing bytes. The space reserve still applies to new writes.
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

  public boolean remove(String ref) {
    return ref != null && removeAll(java.util.List.of(ref));
  }

  public synchronized boolean removeAll(java.util.List<String> refs) {
    if (refs.isEmpty()) return true;
    var targets = new java.util.HashSet<>(refs);
    if (targets.stream().anyMatch(ref -> ref == null || ref.isBlank())) return false;
    generation++;
    try {
      // A parked file's name depends on its receipt. Remove the file first
      // so interruption cannot strand an unaddressable copy in the archive.
      for (File job : purgeList(PENDING)) {
        var remaining = readPending(job);
        for (String ref : targets) {
          Files.deleteIfExists(parkedFile(job, ref, false).toPath());
          Files.deleteIfExists(parkedFile(job, ref, true).toPath());
        }
        if (remaining.removeIf(item -> targets.contains(item.ref()))) {
          if (remaining.isEmpty()) Files.deleteIfExists(job.toPath());
          else writeCheckpoint(remaining, job);
        }
      }
      for (String ref : targets) {
        Files.deleteIfExists(file(ref, false).toPath());
        Files.deleteIfExists(file(ref, true).toPath());
      }
      return true;
    } catch (IOException denied) {
      return false;
    }
  }

  public void visit(java.util.function.Consumer<File> visitor) throws IOException {
    if (!directory.isDirectory()) return;
    try (var entries = Files.newDirectoryStream(directory.toPath())) {
      for (var file : entries) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (OWNED.matcher(file.getFileName().toString()).matches() && !Files.isSymbolicLink(file))
          visitor.accept(file.toFile());
      }
    }
  }

  public File[] files() {
    File[] saved = directory.listFiles(SAVED);
    return saved == null ? new File[0] : saved;
  }

  public long bytes() {
    long size = 0;
    for (File entry : files()) size += entry.length();
    return size;
  }

  // Write intent before the Room commit. A process restart reconciles only committed URIs.
  public record Pending(String ref, long bytes, boolean video, String staged) {}

  public synchronized File checkpoint(java.util.List<Pending> items, long epoch) throws IOException {
    if (epoch < clearedAt || items.isEmpty()) return null;
    return writeCheckpoint(items, null);
  }

  public synchronized void finish(File job) {
    if (job != null && directory.equals(job.getParentFile()) && job.getName().startsWith("saving-")
        && job.getName().endsWith(".part.pending")) job.delete();
  }

  private File writeCheckpoint(java.util.List<Pending> items, File existing) throws IOException {
    prepare();
    File temp = File.createTempFile("saving-", ".part", directory);
    try {
      try (var stream = new FileOutputStream(temp);
           var out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(stream))) {
        out.writeInt(items.size());
        for (Pending item : items) {
          out.writeUTF(item.ref());
          out.writeLong(item.bytes());
          out.writeBoolean(item.video());
          out.writeUTF(item.staged());
        }
      }
      var file = existing != null ? existing : new File(directory, temp.getName() + ".pending");
      Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
      return file;
    } finally {
      temp.delete();
    }
  }

  synchronized File[] pending() {
    File[] list = directory.listFiles(PENDING);
    return list == null ? new File[0] : list;
  }

  static java.util.List<Pending> readPending(File file) throws IOException {
    try (var in = new java.io.DataInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(file)))) {
      int count = in.readInt();
      if (count <= 0 || count > file.length() / 13) throw new IOException("Invalid copy checkpoint");
      var result = new java.util.ArrayList<Pending>();
      for (int i = 0; i < count; i++) {
        var item = new Pending(in.readUTF(), in.readLong(), in.readBoolean(), in.readUTF());
        if (item.bytes() <= 0 || !item.ref().startsWith("content://media/"))
          throw new IOException("Invalid copy record");
        result.add(item);
      }
      return result;
    }
  }

  private static final java.io.FilenameFilter SAVED = (dir, name) -> OWNED.matcher(name).matches();
  private static final java.io.FilenameFilter PENDING =
      (dir, name) -> name.startsWith("saving-") && name.endsWith(".part.pending");

  private File[] purgeList(java.io.FilenameFilter filter) throws IOException {
    File[] contents = directory.listFiles(filter);
    if (contents != null) return contents;
    if (Files.notExists(directory.toPath())) return new File[0];
    throw new IOException("无法读取应用内原件目录，请稍后重试");
  }

  public synchronized void clear() throws IOException {
    File[] jobs = purgeList(PENDING);
    File[] saved = purgeList(SAVED);
    for (File file : jobs) Files.deleteIfExists(file.toPath());
    clearedAt = ++generation;
    for (File entry : saved) Files.deleteIfExists(entry.toPath());
  }
}
