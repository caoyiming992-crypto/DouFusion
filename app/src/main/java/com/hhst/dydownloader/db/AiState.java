package com.hhst.dydownloader.db;
import androidx.room.*;
import androidx.annotation.NonNull;

@Entity(tableName="ai_state",primaryKeys={"work","provider"},foreignKeys=@ForeignKey(entity=ResourceEntity.class,parentColumns="id",
    childColumns="work",onDelete=ForeignKey.CASCADE),indices=@Index(value={"status","history","work"}))
public class AiState {
  public long work;
  public long generation, history, tries, adult;
  @NonNull public String provider="", target="", status="", summary="", version="", checkpoint="";
}
