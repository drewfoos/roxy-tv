"""Roxy's libass (run.sh subhash): libass/0001-0012 against the 0.17.5 release.

usage: libass-check.py <work folder>

In the work folder: libass (the AAR's libass with Roxy's patches, as run.sh applied them),
libass-before (the 0.17.5 release as it is) and libass-0007 (with the patches up to 0007). In the container: the NDK at /ndk and the headers
of the AAR's 32-bit ARM build at /armhdr (run.sh mounts them).

The patches: 0001 upstream's fixes since 0.17.5 (among them a drawing coordinate that overflowed
int32 math and two double frees; the cache's buckets a power of two), 0002 the threads of
libass PR #793 with the rest of the libass Roxy's web already runs (jassub's: among it a reader
of whole numbers without strtoll()), 0003 Roxy's ass_frame_static_range(), kept per event so
that it holds when events are rendered on several threads at once, 0004 a font's lock that may be
taken again by the thread that holds it, 0005 the blur with NEON on 32-bit ARM, 0006 a font's lock
destroyed once, 0007 more of what may be kept for finished lines, 0008 letters drawn with NEON on
32-bit ARM, 0009 its blurs in fewer passes and less memory, 0010 events that stand still not
rendered again, 0011 nothing made that nobody sees, 0012 libass's own fixes since 0001.

Checks:
  1. On 32-bit ARM (the TV's processor, where a 64-bit division is a call into the compiler's
     library) the cache asks for no 64-bit division and the tag reader for no strtoll(): both
     files compiled by the NDK's compiler, what they ask for looked at. (0.17.5: the bucket was a
     64-bit hash's remainder by 65,535, and strtoll() for every number of a tag: a fifth of the
     time a frame of a sign of 5,000 events took there.)
  2. Numbers are read as 0.17.5 read them (strtoll() held to 32 bits), for a table of cases and
     two million made-up texts.
  3. A script is rendered the same as by 0.17.5: every image of every frame of a made-up script
     (moves, fades, karaoke, \\t, tags with numbers of every kind), on one thread and on four.
  4. A glyph the style's font lacks is rendered from a fallback font (libass/0004: with the
     HarfBuzz the AAR has, the thread waited for itself for good, its font's lock taken again).
  5. The frame's static range holds on four threads: a renderer on four threads asked only when
     the time is outside the range it gave for the frame it rendered last shows every frame as
     one asked for every frame on one thread does.
  6. libass/0005: libass's own checks of its filters (checkasm: random pictures of random sizes,
     the C filters against the fast ones, and nothing written outside), built by the NDK for
     32-bit ARM and run there (qemu-arm): the blur is the fast one and gives what the C one gives,
     bit for bit. (libass has assembly for x86 and 64-bit ARM only: the TV, whose app is 32-bit,
     spent most of a heavy sign's frame in the C blur.)
  7. libass/0006: a script rendered with no font to be had and let go destroys no lock that is not
     one (a font no face of which opened destroyed its lock twice, and Android ended the program:
     "pthread_mutex_destroy called on a destroyed mutex").
  8. libass/0007: a page of blurred text that scrolls (three layers, as My Dress-Up Darling S01E07
     has at 12:38) is hardly blurred any more in its last two seconds, with the limit the app sets on
     the TV (80 MB): each place it can stand at is made once and kept, and no more is blurred in
     all than before 0008-0011. (With a third of the limit for them, each was let go just before
     it was wanted again, and every frame was drawn anew.)
  9. libass/0008-0011 change no picture: made-up scripts with every tag libass knows, and between
     the pictures everything a player may do to them (libass-random.c), rendered as libass-0007
     does, on one thread and on four, and some of them as 32-bit ARM code (qemu-arm).
 10. libass/0009: whole blurs of random bitmaps as 32-bit ARM code, NEON against C: the same
     (libass-blur-check.c); a slight one asks for less memory besides its result than that is.
 11. libass/0010: beside a line that moves, forty that stand still are laid out once, not for every
     picture.
 12. libass/0011: lines that are fully transparent, off the screen or outside of their clip are not
     blurred; of a line many times as wide as the screen only what shows is put together.
 13. libass/0011: what is beginning to appear (a fade, an alpha or a clip that changes) is made at its
     first moment, though nothing of it shows yet: mpv renders that moment ahead of time. (Left out as
     what nobody sees, the first picture of a line that fades in had its whole blur to do, and at the
     TV's speed came a picture late: Call of the Night S01E02, 18:11.)
 14. libass/0012: an underline goes on in one piece under a letter another font had to stand in for
     (a font made here, with an underline of its own far lower and three times as thick).
 15. libass/0012: a drawing is drawn with no font to be had.
 16. libass/0012: made-up scripts, and one with numbers far past what a whole number holds in every
     place one can stand, rendered by a libass built with the compiler's own checks (memory, and
     arithmetic that has no meaning in C): they say nothing.
Exit status 0 = all passed.
"""
import os
import re
import struct
import subprocess
import sys

