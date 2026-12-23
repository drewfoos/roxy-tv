// libass-random: made-up scripts with everything libass knows in them (every tag, drawings, clips,
// karaoke, effects, several scripts of letters, shapes far larger than the screen), and between
// the pictures everything a player may do to them: settings, sizes, styles, texts, times, events
// added and let go, another track, fonts looked for again, a jump in the time.
//
// What libass keeps from picture to picture, and what it leaves out because nobody sees it, may
// never show: run.sh subhash builds this against libass without and with the patches that do so
// (libass/0008-0011), and both must say the same for every picture.
//
//   libass-random <first seed> <seeds> <scripts> <pictures> [threads]
//       a line a picture: seed.script.picture, its time, a digest of every image (place, size,
//       colour, every byte), how many images, what was done before it
#include <ass/ass.h>
#include <inttypes.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint64_t state;

static uint64_t rnd(void)
{
    state ^= state << 13;
    state ^= state >> 7;
    state ^= state << 17;
    return state * 0x2545F4914F6CDD1DULL >> 16;
}

static int from_to(int a, int b)
{
    return a + (int) (rnd() % (unsigned) (b - a + 1));
}

static int one_in(int n)
{
    return rnd() % (unsigned) n == 0;
}

// ---- a script

static char *script;
static size_t length, room;
static int width, height;       // the script's own
static int large;               // shapes far larger than the screen
static int drawing;

__attribute__((format(printf, 1, 2)))
static void say(const char *format, ...)
{
    if (length + 512 > room) {
        room = 2 * room + 4096;
        script = realloc(script, room);
    }
    va_list args;
    va_start(args, format);
    length += vsnprintf(script + length, room - length, format, args);
    va_end(args);
}

static const char *const words[] = {
    "Hello", "world", "a", "quick", "WAVE", "fi", "1234", "...", "- ", " ", "\\N", "\\n", "\\h",
    "\xC3\xA9t\xC3\xA9", "\xD8\xB3\xD9\x84\xD8\xA7\xD9\x85", "\xE3\x81\x82\xE3\x81\x84", "\xE2\x99\xAA", "jy", "Ag",
};
static const char *const fonts[] = {"DejaVu Sans", "DejaVu Serif", "DejaVu Sans Mono", "No Such Font"};
#define ANY(list) list[from_to(0, sizeof(list) / sizeof(*list) - 1)]

static void shape(void)
{
    int far = large ? (one_in(6) ? 4000 : 1500) : 200;
    say("m %d %d ", from_to(-far, far), from_to(-far, far));
    for (int n = from_to(1, 5); n; n--) {
        if (one_in(3))
            say("b %d %d %d %d %d %d ", from_to(-far, far), from_to(-far, far), from_to(-far, far),
                from_to(-far, far), from_to(-far, far), from_to(-far, far));
        else
            say("l %d %d %d %d ", from_to(-far, far), from_to(-far, far), from_to(-far, far), from_to(-far, far));
    }
}

static int x(void) { return from_to(-width / 2, width * 3 / 2); }
static int y(void) { return from_to(-height / 2, height * 3 / 2); }

