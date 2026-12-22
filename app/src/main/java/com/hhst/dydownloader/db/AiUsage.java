package com.hhst.dydownloader.db;
import androidx.room.*;
import androidx.annotation.NonNull;
@Entity(tableName="ai_usage")
public class AiUsage {
  @PrimaryKey @NonNull public String request="";
  public long stamp, input, output, pending;
  public long cached, work;
  @NonNull public String provider="", model="";
  public double amount;
}
