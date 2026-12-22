package com.hhst.dydownloader.db;
import androidx.room.*;
import androidx.annotation.NonNull;

@Entity(tableName="ai_hit",primaryKeys={"work","tag","frame"},foreignKeys=@ForeignKey(
    entity=ResourceEntity.class,parentColumns="id",childColumns="work",onDelete=ForeignKey.CASCADE),
    indices=@Index(value={"tag","work","frame"}))
public class AiHit {
  public long work, item, slot, atMs, manual;
  @NonNull public String tag="",frame="",basis="";
}
