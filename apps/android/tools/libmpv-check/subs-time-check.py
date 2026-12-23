"""Subtitles that take long to render, with a desktop build of the AAR's mpv (run.sh subtime).

usage: subs-time-check.py <mpv> <work folder>

Run under a virtual X server (xvfb-run), with mpv drawing as the app does (vo=gpu on GLES,
here Mesa's software GL) and the app's subtitle options. The subtitles are made up (red
pieces and white lines over a black picture) and are inside the file, as a library's are,
read well ahead of the picture, as the app's cache reads a stream. How long libass takes is
made up too: run.sh adds a
check-only line to the checked copy that makes every frame libass renders take
ROXY_CHECK_SUB_RENDER_MS longer (a television's 32-bit processor needs 125 ms for a frame of a
sign of 5,000 pieces, and half a second for its first), so the checks do not go by this
machine's speed.

Checks:
  1. libass/0001 + mpv/0008: a sign that stands is rendered once. 150 pieces stand for 8 s
     and every frame libass renders takes 70 ms: before, libass was asked for every picture
     and most pictures were dropped; now it renders the sign once and none is.
  2. mpv/0009: a line that moves (a new frame of subtitles for every picture, 70 ms each)
     does not hold the picture: before, it was rendered by the thread that shows the picture
     and most pictures were dropped; now the picture plays on and the line moves as fast as
     it can be rendered.
  3. mpv/0009: a sign whose first frame takes half a second is there on time: it is
     rendered ahead of the picture, at the time its lines begin; no picture is dropped and
     no frame of subtitles comes late but the very first, which has nothing on it (before:
     the picture stood for half a second when the sign came).
  4. mpv/0009: a picture that stands gets its subtitles: a paused player opened inside
     that sign, and one that seeks into it while paused, show it on the screen (the screen
     itself is looked at, not a screenshot of mpv's, which waits for its subtitles anyway);
     and a player paused while its subtitles are late (a line that moves, 300 ms a frame)
     draws the frame for the picture it stands on once that frame is there.
  5. mpv/0009: late subtitles show nothing that is over. A line that moves, 300 ms a frame:
     while it moves it is on the screen (the newest frame of it there is), and a quarter of
     a second after its end it is not, though the frame for that time is not rendered yet.
  6. The pictures are the same (also for plain text lines, which mpv turns into ASS
     itself): every frame of a file with lines that fade, move, change
     colour, fill as karaoke, push each other up, last one frame each and are cut by a clip,
     written out (vo=image) the new way and the old (both switches off), also with the
     file read only half a second ahead, so lines come in while it plays.
  7. mpv/0013: a change of lines right after a frame that moves takes no line off the
     screen that goes on across it. A line of dialogue stands from 1 s to 9 s; a sign moves
     above it until 5 s and another one stands from 5 s; every frame libass renders takes
     300 ms. The screen is recorded from 4 s to 7 s: the dialogue is on every picture of it
     (before, nothing was shown from 5 s until the frame for 5 s was rendered, because every
     frame kept from before held the sign that ended there).
  8. mpv/0015: libass renders a frame's events on threads of its own (one a core, at most four),
     and every picture of the file of check 6 is the same as on one thread.
  9. mpv/0017: a sign written as new lines for every picture (as typesetters make one that
     moves), each frame of it slower than a picture, takes nothing off the screen: a line of
     dialogue stands from 1 s to 9 s, the sign is up from 3 s to 8 s, a frame of subtitles
     takes 80 ms, and once 300. The dialogue and the sign are on every picture recorded from
     3.8 s to 7 s (before: on none, every line of the newest frame was over by the next
     picture; at about a picture's time a frame they flickered: My Dress-Up Darling on the TV).
     And when both are over, nothing stays.
 10. mpv/0018: a sign as large as the picture that follows another one is there when it is
     due. 14 layers over a picture of 1920x1080 move from 2 s to 4 s, as new lines for every
     picture, and stand again from 5.5 s to 8 s; a frame with something on it takes 500 ms. The
     sign is on every picture recorded from 5.5 s on, but for one at most (before: the frames
     of the first one, behind the picture by then, filled what may be kept, the second was
     begun when it was due and was half a second late: the title cards in an opening on the
     TV).
 11. mpv/0019: a player started in the middle shows every line that is on screen there. 1,200
     pieces of a sign and, after them in the file, a line of dialogue stand from 2 s to 10 s; the
     picture at 6 s is the same started there as played to (before: 500 lines at most, the
     rest of the drawing and the dialogue missing until they were over: the magazine cover in
     My Dress-Up Darling's second episode after a skip).
 12. mpv/0020: the first picture after a skip has its subtitles on it. A sign and a line of
     dialogue stand from 5 s, the picture has a white mark from then on, so each picture of
     the screen says whether it is of the new place; a playing player skips to 7 s and back
     to 2 s, eight times over. With frames of subtitles that take 150 ms both are on every
     picture of the new place (before: the picture came first and by itself, and the lines
     popped up after it). With frames that take 700 ms the picture does not wait for ever: it
     is there within half a second, and the lines follow. (Not caught here: a wait used up by
     a picture from before the skip that is drawn once more after it. It happened in a few of
     382 skips through real episodes; the core tells of the picture itself for that reason.) And a track turned on in the middle of playing holds no
     picture up.
 13. mpv/0021: a player given a file's fonts while it plays (sub-fonts-dir set to another
     folder: the app starts without fonts that take long to come) keeps the lines that are on
     screen. A sign and a line of dialogue stand from 2 s to 10 s, forty small lines come and go
     from 2.5 s on; the folder is changed at 5 s, and a second later both are there (before:
     every line that another had followed was gone until its end).
Exit status 0 = all passed.
"""
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time

