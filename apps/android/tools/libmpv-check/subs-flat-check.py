"""Frames of subtitles many times the size of the picture, with a desktop build of the AAR's
mpv (run.sh subflat).

usage: subs-flat-check.py <mpv> <work folder>

Run under a virtual X server (xvfb-run), with mpv drawing as the app does (vo=gpu on GLES, here
Mesa's software GL) and the app's subtitle options; and vo=image, mpv's CPU drawing. The
subtitles are made up and are inside the files, as a library's are.

Checks (mpv/0010, mpv/0011):
  1. A frame whose images are together many times the picture's size (14 drawings of 1500 x
     800 over each other and a line of text: 8 times a 1080p picture) is drawn into one picture
     before the GPU gets it: the GPU's texture for it is 2048 x 2048 at most (before, and with
     --sub-ass-flatten=0: the images packed side by side, 4096 or 8192 wide, uploaded and
     blended one by one by the thread that shows the picture).
  2. It looks the same. The paused picture as the GPU draws it from the one picture and from
     libass's images (the GPU blending them itself, in a 16-bit float target so that its own
     sums are not rounded at every image): no pixel more than 2 of 255 apart. The script says
     its colours are BT.601's, so they are changed for the video's matrix on both ways; the
     drawings are solid and half clear by turns, each of another colour, so a wrong order, a
     wrong colour or a wrong sum shows.
  3. Faint layers are kept. Sixty layers that each let 252 of 255 through, over a bright
     picture: drawn into one picture they dim it as the exact sum says, within 2 of 255
     (summed in 8 bits and rounded down at every layer, as mpv's CPU drawing does, they dim it
     by a 255th instead of a half: said here, not judged).
  4. The GPU's texture is let go at a new file (mpv/0011): after that sign handed over as
     libass's images (an 8192 x 4096 texture), the next file's plain line is drawn from a
     texture made anew, a small one, and mpv says it freed the large one (before: no new one
     was made, the large one stayed for as long as the player lived).
  5. A sign too large for the GPU is drawn after all: with the GPU's texture limit held to 4096
     (a check-only line of run.sh, as subs-check.py uses), that sign's images need 8192 x 4096
     side by side and are not drawn (mpv/0007 says so); as one picture they are.
  6. The one picture's colours follow what they go by. Its colours are in it (changed for the
     video's matrix when it was drawn, as the script asks); when that is switched off under a
     sign that stands (--sub-ass-vsfilter-color-compat=no), the picture is drawn anew and looks
     as libass's images do then.
Exit status 0 = all passed.
"""
import json
import os
import re
import socket
import subprocess
import sys
import time

MPV, W = sys.argv[1], sys.argv[2]
APP = ["--no-config", "--profile=fast", "--hwdec=no", "--sub-ass-override=no", "--sub-scale-with-window=yes",
       "--sub-use-margins=no", "--embeddedfonts=yes", "--keep-open=always", "--osd-level=0", "--ao=null", "--sid=1"]
GPU = ["--vo=gpu", "--gpu-context=x11egl", "--opengl-es=yes", "--geometry=1920x1080+0+0", "--no-border"]
FLOAT = ["--blend-subtitles=yes", "--fbo-format=rgba16f"]
WIDTH, HEIGHT = 1920, 1080

