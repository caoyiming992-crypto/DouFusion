package com.hhst.dydownloader.util;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class OriginalStoreTest {
  @Test public void explicitFileRemovalCancelsOnlyThatReceiptsRecoveryAcrossRestart() throws Exception {
    var dir = folder.newFolder();
    var store = new OriginalStore(dir);
    var first = new OriginalStore.Pending(REF, 8, false, "first");
    var next = new OriginalStore.Pending(REF + 1, 28, true, "next");
    var job = store.checkpoint(java.util.List.of(first, next), 0);
    assertTrue(store.remove(REF));
    var reopened = new OriginalStore(dir);
    assertArrayEquals(new File[]{job}, reopened.pending());
    assertEquals(java.util.List.of(next), OriginalStore.readPending(job));
    assertTrue(reopened.remove(REF + 1));
    assertEquals(0, new OriginalStore(dir).pending().length);
  }

  @Test public void interruptedCopyPlanSurvivesRestartButNotExplicitClear() throws Exception {
    var dir = folder.newFolder();
    var store = new OriginalStore(dir);
    var plan = java.util.List.of(new OriginalStore.Pending(REF, 8, false, ""));
    var path = store.checkpoint(plan, 0);
    var reopened = new OriginalStore(dir);
    assertEquals(path, reopened.pending()[0]);
    assertEquals(plan, OriginalStore.readPending(path));
    assertEquals(0, reopened.files().length);
    reopened.clear();
    assertNull(reopened.checkpoint(plan, 0));
    assertEquals(0, reopened.pending().length);
  }

  @Test public void truncatedCheckpointCannotPublishPartialPlan() throws Exception {
    var store = new OriginalStore(folder.newFolder());
    var path = store.checkpoint(java.util.List.of(new OriginalStore.Pending(REF, 8, false, "")), 0);
    Files.write(path.toPath(), new byte[]{0,0,0,1});
    assertThrows(IOException.class, () -> OriginalStore.readPending(path));
  }
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private static final String REF = "content://media/external/images/media/21";
  private final byte[] bytes = {1, 2, 3, 4, 5, 6, 7, 8};

  @Test public void afterMoveAndRestartUsesOnlyCorrespondingOriginal() throws Exception {
    File dir = folder.newFolder();
    var store = new OriginalStore(dir);
    assertNull(store.find(REF, false, 8));
    store.save(REF, false, 8, new ByteArrayInputStream(bytes), f -> {});
    var reopened = new OriginalStore(dir);
    assertArrayEquals(bytes, Files.readAllBytes(reopened.find(REF, false, 8).toPath()));
    assertNull(reopened.find(REF + "0", false, 8));
    assertNull(reopened.find(REF, true, 8));
    assertNull(reopened.find(REF, false, 9));
    reopened.remove(REF);
    assertNull(reopened.find(REF, false, 8));
  }

  @Test public void rejectionAndInterruptedWritesNeverPublishPartialCopy() throws Exception {
    File dir = folder.newFolder();
    var store = new OriginalStore(dir);
    assertThrows(IOException.class, () -> store.save(REF, false, 100, new ByteArrayInputStream(bytes), f -> {}));
    assertThrows(IOException.class, () -> store.save(REF, false, 8, new ByteArrayInputStream(bytes),
        f -> { throw new IOException("not a motion photo"); }));
    assertEquals(0, dir.list().length);
  }

  @Test public void backgroundPauseAndClearDuringCopyCannotResurrectFiles() throws Exception {
    File dir = folder.newFolder();
    var store = new OriginalStore(dir);
    assertThrows(InterruptedIOException.class, () -> store.save(REF, false, 8, new ByteArrayInputStream(bytes),
        f -> {}, () -> false));
    assertThrows(IOException.class, () -> store.save(REF, false, 8, new ByteArrayInputStream(bytes),
        f -> store.clear(), () -> true));
    assertEquals(0, dir.list().length);
  }

  @Test public void physicalLiveFilesStayIndependentAndClearingLeavesOtherFilesAlone() throws Exception {
    File dir = folder.newFolder();
    File other = new File(dir, "untouched");
    assertTrue(other.createNewFile());
    var store = new OriginalStore(dir);
    for (int i=0;i<3;i++) store.save(REF + i, i==1, 8, new ByteArrayInputStream(bytes), f -> {});
    assertEquals(24,store.bytes());
    store.remove(REF + 1);
    assertEquals(16,store.bytes());
    assertNotNull(store.find(REF+2,false,8));
    store.clear();
    assertEquals(0,store.bytes());
    assertTrue(other.exists());
  }

  @Test public void archiveSurvivesRecordRemovalAndConfinesIdentifiers() throws Exception {
    var dir = folder.newFolder();
    var store = new OriginalStore(dir);
    store.save(REF, false, 8, new ByteArrayInputStream(bytes), f -> {});
    var original = store.find(REF, false, 8);
    var reopened = new OriginalStore(dir);
    assertArrayEquals(new File[]{original}, reopened.files());
    assertEquals(original, reopened.archived(original.getName()));
    assertNull(reopened.archived("../" + original.getName()));
    assertNull(reopened.archived(original.getAbsolutePath()));
    reopened.clear();
    assertNull(reopened.archived(original.getName()));
  }

  @Test public void adoptsOnlyCompleteStagingAndNeverOverwritesOnLateClear() throws Exception {
    var dir = folder.newFolder();
    var store = new OriginalStore(dir);
    File input = folder.newFile();
    Files.write(input.toPath(), bytes);
    long generation = store.generation();
    assertThrows(IOException.class, () -> store.adopt(REF, true, 9, input, generation));
    assertTrue(input.exists());
    store.adopt(REF, true, 8, input, generation);
    assertFalse(input.exists());
    assertArrayEquals(bytes, Files.readAllBytes(store.find(REF, true, 8).toPath()));
    Files.write(input.toPath(), bytes);
    store.clear();
    assertThrows(IOException.class, () -> store.adopt(REF, true, 8, input, generation));
    assertTrue(input.exists());
    assertEquals(0, store.bytes());
  }

  @Test public void replacementKeepsDistinctBytesAndFailureLeavesOriginalAccessible() throws Exception {
    var store = new OriginalStore(folder.newFolder());
    store.save(REF, false, 8, new ByteArrayInputStream(bytes), f -> {});
    byte[] different = bytes.clone();
    different[7]++;
    assertThrows(IOException.class, () -> store.save(REF, false, 8, new ByteArrayInputStream(different),
        f -> { throw new IOException("rejected"); }));
    assertArrayEquals(bytes, Files.readAllBytes(store.find(REF, false, 8).toPath()));
    store.save(REF, false, 8, new ByteArrayInputStream(different), f -> {});
    assertEquals(2,store.files().length);
    assertArrayEquals(different, Files.readAllBytes(store.find(REF, false, 8).toPath()));
    for (File f : store.files()) if (!f.equals(store.find(REF, false, 8)))
      assertArrayEquals(bytes, Files.readAllBytes(f.toPath()));
  }

  @Test public void rebindRequiresWholeFileEqualityAndSurvivesRestart() throws Exception {
    var dir = folder.newFolder();
    var store = new OriginalStore(dir);
    byte[] complete = new byte[98305];
    complete[98304] = 1;
    store.save(REF, false, complete.length, new ByteArrayInputStream(complete), f -> {});
    var old = store.find(REF, false, complete.length);
    String next = REF + "2";
    assertFalse(store.rebind(old, next, false, new ByteArrayInputStream(new byte[complete.length]), 0));
    assertTrue(old.isFile());
    assertNull(store.find(next, false, complete.length));
    assertTrue(store.rebind(old, next, false, new ByteArrayInputStream(complete), 0));
    var reopened = new OriginalStore(dir);
    assertEquals(complete.length, reopened.bytes());
    assertArrayEquals(complete, Files.readAllBytes(reopened.find(next, false, complete.length).toPath()));
  }

  @Test public void explicitDeleteDuringCopyOnlyCancelsThatReference() throws Exception {
    var store = new OriginalStore(folder.newFolder(), ref -> !ref.equals(REF));
    assertThrows(OriginalStore.Rejected.class, () ->
        store.save(REF, false, 8, new ByteArrayInputStream(bytes), f -> store.remove(REF)));
    assertNull(store.find(REF, false, 8));
    store.save(REF+"2", false, 8, new ByteArrayInputStream(bytes), f -> store.remove(REF));
    assertNotNull(store.find(REF+"2", false, 8));
    assertThrows(OriginalStore.Rejected.class, () ->
        store.save(REF+"2", false, 8, new ByteArrayInputStream(bytes), f -> store.clear()));
    assertEquals(0, store.bytes());
  }

  @Test public void failedAdoptionIsRecoverableOnlyForThatCommitAndSurvivesRecordOnlyRemoval() throws Exception {
    File dir = folder.newFolder();
    var store = new OriginalStore(dir);
    File staged = folder.newFile();
    Files.write(staged.toPath(), bytes);
    var item = new OriginalStore.Pending(REF, 8, false, staged.getAbsolutePath());
    var job = store.checkpoint(java.util.List.of(item), store.generation());
    var later = store.checkpoint(java.util.List.of(item), store.generation());
    assertTrue(store.park(job, REF, false, 8, staged, store.generation()));
    var reopened = new OriginalStore(dir);
    assertFalse(staged.exists());
    assertNull(reopened.parked(later, item));
    File parked = reopened.parked(job, item);
    assertArrayEquals(bytes, Files.readAllBytes(parked.toPath()));
    assertEquals(8, reopened.bytes());
    assertNull(reopened.parked(job, new OriginalStore.Pending(REF, 7, false, "")));
    assertNull(reopened.parked(job, new OriginalStore.Pending(REF, 8, true, "")));
    assertTrue(reopened.remove(REF));
    assertNull(reopened.parked(job, item));
    assertEquals(0, reopened.bytes());
  }

  @Test public void cannotParkAfterClearOrWithWrongLength() throws Exception {
    var store = new OriginalStore(folder.newFolder());
    File staged = folder.newFile();
    Files.write(staged.toPath(), bytes);
    long epoch = store.generation();
    var job = store.checkpoint(java.util.List.of(new OriginalStore.Pending(REF, 8, false, "")), epoch);
    assertFalse(store.park(job, REF, false, 9, staged, epoch));
    store.clear();
    assertFalse(store.park(job, REF, false, 8, staged, epoch));
    assertEquals(0, store.bytes());
    assertTrue(staged.isFile());
  }

  @Test public void unrelatedFilePurgeThenRecordOnlyRemovalStillParksTheCommittedOriginal() throws Exception {
    File dir = folder.newFolder();
    var store = new OriginalStore(dir, ref -> false);
    long epoch = store.generation();
    File staged = folder.newFile();
    Files.write(staged.toPath(), bytes);
    var item = new OriginalStore.Pending(REF, bytes.length, false, staged.getAbsolutePath());
    assertTrue(store.remove(REF + "2"));
    var job = store.checkpoint(java.util.List.of(item), epoch);
    assertThrows(OriginalStore.Rejected.class, () -> store.adopt(REF, false, bytes.length, staged, epoch));
    assertTrue(store.park(job, REF, false, bytes.length, staged, epoch));
    var reopened = new OriginalStore(dir);
    assertArrayEquals(bytes, Files.readAllBytes(reopened.parked(job, item).toPath()));
    assertTrue(reopened.remove(REF));
    assertEquals(0, reopened.bytes());
  }

  @Test public void staleEpochRequiresAnUnrevokedExactItemEvenWhenTheJobSurvives() throws Exception {
    var store = new OriginalStore(folder.newFolder(), ref -> false);
    long epoch = store.generation();
    File a = folder.newFile(), b = folder.newFile();
    Files.write(a.toPath(), bytes);
    Files.write(b.toPath(), bytes);
    var first = new OriginalStore.Pending(REF, bytes.length, false, a.getAbsolutePath());
    var other = new OriginalStore.Pending(REF+"2", bytes.length, true, b.getAbsolutePath());
    var job = store.checkpoint(java.util.List.of(first, other), epoch);
    assertTrue(store.remove(REF));
    assertTrue(job.isFile());
    assertFalse(store.park(job, REF, false, bytes.length, a, epoch));
    assertFalse(store.park(job, REF+"2", false, bytes.length, b, epoch));
    assertFalse(store.park(job, REF+"2", true, bytes.length, a, epoch));
    assertTrue(store.park(job, REF+"2", true, bytes.length, b, epoch));
    assertNull(store.parked(job, first));
    store.clear();
    assertEquals(0,store.bytes());
  }

  @Test public void batchPurgeScansTheArchiveOnceAndRetainsUnrelatedParkedMedia() throws Exception {
    var scans = new java.util.concurrent.atomic.AtomicInteger();
    File dir = new File(folder.newFolder().getAbsolutePath()) {
      @Override public File[] listFiles(FilenameFilter filter) {
        scans.incrementAndGet();
        return super.listFiles(filter);
      }
    };
    var store = new OriginalStore(dir);
    var paths = new java.util.ArrayList<String>();
    var entries = new java.util.ArrayList<OriginalStore.Pending>();
    for (int i = 0; i < 16; i++) {
      String ref = REF + (100 + i);
      if (i < 15) paths.add(ref);
      File src = folder.newFile();
      Files.write(src.toPath(), bytes);
      entries.add(new OriginalStore.Pending(ref, bytes.length, i % 3 == 2, src.getAbsolutePath()));
    }
    var job = store.checkpoint(entries, store.generation());
    for (var item : entries)
      assertTrue(store.park(job, item.ref(), item.video(), item.bytes(), new File(item.staged()), 0));
    scans.set(0);
    assertTrue(store.removeAll(paths));
    assertEquals("one scan for a 5-slide live album", 1, scans.get());
    var survivor = entries.get(15);
    assertEquals(java.util.List.of(survivor), OriginalStore.readPending(job));
    assertEquals(bytes.length, store.bytes());
    assertArrayEquals(bytes, Files.readAllBytes(store.parked(job, survivor).toPath()));
  }

  @Test public void failedParkedDeleteKeepsTheReceiptAddressableForRetry() throws Exception {
    var store = new OriginalStore(folder.newFolder());
    File input = folder.newFile();
    Files.write(input.toPath(), bytes);
    var item = new OriginalStore.Pending(REF, bytes.length, false, input.getAbsolutePath());
    var job = store.checkpoint(java.util.List.of(item), 0);
    assertTrue(store.park(job, REF, false, bytes.length, input, 0));
    File held = store.parked(job, item);
    File saved = new File(folder.getRoot(), "saved");
    Files.move(held.toPath(), saved.toPath());
    // Inject failure exactly at unlink. The receipt contains the key to locating this parked file.
    Files.createDirectory(held.toPath());
    var blocker = Files.createFile(held.toPath().resolve("occupied"));
    assertFalse(store.remove(REF));
    assertTrue(job.isFile());
    Files.delete(blocker);
    Files.delete(held.toPath());
    Files.move(saved.toPath(), held.toPath());
    assertTrue(store.remove(REF));
    assertEquals(0, store.bytes());
    assertFalse(job.exists());
  }
  @Test public void unreadableDirectoryCannotAcknowledgePurgedCopies() throws Exception {
    File folderPath = folder.newFolder();
    File unavailable = new File(folderPath.getAbsolutePath()) {
      @Override public File[] listFiles(FilenameFilter filter) { return null; }
    };
    var store = new OriginalStore(unavailable);
    var receipt = store.checkpoint(java.util.List.of(new OriginalStore.Pending(REF, 128, true, "")), 0);
    assertFalse(store.remove(REF));
    assertThrows(IOException.class, store::clear);
    assertTrue(receipt.isFile());
    var reopened = new OriginalStore(folderPath);
    assertTrue(reopened.remove(REF));
    assertFalse(receipt.exists());
  }

  @Test public void neverCreatedDirectoryCanStillBeCleared() throws Exception {
    File directory = new File(folder.newFolder(), "not-yet-retained");
    var store = new OriginalStore(directory);
    assertTrue(store.remove(REF));
    store.clear();
    assertFalse(directory.exists());
  }
}
