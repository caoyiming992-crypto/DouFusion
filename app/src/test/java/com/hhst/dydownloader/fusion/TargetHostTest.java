package com.hhst.dydownloader.fusion;

import static org.junit.Assert.*;
import org.junit.Test;

public final class TargetHostTest {
  @Test public void acceptsOnlyExactArm64HostTuple() {
    String p = "com.ss.android.ugc.aweme";
    assertTrue(TargetHost.matches(p, "40.6.0", 400601, true));
    assertFalse(TargetHost.matches(p, "40.6.0", 400600, true));
    assertFalse(TargetHost.matches(p, "40.8.0", 400601, true));
    assertFalse(TargetHost.matches(p, "40.6.0", 400601, false));
    assertFalse(TargetHost.matches(p + ".lite", "40.6.0", 400601, true));
    assertTrue(TargetHost.matches(p, "41.6.0", 410601, true));
    assertFalse(TargetHost.matches(p, "41.6.0", 400601, true));
    assertFalse(TargetHost.matches(p, "40.6.0", 410601, true));
    assertFalse(TargetHost.matches(p, "41.6.0", 410601, false));
    assertFalse(TargetHost.matches(p + ".lite", "41.6.0", 410601, true));
    assertFalse(TargetHost.matches(p, null, 400601, true));
  }
}
