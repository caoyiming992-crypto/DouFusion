package com.hhst.dydownloader.manager;

import java.util.function.IntConsumer;

/** Tracks an equally weighted album without revisiting all its assets on each update. */
final class AlbumProgress {
  private final int[] byAsset;
  private final IntConsumer publish;
  private long total;
  private int lastPublished;

  AlbumProgress(int count, IntConsumer publish) {
    byAsset = new int[count];
    this.publish = publish;
  }

  synchronized void update(int index, int value) {
    int previous = byAsset[index];
    int next = Math.min(100, value);
    if (next <= previous) return; // A retry may restart the byte counter of this asset.
    byAsset[index] = next;
    total += next - previous;
    int progress = (int) (total / byAsset.length);
    if (progress > lastPublished) {
      lastPublished = progress;
      publish.accept(progress);
    }
  }
}
