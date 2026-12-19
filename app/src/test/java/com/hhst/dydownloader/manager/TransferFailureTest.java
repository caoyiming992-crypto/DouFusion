package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import org.junit.Test;

public class TransferFailureTest {
  @Test public void offlineDuringLaterSlideStillReachesNetworkRecovery() {
    var expired = new IOException("403");
    var offline = new IOException("slide 2", new java.net.UnknownHostException());
    var failed = new TransferFailure("失败详情", List.of(expired, offline));
    assertEquals("失败详情", failed.getMessage());
    assertTrue(TransferFailure.isNetworkError(failed));
    assertSame(offline, failed.getCause());
    assertArrayEquals(new Throwable[] {expired}, failed.getSuppressed());
  }

  @Test public void mirrorErrorsKeepTheFirstUsefulCauseAndAllOtherErrors() {
    var malformed = new IOException("invalid image");
    var missing = new IOException("404");
    var offline = new SocketTimeoutException();
    assertSame(malformed, TransferFailure.combine(null, malformed));
    var local = TransferFailure.combine(malformed, missing);
    assertSame(malformed, local);
    assertFalse(TransferFailure.isNetworkError(local));
    assertSame(missing, local.getSuppressed()[0]);
    var failure = TransferFailure.combine(local, offline);
    assertSame(offline, failure);
    assertTrue(TransferFailure.isNetworkError(failure));
    assertSame(local, failure.getSuppressed()[0]);
    assertSame(offline, TransferFailure.combine(failure, offline));
    var bad = new IOException("bad");
    assertSame(offline, TransferFailure.combine(failure, bad));
  }
}
