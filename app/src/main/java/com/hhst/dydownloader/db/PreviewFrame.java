package com.hhst.dydownloader.db;
import androidx.room.*;
import androidx.annotation.NonNull;

/** Private persistent thumbnails. -2 avatar, -1 still, >=0 video sample in milliseconds. */
@Entity(tableName="preview_frames",primaryKeys={"item","atMs"},foreignKeys=@ForeignKey(
 entity=ResourceEntity.class,parentColumns="id",childColumns="item",onDelete=ForeignKey.CASCADE))
public class PreviewFrame {
 public long item,atMs,duration,evidence;
 @NonNull public byte[] image=new byte[0];
}
