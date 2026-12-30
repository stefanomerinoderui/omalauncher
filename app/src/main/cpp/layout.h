#pragma once

#include <stdint.h>

#define PQ_PEAK_NITS 10000.0f
#define SDR_WHITE_NITS 203.0f
#define SCRGB_ONE_NITS 80.0f

typedef enum { LAYOUT_RGBA, LAYOUT_BGRA, LAYOUT_TEN_BITS, LAYOUT_HDR10, LAYOUT_SCRGB } PixelLayout;

static inline uint32_t swizzled(uint32_t p) {
    return (p & 0xff00ff00u) | ((p & 0xffu) << 16) | ((p >> 16) & 0xffu);
}

static inline int bytes_per_pixel(PixelLayout layout) { return layout == LAYOUT_SCRGB ? 8 : 4; }

uint32_t to_rgba(uint32_t pixel, PixelLayout layout);

uint32_t scrgb_to_rgba(uint64_t pixel);
