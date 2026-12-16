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

  @Query("""
      SELECT taskKey, text, authorNickname, status, progress, error, addedAt FROM download_tasks
      WHERE :status='' OR status=:status
      ORDER BY addedAt DESC, taskKey LIMIT 40 OFFSET :offset
      """)
  List<QueueRow> libraryPage(String status, int offset);

  final class QueueRow {
    public String taskKey, text, authorNickname, status, error;
    public int progress;
    public long addedAt;
  }

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  void upsert(DownloadTaskEntity entity);

  @Query("UPDATE download_tasks SET progress=:progress WHERE taskKey=:taskKey AND status='DOWNLOADING'")
  void updateProgress(String taskKey, int progress);

  @Query("DELETE FROM download_tasks WHERE taskKey = :taskKey")
  void deleteByKey(String taskKey);
}
