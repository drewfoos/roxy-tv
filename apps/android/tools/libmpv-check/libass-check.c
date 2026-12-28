// libass-check: what Roxy's libass (libass/0001-0003: upstream since 0.17.5, the threads of the
// web's libass, the frame's static range per event) may not change. Built by run.sh subhash
// against libass as patched and against the 0.17.5 release, from libass's own sources (the reader
// of numbers is not in its public interface). Each mode prints lines; libass-check.py compares.
//
//   libass-check numbers   libass's reading of whole numbers (the arguments of every tag, colours,
//                          alphas) against the C library's strtoll() held to 32 bits, which 0.17.5
//                          used: the same number, and the same place to read on from, for a table
//                          of cases and two million made-up texts
//   libass-check frames <script.ass> <w> <h> <fps> [threads]
//                          every image of every frame of a script, rendered on that many threads:
//                          a digest of place, size, colour and every byte
//   libass-check range <script.ass> <w> <h> <fps> <threads>
//                          ass_frame_static_range() against the truth: one renderer asked for
//                          every frame on one thread, the other on <threads> only when the time
//                          is outside the range it gave for the frame it rendered last (as mpv
//                          asks): every frame of the second must be the first's
//   libass-check nofont <script.ass> <w> <h> <fps>
//                          the script rendered with no font to be had, and all of it let go: no
//                          lock may be destroyed that is not one (Android ends a program for it;
//                          this C library says nothing). Linked with --wrap for the two calls.
//   libass-check scroll <script.ass> <w> <h> <fps> <MB>
//                          a script of moving lines rendered with that limit for what is kept:
//                          how many bitmaps were blurred, of how many pixels, and how many in its last two seconds
//   libass-check work <script.ass> <w> <h> <fps>
//                          what rendering a script takes: how many events were laid out, how many
//                          bitmaps blurred, and the largest piece of memory asked for at once
//   libass-check line <script.ass> <w> <h>
//                          the first frame of a script of one underlined text: how low its ink
//                          reaches in each column, from its first to its last
#include "config.h"
#include "ass_compat.h"

#include <inttypes.h>
#include <stdbool.h>
#include <ft2build.h>
#include FT_OUTLINE_H

#include "ass.h"
#include "ass_utils.h"
#include "ass_font.h"
#include "ass_bitmap.h"
#include "ass_outline.h"
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static uint64_t fnv(uint64_t h, const void *p, size_t n)
{
    const unsigned char *b = p;
    for (size_t i = 0; i < n; i++) {
        h ^= b[i];
        h *= 0x100000001b3ULL;
    }
    return h;
}

static uint64_t rnd_state = 88172645463325252ULL;
static uint64_t rnd(void)
{
    rnd_state ^= rnd_state << 13;
    rnd_state ^= rnd_state >> 7;
    rnd_state ^= rnd_state << 17;
    return rnd_state;
}

// ---- memory

void *__real_ass_aligned_alloc(size_t alignment, size_t size, bool zero);
static size_t largest;

void *__wrap_ass_aligned_alloc(size_t alignment, size_t size, bool zero)
{
    largest = FFMAX(largest, size);
    return __real_ass_aligned_alloc(alignment, size, zero);
}

// ---- numbers

static int with_strtoll(char **p, int base, int32_t *res)
{
    char *start = *p;
    long long temp_res = strtoll(*p, p, base);
    *res = temp_res < INT32_MIN ? INT32_MIN : temp_res > INT32_MAX ? INT32_MAX : (int32_t) temp_res;
    return *p != start;
}

static long differ, cases;

