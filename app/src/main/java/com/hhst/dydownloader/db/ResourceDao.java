package com.hhst.dydownloader.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;
import com.hhst.dydownloader.model.Platform;
import java.util.List;

@Dao
public interface ResourceDao {
  @Query("SELECT EXISTS(SELECT 1 FROM resources WHERE downloadPath = :path)")
  boolean hasDownloadReference(String path);

  @Query("SELECT EXISTS(SELECT 1 FROM resources WHERE downloadPath = :path AND id != :id "
      + "AND (:grouped = 0 OR parentId != :id) AND (:parent = 0 OR id != :parent))")
  boolean referencedOutside(String path, long id, boolean grouped, long parent);

  @androidx.room.Transaction
  default void deleteWork(long id) {
    deleteByParentId(id);
    deleteById(id);
  }

  @Query("SELECT * FROM resources WHERE parentId = :parentId ORDER BY createTime DESC, id ASC")
  List<ResourceEntity> getByParentId(long parentId);

  @Query("SELECT * FROM resources WHERE id = :id LIMIT 1")
  ResourceEntity getById(long id);

  @Query("SELECT * FROM resources WHERE id IN (:ids)")
  List<ResourceEntity> getByIds(List<Long> ids);

  @Query("SELECT * FROM resources WHERE parentId IN (:parentIds)")
  List<ResourceEntity> getByParentIds(List<Long> parentIds);

  @Query("SELECT * FROM resources WHERE platform = :platform AND sourceKey IN (:sourceKeys)")
  List<ResourceEntity> getBySourceKeys(Platform platform, List<String> sourceKeys);

  @Query("SELECT * FROM resources WHERE platform = :platform AND sourceKey = :sourceKey ORDER BY parentId, id LIMIT 1")
  ResourceEntity getBySourceKey(Platform platform, String sourceKey);

  @Query(
      "SELECT * FROM resources "
          + "WHERE parentId = :parentId AND platform = :platform AND sourceKey = :sourceKey "
          + "ORDER BY id LIMIT 1")
  ResourceEntity getByParentIdAndSourceKey(long parentId, Platform platform, String sourceKey);

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  long insert(ResourceEntity resource);

  @Insert
  void insertAlbumChildren(List<ResourceEntity> children);

  @Update
  void update(ResourceEntity resource);

  @Query("DELETE FROM resources WHERE id = :id")
  void deleteById(long id);

  @Query("DELETE FROM resources WHERE parentId = :parentId")
  void deleteByParentId(long parentId);
}
