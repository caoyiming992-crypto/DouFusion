package com.hhst.dydownloader.manager;

import com.hhst.dydownloader.util.LocalImage;
import java.io.File;
import java.io.IOException;
import java.io.FileInputStream;
import com.hhst.dydownloader.util.OriginalStore;
import java.util.concurrent.ConcurrentHashMap;

final class AlbumImageChecks {
  interface Inspector { LocalImage.Details inspect(File file) throws IOException; }

  // Staging files are private and immutable until this publication completes.
  // Length only selects a candidate. A match requires every byte, including the tail.
  private static final class Sample {
    File file;
    LocalImage.Details details;
  }
  private final ConcurrentHashMap<Long, Sample> samples = new ConcurrentHashMap<>();

  LocalImage.Details check(File file, Inspector inspector) throws IOException {
    var sample = samples.computeIfAbsent(file.length(), ignored -> new Sample());
    synchronized (sample) {
      if (sample.file == null) {
        sample.details = inspector.inspect(file);
        sample.file = file;
        return sample.details;
      }
    }
    try (var a = new FileInputStream(sample.file); var b = new FileInputStream(file)) {
      if (OriginalStore.identical(a, b)) return sample.details;
    } catch (java.io.InterruptedIOException stopped) {
      throw new java.util.concurrent.CancellationException();
    }
    return inspector.inspect(file);
  }
}
