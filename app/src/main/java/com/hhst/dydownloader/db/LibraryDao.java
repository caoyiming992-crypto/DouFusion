package com.hhst.dydownloader.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;
import java.util.List;

@Dao
public abstract class LibraryDao {
  private static final String FILES = """
      FROM resources r WHERE r.id > :after AND r.downloadPath IS NOT NULL
        AND r.downloadPath <> '' AND (r.isLeaf = 1 OR NOT EXISTS
          (SELECT 1 FROM resources c WHERE c.parentId = r.id))
      """;

  // Older videos can have a cover child without a separate video row.
  // Include the root in that case, without changing original-copy/deletion scope.
  private static final String PREVIEWS = """
      FROM resources r WHERE r.id > :after AND (
          (r.downloadPath IS NOT NULL AND trim(r.downloadPath) <> ''
            AND r.downloadPath NOT LIKE 'http://%' AND r.downloadPath NOT LIKE 'https://%')
          OR (r.parentId>0 AND EXISTS (SELECT 1 FROM library_works w WHERE w.id=r.parentId))
          OR EXISTS (SELECT 1 FROM preview_frames f WHERE f.item=r.id AND f.atMs>=-1))
        AND (r.isLeaf = 1 OR NOT EXISTS (SELECT 1 FROM resources c WHERE c.parentId=r.id
          AND (coalesce(r.type,'') <> 'VIDEO' OR coalesce(c.sourceKey,'') NOT LIKE '%#cover')))
      """;

  @Query("SELECT count(*) " + PREVIEWS)
  public abstract long previewCount(long after);

  @Query("SELECT * " + PREVIEWS + " ORDER BY r.id LIMIT 64")
  public abstract List<ResourceEntity> previewPage(long after);

  @Query("SELECT * " + FILES + " ORDER BY r.id LIMIT 64")
  public abstract List<ResourceEntity> originalPage(long after);

  @Query("""
      UPDATE resources SET authorPublicId=:publicId
      WHERE platform='DOUYIN' AND sourceKey=:key AND authorSecUserId=:authorId AND parentId=0
        AND (authorPublicId IS NULL OR authorPublicId<>:publicId)
      """)
  public abstract int updatePublicAccount(String key, String authorId, String publicId);
  public static final String WORKS = "WITH resolved AS (" + LibraryWork.SNAPSHOTS + """
      )
      SELECT w.* FROM resolved w
      WHERE CASE :kind
        WHEN '' THEN 1
        WHEN 'comment' THEN w.commentMedia
        WHEN 'album' THEN w.kind IN ('album','mixed','liveAlbum')
        WHEN 'live' THEN w.kind IN ('live','mixed','liveAlbum')
        WHEN 'photosOnly' THEN w.kind IN ('image','album')
        WHEN 'staticAlbum' THEN w.kind='album'
        WHEN 'singleLive' THEN w.kind='live'
        WHEN 'still' THEN w.kind IN ('image','album','mixed')
        WHEN 'motion' THEN w.kind IN ('live','liveAlbum','mixed')
        ELSE w.kind=:kind END
        AND (:author = '' OR w.accountKey = :author)
        AND (:since = 0 OR w.savedAt >= :since)
        AND (:collection = 0 OR EXISTS (
          SELECT 1 FROM library_memberships m WHERE m.collectionId = :collection AND m.workId = w.id))
        AND (:search = '' OR instr(lower(coalesce(w.text,'')),lower(:search)) > 0
          OR instr(lower(coalesce(w.authorNickname,'')),lower(:search)) > 0
          OR instr(lower(coalesce(w.authorSecUserId,'')),lower(:search)) > 0)
      ORDER BY CASE :orderBy
        WHEN 'saved' THEN w.savedAt
        WHEN 'oldest' THEN -w.savedAt
        WHEN 'published' THEN w.publishedAt
        WHEN 'publishedOldest' THEN -nullif(w.publishedAt,0)
        WHEN 'size' THEN w.sizeBytes
        WHEN 'smallest' THEN -nullif(w.sizeBytes,0)
        ELSE w.savedAt END DESC, w.savedAt DESC, w.id DESC
      LIMIT :limit OFFSET :offset
      """;
  @androidx.room.RawQuery
  public abstract List<LibraryWork.Snapshot> filtered(androidx.sqlite.db.SupportSQLiteQuery query);
  @Query(WORKS)
  public abstract List<LibraryWork.Snapshot> works(String kind, String author, long since, long collection,
      String search, String orderBy, int limit, int offset);