static void tag(int changing)
{
    switch (from_to(0, changing ? 15 : 31)) {
    case 0: say("\\fs%d", from_to(8, large ? 200 : 90)); break;
    case 1: say("\\fscx%d", from_to(40, 300)); break;
    case 2: say("\\fscy%d", from_to(40, 300)); break;
    case 3: say("\\fsp%d", from_to(-3, 15)); break;
    case 4: say("\\frz%d", from_to(-360, 360)); break;
    case 5: say("\\fr%c%d", one_in(2) ? 'x' : 'y', from_to(-45, 45)); break;
    case 6: say("\\fa%c%.1f", one_in(2) ? 'x' : 'y', from_to(-10, 10) / 10.); break;
    case 7: say("\\bord%.1f", from_to(0, 80) / 10.); break;
    case 8: say("\\%cbord%d", one_in(2) ? 'x' : 'y', from_to(0, 12)); break;
    case 9: say("\\shad%.1f", from_to(0, 90) / 10.); break;
    case 10: say("\\%cshad%d", one_in(2) ? 'x' : 'y', from_to(-40, 40)); break;
    case 11: say("\\blur%.1f", one_in(3) ? from_to(0, 300) / 10. : from_to(0, 30) / 10.); break;
    case 12: say("\\be%d", from_to(0, 5)); break;
    case 13: say("\\%dc&H%06X&", from_to(1, 4), (unsigned) (rnd() & 0xffffff)); break;
    case 14: say("\\%da&H%02X&", from_to(1, 4), one_in(2) ? 255 : from_to(0, 255)); break;
    case 15: say("\\%sclip(%d,%d,%d,%d)", one_in(3) ? "i" : "", from_to(0, width / 2), from_to(0, height / 2),
                 from_to(width / 2, width), from_to(height / 2, height)); break;
    case 16: say("\\pos(%d,%d)", x(), y()); break;
    case 17: say("\\move(%d,%d,%d,%d)", x(), y(), x(), y()); break;
    case 18: say("\\move(%d,%d,%d,%d,%d,%d)", x(), y(), x(), y(), from_to(0, 500), from_to(500, 1500)); break;
    case 19: say("\\org(%d,%d)", x(), y()); break;
    case 20: say("\\fad(%d,%d)", from_to(0, 800), from_to(0, 800)); break;
    case 21: say("\\an%d", from_to(1, 9)); break;
    case 22: say("\\k%s%d", one_in(3) ? "" : one_in(2) ? "f" : "o", from_to(0, 60)); break;
    case 23: say("\\fn%s", ANY(fonts)); break;
    case 24: say("\\r%s", one_in(2) ? "" : "Two"); break;
    case 25: say("\\q%d", from_to(0, 3)); break;
    case 26: say("\\%c%d", "bius"[from_to(0, 3)], from_to(0, 1)); break;
    case 27: say("\\alpha&H%02X&", one_in(3) ? 255 : from_to(0, 255)); break;
    case 28:
        say("\\t(%d,%d,", from_to(0, 800), from_to(800, 2000));
        for (int n = from_to(1, 3); n; n--)
            tag(1);
        say(")");
        break;
    case 29: say("\\%sclip(", one_in(2) ? "i" : ""); shape(); say(")"); break;
    case 30: say("\\pbo%d", from_to(-50, 50)); break;
    default: drawing = !drawing; say("\\p%d", drawing ? from_to(1, 3) : 0);
    }
}

static void text(void)
{
    drawing = 0;
    for (int n = from_to(1, 5); n; n--) {
        if (!one_in(3)) {
            say("{");
            for (int k = from_to(1, 5); k; k--)
                tag(0);
            say("}");
        }
        if (drawing)
            shape();
        else
            for (int k = from_to(1, 5); k; k--)
                say("%s%s", ANY(words), one_in(2) ? " " : "");
    }
}

static unsigned colour(int clear_one_in)
{
    return (unsigned) (rnd() & 0xffffff) | (one_in(clear_one_in) ? 0xffu : one_in(2) ? 0x60u : 0) << 24;
}

static void style(const char *name)
{
    static const int borders[] = {1, 1, 1, 3, 4};
    say("Style: %s,%s,%d,&H%08X,&H%08X,&H%08X,&H%08X,%d,%d,0,0,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,1\n", name,
        ANY(fonts), from_to(20, 90), colour(4), colour(3), colour(3), colour(3), -one_in(2), -one_in(4),
        from_to(80, 120), from_to(80, 120), one_in(3) ? from_to(0, 9) : 0, one_in(6) ? from_to(0, 90) : 0,
        ANY(borders), from_to(0, 5), from_to(0, 5), from_to(1, 9), from_to(0, 60), from_to(0, 60), from_to(0, 60));
}

static void event(void)
{
    int start = from_to(0, 200), end = start + from_to(20, 400);
    say("Dialogue: %d,0:00:%02d.%02d,0:00:%02d.%02d,%s,,0,0,%d,", from_to(0, 3), start / 100, start % 100,
        end / 100, end % 100, one_in(3) ? "Two" : "Default", one_in(3) ? from_to(0, 90) : 0);
    if (one_in(8))
        say("Banner;%d;%d;%d", from_to(1, 50), from_to(0, 1), from_to(0, 50));
    else if (one_in(8))
        say("Scroll %s;%d;%d;%d", one_in(2) ? "up" : "down", from_to(0, 200), from_to(200, 700), from_to(1, 40));
    say(",");
    text();
    say("\n");
}

