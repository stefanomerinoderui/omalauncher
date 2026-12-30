#include <jni.h>

#include "../../main/cpp/layout.h"

JNIEXPORT jint JNICALL Java_dev_omalauncher_wayland_LayoutNative_toRgba(JNIEnv *env, jclass cls, jint pixel, jint layout) {
    return (jint) to_rgba((uint32_t) pixel, (PixelLayout) layout);
}

JNIEXPORT jint JNICALL Java_dev_omalauncher_wayland_LayoutNative_scrgbToRgba(JNIEnv *env, jclass cls, jlong pixel) {
    return (jint) scrgb_to_rgba((uint64_t) pixel);
}
