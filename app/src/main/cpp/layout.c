#include "layout.h"

#include <math.h>
#include <pthread.h>

#define TEN_BIT_LEVELS 1024
#define HALF_FLOATS 65536

static uint8_t sdr_of_pq[TEN_BIT_LEVELS];
static pthread_once_t sdr_of_pq_once = PTHREAD_ONCE_INIT;

static uint8_t sdr_of_half[HALF_FLOATS];
static pthread_once_t sdr_of_half_once = PTHREAD_ONCE_INIT;

static float pq_nits(float signal) {
    const float m1 = 0.1593017578125f, m2 = 78.84375f, c1 = 0.8359375f, c2 = 18.8515625f, c3 = 18.6875f;
    float p = powf(signal, 1.0f / m2);
    return PQ_PEAK_NITS * powf(fmaxf(p - c1, 0.0f) / (c2 - c3 * p), 1.0f / m1);
}

static float srgb_signal(float light) { return light <= 0.0031308f ? 12.92f * light : 1.055f * powf(light, 1.0f / 2.4f) - 0.055f; }

static uint8_t sdr_of_nits(float nits) {
    float light = fminf(fmaxf(nits / SDR_WHITE_NITS, 0.0f), 1.0f);
    return (uint8_t) (srgb_signal(light) * 255.0f + 0.5f);
}

static void fill_sdr_of_pq(void) {
    for (int i = 0; i < TEN_BIT_LEVELS; i++) sdr_of_pq[i] = sdr_of_nits(pq_nits((float) i / (TEN_BIT_LEVELS - 1)));
}

static float half_value(uint32_t half) {
    int exponent = (int) (half >> 10 & 0x1fu);
    float fraction = (float) (half & 0x3ffu) / 1024.0f;
    float size = exponent == 0 ? ldexpf(fraction, -14) : exponent == 31 ? (fraction > 0.0f ? 0.0f : INFINITY) : ldexpf(1.0f + fraction, exponent - 15);
    return half & 0x8000u ? -size : size;
}

static void fill_sdr_of_half(void) {
    for (uint32_t i = 0; i < HALF_FLOATS; i++) sdr_of_half[i] = sdr_of_nits(half_value(i) * SCRGB_ONE_NITS);
}

uint32_t to_rgba(uint32_t pixel, PixelLayout layout) {
    if (layout == LAYOUT_RGBA) return pixel | 0xff000000u;
    if (layout == LAYOUT_BGRA) return swizzled(pixel) | 0xff000000u;
    uint32_t r = pixel & 0x3ffu, g = pixel >> 10 & 0x3ffu, b = pixel >> 20 & 0x3ffu;
    if (layout == LAYOUT_TEN_BITS) return 0xff000000u | (b >> 2) << 16 | (g >> 2) << 8 | r >> 2;
    pthread_once(&sdr_of_pq_once, fill_sdr_of_pq);
    return 0xff000000u | (uint32_t) sdr_of_pq[b] << 16 | (uint32_t) sdr_of_pq[g] << 8 | sdr_of_pq[r];
}

uint32_t scrgb_to_rgba(uint64_t pixel) {
    pthread_once(&sdr_of_half_once, fill_sdr_of_half);
    uint32_t r = sdr_of_half[pixel & 0xffffu], g = sdr_of_half[pixel >> 16 & 0xffffu], b = sdr_of_half[pixel >> 32 & 0xffffu];
    return 0xff000000u | b << 16 | g << 8 | r;
}