static void one(const char *text)
{
    for (int base = 10; base <= 16; base += 6) {
        char a[80], b[80];
        snprintf(a, sizeof(a), "%s", text);
        snprintf(b, sizeof(b), "%s", text);
        char *pa = a, *pb = b;
        int32_t ra = 7, rb = 7;
        int ka = with_strtoll(&pa, base, &ra), kb = mystrtoi32(&pb, base, &rb);
        cases++;
        if (ka != kb || ra != rb || pa - a != pb - b) {
            if (differ++ < 10)
                printf("DIFFERS for \"%s\" in base %d: strtoll %d, read %d, to +%d; libass %d, read %d, to +%d\n",
                       text, base, (int) ra, ka, (int) (pa - a), (int) rb, kb, (int) (pb - b));
        }
    }
}

static int numbers_mode(void)
{
    static const char *table[] = {
        "", " ", "0", "7", "-7", "+7", "  42abc", "\t\n\v\f\r 9", "2147483647", "2147483648", "-2147483648",
        "-2147483649", "99999999999999999999999999", "-99999999999999999999999999", "0x", "0x1F", "0X1f", "0xg",
        "x10", "-0x10", "+0x7fffffff", "0x80000000", "FFFFFF", "ffffffff", "&H00FF", "H", "12 34", "1e5", "- 5",
        "+-5", "--5", "00012", "0x0x1", "9223372036854775807", "9223372036854775808", "-9223372036854775809",
        "18446744073709551616", "7fffffffffffffff", "8000000000000000", "0000000000000000000000001", "1\\N", "10)",
        "255&", "A0&\\blur", "g", "G", "z", "0xZ", " +0X", "\x80" "5", "5\x80", "-", "+", " -", "-0", "+0x", "0x-1",
        "4294967295", "4294967296", "-4294967296", "80000000", "-80000000", "7FFFFFFF", "-7FFFFFFF", "100000000",
    };
    for (size_t i = 0; i < sizeof(table) / sizeof(table[0]); i++)
        one(table[i]);
    static const char letters[] = " \t+-0123456789abcdefABCDEFxXgGzZ&H\\.,)";
    for (long n = 0; n < 2000000; n++) {
        char text[40];
        uint64_t r = rnd();
        int len = r % 26;
        for (int i = 0; i < len; i++) {
            r = rnd();
            // Mostly digits, so that long numbers (past 32 and 64 bits) are common.
            text[i] = r % 4 ? "0123456789abcdefABCDEF"[(r >> 8) % (r % 8 < 5 ? 10 : 22)]
                            : letters[(r >> 8) % (sizeof(letters) - 1)];
        }
        text[len] = 0;
        one(text);
    }
    printf("%ld cases, %ld differ from strtoll() held to 32 bits\n", cases, differ);
    return differ ? 1 : 0;
}

// ---- frames

static void quiet(int level, const char *fmt, va_list va, void *data)
{
    (void) level; (void) fmt; (void) va; (void) data;
}

static double now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
}

static ASS_Renderer *renderer(ASS_Library *lib, int threads)
{
    ASS_Renderer *r = ass_renderer_init(lib);
#ifdef LIBASS_HAS_SET_THREADS
    ass_set_threads(r, threads);
#else
    if (threads > 1) {
        fprintf(stderr, "this libass has no threads\n");
        exit(3);
    }
#endif
    return r;
}

static uint64_t digest(ASS_Image *img, long *images)
{
    uint64_t d = 0xcbf29ce484222325ULL;
    for (ASS_Image *i = img; i; i = i->next) {
        int f[5] = { i->w, i->h, i->dst_x, i->dst_y, (int) i->color };
        d = fnv(d, f, sizeof(f));
        for (int y = 0; y < i->h; y++)
            d = fnv(d, i->bitmap + (size_t) y * i->stride, i->w);
        if (images)
            (*images)++;
    }
    return d;
}

