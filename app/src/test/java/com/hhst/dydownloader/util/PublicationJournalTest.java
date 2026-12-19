package com.hhst.dydownloader.util;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.io.File;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PublicationJournalTest {
  @Rule public TemporaryFolder tmp = new TemporaryFolder();
  private static final String ONE = "content://media/external/images/media/171";
  private static final String TWO = "content://media/external_primary/video/media/1955";
  private static final String THREE = "content://media/external/downloads/4963";
  private static final String NAME = "风景_07_01234567891.jpg";

  @Test public void collectionPrefixAndCutIdCannotBecomeDeleteTargets() throws Exception {
    File log = tmp.newFile();
    for (int count=0;count<=ONE.length();count++) {
      Files.write(log.toPath(), (TWO+"\n"+ONE.substring(0,count)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      assertEquals("cut at "+count,List.of(new PublicationJournal.Item(TWO, "")), PublicationJournal.read(log));
    }
  }

  @Test public void mixedLegacyAndTaggedLinesSurviveDamagedInput() throws Exception {
    var log = tmp.newFile();
    Files.write(log.toPath(), (ONE+"\n" + "v2\t"+TWO+"\t!broken\n"+
        "content://media/external/images/media/\n" + THREE+"\n" + "content://media/external/video/media/123?trash=1\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    Files.write(log.toPath(), PublicationJournal.encode(TWO,NAME), java.nio.file.StandardOpenOption.APPEND);
    assertEquals(List.of(new PublicationJournal.Item(ONE,""),new PublicationJournal.Item(THREE,""),
        new PublicationJournal.Item(TWO,NAME)), PublicationJournal.read(log));
  }

  @Test public void onlyCompletePositiveMediaRowIdsAreAccepted() throws Exception {
    for (String invalid : List.of(ONE+"/x",ONE+"?query",ONE+"#frag",ONE+"\n",ONE.replace("171","0"),
        ONE.replace("171","-2"),ONE.replace("171","016"),ONE.replace("171","9223372036854775808"),
        ONE.replace("images/media/171","file"),ONE.replace("media/external","other/external"),"file:///sdcard/file.jpg")) {
      assertThrows(java.io.IOException.class, () -> PublicationJournal.encode(invalid, NAME));
    }
  }

  @Test public void corruptLastLineNeverBecomesACandidateAfterRestart() throws Exception {
    byte[] record = PublicationJournal.encode(TWO,NAME);
    File f = tmp.newFile();
    for (int i=0; i<record.length; i++) {
      Files.write(f.toPath(),java.util.Arrays.copyOf(record,i));
      assertTrue(PublicationJournal.read(f).isEmpty());
    }
  }

  @Test public void sameSizedStagingFileWithoutMatchingReceiptIsRejected() throws Exception {
    var root = tmp.newFolder();
    var dir = new File(root, "task");
    assertTrue(dir.mkdir());
    var file = new File(dir, "still");
    Files.write(file.toPath(),new byte[]{1,2,3});
    var log = PublicationJournal.next(dir);
    Files.write(log.toPath(),PublicationJournal.encode(ONE,NAME));
    assertFalse(PublicationJournal.recorded(root,file,TWO,false));
    assertFalse(PublicationJournal.recorded(tmp.newFolder(),file,ONE,false));
    assertTrue(PublicationJournal.recorded(root,file,ONE,false));
    assertFalse(PublicationJournal.recorded(root,file,ONE,true));
    assertTrue(PublicationJournal.confirm(log));
    assertTrue(PublicationJournal.recorded(root,file,ONE,true));
    assertEquals(0, dir.listFiles(PublicationJournal::isJournal).length);
    assertTrue(PublicationJournal.recorded(root,file,ONE,false));
    assertTrue(dir.listFiles(f -> f.getName().startsWith("committed-"))[0].delete());
    assertFalse(PublicationJournal.recorded(root,file,ONE,false));
  }
}
