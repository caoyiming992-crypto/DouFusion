package com.hhst.dydownloader.util;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class OriginalStoreTest {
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
}
