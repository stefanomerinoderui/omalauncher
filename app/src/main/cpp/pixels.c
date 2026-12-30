// Ports of FrostCache (widgets/render/Frost.kt) and ui/IconMask.kt, which stay for where the library isn't there; the
// two give the same pixels, which PixelsNativeTest holds them to.
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#define FN(name) Java_dev_omalauncher_graphics_PixelsNative_##name

static int clamp(int i, int len) { return i < 0 ? 0 : i >= len ? len - 1 : i; }

static void box_horizontal(const uint32_t *restrict src, uint32_t *restrict dst, int w, int h, int r, const uint8_t *restrict div) {
    for (int line = 0; line < h; line++) {
        const uint32_t *s = src + (size_t)line * w;
        uint32_t *d = dst + (size_t)line * w;
        int a = 0, red = 0, g = 0, b = 0;
        for (int i = -r; i <= r; i++) {
            uint32_t c = s[clamp(i, w)];
            a += c >> 24;
            red += (c >> 16) & 0xff;
            g += (c >> 8) & 0xff;
            b += c & 0xff;
        }
        for (int i = 0; i < w; i++) {
            d[i] = (uint32_t)div[a] << 24 | (uint32_t)div[red] << 16 | (uint32_t)div[g] << 8 | div[b];
            uint32_t out = s[clamp(i - r, w)], in = s[clamp(i + r + 1, w)];
            a += (int)(in >> 24) - (int)(out >> 24);
            red += (int)((in >> 16) & 0xff) - (int)((out >> 16) & 0xff);
            g += (int)((in >> 8) & 0xff) - (int)((out >> 8) & 0xff);
            b += (int)(in & 0xff) - (int)(out & 0xff);
        }
    }
}

static void box_vertical(const uint32_t *restrict src, uint32_t *restrict dst, int w, int h, int r, const uint8_t *restrict div) {
    for (int col = 0; col < w; col += 16) {
        int n = col + 16 <= w ? 16 : w - col;
        int a[16] = {0}, red[16] = {0}, g[16] = {0}, b[16] = {0};
        for (int i = -r; i <= r; i++) {
            const uint32_t *row = src + (size_t)clamp(i, h) * w + col;
            for (int c = 0; c < n; c++) {
                uint32_t p = row[c];
                a[c] += p >> 24;
                red[c] += (p >> 16) & 0xff;
                g[c] += (p >> 8) & 0xff;
                b[c] += p & 0xff;
            }
        }
        for (int i = 0; i < h; i++) {
            uint32_t *drow = dst + (size_t)i * w + col;
            const uint32_t *orow = src + (size_t)clamp(i - r, h) * w + col;
            const uint32_t *irow = src + (size_t)clamp(i + r + 1, h) * w + col;
            for (int c = 0; c < n; c++) {
                drow[c] = (uint32_t)div[a[c]] << 24 | (uint32_t)div[red[c]] << 16 | (uint32_t)div[g[c]] << 8 | div[b[c]];
                uint32_t out = orow[c], in = irow[c];
                a[c] += (int)(in >> 24) - (int)(out >> 24);
                red[c] += (int)((in >> 16) & 0xff) - (int)((out >> 16) & 0xff);
                g[c] += (int)((in >> 8) & 0xff) - (int)((out >> 8) & 0xff);
                b[c] += (int)(in & 0xff) - (int)(out & 0xff);
            }
        }
    }
}

// FrostCache.blur, in place. False when it couldn't.
JNIEXPORT jboolean JNICALL FN(blur)(JNIEnv *env, jclass cls, jintArray jpx, jint w, jint h, jint radius) {
    if (w <= 0 || h <= 0 || radius < 0 || radius > 1000 || (int64_t)w * h > (*env)->GetArrayLength(env, jpx)) return JNI_FALSE;
    size_t size = (size_t)w * h;
    int n = 2 * radius + 1;
    uint32_t *px = malloc(sizeof(uint32_t) * size), *tmp = malloc(sizeof(uint32_t) * size);
    uint8_t *div = malloc((size_t)255 * n + 1);
    if (!px || !tmp || !div) {
        free(px);
        free(tmp);
        free(div);
        return JNI_FALSE;
    }
    for (int x = 0; x <= 255 * n; x++) div[x] = (uint8_t)(x / n);
    (*env)->GetIntArrayRegion(env, jpx, 0, (jsize)size, (jint *)px);
    for (int k = 0; k < 3; k++) {
        box_horizontal(px, tmp, w, h, radius, div);
        box_vertical(tmp, px, w, h, radius, div);
    }
    (*env)->SetIntArrayRegion(env, jpx, 0, (jsize)size, (const jint *)px);
    free(px);
    free(tmp);
    free(div);
    return JNI_TRUE;
}

// IconMask's brightnessToAlpha: 1 with pixels turned into the mask, 0 for a black logo (pixels left as they were), -1
// when it couldn't.
JNIEXPORT jint JNICALL FN(brightnessToAlpha)(JNIEnv *env, jclass cls, jintArray jpx, jint blackLogo) {
    jsize n = (*env)->GetArrayLength(env, jpx);
    uint32_t *px = malloc(sizeof(uint32_t) * (n ? n : 1));
    if (!px) return -1;
    (*env)->GetIntArrayRegion(env, jpx, 0, n, (jint *)px);
    // The same doubles as the Kotlin's 0.3 * r and so on: added in its order, they give its sums.
    double rs[256], gs[256], bs[256];
    for (int c = 0; c < 256; c++) {
        rs[c] = 0.3 * c;
        gs[c] = 0.59 * c;
        bs[c] = 0.11 * c;
    }
    int max = 1;
    for (jsize i = 0; i < n; i++) {
        uint32_t p = px[i];
        int lum = (int)(rs[(p >> 16) & 0xff] + gs[(p >> 8) & 0xff] + bs[p & 0xff]);
        int v = (int)(p >> 24) * lum / 255;
        px[i] = (uint32_t)v;
        if (v > max) max = v;
    }
    int changed = max >= blackLogo;
    if (changed) {
        uint32_t alpha[256];
        for (int v = 0; v < 256; v++) alpha[v] = (uint32_t)(v * 255 / max) << 24 | 0xffffff;
        for (jsize i = 0; i < n; i++) px[i] = alpha[px[i]];
        (*env)->SetIntArrayRegion(env, jpx, 0, n, (const jint *)px);
    }
    free(px);
    return changed;
}
