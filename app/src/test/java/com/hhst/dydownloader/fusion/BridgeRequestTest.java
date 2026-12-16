package com.hhst.dydownloader.fusion;

import static org.junit.Assert.*;
import java.util.List;
import org.junit.Test;

public class BridgeRequestTest {
  private static final String IMAGE = "https://p1-pc.douyinpic.com/img/item";
  private static final String VIDEO = "https://v1-dy.douyinvod.com/video/item";

  @Test public void rejectsAmbiguousDestination() {
    for (String url : List.of("http://douyinvod.com/a", "https://douyinvod.com.evil.test/a",
        "https://127.0.0.1/a", "https://a@douyinvod.com/a", "https://douyinvod.com:8443/a",
        "https://douyinvod.com/a#fragment", "https://open.douyin.com/business")) {
      assertFalse(url, BridgeRequest.isMediaUrl(url));
    }
    assertTrue(BridgeRequest.isMediaUrl(IMAGE));
    assertTrue(BridgeRequest.isMediaUrl(VIDEO));
  }

  @Test public void retainsLivePairAndRejectsUnpairedMotion() {
    BridgeRequest request = request(new BridgeRequest.Asset("live", VIDEO, IMAGE));
    assertEquals(IMAGE, request.assets().get(0).still());
    assertThrows(IllegalArgumentException.class,
        () -> request(new BridgeRequest.Asset("live", VIDEO, "")));
    assertThrows(IllegalArgumentException.class,
        () -> request(new BridgeRequest.Asset("video", VIDEO, IMAGE)));
  }

  @Test public void restrictsTheSharedEdgeToVerifiedRedirectChains() {
    String edge = "6648c7ff0380e701b67b93d56c3f3b0f2d174dc93a7b767a.v.smtcdns.com";
    String url = "https://" + edge + "/clip?signature=abc";
    assertFalse(BridgeRequest.isMediaUrl(url));
    assertThrows(IllegalArgumentException.class,
        () -> request(new BridgeRequest.Asset("live", url, IMAGE)));
    assertTrue(BridgeRequest.isMediaUrl(url, true));
    for (String bad : List.of("https://v.smtcdns.com/x", "https://other.v.smtcdns.com/x",
        "https://" + edge.substring(1) + "/x", "https://z" + edge.substring(1) + "/x",
        "https://" + edge + ".invalid/x", "https://" + edge + ":8443/x",
        "https://user@" + edge + "/x", "https://" + edge + "/x#fragment",
        "http://" + edge + "/x", "https://127.0.0.1/x")) {
      assertFalse(bad, BridgeRequest.isMediaUrl(bad, true));
    }
  }

  @Test public void acceptsObservedMediaEdgeWithoutAcceptingUnrelatedHosts() {
    String edge = "1aaapdvq9v7ro58h1bazp7k2msjtjmvd2v7c4j5lbny.bdcgslb.com";
    assertTrue(BridgeRequest.isMediaUrl("https://" + edge + "/signed-media?token=a%2Fb"));
    assertFalse(BridgeRequest.isMediaUrl("https://" + edge + ".example.org/media"));
    assertFalse(BridgeRequest.isMediaUrl("https://other.bdcgslb.com/media"));
    assertFalse(BridgeRequest.isMediaUrl("https://bdcgslb.com/media"));
    assertFalse(BridgeRequest.isMediaUrl("https://" + edge + ":9443/media"));
  }

  @Test public void stillMirrorsSurviveQueueSerializationWithoutWideningTheDomainScope() throws Exception {
    var mirror = "https://p3-pc.douyinpic.com/img/item";
    var asset = new BridgeRequest.Asset("image", IMAGE, "", List.of(), List.of(mirror));
    assertEquals(List.of(mirror), BridgeCodec.read(BridgeCodec.write(request(asset))).assets().get(0).stillMirrors());
    assertThrows(IllegalArgumentException.class, () -> request(new BridgeRequest.Asset(
        "image", IMAGE, "", List.of(), List.of("https://127.0.0.1/private.jpg"))));
  }

  @Test public void separatesCommentIdentityFromThePost() {
    var image = new BridgeRequest.Asset("image", IMAGE, "");
    assertEquals("12345678", request(image).sourceKey());
    assertEquals("12345678:comment:98765432", new BridgeRequest("12345678", "98765432",
        "", "", "", "", 0, List.of(image)).sourceKey());
  }

  @Test public void rejectsInvalidIdsAndMixedVideoAndPhotoPosts() {
    var image = new BridgeRequest.Asset("image", IMAGE, "");
    var video = new BridgeRequest.Asset("video", VIDEO, "");
    assertThrows(IllegalArgumentException.class, () -> new BridgeRequest("path/123", "",
        "", "", "", "", 0, List.of(image)));
    assertThrows(IllegalArgumentException.class, () -> new BridgeRequest("12345678", "",
        "", "", "", "", 0, List.of(image, video)));
  }

  private BridgeRequest request(BridgeRequest.Asset asset) {
    return new BridgeRequest("12345678", "", "", "", "", "", 0, List.of(asset));
  }
}

