package com.hhst.dydownloader.library;

import android.graphics.SurfaceTexture;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import io.flutter.embedding.android.FlutterSurfaceView;
import io.flutter.embedding.android.FlutterView;
import io.flutter.embedding.engine.renderer.FlutterRenderer;

/** Changes the library's Android render target after its first SurfaceView frame. */
final class LibraryRenderTarget implements TextureView.SurfaceTextureListener {
  private final FlutterSurfaceView startupView;
  private final FlutterRenderer renderer;
  private TextureView textureView;
  private Surface surface;
  private boolean closed;
  private boolean foreground = true;
  private final boolean logTimings;
  private boolean touchActive;
  private final Runnable handoff = this::startTextureView;
  private final Runnable swap = this::swapWhenReady;

  LibraryRenderTarget(FlutterSurfaceView startupView, FlutterRenderer renderer, boolean logTimings) {
    this.startupView = startupView;
    this.renderer = renderer;
    this.logTimings = logTimings;
  }

  void afterFirstFrame() {
    foreground = true;
    startupView.removeCallbacks(handoff);
    startupView.postDelayed(handoff, 120);
  }

  void suspend() {
    foreground = false;
    touchActive = false;
    startupView.removeCallbacks(handoff);
    startupView.removeCallbacks(swap);
  }

  void setTouchActive(boolean active) {
    touchActive = active;
    startupView.removeCallbacks(swap);
    if (foreground && !active && surface == null && textureView != null && textureView.isAvailable()) {
      startupView.postDelayed(swap, 100);
    }
  }

  private void startTextureView() {
    if (closed || !foreground || !(startupView.getParent() instanceof FlutterView view)
        || !startupView.isAttachedToWindow()) return;
    if (textureView != null) {
      swapWhenReady();
      return;
    }
    textureView = new TextureView(view.getContext());
    textureView.setOpaque(true);
    textureView.setAlpha(0.01f);
    textureView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    textureView.setSurfaceTextureListener(this);
    view.addView(textureView, new FrameLayout.LayoutParams(-1, -1));
  }

  @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
    swapWhenReady();
  }

  private void swapWhenReady() {
    if (closed || !foreground || touchActive || surface != null || textureView == null
        || !textureView.isAvailable()) return;
    surface = new Surface(textureView.getSurfaceTexture());
    startupView.pause();
    android.os.Trace.beginSection("Library.swapRenderSurface");
    try {
      renderer.swapSurface(surface);
      renderer.surfaceChanged(textureView.getWidth(), textureView.getHeight());
    } finally {
      android.os.Trace.endSection();
    }
  }

  @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
    if (surface != null) renderer.surfaceChanged(width, height);
  }

  @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
    if (closed || surface == null || textureView.getAlpha() == 1f) return;
    textureView.setAlpha(1f);
    startupView.setAlpha(0f);
    if (logTimings) Log.i("DFP010", "adaptive texture displayed");
  }

  @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
    if (surface != null) {
      if (!closed) {
        startupView.setAlpha(1f);
        startupView.resume();
        textureView.setAlpha(0.01f);
      }
      surface.release();
      surface = null;
    }
    return true;
  }

  void closing() {
    closed = true;
    suspend();
  }

  void release() {
    if (textureView == null) return;
    textureView.setSurfaceTextureListener(null);
    if (textureView.getParent() instanceof FlutterView view) view.removeView(textureView);
    if (surface != null) {
      surface.release();
      surface = null;
    }
    textureView = null;
  }
}