  @Query("""
      SELECT count(*) works, count(DISTINCT nullif(accountKey,'')) creators,
        coalesce(sum(sizeBytes),0) bytes,
        coalesce(sum(CASE WHEN kind = 'video' THEN sizeBytes END),0) videoBytes,
        count(CASE WHEN kind IN ('image','album') THEN 1 END) photoWorks,
        coalesce(sum(CASE WHEN kind IN ('image','album') THEN sizeBytes END),0) photoBytes,
        coalesce(sum(CASE WHEN kind IN ('live','liveAlbum','mixed') THEN sizeBytes END),0) motionBytes,
        count(CASE WHEN kind = 'video' THEN 1 END) videos,
        count(CASE WHEN kind = 'image' THEN 1 END) images,
        count(CASE WHEN kind IN ('album','mixed','liveAlbum') THEN 1 END) albums,
        count(CASE WHEN kind IN ('live','mixed','liveAlbum') THEN 1 END) lives,
        count(CASE WHEN commentMedia THEN 1 END) comments,
        (SELECT count(*) FROM download_tasks WHERE status IN ('QUEUED','DOWNLOADING')) active,
        (SELECT count(*) FROM download_tasks WHERE status = 'FAILED') failed
      FROM library_works
      """)
  public abstract Totals totals();

  @Query("""
      SELECT count(CASE WHEN status IN ('QUEUED','DOWNLOADING') THEN 1 END) active,
        count(CASE WHEN status = 'FAILED' THEN 1 END) failed
      FROM download_tasks
      """)
  public abstract TaskTotals taskTotals();

  @Query("""
      WITH source AS (
        SELECT w.*, r.authorPublicId FROM library_works w JOIN resources r ON r.id=w.id
        WHERE w.accountKey<>'' AND (:members='' OR instr(:members,char(10)||w.accountKey||char(10))>0)
      ), grouped AS (
        SELECT accountKey, substr(accountKey,instr(accountKey,':')+1) authorId, max(platform) platform,
          count(*) works, min(savedAt) firstSaved, max(savedAt) lastSaved, sum(sizeBytes) bytes,
          count(CASE WHEN kind='video' THEN 1 END) videos,
          count(CASE WHEN kind='image' THEN 1 END) images,
          count(CASE WHEN kind IN ('album','mixed','liveAlbum') THEN 1 END) albums,
          count(CASE WHEN kind IN ('live','mixed','liveAlbum') THEN 1 END) lives,
          coalesce(substr(max(CASE WHEN trim(coalesce(authorNickname,''))<>'' THEN
            printf('%020d:%020d:',savedAt,id) || authorNickname END),43),'') nickname,
          coalesce(substr(max(CASE WHEN trim(coalesce(avatar,''))<>'' THEN
            printf('%020d:%020d:',savedAt,id) || avatar END),43),'') avatar,
          coalesce(substr(max(CASE WHEN trim(coalesce(authorPublicId,''))<>'' THEN
            printf('%020d:%020d:',savedAt,id) || authorPublicId END),43),'') publicId
        FROM source GROUP BY accountKey
      ), detail AS (
        SELECT grouped.*, coalesce(s.favorite,0) favorite, coalesce(s.pinned,0) pinned
        FROM grouped LEFT JOIN library_creator_state s USING(accountKey)
      )
      SELECT * FROM detail
      WHERE (:search='' OR instr(lower(nickname),lower(:search))>0
        OR instr(lower(publicId),lower(:search))>0)
        AND (:filter<>'favorite' OR favorite)
        AND (:filter<>'pinned' OR pinned)
      ORDER BY CASE WHEN :sort<>'home' THEN pinned END DESC,
        CASE WHEN :sort='name' THEN nickname END COLLATE NOCASE,
        CASE :sort WHEN 'first' THEN firstSaved WHEN 'earliest' THEN -firstSaved
          WHEN 'works' THEN works WHEN 'bytes' THEN bytes
          ELSE lastSaved END DESC, lastSaved DESC, accountKey LIMIT :limit OFFSET :offset
      """)
  public abstract List<Creator> creatorsIn(String search, String sort, String filter, int limit, int offset, String members);
  public List<Creator> creators(String search,String sort,String filter,int limit,int offset) {
    return creatorsIn(search,sort,filter,limit,offset,"");
  }

