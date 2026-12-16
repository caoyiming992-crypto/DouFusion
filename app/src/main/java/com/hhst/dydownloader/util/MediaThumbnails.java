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

  public static void bind(ImageView view, String local, String remote, Transformation effect) {
    if (local == null || local.isBlank() || StorageReferenceUtils.isRemoteReference(local)) {
      loadRemote(view, remote, effect);
      return;
    }
    Picasso.get().load(localUri("local", local)).resize(SIZE.getWidth(), SIZE.getHeight()).centerCrop()
        .placeholder(R.drawable.ic_placeholder).error(R.drawable.ic_placeholder)
        .into(view, new Callback() {
          @Override public void onSuccess() {}
          @Override public void onError(Exception failure) { loadRemote(view, remote, effect); }
        });
  }

  public static RequestCreator localThumbnail(String reference, int edge) {
    return Picasso.get().load(localUri("local", reference)).resize(edge, edge).centerCrop();
  }

  private static Uri localUri(String mode, String reference) {
    return new Uri.Builder().scheme(SCHEME).authority(mode)
        .appendQueryParameter("reference", reference).build();
  }

  public static RequestCreator localPreview(String reference, int edge) {
    return Picasso.get().load(localUri("preview", reference)).resize(edge, edge)
        .onlyScaleDown().centerInside();
  }

  private static void loadRemote(ImageView view, String remote, Transformation effect) {
    if (remote == null || remote.isBlank() || !StorageReferenceUtils.isRemoteReference(remote)) {
      Picasso.get().cancelRequest(view);
      view.setImageResource(R.drawable.ic_placeholder);
      return;
    }
    var load = Picasso.get().load(remote).fit().centerCrop()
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
        if (frame != null) return new Result(frame, Picasso.LoadedFrom.DISK);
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
