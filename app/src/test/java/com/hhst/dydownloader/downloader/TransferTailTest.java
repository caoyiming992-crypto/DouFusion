package com.hhst.dydownloader.downloader;

import static com.hhst.dydownloader.downloader.HttpDownloader.ExpectedContent.*;
import static org.junit.Assert.*;

import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class TransferTailTest {
  @Rule public final TemporaryFolder folder = new TemporaryFolder();
  private static final String URL = "https://fixture.invalid/object";
  private final byte[] video = new byte[(384 << 10) + 77];
  private final AtomicInteger eof = new AtomicInteger();
  private final AtomicInteger read = new AtomicInteger();
  private final AtomicInteger staged = new AtomicInteger();
  private final AtomicInteger signatures = new AtomicInteger();
  private int cut = -1;
  private boolean truncate = false;
  private int firstSignatureAt = -1;

  public TransferTailTest() {
    new java.util.Random(11).nextBytes(video);
    byte[] head = {0,0,0,20,'f','t','y','p','i','s','o','m',0,0,0,0,'m','p','4','2'};
    System.arraycopy(head, 0, video, 0, head.length);
  }

  // Replaces newCall itself. No network stack, DNS, proxy or sockets.
  private OkHttpClient fixture(byte[] bytes, int declared) {
    return new OkHttpClient() {
      @Override public Call newCall(Request req) {
        return new Call() {
          boolean cancelled;
          @Override public Request request() { return req; }
          @Override public void cancel() { cancelled = true; }
          @Override public boolean isCanceled() { return cancelled; }
          @Override public boolean isExecuted() { return true; }
          @Override public okio.Timeout timeout() { return okio.Timeout.NONE; }
          @Override public Call clone() { throw new AssertionError(); }
          @Override public void enqueue(Callback cb) { throw new AssertionError(); }
          @Override public Response execute() {
            String raw = req.header("Range");
            int off = raw == null ? 0 : Integer.parseInt(raw.substring(6,raw.length()-1));
            int end = cut > 0 && raw == null ? cut : bytes.length;
            var buf = new okio.Buffer().write(bytes,off,end-off);
            var src = okio.Okio.buffer(new okio.ForwardingSource(buf) {
              @Override public long read(okio.Buffer target, long len) throws IOException {
                long n = super.read(target,len);
                if(n<0) {
                  eof.incrementAndGet();
                  if(truncate && raw==null) throw new EOFException();
                } else read.addAndGet((int)n);
                return n;
              }
            });
            var b = new Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(raw==null?200:206).message("fixture")
                .header("Accept-Ranges","bytes").header("ETag","\"same\"")
                .body(ResponseBody.create(src,null,declared<0?-1:declared-off));
            if (raw != null) b.header("Content-Range","bytes "+off+"-"+(declared-1)+"/"+declared);
            return b.build();
          }
        };
      }
    };
  }

  private final HttpDownloader.ProgressCallback callback = new HttpDownloader.ProgressCallback() {
    @Override public void onProgress(int p,long n,long total){}
    @Override public void onSignature(byte[] prefix) {
      assertArrayEquals(Arrays.copyOf(video,16384),prefix);
      if (signatures.getAndIncrement()==0) firstSignatureAt = read.get();
    }
    @Override public void onStaged(File file) { staged.incrementAndGet(); }
  };

  @Test public void knownAndUnknownLengthStopAtFirstEofRegardlessOfBlockBoundary() throws Exception {
    for(int size : new int[]{32,96,97,96+32768,96+32769,96+98304,96+98305,268287}) {
      byte[] jpg = new byte[size]; jpg[0] = jpg[2] = -1; jpg[1] = -40;
      for (int length : new int[]{size,-1}) {
        eof.set(0);
        var file = folder.newFile();
        new HttpDownloader(fixture(jpg,length),null).download(URL,file,null,IMAGE);
        assertArrayEquals(jpg,Files.readAllBytes(file.toPath()));
        assertEquals("size="+size+", length="+length,1,eof.get());
      }
    }
  }

  @Test public void exactDeclaredLengthStillChecksForTrailingBytes() throws Exception {
    for (int size : new int[]{32,96,97,96+32768,96+32769,96+98304,96+98305,268287}) {
      byte[] jpg = new byte[size+1]; jpg[0] = jpg[2] = -1; jpg[1] = -40;
      var file = folder.newFile();
      Files.write(file.toPath(),new byte[]{2,3});
      assertThrows(IOException.class, () -> new HttpDownloader(fixture(jpg,size),null)
          .download(URL,file,null,IMAGE));
      assertArrayEquals(new byte[]{2,3},Files.readAllBytes(file.toPath()));
    }
  }

  @Test public void cancelWithBufferedBytesDoesNotReadNextBlockOrReplaceOutput() throws Exception {
    var file = folder.newFile();
    Files.write(file.toPath(),new byte[]{3,4});
    var client = new HttpDownloader(fixture(video,video.length),null);
    assertThrows(InterruptedIOException.class, ()->client.downloadResumable(URL,file,
        (p,n,total)->{ if (n==16384) client.cancel(); }, PLAYABLE_VIDEO));
    assertArrayEquals(new byte[]{3,4},Files.readAllBytes(file.toPath()));
    assertEquals(16384,read.get());
    assertEquals(16384,new File(file+".part").length());
  }

  @Test public void cancelDuringLastProgressMustNotCommitOrReplaceTheOldFile() throws Exception {
    var file = folder.newFile();
    Files.write(file.toPath(),new byte[]{3,4});
    var client = new HttpDownloader(fixture(video,video.length),null);
    assertThrows(InterruptedIOException.class, ()->client.downloadResumable(URL,file,
        new HttpDownloader.ProgressCallback() {
          @Override public void onProgress(int p,long n,long total) {
            if (p==99) client.cancel();
            if (p==100) fail("cancelled stream reported a successful commit");
          }
          @Override public void onStaged(File file) { fail("cancelled stream staged"); }
        }, PLAYABLE_VIDEO));
    assertArrayEquals(new byte[]{3,4},Files.readAllBytes(file.toPath()));
    assertEquals(video.length,read.get());
  }

  @Test public void resumedResponseMustAlsoRejectExtraBytesWithoutReplacingOldOutput() throws Exception {
    cut = 8192; truncate = true;
    var file = folder.newFile();
    Files.write(file.toPath(),new byte[]{7});
    var client = new HttpDownloader(fixture(video,video.length-1),null);
    var error = assertThrows(IOException.class, ()->client.downloadResumable(URL,file,callback,PLAYABLE_VIDEO));
    assertTrue(error.getMessage(),error.getMessage().contains("exceeds declared length"));
    assertArrayEquals(new byte[]{7},Files.readAllBytes(file.toPath()));
    assertEquals(0,staged.get());
  }

  @Test public void missingPartOfResumedSignaturePreservesPrefixAndRetriesOnlySuffix() throws Exception {
    cut = 2; truncate = true;
    var file = folder.newFile();
    var client = new HttpDownloader(fixture(Arrays.copyOf(video,101),video.length),null);
    assertThrows(IOException.class, ()->client.downloadResumable(URL,file,callback,PLAYABLE_VIDEO));
    assertEquals(0,staged.get());
    assertEquals(0,signatures.get());
    var part = new File(file+".part");
    assertArrayEquals(Arrays.copyOf(video,2),Files.readAllBytes(part.toPath()));
    int n=read.get();
    new HttpDownloader(fixture(video,video.length),null).downloadResumable(URL,file,callback,PLAYABLE_VIDEO);
    assertArrayEquals(video,Files.readAllBytes(file.toPath()));
    assertEquals(video.length-2,read.get()-n);
    assertEquals(1,signatures.get());
    assertEquals(1,staged.get());
    assertFalse(part.exists());
    assertFalse(new File(file+".resume").exists());
  }

  private File checkpoint() throws Exception {
    var file = folder.newFile();
    var client = new HttpDownloader(fixture(video,video.length),null);
    assertThrows(CancellationException.class, ()->client.downloadResumable(URL,file,
        (p,n,total)->{ if(n>0) throw new CancellationException(); }, PLAYABLE_VIDEO));
    assertEquals(16384,new File(file+".part").length());
    read.set(0);
    return file;
  }

  @Test public void recoveredJobOffersExistingSignatureBeforeReadingTail() throws Exception {
    var file = checkpoint();
    new HttpDownloader(fixture(video,video.length),null).downloadResumable(URL,file,callback,PLAYABLE_VIDEO);
    assertEquals(1,signatures.get());
    assertEquals(0,firstSignatureAt);
    assertEquals(1,staged.get());
    assertArrayEquals(video,Files.readAllBytes(file.toPath()));
  }

  @Test public void invalidRecoveredHeaderGetsExactlyOneCompleteReplacement() throws Exception {
    var file = checkpoint();
    Files.write(new File(file+".part").toPath(),new byte[16384]);
    new HttpDownloader(fixture(video,video.length),null).downloadResumable(URL,file,callback,PLAYABLE_VIDEO);
    assertEquals(video.length,read.get());
    assertEquals(1,signatures.get());
    assertEquals(1,staged.get());
    assertArrayEquals(video,Files.readAllBytes(file.toPath()));
  }

  @Test public void sameSessionResumeOffersExactlyOneSignatureEvenForShortPrefix() throws Exception {
    for(int limit:new int[]{1,8192,16384,37000}) {
      signatures.set(0); read.set(0); staged.set(0);
      cut = limit; truncate = true;
      var file = folder.newFile();
      new HttpDownloader(fixture(video,video.length),null).downloadResumable(URL,file,callback,PLAYABLE_VIDEO);
      assertEquals("cut="+cut,1,signatures.get());
      assertTrue(firstSignatureAt<=24576);
      assertEquals(1,staged.get());
      assertArrayEquals(video,Files.readAllBytes(file.toPath()));
    }
  }

  @Test public void splitBvc2SignatureMustFailBeforeReadingTheMedia() throws Exception {
    byte[] config = {0,0,0,12,'b','v','2','C',1,0,0,0};
    System.arraycopy(config,0,video,8187,config.length);
    cut=8192; truncate=true;
    var file = folder.newFile();
    var error = assertThrows(IOException.class, () -> new HttpDownloader(fixture(video,video.length),null)
        .downloadResumable(URL,file,callback,PLAYABLE_VIDEO));
    assertTrue(error.toString(),error.getMessage().contains("BVC2"));
    assertEquals(0,staged.get());
    assertFalse(new File(file+".part").exists());
    assertFalse(new File(file+".resume").exists());
    assertTrue("received "+read.get(),read.get()<=24576);
  }
}
