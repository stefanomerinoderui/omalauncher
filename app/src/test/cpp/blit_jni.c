#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "../../main/cpp/blit.h"

JNIEXPORT void JNICALL Java_dev_omalauncher_wayland_BlitNative_blit(JNIEnv *env, jclass cls, jintArray jscreen, jint screen_width,
                                                                    jboolean translucent, jintArray jpixels, jint width, jint height,
                                                                    jintArray jrect, jboolean opaque, jint alpha) {
    jsize count = (*env)->GetArrayLength(env, jpixels);
    Store *store = malloc(sizeof(Store) + (size_t) count * 4);
    *store = (Store) {.width = width, .height = height, .translucent = 1};
    (*env)->GetIntArrayRegion(env, jpixels, 0, count, (jint *) store->px);
    jint r[4];
    (*env)->GetIntArrayRegion(env, jrect, 0, 4, r);
    jint *screen = (*env)->GetIntArrayElements(env, jscreen, NULL);
    Clip clip = {0, 0, screen_width, (*env)->GetArrayLength(env, jscreen) / screen_width};
    blit_pixels((uint32_t *) screen, screen_width, clip, translucent, store, r[0], r[1], r[2], r[3], opaque, (uint32_t) alpha, 0, 0,
                width << 16, height << 16);
    (*env)->ReleaseIntArrayElements(env, jscreen, screen, 0);
    free(store);
}
