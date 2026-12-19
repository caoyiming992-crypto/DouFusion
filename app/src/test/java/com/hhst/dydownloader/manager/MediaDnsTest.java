package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.Test;

public class MediaDnsTest {
  private final InetAddress v4 = InetAddress.getByName("192.0.2.18");
  private final InetAddress v6 = InetAddress.getByName("2001:db8::3");

  public MediaDnsTest() throws Exception {}

  @Test(timeout = 1500) public void oneStalledFamilyCannotBlockUsableAddress() throws Exception {
    for (var ip : List.of(v4, v6)) {
      var replies = new LinkedBlockingQueue<List<InetAddress>>();
      replies.add(List.of(ip));
      assertEquals(List.of(ip), MediaDns.collect(replies));
    }
  }

  @Test public void rejectPrivateAnswerAndWaitForPublicFamily() throws Exception {
    var replies = new LinkedBlockingQueue<List<InetAddress>>();
    replies.add(MediaDns.publicOnly(List.of(InetAddress.getByName("10.0.0.7"),
        InetAddress.getByName("100.64.1.1"), InetAddress.getByName("fd00::2"),
        InetAddress.getByName("127.0.0.1"), InetAddress.getByName("169.254.169.254"))));
    replies.add(List.of(v6));
    assertEquals(List.of(v6), MediaDns.collect(replies));
    replies.add(List.of());
    replies.add(List.of());
    assertThrows(UnknownHostException.class, () -> MediaDns.collect(replies));
  }

  @Test public void keepBothFastAnswersInArrivalOrder() throws Exception {
    var replies = new LinkedBlockingQueue<List<InetAddress>>();
    replies.add(List.of(v6));
    replies.add(List.of(v4));
    assertEquals(List.of(v6, v4), MediaDns.collect(replies));
  }
}
