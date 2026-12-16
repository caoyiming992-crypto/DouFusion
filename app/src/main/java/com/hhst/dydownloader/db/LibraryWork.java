package com.hhst.dydownloader.db;

import androidx.room.DatabaseView;

@DatabaseView(viewName = "library_works", value = LibraryWork.SELECT)
public final class LibraryWork {
  static final String SELECT = """
      SELECT id, platform, sourceKey, text, authorNickname, authorSecUserId, avatar, downloadPath,
        sizeBytes, publishedAt, max(childrenNum,1) mediaCount,
        CASE WHEN firstDownloadedAt > 0 THEN firstDownloadedAt ELSE createTime END savedAt,
        CASE WHEN authorSecUserId IS NULL OR trim(authorSecUserId) = '' THEN ''
          ELSE platform || ':' || trim(authorSecUserId) END accountKey,
        instr(coalesce(sourceKey,''), ':comment:') > 0 commentMedia,
        CASE
          WHEN mediaKind = 'mixed' AND childrenNum > 1 AND childrenNum = (
            SELECT count(*) FROM resources c WHERE c.parentId=resources.id
              AND instr(coalesce(c.sourceKey,''),'#live:')>0)
            THEN 'liveAlbum'
          WHEN mediaKind IN ('video','image','album','live','mixed') THEN mediaKind
          WHEN instr(coalesce(sourceKey,''),'#live:') > 0 THEN 'live'
          WHEN type = 'VIDEO' THEN 'video'
          WHEN type = 'PHOTO' THEN 'image'
          WHEN childrenNum > 1 THEN 'album'
          WHEN downloadPath LIKE '%/video/media/%' OR lower(downloadPath) LIKE '%.mp4'
            OR lower(downloadPath) LIKE '%.mov' OR lower(downloadPath) LIKE '%.webm' THEN 'video'
          WHEN downloadPath LIKE '%/images/media/%' THEN 'image'
          ELSE 'unknown'
        END kind
      FROM resources
      WHERE parentId = 0 AND (type IS NULL OR type <> 'COLLECTION')
        AND downloadPath IS NOT NULL AND trim(downloadPath) <> ''
        AND downloadPath NOT LIKE 'http://%' AND downloadPath NOT LIKE 'https://%'
      """;

  public long id;
  public String platform;
  public String sourceKey;
  public String text;
  public String authorNickname;
  public String authorSecUserId;
  public String avatar;
  public String downloadPath;
  public long sizeBytes;
  public int mediaCount;
  public long publishedAt;
  public long savedAt;
  public String accountKey;
  public boolean commentMedia;
  public String kind;
}
