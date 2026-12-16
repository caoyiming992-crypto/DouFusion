package com.hhst.dydownloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.home.HomeCard;
import com.hhst.dydownloader.manager.DownloadTask;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.ResourceItem;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class FailedDownloadDetailsInstrumentedTest {
  @Test public void failedCardCanOpenTheCompleteReason() {
    String tail = "CDN refused the final image with HTTP 410";
    String failure = "Album error\n" + "第 1 张图片校验失败\n".repeat(25) + tail;
    var task = new DownloadTask(new ResourceItem(null, null, 0L, 0, "Fixture", "",
        CardType.ALBUM, 1, 2, false, "", null, "fixture-failed", List.of(), true, "", ""));
    task.setStatus(DownloadTask.Status.FAILED);
    task.setError(failure);
    var card = HomeCard.fromTask(task);
    assertEquals(failure, card.error());
    try (var activity = ActivityScenario.launch(MainActivity.class)) {
      activity.onActivity(main -> {
        var home = (HomeFragment) main.getSupportFragmentManager().findFragmentById(R.id.fragmentContainer);
        home.onCardClick(card);
      });
      var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
      long deadline = SystemClock.elapsedRealtime() + 2500;
      boolean readable = false;
      while (SystemClock.elapsedRealtime() < deadline) {
        var active = automation.getRootInActiveWindow();
        if (active != null && !active.findAccessibilityNodeInfosByText(tail).isEmpty()) {
          readable = true;
          break;
        }
        SystemClock.sleep(40);
      }
      assertTrue("The final, previously truncated failure is present in the dialog", readable);
    }
  }
}
