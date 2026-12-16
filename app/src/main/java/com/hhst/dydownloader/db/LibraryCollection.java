package com.hhst.dydownloader.db;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "library_collections")
public final class LibraryCollection {
  @PrimaryKey(autoGenerate = true) public long id;
  @NonNull public String name = "";
  public boolean tag;
  public int position;
}
