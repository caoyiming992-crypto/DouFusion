package com.hhst.dydownloader.db;

import android.os.SystemClock;
import android.util.Log;
import androidx.room.Room;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LibraryDaoTest {
  @Test public void folderAndTagOrderRoundTripsWithoutLosingMemberships() {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class).build();
    try {
      var dao = db.libraryDao();
      long work = seed(db, "local", "示例", "one", "image", 300, 181000);
      long first = dao.createCollection("山", false);
      long one = dao.createCollection("春", true);
      long last = dao.createCollection("海", false);
      long two = dao.createCollection("夏", true);
      dao.addMemberships(one, List.of(work), 401);
      dao.addMemberships(first, List.of(work), 402);
      List<Long> next = List.of(1L, last, first, two, one);
      dao.reorder(next);
      var saved = new java.util.ArrayList<Long>();
      for (var row : dao.collections()) saved.add(row.id);
      assertEquals(next, saved);
      assertEquals(java.util.Set.of(one, first), java.util.Set.copyOf(dao.memberships(work)));
      assertEquals(1L, dao.collections().get(0).id);
      dao.deleteCollection(two);
      assertEquals(1L, dao.collections().get(2).works);
      assertEquals(1L, dao.collections().get(3).works);
      assertNotNull(db.resourceDao().getById(work));
    } finally { db.close(); }
  }

  @Test public void sortingCoversTheEntireLibraryWithStablePagesAndUnknownDatesLast() {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class).build();
    try {
      var dao = db.libraryDao();
      long early = seed(db, "old", "云", "one", "image", 100, 900);
      long later = seed(db, "new", "云", "two", "image", 200, 100);
      long absent = seed(db, "unknown", "叶", "three", "image", 300, 0);
      var first = db.resourceDao().getById(early);
      var second = db.resourceDao().getById(later);
      first.publishedAt = 20;
      second.publishedAt = 10;
      db.resourceDao().update(first);
      db.resourceDao().update(second);
      assertEquals(early, dao.works("", "", 0, 0, "", "oldest", 1, 0).get(0).id);
      assertEquals(later, dao.works("", "", 0, 0, "", "smallest", 1, 0).get(0).id);
      assertEquals(absent, dao.works("", "", 0, 0, "", "smallest", 1, 2).get(0).id);
      assertEquals(later, dao.works("", "", 0, 0, "", "publishedOldest", 1, 0).get(0).id);
      assertEquals(early, dao.works("", "", 0, 0, "", "publishedOldest", 1, 1).get(0).id);
      assertEquals(absent, dao.works("", "", 0, 0, "", "publishedOldest", 1, 2).get(0).id);
      assertEquals(early, dao.works("", "", 0, 0, "", "published", 1, 0).get(0).id);
      assertEquals("DOUYIN:one", dao.creators("", "earliest", "", 1, 0).get(0).accountKey);
      // All first-page rows have an identical size. No row can repeat across the page boundary.
      for (int i=0; i<55; i++) seed(db, "tie"+i, "同名", "one", "image", 350+i, 500);
      var ids = new java.util.HashSet<Long>();
      for (int offset : List.of(0, 40))
        for (var row : dao.works("", "", 0, 0, "同名", "size", 40, offset))
          assertTrue(ids.add(row.id));
      assertEquals(55, ids.size());
    } finally { db.close(); }
  }

  @Test public void searchesPublicAccountWithoutChangingArchiveIdentity() {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class).build();
    try {
      seed(db,"first","作者","private-123","image",10,30);
      seed(db,"latest","作者","private-123","image",20,60);
      assertEquals(1, db.libraryDao().updatePublicAccount("first", "private-123", "name.888"));
      assertEquals(0, db.libraryDao().updatePublicAccount("latest", "another", "wrong"));
      var rows = db.libraryDao().creators("name.888", "works", "", 40, 0);
      assertEquals(1, rows.size());
      assertEquals("DOUYIN:private-123", rows.get(0).accountKey);
      assertEquals(2, rows.get(0).works);
      assertTrue(db.libraryDao().creators("private-123", 40, 0).isEmpty());
    } finally {
      db.close();
    }
  }

  @Test public void splitMotionUsesTheMatchingPhotoSlotAndOneRevisionSnapshot() {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class).build();
    try {
      var dao = db.libraryDao();
      long id = seed(db,"a","author","123","mixed",42,70);
      var row = db.resourceDao().getById(id);
      row.childrenNum = 2;
      row.createTime = 45;
      row.isLeaf = false;
      db.resourceDao().update(row);
      for (String marker : List.of("#photo:1", "#photo:2", "#motion-original:1", "#motion-original:3")) {
        var child = new ResourceEntity(Platform.DOUYIN, id, 0, "", CardType.PHOTO, 1, 1, true);
        child.sourceKey = "a" + marker;
        db.resourceDao().insert(child);
      }
      assertEquals(1, dao.works("still","",0,0,"","saved",40,0).size());
      assertEquals(1, dao.works("mixed","",0,0,"","saved",40,0).size());
      var second = new ResourceEntity(Platform.DOUYIN, id, 0, "", CardType.VIDEO, 1, 1, true);
      second.sourceKey = "a#motion-original:2";
      db.resourceDao().insert(second);
      var work = dao.works("liveAlbum","",0,0,"","saved",40,0).get(0);
      assertEquals(42, work.savedAt);
      assertEquals(45, work.createTime);
      assertFalse(work.isLeaf);
      assertEquals(2, work.mediaCount);
      assertTrue(dao.works("still","",0,0,"","saved",40,0).isEmpty());
      assertEquals(70, dao.totals().bytes);
      assertEquals(1, dao.totals().lives);
    } finally {
      db.close();
    }
  }

  @Test public void oneMixedWorkCountsOnceAndSupportsMultipleCollectionsWithoutCopies() {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var database = Room.inMemoryDatabaseBuilder(context,AppDatabase.class).build();
    try {
      var dao = database.libraryDao();
      long mixed = seed(database,"x1","shared-nickname","account-1","mixed",20,123);
      long video = seed(database,"x2","shared-nickname","account-2","video",21,456);
      var albumRoot = database.resourceDao().getById(mixed);
      albumRoot.isLeaf = false;
      albumRoot.downloadPath = database.resourceDao().getById(video).downloadPath;
      database.resourceDao().update(albumRoot);
      var headers = dao.works("","",0,0,"","saved",40,0);
      assertEquals(2, headers.size());
      assertEquals(List.of(video), headers.stream().filter(h -> h.isLeaf).map(h -> h.id).toList());
      assertTrue(headers.stream().anyMatch(h -> h.id == mixed && h.createTime == 20));
      seed(database,"x3:comment:5","shared-nickname","account-1","image",22,12);
      seed(database,"x4","",null,"image",23,2);
      assertEquals(4,dao.totals().works);
      assertEquals(2,dao.totals().creators);
      assertEquals(593,dao.totals().bytes);
      assertEquals(2,dao.totals().photoWorks);
      assertEquals(14,dao.totals().photoBytes);
      assertEquals(2,dao.works("photosOnly","",0,0,"","saved",40,0).size());
      assertTrue(dao.works("singleLive","",0,0,"","saved",40,0).isEmpty());
      assertTrue(dao.works("staticAlbum","",0,0,"","saved",40,0).isEmpty());
      assertEquals(1,dao.totals().albums);
      assertEquals(1,dao.totals().lives);
      assertEquals(1,dao.totals().comments);
      assertEquals(mixed,dao.works("live","",0,0,"","saved",40,0).get(0).id);
      assertEquals(mixed,dao.works("album","",0,0,"","saved",40,0).get(0).id);
      assertEquals(2,dao.creators("shared",40,0).size());
      long folder=dao.createCollection("素材",false);
      long tag=dao.createCollection("审阅",true);
      dao.addMemberships(folder,List.of(mixed,video),42);
      dao.addMemberships(tag,List.of(mixed,mixed,-1L),42);
      assertEquals(2,dao.memberships(mixed).size());
      assertEquals(1,dao.works("","DOUYIN:account-1",0,folder,"","size",40,0).size());
      assertEquals(video,dao.works("","",0,folder,"","size",40,0).get(0).id);
      dao.deleteCollection(folder);
      assertEquals(List.of(tag),dao.memberships(mixed));
      assertEquals(4,dao.totals().works);
      database.resourceDao().deleteById(mixed);
      assertTrue(dao.memberships(mixed).isEmpty());
      var state = new LibraryCreatorState();
      state.accountKey="DOUYIN:account-2";
      state.pinned=true;
      dao.updateCreator(state);
      assertEquals(state.accountKey,dao.creators("",40,0).get(0).accountKey);
    } finally {
      database.close();
    }
  }

  @Test public void taskTotalsMatchInventoryAcrossStatusChangesWithLargeLibrary() {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var database = Room.inMemoryDatabaseBuilder(context, AppDatabase.class).build();
    try {
      var dao = database.libraryDao();
      assertEquals(0, dao.taskTotals().active);
      assertEquals(0, dao.taskTotals().failed);
      var statuses = List.of("QUEUED", "DOWNLOADING", "FAILED", "COMPLETED");
      database.runInTransaction(() -> {
        for (int i = 0; i < 2512; i++) {
          seed(database, "work-" + i, "creator", "creator-" + i % 27,
              i % 2 == 0 ? "image" : "video", i + 1L, 123);
        }
        for (int i = 0; i < 60; i++) {
          var task = new DownloadTaskEntity();
          task.taskKey = "DOUYIN:" + i;
          task.status = statuses.get(i % statuses.size());
          database.downloadTaskDao().upsert(task);
        }
      });

      long[] fullTimes = new long[41];
      long[] taskTimes = new long[41];
      var movingTask = new DownloadTaskEntity();
      movingTask.taskKey = "DOUYIN:0";
      dao.totals();
      dao.taskTotals();
      for (int i = 0; i < fullTimes.length; i++) {
        movingTask.status = statuses.get(i % statuses.size());
        database.downloadTaskDao().upsert(movingTask);
        LibraryDao.Totals full;
        LibraryDao.TaskTotals tasks;
        if (i % 2 == 0) {
          long start = SystemClock.elapsedRealtimeNanos();
          full = dao.totals();
          fullTimes[i] = SystemClock.elapsedRealtimeNanos() - start;
          start = SystemClock.elapsedRealtimeNanos();
          tasks = dao.taskTotals();
          taskTimes[i] = SystemClock.elapsedRealtimeNanos() - start;
        } else {
          long start = SystemClock.elapsedRealtimeNanos();
          tasks = dao.taskTotals();
          taskTimes[i] = SystemClock.elapsedRealtimeNanos() - start;
          start = SystemClock.elapsedRealtimeNanos();
          full = dao.totals();
          fullTimes[i] = SystemClock.elapsedRealtimeNanos() - start;
        }

        assertEquals(2512, full.works);
        assertEquals(29 + (i % 4 < 2 ? 1 : 0), tasks.active);
        assertEquals(15 + (i % 4 == 2 ? 1 : 0), tasks.failed);
        assertEquals(full.active, tasks.active);
        assertEquals(full.failed, tasks.failed);
      }
      Arrays.sort(fullTimes);
      Arrays.sort(taskTimes);
      Log.i("DFP011", "Room 2512 works, 60 tasks, 41 alternating comparisons, median ns "
          + fullTimes[20] + " -> " + taskTimes[20]);
      Log.i("DFP011", "Room full ns " + Arrays.toString(fullTimes));
      Log.i("DFP011", "Room task-only ns " + Arrays.toString(taskTimes));
    } finally {
      database.close();
    }
  }

  private static long seed(AppDatabase db,String source,String name,String author,String kind,long saved,long size) {
    var entity = new ResourceEntity(Platform.DOUYIN,0,0,source,CardType.VIDEO,saved,1,true);
    entity.sourceKey=source;
    entity.authorNickname=name;
    entity.authorSecUserId=author;
    entity.mediaKind=kind;
    entity.firstDownloadedAt=saved;
    entity.sizeBytes=size;
    entity.downloadPath="content://media/external/images/media/"+saved;
    return db.resourceDao().insert(entity);
  }
}

