package com.hhst.dydownloader.db;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "library_creator_state")
public final class LibraryCreatorState {
  @PrimaryKey @NonNull public String accountKey = "";
  public boolean favorite;
  public boolean pinned;
}
