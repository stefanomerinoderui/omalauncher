#pragma once

#include <stdint.h>

typedef struct {
    int width, height;
    int translucent;
    uint32_t px[];
} Store;

typedef struct {
    int left, top, right, bottom;
} Clip;

static inline int min_i(int a, int b) { return a < b ? a : b; }
static inline int max_i(int a, int b) { return a > b ? a : b; }

static inline uint32_t faded(uint32_t premultiplied, uint32_t alpha) {
    uint32_t k = alpha + (alpha >> 7);
    uint32_t rb = ((premultiplied & 0x00ff00ffu) * k) >> 8 & 0x00ff00ffu;
    uint32_t ag = ((premultiplied >> 8) & 0x00ff00ffu) * k & 0xff00ff00u;
    return rb | ag;
}

static inline uint32_t blended(uint32_t d, uint32_t premultiplied, int translucent_dst) {
    uint32_t s = premultiplied, a = s >> 24, k = 255 - a;
    if (a == 255) return s;
    if (a == 0) return d;
    uint32_t rb = ((d & 0x00ff00ffu) * k + 0x00800080u) >> 8 & 0x00ff00ffu;
    if (translucent_dst) {
        uint32_t ag = (((d >> 8) & 0x00ff00ffu) * k + 0x00800080u) >> 8 & 0x00ff00ffu;
        return s + rb + (ag << 8);
    }
    uint32_t g = ((d & 0x0000ff00u) * k + 0x00008000u) >> 8 & 0x0000ff00u;
    return 0xff000000u | ((s & 0x00ffffffu) + rb + g);
}

void blit_pixels(uint32_t *px, int dst_stride, Clip clip, int translucent_dst, const Store *st, int dx, int dy, int dw, int dh,
                 int opaque, uint32_t alpha, int srcX16, int srcY16, int srcW16, int srcH16);