W = sys.argv[1]
failures = 0

HEAD = """[Script Info]
ScriptType: v4.00+
WrapStyle: 0
ScaledBorderAndShadow: yes
PlayResX: 1280
PlayResY: 720

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,DejaVu Sans,48,&H00FFFFFF,&H000000FF,&H00101010,&H80000000,0,0,0,0,100,100,0,0,1,2,1,2,20,20,20,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


def sh(cmd, **more):
    return subprocess.run(cmd, shell=True, capture_output=True, text=True, **more)


def signature(src):
    """How that libass's blur is called (libass/0011 changed it): for the C files that call it."""
    with open(os.path.join(src, "libass", "ass_bitmap.h"), encoding="utf-8") as f:
        return "-DBLUR_HAS_VIEW" if "bool *view" in f.read() else ""


def built(which):
    """libass of that folder as a static library, and libass-check against it and its own headers."""
    src = os.path.join(W, which)
    b, prefix = os.path.join(src, "build-check"), os.path.join(W, "prefix-" + which)
    made = sh("cd %s && meson setup %s --buildtype=release --default-library=static --prefix=%s -Dasm=disabled "
              "-Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled -Dcheckasm=disabled && "
              "ninja -C %s install" % (src, b, prefix, b))
    if made.returncode:
        raise RuntimeError("libass (%s) did not build: %s" % (which, (made.stdout + made.stderr)[-600:]))
    exe = os.path.join(W, "libass-check-" + which)
    made = sh("gcc -O2 -Wall -D_GNU_SOURCE %s -Wl,--wrap=pthread_mutex_init,--wrap=pthread_mutex_destroy,--wrap=ass_gaussian_blur,--wrap=ass_shaper_shape,--wrap=ass_aligned_alloc -o %s /h/libass-check.c -I%s/libass -I%s $(PKG_CONFIG_PATH=%s/lib/x86_64-linux-gnu/pkgconfig "
              "pkg-config --cflags --libs --static libass) -lm" % (signature(src), exe, src, b, prefix))
    if made.returncode:
        raise RuntimeError("libass-check (%s) did not build: %s" % (which, made.stderr[-600:]))
    return exe, b


def script(path):
    """Events whose tags carry numbers of every kind the reader meets."""
    def stamp(cs):
        return "%d:%02d:%02d.%02d" % (cs // 360000, cs // 6000 % 60, cs // 100 % 60, cs % 100)
    lines = []
    tags = ["\\pos(%d,%d)", "\\move(%d,%d,640,-40)", "\\an5\\pos(%d,%d)\\frz-30\\fscx150\\fscy+80",
            "\\pos(%d,%d)\\c&HFF8040&\\3c&H0x102030&\\1a&H40&\\3a&h80&", "\\pos(%d,%d)\\fad(200,300)\\blur2\\bord04",
            "\\pos(%d,%d)\\t(0,800,\\fs72\\c&H00FFFF&)\\shad-3", "\\pos(%d,%d)\\clip(100,50,900,600)\\fad(99999999999999999999,0)\\k99999999999999999999",
            "\\pos(%d,%d)\\alpha&HA0&\\be 2\\fsp-2", "\\pos(%d,%d)\\k20\\K 30\\kf40\\c&HFFFFFFFFFF&", "\\pos(%d,%d)\\q2\\b700\\i1\\u1\\fe0",
            "\\pos(%d,%d)\\c&H-1&\\1a&H1FF&\\fs+12", "\\pos(%d,%d)\\org(640,360)\\frx10\\fry-10\\be-2147483649\\q2147483648"]
    for i in range(240):
        start = i * 5
        text = "{%s}Line %d of numbers" % (tags[i % len(tags)] % (80 + (i * 37) % 1100, 60 + (i * 53) % 600), i)
        lines.append("Dialogue: %d,%s,%s,Default,,0,0,0,,%s\n" % (i % 7, stamp(start), stamp(start + 180), text))
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join(lines))


