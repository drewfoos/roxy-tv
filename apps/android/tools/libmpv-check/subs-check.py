"""Subtitles too large for the GPU, with a desktop build of the AAR's mpv (run.sh subtitles).

usage: subs-check.py <mpv> <work folder>

Run under a virtual X server (xvfb-run), with mpv drawing as the app does: vo=gpu on GLES
(here Mesa's software GL, whose texture limit run.sh's check-only line holds to the
ROXY_CHECK_MAX_TEXTURE in the environment), the app's subtitle options; and vo=image, the
CPU drawing the native-HDR subtitle surface does (mpv/0001). The subtitles are made up: a
red line drawn last over grey drawings, so a frame drawn shows red and one not drawn none.

Checks (mpv/0007):
  1. A light frame after a heavy one: twelve full-frame drawings need an 8192x4096 atlas,
     over a 4096 limit, for 2.5 s while the red line moves (a new frame each time); then a
     light frame (40 bars and the line) needs 2048x1024 at most. It must be drawn as it is
     when it comes first: before, the packer kept the heavy frame's size, laid the light
     frame out in 8192-wide rows, and it was not drawn either (nor any later frame).
  2. The heavy frames not drawn are said ONCE, naming the size they need and the GPU's
     limit (before: an error at every frame, naming the limit only), and once again for
     heavy frames after the light one was drawn.
  3. Frames whose atlas would pass what an image may be (57 full-frame drawings: 16384 x
     16384) are said, on the CPU drawing (the native-HDR surface's): once for a stretch of
     them, and again for one after a light frame (before: dropped with no message).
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
LIMIT = int(os.environ.get("ROXY_CHECK_MAX_TEXTURE", "0"))
APP = ["--no-config", "--profile=fast", "--hwdec=no", "--sub-ass-override=no",
       "--sub-scale-with-window=yes", "--sub-use-margins=no", "--embeddedfonts=yes",
       "--keep-open=always", "--osd-level=0", "--ao=null"]
GPU = ["--vo=gpu", "--gpu-context=x11egl", "--opengl-es=yes", "--geometry=1920x1080+0+0", "--no-border"]

HEAD = """[Script Info]
ScriptType: v4.00+
WrapStyle: 0
ScaledBorderAndShadow: yes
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

# mpv/0010 draws a frame whose images are many times the picture's size into one picture, which
# needs no atlas at all: these checks are of the atlas (frames under that size on a GPU with a
# small limit still need it), so here every frame is handed over as libass's images.
if "sub-ass-flatten" in subprocess.run([MPV, "--no-config", "--list-options"], capture_output=True, text=True).stdout:
    APP.append("--sub-ass-flatten=0")


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


def event(start, end, layer, style, text):
    return "Dialogue: %d,%s,%s,%s,,0,0,0,,%s\n" % (layer, start, end, style, text)


def rect(w, h):
    return "m 0 0 l %d 0 %d %d 0 %d" % (w, w, h, h)


def heavy(start, end, drawings):
    """[drawings] full-frame drawings, each a pixel smaller than the last (no two images
    alike), with the red line moving over them: a new frame at every frame."""
    lines = [event(start, end, 0, "Sign", "{\\an7\\pos(0,0)\\alpha&HF8&\\c&H%06X&\\p1}%s"
                   % ((i * 2654435761) & 0xFFFFFF, rect(1920 - i, 1080 - i))) for i in range(drawings)]
    return lines + [event(start, end, 100, "Red", "{\\move(900,540,1020,540)}RED TEXT ON TOP")]