MPV, W = sys.argv[1], sys.argv[2]
APP = ["--no-config", "--profile=fast", "--hwdec=no", "--sub-ass-override=no", "--sub-scale-with-window=yes",
       "--sub-use-margins=no", "--embeddedfonts=yes", "--osd-level=0", "--ao=null", "--sid=1"]
GPU = ["--vo=gpu", "--gpu-context=x11egl", "--opengl-es=yes", "--geometry=640x360+0+0", "--no-border",
       "--demuxer-readahead-secs=10"]
FPS = 24
LEN = 12

HEAD = """[Script Info]
ScriptType: v4.00+
WrapStyle: 0
ScaledBorderAndShadow: yes
PlayResX: 640
PlayResY: 360

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Sign,DejaVu Sans,20,&H000000FF,&H000000FF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,0,0,7,0,0,0,1
Style: Line,DejaVu Sans,28,&H00FFFFFF,&H0000FFFF,&H00000000,&H00000000,-1,0,0,0,100,100,0,0,1,2,0,2,10,10,12,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""

failures = 0


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


def stamp(sec):
    return "%d:%02d:%05.2f" % (sec // 3600, sec // 60 % 60, sec % 60)


def event(start, end, style, text, layer=0):
    return "Dialogue: %d,%s,%s,%s,,0,0,0,,%s\n" % (layer, stamp(start), stamp(end), style, text)


def sign(start, end, pieces=150):
    """Red pieces in rows over the upper half: a sign that stands."""
    return [event(start, end, "Sign", "{\\an7\\pos(%d,%d)\\p1}m 0 0 l 30 0 30 10 0 10"
                  % (20 + (i % 15) * 40, 10 + (i // 15) * 16)) for i in range(pieces)]


def moving(start, end):
    return [event(start, end, "Line", "{\\an5\\move(120,300,520,300)}a line that moves")]


def mixed():
    """Lines of every kind that goes by the time, and some that stand."""
    out = sign(0.5, 3.0, 30)
    out += [event(1.0, 4.0, "Line", "{\\fad(400,600)}a line that fades in and out")]
    out += [event(2.0, 5.5, "Line", "a second line, pushed up by the first")]
    out += [event(3.2, 7.0, "Sign", "{\\an7\\move(40,40,400,120,800,2400)\\p1}m 0 0 l 60 0 60 30 0 30")]
    out += [event(4.5, 8.5, "Line", "{\\an8\\t(500,2500,\\c&H00FF00&\\fscx150)}a line that changes")]
    out += [event(6.0, 9.5, "Line", "{\\an4\\kf80}ka{\\kf60}ra{\\kf100}o{\\kf60}ke")]
    out += [event(7.0 + n / 25.0, 7.0 + (n + 1) / 25.0, "Sign",
                  "{\\an7\\pos(%d,200)\\p1}m 0 0 l 20 0 20 20 0 20" % (100 + 6 * n)) for n in range(50)]
    out += [event(8.0, 11.0, "Line", "{\\an6\\clip(300,100,640,360)\\fad(0,800)}a line that is cut")]
    out += [event(9.0, 11.5, "Sign", "{\\an7\\pos(50,250)\\t(\\frz360)\\p1}m 0 0 l 40 0 40 40 0 40")]
    return out


def mux(name, subs, codec, mark="null"):
    mkv = os.path.join(W, name + ".mkv")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "color=black:s=640x360:r=%d:d=%d,%s" % (FPS, LEN, mark),
                    "-i", subs, "-map", "0:v", "-map", "1:s", "-c:v", "mpeg4", "-q:v", "5", "-c:s", codec, mkv], check=True)
    return mkv


def make(name, *parts, mark="null"):
    """A file with a black picture ([mark]: a filter that draws on it) and the lines inside it."""
    ass = os.path.join(W, name + ".ass")
    with open(ass, "w", encoding="utf-8") as f:
        f.write(HEAD + "".join(line for part in parts for line in part))
    return mux(name, ass, "ass", mark)


def make_plain(name):
    """The same with plain text lines (SubRip), which mpv turns into ASS itself: lines one
    after the other, two at once, and one in italics."""
    def at(sec):
        return "%02d:%02d:%06.3f" % (sec // 3600, sec // 60 % 60, sec % 60)
    lines = [(0.5, 2.0, "a plain line"), (2.0, 3.5, "the next one right after it"), (3.0, 5.0, "and one over it"),
             (6.0, 8.0, "<i>one in italics</i>"), (8.5, 11.0, "the last\nof two rows")]
    srt = os.path.join(W, name + ".srt")
    with open(srt, "w", encoding="utf-8") as f:
        for n, (a, b, text) in enumerate(lines):
            f.write("%d\n%s --> %s\n%s\n\n" % (n + 1, at(a).replace(".", ","), at(b).replace(".", ","), text))
    return mux(name, srt, "subrip")


def has_option(name):
    out = subprocess.run([MPV, "--no-config", "--list-options"], capture_output=True, text=True).stdout
    return re.search(r"^\s*--%s\b" % re.escape(name), out, re.M) is not None


class Player:
    """An mpv driven over its IPC socket, as the app drives libmpv."""

    def __init__(self, log, args, render_ms=0, ink_ms=0):
        self.sock = os.path.join(W, "mpv-%d.sock" % time.monotonic_ns())
        self.log = log
        self.logf = open(log, "w")
        env = dict(os.environ)
        if render_ms:
            env["ROXY_CHECK_SUB_RENDER_MS"] = str(render_ms)
        if ink_ms:
            env["ROXY_CHECK_SUB_INK_MS"] = str(ink_ms)
        self.t0 = time.monotonic()
        self.p = subprocess.Popen([MPV, "--input-ipc-server=" + self.sock, "--msg-level=all=warn,sub=v,sub/ass=v"] + args,
                                  stdout=self.logf, stderr=subprocess.STDOUT, env=env)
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

    def get(self, name):
        return self.cmd("get_property", name)

    def until_end(self):
        """Wait for the end of the file (--keep-open: it then stands on its last frame).
        Returns how long it took, and the longest time the picture stood on one frame on
        the way (the playback time asked 25 times a second)."""
        last, since, stood = None, time.monotonic(), 0.0
        while time.monotonic() - self.t0 < 120:
            if self.get("eof-reached"):
                break
            pos, now = self.get("time-pos"), time.monotonic()
            if pos != last:
                if last is not None:
                    stood = max(stood, now - since)
                last, since = pos, now
            time.sleep(0.04)
        return time.monotonic() - self.t0, stood

    def close(self):
        try:
            self.cmd("quit")
        except Exception:
            pass
        self.p.wait(timeout=60)
        self.logf.close()
        return open(self.log).read()


def played(name, mkv, render_ms, more=(), stand=0):
    """Plays the file to its end in real time, after standing paused on its first frame
    for [stand] seconds. Returns what mpv counted and said."""
    p = Player(os.path.join(W, name + ".log"),
               APP + GPU + ["--keep-open=always"] + (["--pause"] if stand else []) + list(more) + [mkv], render_ms)
    if stand:
        time.sleep(stand)
        p.cmd("set_property", "pause", False)
    wall, stood = p.until_end()
    wall -= stand
    dropped = p.get("frame-drop-count") or 0
    text = p.close()
    said = re.search(r"Subtitle frames: (\d+) asked for, (\d+) rendered", text)
    apart = re.search(r"apart from the picture: (\d+) were ready, (\d+) were waited for, (\d+) came late.*?(\d+) were rendered ahead", text)
    return {"dropped": dropped, "wall": wall, "stood": stood, "asked": int(said.group(1)) if said else None,
            "rendered": int(said.group(2)) if said else None,
            "late": int(apart.group(3)) if apart else None, "ahead": int(apart.group(4)) if apart else None}


def seen(raw):
    """Of a 640 x 360 picture: its red pixels (a sign), its white ones (a line), and where
    across the picture the white ones are (the middle of them)."""
    red = sum(1 for i in range(0, len(raw) - 2, 3) if raw[i] > 200 and raw[i + 1] < 60 and raw[i + 2] < 60)
    white = [i // 3 % 640 for i in range(0, len(raw) - 2, 3) if raw[i] > 200 and raw[i + 1] > 200 and raw[i + 2] > 200]
    return red, len(white), (sum(white) / len(white) if white else -1)


def on_screen():
    """What the screen itself shows where mpv's window is."""
    return seen(subprocess.run(["ffmpeg", "-v", "error", "-f", "x11grab", "-video_size", "640x360", "-i",
                                os.environ["DISPLAY"] + "+0,0", "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                               check=True, capture_output=True).stdout)


def recorded(seconds, fps=25):
    """What the screen shows where mpv's window is, [fps] times a second for [seconds]:
    (red, white, middle of the white) of each picture."""
    raw = subprocess.run(["ffmpeg", "-v", "error", "-f", "x11grab", "-framerate", str(fps), "-video_size", "640x360",
                          "-i", os.environ["DISPLAY"] + "+0,0", "-t", str(seconds), "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                         check=True, capture_output=True).stdout
    size = 640 * 360 * 3
    return [seen(raw[i:i + size]) for i in range(0, len(raw) - size + 1, size)]


def in_file(png):
    return seen(subprocess.run(["ffmpeg", "-v", "error", "-i", png, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                               check=True, capture_output=True).stdout)


def pictures(name, mkv, more):
    out = os.path.join(W, name)
    os.makedirs(out, exist_ok=True)
    subprocess.run([MPV] + APP + ["--untimed", "--vo=image", "--vo-image-format=png", "--vo-image-png-compression=1",
                                  "--vo-image-outdir=" + out, "--msg-level=all=warn"] + list(more) + [mkv],
                   stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT, timeout=600)
    return {f: open(os.path.join(out, f), "rb").read() for f in sorted(os.listdir(out))}


def main():
    hold = has_option("sub-ass-hold-frames")
    ahead = has_option("sub-render-ahead")
    frames = FPS * LEN

    plain = make("plain")
    base = played("plain", plain, 0)
    result("the picture plays by itself on this machine",
           base["dropped"] <= 5 and base["wall"] < LEN + 4 and base["stood"] < 0.2,
           "%d of %d pictures dropped with no subtitles, %.1f s for %d s, the picture stood %.2f s at most"
           % (base["dropped"], frames, base["wall"], LEN, base["stood"]))
    few = base["dropped"] + 4

    # 1. A sign that stands (0008 alone where the build has 0009 too).
    stands = make("stands", sign(1.0, 9.0))
    r = played("stands", stands, 70, ["--sub-render-ahead=no"] if ahead else [])
    result("a sign that stands is rendered once, and the picture plays on (each frame libass renders takes 70 ms)",
           r["dropped"] <= few and r["rendered"] is not None and r["rendered"] <= 4 and r["asked"] >= frames * 0.6,
           "%d pictures dropped (%d with no subtitles); libass asked for %s frames, rendered %s"
           % (r["dropped"], base["dropped"], r["asked"], r["rendered"]))

    # 2. A line that moves.
    moves = make("moves", moving(2.0, 8.0))
    r = played("moves", moves, 70)
    result("a line that moves does not hold the picture (each frame of it takes 70 ms)",
           r["dropped"] <= few and r["wall"] < LEN + 4 and (r["late"] or 0) >= 20,
           "%d pictures dropped (%d with no subtitles), %.1f s for %d s; %s frames of subtitles came late"
           % (r["dropped"], base["dropped"], r["wall"], LEN, r["late"]))

    # 3. A sign whose first frame takes half a second. (The player stands on its first
    # picture for two seconds first: the frame for that one, with nothing on it, takes its
    # half second too, and is the one frame that may come late.)
    appears = make("appears", sign(5.0, 9.0))
    r = played("appears", appears, 500, stand=2)
    result("a sign whose first frame takes half a second is there on time: rendered ahead, no picture waits",
           r["dropped"] <= few and r["stood"] < 0.3 and r["late"] is not None and r["late"] <= 1 and (r["ahead"] or 0) >= 1,
           "%d pictures dropped (%d with no subtitles), the picture stood %.2f s at most (%.2f s with no subtitles); "
           "%s frames came late, %s were rendered ahead"
           % (r["dropped"], base["dropped"], r["stood"], base["stood"], r["late"], r["ahead"]))

    # 4. A picture that stands gets its subtitles.
    p = Player(os.path.join(W, "paused.log"), APP + GPU + ["--keep-open=always", "--pause", "--start=6", appears], 500)
    time.sleep(3.0)
    shown = on_screen()[0]
    p.cmd("seek", 2, "absolute+exact")
    time.sleep(1.5)
    none = on_screen()[0]
    p.cmd("seek", 7, "absolute+exact")
    time.sleep(3.0)
    sought = on_screen()[0]
    p.close()
    result("a paused player shows a sign that takes half a second: opened inside it, and after a seek into it",
           shown >= 20000 and none < 500 and abs(sought - shown) <= 0.05 * shown,
           "red pixels on the screen: %d opened inside the sign, %d before it, %d after a seek into it" % (shown, none, sought))

    # (4, on:) paused while its subtitles are late: a line that moves, 300 ms a frame, so
    # what is on the screen at the pause is an older frame of it. The frame for the picture
    # it stands on comes after the pause, and has to be drawn then: the line is then where
    # mpv's own screenshot of that picture has it (one made from the picture and its
    # subtitles, which waits for them; a screenshot of the window is the screen again).
    slow = make("slow", moving(2.0, 6.0))
    p = Player(os.path.join(W, "pause-late.log"), APP + GPU + ["--keep-open=always", slow], 300)
    while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 4.0:
        time.sleep(0.02)
    p.cmd("set_property", "pause", True)
    time.sleep(2.0)
    shown = on_screen()
    p.cmd("screenshot-to-file", os.path.join(W, "pause-late.png"), "subtitles")
    time.sleep(1.0)
    p.close()
    right = in_file(os.path.join(W, "pause-late.png"))
    result("a player paused while its subtitles are late draws them where they belong once they are there",
           shown[1] >= 300 and right[1] >= 300 and abs(shown[2] - right[2]) <= 3,
           "the line's middle on the screen two seconds after the pause: %.0f of 640 across; in mpv's screenshot of that picture: %.0f"
           % (shown[2], right[2]))

    # 5. Late subtitles show nothing that is over.
    p = Player(os.path.join(W, "slow.log"), APP + GPU + ["--keep-open=always", slow], 300)
    during = after = None
    while time.monotonic() - p.t0 < 60:
        pos = p.get("time-pos") or 0
        if during is None and pos >= 4.0:
            during = on_screen()[1]
        if pos >= 6.25:
            after = on_screen()[1]
            break
        time.sleep(0.02)
    text = p.close()
    late = re.search(r"(\d+) came late", text)
    result("late subtitles show a line while it lasts and not after its end (each frame of it takes 300 ms)",
           during is not None and during >= 300 and after is not None and after < 30 and late and int(late.group(1)) >= 30,
           "white pixels on the screen: %s while the line moves, %s a quarter of a second after its end; %s frames came late"
           % (during, after, late.group(1) if late else None))

    # 7. A change of lines after a frame that moves.
    cut = make("cut", [event(1.0, 9.0, "Line", "the line of dialogue stands")],
               [event(2.0, 5.0, "Sign", "{\\an7\\move(20,20,400,20)\\p1}m 0 0 l 120 0 120 40 0 40")],
               [event(5.0, 8.0, "Sign", "{\\an7\\pos(300,60)\\p1}m 0 0 l 160 0 160 60 0 60")])
    p = Player(os.path.join(W, "cut.log"), APP + GPU + ["--keep-open=always", cut], 300)
    while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 4.0:
        time.sleep(0.02)
    rows = recorded(3.0)
    text = p.close()
    gone = sum(1 for r in rows if r[1] < 100)
    late = re.search(r"(\d+) came late", text)
    result("a change of lines after a frame that moves takes no line off the screen that goes on (each frame 300 ms)",
           len(rows) >= 50 and gone == 0 and late and int(late.group(1)) >= 5,
           "%d pictures of the screen recorded from 4 s to 7 s, the line of dialogue missing from %d; %s frames came late"
           % (len(rows), gone, late.group(1) if late else None))

    # 9. New lines for every picture.
    rows9 = []
    for n in range(int(5.0 * FPS)):
        a = 3.0 + n / FPS
        rows9 += [event(a, a + 1 / FPS, "Sign", "{\\an7\\pos(%d,%d)\\p1}m 0 0 l 30 0 30 10 0 10"
                        % (20 + (i % 10) * 34 + 2 * (n % 60), 10 + (i // 10) * 16)) for i in range(20)]
    each = make("each", [event(1.0, 9.0, "Line", "the line of dialogue stands")], rows9)
    for ms in (80, 300):
        p = Player(os.path.join(W, "each%d.log" % ms), APP + GPU + ["--keep-open=always", each], ms)
        while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 3.8:
            time.sleep(0.02)
        rows = recorded(3.2)
        after = None
        while time.monotonic() - p.t0 < 60:
            if (p.get("time-pos") or 0) >= 9.7:
                after = on_screen()
                break
            time.sleep(0.02)
        text = p.close()
        line_gone = sum(1 for r in rows if r[1] < 100)
        sign_gone = sum(1 for r in rows if r[0] < 100)
        late = re.search(r"(\d+) came late", text)
        result("a sign of new lines for every picture takes nothing off the screen (each frame %d ms)" % ms,
               len(rows) >= 50 and line_gone == 0 and sign_gone == 0 and late and int(late.group(1)) >= 40
               and after is not None and after[0] < 100 and after[1] < 100,
               "%d pictures of the screen recorded from 3.8 s to 7 s, the dialogue missing from %d, the sign from %d; %s frames came late; "
               "after the last line red %s, white %s" % (len(rows), line_gone, sign_gone, late.group(1) if late else None,
                                                         after and after[0], after and after[1]))

    # 10. A large sign after a large one that moved. The picture itself has a white mark from
    # 5.5 s on, above the sign, so each picture of the screen says whether the sign is due.
    def large(start, end, x=0):
        return [event(start, end, "Sign", "{\\an7\\pos(%d,0)\\alpha&HC0&\\p1}m 0 15 l 640 15 640 360 0 360" % x, i)
                for i in range(14)]
    two = make("two", *[large(2.0 + n / FPS, 2.0 + (n + 1) / FPS, n % 9) for n in range(2 * FPS)], large(5.5, 8.0),
               mark="drawbox=0:0:80:14:white:fill:enable='gte(t,5.5)'")
    p = Player(os.path.join(W, "two.log"), APP + GPU + ["--geometry=1920x1080+0+0", "--keep-open=always", two], ink_ms=500)
    while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 5.0:
        time.sleep(0.02)
    rows = recorded(1.6)
    p.close()
    early = [r for r in rows if r[1] < 1000]
    due = [r for r in rows if r[1] >= 1000]
    none = sum(1 for r in due if r[0] < 100000)
    result("a large sign after a large one that moved is there when it is due (each frame 500 ms)",
           len(early) >= 3 and all(r[0] < 500 for r in early) and len(due) >= 15 and none <= 1,
           "%d pictures of the screen recorded before the second sign is due, %d with a sign on them; %d from then on, %d without it"
           % (len(early), sum(1 for r in early if r[0] >= 500), len(due), none))

    # 11. More lines on screen than a player that starts there used to take.
    crowd = make("crowd", [event(2.0, 10.0, "Sign", "{\\an7\\pos(%d,%d)\\p1}m 0 0 l 8 0 8 4 0 4"
                                 % (4 + (i % 60) * 10, 4 + (i // 60) * 8)) for i in range(1200)],
                 [event(2.0, 10.0, "Line", "the line of dialogue, last in the file")])
    through = pictures("crowd-through", crowd, ["--end=6.5"])
    there = pictures("crowd-there", crowd, ["--start=6", "--frames=1"])
    at6 = "%08d.png" % (6 * FPS + 1)
    first = sorted(there)[0] if there else ""
    want = in_file(os.path.join(W, "crowd-through", at6)) if at6 in through else (0, 0, 0)
    got = in_file(os.path.join(W, "crowd-there", first)) if there else (0, 0, 0)
    result("a player started in the middle shows every line that is on screen there (1,201 of them)",
           want[0] >= 1200 * 20 and want[1] > 300 and got == want,   # (a piece: 8 x 4, its edges softer)
           "red and white pixels at 6 s: %d and %d played to, %d and %d started there" % (want[0], want[1], got[0], got[1]))

    # 12. The first picture after a skip.
    skip = make("skip", [event(5.0, 11.0, "Line", "the line of dialogue stands")], sign(5.0, 11.0),
                mark="drawbox=0:340:640:20:white:fill:enable='gte(t,5)'")
    for ms in (150, 700):
        p = Player(os.path.join(W, "skip%d.log" % ms), APP + GPU + ["--keep-open=always", skip], ms)
        while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 2.0:
            time.sleep(0.02)
        rows, times = [], 8 if ms == 150 else 1
        film = threading.Thread(target=lambda: rows.extend(recorded(2.0 + 1.6 * times, 50)))
        film.start()
        time.sleep(1.0)
        for n in range(times):
            if n:
                p.cmd("seek", 2, "absolute+exact")
                time.sleep(0.8)
            p.cmd("seek", 7, "absolute+exact")
            time.sleep(0.8)
        film.join()
        text = p.close()
        new = [n for n, r in enumerate(rows) if r[1] >= 10000]    # the mark alone: 640 x 20
        bare = [n for n in new if rows[n][0] < 20000]
        said = re.search(r"(\d+) first pictures of a place waited for theirs, (\d+) ms at most, (\d+) of them in vain", text)
        most = int(said.group(2)) if said else -1
        if ms == 150:
            result("the first picture after a skip has its subtitles on it (each frame %d ms)" % ms,
                   len(new) >= 30 and not bare and said and int(said.group(3)) == 0,
                   "%d pictures of the screen from the new place in 8 skips, %d without the sign; the longest wait: %d ms"
                   % (len(new), len(bare), most))
        else:
            result("a picture after a skip does not wait for ever for its subtitles (each frame %d ms)" % ms,
                   len(new) >= 30 and 5 <= len(bare) <= 40 and bare == new[:len(bare)] and 240 <= most <= 400
                   and rows[-1][0] >= 20000,
                   "%d pictures of the screen from the new place, the first %d without the sign, which then came; the longest wait: %d ms"
                   % (len(new), len(bare), most))
    p = Player(os.path.join(W, "turned-on.log"), APP + GPU + ["--sid=no", "--keep-open=always", skip], 150)
    while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 5.5:
        time.sleep(0.02)
    p.cmd("set_property", "sid", 1)
    time.sleep(1.5)
    on = on_screen()[0]
    text = p.close()
    said = re.search(r"(\d+) first pictures of a place waited", text)
    result("a track turned on in the middle of playing holds no picture up",
           on >= 20000 and said is not None and int(said.group(1)) == 0,
           "red pixels on the screen a second and a half later: %d; pictures that waited longer: %s"
           % (on, said.group(1) if said else None))

    # 13. The subtitles made anew while lines are on screen.
    later = make("later", [event(2.0, 10.0, "Line", "the line of dialogue stands")], sign(2.0, 10.0),
                 [event(2.5 + n / 10, 2.55 + n / 10, "Sign", "{\\an7\\pos(0,0)\\p1}m 0 0 l 2 0 2 2 0 2") for n in range(40)])
    os.makedirs(os.path.join(W, "fonts-that-came"), exist_ok=True)
    p = Player(os.path.join(W, "later.log"), APP + GPU + ["--keep-open=always", later])
    while time.monotonic() - p.t0 < 60 and (p.get("time-pos") or 0) < 5.0:
        time.sleep(0.02)
    was = on_screen()
    p.cmd("set_property", "sub-fonts-dir", os.path.join(W, "fonts-that-came"))
    time.sleep(1.0)
    now, at = on_screen(), p.get("time-pos") or 0
    p.close()
    result("lines on screen stay when the player is given the file's fonts later",
           was[0] >= 20000 and was[1] > 300 and at < 9 and now[1] == was[1]
           and abs(now[0] - was[0]) in (0, 4),    # (the mark of 2 x 2, which comes and goes ten times a second)
           "red and white pixels on the screen before: %d and %d; a second after: %d and %d" % (was[0], was[1], now[0], now[1]))

    # 6. The same pictures the new way and the old.
    if hold and ahead:
        mix = make("mixed", mixed())
        plain = make_plain("plaintext")
        old = ["--sub-ass-hold-frames=no", "--sub-render-ahead=no"]
        comes = ["--cache=no", "--demuxer-readahead-secs=0.5"]
        for name, mkv, more in (("styled lines, the file read whole", mix, []), ("styled lines, read as it plays", mix, comes),
                                ("plain text lines, read as it plays", plain, comes)):
            a = pictures("old-" + name.replace(" ", "-").replace(",", ""), mkv, old + more)
            b = pictures("new-" + name.replace(" ", "-").replace(",", ""), mkv, more)
            differ = [f for f in a if a[f] != b.get(f)]
            lit = sum(1 for f in a if a[f] != a[sorted(a)[0]])
            result("every picture is the same the new way as the old (%s)" % name,
                   len(a) >= frames - 2 and len(a) == len(b) and not differ and lit >= frames // 3,
                   "%d pictures the old way (%d with lines on them), %d the new, %d differ%s"
                   % (len(a), lit, len(b), len(differ), (": " + ", ".join(differ[:4])) if differ else ""))
    else:
        result("every picture is the same the new way as the old", False,
               "this mpv has no --sub-ass-hold-frames and --sub-render-ahead to compare with")

    # 8. libass's threads.
    if has_option("sub-ass-threads"):
        mix = make("mixed", mixed())
        one = pictures("threads-1", mix, ["--sub-ass-threads=1"])
        many = pictures("threads-default", mix, ["--msg-level=all=warn,sub=v"])
        differ = [f for f in one if one[f] != many.get(f)]
        said = subprocess.run([MPV] + APP + ["--vo=null", "--ao=null", "--end=1", "--msg-level=all=warn,sub=v", mix],
                              capture_output=True, text=True, timeout=120).stdout
        n = re.search(r"libass renders a frame's events on (\d+) threads", said)
        result("libass renders a frame's events on threads, and every picture is the same as on one",
               n is not None and int(n.group(1)) > 1 and len(one) >= frames - 2 and len(one) == len(many) and not differ,
               "%s threads; %d pictures on one thread, %d on them, %d differ" % (n.group(1) if n else "no word of", len(one),
                                                                                len(many), len(differ)))
    else:
        result("libass renders a frame's events on threads", False, "this mpv has no --sub-ass-threads")

    print("all passed" if not failures else "FAILED")
    return 1 if failures else 0


sys.exit(main())
