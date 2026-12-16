package com.hhst.dydownloader.util;

import static org.junit.Assert.*;

import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.squareup.picasso.Picasso;
import com.squareup.picasso.Request;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LocalThumbnailInstrumentedTest {
  @Test public void readsAFrameFromASavedVideoWithoutARemoteCover() throws Exception {
    var instrumentation = InstrumentationRegistry.getInstrumentation();
    var app = instrumentation.getTargetContext();
    var file = File.createTempFile("dfp-thumbnail-", ".mp4", app.getCacheDir());
    try {
      try (var fixture = instrumentation.getContext().getAssets().open("thumbnail-fixture.mp4");
           var output = new FileOutputStream(file)) {
        fixture.transferTo(output);
      }
      var uri = new Uri.Builder().scheme("doufusion-thumbnail").authority("local")
          .appendQueryParameter("reference", file.getAbsolutePath()).build();
      var request = new Request.Builder(uri).build();
      var loader = new MediaThumbnails(app);
      assertTrue(loader.canHandleRequest(request));
      var result = loader.load(request, 0);
      assertEquals(Picasso.LoadedFrom.DISK, result.getLoadedFrom());
      var frame = result.getBitmap();
      assertNotNull(frame);
      assertTrue(frame.getWidth() > 0 && frame.getHeight() > 0);
      frame.recycle();
    } finally {
      file.delete();
    }
  }
}
