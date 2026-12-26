package com.hhst.dydownloader.util;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Size;
import android.widget.ImageView;
import com.hhst.dydownloader.R;
import com.squareup.picasso.Callback;
import com.squareup.picasso.Picasso;
import com.squareup.picasso.Request;
import com.squareup.picasso.RequestHandler;
import com.squareup.picasso.Transformation;
import java.io.IOException;
import com.squareup.picasso.RequestCreator;

/** Reuses Picasso's background workers, target cancellation, and thumbnail cache. */
public final class MediaThumbnails extends RequestHandler {
  private static final String SCHEME = "doufusion-thumbnail";
  private static final Size SIZE = new Size(384, 512);
  private final Context context;

  public MediaThumbnails(Context context) { this.context = context.getApplicationContext(); }

  // A thumbnail may be the first request, before any native activity was created.
  // Register the local URI handler before Picasso.get() can claim the singleton.
  private static Picasso images() {
    com.hhst.dydownloader.DYDownloaderApp.getInstance().ensurePicasso();
    return Picasso.get();
  }

  public static void bind(ImageView view, String local, String remote, Transformation effect) {
    if (local == null || local.isBlank() || StorageReferenceUtils.isRemoteReference(local)) {
      loadRemote(view, remote, effect);
      return;
    }
    images().load(localUri("local", local)).resize(SIZE.getWidth(), SIZE.getHeight()).centerCrop()
        .placeholder(R.drawable.ic_placeholder).error(R.drawable.ic_placeholder)
        .into(view, new Callback() {
          @Override public void onSuccess() {}
          @Override public void onError(Exception failure) { loadRemote(view, remote, effect); }
        });
  }

  public static RequestCreator localThumbnail(String reference, int edge) {
    return images().load(localUri("local", reference)).resize(edge, edge).centerCrop();
  }

  private static Uri localUri(String mode, String reference) {
    return new Uri.Builder().scheme(SCHEME).authority(mode)
        .appendQueryParameter("reference", reference).build();
  }

  public static RequestCreator localPreview(String reference, int edge) {
    return images().load(localUri("preview", reference)).resize(edge, edge)
        .onlyScaleDown().centerInside();
  }

  private static void loadRemote(ImageView view, String remote, Transformation effect) {
    if (remote == null || remote.isBlank() || !StorageReferenceUtils.isRemoteReference(remote)) {
      images().cancelRequest(view);
      view.setImageResource(R.drawable.ic_placeholder);
      return;
    }
    var load = images().load(remote).fit().centerCrop()
        .placeholder(R.drawable.ic_placeholder).error(R.drawable.ic_placeholder);
    if (effect != null) load.transform(effect);
    load.into(view);
  }

  public static int errorMessage(Exception failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof java.io.FileNotFoundException) return R.string.dfp_preview_missing;
      if (cause instanceof SecurityException) return R.string.dfp_preview_permission;
      if (cause instanceof LocalImage.UnsupportedFormat) return R.string.dfp_preview_format;
      if (cause instanceof android.graphics.ImageDecoder.DecodeException) return R.string.dfp_preview_decode;
    }
    return R.string.preview_image_unavailable;
  }

  @Override public boolean canHandleRequest(Request request) {
    return request.uri != null && SCHEME.equals(request.uri.getScheme());
  }

  // A private video may start with a fade. This first thumbnail is cached even
  // when the permanent preview is generated later. Only seek again for black.
  private static boolean black(android.graphics.Bitmap image) {
    for (int y = 1; y < 8; y++) for (int x = 1; x < 8; x++) {
      int rgb = image.getPixel(image.getWidth() * x / 8, image.getHeight() * y / 8);
      if ((rgb & 0xe0e0e0) != 0) return false;
    }
    return true;
  }

  @Override public Result load(Request request, int networkPolicy) throws IOException {
    String reference = request.uri.getQueryParameter("reference");
    Uri uri = StorageReferenceUtils.parseReference(reference);
    var resolver = context.getContentResolver();
    boolean preview = "preview".equals(request.uri.getAuthority());
    if (!preview && "media".equals(uri.getAuthority())) {
      try { return new Result(resolver.loadThumbnail(uri, SIZE, null), Picasso.LoadedFrom.DISK); }
      catch (IOException | IllegalArgumentException | SecurityException unavailable) {
        // A Downloads entry or an old database URI may only expose the source.
      }
    }
    if (!preview && StorageReferenceUtils.resolveMimeType(context, reference).startsWith("video/")) {
      try (var retriever = new MediaMetadataRetriever()) {
        retriever.setDataSource(context, uri);
        var frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            SIZE.getWidth(), SIZE.getHeight());
        if (frame != null) {
          if (black(frame)) {
            String ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) {
              long at = Math.min(800_000L, Long.parseLong(ms) * 250L);
              var scene = retriever.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST,
                  SIZE.getWidth(), SIZE.getHeight());
              if (scene != null && scene != frame) {
                frame.recycle();
                frame = scene;
              }
            }
          }
          return new Result(frame, Picasso.LoadedFrom.DISK);
        }
      } catch (RuntimeException unavailable) {
        throw new IOException("Unable to read video thumbnail", unavailable);
      }
      throw new IOException("Video contains no readable thumbnail");
    }
    try {
      return new Result(LocalImage.decode(context, reference,
          Math.max(request.targetWidth, request.targetHeight)), Picasso.LoadedFrom.DISK);
    } catch (IllegalArgumentException | SecurityException unavailable) {
      throw new IOException("Unable to read local image", unavailable);
    }
  }
}