  public List<Creator> creators(String search, int limit, int offset) {
    return creators(search, "", "", limit, offset);
  }

  @Query("""
      SELECT c.*, count(m.workId) works, coalesce(max(m.addedAt),0) updatedAt, coalesce((
        SELECT group_concat(workId) FROM (
          SELECT workId FROM library_memberships WHERE collectionId=c.id
          ORDER BY addedAt DESC, workId DESC LIMIT 4
        )), '') covers
      FROM library_collections c LEFT JOIN library_memberships m ON m.collectionId=c.id
      GROUP BY c.id ORDER BY c.tag, c.position, c.id
      """)
  public abstract List<CollectionSummary> collections();

  @Query("SELECT collectionId FROM library_memberships WHERE workId=:workId")
  public abstract List<Long> memberships(long workId);

  @Query("INSERT OR IGNORE INTO library_collections(id,name,tag,position) VALUES(1,'我的收藏',0,-1)")
  public abstract void ensureFavorites();

  @Query("SELECT coalesce(max(position),0)+1 FROM library_collections WHERE tag=:tag")
  abstract int nextPosition(boolean tag);

  @Insert public abstract long insertCollection(LibraryCollection collection);

  @Transaction public long createCollection(String name, boolean tag) {
    ensureFavorites();
    LibraryCollection value = new LibraryCollection();
    value.name = name;
    value.tag = tag;
    value.position = nextPosition(tag);
    return insertCollection(value);
  }

  @Query("UPDATE library_collections SET name=:name WHERE id=:id AND id<>1")
  public abstract void renameCollection(long id, String name);

  @Query("UPDATE library_collections SET position=:position WHERE id=:id AND id<>1")
  abstract void setPosition(long id, int position);

  @Transaction public void reorder(List<Long> ids) {
    for (int rank=0; rank<ids.size(); rank++) setPosition(ids.get(rank), rank);
  }

  @Query("DELETE FROM library_collections WHERE id=:id AND id<>1")
  public abstract void deleteCollection(long id);

  @Query("""
      INSERT OR IGNORE INTO library_memberships(collectionId,workId,addedAt)
      SELECT :collectionId,id,:now FROM library_works WHERE id IN (:workIds)
        AND EXISTS(SELECT 1 FROM library_collections WHERE id=:collectionId)
      """)
  public abstract void addMemberships(long collectionId, List<Long> workIds, long now);

  @Query("DELETE FROM library_memberships WHERE collectionId=:collectionId AND workId IN (:workIds)")
  public abstract void removeMemberships(long collectionId, List<Long> workIds);

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  public abstract void updateCreator(LibraryCreatorState value);

  public static final class Totals {
    public long works, creators, bytes, videos, images, albums, lives, comments, active, failed;
    public long videoBytes, photoBytes, motionBytes, photoWorks;
  }

  public static final class TaskTotals {
    public long active, failed;
  }

  public static final class Creator {
    public String accountKey, authorId, nickname, avatar, platform, publicId;
    public long works, firstSaved, lastSaved, bytes, videos, images, albums, lives;
    public boolean favorite, pinned;
  }

  public static final class CollectionSummary {
    public long id, works, updatedAt;
    public String name, covers;
    public boolean tag;
    public int position;
  }
}
