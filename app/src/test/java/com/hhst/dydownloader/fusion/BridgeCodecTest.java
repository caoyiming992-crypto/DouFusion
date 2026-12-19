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

  @Test public void legacyAndStreamingWireFormatsAgree() throws Exception {
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var urls = List.of("https://p3.douyinpic.com/a?x=1&y=2", "https://p3.douyinpic.com/b");
    assertEquals(mapper.writeValueAsString(urls), BridgeCodec.writeUrls(urls));
    var request = new BridgeRequest("89", "", "id", "作者", "", "雪 ❄\n\"转义\"🧊", 1, 0,
        List.of(new BridgeRequest.Asset("image", urls.get(0), "", List.of(), List.of(urls.get(1))),
            new BridgeRequest.Asset("live", "https://v1.douyinvod.com/c", urls.get(1),
                List.of("https://v1.douyinvod.com/d"), List.of(urls.get(0)))), "public_1");
    var tree = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(BridgeCodec.write(request));
    tree.putObject("extra").putArray("nested").add("ignored");
    assertEquals(request, BridgeCodec.read(mapper.writeValueAsString(tree)));
  }

  @Test public void rejectsInvalidArrayAndTrailingData() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> BridgeCodec.read("{\"assets\":{}}"));
    assertThrows(IllegalArgumentException.class, () -> BridgeCodec.read("{}{}"));
    assertThrows(IllegalArgumentException.class, () -> BridgeCodec.read("{\"work\":{},\"assets\":[]}"));
  }
}
