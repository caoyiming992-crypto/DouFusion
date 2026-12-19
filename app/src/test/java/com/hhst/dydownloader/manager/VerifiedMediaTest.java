package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import java.io.IOException;
import org.junit.Test;

public class VerifiedMediaTest {
  @Test public void missingChangedFailedAndEvictedRequireInspection() throws Exception {
    var cache = new VerifiedMedia<Integer>();
    assertEquals(1, (int) cache.inspect("one", () -> 1));
    assertEquals(1, (int) cache.inspect("one", () -> 2));
    assertEquals(2, (int) cache.inspect("two", () -> 2));
    assertThrows(IOException.class, () -> cache.inspect("failed", () -> {throw new IOException();}));
    assertEquals(3, (int) cache.inspect("failed", () -> 3));
    assertEquals(4, (int) cache.inspect(null, () -> 4));
    assertEquals(5, (int) cache.inspect(null, () -> 5));
    for (int i=0; i<64; i++) cache.inspect(Integer.toString(i), () -> 6);
    assertEquals(7, (int) cache.inspect("one", () -> 7));
  }
}