def light(start, end):
    """40 bars and the red line standing still."""
    lines = [event(start, end, 0, "Sign", "{\\an7\\pos(%d,%d)\\c&H808080&\\p1}%s"
                   % (40 + (i % 5) * 360, 60 + (i // 5) * 60, rect(300, 40))) for i in range(40)]
    return lines + [event(start, end, 100, "Red", "{\\pos(960,540)}RED TEXT ON TOP")]


def script(path, *parts):
    with open(path, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join(line for part in parts for line in part))


def red_pixels(png):
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", png, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                         check=True, capture_output=True).stdout
    return sum(1 for i in range(0, len(raw) - 2, 3) if raw[i] > 180 and raw[i + 1] < 70 and raw[i + 2] < 70)


class Player:
    """An mpv driven over its IPC socket, as the app drives libmpv."""

    def __init__(self, log, args):
        self.sock = os.path.join(W, "mpv-%d.sock" % time.monotonic_ns())
        self.logf = open(log, "w")
        self.p = subprocess.Popen([MPV, "--input-ipc-server=" + self.sock] + args,
                                  stdout=self.logf, stderr=subprocess.STDOUT)
        for _ in range(400):
            if os.path.exists(self.sock):
                break
            time.sleep(0.05)
        self.s = socket.socket(socket.AF_UNIX)
        self.s.connect(self.sock)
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
        time.sleep(1.5)

    def until(self, pos):
        t0 = time.time()
        while time.time() - t0 < 120:
            t = self.cmd("get_property", "time-pos")
            if t is not None and t >= pos:
                return t
            time.sleep(0.05)
        return None

    def shot(self, png):
        self.cmd("screenshot-to-file", png, "window")

    def close(self):
        self.cmd("quit")
        self.p.wait(timeout=60)
        self.logf.close()


def main():
    video = os.path.join(W, "black.mkv")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "color=black:s=1920x1080:r=10:d=10",
                    "-c:v", "mpeg4", "-q:v", "2", video], check=True)
    subs = os.path.join(W, "heavy.ass")
    script(subs, heavy("0:00:01.00", "0:00:03.50", 12), light("0:00:04.00", "0:00:07.50"),
           heavy("0:00:08.00", "0:00:09.50", 12))

    # The light frame by itself: what it looks like drawn.
    log0 = os.path.join(W, "light.log")
    p = Player(log0, APP + GPU + ["-v", "--pause", "--start=5", "--sub-file=" + subs, video])
    p.settle()
    p.shot(os.path.join(W, "light.png"))
    time.sleep(1.5)
    p.close()
    alone = red_pixels(os.path.join(W, "light.png"))
    said_limit = re.search(r"Textures may be up to (\d+)x", open(log0).read())

    # The heavy frames played (each a new frame: the line moves), then the light one, then
    # heavy ones again. Marks in mpv's log divide the three.
    log1 = os.path.join(W, "heavy.log")
    p = Player(log1, APP + GPU + ["-v", "--start=1.2", "--sub-file=" + subs, video])
    p.until(3.2)
    p.cmd("print-text", "=== the light frame")
    p.cmd("set_property", "pause", True)
    p.cmd("seek", 5, "absolute+exact")
    p.settle()
    p.shot(os.path.join(W, "after.png"))
    time.sleep(1.5)
    p.cmd("print-text", "=== heavy again")
    p.cmd("seek", 8.1, "absolute+exact")
    p.cmd("set_property", "pause", False)
    p.until(9.2)
    p.cmd("set_property", "pause", True)
    p.close()
    after = red_pixels(os.path.join(W, "after.png"))
    parts = open(log1).read().split("=== ")
    if len(parts) != 3:
        result("the run went as planned", False, "%d parts in the log" % len(parts))
        parts = (parts + ["", "", ""])[:3]

    def over(text):
        return [m for m in re.findall(r"Reallocating OSD texture to (\d+)x(\d+)", text) if max(int(m[0]), int(m[1])) > LIMIT]

    def says(text):
        return re.findall(r"Subtitles of a frame not drawn: they need a (\d+)x(\d+) texture .*the GPU allows (\d+)x(\d+)", text)

    tried, said, said_light, said_again = over(parts[0]), says(parts[0]), says(parts[1]), says(parts[2])
    old = sum(part.count("OSD bitmaps do not fit") for part in parts)

    result("the GPU's texture limit held to %d for this check" % LIMIT, LIMIT > 0 and said_limit is not None
           and int(said_limit.group(1)) == LIMIT, "mpv says %s" % (said_limit.group(0) if said_limit else "nothing of it"))
    result("a light frame after heavy ones over the GPU's limit is drawn as when it comes first",
           alone >= 10000 and after >= 0.95 * alone, "red pixels: %d first, %d after the heavy frames" % (alone, after))
    result("heavy frames not drawn are said once, with the size they need and the GPU's limit, and once "
           "again after a frame that was drawn",
           len(tried) >= 3 and len(said) == 1 and max(int(said[0][0]), int(said[0][1])) > LIMIT
           and int(said[0][2]) == LIMIT and not said_light and len(over(parts[2])) >= 3 and len(said_again) == 1,
           "%d frames over the limit, %d said %s; at the light frame %d said; then %d over the limit, %d said "
           "(%d of the old message in all)" % (len(tried), len(said), ["%sx%s, limit %sx%s" % s for s in said],
                                               len(said_light), len(over(parts[2])), len(said_again), old))

    # Over what an image may be, on the CPU drawing (the native-HDR surface's): a stretch of
    # such frames, a light one, another stretch; every frame written out.
    huge = os.path.join(W, "huge.ass")
    script(huge, heavy("0:00:01.00", "0:00:02.00", 57), light("0:00:02.40", "0:00:03.00"),
           heavy("0:00:03.40", "0:00:04.40", 57))
    log2 = os.path.join(W, "huge-image.log")
    out = os.path.join(W, "img")
    os.makedirs(out, exist_ok=True)
    with open(log2, "w") as lf:
        subprocess.run([MPV] + APP + ["--keep-open=no", "--vo=image", "--vo-image-format=jpg", "--vo-image-outdir=" + out,
                                      "--start=1.2", "--end=4.3", "--sub-file=" + huge, video],
                       stdout=lf, stderr=subprocess.STDOUT, timeout=600)
    said = re.findall(r"Subtitles of a frame not drawn: their images need a (\d+)x(\d+) atlas", open(log2).read())
    frames = len(os.listdir(out))
    result("frames over what an image may be are said, once a stretch (the CPU drawing, as the native-HDR surface's)",
           frames >= 25 and said == [("16384", "16384")] * 2, "%d frames drawn, said %s" % (frames, said))

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