static ASS_Track *track(ASS_Library *lib)
{
    length = 0;
    say("[Script Info]\nScriptType: v4.00+\nPlayResX: %d\nPlayResY: %d\nWrapStyle: %d\nScaledBorderAndShadow: %s\n%s\n"
        "[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, "
        "Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, "
        "MarginR, MarginV, Encoding\n", width, height, from_to(0, 3), one_in(3) ? "no" : "yes",
        one_in(3) ? "Collisions: Reverse\n" : "");
    style("Default");
    style("Two");
    say("\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");
    for (int n = from_to(2, 14); n; n--)
        event();
    return ass_read_memory(lib, script, length, NULL);
}

// ---- what a player may do between two pictures

static const char *something(ASS_Library *lib, ASS_Renderer *r, ASS_Track **t, ASS_Track **other, long long now)
{
    ASS_Track *a = *t;
    ASS_Event *e = a->n_events ? &a->events[from_to(0, a->n_events - 1)] : NULL;
    ASS_Style *s = &a->styles[from_to(0, a->n_styles - 1)];
    switch (from_to(0, 29)) {
    case 0: { int m = from_to(-40, 80); ass_set_margins(r, m, m / 2, 0, m); return "margins"; }
    case 1: ass_set_use_margins(r, from_to(0, 1)); return "use margins";
    case 2: ass_set_font_scale(r, one_in(2) ? 1 : from_to(5, 20) / 10.); return "font scale";
    case 3: ass_set_line_spacing(r, from_to(0, 20)); return "line spacing";
    case 4: ass_set_line_position(r, one_in(2) ? 0 : from_to(0, 100)); return "line position";
    case 5: { int k = from_to(0, 2); ass_set_frame_size(r, width - k * 32, height - k * 18); return "size"; }
    case 6: ass_set_storage_size(r, from_to(0, 1) * width, from_to(0, 1) * height); return "storage size";
    case 7: ass_set_pixel_aspect(r, one_in(2) ? 0 : from_to(8, 13) / 10.); return "aspect";
    case 8: ass_set_hinting(r, from_to(0, 3)); return "hinting";
    case 9: ass_set_shaper(r, from_to(0, 1)); return "shaper";
    case 10: ass_set_cache_limits(r, from_to(1, 1000), from_to(1, 80)); return "limits";
    case 11: ass_set_fonts(r, NULL, one_in(2) ? "sans-serif" : "DejaVu Sans Mono", ASS_FONTPROVIDER_AUTODETECT, NULL, 1); return "fonts";
    case 12: {
        ASS_Style o = *s;
        o.FontSize = from_to(20, 60);
        o.Outline = from_to(0, 4);
        ass_set_selective_style_override(r, &o);
        ass_set_selective_style_override_enabled(r, one_in(2) ? 0 : 1 << from_to(0, 11));
        return "style override";
    }
    case 13: s->FontSize = from_to(10, 90); return "style size";
    case 14: s->PrimaryColour = rnd(); s->OutlineColour = rnd(); return "style colours";
    case 15: s->BorderStyle = one_in(2) ? 1 : from_to(3, 4); s->Outline = from_to(0, 6); s->Shadow = from_to(0, 6); return "style border";
    case 16:
        s->BorderStyle = 3;
        s->Outline = one_in(2) ? 0 : from_to(1, 6);
        s->Shadow = from_to(0, 9);
        s->BackColour = one_in(2) ? rnd() | 255 : rnd() & ~255u;
        s->PrimaryColour = one_in(3) ? rnd() | 255 : rnd() & ~255u;
        return "style box";
    case 17: free(s->FontName); s->FontName = strdup(ANY(fonts)); return "style font";
    case 18: a->PlayResX = one_in(2) ? width : width * 2 / 3; return "script width";
    case 19: a->WrapStyle = from_to(0, 3); return "wrap style";
    case 20: a->ScaledBorderAndShadow = !a->ScaledBorderAndShadow; return "scaled borders";
    case 21: {
        char chunk[4096];
        length = 0;
        say("%d,%d,Default,,0,0,0,,", from_to(100, 9999), from_to(0, 2));
        text();
        snprintf(chunk, sizeof(chunk), "%s", script);
        ass_process_chunk(a, chunk, strlen(chunk), now + from_to(0, 300), from_to(1, 2000));
        return "an event more";
    }
    case 22:
        if (a->n_events > 1) {
            int n = from_to(1, a->n_events - 1);
            for (int i = 0; i < n; i++)
                ass_free_event(a, i);
            memmove(a->events, a->events + n, (a->n_events - n) * sizeof(*a->events));
            a->n_events -= n;
        }
        return "events let go";
    case 23:
        if (*other) {
            *t = *other;
            *other = a;
        } else {
            *other = a;
            *t = track(lib);
        }
        return "another track";
    }
    if (!e)
        return "";
    switch (from_to(0, 5)) {
    case 0: free(e->Text); length = 0; say("%s", ""); text(); e->Text = strdup(script); return "a text";
    case 1: if (*e->Text) e->Text[strlen(e->Text) - 1] = 'x'; return "a letter in place";
    case 2: e->Duration = from_to(1, 4000); return "a duration";
    case 3: e->Layer = from_to(0, 3); return "a layer";
    case 4: e->MarginL = from_to(0, 50); e->MarginV = from_to(0, 90); return "an event's margins";
    default: e->Style = from_to(0, a->n_styles - 1); return "an event's style";
    }
}