def ranges(path):
    """Events that stand for long, with others that move, fade, fill as karaoke and change
    across them: a frame's range must be narrowed by each of them."""
    def stamp(cs):
        return "%d:%02d:%02d.%02d" % (cs // 360000, cs // 6000 % 60, cs // 100 % 60, cs % 100)
    ev = [(0, 1400, "{\\an7\\pos(40,40)}a sign that stands"),
          (200, 600, "{\\an5\\move(200,300,900,300,100,300)}a line that moves in its middle"),
          (500, 800, "{\\fad(400,600)}a line that fades in and out"),
          (850, 1100, "{\\an4\\k50\\kf80\\K40}ka ra o ke"),
          (1000, 1300, "{\\an6\\t(800,1600,\\fscx160\\c&H00FF00&)}a line that changes"),
          (1150, 1350, "{\\an8\\move(100,100,600,500)}one more that moves")]
    lines = ["Dialogue: %d,%s,%s,Default,,0,0,0,,%s\n" % (i, stamp(a), stamp(b), t) for i, (a, b, t) in enumerate(ev)]
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join(lines))


def scroll(path):
    """A page of text in three layers (the letters, their border, a wide glow) that moves up."""
    words = ("A day in June. She invited her classmate, for whom she has feelings, into her room to lend him some "
             "films. However, before she realized, the two were sitting down next to each other on the sofa. It turned "
             "into a date watching films in her room. Her heart beat faster with an excitement she could not suppress. "
             "The two of them alone in a room, watching films. Surely something will happen...")
    looks = ("\\blur1", "\\bord4.5\\blur1", "\\bord4.5\\3a&HB0&\\blur10")
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD.replace("PlayResX: 1280", "PlayResX: 1920").replace("PlayResY: 720", "PlayResY: 1080") +
                "".join("Dialogue: %d,0:00:00.00,0:00:08.55,Default,,490,500,0,,{\\an5\\shad0\\bord0\\fs62\\move(1442,1553,1442,488)%s}%s\n"
                        % (2 - i, look, words) for i, look in enumerate(looks)))


def still(path):
    """Forty lines that stand (each with a blur, a border and a shadow), and one that moves."""
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join("Dialogue: 0,0:00:00.00,0:00:04.00,Default,,0,0,0,,{\\an5\\pos(%d,%d)\\blur1}Stands %d\n"
                               % (160 + 320 * (i % 4), 40 + 60 * (i // 4), i) for i in range(40)) +
                "Dialogue: 1,0:00:00.00,0:00:04.00,Default,,0,0,0,,{\\an5\\move(100,680,1100,680)}Moves\n")


def unseen(path):
    """Blurred lines nobody sees: fully transparent, off the screen, outside of their clip."""
    hidden = ("\\pos(640,300)\\alpha&HFF&", "\\pos(640,1400)", "\\pos(-900,300)", "\\pos(640,300)\\clip(0,600,200,700)")
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join("Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\an5\\blur%d%s}Nobody sees this\n"
                               % (2 + i, tags) for i, tags in enumerate(hidden)))


def appearing(path):
    """Blurred lines at the first moment of their coming: a fade, and an alpha and a clip that change. Nothing
    of them shows yet, and a player renders that moment ahead of time so that the next picture is ready."""
    coming = ("\\pos(640,150)\\fad(200,0)", "\\pos(640,350)\\alpha&HFF&\\t(0,200,\\alpha&H00&)",
              "\\pos(640,550)\\clip(0,0,0,0)\\t(0,200,\\clip(0,0,1280,720))")
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join("Dialogue: 0,0:00:00.00,0:00:00.04,Default,,0,0,0,,{\\an5\\blur%d%s}Comes\n"
                               % (2 + i, tags) for i, tags in enumerate(coming)))


def wide(path):
    """A blurred line some fifteen times as wide as the screen, of which the middle shows."""
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\q2\\an5\\pos(640,360)\\blur4\\fs300}%s\n" % ("wide " * 26))