static int frames_mode(const char *script, int w, int h, double fps, int threads)
{
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *r = renderer(lib, threads);
    ass_set_frame_size(r, w, h);
    ass_set_storage_size(r, w, h);
    ass_set_fonts(r, NULL, "sans-serif", ASS_FONTPROVIDER_AUTODETECT, NULL, 1);
    ASS_Track *t = ass_read_file(lib, script, NULL);
    if (!t)
        return 2;
    long long to = 0;
    for (int i = 0; i < t->n_events; i++) {
        long long end = t->events[i].Start + t->events[i].Duration;
        if (end > to)
            to = end;
    }
    double frame = 1000.0 / fps, took = 0;
    uint64_t d = 0xcbf29ce484222325ULL;
    long frames = 0, images = 0;
    for (long long n = 0; n <= (long long) (to / frame); n++) {
        double before = now_ms();
        ASS_Image *img = ass_render_frame(r, t, (long long) floor(n * frame + 0.5), NULL);
        took += now_ms() - before;
        uint64_t one = digest(img, &images);
        d = fnv(d, &one, sizeof(one));
        frames++;
    }
    printf("%ld frames, %ld images, all of them: %016llx | %.0f ms\n", frames, images, (unsigned long long) d, took);
    ass_free_track(t);
    ass_renderer_done(r);
    ass_library_done(lib);
    return 0;
}

static int range_mode(const char *script, int w, int h, double fps, int threads)
{
#ifdef LIBASS_HAS_FRAME_STATIC_RANGE
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *truth = renderer(lib, 1), *ranged = renderer(lib, threads);
    ASS_Renderer *both[2] = { truth, ranged };
    for (int k = 0; k < 2; k++) {
        ass_set_frame_size(both[k], w, h);
        ass_set_storage_size(both[k], w, h);
        ass_set_fonts(both[k], NULL, "sans-serif", ASS_FONTPROVIDER_AUTODETECT, NULL, 1);
    }
    ASS_Track *t = ass_read_file(lib, script, NULL);
    if (!t)
        return 2;
    long long to = 0;
    for (int i = 0; i < t->n_events; i++)
        to = FFMAX(to, t->events[i].Start + t->events[i].Duration);
    double frame = 1000.0 / fps;
    long frames = 0, asked = 0, differ = 0;
    long long from = 0, until = 0;
    uint64_t kept = 0;
    bool have = false;
    for (long long n = 0; n <= (long long) (to / frame); n++) {
        long long ms = (long long) floor(n * frame + 0.5);
        uint64_t right = digest(ass_render_frame(truth, t, ms, NULL), NULL);
        if (!have || ms < from || ms >= until) {
            kept = digest(ass_render_frame(ranged, t, ms, NULL), NULL);
            ass_frame_static_range(ranged, &from, &until);
            have = true;
            asked++;
            if (!(from <= ms && ms < until))
                differ++;
        }
        if (kept != right && differ++ < 5)
            printf("DIFFERS at %lld ms (kept from a frame whose range was [%lld, %lld))\n", ms, from, until);
        frames++;
    }
    printf("%ld frames, asked %ld, %ld differ\n", frames, asked, differ);
    ass_free_track(t);
    ass_renderer_done(truth);
    ass_renderer_done(ranged);
    ass_library_done(lib);
    return differ ? 1 : 0;
#else
    fprintf(stderr, "this libass has no ass_frame_static_range()\n");
    return 3;
#endif
}

// ---- no font

#include <pthread.h>

int __real_pthread_mutex_init(pthread_mutex_t *m, const pthread_mutexattr_t *attr);
int __real_pthread_mutex_destroy(pthread_mutex_t *m);

static pthread_mutex_t *locks[4096];    // those that are one now (0: a free place)
static long made, let_go, not_one;

int __wrap_pthread_mutex_init(pthread_mutex_t *m, const pthread_mutexattr_t *attr)
{
    for (int i = 0; i < 4096; i++)
        if (!locks[i]) {
            locks[i] = m;
            made++;
            break;
        }
    return __real_pthread_mutex_init(m, attr);
}

