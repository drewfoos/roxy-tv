"""A change of the subtitle or sound track while a file plays, with a desktop build of the AAR's mpv (run.sh tracks).

usage: tracks-check.py <mpv> <work folder> [<how long check 9 takes, default 60 s> [<its seed>]]

mpv/0025: with --demuxer-keep-tracks the packets of the tracks that are not on are kept as they pass, and a
track that is turned on goes on with them: nothing is read again, and the picture does not stand still.
mpv/0023 and 0024: a paused player asks again for lines that were not there yet, and a skip inside what is
loaded gives every line that is on screen. The files are made up, so that it is known which line is on screen
when: three subtitle tracks (dialogue, signs of a dozen lines at once, lines that stay for minutes) and three
sounds, served over HTTP at the rate a check says. What is shown is asked of the player (sub-text), and must be
what is due at that time, no line less and none more.

Checks:
  1. Changes of either on a line of twice the file's rate: the picture stands no longer than 0.3 s, the server
     is asked for nothing again, the lines are right within a moment.
  2. After a skip far ahead, a change there, and back into what was loaded before: the lines are there.
  3. A change and at once a skip into what is loaded, before the decoder was given anything: every line on
     screen, not only the one that began last.
  4. A conversion (no length, nothing can be read twice): the lines are there after a change.
  5. The sound after a change: each piece decoded is the track's own (its checksum, against the track played
     from its start), from the place that plays, without a hole, in step with the picture.
  6. Paused, a skip and a change right after it, on a slow line: the lines come.
  7. Blu-ray subtitles (pictures, which do not say how long they stay): the same picture as a player that was
     started at that place with that track; and once one of them began, a change reads nothing again.
  8. Little memory, and the option off: the lines are right all the same.
  9. Viewers who do all of this in any order, on lines of any speed, for a while.
 10. A skip far ahead and a change at once, where a line from before the place that was read from is still on
     screen: every line is there that reading the file again finds (that begins at the picture 11 s before,
     and before that for the lines), whether it was read again or taken from what was kept. In a file whose index has each line with its
     length, in one without the lengths, and in one whose index has no lines at all.
Exit status 0 = all passed.
"""
import json
import multiprocessing
import os
import random
import re
import socket
import struct
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MPV, W = sys.argv[1], sys.argv[2]
WALK_SECS = float(sys.argv[3]) if len(sys.argv) > 3 else 60
SEED = int(sys.argv[4]) if len(sys.argv) > 4 else 1
LEN = 300
# (An mpv without the patch, UPTO=22, has no such option: it is checked all the same, to see it fail.)
KEEP = "--demuxer-keep-tracks=yes" if b"demuxer-keep-tracks" in subprocess.run([MPV, "--no-config", "--list-options"], stdout=subprocess.PIPE).stdout \
    else "--demuxer-seekable-cache=yes"
APP = ["--no-config", "--profile=fast", "--hwdec=no", "--vo=null", "--ao=null", "--idle=yes", "--keep-open=always",
       "--cache=yes", "--demuxer-max-bytes=64MiB", "--demuxer-max-back-bytes=16MiB", "--cache-secs=60",
       "--ordered-chapters=no", "--sub-ass-override=no", "--subs-fallback=no", "--really-quiet", "--volume=0",
       "--screenshot-format=png", "--msg-level=all=v"]
failures = 0


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


# --- the files