def another_underline(folder):
    """A folder of two fonts: DejaVu Serif, and DejaVu Sans with an underline much lower and thicker."""
    os.makedirs(folder, exist_ok=True)
    at = "/usr/share/fonts/truetype/dejavu/"
    with open(at + "DejaVuSerif.ttf", "rb") as f, open(os.path.join(folder, "serif.ttf"), "wb") as g:
        g.write(f.read())
    with open(at + "DejaVuSans.ttf", "rb") as f:
        font = bytearray(f.read())
    for k in range(struct.unpack(">H", font[4:6])[0]):
        tag, _, offset, _ = struct.unpack(">4sIII", font[12 + 16 * k:28 + 16 * k])
        if tag == b"post":
            font[offset + 8:offset + 12] = struct.pack(">hh", -500, 270)
    with open(os.path.join(folder, "sans.ttf"), "wb") as f:
        f.write(font)
    conf = os.path.join(folder, "fonts.conf")
    with open(conf, "w", encoding="utf-8") as f:
        f.write('<?xml version="1.0"?><!DOCTYPE fontconfig SYSTEM "fonts.dtd"><fontconfig><dir>%s</dir>'
                "<cachedir>%s/cache</cachedir></fontconfig>" % (folder, folder))
    return conf


def huge(path):
    """Numbers far past 32 bits (and past what a double's whole part may be turned into) wherever one can stand."""
    n = "99999999999999999999"
    texts = ["{\\k%s}a{\\kf%s}b{\\ko%s}c" % (n, n, n), "{\\kf2147483647\\fsp2147483647}karaoke{\\kf2147483647}{\\k-2147483648}far",
             "{\\b2147483647}weight{\\b-2147483648}none", "{\\pos(%s,-%s)}away" % (n, n), "{\\fsp%s}space out" % n,
             "{\\fax%s\\fay%s}sheared" % (n, n), "{\\frz%s\\frx%s\\org(%s,%s)}turned" % (n, n, n, n), "{\\pbo%s\\p1}m 0 0 l %s 0 %s %s{\\p0}x" % (n, n, n, n),
             "{\\bord%s\\shad%s\\blur%s\\be%s}wide" % (n, n, n, n), "{\\fs%s}large" % n, "{\\fscx%s\\fscy%s}large" % (n, n),
             "{\\move(%s,0,-%s,%s,0,%s)}moves" % (n, n, n, n), "{\\u1\\s1\\fay2147483647}line \u2603 through"]
    effects = ["", "Banner;%s;0;%s" % (n, n), "Banner;-2147483648;1;0", "Scroll up;%s;-%s;%s" % (n, n, n), "Scroll down;0;0;2147483647",
               "Banner;0.0000000001", "Scroll up;0;100;-2147483648"]
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join("Dialogue: 0,0:00:0%d.00,0:00:0%d.40,Default,,0,0,0,%s,%s\n" % (k // 2 % 9, k // 2 % 9, effects[k % len(effects)], text)
                               for k, text in enumerate(texts * 3)))


def watched(which):
    """libass-random and libass-check against that folder's libass, all of it built with the compiler's checks."""
    src = os.path.join(W, which)
    b, prefix = os.path.join(src, "build-watched"), os.path.join(W, "prefix-watched-" + which)
    flags = "-fsanitize=address,undefined -fno-omit-frame-pointer"
    made = sh("cd %s && meson setup %s --buildtype=debugoptimized --default-library=static --prefix=%s -Dasm=disabled -Db_lundef=false "
              "-Db_sanitize=address,undefined -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled -Dcheckasm=disabled && "
              "ninja -C %s install" % (src, b, prefix, b))
    if made.returncode:
        raise RuntimeError("libass (%s, watched) did not build: %s" % (which, (made.stdout + made.stderr)[-600:]))
    pkg = "$(PKG_CONFIG_PATH=%s/lib/x86_64-linux-gnu/pkgconfig pkg-config --cflags --libs --static libass) -lm" % prefix
    exes = [os.path.join(W, "watched-" + n) for n in ("random", "check")]
    made = sh("gcc -g -O1 -D_GNU_SOURCE %s -o %s /h/libass-random.c %s && gcc -g -O1 -D_GNU_SOURCE %s %s "
              "-Wl,--wrap=pthread_mutex_init,--wrap=pthread_mutex_destroy,--wrap=ass_gaussian_blur,--wrap=ass_shaper_shape,--wrap=ass_aligned_alloc "
              "-o %s /h/libass-check.c -I%s/libass -I%s %s" % (flags, exes[0], pkg, flags, signature(src), exes[1], src, b, pkg))
    if made.returncode:
        raise RuntimeError("the watched checks did not build: %s" % made.stderr[-600:])
    return exes


