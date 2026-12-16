package com.hhst.dydownloader.util;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.os.SystemClock;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.PreviewActivity;
import com.hhst.dydownloader.R;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LocalImageInstrumentedTest {
  @Test public void decodesJpegPngWebpHeicAndAvifByContentWithLegacyNames() throws Exception {
    var instrumentation = InstrumentationRegistry.getInstrumentation();
    var context = instrumentation.getTargetContext();
    for (String type : java.util.List.of("jpg", "png", "webp", "heic", "avif")) {
      File legacy = File.createTempFile("old-image-" + type, ".jpg", context.getCacheDir());
      try (var asset = instrumentation.getContext().getAssets().open("native-image." + type)) {
        Files.copy(asset, legacy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        var image = LocalImage.decode(context, legacy.getPath(), 32);
        assertEquals(type, 32, image.getWidth());
        assertEquals(type, 24, image.getHeight());
        assertTrue(type, Color.blue(image.getPixel(16, 12)) > 150);
        image.recycle();
      } finally {
        legacy.delete();
      }
    }
  }

  @Test public void classicFallbackCanDecodeCompleteImagesAndRejectTruncation() throws Exception {
    var instrumentation = InstrumentationRegistry.getInstrumentation();
    var context = instrumentation.getTargetContext();
    for (String type : java.util.List.of("jpg", "png", "webp")) {
      File file = File.createTempFile("native-fallback-", ".asset", context.getCacheDir());
      try (var asset = instrumentation.getContext().getAssets().open("native-image." + type)) {
        byte[] bytes = asset.readAllBytes();
        Files.write(file.toPath(), bytes);
        try (var input = new java.io.FileInputStream(file)) {
          var result = LocalImage.decodeClassic(input, 32);
          assertNotNull(type, result);
          assertEquals(type, 64, result.details().width());
          assertTrue(type, Color.blue(result.bitmap().getPixel(16, 12)) > 150);
          result.bitmap().recycle();
        }
        Files.write(file.toPath(), Arrays.copyOf(bytes, bytes.length - 2));
        try (var input = new java.io.FileInputStream(file)) {
          assertNull(type, LocalImage.decodeClassic(input, 32));
        }
      } finally {
        file.delete();
      }
    }
  }

  @Test public void imageWithDimensionsButTruncatedPayloadIsRejected() throws Exception {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    File file = new File(context.getCacheDir(), "truncated-preview.png");
    Bitmap bitmap = Bitmap.createBitmap(320, 300, Bitmap.Config.ARGB_8888);
    try {
      int[] colors = new Random(123).ints(320 * 300).map(color -> color | 0xff000000).toArray();
      bitmap.setPixels(colors, 0, 320, 0, 0, 320, 300);
      try (var out = new FileOutputStream(file)) {
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
      }
      byte[] fullImage = Files.readAllBytes(file.toPath());
      assertEquals(320, LocalImage.inspect(ImageDecoder.createSource(file)).width());
      Files.write(file.toPath(), Arrays.copyOf(fullImage, fullImage.length / 3));
      var bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getPath(), bounds);
      assertEquals("The old acceptance check only needed the header dimensions", 320, bounds.outWidth);
      assertThrows(IOException.class, () -> LocalImage.inspect(ImageDecoder.createSource(file)));
    } finally {
      bitmap.recycle();
      file.delete();
    }
  }

  @Test public void previewDecodesActualPhotoAndShowsMessageForMissingFile() throws Exception {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var file = File.createTempFile("valid-preview-", ".png", context.getCacheDir());
    var sample = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
    try {
      sample.eraseColor(Color.BLUE);
      try (var output = new FileOutputStream(file)) {
        assertTrue(sample.compress(Bitmap.CompressFormat.PNG, 100, output));
      }
      var decoded = MediaThumbnails.localPreview(file.getPath(), 160).get();
      assertEquals(160, decoded.getWidth());
      assertEquals(Color.BLUE, decoded.getPixel(80, 60));
      var intent = new Intent(context, PreviewActivity.class)
          .putExtra(PreviewActivity.EXTRA_TYPE, "image")
          .putExtra(PreviewActivity.EXTRA_SOURCE, file.getPath() + "-missing");
      try (var activity = ActivityScenario.<PreviewActivity>launch(intent)) {
        var visible = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 2500;
        while (!visible.get() && SystemClock.elapsedRealtime() < deadline) {
          activity.onActivity(view -> {
            android.widget.TextView message = view.findViewById(R.id.previewPageImageError);
            visible.set(message != null && message.getVisibility() == View.VISIBLE
                && view.getString(R.string.dfp_preview_missing).contentEquals(message.getText()));
          });
          if (!visible.get()) SystemClock.sleep(25);
        }
        assertTrue("Missing files report the failure inside the preview", visible.get());
      }
    } finally {
      sample.recycle();
      file.delete();
    }
  }
}
