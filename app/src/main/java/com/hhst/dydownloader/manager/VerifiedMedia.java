package com.hhst.dydownloader.manager;

import java.io.IOException;
import java.util.LinkedHashMap;

/** Bounded, process-only metadata for byte-identical, fully transferred media. */
final class VerifiedMedia<T> {
  interface Probe<T> { T read() throws IOException; }
  private final LinkedHashMap<String,T> recent = new LinkedHashMap<>(32, .75f, true);

  T inspect(String digest, Probe<T> probe) throws IOException {
    if (digest == null) return probe.read();
    synchronized (recent) {
      T value = recent.get(digest);
      if (value != null) return value;
    }
    T value = probe.read();
    synchronized (recent) {
      recent.put(digest, value);
      if (recent.size() > 64) recent.remove(recent.keySet().iterator().next());
    }
    return value;
  }
}
