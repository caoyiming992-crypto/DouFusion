package com.hhst.dydownloader.manager;

import java.util.function.IntPredicate;

/** Checked inside the Room transaction, before discarding any prior slide. */
record AlbumReplacement(String root, int leaf, int size, IntPredicate live) {
  // Only a single-slot rewrite needs to remove an alternate primary explicitly.
  // A full rewrite replaces the children together after all slots have been checked.
  boolean obsoletePrimary(String old, String newPrimary) {
    int marker = old == null ? -1 : old.indexOf('#');
    if (marker < 0 || !old.substring(0, marker).equals(root)) return unknown();
    int colon = old.indexOf(':', marker);
    if (colon < 0) return unknown();
    String role = old.substring(marker, colon + 1);
    boolean primary;
    switch (role) {
      case "#photo:", "#live:", "#clip:" -> primary = true;
      case "#still-original:", "#motion-original:" -> primary = false;
      default -> { return unknown(); }
    }
    int index = SourceKeyUtils.markerIndex(old, role);
    if (index < 0) return unknown();
    if (leaf >= 0 && index != leaf) return false;
    int slot = leaf < 0 ? index : 0;
    if (slot >= size || (!role.equals("#photo:") && !live.test(slot))) {
      throw new IllegalStateException("第 " + (index + 1) + " 项缺少原件，已保留原图集。请重新获取完整作品。");
    }
    return leaf >= 0 && primary && !old.equals(newPrimary);
  }

  private boolean unknown() {
    if (leaf < 0) throw new IllegalStateException("无法核对旧图集资源，已保留原文件。");
    return false; // Unrecognized keys are never touched by a leaf update.
  }
}
