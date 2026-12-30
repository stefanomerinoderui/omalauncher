#pragma once

#include <stdint.h>

typedef enum { LAYOUT_RGBA, LAYOUT_BGRA, LAYOUT_TEN_BITS, LAYOUT_HDR10 } PixelLayout;

static inline uint32_t swizzled(uint32_t p) {
    return (p & 0xff00ff00u) | ((p & 0xffu) << 16) | ((p >> 16) & 0xffu);
}

uint32_t to_rgba(uint32_t pixel, PixelLayout layout);
