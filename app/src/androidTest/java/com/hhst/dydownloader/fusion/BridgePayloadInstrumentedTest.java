package com.hhst.dydownloader.fusion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;

import android.os.Bundle;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SharedMemory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class BridgePayloadInstrumentedTest {
  @Test public void callbackCrossesAnUnrelatedClassLoaderWithoutTheHostSubclass() {
    var answer = new java.util.concurrent.atomic.AtomicInteger();
    var local = new ResultReceiver(null) {
      @Override protected void onReceiveResult(int code, Bundle data) { answer.set(code); }
    };
    var callback = BridgeTransport.transferable(local);
    assertEquals(ResultReceiver.class, callback.getClass());
    var parcel = Parcel.obtain();
    try {
      parcel.writeParcelable(callback, 0);
      parcel.setDataPosition(0);
      ResultReceiver remote = parcel.readParcelable(ResultReceiver.class.getClassLoader(), ResultReceiver.class);
      assertNotNull(remote);
      remote.send(37, null);
      assertEquals(37, answer.get());
    } finally {
      parcel.recycle();
    }
  }

  @Test public void normalPhotoSubmissionUsesAnInlineBinderPayload() throws Exception {
    var asset = new BridgeRequest.Asset("image", "https://p1.douyinpic.com/still", "");
    var request = new BridgeRequest("123456789", "", "", "", "", "", 0L,
        java.util.List.of(asset, asset));
    var bundle = new Bundle();
    assertNull(BridgeCodec.putRequest(bundle, request));
    var parcel = Parcel.obtain();
    try {
      parcel.writeBundle(bundle);
      parcel.setDataPosition(0);
      assertEquals(request, BridgeCodec.readRequest(parcel.readBundle()));
    } finally {
      parcel.recycle();
    }
  }

  @Test public void largeMixedAlbumUsesDescriptorAndKeepsOriginalsInOrder() throws Exception {
    var items = new ArrayList<BridgeRequest.Asset>();
    for (int index = 0; index < 900; index++) {
      String url = "https://p1.douyinpic.com/" + index + "?signature=" + "x".repeat(1300);
      items.add(new BridgeRequest.Asset("image", url, ""));
    }
    items.add(new BridgeRequest.Asset("live", "https://v1.douyinvod.com/motion",
        "https://p1.douyinpic.com/original"));
    var request = new BridgeRequest("123456789", "", "", "", "", "", 0L, items);
    assertTrue(BridgeCodec.write(request).length() > 1024 * 1024);
    Parcel parcel = Parcel.obtain();
    var bundle = new Bundle();
    try (SharedMemory encoded = BridgeCodec.putRequest(bundle, request)) {
      assertNotNull(encoded);
      parcel.writeBundle(bundle);
      assertTrue(parcel.dataSize() < 2048);
      parcel.setDataPosition(0);
      var decoded = parcel.readBundle(SharedMemory.class.getClassLoader());
      assertEquals(request, BridgeCodec.readRequest(decoded));
    } finally {
      parcel.recycle();
    }
  }
}
