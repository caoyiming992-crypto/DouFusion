package com.hhst.dydownloader.manager;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.SystemClock;
import android.security.NetworkSecurityPolicy;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.hhst.dydownloader.MainActivity;
import com.hhst.dydownloader.db.AppDatabase;
import com.hhst.dydownloader.db.ResourceEntity;
import com.hhst.dydownloader.fusion.BridgeSettings;
import com.hhst.dydownloader.model.CardType;
import com.hhst.dydownloader.model.Platform;
import com.hhst.dydownloader.model.ResourceItem;
import com.hhst.dydownloader.util.StorageReferenceUtils;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class DownloadTransferInstrumentedTest {
  @Test public void hookPhotoUsesVerifiedMirrorAfterAnUnreadablePrimary() throws Exception {
    var instrumentation = InstrumentationRegistry.getInstrumentation();
    Context context = instrumentation.getTargetContext();
    byte[] good;
    byte[] broken;
    try (var valid = instrumentation.getContext().getAssets().open("native-image.jpg");
         var truncated = instrumentation.getContext().getAssets().open("native-image.png")) {
      good = valid.readAllBytes();
      broken = Arrays.copyOf(truncated.readAllBytes(), 40);
    }
    String primary = "https://p1.douyinpic.com/original.jpg";
    String mirror = "https://p2.douyinpic.com/original.jpg";
    var calls = new CopyOnWriteArrayList<String>();
    var http = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
      var request = chain.request();
      String url = request.url().toString();
      calls.add(url);
      if (!primary.equals(url) && !mirror.equals(url)) throw new IOException("Unexpected fixture request");
      boolean first = primary.equals(url);
      var mime = okhttp3.MediaType.get(first ? "image/png" : "image/jpeg");
      return new okhttp3.Response.Builder().request(request).code(200).message("OK")
          .protocol(okhttp3.Protocol.HTTP_1_1)
          .header("Content-Type", mime.toString())
          .body(okhttp3.ResponseBody.create(first ? broken : good, mime)).build();
    }).build();
    DownloadQueue.init(context);
    var manager = DownloadManager.getInstance();
    var client = DownloadManager.class.getDeclaredField("hookClient");
    client.setAccessible(true);
    var original = client.get(manager);
    client.set(manager, http);
    String key = String.valueOf(System.currentTimeMillis());
    var request = new com.hhst.dydownloader.fusion.BridgeRequest(key, "", "", "", "", "fixture", 0L,
        List.of(new com.hhst.dydownloader.fusion.BridgeRequest.Asset(
            "image", primary, "", List.of(), List.of(mirror))));
    var done = new ArrayBlockingQueue<DownloadTask>(1);
    DownloadQueue.Listener listener = tasks -> tasks.stream()
        .filter(task -> task.getResourceKey().equals("DOUYIN:" + key)
            && (task.getStatus() == DownloadTask.Status.COMPLETED
                || task.getStatus() == DownloadTask.Status.FAILED))
        .findFirst().ifPresent(done::offer);
    var dao = AppDatabase.getDatabase(context).resourceDao();
    DownloadQueue.addListener(listener);
    try (var activity = ActivityScenario.launch(MainActivity.class)) {
      assertTrue(DownloadQueue.addHook(context, request, 0, 0, 0));
      activity.onActivity(host -> com.hhst.dydownloader.fusion.DownloadService.startFromApp(host));
      var result = done.poll(12, TimeUnit.SECONDS);
      assertNotNull(result);
      assertEquals(result.getError(), DownloadTask.Status.COMPLETED, result.getStatus());
      var root = dao.getBySourceKey(Platform.DOUYIN, key);
      assertNotNull(root);
      assertEquals(1, dao.getByParentId(root.id).size());
      assertBytes(context, root, good);
      assertEquals(List.of(primary, mirror), calls);
    } finally {
      client.set(manager, original);
      DownloadQueue.removeListener(listener);
      DownloadQueue.removeTasksByExactResourceKeys(Set.of("DOUYIN:" + key));
      var root = dao.getBySourceKey(Platform.DOUYIN, key);
      if (root != null) {
        StorageReferenceUtils.delete(context, root.downloadPath);
        dao.deleteByParentId(root.id);
        dao.deleteById(root.id);
      }
    }
  }

  @Test public void declaredPngDoesNotOverrideJpegOrLeakAPendingRow() throws Exception {
    var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    assertTrue(context.getPackageName().endsWith(".dfai01lab"));
    var resolver = context.getContentResolver();
    var uri = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    var args = new android.os.Bundle();
    args.putInt(android.provider.MediaStore.QUERY_ARG_MATCH_PENDING, android.provider.MediaStore.MATCH_ONLY);
    args.putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "owner_package_name=?");
    args.putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[]{context.getPackageName()});
    int prior;
    try(var rows = resolver.query(uri,new String[]{"_id"},args,null)){prior=rows.getCount();}
    try (var network = new TestServer(null, 30); var activity = ActivityScenario.launch(MainActivity.class)) {
      runDownload(activity, context, network, "wrongExtension");
      assertEquals(1,network.hits("/declared.png"));
      try(var rows = resolver.query(uri,new String[]{"_id"},args,null)){assertEquals(prior,rows.getCount());}
      var dao = AppDatabase.getDatabase(context).resourceDao();
      var child = dao.getByParentId(downloadedRoot).get(0);
      assertEquals("image/jpeg",resolver.getType(android.net.Uri.parse(child.downloadPath)));
      StorageReferenceUtils.delete(context,child.downloadPath);
      dao.deleteWork(downloadedRoot);
    }
  }

  @Test public void mixedAlbumStartsBothLivePartsAndSavesOriginalsInOrder() throws Exception {
    assumeTrue(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("127.0.0.1"));
    var livePair = new CountDownLatch(2);
    try (var network = new TestServer(livePair, 0);
         var activity = ActivityScenario.launch(MainActivity.class)) {
      Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
      var prefs = BridgeSettings.prefs(context);
      prefs.edit().putInt("concurrency", 4).putBoolean("motion_photo", true).apply();
      runDownload(activity, context, network, "mixed");
      assertEquals(0, livePair.getCount());
    }
  }

  @Test public void retriesOnlyFailedSlideAndStoresCompleteAlbum() throws Exception {
    assumeTrue(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("127.0.0.1"));
    try (var server = new TestServer(null, 0);
         var activity = ActivityScenario.launch(MainActivity.class)) {
      Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
      String key = "dfp-recover-" + UUID.randomUUID();
      ResourceItem item = new ResourceItem(Platform.DOUYIN, null, 0L, 0, "recovery", "",
          CardType.ALBUM, System.currentTimeMillis(), 2, false, "", null, key,
          List.of(server.url("/photo.jpg"), server.url("/retry.jpg")),
          true, "", "DFP Transfer Test");
      var responses = new LinkedBlockingQueue<DownloadTask>();
      DownloadQueue.Listener listener = tasks -> tasks.stream()
          .filter(task -> item.key().equals(task.getResourceKey())
              && (task.getStatus() == DownloadTask.Status.COMPLETED
              || task.getStatus() == DownloadTask.Status.FAILED))
          .findFirst().ifPresent(responses::offer);
      DownloadQueue.addListener(listener);
      var dao = AppDatabase.getDatabase(context).resourceDao();
      try {
        activity.onActivity(host -> assertEquals(1, DownloadQueue.addAll(List.of(item))));
        var failure = responses.poll(12, TimeUnit.SECONDS);
        assertNotNull(failure);
        assertEquals(DownloadTask.Status.FAILED, failure.getStatus());
        assertTrue(failure.getError().contains("图集第 2"));
        assertNull("A partial album must not be recorded as complete", dao.getBySourceKey(Platform.DOUYIN, key));
        assertEquals(1, server.hits("/photo.jpg"));

        server.retryAllowed = true;
        activity.onActivity(host -> DownloadQueue.retryTaskFor(item));
        DownloadTask result;
        do {
          result = responses.poll(12, TimeUnit.SECONDS);
          assertNotNull(result);
        } while (result.getRetries() == 0 && result.getStatus() == DownloadTask.Status.FAILED);
        assertEquals(result.getError(), DownloadTask.Status.COMPLETED, result.getStatus());
        assertEquals("Completed slide must not be downloaded twice", 1, server.hits("/photo.jpg"));
        assertEquals(2, server.hits("/retry.jpg"));
        var root = dao.getBySourceKey(Platform.DOUYIN, key);
        assertEquals(2, dao.getByParentId(root.id).size());
      } finally {
        DownloadQueue.removeListener(listener);
        DownloadQueue.removeTasksByExactResourceKeys(Set.of(item.key()));
        var root = dao.getBySourceKey(Platform.DOUYIN, key);
        if (root != null) {
          for (var child : dao.getByParentId(root.id)) StorageReferenceUtils.delete(context, child.downloadPath);
          dao.deleteByParentId(root.id);
          dao.deleteById(root.id);
        }
      }
    }
  }

  // Keep roots alive until after the sample set. Deleting them on completion cascades the
  // analysis state away before JobScheduler can observe it.
  private long downloadedRoot;
  private final java.util.ArrayList<String> savedKeys=new java.util.ArrayList<>();
  @Test public void savesTwoPhotosMixedAlbumAndVideoThroughTheQueue() throws Exception {
    assumeTrue(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("127.0.0.1"));
    boolean benchmark = "true".equals(InstrumentationRegistry.getArguments().getString("dfp_benchmark"));
    boolean focus = benchmark && "mixed".equals(InstrumentationRegistry.getArguments().getString("dfai_focus"));
    int runs = focus ? 11 : benchmark ? 6 : 1;
    try (var network = new TestServer(null, 120);
         var activity = ActivityScenario.launch(MainActivity.class)) {
      Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
      BridgeSettings.prefs(context).edit().putInt("concurrency", 4).putBoolean("motion_photo", true).apply();
      List<String> modes = focus ? List.of("mixed") : benchmark
          ? List.of("single", "photos", "many", "live", "mixed", "video", "direct", "large", "commentPhoto", "commentVideo")
          : List.of("photos", "mixed", "video");
      var arg=InstrumentationRegistry.getArguments();
      String load=arg.getString("load","off");
      if (!load.equals("off")) com.hhst.dydownloader.library.Load231.start(context,load);
      try {
      for (String mode : modes) {
        if (arg.getString("only","").isEmpty() || arg.getString("only").equals(mode))
          measure(activity, context, network, mode, mode, benchmark&&mode.equals("live")?11:runs);
      }
      if(!load.equals("off"))com.hhst.dydownloader.library.Load231.end(context);
      } finally {
        var dao=AppDatabase.getDatabase(context).resourceDao();
        for (String key:savedKeys){
          var root=dao.getBySourceKey(Platform.DOUYIN,key);
          if(root==null)continue;
          for(var child:dao.getByParentId(root.id)){
            StorageReferenceUtils.delete(context,child.downloadPath);
            dao.deleteById(child.id);
          }
          StorageReferenceUtils.delete(context,root.downloadPath);
          dao.deleteById(root.id);
        }
      }
      if (benchmark && "true".equals(InstrumentationRegistry.getArguments().getString("dfp_concurrency"))) {
        for (int workers : new int[]{1, 2, 4, 6}) {
          BridgeSettings.prefs(context).edit().putInt("concurrency", workers).apply();
          measure(activity, context, network, "many", "many_workers_" + workers, runs);
        }
        BridgeSettings.prefs(context).edit().putInt("concurrency", 4).apply();
      }
    }
  }

  private void measure(ActivityScenario<MainActivity> activity, Context context, TestServer server,
      String mode, String label, int runs) throws Exception {
    var samples = new long[runs];
    for (int i = 0; i < runs; i++) {
      samples[i] = runDownload(activity, context, server, mode);
      if(runs>1)com.hhst.dydownloader.library.Load231.gap(i,downloadedRoot);
    }
    if(runs == 11) System.out.println("DFP_FIRST "+label+" "+samples[0]);
    long[] recorded = runs == 1 ? samples : Arrays.copyOfRange(samples, 1, runs);
    System.out.println("DF231_RAW "+label+" "+Arrays.toString(samples));
    Arrays.sort(recorded);
    System.out.println("DFP_TRANSFER " + label + " median_ms=" + recorded[recorded.length / 2]
        + " samples=" + Arrays.toString(recorded));
    String phases = BridgeSettings.prefs(context).getString("last_download_timing", "");
    if (!phases.isEmpty()) System.out.println("DFP_PHASES " + label + " " + phases.replace('\n', ' '));
  }

  private long runDownload(ActivityScenario<MainActivity> activity, Context context,
      TestServer server, String mode) throws Exception {
    String key = "dfp-transfer-" + (mode.startsWith("comment")?":comment:":"") + UUID.randomUUID();
    String photo = server.url("/photo.jpg");
    String still = server.url("/still.jpg");
    String motion = server.url("/motion.mp4");
    String video = server.url("/video.mp4");
    String unavailable = server.url("/unavailable.mp4");
    List<String> urls = switch (mode) {
      case "single", "commentPhoto" -> List.of(photo);
      case "wrongExtension" -> List.of(server.url("/declared.png"));
      case "commentVideo","direct" -> List.of(video);
      case "photos" -> List.of(photo, still);
      case "many" -> java.util.stream.IntStream.range(0, 8)
          .mapToObj(i -> server.url("/photo-" + i + ".jpg")).toList();
      case "mixed" -> List.of(photo, motion);
      case "live" -> List.of(motion, server.url("/live2.mp4"));
      case "large" -> List.of(server.url("/large.mp4"));
      default -> List.of(unavailable, unavailable, video);
    };
    int expectedFailures = server.unavailableRequests;
    boolean imagePost = !mode.equals("direct") && !mode.equals("commentVideo") && !mode.equals("video") && !mode.equals("large");
    var firstLive = new ResourceItem(Platform.DOUYIN, null, 0L, 0, "", "",
        CardType.VIDEO, 0L, 1, true, server.url("/still1.jpg"), null, key + "#live:1", List.of(urls.get(0)),
        true, "", "");
    var liveChild = new ResourceItem(Platform.DOUYIN, null, 0L, 0, "", "",
        CardType.VIDEO, 0L, 1, true, still, null, key + "#live:2",
        urls.size() > 1 ? List.of(urls.get(1)) : List.of(),
        true, "", "");
    ResourceItem item = new ResourceItem(Platform.DOUYIN, null, 0L, 0, mode, "",
        imagePost ? CardType.ALBUM : CardType.VIDEO, System.currentTimeMillis(), urls.size(),
        false, "", mode.equals("mixed") ? List.of(liveChild) :
            mode.equals("live") ? List.of(firstLive, liveChild) : null,
        key, urls, imagePost, "", "DFP Transfer Test");
    var finished = new ArrayBlockingQueue<DownloadTask>(1);
    DownloadQueue.Listener listener = tasks -> {
      for (DownloadTask task : tasks) {
        if (item.key().equals(task.getResourceKey())
            && (task.getStatus() == DownloadTask.Status.COMPLETED
            || task.getStatus() == DownloadTask.Status.FAILED)) finished.offer(task);
      }
    };
    var dao = AppDatabase.getDatabase(context).resourceDao();
    DownloadQueue.addListener(listener);
    try {
      long start = SystemClock.elapsedRealtime();
      com.hhst.dydownloader.library.Load231.submitted(start);
      activity.onActivity(host -> assertEquals(1, DownloadQueue.addAll(List.of(item))));
      var task = finished.poll(15, TimeUnit.SECONDS);
      long elapsed = SystemClock.elapsedRealtime() - start;
      assertNotNull("foreground download completed or reported an error", task);
      assertEquals(task.getError(), DownloadTask.Status.COMPLETED, task.getStatus());
      var savedTask = AppDatabase.getDatabase(context).downloadTaskDao().getAll().stream()
          .filter(saved -> task.getKey().equals(saved.taskKey)).findFirst().orElseThrow();
      assertEquals("COMPLETED", savedTask.status);
      var root = dao.getBySourceKey(Platform.DOUYIN, key);
      assertNotNull(root);
      var children = dao.getByParentId(root.id);
      if (imagePost) {
        switch (mode) {
          case "single","commentPhoto","wrongExtension", "photos", "many" -> {
            assertEquals(urls.size(), children.size());
            assertBytes(context, children.get(0), server.photo);
            if (mode.equals("photos")) assertBytes(context, children.get(1), server.still);
          }
          case "mixed" -> {
            assertEquals(4, children.size());
            assertBytes(context, children.get(0), server.photo);
            assertTrue(children.get(1).sourceKey.contains("#live:2"));
            assertTrue(children.stream().anyMatch(c -> bytesMatch(context, c, server.still)));
            assertTrue(children.stream().anyMatch(c -> bytesMatch(context, c, server.video)));
          }
          case "live" -> {
            assertEquals(6, children.size());
            assertTrue(children.stream().anyMatch(c -> c.sourceKey.endsWith("#live:1")));
            assertTrue(children.stream().anyMatch(c -> c.sourceKey.endsWith("#live:2")));
            assertBytes(context, children.stream().filter(c -> c.sourceKey.endsWith("#still-original:1"))
                .findFirst().orElseThrow(), server.firstStill);
            assertBytes(context, children.stream().filter(c -> c.sourceKey.endsWith("#still-original:2"))
                .findFirst().orElseThrow(), server.still);
            for (int i = 1; i <= 2; i++) {
              String original = "#motion-original:" + i;
              assertBytes(context, children.stream().filter(c -> c.sourceKey.endsWith(original))
                  .findFirst().orElseThrow(), server.video);
            }
          }
        }
      } else {
        assertBytes(context, root, mode.equals("large") ? server.large : server.video);
        assertTrue(root.width > 0 && root.height > 0);
        if (mode.equals("video")) {
          int failedGets = server.unavailableRequests - expectedFailures;
          System.out.println("DFP_TRANSFER video unavailable_gets=" + failedGets);
          if (!"true".equals(InstrumentationRegistry.getArguments().getString("dfp_benchmark"))) {
            assertEquals("The same unavailable URL should only be tried once", 1, failedGets);
          }
        }
      }
      downloadedRoot=root.id;
      return elapsed;
    } finally {
      DownloadQueue.removeListener(listener);
      DownloadQueue.removeTasksByExactResourceKeys(Set.of(item.key()));
      savedKeys.add(key);
    }
  }

  private static boolean bytesMatch(Context context, ResourceEntity item, byte[] expected) {
    try {
      assertBytes(context, item, expected);
      return true;
    } catch (AssertionError | IOException failure) {
      return false;
    }
  }

  private static void assertBytes(Context context, ResourceEntity item, byte[] expected)
      throws IOException {
    try (var in = context.getContentResolver().openInputStream(
        StorageReferenceUtils.parseReference(item.downloadPath))) {
      assertNotNull(in);
      assertArrayEquals(expected, in.readAllBytes());
    }
  }

  private static final class TestServer implements AutoCloseable {
    final byte[] photo = jpeg(Color.BLUE);
    final byte[] still = jpeg(Color.GREEN);
    final byte[] firstStill = jpeg(Color.RED);
    final byte[] video;
    final byte[] large;
    final ServerSocket server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
    final ExecutorService accept = Executors.newSingleThreadExecutor();
    final ExecutorService replies = Executors.newFixedThreadPool(6);
    volatile int unavailableRequests;
    volatile boolean retryAllowed;
    final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> requestCounts =
        new ConcurrentHashMap<>();

    TestServer(CountDownLatch livePair, int delayMs) throws IOException {
      try (var asset = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
          .open("ai-motion-fixture.mp4")) {
        video = asset.readAllBytes();
      }
      int boxSize = 24 * 1024 * 1024;
      large = Arrays.copyOf(video, video.length + boxSize);
      java.nio.ByteBuffer.wrap(large, video.length, 8).putInt(boxSize).putInt(0x66726565);
      accept.execute(() -> {
        try {
          while (!server.isClosed()) {
            Socket connection = server.accept();
            replies.execute(() -> reply(connection, livePair, delayMs));
          }
        } catch (IOException stopped) {
          if (!server.isClosed()) throw new UncheckedIOException(stopped);
        }
      });
    }

    String url(String path) { return "http://127.0.0.1:" + server.getLocalPort() + path; }

    int hits(String path) {
      var count = requestCounts.get(path);
      return count == null ? 0 : count.get();
    }

    void reply(Socket socket, CountDownLatch livePair, int delayMs) {
      try (socket) {
        var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        String path = in.readLine().split(" ")[1];
        for (String line; (line = in.readLine()) != null && !line.isEmpty();) {}
        requestCounts.computeIfAbsent(path, ignored -> new java.util.concurrent.atomic.AtomicInteger())
            .incrementAndGet();
        boolean unavailable = path.equals("/unavailable.mp4");
        if (unavailable) unavailableRequests++;
        boolean bad = unavailable || (path.equals("/retry.jpg") && !retryAllowed);
        boolean movie = path.endsWith(".mp4");
        boolean ready = true;
        if (livePair != null && (path.equals("/still.jpg") || path.equals("/motion.mp4"))) {
          livePair.countDown();
          ready = livePair.await(1, TimeUnit.SECONDS);
        }
        if (delayMs > 0) Thread.sleep(bad ? 350 : delayMs);
        byte[] bytes = bad || !ready ? new byte[0]
            : path.equals("/large.mp4") ? large : movie ? video
            : path.equals("/still1.jpg") ? firstStill : path.startsWith("/still") ? still : photo;
        String code = bad ? "404 Not Found" : ready ? "200 OK" : "503 Service Unavailable";
        String headers = "HTTP/1.1 " + code + "\r\nContent-Length: " + bytes.length
            + "\r\nContent-Type: " + (movie ? "video/mp4" : "image/jpeg")
            + "\r\nConnection: close\r\n\r\n";
        socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().write(bytes);
      } catch (IOException | InterruptedException unavailable) {
        // The application can close another part after a known failure.
      }
    }

    private static byte[] jpeg(int color) {
      var image = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888);
      image.eraseColor(color);
      var mark=new android.graphics.Paint();mark.setColor(Color.WHITE);
      new android.graphics.Canvas(image).drawRect(20,20,50,92,mark);
      var output = new ByteArrayOutputStream();
      image.compress(Bitmap.CompressFormat.JPEG, 95, output);
      image.recycle();
      return output.toByteArray();
    }

    @Override public void close() throws IOException {
      server.close();
      accept.shutdownNow();
      replies.shutdownNow();
    }
  }
}