def random_scripts(which, prefix):
    """libass-random against that folder's libass."""
    exe = os.path.join(W, "libass-random-" + which)
    made = sh("gcc -O2 -Wall -D_GNU_SOURCE -o %s /h/libass-random.c $(PKG_CONFIG_PATH=%s/lib/x86_64-linux-gnu/pkgconfig "
              "pkg-config --cflags --libs --static libass) -lm" % (exe, prefix))
    if made.returncode:
        raise RuntimeError("libass-random (%s) did not build: %s" % (which, made.stderr[-600:]))
    return exe


ARM_CC = "/ndk/bin/clang --target=armv7a-linux-androideabi26 -O2 -std=gnu11 -static -DHAVE_CONFIG_H -D_GNU_SOURCE -w"
ARM_HEADERS = "-I/armhdr/freetype2 -I/armhdr/harfbuzz -I/armhdr/fribidi -I/armhdr"


def random_on_arm(which, config):
    """The same as 32-bit ARM code, with the libraries of the AAR's own build."""
    src, exe = os.path.join(W, which), os.path.join(W, "arm-random-" + which)
    skip = ("ass_directwrite.c", "ass_coretext.c")
    files = " ".join("%s/libass/%s" % (src, f) for f in sorted(os.listdir(os.path.join(src, "libass")))
                     if f.endswith(".c") and f not in skip) + " %s/libass/c/*.c %s/libass/arm/*.c" % (src, src)
    # (config.h as for the filters' checks, less what this machine's C library has and Android's of the TV's age has not)
    made = sh("shopt -s nullglob; mkdir -p %s-inc/ass && cp %s/libass/ass.h %s/libass/ass_types.h %s-inc/ass/ && "
              "grep -v CONFIG_ICONV %s/config.h > %s-inc/config.h && %s -I%s-inc -I%s -I%s/libass %s -o %s /h/libass-random.c %s "
              "$(for l in harfbuzz fribidi fontconfig xml2 freetype unibreak; do echo /armlib/lib$l.a; done) -lz -lm"
              % (exe, src, src, exe, config, exe, ARM_CC, exe, src, src, ARM_HEADERS, exe, files), executable="/bin/bash")
    if made.returncode:
        raise RuntimeError("libass-random (%s) did not build for 32-bit ARM: %s" % (which, made.stderr[-600:]))
    return "qemu-arm " + exe


def blurs_on_arm(src, config):
    """Whole blurs as 32-bit ARM code: what libass-blur-check says there."""
    exe = os.path.join(W, "arm-blurs")
    files = " ".join("%s/libass/%s" % (src, f) for f in ("ass_bitmap_engine.c", "ass_bitmap.c", "ass_blur.c", "ass_utils.c",
                                                          "ass_string.c", "ass_rasterizer.c", "ass_outline.c", "c/*.c", "arm/*.c"))
    made = sh("shopt -s nullglob; %s %s -ffunction-sections -Wl,--gc-sections,--wrap=ass_aligned_alloc -I%s -I%s -I%s/libass %s "
              "-o %s /h/libass-blur-check.c %s -lm" % (ARM_CC, signature(src), config, src, src, ARM_HEADERS, exe, files),
              executable="/bin/bash")
    if made.returncode:
        raise RuntimeError("the blurs did not build for 32-bit ARM: %s" % made.stderr[-600:])
    return sh("qemu-arm %s" % exe, timeout=600)


def same_pictures(name, one, other):
    """Two runs of libass-random: the same line for every picture."""
    a, b = one.stdout.splitlines(), other.stdout.splitlines()
    differ = [(x, y) for x, y in zip(a, b) if x != y]
    drawn = sum(1 for x in a if x.split()[3] != "0")
    result(name, one.returncode == 0 and other.returncode == 0 and len(a) == len(b) and drawn > len(a) / 3 and not differ,
           "%d pictures, %d with something on them, %d differ%s" % (len(a), drawn, len(differ), (
               ", first: %s | %s" % differ[0]) if differ else "") + (
               "" if one.returncode == 0 and other.returncode == 0 else "; ended with %d and %d" % (one.returncode, other.returncode)))


def asks(src, config):
    """What the cache and the tag reader ask for when compiled for 32-bit ARM."""
    found = {}
    for name in ("ass_cache", "ass_parse"):
        obj = os.path.join(W, "arm-%s.o" % name)
        made = sh("/ndk/bin/clang --target=armv7a-linux-androideabi21 -O2 -std=gnu11 -DHAVE_CONFIG_H -w -c %s/libass/%s.c -o %s "
                  "-I%s -I%s/libass -I%s -I/armhdr/freetype2 -I/armhdr/harfbuzz -I/armhdr/fribidi -I/armhdr"
                  % (src, name, obj, config, src, src))
        if made.returncode:
            raise RuntimeError("%s.c did not compile for 32-bit ARM: %s" % (name, made.stderr[-600:]))
        wanted = sh("/ndk/bin/llvm-nm -u %s" % obj).stdout.split()
        found[name] = sorted(w for w in wanted if w in ("__aeabi_uldivmod", "__aeabi_ldivmod", "__udivmoddi4", "__udivdi3",
                                                         "__umoddi3", "__divdi3", "__moddi3") or w.startswith("strto"))
    return found


