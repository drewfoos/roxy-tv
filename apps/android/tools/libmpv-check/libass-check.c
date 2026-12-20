// libass-check: what libass/0002 (no 64-bit division for every event) may not change. Built
// twice by run.sh subhash, against libass with the patches before it and with it, from libass's
// own sources (the cache and the reader of numbers are not in its public interface). Each mode
// prints lines; libass-check.py compares the two builds' lines.
//
//   libass-check cache     a cache of libass's own kind driven through 400,000 lookups, cuts and
//                          an emptying, with five kinds of hashes: for every lookup whether it was
//                          found, and HOW MANY ENTRIES OF ITS BUCKET WERE LOOKED AT FIRST (that is
//                          the bucket: the same count for every lookup means every key went to
//                          the bucket it went to before), what each cut took out and in which
//                          order, and the order the emptying took the rest out in (the buckets'
//                          own order)
//   libass-check numbers   libass's reading of whole numbers (the arguments of every tag, colours,
//                          alphas) against the C library's strtoll() held to 32 bits, which it
//                          replaced: the same number, and the same place to read on from, for a
//                          table of cases and two million made-up texts
//   libass-check frames <script.ass> <w> <h> <fps>
//                          every image of every frame of a script: a digest of place, size, colour
//                          and every byte
#include "config.h"
#include "ass_compat.h"

#include <inttypes.h>
#include <ft2build.h>
#include FT_OUTLINE_H

#include "ass.h"
#include "ass_utils.h"
#include "ass_font.h"
#include "ass_outline.h"
#include "ass_cache.h"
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

// ---- cache

struct key {
    uint32_t id;
    uint64_t hash;
};

static long made, looked, gone;
static uint64_t gone_order;

static ass_hashcode key_hash(void *key, ass_hashcode hval)
{
    (void) hval;
    return ((struct key *) key)->hash;
}

static bool key_same(void *a, void *b)
{
    looked++;
    return ((struct key *) a)->id == ((struct key *) b)->id;
}

static bool key_move(void *dst, void *src)
{
    if (dst)
        memcpy(dst, src, sizeof(struct key));
    return true;
}

static size_t value_make(void *key, void *value, void *priv)
{
    (void) priv;
    uint32_t id = ((struct key *) key)->id;
    *(uint32_t *) value = id * 2654435761u;
    made++;
    return 1 + id % 64;     // 1 is the cache's "takes no room" size: some entries have it
}

static void value_end(void *key, void *value)
{
    (void) value;
    gone++;
    gone_order = fnv(gone_order, &((struct key *) key)->id, 4);
}

static uint64_t mix(uint64_t x)
{
    x += 0x9e3779b97f4a7c15ULL;
    x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9ULL;
    x = (x ^ (x >> 27)) * 0x94d049bb133111ebULL;
    return x ^ (x >> 31);
}

// The kinds of hashes: well mixed (what libass's own are), and ones a careless way to pick the
// bucket would send all to one bucket or spread otherwise.
static uint64_t hash_of(int kind, uint32_t id)
{
    uint64_t m = mix(id);
    switch (kind) {
    case 0: return m;                                           // well mixed
    case 1: return (m << 32) | 0x12345678;                      // only the upper half differs
    case 2: return (m & 0xFFFFFFFF) | 0xABCDEF0100000000ULL;    // only the lower half differs
    case 3: return (m << 32) | (m & 0xFFFFFFFF);                // both halves the same
    default: return id % 3 ? (uint64_t) id * 0xFFFF             // multiples of the bucket count,
                           : UINT64_MAX - (uint64_t) id * 0xFFFF; // and the same down from 2^64
    }
}

static const CacheDesc check_desc = {
    .hash_func = key_hash,
    .compare_func = key_same,
    .key_move_func = key_move,
    .construct_func = value_make,
    .destruct_func = value_end,
    .key_size = sizeof(struct key),
    .value_size = sizeof(uint32_t),
};

static int cache_mode(void)
{
    static const char *names[] = {"well mixed", "upper half only", "lower half only", "halves the same",
                                  "multiples of the bucket count"};
    for (int kind = 0; kind < 5; kind++) {
        Cache *cache = ass_cache_create(&check_desc);
        made = looked = gone = 0;
        long found = 0, most = 0;
        uint64_t story = 0xcbf29ce484222325ULL;
        void *held[64] = {0};
        for (long n = 0; n < 80000; n++) {
            uint64_t r = rnd();
            // Seven of ten lookups are of 2,000 keys asked again and again, the others of 150,000.
            struct key key = { .id = (uint32_t) ((r >> 8) % 10 < 7 ? (r >> 16) % 2000 : (r >> 16) % 150000) };
            key.hash = hash_of(kind, key.id);
            long made_before = made, looked_before = looked;
            uint32_t *value = ass_cache_get(cache, &key, NULL);
            long step[4] = { key.id, made != made_before, looked - looked_before, value ? *value : -1 };
            story = fnv(story, step, sizeof(step));
            found += made == made_before;
            if (looked - looked_before > most)
                most = looked - looked_before;
            if (r % 97 == 0) {              // some are held on to past the cuts, as a frame's images are
                int slot = (r >> 40) % 64;
                ass_cache_dec_ref(held[slot]);
                ass_cache_inc_ref(value);
                held[slot] = value;
            }
            if (n % 5000 == 4999) {
                gone_order = 0xcbf29ce484222325ULL;
                long gone_before = gone;
                ass_cache_cut(cache, 60000);
                long cut[2] = { gone - gone_before, (long) (gone_order & 0x7fffffff) };
                story = fnv(story, cut, sizeof(cut));
            }
        }
        printf("%s: 80000 lookups, %ld found, %ld made, %ld entries looked at (most for one lookup: %ld), "
               "%ld taken out by the cuts; all of it: %016llx\n", names[kind], found, made, looked, most, gone,
               (unsigned long long) story);
        gone_order = 0xcbf29ce484222325ULL;
        long gone_before = gone;
        ass_cache_empty(cache);
        printf("%s: emptied, %ld more taken out, in the order %016llx\n", names[kind], gone - gone_before,
               (unsigned long long) gone_order);
        for (int i = 0; i < 64; i++)
            ass_cache_dec_ref(held[i]);
        ass_cache_done(cache);
    }
    return 0;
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

static int frames_mode(const char *script, int w, int h, double fps)
{
    ASS_Library *lib = ass_library_init();
    ass_set_message_cb(lib, quiet, NULL);
    ASS_Renderer *r = ass_renderer_init(lib);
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
        for (ASS_Image *i = img; i; i = i->next) {
            int f[5] = { i->w, i->h, i->dst_x, i->dst_y, (int) i->color };
            d = fnv(d, f, sizeof(f));
            for (int y = 0; y < i->h; y++)
                d = fnv(d, i->bitmap + (size_t) y * i->stride, i->w);
            images++;
        }
        frames++;
    }
    printf("%ld frames, %ld images, all of them: %016llx | %.0f ms\n", frames, images, (unsigned long long) d, took);
    ass_free_track(t);
    ass_renderer_done(r);
    ass_library_done(lib);
    return 0;
}

int main(int argc, char **argv)
{
    if (argc == 2 && !strcmp(argv[1], "cache"))
        return cache_mode();
    if (argc == 2 && !strcmp(argv[1], "numbers"))
        return numbers_mode();
    if (argc == 6 && !strcmp(argv[1], "frames"))
        return frames_mode(argv[2], atoi(argv[3]), atoi(argv[4]), atof(argv[5]));
    fprintf(stderr, "usage: libass-check cache | numbers | frames <script.ass> <w> <h> <fps>\n");
    return 2;
}