// ---- the pictures

static uint64_t fnv(uint64_t h, const void *p, size_t n)
{
    const unsigned char *b = p;
    for (size_t i = 0; i < n; i++) {
        h ^= b[i];
        h *= 0x100000001b3ULL;
    }
    return h;
}

static void quiet(int level, const char *format, va_list args, void *data)
{
    (void) level; (void) format; (void) args; (void) data;
}

int main(int argc, char **argv)
{
    if (argc < 5) {
        fprintf(stderr, "usage: libass-random <first seed> <seeds> <scripts> <pictures> [threads]\n");
        return 2;
    }
    int first = atoi(argv[1]), seeds = atoi(argv[2]), scripts = atoi(argv[3]), pictures = atoi(argv[4]);
    for (int k = 0; k < seeds * scripts; k++) {
        int seed = first + k / scripts;
        state = seed * 1000003ULL + (k % scripts) * 7919ULL + 88172645463325252ULL;
        for (int i = 0; i < 8; i++)
            rnd();
        width = one_in(6) ? 1920 : 640;
        height = width * 9 / 16;
        large = one_in(4);

        ASS_Library *lib = ass_library_init();
        ass_set_message_cb(lib, quiet, NULL);
        ASS_Renderer *r = ass_renderer_init(lib);
        ass_set_threads(r, argc > 5 ? atoi(argv[5]) : 1);
        ass_set_frame_size(r, width, height);
        if (one_in(2))
            ass_set_storage_size(r, width, height);
        ass_set_fonts(r, NULL, "sans-serif", ASS_FONTPROVIDER_AUTODETECT, NULL, 1);
        if (one_in(2))
            ass_set_cache_limits(r, one_in(3) ? 5 : 1000, from_to(1, 80));
        ASS_Track *t = track(lib), *other = NULL;
        int calm = one_in(3);       // nothing but the time changes
        long long now = from_to(0, 1500);
        for (int n = 0; n < pictures; n++) {
            const char *what = calm || !one_in(5) ? "" : something(lib, r, &t, &other, now);
            now += one_in(12) ? from_to(-3000, 3000) : one_in(6) ? 0 : 42;
            if (now < 0)
                now = 0;
            uint64_t h = 0xcbf29ce484222325ULL;
            int images = 0;
            for (ASS_Image *i = ass_render_frame(r, t, now, NULL); i; i = i->next, images++) {
                int says[5] = {i->w, i->h, i->dst_x, i->dst_y, (int) i->color};
                h = fnv(h, says, sizeof(says));
                for (int row = 0; row < i->h; row++)
                    h = fnv(h, i->bitmap + (size_t) row * i->stride, i->w);
            }
            printf("%d.%d.%d %lld %016" PRIx64 " %d %s\n", seed, k % scripts, n, now, h, images, what);
        }
        ass_free_track(t);
        if (other)
            ass_free_track(other);
        ass_renderer_done(r);
        ass_library_done(lib);
        fflush(stdout);
    }
    free(script);
    return 0;
}