int __wrap_pthread_mutex_destroy(pthread_mutex_t *m)
{
    for (int i = 0; i < 4096; i++)
        if (locks[i] == m) {
            locks[i] = NULL;
            let_go++;
            return __real_pthread_mutex_destroy(m);
        }
    not_one++;
    return 0;
}

static int nofont_mode(const char *script, int w, int h, double fps)
{
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *r = ass_renderer_init(lib);
    ass_set_frame_size(r, w, h);
    ass_set_storage_size(r, w, h);
    ass_set_fonts(r, NULL, NULL, ASS_FONTPROVIDER_NONE, NULL, 0);
    ASS_Track *t = ass_read_file(lib, (char *)script, NULL);
    if (!t)
        return 2;
    long images = 0;
    for (int n = 0; n < fps * 3; n++)
        for (ASS_Image *img = ass_render_frame(r, t, (long long)(n * 1000 / fps), NULL); img; img = img->next)
            images++;
    ass_free_track(t);
    ass_renderer_done(r);
    ass_library_done(lib);
    printf("%ld images; %ld locks made, %ld destroyed, %ld destroyed that were none\n", images, made, let_go, not_one);
    return 0;
}

// ---- a text that scrolls

static long blurs;
static long long blurred;    // pixels

#ifdef BLUR_HAS_VIEW
bool __real_ass_gaussian_blur(const BitmapEngine *engine, Bitmap *res, const Bitmap *src, double r2x, double r2y);

bool __wrap_ass_gaussian_blur(const BitmapEngine *engine, Bitmap *res, const Bitmap *src, double r2x, double r2y)
{
    blurs++;
    blurred += (long long) src->w * src->h;
    return __real_ass_gaussian_blur(engine, res, src, r2x, r2y);
}
#else
bool __real_ass_gaussian_blur(const BitmapEngine *engine, Bitmap *bm, double r2x, double r2y);

bool __wrap_ass_gaussian_blur(const BitmapEngine *engine, Bitmap *bm, double r2x, double r2y)
{
    blurs++;
    blurred += (long long) bm->w * bm->h;
    return __real_ass_gaussian_blur(engine, bm, r2x, r2y);
}
#endif

static int scroll_mode(const char *script, int w, int h, double fps, int megabytes)
{
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *r = renderer(lib, 1);
    ass_set_frame_size(r, w, h);
    ass_set_storage_size(r, w, h);
    ass_set_fonts(r, NULL, "sans-serif", ASS_FONTPROVIDER_AUTODETECT, NULL, 1);
    ass_set_cache_limits(r, 3000, megabytes);
    ASS_Track *t = ass_read_file(lib, (char *)script, NULL);
    if (!t)
        return 2;
    long long to = 0;
    for (int i = 0; i < t->n_events; i++)
        to = FFMAX(to, t->events[i].Start + t->events[i].Duration);
    long before = 0, images = 0, frames = 0;
    for (long n = 0; n * 1000 / fps < to; n++, frames++) {
        for (ASS_Image *img = ass_render_frame(r, t, (long long) (n * 1000 / fps), NULL); img; img = img->next)
            images++;
        if (n * 1000 / fps < to - 2000)
            before = blurs;
    }
    printf("%ld frames, %ld images; %ld blurs, of %lld pixels, %ld of them in its last two seconds\n", frames, images, blurs,
           blurred, blurs - before);
    ass_free_track(t);
    ass_renderer_done(r);
    ass_library_done(lib);
    return 0;
}

// ---- what a script takes

bool __real_ass_shaper_shape(void *shaper, void *text_info);
static long laid_out;

bool __wrap_ass_shaper_shape(void *shaper, void *text_info)
{
    laid_out++;
    return __real_ass_shaper_shape(shaper, text_info);
}

