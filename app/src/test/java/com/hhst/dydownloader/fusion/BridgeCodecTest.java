package com.hhst.dydownloader.fusion;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public final class BridgeCodecTest {
  @Test public void roundTripKeepsPublicAccountSeparateFromInternalIdentity() throws Exception {
    String payload = """
        {"work":"888","author":"internal_888","publicId":"visible.888",
         "assets":[{"kind":"image","url":"https://p1.douyinpic.com/image.jpg"}]}
        """;
    var request = BridgeCodec.read(payload);
    assertEquals("internal_888", request.authorId());
    assertTrue(BridgeCodec.write(request).contains("\"publicId\":\"visible.888\""));
  }

  @Test public void processRestartKeepsOriginalStillAndStableMediaIdentity() throws Exception {
    var asset = new BridgeRequest.Asset("live", "https://v1.douyinvod.com/media",
        "https://p3.douyinpic.com/still");
    var request = new BridgeRequest("888", "777", "author_1", "作者", "", "测试", 123L, 2,
        List.of(asset));
    assertEquals(request, BridgeCodec.read(BridgeCodec.write(request)));
    assertEquals("888:comment:777:asset:2", request.sourceKey());
  }
}
