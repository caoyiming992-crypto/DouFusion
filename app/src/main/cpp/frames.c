#include <jni.h>
#include <android/bitmap.h>
#include <stdint.h>

static inline uint8_t channel(int n) {
    return n < 0 ? 0 : n > 65535 ? 255 : (uint8_t)(n >> 8);
}

// Same fixed point transform as AdaptiveFrames. The crop may have odd origins
// and subsampled columns, so x/2,y/2 is not generally a valid index.
JNIEXPORT jboolean JNICALL
Java_com_hhst_dydownloader_library_FramePixels_draw(
        JNIEnv *env, jclass clazz, jobject target, jbyteArray y, jbyteArray u, jbyteArray v,
        jintArray columns, jintArray rows, jint pitch, jboolean full) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, target, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || pitch <= 0) return JNI_FALSE;
    int w = (int)info.width, h = (int)info.height;
    int count = (*env)->GetArrayLength(env, u);
    if (w <= 0 || h <= 0 || (*env)->GetArrayLength(env, columns) != w ||
        (*env)->GetArrayLength(env, rows) != h || (*env)->GetArrayLength(env, v) != count ||
        (int64_t)w*h != (*env)->GetArrayLength(env, y) || count % pitch) return JNI_FALSE;
    jboolean ok = JNI_FALSE;
    void *pixels = NULL;
    jint *xs = (*env)->GetIntArrayElements(env, columns, NULL);
    jint *ys = xs ? (*env)->GetIntArrayElements(env, rows, NULL) : NULL;
    jbyte *a = NULL, *b = NULL, *c = NULL;
    if (!ys) goto done;
    for (int i=0; i<w; ++i) if ((unsigned)xs[i] >= (unsigned)pitch) goto done;
    for (int i=0; i<h; ++i) if ((unsigned)ys[i] >= (unsigned)(count/pitch)) goto done;
    a = (*env)->GetByteArrayElements(env,y,NULL);
    if (a) b = (*env)->GetByteArrayElements(env,u,NULL);
    if (b) c = (*env)->GetByteArrayElements(env,v,NULL);
    if (!c || AndroidBitmap_lockPixels(env, target, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) goto done;
    for (int j=0; j<h; ++j) {
        uint8_t *dst = (uint8_t *)pixels + (size_t)j*info.stride;
        int offset = ys[j]*pitch;
        for (int i=0; i<w; ++i) {
            int k=offset+xs[i], cb=(uint8_t)b[k]-128, cr=(uint8_t)c[k]-128;
            int lum=(uint8_t)a[j*w+i];
            int l=(full ? lum*256 : 298*(lum-16))+128;
            *dst++=channel(l+(full?359:409)*cr);
            *dst++=channel(l-(full?88:100)*cb-(full?183:208)*cr);
            *dst++=channel(l+(full?454:516)*cb);
            *dst++=255;
        }
    }
    ok=AndroidBitmap_unlockPixels(env,target)==ANDROID_BITMAP_RESULT_SUCCESS;
done:
    if(c) (*env)->ReleaseByteArrayElements(env,v,c,JNI_ABORT);
    if(b) (*env)->ReleaseByteArrayElements(env,u,b,JNI_ABORT);
    if(a) (*env)->ReleaseByteArrayElements(env,y,a,JNI_ABORT);
    if(ys) (*env)->ReleaseIntArrayElements(env,rows,ys,JNI_ABORT);
    if(xs) (*env)->ReleaseIntArrayElements(env,columns,xs,JNI_ABORT);
    return ok;
}