HEAD = """[Script Info]
ScriptType: v4.00+
WrapStyle: 0
ScaledBorderAndShadow: yes
YCbCr Matrix: %s
PlayResX: 1920
PlayResY: 1080

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Sign,DejaVu Sans,60,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,0,0,7,0,0,0,1
Style: Red,DejaVu Sans,110,&H000000FF,&H000000FF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,0,0,5,0,0,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""

failures = 0


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


def event(layer, style, text):
    return "Dialogue: %d,0:00:00.00,0:00:09.00,%s,,0,0,0,,%s\n" % (layer, style, text)


def rect(w, h):
    return "m 0 0 l %d 0 %d %d 0 %d" % (w, w, h, h)


def sign():
    """14 drawings of 1500x800 down a stair, solid and half clear by turns, each of another
    colour; over them a line with a border, a shadow and a blur."""
    lines = [event(i, "Sign", "{\\an7\\pos(%d,%d)\\1a&H%s&\\c&H%06X&\\p1}%s"
                   % (20 + i * 28, 10 + i * 19, "00" if i % 2 == 0 else "80", (0x3050B0 + i * 0x1B2D3F) & 0xFFFFFF,
                      rect(1500, 800))) for i in range(14)]
    return lines + [event(50, "Red", "{\\pos(960,420)\\bord6\\shad5\\blur2\\c&H20C0FF&\\3c&H500010&\\4c&H80000000&}"
                                     "A SIGN OF MANY LAYERS")]


def faint():
    """60 layers of pure blue, each letting 252 of 255 through, at one place."""
    return [event(i, "Sign", "{\\an7\\pos(300,200)\\1a&HFC&\\c&HFF0000&\\p1}%s" % rect(800, 500)) for i in range(60)]


def plain_line():
    return [event(0, "Red", "{\\pos(960,540)}THE NEXT FILE'S LINE")]


def make(name, matrix, lines, colour="0xE8D820"):
    """A 10 s video of one colour with the lines as its subtitle track."""
    ass, video, mkv = os.path.join(W, name + ".ass"), os.path.join(W, name + "-v.mkv"), os.path.join(W, name + ".mkv")
    with open(ass, "w", encoding="utf-8") as f:
        f.write(HEAD % matrix + "".join(lines))
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i",
                    "color=c=%s:s=%dx%d:r=10:d=10" % (colour, WIDTH, HEIGHT), "-c:v", "mpeg4", "-q:v", "2", video], check=True)
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-i", video, "-i", ass, "-map", "0:v", "-map", "1:s",
                    "-c", "copy", mkv], check=True)
    return mkv


class Player:
    """An mpv driven over its IPC socket, as the app drives libmpv."""

    def __init__(self, log, args, env=None):
        self.sock = os.path.join(W, "mpv-%d.sock" % time.monotonic_ns())
        self.logf = open(log, "w")
        self.p = subprocess.Popen([MPV, "--input-ipc-server=" + self.sock] + args, stdin=subprocess.DEVNULL,
                                  stdout=self.logf, stderr=subprocess.STDOUT, env=dict(os.environ, **(env or {})))
        for _ in range(400):
            if os.path.exists(self.sock) or self.p.poll() is not None:
                break
            time.sleep(0.05)
        self.s = socket.socket(socket.AF_UNIX)
        self.s.connect(self.sock)       # (an mpv that did not start, e.g. for an option it does not know, fails here)
        self.f = self.s.makefile("rwb")

    def cmd(self, *c):
        self.f.write((json.dumps({"command": list(c)}) + "\n").encode())
        self.f.flush()
        while True:
            m = json.loads(self.f.readline())
            if "event" not in m:
                return m.get("data")

    def settle(self):
        t0 = time.time()
        while time.time() - t0 < 60:
            if (self.cmd("get_property", "time-pos") is not None and self.cmd("get_property", "seeking") is False
                    and self.cmd("get_property", "vo-configured")):
                break
            time.sleep(0.1)
        time.sleep(3)

    def shot(self, png):
        self.cmd("screenshot-to-file", png, "window")

    def close(self):
        self.cmd("quit")
        self.p.wait(timeout=60)
        self.logf.close()


def raw(png):
    return subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-i", png, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                          check=True, capture_output=True).stdout


def apart(a, b):
    """How many pixels of two pictures differ, and the most a channel differs by."""
    if a == b:
        return 0, 0
    count = most = 0
    for i in range(0, len(a), 3 * WIDTH):       # a row at a time: most rows are the same
        if a[i:i + 3 * WIDTH] == b[i:i + 3 * WIDTH]:
            continue
        for j in range(i, i + 3 * WIDTH, 3):
            d = max(abs(a[j] - b[j]), abs(a[j + 1] - b[j + 1]), abs(a[j + 2] - b[j + 2]))
            if d:
                count += 1
                most = max(most, d)
    return count, most


def drawn(name, mkv, more, env=None):
    """The paused picture at 2 s as the GPU draws it, and what mpv said."""
    log, png = os.path.join(W, name + ".log"), os.path.join(W, name + ".png")
    p = Player(log, APP + GPU + ["-v", "--pause", "--start=2"] + more + [mkv], env)
    p.settle()
    p.shot(png)
    time.sleep(1)
    p.close()
    return raw(png), open(log).read()


def after_option(name, mkv, more):
    """As drawn(), after --sub-ass-vsfilter-color-compat was set to no under the sign."""
    log, png = os.path.join(W, name + ".log"), os.path.join(W, name + ".png")
    p = Player(log, APP + GPU + FLOAT + ["-v", "--pause", "--start=2"] + more + [mkv])
    p.settle()
    p.cmd("set_property", "sub-ass-vsfilter-color-compat", "no")
    p.settle()
    p.shot(png)
    time.sleep(1)
    p.close()
    return raw(png)


def far(a, b, steps):
    """How many pixels of two pictures are more than [steps] apart."""
    count = 0
    for i in range(0, len(a), 3 * WIDTH):
        if a[i:i + 3 * WIDTH] == b[i:i + 3 * WIDTH]:
            continue
        for j in range(i, i + 3 * WIDTH, 3):
            if max(abs(a[j] - b[j]), abs(a[j + 1] - b[j + 1]), abs(a[j + 2] - b[j + 2])) > steps:
                count += 1
    return count


def textures(log):
    return [(int(w), int(h)) for w, h in re.findall(r"Reallocating OSD texture to (\d+)x(\d+)", log)]


def main():
    try:
        return checks()
    except (OSError, subprocess.SubprocessError, ValueError) as e:
        result("the checks ran", False, "%s: %s (the newest log: %s)" % (type(e).__name__, e, newest_log()))
        print("FAILED")
        return 1


def newest_log():
    logs = sorted((os.path.join(W, n) for n in os.listdir(W) if n.endswith(".log")), key=os.path.getmtime)
    if not logs:
        return "none"
    lines = [line for line in open(logs[-1]).read().splitlines() if "rror" in line or "option" in line.lower()]
    return " | ".join(lines[-3:])[:400]


def checks():
    options = subprocess.run([MPV, "--no-config", "--list-options"], capture_output=True, text=True).stdout
    if "sub-ass-flatten" not in options:
        result("this mpv draws large frames into one picture", False, "it has no --sub-ass-flatten (mpv/0010)")
        print("FAILED")
        return 1
    mkv = make("sign", "TV.601", sign())

    # 1. One picture for the GPU, by itself; the images side by side with the switch at 0.
    one, log_one = drawn("sign-one", mkv, [])
    parts, log_parts = drawn("sign-parts", mkv, ["--sub-ass-flatten=0"])
    said = re.search(r"The (\d+) subtitle images of a frame are ([\d.]+) times the frame's size together", log_one)
    tex_one, tex_parts = textures(log_one), textures(log_parts)
    result("a frame many times the picture's size is drawn into one picture for the GPU",
           said is not None and tex_one and max(max(t) for t in tex_one) <= 2048
           and "drawn into one picture" not in log_parts and tex_parts and max(max(t) for t in tex_parts) >= 4096,
           "mpv says %s; the GPU's textures %s (with --sub-ass-flatten=0: %s)"
           % ("\"%s images, %s times\"" % said.groups() if said else "nothing of it",
              ["%dx%d" % t for t in tex_one], ["%dx%d" % t for t in tex_parts]))

    # 2. The same picture, the GPU's own sums in a float target.
    one_f, _ = drawn("sign-one-float", mkv, FLOAT)
    parts_f, _ = drawn("sign-parts-float", mkv, FLOAT + ["--sub-ass-flatten=0"])
    none_f, _ = drawn("sign-none-float", mkv, FLOAT + ["--sid=no"])
    there, _ = apart(parts_f, none_f)
    count, most = apart(one_f, parts_f)
    count8, most8 = apart(one, parts)
    result("it looks the same as the GPU blending libass's images itself", there > 1000000 and most <= 2,
           "%d pixels of the picture are under the sign; %d of them differ, by %d of 255 at most (against the GPU "
           "blending in 8 bits, as this desktop's window: %d differ, by %d at most)" % (there, count, most, count8, most8))

    # 3. Faint layers, against the exact sum, on the CPU drawing over an RGB picture.
    faint_mkv = make("faint", "None", faint())
    got = {}
    for name, flatten in (("one", "0.01"), ("parts", "0")):
        out = os.path.join(W, "faint-" + name)
        os.makedirs(out, exist_ok=True)
        with open(os.path.join(W, "faint-%s.log" % name), "w") as lf:
            subprocess.run([MPV] + APP + ["--keep-open=no", "--vo=image", "--vo-image-format=png", "--vo-image-outdir=" + out,
                                          "--vf=format=gbrp", "--start=2", "--frames=1", "--sub-ass-flatten=" + flatten,
                                          faint_mkv], stdin=subprocess.DEVNULL, stdout=lf, stderr=subprocess.STDOUT, timeout=300)
        files = sorted(os.listdir(out))
        if not files:
            raise ValueError("no picture written for the faint layers (%s)" % name)
        picture = raw(os.path.join(out, files[0]))

        def at(x, y):
            return tuple(picture[(y * WIDTH + x) * 3 + k] for k in range(3))
        got[name] = (at(100, 100), at(700, 450))
    ground, under = got["one"]
    through = (1 - 3 / 255) ** 60
    exact = tuple(ground[k] * through + (0, 0, 255)[k] * (1 - through) for k in range(3))
    off = max(abs(under[k] - exact[k]) for k in range(3))
    off_parts = max(abs(got["parts"][1][k] - exact[k]) for k in range(3))
    result("sixty faint layers dim the picture as the exact sum says", off <= 2,
           "the picture is %s, the exact sum under the layers %s, drawn into one picture %s: %.1f of 255 off "
           "(mpv's CPU drawing of the images one by one: %s, %.1f off)"
           % (ground, tuple(round(v, 1) for v in exact), under, off, got["parts"][1], off_parts))

    # 4. The texture is let go at a new file.
    second = make("second", "None", plain_line(), colour="black")
    log = os.path.join(W, "next.log")
    p = Player(log, APP + GPU + ["-v", "--pause", "--start=2", "--sub-ass-flatten=0", mkv])
    p.settle()
    p.cmd("print-text", "=== the next file")
    p.cmd("loadfile", second)
    p.settle()
    png = os.path.join(W, "next.png")
    p.shot(png)
    time.sleep(1)
    p.close()
    picture = raw(png)
    red = sum(1 for i in range(0, len(picture) - 2, 3) if picture[i] > 180 and picture[i + 1] < 70 and picture[i + 2] < 70)
    halves = open(log).read().split("=== the next file")
    freed = re.findall(r"Subtitle texture of (\d+)x(\d+) \((\d+) MB\) freed at a reset", halves[1]) if len(halves) == 2 else []
    after = textures(halves[1]) if len(halves) == 2 else []
    before = textures(halves[0])
    result("the GPU's texture for a large frame is let go at a new file", len(halves) == 2 and len(freed) >= 1
           and before and max(max(t) for t in before) >= 4096
           and red >= 5000 and after and max(max(t) for t in after) <= 2048,
           "the sign's texture: %s; freed at the next file: %s; textures made after: %s; the next file's line is drawn "
           "(%d red pixels)" % (["%dx%d" % t for t in before], ["%sx%s, %s MB" % f for f in freed],
                               ["%dx%d" % t for t in after], red))

    # 5. The GPU's limit held to 4096: the images side by side do not fit, the one picture does.
    small = {"ROXY_CHECK_MAX_TEXTURE": "4096"}
    none_s, _ = drawn("limit-none", mkv, ["--sid=no"], small)
    one_s, log_one_s = drawn("limit-one", mkv, [], small)
    parts_s, log_parts_s = drawn("limit-parts", mkv, ["--sub-ass-flatten=0"], small)
    there_one, _ = apart(one_s, none_s)
    there_parts, _ = apart(parts_s, none_s)
    held = re.search(r"Textures may be up to (\d+)x", log_one_s)
    result("a sign too large for the GPU's textures is drawn after all",
           held is not None and int(held.group(1)) == 4096 and there_one > 1000000
           and "Subtitles of a frame not drawn" not in log_one_s
           and there_parts == 0 and "Subtitles of a frame not drawn" in log_parts_s,
           "the GPU's limit held to %s; as one picture %d pixels of the sign are drawn; as libass's images %d, and mpv "
           "says %s" % (held.group(1) if held else "?", there_one, there_parts,
                        "they were not drawn" if "Subtitles of a frame not drawn" in log_parts_s else "nothing"))

    # 6. What the colours go by changes under the sign.
    one_m = after_option("colours-one", mkv, [])
    parts_m = after_option("colours-parts", mkv, ["--sub-ass-flatten=0"])
    changed = far(parts_m, parts_f, 6)
    count, most = apart(one_m, parts_m)
    result("the one picture's colours follow an option changed under the sign", changed > 300000 and most <= 2,
           "the option changed %d pixels of libass's images by more than 6 of 255; after it the one picture and the "
           "images differ in %d pixels, by %d at most" % (changed, count, most))

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
