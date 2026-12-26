package com.hhst.dydownloader.library;

import ai.onnxruntime.*;
import android.content.res.AssetManager;
import java.nio.ByteBuffer;

/** The APK mapping belongs to AAsset and is released as soon as ORT has read
 * the ordinary ONNX protobuf. Do not enable direct external weight references. */
@androidx.annotation.Keep
final class Weights {
  static { System.loadLibrary("dfasset"); }
  static native OrtSession open(AssetManager assets,String path,long bytes,OrtSession.SessionOptions opt)
      throws OrtException;
  private static OrtSession parse(ByteBuffer data,OrtSession.SessionOptions opt)throws OrtException{
    return OrtEnvironment.getEnvironment().createSession(data,opt);
  }
}