ASS = """[Script Info]
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 720

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, \
StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: D,DejaVu Sans,40,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,10,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""


def lines_of(seed, dense=1.0):
    """(start, end, text) of a track: dialogue, signs of many lines at once, and a few that stay for long."""
    r = random.Random(seed)
    out, t, n = [], 0.3, 0
    while t < LEN - 3:
        out.append((t, min(t + r.uniform(0.6, 4.5), LEN - 0.5), "T%d-%d" % (seed, n)))
        n += 1
        if r.random() < 0.15:
            for _ in range(r.randint(3, 12)):
                out.append((t, min(t + r.uniform(0.2, 6), LEN - 0.5), "S%d-%d" % (seed, n)))
                n += 1
        t += r.uniform(0.4, 5) / dense
    for _ in range(6):
        s = r.uniform(0, LEN - 15)
        out.append((s, min(s + r.choice([11, 14, 20, 33, 60, 150]), LEN - 0.5), "L%d-%d" % (seed, n)))
        n += 1
    return sorted((round(a, 2), round(b, 2), x) for a, b, x in out)


def write_lines(path, lines):
    def at(t, comma):
        c = int(round(t * 100))
        return "%d:%02d:%02d%s%02d" % (c // 360000, c // 6000 % 60, c // 100 % 60, comma, c % 100)
    with open(path, "w", encoding="utf-8") as f:
        if path.endswith(".ass"):
            f.write(ASS + "".join("Dialogue: 0,%s,%s,D,,0,0,0,,%s\n" % (at(a, "."), at(b, "."), x) for a, b, x in lines))
        else:
            f.write("".join("%d\n0%s0 --> 0%s0\n%s\n\n" % (i, at(a, ","), at(b, ","), x) for i, (a, b, x) in enumerate(lines, 1)))


def write_pgs(path, seed):
    """Blu-ray subtitles: a box at a place of its own for each line. Now and then a line goes on in a set that
    uses the picture of the one before ("normal"), moved: that one is nothing without it. Returns how many sets."""
    r = random.Random(seed)
    out = bytearray()

    def segment(t, kind, data):
        out.extend(b"PG" + struct.pack(">IIBH", int(t * 90000), 0, kind, len(data)) + data)

    def show(t, number, state, box, new):
        objects = b"" if box is None else struct.pack(">HBBHH", 0, 0, 0, box[0], box[1])
        segment(t, 0x16, struct.pack(">HHBHBBBB", 1920, 1080, 0x10, number, state, 0, 0, 1 if box else 0) + objects)
        if box:
            segment(t, 0x17, struct.pack(">BBHHHH", 1, 0, box[0], box[1], 200, 80))
        if new:
            segment(t, 0x14, bytes([0, 0]) + bytes([1, r.randint(90, 230), r.randint(60, 200), r.randint(60, 200), 255]))
            row = b"\x00" + bytes([0xC0 | 200 >> 8, 200 & 255, 1]) + b"\x00\x00"
            segment(t, 0x15, struct.pack(">HBB", 0, 0, 0xC0) + (len(row) * 80 + 4).to_bytes(3, "big") + struct.pack(">HH", 200, 80) + row * 80)
        segment(t, 0x80, b"")

    t, n = 1.0, 0
    while t < LEN - 10:
        show(t, n, 0x80, (r.randint(0, 1700), r.randint(0, 990)), True)
        t, n = t + r.uniform(0.8, 4), n + 1
        if r.random() < 0.3:
            show(t, n, 0x00, (r.randint(0, 1700), r.randint(0, 990)), False)
            t, n = t + r.uniform(0.8, 4), n + 1
        if r.random() < 0.8:
            show(t, n, 0x00, None, False)
            t, n = t + r.uniform(0.3, 6), n + 1
    with open(path, "wb") as f:
        f.write(out)
    return n


def make(name, subs, sound, rate="4M", counts=()):
    """[subs]: paths. Sound n is a tone that climbs with the time, another one for each. [counts]: how many lines each
    of the subtitles has, written into the file as mkvmerge does it."""
    out = os.path.join(W, name + ".mkv")
    cmd = ["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=320x180:r=24:d=%d" % LEN]
    for a in range(3):
        cmd += ["-f", "lavfi", "-i", "aevalsrc='0.4*sin(2*PI*(%d*t+%d*t*t))':s=48000:d=%d" % (300 + 500 * a, 1 + a, LEN)]
    for p in subs:
        cmd += ["-i", p]
    for n in range(4 + len(subs)):
        cmd += ["-map", str(n)]
    kinds = {"ass": "ass", "srt": "srt", "sup": "copy"}
    for n, p in enumerate(subs):
        cmd += ["-c:s:%d" % n, kinds[p.split(".")[-1]]]
        if counts:
            cmd += ["-metadata:s:s:%d" % n, "NUMBER_OF_FRAMES=%d" % counts[n]]
    # (Without -max_interleave_delta 0 ffmpeg writes lines up to a minute late when its threads are held up.)
    subprocess.run(cmd + ["-c:v", "mpeg4", "-g", "120", "-b:v", rate, "-minrate", rate, "-maxrate", rate, "-bufsize", "1M",
                          "-c:a", sound, "-max_interleave_delta", "0", out], check=True)
    return out


def thin(name, out, lacks, counted=True):
    """A copy of the file whose index says less of its subtitles: not how long a line stays ([lacks] is "lengths"), or
    not that there is a line ([lacks] of its second). Not [counted]: nor does the file say how many lines a track has."""
    with open(os.path.join(W, name + ".mkv"), "rb") as f:
        d = bytearray(f.read())

    def number(at, keep=False):
        n = 9 - d[at].bit_length()
        v = int.from_bytes(d[at:at + n], "big")
        return (v if keep else v & (1 << 7 * n) - 1), at + n

    def parts(at, end):
        while at < end:
            kind, a = number(at, True)
            size, a = number(a)
            yield kind, at, a, min(a + size, end)
            at = a + size

    segment = [x for x in parts(0, len(d)) if x[0] == 0x18538067][0]
    subs, gone = set(), 0
    for kind, _, a, b in parts(segment[2], segment[3]):
        if kind == 0x1654AE6B:
            for _, _, a1, b1 in parts(a, b):
                has = {k: int.from_bytes(d[x:y], "big") for k, _, x, y in parts(a1, b1)}
                if has.get(0x83) == 17:
                    subs.add(has[0xD7])
        elif kind == 0x1C53BB6B:
            for k1, at1, a1, b1 in parts(a, b):
                time = next((int.from_bytes(d[x:y], "big") / 1000 for k, _, x, y in parts(a1, b1) if k == 0xB3), 0) if k1 == 0xBB else 0
                for k2, at2, a2, b2 in parts(a1, b1) if k1 == 0xBB else ():
                    has = {k: (at3, int.from_bytes(d[x:y], "big")) for k, at3, x, y in parts(a2, b2)} if k2 == 0xB7 else {}
                    if has and has[0xF7][1] in subs and (0xB2 in has if lacks == "lengths" else lacks(time)):
                        d[has[0xB2][0] if lacks == "lengths" else at2] = 0xEC       # (what it was is empty space now)
                        gone += 1
                # (One with nothing left in it goes too: for an empty one the player throws the whole index away.)
                if k1 == 0xBB and not any(k2 == 0xB7 for k2, _, _, _ in parts(a1, b1)):
                    d[at1] = 0xEC
    assert gone > 100, gone
    if not counted:
        assert d.count(b"NUMBER_OF_FRAMES") == len(subs)
        d = d.replace(b"NUMBER_OF_FRAMES", b"NOTHING_OF_KNOWN")
    with open(os.path.join(W, out + ".mkv"), "wb") as f:
        f.write(d)


def due(lines, t, slack=0.09):
    """The lines that must be on screen at t, and those that may (one of their ends is that near)."""
    return ([x for a, b, x in lines if a + slack <= t < b - slack], {x for a, b, x in lines if a - slack <= t < b + slack})


# --- the line and the server

class Line:
    """What every connection together may send, in bytes a second."""
    def __init__(self):
        self.lock = threading.Lock()
        self.rate = 1e9
        self.due = 0

    def wait(self, n):
        with self.lock:
            now = time.time()
            self.due = max(self.due, now - 0.02) + n / self.rate
            left = self.due - now
        if left > 0:
            time.sleep(left)


line = Line()
asked = []


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_GET(self):
        live = "live" in self.path      # a conversion: no ranges, no length
        name = os.path.join(W, self.path.split("?")[0].split("/")[-1])
        m = re.match(r"bytes=(\d+)-", self.headers.get("Range") or "")
        at = int(m[1]) if m and not live else 0
        asked.append(at)
        size = os.path.getsize(name)
        self.send_response(206 if m and not live else 200)
        if live:
            self.send_header("Connection", "close")
            self.close_connection = True
        else:
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Range", "bytes %d-%d/%d" % (at, size - 1, size))
            self.send_header("Content-Length", str(size - at))
        self.send_header("Content-Type", "video/x-matroska")
        self.end_headers()
        self.connection.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 65536)
        try:
            with open(name, "rb") as f:
                f.seek(at)
                while d := f.read(8192):
                    line.wait(len(d))
                    self.wfile.write(d)
        except OSError:
            self.close_connection = True


def serve():
    s = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    s.daemon_threads = True
    threading.Thread(target=s.serve_forever, daemon=True).start()
    return "http://127.0.0.1:%d/" % s.server_port


# --- the player

class Player:
    count = 0

    def __init__(self, *more):
        Player.count += 1
        name = os.path.join(W, "tracks-%d-%d" % (os.getpid(), Player.count))
        self.log = name + ".log"
        for x in (name + ".sock", self.log):
            if os.path.exists(x):
                os.unlink(x)
        self.p = subprocess.Popen([MPV, *APP, "--input-ipc-server=" + name + ".sock", "--log-file=" + self.log, *more], stdout=subprocess.DEVNULL)
        for n in range(500):
            try:
                self.c = socket.socket(socket.AF_UNIX)
                self.c.connect(name + ".sock")
                break
            except OSError:
                self.c.close()
                time.sleep(0.02)
        self.id, self.answers, self.restarts, self.cv = 0, {}, 0, threading.Condition()
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        buf = b""
        while True:
            try:
                d = self.c.recv(65536)
            except OSError:
                return
            if not d:
                return
            *ls, buf = (buf + d).split(b"\n")
            with self.cv:
                for m in map(json.loads, ls):
                    if m.get("event") == "playback-restart":
                        self.restarts += 1
                    elif "request_id" in m and "event" not in m:
                        self.answers[m["request_id"]] = m
                self.cv.notify_all()

    def ask(self, *c, limit=60):
        self.id += 1
        n, end = self.id, time.time() + limit
        self.c.sendall(json.dumps({"command": list(c), "request_id": n}).encode() + b"\n")
        with self.cv:
            while n not in self.answers:
                if time.time() > end or self.p.poll() is not None:
                    raise RuntimeError("the player does not answer %r (exit %r)" % (c, self.p.poll()))
                self.cv.wait(0.2)
            return self.answers.pop(n)

    def get(self, name):
        return self.ask("get_property", name).get("data")

    def set(self, name, v):
        self.ask("set_property", name, v)

    def go(self, *c):
        """A command, until the player plays from the new place."""
        n, end = self.restarts, time.time() + 60
        self.ask(*c)
        while self.restarts == n:
            if time.time() > end:
                raise RuntimeError("%r did not end" % (c,))
            time.sleep(0.01)

    def together(self, *commands):
        """Commands (the last one a skip) with nothing done by the player between them."""
        n, end = self.restarts, time.time() + 60
        self.c.sendall(b"".join(json.dumps({"command": c}).encode() + b"\n" for c in commands))
        while self.restarts == n and time.time() < end:
            time.sleep(0.01)

    def load(self, url, **o):
        self.go("loadfile", url, "replace", -1, ",".join("%s=%s" % x for x in o.items()))

    def seek(self, to):
        self.go("seek", to, "absolute+exact")

    def shown(self):
        return [x for x in (self.get("sub-text") or "").split("\n") if x]

    def said(self, what, since=0):
        with open(self.log, encoding="utf-8", errors="replace") as f:
            f.seek(since)
            return len(re.findall(what, f.read()))

    def end(self):
        self.p.kill()
        self.p.wait()


def look(p, lines, began=None, limit=2.0):
    """(place, lines missing, lines too many), once nothing is wrong any more, or [limit] s after the player
    has what it plays next. began: lines from before then are not asked for."""
    late = None
    while True:
        st = p.get("demuxer-cache-state") or {}
        t = p.get("time-pos")
        if t is None or p.get("paused-for-cache") or p.get("seeking") or st.get("debug-seeking") is not None or \
                (st.get("debug-ts-last") or -1) < t + 0.2 and not st.get("eof"):
            time.sleep(0.03)
            late = None
            continue
        late = late or time.time()
        a, shown, b = p.get("time-pos"), p.shown(), p.get("time-pos")
        starts = {x: s for s, _, x in lines}
        must = [x for x in due(lines, a)[0] if x in due(lines, b)[0] and (began is None or starts[x] >= began)]
        missing, extra = [x for x in must if x not in shown], [x for x in shown if x not in due(lines, a)[1] | due(lines, b)[1]]
        if not missing and not extra or time.time() > late + limit:
            return b, missing, extra
        time.sleep(0.05)


# --- the checks

def check_changes(url, subs):
    line.rate = 1.25e6
    p = Player(KEEP)
    p.load(url, sid=1, aid=1)
    time.sleep(8)
    worst, before, wrong, sub = 0, len(asked), [], 1
    for what, v in (("sid", 2), ("sid", 3), ("aid", 2), ("sid", 1), ("aid", 3), ("sid", "no"), ("sid", 2), ("aid", 1)):
        p.set(what, v)
        sub = v if what == "sid" else sub
        at = begun = time.time()
        last = None
        while time.time() < begun + 3:
            now = p.get("time-pos")
            if now != last:
                worst, at, last = max(worst, time.time() - at), time.time(), now
            time.sleep(0.005)
        worst = max(worst, time.time() - at)
        if sub != "no":
            t, missing, extra = look(p, subs[sub - 1])
            if missing or extra:
                wrong.append((what, v, round(t, 2), missing, extra))
    again = len(asked) - before
    p.end()
    result("1 changes", worst < 0.3 and not again and not wrong,
           "the picture stood %.2f s at most, the server was asked again %d times, wrong lines: %s" % (worst, again, wrong or "none"))


def check_back(url, subs):
    line.rate = 1e8
    p = Player(KEEP)
    p.load(url, sid=1, aid=1)
    time.sleep(3)
    p.set("pause", True)
    p.seek(200)
    time.sleep(0.5)
    p.set("sid", 2)
    wrong = []
    for t in (203, 5, 8, 14, 22, 30):
        p.seek(t)
        at, missing, extra = look(p, subs[1], began=t - 9)
        if missing or extra:
            wrong.append((round(at, 2), missing, extra))
    p.end()
    result("2 back to an old place", not wrong, "wrong lines: %s" % (wrong or "none"))


def check_ahead(url, subs):
    line.rate = 1e8
    wrong, looks = [], 0
    p = Player(KEEP)
    for sub in (1, 2, 3):
        # Places with a line that is not the last to have begun.
        there = [t for t in range(12, 45) if len(due(subs[sub - 1], t)[0]) > 1]
        for to in there[::max(len(there) // 4, 1)]:
            p.set("pause", False)
            p.load(url, sid=sub % 3 + 1, aid=1)
            time.sleep(1.5)
            p.set("pause", True)
            p.together(("set_property", "sid", sub), ("seek", to, "absolute+exact"))
            at, missing, extra = look(p, subs[sub - 1], limit=0.5)
            looks += 1
            if missing or extra or abs(at - to) > 0.1:
                wrong.append((sub, to, round(at, 2), missing, extra))
    p.end()
    result("3 skips in what is loaded", not wrong, "%d looks, wrong lines: %s" % (looks, wrong or "none"))


def check_conversion(url, subs):
    line.rate = 1e8
    p = Player(KEEP)
    p.load(url + "?live", sid=1, aid=1)
    time.sleep(6)
    wrong, looks = [], 0
    for sub in (2, 3, 1, 2):
        p.set("sid", sub)
        for _ in range(6):
            at, missing, extra = look(p, subs[sub - 1])
            looks += 1
            if missing or extra:
                wrong.append((round(at, 2), missing, extra))
            time.sleep(0.4)
    p.end()
    result("4 a conversion", not wrong, "%d looks, wrong lines: %s" % (looks, wrong or "none"))


def pieces(text):
    """(time, seconds, checksum) of each piece of sound decoded, as ashowinfo tells it."""
    return [(round(float(m[1]), 3), int(m[3]) / int(m[2]), m[4]) for m in
            re.finditer(r"ashowinfo.*?pts_time:(-?[\d.]+).*? rate:(\d+).*?nb_samples:(\d+) checksum:(\w+)", text)]


def check_sound(url, path):
    line.rate = 1e8
    show, truth = "--af=lavfi=[ashowinfo]", {}
    for aid in (1, 2, 3):
        log = os.path.join(W, "sound.log")
        subprocess.run([MPV, "--no-config", "--vid=no", "--sid=no", "--aid=%d" % aid, "--length=60", "--ao=null", "--ao-null-untimed",
                        "--really-quiet", "--no-terminal", "--log-file=" + log, "--msg-level=all=v", show, path], check=True)
        with open(log, encoding="utf-8", errors="replace") as f:
            truth[aid] = {(a, c) for a, _, c in pieces(f.read())}
    p = Player(KEEP, show)
    p.load(url, sid=1, aid=1)
    time.sleep(5)
    wrong, heard = [], 0
    for aid in (2, 3, 1, 3, 2, 1):
        since, t = os.path.getsize(p.log), p.get("time-pos")
        p.set("aid", aid)
        time.sleep(2.5)
        apart = p.get("avsync")
        with open(p.log, encoding="utf-8", errors="replace") as f:
            f.seek(since)
            text = f.read()
        got = pieces(text[max(text.find("] select track"), 0):])
        heard += len(got)
        if not got or got[0][0] > t + 0.05:
            wrong.append("track %d at %.2f begins at %s" % (aid, t, got and got[0][0]))
        if other := [x for x in got if (x[0], x[2]) not in truth[aid]]:
            wrong.append("track %d at %.2f: %d of %d pieces are not its own" % (aid, t, len(other), len(got)))
        if holes := [x[0] for x, y in zip(got, got[1:]) if abs(x[0] + x[1] - y[0]) > 0.003]:
            wrong.append("track %d at %.2f: holes at %s" % (aid, t, holes))
        if apart is None or abs(apart) > 0.06:
            wrong.append("track %d at %.2f: %s s from the picture" % (aid, t, apart))
    kept = p.said("goes on with the")
    p.end()
    result("5 the sound", not wrong and heard > 60 and kept == 6, "%d pieces heard, %d of 6 changes from what was kept, wrong: %s" % (heard, kept, wrong or "none"))


def check_paused(url, subs):
    line.rate = 5e6
    r, wrong = random.Random(5), []
    p = Player(KEEP)
    p.load(url, sid=1, aid=1)
    for sub in (3, 2, 1):
        p.set("sid", sub)
    time.sleep(1)
    p.set("pause", True)
    for n in range(16):
        # (By turns to a place that is loaded and to one that is not.)
        here = p.get("time-pos")
        to = here + r.uniform(1, 6) if n % 2 and here < LEN - 30 else r.uniform(0, LEN - 40)
        p.seek(to)
        sub = r.choice([x for x in (1, 2, 3) if x != sub])
        p.set("sid", sub)
        at, missing, extra = look(p, subs[sub - 1], began=to - 9)
        if missing or extra:
            wrong.append((round(at, 2), missing, extra))
    p.end()
    result("6 paused", not wrong, "16 changes right after a skip, wrong lines: %s" % (wrong or "none"))


def check_bluray(url):
    line.rate = 1e8
    r, differ, looks = random.Random(3), [], 0
    p, fresh = Player(KEEP), Player()

    def picture(q, name):
        f = os.path.join(W, name)
        q.ask("screenshot-to-file", f, "subtitles")
        return subprocess.run(["ffmpeg", "-v", "error", "-i", f, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"], stdout=subprocess.PIPE, check=True).stdout

    p.load(url, sid=1, aid=1, start=60)
    p.set("speed", 4)
    time.sleep(3)
    before, sub = len(asked), 1
    for n in range(12):
        p.set("pause", True)
        sub = r.choice([x for x in (1, 2, 3) if x != sub])
        p.set("sid", sub)
        time.sleep(0.4)
        t = p.get("time-pos")
        a = picture(p, "kept.png")
        reads = len(asked)
        # (Played there from a good way before, without a skip.)
        fresh.set("speed", 100)
        fresh.load(url, sid=sub, aid=1, start="%.3f" % (t - 25), end="%.3f" % (t + 0.02))
        fresh.set("pause", False)
        end = time.time() + 20
        while not fresh.get("eof-reached") and time.time() < end:
            time.sleep(0.01)
        b = picture(fresh, "fresh.png")
        before += len(asked) - reads
        looks += 1
        if a != b:      # (the time is written into the picture)
            differ.append((round(t, 3), "track %d" % sub))
        # A skip back and forth inside what is loaded: the same picture once more.
        for to in (t - 3, t - 0.004):
            p.seek(to)
        if picture(p, "kept.png") != b:
            differ.append((round(t, 3), "track %d after a skip" % sub))
        p.set("pause", False)
        time.sleep(1)
    again = len(asked) - before
    kept = p.said("goes on with the")
    p.end()
    fresh.end()
    result("7 Blu-ray subtitles", not differ and not again and kept == looks,
           "%d looks, %d changes from what was kept, asked again %d times, other pictures: %s" % (looks, kept, again, differ or "none"))


def check_index(url, files):
    line.rate = 1e8
    wrong, looks, kept = [], 0, {}
    # (It reads about 45 s ahead and no further.)
    p = Player(KEEP, "--demuxer-max-bytes=32MiB", "--demuxer-max-back-bytes=8MiB")
    for name, subs, back in files[:7]:
        for sub in (1, 2, 3):
            lines = subs[sub - 1]
            starts = {x: a for a, _, x in lines}
            # Places where a line is on screen that began before what is read there: the reader begins at the
            # picture's keyframe, every 5 s, and [back] before it for the lines.
            there = [t + 0.3 for t in range(75, LEN - 40) if any(starts[x] < t // 5 * 5 - back for x in due(lines, t + 0.3)[0])]
            for to in there[::max(len(there) // 5, 1)]:
                p.set("pause", False)
                # (Not from 0: the index is read with the first skip, and the first lines are to be looked up in it. It has
                # them all, also where it lacks those of later.)
                p.load(url.replace("tracks0", name), sid=sub % 3 + 1, aid=1, start=1)
                p.set("pause", True)
                end = time.time() + 10
                while (p.get("demuxer-cache-time") or 0) < 40 and time.time() < end:
                    time.sleep(0.02)
                p.seek(to)
                since = os.path.getsize(p.log)
                p.set("sid", sub)
                time.sleep(0.2)
                at, missing, extra = look(p, lines, limit=1)
                went_on = p.said("goes on with the", since)
                looks += 1
                kept[name] = kept.get(name, 0) + went_on
                missing = [x for x in missing if starts[x] > (to - 11) // 5 * 5 - back]
                if p.said("Discarding potentially broken"):
                    raise RuntimeError("the index of %s is not used at all" % name)
                if missing or extra:
                    wrong.append((name, sub, round(at, 2), [(x, starts[x]) for x in missing], extra, "kept" if went_on else "read again"))
    p.end()
    # (The whole index, with the count that says so, is the one that may be believed.)
    result("10 a line from before what was read", not wrong and looks > 60 and kept["tracks0"], "%d looks, from what was kept: %s; wrong lines: %s"
           % (looks, ", ".join("%s %d" % x for x in kept.items()), wrong[:8] or "none"))


def viewer(number, secs, files, more, answers):
    """One viewer of check 8 and 9, in a process of its own."""
    r, end, base = random.Random(SEED * 1000 + number), time.time() + secs, serve()
    p, looks, wrong, did = None, 0, [], []
    try:
        while time.time() < end:
            if p is None or r.random() < 0.03:
                if p:
                    p.end()
                line.rate = 1e9
                name, subs, back = r.choice(files)
                live, sub = r.random() < 0.15, r.randint(1, 3)
                start = 0 if live else r.choice([0, r.uniform(0, LEN - 60)])
                p = Player(*more)
                p.load(base + name + (".mkv?live" if live else ".mkv"), sid=sub, aid=r.randint(1, 3), start=start)
                line.rate = r.choice([2e6, 5e6, 2e7, 1e9])
                did = ["%s%s from %.2f, track %d" % (name, " as a conversion" if live else "", start, sub)]
            what, t = r.choices(["sub", "subs", "sound", "off", "seek", "pause", "play", "wait", "rate"], [8, 3, 4, 1, 5, 1, 2, 3, 1])[0], p.get("time-pos") or 0
            if what == "sub":
                sub = r.randint(1, 3)
                p.set("sid", sub)
            elif what == "subs":
                for _ in range(r.randint(2, 6)):
                    sub = r.randint(1, 3)
                    p.set("sid", sub)
                    time.sleep(r.choice([0, 0, 0.02, 0.2]))
            elif what == "sound":
                p.set("aid", r.randint(1, 3))
            elif what == "off":
                p.set("sid", "no")
                time.sleep(r.uniform(0, 1.5))
                p.set("sid", sub)
            elif what == "seek" and not live:
                to = min(max(t + r.choice([r.uniform(1, 30), -r.uniform(1, 45), r.uniform(-LEN, LEN)]), 0), LEN - 40)
                p.seek(to)
                what = "to %.2f" % to
                if r.random() < 0.3:
                    sub = r.randint(1, 3)
                    p.set("sid", sub)
            elif what in ("pause", "play"):
                p.set("pause", what == "pause")
            elif what == "rate":
                line.rate = r.choice([2e6, 5e6, 2e7, 1e9])
            did.append("%.2f %s (track %d)" % (t, what, sub))
            time.sleep(r.choice([0.05, 0.3, 0.3, 1.5]))
            if (p.get("time-pos") or 0) > LEN - 30:
                p.end()
                p = None
                continue
            at, missing, extra = look(p, subs[sub - 1])
            looks += 1
            # (Lines that began more than 10 s before the last place the file was read from are in no mpv, 1 s
            # where the index has no lengths. Where the last thing done was a change that read nothing again:
            # what reading again would have found.)
            with open(p.log, encoding="utf-8", errors="replace") as f:
                low = re.findall(r"(execute seek \(to|queuing seek to|\(sub\) goes on with) *(-?[\d.]+)?", f.read())
            places = [float(x[1]) for x in low if x[0][0] == "e"]
            first = max(places[-1], 0) // 5 * 5 - back if places else -1
            if low and low[-1][0][0] == "(":
                first = min(first, max(at - 11, 0) // 5 * 5 - back)
            starts = {x: a for a, _, x in subs[sub - 1]}
            missing = [x for x in missing if starts[x] >= first]
            if missing or extra:
                wrong.append("at %.2f missing %s, too many %s, after: %s" % (at, missing, extra, " | ".join(did[-8:])))
        kept = p.said("goes on with the") if p else 0
    except Exception as e:
        wrong.append("%r after: %s" % (e, " | ".join(did[-8:])))
        kept = 0
    if p:
        p.end()
    answers.put((looks, wrong, kept))


def viewers(name, count, secs, files, *more):
    answers = multiprocessing.Queue()
    ps = [multiprocessing.Process(target=viewer, args=(n, secs, files, more, answers)) for n in range(count)]
    for x in ps:
        x.start()
    got = [answers.get(timeout=secs + 120) for _ in ps]
    wrong = [w for g in got for w in g[1]]
    result(name, not wrong and sum(g[0] for g in got) > count * secs / 10, "%d looks, wrong: %s" % (sum(g[0] for g in got), "\n      ".join(wrong[:6]) or "none"))


def main():
    files = []
    for k, kinds in enumerate((("ass", "ass", "ass"), ("ass", "srt", "srt"))):
        subs = [lines_of(100 * k + n, 3 if n == 1 else 1) for n in range(3)]
        paths = [os.path.join(W, "tracks%d-%d.%s" % (k, n, kind)) for n, kind in enumerate(kinds)]
        for path, lines in zip(paths, subs):
            write_lines(path, lines)
        make("tracks%d" % k, paths, "ac3" if k else "flac", counts=[len(x) for x in subs])
        files.append(("tracks%d" % k, subs, 9.9))
        # What its index may lack: how long each line stays; every line; the lines after the first minute;
        # those of a stretch in the middle; the last two again, where the file has no count of its lines either.
        # (Nothing is read from further back for a line that an index with lengths does not list: 0.0.)
        for name, lacks, counted, back in (("lines", "lengths", True, 0.9), ("bare", lambda t: True, True, 0.9),
                                           ("begun", lambda t: t > 60, True, 0.0), ("hole", lambda t: 90 < t < 240, True, 0.0),
                                           ("begun2", lambda t: t > 60, False, 0.0), ("hole2", lambda t: 90 < t < 240, False, 0.0)):
            thin("tracks%d" % k, "tracks%d-%s" % (k, name), lacks, counted)
            files.append(("tracks%d-%s" % (k, name), subs, back))
    sups = [os.path.join(W, "bluray-%d.sup" % n) for n in range(3)]
    make("bluray", sups, "ac3", "1M", counts=[write_pgs(path, 40 + n) for n, path in enumerate(sups)])
    url, subs = serve() + "tracks0.mkv", files[0][1]
    check_changes(url, subs)
    check_back(url, subs)
    check_ahead(url, subs)
    check_conversion(url, subs)
    check_sound(url, os.path.join(W, "tracks0.mkv"))
    check_paused(url, subs)
    check_bluray(url.replace("tracks0", "bluray"))
    viewers("8 little memory", 3, 40, files, KEEP, "--demuxer-max-bytes=6MiB", "--demuxer-max-back-bytes=2MiB")
    viewers("9 anything in any order", 4, WALK_SECS, files, KEEP)
    check_index(url, files)
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
