package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;

import android.content.ContentValues;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class DownloadStagingInstrumentedTest {
  @Test public void interruptedPublicationPrunesOnlyUncommittedReferences() throws Exception {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    var dao = AppDatabase.getDatabase(context).resourceDao();
    String key = "dfp-staging-" + UUID.randomUUID();
    var staging = new DownloadStaging(context, key);
    Uri uncommitted = createMedia(context, key + "-orphan.jpg");
    Uri committed = createMedia(context, key + "-saved.jpg");
    Uri recycled = createMedia(context, key + "-different.jpg");
    var item = new ResourceEntity(Platform.DOUYIN, 0L, 0, key, CardType.PHOTO, 1L, 1, true);
    item.downloadPath = committed.toString();
    item.sourceKey = key;
    long id = dao.insert(item);
    try {
      assertTrue(StorageReferenceUtils.exists(context, uncommitted.toString()));
      assertTrue(StorageReferenceUtils.exists(context, committed.toString()));
      assertTrue(dao.hasDownloadReference(committed.toString()));
      var timings = new DownloadTimings(new DownloadTask(item.toResourceItem()), 0L);
      staging.recordPublication(uncommitted.toString(), key + "-orphan.jpg", timings);
      staging.recordPublication(committed.toString(), key + "-saved.jpg", timings);
      staging.recordPublication(recycled.toString(), key + "-previous.jpg", timings);
      DownloadStaging.prune(context, dao, Set.of(key));
      assertFalse(StorageReferenceUtils.exists(context, uncommitted.toString()));
      assertTrue(StorageReferenceUtils.exists(context, recycled.toString()));
      assertTrue(StorageReferenceUtils.exists(context, committed.toString()));
    } finally {
      dao.deleteById(id);
      StorageReferenceUtils.delete(context, committed.toString());
      StorageReferenceUtils.delete(context, uncommitted.toString());
      StorageReferenceUtils.delete(context, recycled.toString());
      staging.remove();
    }
  }

  private static Uri createMedia(android.content.Context context, String name) throws Exception {
    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
    values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
    Uri uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    assertNotNull(uri);
    try (var sample = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("native-image.jpg");
         var output = context.getContentResolver().openOutputStream(uri, "w")) {
      assertNotNull(output);
      output.write(sample.readAllBytes());
    }
    values.clear();
    values.put(MediaStore.MediaColumns.IS_PENDING, 0);
    assertEquals(1, context.getContentResolver().update(uri, values, null, null));
    return uri;
  }
}
