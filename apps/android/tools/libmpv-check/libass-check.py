"""Roxy's libass (run.sh subhash): libass/0001-0007 against the 0.17.5 release.

usage: libass-check.py <work folder>

In the work folder: libass (the AAR's libass with Roxy's patches, as run.sh applied them) and
libass-before (the 0.17.5 release as it is). In the container: the NDK at /ndk and the headers
of the AAR's 32-bit ARM build at /armhdr (run.sh mounts them).

The patches: 0001 upstream's fixes since 0.17.5 (among them a drawing coordinate that overflowed
int32 math and two double frees; the cache's buckets a power of two), 0002 the threads of
libass PR #793 with the rest of the libass Roxy's web already runs (jassub's: among it a reader
of whole numbers without strtoll()), 0003 Roxy's ass_frame_static_range(), kept per event so
that it holds when events are rendered on several threads at once, 0004 a font's lock that may be
taken again by the thread that holds it, 0005 the blur with NEON on 32-bit ARM, 0006 a font's lock
destroyed once, 0007 more of what may be kept for finished lines.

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
     has at 12:38) is blurred in its first two seconds only, with the limit the app sets on the TV
     (80 MB): each place it can stand at is made once and kept. (With a third of the limit for
     them, each was let go just before it was wanted again, and every frame was drawn anew.)
Exit status 0 = all passed.
"""
import os
import re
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
    made = sh("gcc -O2 -Wall -D_GNU_SOURCE -Wl,--wrap=pthread_mutex_init,--wrap=pthread_mutex_destroy,--wrap=ass_gaussian_blur -o %s /h/libass-check.c -I%s/libass -I%s $(PKG_CONFIG_PATH=%s/lib/x86_64-linux-gnu/pkgconfig "
              "pkg-config --cflags --libs --static libass) -lm" % (exe, src, b, prefix))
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
              "-I%s -I%s -I%s/libass -I/armhdr/freetype2 -I/armhdr/harfbuzz -I/armhdr/fribidi -I/armhdr -o %s %s/checkasm/*.c %s -lm"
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

    name = "on 32-bit ARM the fast blur is there and gives what the C one gives"
    try:
        says = on_arm(os.path.join(W, "libass"), config)
        blurs = ["blur%d_%s16" % (n, way) for n in (4, 5, 6, 7, 8) for way in ("horz", "vert")] + ["add_bitmaps"]
        lacks = sorted({b for _, text in says for b in blurs if not re.search(r"%s\s+\[OK\]" % b, text)})
        result(name, all(code == 0 for code, _ in says) and not lacks,
               "%s; %s" % (" | ".join(text.strip().splitlines()[-1] if text.strip() else "nothing said" for _, text in says),
                           "not checked or not the same: " + ", ".join(lacks) if lacks else "every blur checked"))
    except (RuntimeError, subprocess.TimeoutExpired) as e:
        result(name, False, str(e)[-600:])

    r = sh("%s nofont %s 1280 720 24" % (after, ass))
    m = re.search(r"(\d+) images; (\d+) locks made, (\d+) destroyed, (\d+) destroyed that were none", r.stdout)
    result("a script no font can be had for is let go with every lock destroyed once",
           r.returncode == 0 and m is not None and m.group(2) == m.group(3) and int(m.group(2)) > 1 and m.group(4) == "0",
           r.stdout.strip() or r.stderr[-200:])

    moving = os.path.join(W, "scroll.ass")
    scroll(moving)
    r = sh("%s scroll %s 1920 1080 23.976 80" % (after, moving))
    m = re.search(r"(\d+) images; (\d+) blurs in the first two seconds, (\d+) after them", r.stdout)
    result("a page of blurred text that scrolls is blurred in its first two seconds only",
           r.returncode == 0 and m is not None and int(m.group(1)) > 0 and int(m.group(2)) >= 24 and m.group(3) == "0",
           r.stdout.strip() or r.stderr[-200:])

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
