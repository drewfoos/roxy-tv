"""Roxy's libass (run.sh subhash): libass/0001-0003 against the 0.17.5 release.

usage: libass-check.py <work folder>

In the work folder: libass (the AAR's libass with Roxy's patches, as run.sh applied them) and
libass-before (the 0.17.5 release as it is). In the container: the NDK at /ndk and the headers
of the AAR's 32-bit ARM build at /armhdr (run.sh mounts them).

The patches: 0001 upstream's fixes since 0.17.5 (among them a drawing coordinate that overflowed
int32 math and two double frees; the cache's buckets a power of two), 0002 the threads of
libass PR #793 with the rest of the libass Roxy's web already runs (jassub's: among it a reader
of whole numbers without strtoll()), 0003 Roxy's ass_frame_static_range(), kept per event so
that it holds when events are rendered on several threads at once.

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
Exit status 0 = all passed.
"""
import os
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
    made = sh("gcc -O2 -Wall -D_GNU_SOURCE -o %s /h/libass-check.c -I%s/libass -I%s $(PKG_CONFIG_PATH=%s/lib/x86_64-linux-gnu/pkgconfig "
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

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