static int work_mode(const char *script, int w, int h, double fps)
{
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *r = renderer(lib, 1);
    ass_set_frame_size(r, w, h);
    ass_set_storage_size(r, w, h);
    ass_set_fonts(r, NULL, "sans-serif", ASS_FONTPROVIDER_AUTODETECT, NULL, 1);
    ASS_Track *t = ass_read_file(lib, (char *)script, NULL);
    if (!t)
        return 2;
    long long to = 0;
    for (int i = 0; i < t->n_events; i++)
        to = FFMAX(to, t->events[i].Start + t->events[i].Duration);
    long images = 0, frames = 0;
    largest = 0;
    for (long n = 0; n * 1000 / fps < to; n++, frames++)
        digest(ass_render_frame(r, t, (long long) (n * 1000 / fps), NULL), &images);
    printf("%ld frames, %ld images; %ld events laid out, %ld blurs, %zu bytes at most in one piece\n",
           frames, images, laid_out, blurs, largest);
    ass_free_track(t);
    ass_renderer_done(r);
    ass_library_done(lib);
    return 0;
}

// ---- an underline

static int line_mode(const char *script, int w, int h)
{
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *r = renderer(lib, 1);
    ass_set_frame_size(r, w, h);
    ass_set_storage_size(r, w, h);
    ass_set_fonts(r, NULL, "sans-serif", ASS_FONTPROVIDER_AUTODETECT, NULL, 1);
    ASS_Track *t = ass_read_file(lib, (char *)script, NULL);
    int *lowest = malloc(w * sizeof(*lowest));
    if (!t || !lowest)
        return 2;
    for (int x = 0; x < w; x++)
        lowest[x] = -1;
    for (ASS_Image *i = ass_render_frame(r, t, 0, NULL); i; i = i->next)
        for (int y = 0; y < i->h; y++)
            for (int x = 0; x < i->w; x++)
                if (i->bitmap[y * i->stride + x] >= 128 && i->dst_x + x >= 0 && i->dst_x + x < w)
                    lowest[i->dst_x + x] = FFMAX(lowest[i->dst_x + x], i->dst_y + y);
    int first = 0, last = w - 1, from = INT_MAX, to = -1, bare = 0;
    while (first < w && lowest[first] < 0)
        first++;
    while (last > first && lowest[last] < 0)
        last--;
    for (int x = first; x <= last; x++) {
        if (lowest[x] < 0) {
            bare++;
            continue;
        }
        from = FFMIN(from, lowest[x]);
        to = FFMAX(to, lowest[x]);
    }
    printf("%d columns, %d with no ink; the lowest ink at rows %d to %d\n", last - first + 1, bare, from, to);
    free(lowest);
    ass_free_track(t);
    ass_renderer_done(r);
    ass_library_done(lib);
    return 0;
}

int main(int argc, char **argv)
{
    if (argc == 5 && !strcmp(argv[1], "line"))
        return line_mode(argv[2], atoi(argv[3]), atoi(argv[4]));
    if (argc == 2 && !strcmp(argv[1], "numbers"))
        return numbers_mode();
    if (argc == 6 && !strcmp(argv[1], "work"))
        return work_mode(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]));
    if ((argc == 6 || argc == 7) && !strcmp(argv[1], "frames"))
        return frames_mode(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]), argc == 7 ? atoi(argv[6]) : 1);
    if (argc == 7 && !strcmp(argv[1], "range"))
        return range_mode(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]), atoi(argv[6]));
    if (argc == 6 && !strcmp(argv[1], "nofont"))
        return nofont_mode(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]));
    if (argc == 7 && !strcmp(argv[1], "scroll"))
        return scroll_mode(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]), atoi(argv[6]));
    fprintf(stderr, "usage: libass-check numbers | frames <script.ass> <w> <h> <fps> [threads] | "
                    "range <script.ass> <w> <h> <fps> <threads> | nofont <script.ass> <w> <h> <fps> | "
                    "scroll <script.ass> <w> <h> <fps> <MB> | work <script.ass> <w> <h> <fps> | line <script.ass> <w> <h>\n");
    return 2;
}
