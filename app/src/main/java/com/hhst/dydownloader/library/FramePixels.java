package com.hhst.dydownloader.library;

import android.graphics.Bitmap;

/** Detached planes only. Never retain a codec image, JNI pointer or Bitmap between calls. */
@androidx.annotation.Keep
final class FramePixels {
  static { System.loadLibrary("dfasset"); }
  private static native boolean draw(Bitmap out,byte[] y,byte[] u,byte[] v,int[] columns,int[] rows,int pitch,boolean full);

  static Bitmap render(AdaptiveFrames.Samples samples,boolean full){
    var g=samples.grid();
    var out=Bitmap.createBitmap(g.x().index().length,g.y().index().length,Bitmap.Config.ARGB_8888);
    if(!draw(out,samples.y(),samples.u(),samples.v(),g.x().index(),g.y().index(),g.x().chroma().length,full)){
      out.recycle();
      throw new IllegalStateException("视频色彩采样范围无效");
    }
    return out;
  }
}
