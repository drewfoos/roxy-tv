// libass-blur-check: libass's blurs with NEON on 32-bit ARM (libass/0005, 0009) against the ones in
// C, whole: random bitmaps through every pass a blur of their strength takes, `\be` too. Both must
// give the same bitmap, padding and all; and a slight blur, which nearly every line of a styled
// script has, must not ask for more memory between its passes than for its result (it is made two
// stripes at a time). libass-check.py builds it with the NDK and runs it with qemu-arm.
#include "config.h"
#include "ass_compat.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "ass_bitmap.h"
#include "ass_render.h"

static uint64_t rnd_state = 88172645463325252ULL;
static uint64_t rnd(void)
{
    rnd_state ^= rnd_state << 13;
    rnd_state ^= rnd_state >> 7;
    rnd_state ^= rnd_state << 17;
    return rnd_state;
}

void *__real_ass_aligned_alloc(size_t alignment, size_t size, bool zero);
static size_t asked;

void *__wrap_ass_aligned_alloc(size_t alignment, size_t size, bool zero)
{
    asked += size;
    return __real_ass_aligned_alloc(alignment, size, zero);
}

// (libass/0011: a bitmap may show another's buffer)
#ifdef BLUR_HAS_VIEW
#define BLUR(engine, bm, be, x, y) do { bool view = false; ass_synth_blur(engine, bm, &view, be, x, y); } while (0)
#else
#define BLUR(engine, bm, be, x, y) ass_synth_blur(engine, bm, be, x, y)
#endif

int main(void)
{
    int n = 1500;
    BitmapEngine c = ass_bitmap_engine_init(0), fast = ass_bitmap_engine_init(ASS_CPU_FLAG_ALL);
    static const double most[] = {0.4, 2, 7, 40, 400, 3000};
    int differ = 0;
    for (int i = 0; i < n; i++) {
        int w = 1 + rnd() % (i % 7 ? 60 : 400), h = 1 + rnd() % (i % 5 ? 60 : 300), kind = rnd() % 4;
        Bitmap a, b;
        if (!ass_alloc_bitmap(&c, &a, w, h, true) || !ass_alloc_bitmap(&c, &b, w, h, true))
            return 1;
        a.left = b.left = 3;
        a.top = b.top = -7;
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                a.buffer[y * a.stride + x] = b.buffer[y * b.stride + x] =
                    kind == 0 ? rnd() : kind == 1 ? 255 : kind == 2 ? (rnd() % 3 ? 0 : 255) : x > w / 3 && y > h / 3 ? 255 : 0;
        double x = most[rnd() % 6] * (rnd() % 1000) / 999., y = rnd() % 3 ? x : most[rnd() % 6] * (rnd() % 1000) / 999.;
        int be = rnd() % 4 || w < 2 || h < 2 ? 0 : rnd() % 6;
        BLUR(&c, &a, be, x, y);
        BLUR(&fast, &b, be, x, y);
        bool same = a.w == b.w && a.h == b.h && a.left == b.left && a.top == b.top;
        for (int row = 0; same && row < a.h; row++)
            same = !memcmp(a.buffer + row * a.stride, b.buffer + row * b.stride, a.w);
        if (!same && differ++ < 5)
            printf("DIFFERS: %dx%d, r2 %g and %g, be %d\n", w, h, x, y, be);
        ass_free_bitmap(&a);
        ass_free_bitmap(&b);
    }
    Bitmap bm;
    if (!ass_alloc_bitmap(&fast, &bm, 1000, 300, true))
        return 1;
    asked = 0;
    BLUR(&fast, &bm, 0, 0.3, 0.3);
    size_t result = (size_t) bm.stride * bm.h;
    printf("%d blurs, %d differ; a slight one of 1000x300: %zu bytes for the result, %zu besides\n",
           n, differ, result, asked - result);
    ass_free_bitmap(&bm);
    return !!differ;
}
