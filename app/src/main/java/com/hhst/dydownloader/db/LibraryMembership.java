package com.hhst.dydownloader.db;

import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

@Entity(tableName = "library_memberships", primaryKeys = {"collectionId", "workId"},
    foreignKeys = {
        @ForeignKey(entity = LibraryCollection.class, parentColumns = "id",
            childColumns = "collectionId", onDelete = ForeignKey.CASCADE),
        @ForeignKey(entity = ResourceEntity.class, parentColumns = "id",
            childColumns = "workId", onDelete = ForeignKey.CASCADE)},
    indices = @Index("workId"))
public final class LibraryMembership {
  public long collectionId;
  public long workId;
  public long addedAt;
}
