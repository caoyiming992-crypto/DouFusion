package com.hhst.dydownloader.fusion;

import static org.junit.Assert.*;
import org.junit.Test;

public final class DownloadBridgeDiagnosticsTest {
  @Test public void coalescesOnlyUnchangedDiagnosticsWithinTheDisplayedMinute() {
    assertTrue(DownloadBridge.needsSeenWrite(0, 400601, 7, 1, 400601, 7));
    assertFalse(DownloadBridge.needsSeenWrite(60000, 400601, 7, 119999, 400601, 7));
    assertTrue(DownloadBridge.needsSeenWrite(60000, 400601, 7, 120000, 400601, 7));
    assertTrue(DownloadBridge.needsSeenWrite(60000, 400601, 7, 60001, 400601, 3));
    assertTrue(DownloadBridge.needsSeenWrite(60000, 400600, 7, 60001, 400601, 7));
    assertTrue(DownloadBridge.needsSeenWrite(60001, 400601, 7, 60000, 400601, 7));
  }
}
