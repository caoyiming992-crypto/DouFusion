package com.hhst.dydownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hhst.dydownloader.db.ResourceDao;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.manager.DownloadQueue;
import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class ResourceActionsTest {
  @SuppressWarnings("unchecked")
  private static List<DownloadTask> tasks() throws Exception {
    var field = DownloadQueue.class.getDeclaredField("TASKS");
    field.setAccessible(true);
    return (List<DownloadTask>) field.get(null);
  }

  @Test public void deletingWorkCancelsPendingRedownloadAndChildrenOnSamePlatformOnly()
      throws Exception {
    var dao = new InMemoryResourceDao();
    var root = entity(21, 0, "work", false, "", CardType.ALBUM);
    var child = entity(22, 21, "work#photo:1", true, "", CardType.PHOTO);
    var other = entity(23, 0, "work", false, "", CardType.ALBUM);
    other.platform = Platform.TIKTOK;
    dao.put(root);
    dao.put(child);
    dao.put(other);
    var pending = new DownloadTask(root.toResourceItem());
    var leaf = new DownloadTask(child.toResourceItem());
    var unrelated = new DownloadTask(other.toResourceItem());
    var queue = tasks();
    var added = List.of(pending, leaf, unrelated);
    try {
      queue.addAll(added);
      assertTrue(ResourceActions.deleteResourceEntity(dao, root, false));
      assertFalse(DownloadQueue.contains(pending));
      assertFalse(DownloadQueue.contains(leaf));
      assertTrue(DownloadQueue.contains(unrelated));
      assertEquals(other, dao.getById(23));
    } finally { queue.removeAll(added); }
  }

  @Test public void deletingLeafCancelsExactSlotOrLegacyIdOnly() throws Exception {
    var dao = new InMemoryResourceDao();
    var root = entity(21, 0, "work", false, "", CardType.ALBUM);
    var first = entity(22, 21, "work#photo:1", true, "", CardType.PHOTO);
    var second = entity(23, 21, "work#photo:2", true, "", CardType.PHOTO);
    var legacy = entity(24, 21, "", true, "", CardType.PHOTO);
    for (var row : List.of(root, first, second, legacy)) dao.put(row);
    var queue = tasks();
    var added = List.of(root, first, second, legacy).stream()
        .map(row -> new DownloadTask(row.toResourceItem())).toList();
    try {
      queue.addAll(added);
      // Do not race a whole-work save, even when the slide predates per-slide keys.
      assertFalse(ResourceActions.deleteResourceEntity(dao, first, false));
      assertFalse(ResourceActions.deleteResourceEntity(dao, legacy, false));
      for (var task : added) assertTrue(DownloadQueue.contains(task));
      assertEquals(first, dao.getById(first.id));
      assertEquals(legacy, dao.getById(legacy.id));
      added.get(0).setStatus(DownloadTask.Status.COMPLETED);
      assertTrue(ResourceActions.deleteResourceEntity(dao, first, false));
      assertTrue(ResourceActions.deleteResourceEntity(dao, legacy, false));
      assertFalse(DownloadQueue.contains(added.get(1)));
      assertFalse(DownloadQueue.contains(added.get(3)));
      assertTrue(DownloadQueue.contains(added.get(0)));
      assertTrue(DownloadQueue.contains(added.get(2)));
    } finally { queue.removeAll(added); }
  }

  @Test @SuppressWarnings("unchecked")
  public void admittingAReplacementBlocksDeletionUntilAdmissionEnds() throws Exception {
    var field = DownloadQueue.class.getDeclaredField("admitting");
    field.setAccessible(true);
    var admitting = (java.util.Set<String>) field.get(null);
    var file = Files.createTempFile("dfp-admitting", ".jpg");
    var dao = new InMemoryResourceDao();
    var saved = entity(41, 0, "gallery", false, file.toString(), CardType.ALBUM);
    dao.put(saved);
    try {
      admitting.add("DOUYIN:gallery#live:2");
      assertFalse(ResourceActions.deleteResourceEntity(dao, saved, true));
      assertTrue(Files.exists(file));
      assertEquals(saved, dao.getById(41));
      admitting.remove("DOUYIN:gallery#live:2");
      admitting.add("TIKTOK:gallery");
      assertTrue(ResourceActions.deleteResourceEntity(dao, saved, true));
      assertFalse(Files.exists(file));
    } finally {
      admitting.remove("DOUYIN:gallery#live:2");
      admitting.remove("TIKTOK:gallery");
      Files.deleteIfExists(file);
    }
  }

  @Test public void consolidatingHistoryNeverMergesDifferentMotionSlotsWithTheSameTitle() {
    var dao = new InMemoryResourceDao();
    var first = entity(31, 21, "123#motion-original:1", true, "one.mp4", CardType.VIDEO);
    var second = entity(32, 22, "123#motion-original:2", true, "two.mp4", CardType.VIDEO);
    first.text = second.text = "实况原始动态片段";
    dao.put(entity(21, 0, "123", false, "", CardType.ALBUM));
    dao.put(entity(22, 0, "123#live:2", false, "", CardType.ALBUM));
    dao.put(first);
    dao.put(second);
    ResourceActions.consolidateTopLevelResources(dao);
    assertEquals(2, dao.getByParentId(21).size());
    assertEquals("one.mp4", dao.getById(31).downloadPath);
    assertEquals("two.mp4", dao.getById(32).downloadPath);
  }

  @Test public void mismatchedPlatformCardCannotDeleteCurrentRecordById() {
    var dao = new InMemoryResourceDao();
    var saved = entity(21, 0, "work", false, "", CardType.ALBUM);
    dao.put(saved);
    var card = entity(21, 0, "work", false, "", CardType.ALBUM);
    card.platform = Platform.TIKTOK;
    assertFalse(ResourceActions.deleteResourceItem(dao, card.toResourceItem(), false));
    assertEquals(saved, dao.getById(21));
  }

  @Test public void differentPlatformsCannotMergeThenDeleteEachOthersChildren() {
    var dao = new InMemoryResourceDao();
    var a = entity(21, 0, "123", false, "", CardType.ALBUM);
    var b = entity(22, 0, "123", false, "", CardType.ALBUM);
    var child = entity(23, 22, "123#photo:1", true, "", CardType.PHOTO);
    b.platform = child.platform = Platform.TIKTOK;
    dao.put(a);
    dao.put(b);
    dao.put(child);
    ResourceActions.consolidateTopLevelResources(dao);
    assertEquals(2, dao.getByParentId(0).size());
    assertEquals("123", b.sourceKey);
    assertTrue(ResourceActions.deleteResourceEntity(dao, a, false));
    assertEquals(child, dao.getById(23));
    assertEquals(22, child.parentId);
  }

  @Test public void invalidLaterMemberDoesNotPartiallyEraseAnAlbum() throws Exception {
    var dir = Files.createTempDirectory("dfp-preflight");
    var first = Files.createFile(dir.resolve("first.jpg"));
    try {
      var dao = new InMemoryResourceDao();
      var album = entity(11, 0, "gallery", false, first.toString(), CardType.ALBUM);
      dao.put(album);
      dao.put(entity(12, 11, "gallery#photo:1", true, first.toString(), CardType.PHOTO));
      dao.put(entity(13, 11, "gallery#photo:2", true, dir.toString(), CardType.PHOTO));
      assertFalse(ResourceActions.deleteResourceEntity(dao, album, true));
      assertTrue(Files.exists(first));
      assertEquals(2, dao.getByParentId(11).size());
      assertEquals(album, dao.getById(11));
    } finally {
      Files.deleteIfExists(first);
      Files.deleteIfExists(dir);
    }
  }

  @Test public void deletionSnapshotCannotRemoveReplacementUsingTheSameDatabaseId() throws Exception {
    var old = Files.createTempFile("dfp-old", ".jpg");
    var replacement = Files.createTempFile("dfp-current", ".jpg");
    try {
      var dao = new InMemoryResourceDao();
      var previous = entity(21, 0, "work", false, old.toString(), CardType.ALBUM);
      var current = entity(21, 0, "work", false, replacement.toString(), CardType.ALBUM);
      dao.put(current);
      assertFalse(ResourceActions.deleteResourceEntity(dao, previous, true));
      assertTrue(Files.exists(old));
      assertTrue(Files.exists(replacement));
      assertEquals(current, dao.getById(21));
    } finally {
      Files.deleteIfExists(old);
      Files.deleteIfExists(replacement);
    }
  }

  @Test public void deletionPreflightsTheEntireSelectedBatchIncludingOldCallersAndReplacements() {
    var dao = new InMemoryResourceDao();
    var ids = new java.util.ArrayList<Long>();
    var versions = new java.util.ArrayList<String>();
    for (long id = 401; id > 0; id--) {
      var row = entity(id, 0, "work" + id, true, "movie" + id, CardType.VIDEO);
      dao.put(row);
      ids.add(id);
      versions.add(ResourceActions.deletionRevision(row.createTime, row.downloadPath));
    }
    var current = ResourceActions.deletionTargets(dao, ids, versions);
    assertEquals(ids, current.stream().map(row -> row.id).toList());
    assertTrue(ResourceActions.deletionTargets(dao, ids, null).isEmpty());
    assertTrue(ResourceActions.deletionTargets(dao, ids, versions.subList(0, 400)).isEmpty());
    var last = dao.getById(1);
    last.createTime++;
    assertTrue(ResourceActions.deletionTargets(dao, ids, versions).isEmpty());
    last.createTime--;
    last.downloadPath = "different.mp4";
    assertTrue(ResourceActions.deletionTargets(dao, ids, versions).isEmpty());
    assertEquals(401, dao.getByParentId(0).size());
  }

  @Test public void delayedDeleteCannotRemoveAnUpdatedAlbumWithAnUnchangedMainFile() throws Exception {
    var movie = Files.createTempFile("dfp-shared", ".mp4");
    var cover = Files.createTempFile("dfp-new-cover", ".jpg");
    try {
      var dao = new InMemoryResourceDao();
      var previous = entity(21, 0, "work", false, movie.toString(), CardType.ALBUM);
      var current = entity(21, 0, "work", false, movie.toString(), CardType.ALBUM);
      current.createTime = previous.createTime + 1;
      dao.put(current);
      dao.put(entity(22, 21, "work#cover", true, cover.toString(), CardType.PHOTO));
      assertFalse(ResourceActions.deleteResourceEntity(dao, previous, true));
      assertFalse(ResourceActions.deleteResourceItem(dao, previous.toResourceItem(), false));
      assertTrue(Files.exists(movie));
      assertTrue(Files.exists(cover));
      assertEquals(current, dao.getById(21));
    } finally {
      Files.deleteIfExists(movie);
      Files.deleteIfExists(cover);
    }
  }

  @Test public void delayedQueueOnlyCardCannotDeleteNewlyCommittedWork() {
    var dao = new InMemoryResourceDao();
    var old = entity(0, 0, "work", true, "", CardType.VIDEO);
    var saved = entity(1, 0, "work", true, "current.mp4", CardType.VIDEO);
    dao.put(saved);
    assertFalse(ResourceActions.deleteResourceItem(dao, old.toResourceItem(), false));
    assertEquals(saved, dao.getById(1));
    assertTrue(ResourceActions.deleteResourceItem(dao, saved.toResourceItem(), false));
  }

  @Test public void inaccessibleMediaStoreMemberDoesNotEraseEarlierLocalFile() throws Exception {
    var file = Files.createTempFile("dfp-local", ".jpg");
    try {
      var dao = new InMemoryResourceDao();
      var album = entity(11, 0, "work", false, file.toString(), CardType.ALBUM);
      dao.put(album);
      dao.put(entity(12, 11, "work#photo:2", true, "content://media/external/images/media/65",
          CardType.PHOTO));
      // No ContentResolver in this JVM. Its absence must never be interpreted as a missing item.
      assertFalse(ResourceActions.deleteResourceEntity(dao, album, true));
      assertTrue(Files.exists(file));
      assertEquals(album, dao.getById(11));
      assertTrue(ResourceActions.deleteResourceEntity(dao, album, false));
      assertTrue(Files.exists(file));
    } finally { Files.deleteIfExists(file); }
  }

  @Test public void missingPublicFileDoesNotBlockExplicitDeletionOfRemainingFiles() throws Exception {
    var file = Files.createTempFile("dfp-existing", ".jpg");
    try {
      var dao = new InMemoryResourceDao();
      var moved = file.resolveSibling(file.getFileName() + ".moved");
      var album = entity(11, 0, "album", false, moved.toString(), CardType.ALBUM);
      dao.put(album);
      dao.put(entity(12, 11, "album#photo:2", true, file.toString(), CardType.PHOTO));
      assertTrue(ResourceActions.deleteResourceEntity(dao, album, true));
      assertFalse(Files.exists(file));
      assertTrue(dao.getByParentId(11).isEmpty());
      assertEquals(null, dao.getById(11));
    } finally { Files.deleteIfExists(file); }
  }

  @Test public void staleCardCannotDeleteAnUnownedFile() throws Exception {
    var file = Files.createTempFile("dfp-orphan", ".jpg");
    try {
      var card = new ResourceItem(Platform.DOUYIN, 8L, 1L, CardType.PHOTO.getIconResId(),
          "Photo", "", CardType.PHOTO, 1L, 0, true, "", null, "old#photo:1",
          List.of(), true, file.toString(), "", "");
      var dao = new InMemoryResourceDao();
      boolean removed = ResourceActions.deleteResourceItem(dao, card, true);
      assertTrue(Files.exists(file));
      assertFalse(removed);
    } finally { Files.deleteIfExists(file); }
  }

  @Test public void refusedDeletionKeepsRecordAndRecordOnlyNeverTouchesFile() throws Exception {
    var dir = Files.createTempDirectory("dfp-delete");
    var file = Files.createFile(dir.resolve("keep"));
    try {
      var dao = new InMemoryResourceDao();
      var root = entity(11,0,"retained",false,dir.toString(),CardType.ALBUM);
      dao.put(root);
      assertFalse(ResourceActions.deleteResourceEntity(dao, root, true));
      assertTrue(dao.getById(11) != null);
      assertTrue(ResourceActions.deleteResourceEntity(dao, root, false));
      assertTrue(Files.exists(file));
    } finally {
      Files.delete(file);
      Files.delete(dir);
    }
  }

  @Test public void sharedMediaIsNotDeletedWithOneRecord() throws Exception {
    var file = Files.createTempFile("dfp-share", ".jpg");
    try {
      var dao = new InMemoryResourceDao();
      var root = entity(11,0,"one",false,file.toString(),CardType.ALBUM);
      dao.put(root);
      dao.put(entity(12,0,"two",false,file.toString(),CardType.ALBUM));
      assertTrue(ResourceActions.deleteResourceEntity(dao,root,true));
      assertTrue(Files.exists(file));
    } finally { Files.deleteIfExists(file); }
  }

  @Test
  public void hasCompleteLocalMedia_requiresEveryLeafForNonLeafItems() throws Exception {
    Path existingChildFile = Files.createTempFile("dy-resource-actions", ".jpg");
    existingChildFile.toFile().deleteOnExit();
    Path missingChildFile =
        existingChildFile.resolveSibling("missing-" + existingChildFile.getFileName());

    ResourceItem firstChild =
        new ResourceItem(
            null, 11L, 1L, CardType.PHOTO.getIconResId(), "Photo 01", "", CardType.PHOTO, 1L, 0,
            true, "", null, "aweme123#photo:1", List.of(), true, "", "");
    ResourceItem secondChild =
        new ResourceItem(
            null, 12L, 1L, CardType.VIDEO.getIconResId(), "Live 01", "", CardType.VIDEO, 1L, 0,
            true, "", null, "aweme123#live:1", List.of(), false, "", "");
    ResourceItem rootItem =
        new ResourceItem(
            null, 1L, 0L, CardType.ALBUM.getIconResId(), "Work", "", CardType.ALBUM, 1L, 2, false,
            "", List.of(firstChild, secondChild), "aweme123", List.of(), true,
            existingChildFile.toString(), "");

    InMemoryResourceDao dao = new InMemoryResourceDao();
    dao.put(entity(11L, 1L, "aweme123#photo:1", true, existingChildFile.toString(), CardType.PHOTO));
    dao.put(entity(12L, 1L, "aweme123#live:1", true, missingChildFile.toString(), CardType.VIDEO));

    assertTrue(ResourceActions.hasCompleteLocalMedia(dao, firstChild));
    assertFalse(ResourceActions.hasCompleteLocalMedia(dao, rootItem));
  }

  @Test
  public void deleteResourceItem_missingLeafEntityDoesNotFallbackToRootDeletion() {
    ResourceEntity root = entity(1L, 0L, "aweme123", false, "", CardType.ALBUM);
    root.childrenNum = 1;

    ResourceItem missingLeaf =
        new ResourceItem(
            null, null, 1L, CardType.PHOTO.getIconResId(), "Photo 01", "", CardType.PHOTO, 1L, 0,
            true, "", null, "aweme123#photo:1", List.of(), true, "", "");

    InMemoryResourceDao dao = new InMemoryResourceDao();
    dao.put(root);

    assertTrue(ResourceActions.deleteResourceItem(dao, missingLeaf, false));
    assertTrue(dao.getById(root.id) != null);
    assertTrue(dao.getBySourceKey(root.platform, root.sourceKey) != null);
  }

  @Test
  public void resolveLocalMedia_singleVideoWorkPrefersVideoChildOnly() throws Exception {
    Path videoFile = Files.createTempFile("dy-video", ".mp4");
    videoFile.toFile().deleteOnExit();
    Path coverFile = Files.createTempFile("dy-cover", ".jpg");
    coverFile.toFile().deleteOnExit();

    ResourceEntity root = entity(1L, 0L, "aweme123", false, videoFile.toString(), CardType.ALBUM);
    ResourceEntity videoChild =
        entity(11L, 1L, "aweme123#video", true, videoFile.toString(), CardType.VIDEO);
    ResourceEntity coverChild =
        entity(12L, 1L, "aweme123#cover", true, coverFile.toString(), CardType.PHOTO);

    ResourceItem rootItem =
        new ResourceItem(
            null, 1L, 0L, CardType.ALBUM.getIconResId(), "Work", "", CardType.ALBUM, 1L, 2, false,
            "", null, "aweme123", List.of(), false, videoFile.toString(), "");

    InMemoryResourceDao dao = new InMemoryResourceDao();
    dao.put(root);
    dao.put(videoChild);
    dao.put(coverChild);

    ResourceActions.LocalMedia media = ResourceActions.resolveLocalMedia(dao, rootItem);

    assertTrue(media.canOpenWith());
    assertEquals(List.of(videoFile.toString()), media.references());
  }

  @Test
  public void resolveLocalMedia_usesItemPlatformWhenSourceKeyHasNoDatabaseId() throws Exception {
    Path videoFile = Files.createTempFile("dy-tiktok-video", ".mp4");
    videoFile.toFile().deleteOnExit();

    ResourceEntity videoEntity =
        entity(21L, 0L, "aweme-tiktok#video", true, videoFile.toString(), CardType.VIDEO);
    videoEntity.platform = Platform.TIKTOK;

    ResourceItem item =
        new ResourceItem(
            Platform.TIKTOK, null, 0L, CardType.VIDEO.getIconResId(), "TikTok Video", "",
            CardType.VIDEO, 1L, 0, true, "", null, "aweme-tiktok#video", List.of(), false, "", "");

    InMemoryResourceDao dao = new InMemoryResourceDao();
    dao.put(videoEntity);

    ResourceActions.LocalMedia media = ResourceActions.resolveLocalMedia(dao, item);

    assertTrue(ResourceActions.hasCompleteLocalMedia(dao, item));
    assertEquals(java.util.Set.of(item.key()), ResourceActions.findDownloadedKeys(dao, List.of(item)));
    assertEquals(List.of(videoFile.toString()), media.references());
  }

  @Test
  public void consolidationPreservesMixedCoverAndLogicalSize() {
    var root=entity(1,0,"9300000000123",false,"still.jpg",CardType.ALBUM);
    root.mediaKind="mixed";
    root.childrenNum=2;
    var dao=new InMemoryResourceDao();
    dao.put(root);
    dao.put(entity(2,1,"9300000000123#photo:1",true,"still.jpg",CardType.PHOTO));
    dao.put(entity(3,1,"9300000000123#motion-original:2",true,"sample.mp4",CardType.VIDEO));
    dao.put(entity(4,1,"9300000000123#photo:2",true,"still2.jpg",CardType.PHOTO));
    ResourceActions.consolidateTopLevelResources(dao);
    assertEquals("still.jpg",dao.getByParentId(0).get(0).downloadPath);
    assertEquals(2,dao.getByParentId(0).get(0).childrenNum);
    assertEquals(3,dao.getByParentId(1).size());
  }

  @Test
  public void consolidateTopLevelResources_mergesCoverAndVideoRootsIntoSingleWork() {
    ResourceEntity coverRoot = entity(1L, 0L, "aweme123#cover", false, "cover.jpg", CardType.ALBUM);
    coverRoot.text = "Work";
    coverRoot.thumbnailUrl = "thumb-a";
    coverRoot.childrenNum = 1;

    ResourceEntity videoRoot = entity(2L, 0L, "aweme123#video", false, "video.mp4", CardType.ALBUM);
    videoRoot.text = "Work";
    videoRoot.thumbnailUrl = "thumb-b";
    videoRoot.childrenNum = 1;
    videoRoot.createTime = 2L;

    ResourceEntity coverChild =
        entity(11L, 1L, "aweme123#cover", true, "cover.jpg", CardType.PHOTO);
    ResourceEntity videoChild =
        entity(12L, 2L, "aweme123#video", true, "video.mp4", CardType.VIDEO);

    InMemoryResourceDao dao = new InMemoryResourceDao();
    dao.put(coverRoot);
    dao.put(videoRoot);
    dao.put(coverChild);
    dao.put(videoChild);

    assertTrue(ResourceActions.consolidateTopLevelResources(dao));

    List<ResourceEntity> roots = dao.getByParentId(0);
    assertEquals(1, roots.size());
    ResourceEntity mergedRoot = roots.get(0);
    assertEquals("aweme123", mergedRoot.sourceKey);
    assertEquals(CardType.ALBUM, mergedRoot.type);
    assertEquals("video.mp4", mergedRoot.downloadPath);
    List<ResourceEntity> mergedChildren = dao.getByParentId(mergedRoot.id);
    assertEquals(2, mergedChildren.size());
    assertTrue(
        mergedChildren.stream().anyMatch(child -> "aweme123#cover".equals(child.sourceKey)));
    assertTrue(
        mergedChildren.stream().anyMatch(child -> "aweme123#video".equals(child.sourceKey)));
  }

  private static ResourceEntity entity(
      long id, long parentId, String sourceKey, boolean isLeaf, String downloadPath, CardType type) {
    ResourceEntity entity =
        new ResourceEntity(Platform.DOUYIN, parentId, type.getIconResId(), sourceKey, type, 1L, 0, isLeaf);
    entity.id = id;
    entity.sourceKey = sourceKey;
    entity.downloadPath = downloadPath;
    entity.thumbnailUrl = "";
    entity.text = sourceKey;
    return entity;
  }

  private static final class InMemoryResourceDao implements ResourceDao {
    private final Map<Long, ResourceEntity> entitiesById = new HashMap<>();
    private final Map<String, ResourceEntity> entitiesBySourceKey = new HashMap<>();

    @Override public boolean referencedOutside(String path, long id, boolean grouped, long parent) {
      return entitiesById.values().stream().anyMatch(r -> path.equals(r.downloadPath) && r.id != id
          && (!grouped || r.parentId != id) && (parent == 0 || r.id != parent));
    }

    @Override public boolean hasDownloadReference(String path) {
      return entitiesById.values().stream().anyMatch(row -> path.equals(row.downloadPath));
    }

    void put(ResourceEntity entity) {
      entitiesById.put(entity.id, entity);
      if (entity.sourceKey != null) {
        entitiesBySourceKey.put(qualifiedKey(entity.platform, entity.sourceKey), entity);
      }
    }

    @Override
    public List<ResourceEntity> getByParentId(long parentId) {
      return entitiesById.values().stream().filter(item -> item.parentId == parentId).toList();
    }

    @Override
    public ResourceEntity getById(long id) {
      return entitiesById.get(id);
    }

    @Override
    public List<ResourceEntity> getByIds(List<Long> ids) {
      List<ResourceEntity> matched = new java.util.ArrayList<>();
      for (Long id : ids) {
        ResourceEntity entity = entitiesById.get(id);
        if (entity != null) matched.add(entity);
      }
      return matched;
    }

    @Override
    public List<ResourceEntity> getByParentIds(List<Long> parentIds) {
      return entitiesById.values().stream()
          .filter(item -> parentIds.contains(item.parentId))
          .toList();
    }

    @Override
    public List<ResourceEntity> getBySourceKeys(Platform platform, List<String> sourceKeys) {
      List<ResourceEntity> matched = new java.util.ArrayList<>();
      for (String key : sourceKeys) {
        ResourceEntity entity = entitiesBySourceKey.get(qualifiedKey(platform, key));
        if (entity != null) matched.add(entity);
      }
      return matched;
    }

    @Override
    public ResourceEntity getBySourceKey(Platform platform, String sourceKey) {
      return entitiesBySourceKey.get(qualifiedKey(platform, sourceKey));
    }

    @Override
    public ResourceEntity getByParentIdAndSourceKey(
        long parentId, Platform platform, String sourceKey) {
      return entitiesById.values().stream()
          .filter(
              item ->
                  item.parentId == parentId
                      && item.platform == platform
                      && sourceKey.equals(item.sourceKey))
          .findFirst()
          .orElse(null);
    }

    @Override
    public void insertAlbumChildren(List<ResourceEntity> children) {
      throw unsupported();
    }

    @Override
    public long insert(ResourceEntity resource) {
      throw unsupported();
    }

    @Override
    public void update(ResourceEntity resource) {
      put(resource);
    }

    @Override
    public void deleteById(long id) {
      ResourceEntity removed = entitiesById.remove(id);
      if (removed != null && removed.sourceKey != null) {
        entitiesBySourceKey.remove(qualifiedKey(removed.platform, removed.sourceKey));
      }
    }

    @Override
    public void deleteByParentId(long parentId) {
      entitiesById.values().removeIf(
          item -> {
            boolean shouldRemove = item.parentId == parentId;
            if (shouldRemove && item.sourceKey != null) {
              entitiesBySourceKey.remove(qualifiedKey(item.platform, item.sourceKey));
            }
            return shouldRemove;
          });
    }

    private UnsupportedOperationException unsupported() {
      return new UnsupportedOperationException("Not needed in this test");
    }

    private static String qualifiedKey(Platform platform, String sourceKey) {
      return (platform == null ? Platform.DOUYIN : platform).name() + ":" + sourceKey;
    }
  }
}