def on_arm(src, config):
    """libass's own checks of its filters as built for 32-bit ARM: what they say there."""
    exe = os.path.join(W, "arm-checkasm")
    files = " ".join("%s/libass/%s" % (src, f) for f in ("ass_bitmap_engine.c", "ass_rasterizer.c", "ass_utils.c",
                                                          "ass_string.c", "c/*.c", "arm/*.c"))
    made = sh("shopt -s nullglob; /ndk/bin/clang --target=armv7a-linux-androideabi21 -O2 -std=gnu11 -static -DHAVE_CONFIG_H -w "
              "-ffunction-sections -Wl,--gc-sections -I%s -I%s -I%s/libass -I/armhdr/freetype2 -I/armhdr/harfbuzz -I/armhdr/fribidi -I/armhdr -o %s %s/checkasm/*.c %s -lm"
              % (config, src, src, exe, src, files), executable="/bin/bash")
    if made.returncode:
        raise RuntimeError("the checks did not build for 32-bit ARM: %s" % made.stderr[-600:])
    says = []
    for seed in (1, 22, 333, 4444):
        r = sh("qemu-arm %s %d" % (exe, seed), timeout=300)
        says.append((r.returncode, r.stdout + r.stderr))
    return says


def main():
    try:
        after, config = built("libass")
        before, _ = built("libass-before")
        sevens, _ = built("libass-0007")
    except RuntimeError as e:
        result("libass built", False, str(e))
        print("FAILED")
        return 1

    if os.path.exists("/ndk/bin/clang") and os.path.isdir("/armhdr/freetype2"):
        try:
            found = asks(os.path.join(W, "libass"), config)
            result("on 32-bit ARM the cache asks for no 64-bit division and the tag reader for no strtoll()",
                   not found["ass_cache"] and not found["ass_parse"],
                   "ass_cache.c asks for %s, ass_parse.c for %s" % (found["ass_cache"] or "none of them",
                                                                    found["ass_parse"] or "none of them"))
        except RuntimeError as e:
            result("on 32-bit ARM the cache asks for no 64-bit division and the tag reader for no strtoll()", False, str(e))
    else:
        result("on 32-bit ARM the cache asks for no 64-bit division and the tag reader for no strtoll()", False,
               "no NDK or no ARM headers here: ../libmpv-build/build.sh has to have run through once")

    n = sh(after + " numbers")
    result("numbers are read as 0.17.5 read them (strtoll() held to 32 bits)", n.returncode == 0 and ", 0 differ" in n.stdout,
           n.stdout.strip().replace("\n", " | ")[:500])

    ass = os.path.join(W, "numbers.ass")
    script(ass)
    base = sh("%s frames %s 1280 720 24" % (before, ass))
    db = base.stdout.split("|")[0].strip()
    for threads in (1, 4):
        fa = sh("%s frames %s 1280 720 24 %d" % (after, ass, threads))
        da = fa.stdout.split("|")[0].strip()
        result("a script is rendered as 0.17.5 renders it (%d thread%s)" % (threads, "s" if threads > 1 else ""),
               fa.returncode == 0 and base.returncode == 0 and da == db and " 0 images" not in da,
               "with the patches: %s; 0.17.5: %s" % (da or fa.stderr[-200:], db or base.stderr[-200:]))

    # A glyph the style's font lacks: a fallback face is added while the font is locked, and
    # the HarfBuzz font made for it reads the face's tables through a callback that locks the
    # font again (libass/0004: before it, the thread waited for itself for good).
    fb = os.path.join(W, "fallback.ass")
    with open(fb, "w", encoding="utf-8") as f:
        f.write(HEAD.replace("Style: Default,DejaVu Sans,", "Style: Default,DejaVu Serif,") +
                "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,serif text, then \u2603 \u2708 \u203b from another font\n")
    try:
        r = subprocess.run("%s frames %s 1280 720 24 1" % (after, fb), shell=True, capture_output=True, text=True, timeout=60)
        said = r.stdout.split("|")[0].strip()
        result("a glyph from a fallback font is rendered (the font's lock taken again under it)",
               r.returncode == 0 and " 0 images" not in said, said or r.stderr[-200:])
    except subprocess.TimeoutExpired:
        result("a glyph from a fallback font is rendered (the font's lock taken again under it)", False,
               "no frame in 60 s: the thread waits for itself")

    held = os.path.join(W, "ranges.ass")
    ranges(held)
    for name, path in (("a script of lines that stand, move, fade, fill and change", held), ("the made-up script", ass)):
        r = sh("%s range %s 1280 720 24 4" % (after, path))
        result("the frame's static range holds with its events rendered on four threads (%s)" % name,
               r.returncode == 0 and ", 0 differ" in r.stdout, (r.stdout.strip() or r.stderr.strip()).replace("\n", " | ")[:400])

    name = "on 32-bit ARM the fast filters are there and give what the C ones give"
    try:
        says = on_arm(os.path.join(W, "libass"), config)
        blurs = ["blur%d_%s16" % (n, way) for n in (4, 5, 6, 7, 8) for way in ("horz", "vert")] + [
            "add_bitmaps", "imul_bitmaps", "mul_bitmaps", "be_blur", "fill_solid_tile16", "fill_halfplane_tile16",
            "fill_generic_tile16", "merge_tile16"]
        lacks = sorted({b for _, text in says for b in blurs if not re.search(r"%s\s+\[OK\]" % b, text)})
        result(name, all(code == 0 for code, _ in says) and not lacks,
               "%s; %s" % (" | ".join(text.strip().splitlines()[-1] if text.strip() else "nothing said" for _, text in says),
                           "not checked or not the same: " + ", ".join(lacks) if lacks else "every one checked"))
    except (RuntimeError, subprocess.TimeoutExpired) as e:
        result(name, False, str(e)[-600:])

    r = sh("%s nofont %s 1280 720 24" % (after, ass))
    m = re.search(r"(\d+) images; (\d+) locks made, (\d+) destroyed, (\d+) destroyed that were none", r.stdout)
    result("a script no font can be had for is let go with every lock destroyed once",
           r.returncode == 0 and m is not None and m.group(2) == m.group(3) and int(m.group(2)) > 1 and m.group(4) == "0",
           r.stdout.strip() or r.stderr[-200:])

    moving = os.path.join(W, "scroll.ass")
    scroll(moving)
    said, counts = [], []
    for exe in (after, sevens):
        r = sh("%s scroll %s 1920 1080 23.976 80" % (exe, moving))
        said.append(r.stdout.strip() or r.stderr[-200:])
        m = re.search(r"(\d+) images; (\d+) blurs, of (\d+) pixels, (\d+) of them in its last two seconds", r.stdout)
        counts.append([int(g) for g in m.groups()] if m and r.returncode == 0 else [0, 0, 1 << 60, 1])
    result("a page of blurred text that scrolls is blurred once for each place it stands at",
           counts[0][0] > 0 and counts[0][1] >= 24 and counts[0][3] < 12 and counts[0][2] <= counts[1][2],
           "%s (before 0008: %s)" % tuple(said))

    try:
        plain, fast = (random_scripts(which, os.path.join(W, "prefix-" + which)) for which in ("libass-0007", "libass"))
        what = "1 24 5 40"
        truth = sh("%s %s" % (plain, what))
        for threads in (1, 4):
            same_pictures("made-up scripts, with all a player may do to them, are rendered as before 0008-0011 (%d thread%s)"
                          % (threads, "s" if threads > 1 else ""), truth, sh("%s %s %d" % (fast, what, threads)))
    except RuntimeError as e:
        result("made-up scripts are rendered as before 0008-0011", False, str(e))

    name = "the same as 32-bit ARM code"
    try:
        runs = [sh("%s 101 6 3 30" % random_on_arm(which, os.path.join(W, which, "build-check")), timeout=1200)
                for which in ("libass-0007", "libass")]
        same_pictures(name, *runs)
    except (RuntimeError, subprocess.TimeoutExpired) as e:
        result(name, False, str(e)[-600:])

    name = "whole blurs as 32-bit ARM code: NEON gives what C gives, a slight one between little more than a few rows"
    try:
        r = blurs_on_arm(os.path.join(W, "libass"), config)
        m = re.search(r"(\d+) blurs, (\d+) differ; .*: (\d+) bytes for the result, (\d+) besides", r.stdout)
        result(name, r.returncode == 0 and m is not None and m.group(2) == "0" and int(m.group(4)) < int(m.group(3)),
               (r.stdout.strip() or r.stderr[-200:]).replace("\n", " | ")[:500])
    except (RuntimeError, subprocess.TimeoutExpired) as e:
        result(name, False, str(e)[-600:])

    def work(name, write):
        path = os.path.join(W, name + ".ass")
        write(path)
        r = sh("%s work %s 1280 720 24" % (after, path))
        m = re.search(r"(\d+) frames, (\d+) images; (\d+) events laid out, (\d+) blurs, (\d+) bytes", r.stdout)
        return r.stdout.strip() or r.stderr[-200:], [int(g) for g in m.groups()] if m and r.returncode == 0 else [0, 0, 1 << 30, 1 << 30, 1 << 40]

    said, (frames, images, laid_out, _, _) = work("still", still)
    result("beside a line that moves, forty that stand are laid out once",
           images > 40 * frames > 0 and laid_out <= frames + 40, said)
    said, (frames, _, _, blurred, _) = work("unseen", unseen)
    result("what nobody sees is not blurred", frames > 0 and blurred == 0, said)
    said, (frames, _, _, blurred, _) = work("appearing", appearing)
    result("what is beginning to appear is made at its first moment", frames == 1 and blurred >= 3, said)
    said, (frames, images, _, _, most) = work("wide", wide)
    result("of a line many times as wide as the screen only what shows is put together",
           images > 0 and most < 2 * 1280 * 720, said)

    under = os.path.join(W, "underline.ass")
    with open(under, "w", encoding="utf-8") as f:
        # (aleph and shin: letters that stand on the line, and that DejaVu Serif has not)
        f.write(HEAD.replace("Style: Default,DejaVu Sans,", "Style: Default,DejaVu Serif,") +
                "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\an5\\pos(640,300)\\fs96\\u1\\bord0\\shad0}nn \u05d0\u05e9 nn\n")
    r = sh("%s line %s 1280 720" % (after, under), env=dict(os.environ, FONTCONFIG_FILE=another_underline(os.path.join(W, "two-fonts"))))
    m = re.search(r"(\d+) columns, (\d+) with no ink; the lowest ink at rows (\d+) to (\d+)", r.stdout)
    result("an underline goes on in one piece under letters of a font that stands in",
           m is not None and int(m.group(1)) > 200 and m.group(2) == "0" and m.group(3) == m.group(4), r.stdout.strip() or r.stderr[-200:])

    drawn = os.path.join(W, "drawing.ass")
    with open(drawn, "w", encoding="utf-8") as f:
        f.write(HEAD + "Dialogue: 0,0:00:00.00,0:00:02.00,Default,,0,0,0,,{\\an7\\pos(100,100)\\p1}m 0 0 l 200 0 200 200 0 200\n")
    r = sh("%s nofont %s 1280 720 24" % (after, drawn))
    m = re.search(r"(\d+) images", r.stdout)
    result("a drawing is drawn with no font to be had", r.returncode == 0 and m is not None and int(m.group(1)) >= 48, r.stdout.strip() or r.stderr[-200:])

    name = "the compiler's checks of memory and arithmetic find nothing"
    try:
        chance, frames_of = watched("libass")
        far = os.path.join(W, "huge.ass")
        huge(far)
        env = dict(os.environ, ASAN_OPTIONS="detect_leaks=1", UBSAN_OPTIONS="print_stacktrace=0")
        said, drawn_in_all = [], 0
        for what in ("%s frames %s 640 360 10 1" % (frames_of, far), "%s frames %s 640 360 10 4" % (frames_of, far),
                     "%s nofont %s 640 360 10" % (frames_of, far), "%s 201 6 3 20" % chance, "%s 301 4 3 20 4" % chance):
            r = sh(what, env=env, timeout=1200)
            bad = [s for s in r.stderr.splitlines() if "runtime error" in s or "ERROR: " in s]
            if r.returncode or bad:
                said.append("%s ended with %d: %s" % (" ".join(what.split()[1:]), r.returncode, " | ".join(bad[:3]) or r.stderr[-200:]))
            drawn_in_all += len(r.stdout.splitlines())
        result(name, not said and drawn_in_all > 500, "; ".join(said)[:900] or "%d lines of pictures, nothing found" % drawn_in_all)
    except (RuntimeError, subprocess.TimeoutExpired) as e:
        result(name, False, str(e)[-600:])

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
