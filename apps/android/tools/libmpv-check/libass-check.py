"""libass/0002: no 64-bit division for every event (run.sh subhash).

usage: libass-check.py <work folder>

In the work folder: libass (the AAR's libass with Roxy's patches, as run.sh applied them) and
libass-before (the same without 0002 and anything after it). In the container: the NDK at /ndk
and the headers of the AAR's 32-bit ARM build at /armhdr (run.sh mounts them).

Why the patch: on the TV's 32-bit ARM processor a 64-bit division is a call into the compiler's
library. libass made one for every lookup in its caches (the bucket: a 64-bit hash's remainder)
and the C library's strtoll() made several for every number of a tag (where a long long would
overflow): for a sign of 5,000 events, a fifth of the time a frame took.

Checks:
  1. On 32-bit ARM, libass's cache asks the compiler's library for no 64-bit division and its
     tag reader does not call strtoll(): both files compiled for the TV's processor by the
     NDK's compiler, and what they ask for looked at. (Without the patch: __aeabi_uldivmod and
     strtoll. This is the check that fails without it.)
  2. The cache behaves the same: every key goes to the bucket it went to. A cache driven
     through 400,000 lookups, cuts and an emptying with five kinds of hashes, by libass with
     the patch and without: the same lines, which count for every lookup how many entries of
     its bucket were looked at first, and carry the order an emptying walks the buckets in.
  3. Numbers are read the same: libass's reader of whole numbers against strtoll() held to
     32 bits, for a table of cases and two million made-up texts: the same number and the
     same place to read on from, every time.
  4. A script is rendered the same: every image of every frame of a made-up script (tags with
     numbers of every kind: negative, hexadecimal, too large, with blanks and signs) by both.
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
    made = sh("gcc -O2 -Wall -o %s /h/libass-check.c -I%s/libass -I%s $(PKG_CONFIG_PATH=%s/lib/x86_64-linux-gnu/pkgconfig "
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

    a, b = sh(after + " cache"), sh(before + " cache")
    lines = a.stdout.strip().splitlines()
    result("the cache behaves the same: every key goes to the bucket it went to",
           a.returncode == 0 and b.returncode == 0 and len(lines) == 10 and a.stdout == b.stdout,
           "%d lines, %s; e.g. \"%s\"" % (len(lines), "the same from both" if a.stdout == b.stdout else "DIFFERENT",
                                         lines[0] if lines else ""))
    if a.stdout != b.stdout:
        for x, y in zip(lines, b.stdout.strip().splitlines()):
            if x != y:
                print("    with the patch: %s\n    without:        %s" % (x, y))
                break

    n = sh(after + " numbers")
    result("numbers are read as strtoll() held to 32 bits reads them", n.returncode == 0 and ", 0 differ" in n.stdout,
           n.stdout.strip().replace("\n", " | ")[:500])

    ass = os.path.join(W, "numbers.ass")
    script(ass)
    fa, fb = sh("%s frames %s 1280 720 24" % (after, ass)), sh("%s frames %s 1280 720 24" % (before, ass))
    da, db = fa.stdout.split("|")[0].strip(), fb.stdout.split("|")[0].strip()
    result("a script is rendered the same", fa.returncode == 0 and fb.returncode == 0 and da == db and " 0 images" not in da,
           "with the patch: %s; without: %s" % (da or fa.stderr[-200:], db or fb.stderr[-200:]))

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
