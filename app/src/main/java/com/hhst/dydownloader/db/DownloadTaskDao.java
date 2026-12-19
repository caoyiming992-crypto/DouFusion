package com.hhst.dydownloader.db;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;

@Dao
public interface DownloadTaskDao {
  @Query("SELECT * FROM download_tasks ORDER BY addedAt ASC")
  List<DownloadTaskEntity> getAll();

  // Legacy keys can alias a newer task. Restore the full ordered set for deduplication then.
  @Query("""
      SELECT * FROM download_tasks WHERE status IS NOT 'COMPLETED'
        OR EXISTS (SELECT 1 FROM download_tasks
          WHERE taskKey IS NOT (platform || ':' || sourceKey) OR trim(sourceKey) = '')
      ORDER BY addedAt ASC
      """)
  List<DownloadTaskEntity> forWorker();

  @Query("SELECT * FROM download_tasks WHERE status = 'COMPLETED' ORDER BY addedAt ASC")
  List<DownloadTaskEntity> completedHistory();

  @Query("""
      SELECT taskKey, text, authorNickname, status, progress, error, addedAt, retries FROM download_tasks
      WHERE :status='' OR status=:status
      ORDER BY addedAt DESC, taskKey LIMIT 40 OFFSET :offset
      """)
  List<QueueRow> libraryPage(String status, int offset);

  final class QueueRow {
    public String taskKey, text, authorNickname, status, error;
    public int progress, retries;
    public long addedAt;
  }

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  void upsert(DownloadTaskEntity entity);

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  void upsertSelection(List<DownloadTaskEntity> selection);

  // Retain the exact queued payload, including signed URLs, during admission.
  @Query("UPDATE download_tasks SET status='DOWNLOADING', progress=0, error=NULL "
      + "WHERE taskKey=:key AND status='QUEUED' AND addedAt=:addedAt AND retries=:retries")
  void markRunning(String key, long addedAt, int retries);

  @Query("UPDATE download_tasks SET status='QUEUED', progress=0, error=:error "
      + "WHERE taskKey=:key AND status='DOWNLOADING' AND addedAt=:addedAt AND retries=:retries")
  void markInterrupted(String key, long addedAt, int retries, String error);

  @Query("UPDATE download_tasks SET status='FAILED', progress=:progress, error=:error "
      + "WHERE taskKey=:key AND status='DOWNLOADING' AND addedAt=:addedAt AND retries=:retries")
  void markFailed(String key, long addedAt, int retries, int progress, String error);

  @Query("UPDATE download_tasks SET progress=:progress WHERE taskKey=:key AND status='DOWNLOADING' "
      + "AND addedAt=:addedAt AND retries=:retries")
  void updateProgress(String key, long addedAt, int retries, int progress);

  @Query("UPDATE download_tasks SET status=:status, progress=:progress, error=:error "
      + "WHERE taskKey=:key AND addedAt=:addedAt")
  void repairState(String key, long addedAt, String status, int progress, String error);

  @Query("DELETE FROM download_tasks WHERE taskKey=:key AND status='COMPLETED' "
      + "AND addedAt=:saved AND retries=:retries")
  int removeCompleted(String key, Long saved, Integer retries);

  @Query("DELETE FROM download_tasks WHERE taskKey=:key AND addedAt=:saved "
      + "AND status=:status AND retries=:retries")
  int removeVersion(String key, long saved, String status, int retries);

  @Query("SELECT taskKey FROM download_tasks WHERE status='COMPLETED' AND (taskKey IN (:keys) "
      + "OR (:grouped AND instr(taskKey, '#') > 0 "
      + "AND substr(taskKey, 1, instr(taskKey, '#') - 1) IN (:keys)))")
  List<String> completedKeysForDeletion(java.util.Set<String> keys, boolean grouped);

  @Query("DELETE FROM download_tasks WHERE taskKey IN (:keys)")
  void deleteByKeys(List<String> keys);

  @Query("DELETE FROM download_tasks WHERE taskKey = :taskKey")
  void deleteByKey(String taskKey);
}
