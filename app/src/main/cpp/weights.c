#include <android/asset_manager_jni.h>

// AAsset owns the mapping even on a Java exception. No pointer leaves parse().
JNIEXPORT jobject JNICALL
Java_com_hhst_dydownloader_library_Weights_open(JNIEnv *env, jclass cls, jobject assets,
                                              jstring path, jlong bytes, jobject opt) {
    AAssetManager *manager = AAssetManager_fromJava(env, assets);
    if (!manager) return NULL;
    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (!name) return NULL;
    AAsset *asset = AAssetManager_open(manager, name, AASSET_MODE_BUFFER);
    (*env)->ReleaseStringUTFChars(env, path, name);
    if (!asset) return NULL;
    jobject result = NULL;
    if (AAsset_getLength64(asset) == bytes) {
        const void *data = AAsset_getBuffer(asset);
        jmethodID parse = (*env)->GetStaticMethodID(env, cls, "parse",
            "(Ljava/nio/ByteBuffer;Lai/onnxruntime/OrtSession$SessionOptions;)Lai/onnxruntime/OrtSession;");
        if (data && parse) {
            jobject buffer = (*env)->NewDirectByteBuffer(env, (void *)data, bytes);
            if (buffer) result = (*env)->CallStaticObjectMethod(env, cls, parse, buffer, opt);
        }
    }
    AAsset_close(asset);
    return result;
}
