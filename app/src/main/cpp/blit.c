#include "blit.h"

#include <string.h>

void blit_pixels(uint32_t *px, int dst_stride, Clip clip, int translucent_dst, const Store *st, int dx, int dy, int dw, int dh,
                 int opaque, uint32_t alpha, int srcX16, int srcY16, int srcW16, int srcH16) {
    if (!px || !st || dw <= 0 || dh <= 0) return;
    int x0 = max_i(dx, clip.left), y0 = max_i(dy, clip.top);
    int x1 = min_i(dx + dw, clip.right), y1 = min_i(dy + dh, clip.bottom);
    if (x0 >= x1 || y0 >= y1) return;
    int solid = opaque || !st->translucent;
    opaque = solid && alpha == 255;
    int scaled = (int64_t) dw << 16 != srcW16 || (int64_t) dh << 16 != srcH16;
    uint32_t sx = (uint32_t) srcW16 / (uint32_t) dw;
    uint32_t sy = (uint32_t) srcH16 / (uint32_t) dh;
    int ox = scaled ? 0 : min_i(max_i(srcX16 >> 16, 0), max_i(st->width - dw, 0));
    int oy = scaled ? 0 : min_i(max_i(srcY16 >> 16, 0), max_i(st->height - dh, 0));
    for (int y = y0; y < y1; y++) {
        int srcY = scaled ? (int) (((uint32_t) srcY16 + (uint32_t) (y - dy) * sy) >> 16) : y - dy + oy;
        const uint32_t *src = st->px + (size_t) min_i(max_i(srcY, 0), st->height - 1) * st->width + ox;
        uint32_t *dst = px + (size_t) y * dst_stride;
        if (!scaled && opaque) {
            memcpy(dst + x0, src + (x0 - dx), (size_t) (x1 - x0) * 4);
            continue;
        }
        for (int x = x0; x < x1;) {
            if (!scaled && alpha == 255) {
                int end = x;
                while (end < x1 && src[end - dx] >= 0xff000000u) end++;
                if (end > x) {
                    memcpy(dst + x, src + (x - dx), (size_t) (end - x) * 4);
                    x = end;
                    continue;
                }
            }
            int srcX = scaled ? (int) (((uint32_t) srcX16 + (uint32_t) (x - dx) * sx) >> 16) : x - dx;
            uint32_t s = src[scaled ? min_i(srcX, st->width - 1) : srcX];
            if (alpha != 255) s = faded(solid ? s | 0xff000000u : s, alpha);
            dst[x] = opaque ? s : blended(dst[x], s, translucent_dst);
            x++;
        }
    }
}
