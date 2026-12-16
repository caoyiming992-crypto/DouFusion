package com.hhst.dydownloader.douyin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class DouyinFirstResultReplayTest {
  private static final String ID = "7714981929652644977";
  private static final String SHORT = "https://v.douyin.com/controlled-work/";
  private static final String DIRECT = "https://www.douyin.com/note/" + ID;
  private static final String DETAIL = """
      {"aweme_detail":{"aweme_id":"7714981929652644977","desc":"fixture","images":[
        {"url_list":["https://p.douyinpic.com/original-still"]},
        {"url_list":["https://p.douyinpic.com/original-live-still"],
         "video":{"play_addr":{"url_list":["https://v.douyinvod.com/original-motion"]}}}
      ]}}
      """;

  @Test public void firstResultReplaysColdAndWarmInputsWithoutChangingMedia() throws Exception {
    for (boolean direct : new boolean[]{false, true}) {
      for (int i = 0; i < 5; i++) {
        var times = new ConcurrentHashMap<String,Long>();
        var count = new AtomicInteger();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
          var request = chain.request();
          String host = request.url().host();
          String path = request.url().encodedPath();
          String stage;
          int delay;
          String body;
          if (host.equals("v.douyin.com")) {
            stage = "redirect"; delay = 270; body = "";
          } else if (path.contains("/device_register/")) {
            stage = "register"; delay = 360;
            body = "{\"device_id_str\":\"12345\",\"install_id_str\":\"56789\"}";
          } else {
            stage = "detail"; delay = 135; body = DETAIL;
          }
          count.incrementAndGet();
          times.put(stage, System.nanoTime());
          try {
            Thread.sleep(delay);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
          }
          var response = new Response.Builder().request(request)
              .protocol(Protocol.HTTP_1_1).code(200).message("Replay")
              .body(ResponseBody.create(body, null));
          if ("redirect".equals(stage)) response.code(302).header("Location", DIRECT);
          return response.build();
        }).build();
        try {
          DouyinMobileClient.resetDeviceCache();
          long start = System.nanoTime();
          AwemeProfile profile =
              new DouyinDownloader(client, "").collectWorkInfo(direct ? DIRECT : SHORT);
          long done = System.nanoTime();
          assertEquals(direct ? 2 : 3, count.get());
          assertEquals(ID, profile.awemeId());
          assertEquals(List.of("https://p.douyinpic.com/original-still",
              "https://v.douyinvod.com/original-motion"), profile.downloadUrls());
          assertEquals("https://p.douyinpic.com/original-live-still", profile.thumbnailUrls().get(1));
          assertEquals(List.of(MediaType.IMAGE, MediaType.VIDEO), profile.imageMediaTypes());
          System.out.printf("FIRST %s cold total=%d redirect=%d registration=%d detail=%d calls=%d%n",
              direct ? "direct" : "short", ms(done-start),
              direct ? -1 : ms(times.get("redirect")-start),
              ms(times.get("register")-start), ms(times.get("detail")-start), count.get());
          times.clear();
          count.set(0);
          start = System.nanoTime();
          assertEquals(profile, new DouyinDownloader(client, "").collectWorkInfo(direct ? DIRECT : SHORT));
          System.out.printf("FIRST %s warm total=%d calls=%d%n",
              direct ? "direct" : "short", ms(System.nanoTime()-start), count.get());
          assertEquals(direct ? 1 : 2, count.get());
          assertTrue(!times.containsKey("register"));
        } finally {
          client.dispatcher().executorService().shutdownNow();
        }
      }
    }
  }

  private static long ms(long nanos) { return nanos / 1_000_000; }
}
