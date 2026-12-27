"""A stream opened beside the one that plays, with a desktop build of the AAR's mpv (run.sh ahead).

usage: open-ahead-check.py <mpv> <work folder> [<how many steps check 8 takes, default 200> [<its seed>]]

mpv/0022: `open-ahead <url> [<start>]` opens a second stream while a file plays and reads its
beginning; `loadfile` of the same address then goes on with what is there, so the app can change
to another quality without a break. The files are made up (a minute of moving picture, sound and
subtitles), served by this script over HTTP at the rate a check says, all connections together,
as a line is shared. The server writes down who asked for what.

Checks:
  1. While the other stream is opened, the file that plays reads no more than 3 s ahead: the line
     is the other one's. `open-ahead` says how much of it is held, and it grows.
  2. loadfile of it goes on at once, with the server answering nothing any more at that moment, and
     asks for nothing a second time; from then on it reads as far ahead as the options say.
  3. The same for a file to be begun in its middle: with the start given, what is read is the part
     from there on, with the subtitle that is on screen there and began earlier, also when the options it is loaded with are not
     those that were in force when it was opened.
  4. An address the server refuses: `open-ahead` says -1, and the playing file reads on as before.
  5. Let go of (an empty address): its connection is closed, the property is gone, the playing file
     reads on as before; and asked for another one, the first is let go.
  6. Another file is loaded instead: what was opened ahead is let go, the other one plays.
  7. The keyframes of the opened stream around the place that plays are told (open-ahead-last and
     -next), and it is gone on with from any place in what is there, also when the next keyframe has
     not come yet; seeks after that find what they find in any file.
  8. Hundreds of these in any order, with seeks and pauses between them, and the player still
     plays (what it was told last).
Exit status 0 = all passed.
"""
import json
import os
import random
import re
import socket
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MPV, W = sys.argv[1], sys.argv[2]
LEN = 60
APP = ["--no-config", "--profile=fast", "--hwdec=no", "--vo=null", "--ao=null", "--idle=yes", "--keep-open=always",
       "--cache=yes", "--demuxer-max-bytes=64MiB", "--demuxer-max-back-bytes=16MiB", "--cache-secs=40",
       "--ordered-chapters=no", "--sid=1", "--really-quiet"]
failures = 0


def result(name, ok, say):
    global failures
    print("%s %s: %s" % ("PASS" if ok else "FAIL", name, say), flush=True)
    if not ok:
        failures += 1


def make(name, rate):
    """A minute of picture (a keyframe every 5 s), sound and a line of subtitles every 2 s."""
    srt = os.path.join(W, "ahead.srt")
    with open(srt, "w", encoding="utf-8") as f:
        for n in range(LEN // 2):
            f.write("%d\n00:00:%02d,000 --> 00:00:%02d,500\nline %d\n\n" % (n + 1, n * 2, n * 2 + 1, n))
    out = os.path.join(W, name + ".mkv")
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=320x180:r=24:d=%d" % LEN,
                    "-f", "lavfi", "-i", "sine=440:r=48000:d=%d" % LEN, "-i", srt, "-map", "0:v", "-map", "1:a", "-map", "2:s",
                    "-c:v", "mpeg4", "-g", "120", "-b:v", rate, "-minrate", rate, "-maxrate", rate, "-bufsize", "400k",
                    "-c:a", "aac", "-b:a", "96k", "-c:s", "ass", out], check=True)
    return os.path.getsize(out) * 8 / LEN


class Line:
    """What every connection together may send, in bytes a second (None: nothing at all)."""
    def __init__(self):
        self.lock = threading.Lock()
        self.rate = 1e9
        self.due = time.time()

    def wait(self, n):
        while True:
            with self.lock:
                rate = self.rate
                if rate:
                    now = time.time()
                    self.due = max(self.due, now - 0.02) + n / rate
                    left = self.due - now
                    break
            time.sleep(0.01)
        if left > 0:
            time.sleep(left)


line = Line()
asked = []      # (path, first byte) of every request
open_now = {}   # path -> connections being answered


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_GET(self):
        path = self.path.split("?")[0].strip("/")
        name = os.path.join(W, path.split("/")[-1])
        at = int((re.match(r"bytes=(\d+)-", self.headers.get("Range") or "") or [0, 0])[1])
        asked.append((self.path, at))
        line.wait(1500)
        if not os.path.exists(name):
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        size = os.path.getsize(name)
        self.send_response(206 if self.headers.get("Range") else 200)
        self.send_header("Content-Type", "video/x-matroska")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Range", "bytes %d-%d/%d" % (at, size - 1, size))
        self.send_header("Content-Length", str(size - at))
        self.end_headers()
        self.connection.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 65536)
        open_now[self.path] = open_now.get(self.path, 0) + 1
        try:
            with open(name, "rb") as f:
                f.seek(at)
                while True:
                    d = f.read(8192)
                    if not d:
                        break
                    line.wait(len(d))
                    self.wfile.write(d)
        except OSError:
            self.close_connection = True
        finally:
            open_now[self.path] -= 1


server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
server.daemon_threads = True
threading.Thread(target=server.serve_forever, daemon=True).start()
BASE = "http://127.0.0.1:%d/" % server.server_port


class Player:
    def __init__(self, *more):
        self.sock = os.path.join(W, "ahead.sock")
        if os.path.exists(self.sock):
            os.unlink(self.sock)
        self.log = os.path.join(W, "ahead.log")
        self.p = subprocess.Popen([MPV, *APP, "--input-ipc-server=" + self.sock, "--log-file=" + self.log, "--msg-level=all=v", *more],
                                  stdout=subprocess.DEVNULL)
        for _ in range(500):
            if os.path.exists(self.sock):
                break
            time.sleep(0.02)
        self.c = socket.socket(socket.AF_UNIX)
        self.c.connect(self.sock)
        self.id, self.answers, self.events, self.held = 0, {}, [], []
        threading.Thread(target=self.read, daemon=True).start()
        self.ask("observe_property", 1, "open-ahead")

    def read(self):
        buf = b""
        while True:
            try:
                d = self.c.recv(65536)
            except OSError:
                return
            if not d:
                return
            buf += d
            *lines, buf = buf.split(b"\n")
            for l in lines:
                m = json.loads(l)
                if m.get("event") == "property-change":
                    self.held.append((time.time(), m.get("data")))
                elif "event" in m:
                    self.events.append((time.time(), m["event"]))
                elif "request_id" in m:
                    self.answers[m["request_id"]] = m

    def ask(self, *c, limit=20):
        self.id += 1
        n = self.id
        self.c.sendall(json.dumps({"command": list(c), "request_id": n}).encode() + b"\n")
        end = time.time() + limit
        while n not in self.answers:
            if time.time() > end or self.p.poll() is not None:
                raise SystemExit("FAIL: the player does not answer %r (exit %r)" % (c, self.p.poll()))
            time.sleep(0.002)
        return self.answers[n]

    def get(self, name):
        a = self.ask("get_property", name)
        return a.get("data") if a.get("error") == "success" else None

    def until(self, what, limit=15):
        end = time.time() + limit
        while time.time() < end:
            if what():
                return True
            time.sleep(0.02)
        return False

    def load(self, url, **options):
        """loadfile; answers how long it took until the picture of it was there (None: it never was)."""
        t = time.time()
        self.ask("loadfile", url, "replace", -1, ",".join("%s=%s" % (k.replace("_", "-"), v) for k, v in options.items()))
        ok = self.until(lambda: any(e == "playback-restart" and at > t for at, e in self.events), 10)
        return next(at - t for at, e in self.events if e == "playback-restart" and at > t) if ok else None

    def ahead(self):
        return self.get("demuxer-cache-duration") or 0

    def end(self):
        self.p.kill()
        self.p.wait()


def counted(url):
    return [at for u, at in asked if BASE + u.strip("/") == url]


def play_a(p, rate, secs=1):
    """The first file plays with [secs] read ahead, over a line of [rate] bytes a second."""
    line.rate = rate
    p.load(BASE + "a.mkv?%d" % random.randrange(10 ** 9))
    p.until(lambda: p.ahead() >= secs)


def main():
    a, b = make("a", "1600k"), make("b", "600k")
    make("c", "600k")
    both = (a + b) / 8

    # 1, 2: a stream that begins where it is wanted (a conversion), over a line of twice what the playing file takes.
    p = Player()
    play_a(p, a / 8 * 2, 8)
    url = BASE + "b.mkv?one"
    had = p.ahead()
    said = p.ask("open-ahead", url)["error"]
    most = []
    ready = p.until(lambda: most.append(p.ahead()) or (p.get("open-ahead") or 0) >= 4, 10)
    result("the other stream is opened while the file plays", said == "success" and ready and len(p.held) >= 4,
           "%s, held %s s, said %d times" % (said, p.get("open-ahead"), len(p.held)))
    low = p.until(lambda: p.ahead() < 3.3, 12)
    time.sleep(1.5)
    now = p.ahead()
    result("the playing file reads no further than 3 s meanwhile", max(most or [99]) <= had + 0.7 and low and 1.5 < now < 3.6,
           "%.1f s ahead at the asking, %.1f at most after it, %.1f s in the end" % (had, max(most or [99]), now))
    held, at = p.get("open-ahead") or 0, p.get("time-pos") or 0
    result("no more than 20 s of the other are read past the place the playing file is at", held <= at + 21, "%.1f s, at %.1f s" % (held, at))
    line.rate = None
    took = p.load(url)
    result("it goes on with what is there", took is not None and took < 0.5 and len(counted(url)) == 1,
           "picture after %s s with the server silent, asked for %d times" % (None if took is None else round(took, 2), len(counted(url))))
    line.rate = both * 4
    far = p.until(lambda: p.ahead() > 25, 12)
    result("it reads ahead as any file from then on", far and p.get("open-ahead") is None, "%.1f s ahead" % p.ahead())
    p.end()

    # 3: a file to be begun in its middle, not at a keyframe (they stand at 30 and 35 s) and at one.
    for start in (33.2, 35.0):
        p = Player()
        play_a(p, both * 3, 5)
        url = BASE + "b.mkv?from%d" % start
        p.ask("open-ahead", url, start)
        ready = p.until(lambda: (p.get("open-ahead") or 0) >= 5, 15)
        before = len(counted(url))
        line.rate = None
        took = p.load(url, start=start, network_timeout=9, demuxer_mkv_subtitle_preroll_secs=0.5)
        at = p.get("time-pos") or 0
        time.sleep(0.2)
        subs = p.get("sub-text")
        result("a file begun at %s s" % start, ready and took is not None and took < 0.6 and len(counted(url)) == before and start - 0.1 <= at < start + 1
               and subs == "line %d" % (start // 2),
               "picture after %s s at %.2f s, asked for %d times before and %d after, the subtitle there: %r" % (None if took is None else round(took, 2), at, before, len(counted(url)), subs))
        p.end()

    # 7: the keyframes around the place that plays, and going on from one before the next is there.
    p = Player()
    play_a(p, both * 3, 5)
    url = BASE + "b.mkv?keys"
    p.ask("open-ahead", url, 2.0)
    seen = []
    end = time.time() + 9
    while time.time() < end and (p.get("time-pos") or 0) < 7.5:
        seen.append((p.get("time-pos") or 0, p.get("open-ahead-last"), p.get("open-ahead-next")))
        time.sleep(0.05)
    wrong = [s for s in seen if None not in s and not (s[1] - 0.1 <= s[0] < s[2] + 0.1 and s[1] % 5 == 0 and s[2] == s[1] + 5)]
    keys = sorted({s[1] for s in seen if s[1] is not None})
    line.rate = None
    took = p.load(url, start=p.get("time-pos"))
    result("the keyframes around the place that plays", not wrong and keys == [0, 5] and took is not None and took < 0.5 and p.get("open-ahead-next") is None,
           "every 5 s: %s at or before it, wrong %s; gone on from its place after %s s" % (keys, wrong[:2], None if took is None else round(took, 2)))
    p.end()
    p = Player()
    play_a(p, both * 3, 5)
    url = BASE + "b.mkv?part"
    p.ask("open-ahead", url, 31.0)
    p.until(lambda: (p.get("open-ahead") or 0) >= 2)
    line.rate = None
    held = p.get("open-ahead")
    took = p.load(url, start=32.0)
    result("gone on with inside it, the next keyframe not there yet", took is not None and took < 0.5 and 31.9 <= (p.get("time-pos") or 0) < 33,
           "%.1f s held from 31 s on, picture after %s s at %.2f s" % (held, None if took is None else round(took, 2), p.get("time-pos") or 0))
    # Back to before what is held: read again from the server, not taken for what is there.
    line.rate = both * 4
    p.ask("seek", 12, "absolute+exact")
    back = p.until(lambda: 12 <= (p.get("time-pos") or 0) < 14, 6)
    # A track chosen later has nothing of the time before: a place back there is read again.
    p.until(lambda: p.ahead() > 8, 8)
    p.ask("set_property", "aid", "no")
    p.ask("seek", 18, "absolute+exact")
    p.ask("set_property", "aid", 1)
    p.until(lambda: p.ahead() > 3, 8)
    p.ask("seek", 13, "absolute+exact")
    sound = p.until(lambda: 13 <= (p.get("time-pos") or 0) < 16 and (p.get("audio-pts") or 0) >= 13 and p.get("audio-pts") < 16, 6)
    result("and places after that as in any file", back and sound, "at %.2f s with its sound at %s s" % (p.get("time-pos") or 0, p.get("audio-pts")))
    p.end()

    # 4: refused.
    p = Player()
    play_a(p, a / 8 * 3, 4)
    p.ask("open-ahead", BASE + "none.mkv")
    no = p.until(lambda: p.get("open-ahead") == -1, 5)
    more = p.until(lambda: p.ahead() > 10, 12)
    result("one the server refuses", no and more and p.held[-1][1] == -1, "says %s, the playing file reads on: %.1f s ahead" % (p.get("open-ahead"), p.ahead()))

    # 5: let go of.
    first, second = BASE + "b.mkv?first", BASE + "b.mkv?second"
    play_a(p, a / 8 * 2, 4)
    p.ask("open-ahead", first)
    p.until(lambda: (p.get("open-ahead") or 0) > 1)
    p.ask("open-ahead", second)
    gone = p.until(lambda: open_now.get("/b.mkv?first") == 0, 3)
    p.until(lambda: (p.get("open-ahead") or 0) > 1)
    p.ask("open-ahead", "")
    gone2 = p.until(lambda: open_now.get("/b.mkv?second") == 0, 3)
    line.rate = a / 8 * 4
    more = p.until(lambda: p.ahead() > 10, 12)
    result("one that is let go", gone and gone2 and more and p.get("open-ahead") is None and p.held[-1][1] is None,
           "connections closed %s and %s, the playing file reads on: %.1f s ahead" % (gone, gone2, p.ahead()))

    # 6: another file loaded instead.
    play_a(p, both * 3, 4)
    p.ask("open-ahead", first + "x")
    p.until(lambda: (p.get("open-ahead") or 0) > 1)
    took = p.load(BASE + "c.mkv")
    gone = p.until(lambda: open_now.get("/b.mkv?firstx") == 0, 3)
    result("another file is loaded instead", took is not None and gone and (p.get("path") or "").endswith("c.mkv") and p.get("open-ahead") is None,
           "plays %s, connection closed %s" % ((p.get("path") or "").split("/")[-1], gone))

    # 8: anything in any order.
    steps = int(sys.argv[3]) if len(sys.argv) > 3 else 200
    dice = random.Random(int(sys.argv[4]) if len(sys.argv) > 4 else 22)
    line.rate = both * 6
    last = None
    for n in range(steps):
        what = dice.choice(["ahead", "ahead", "ahead", "start", "none", "gone", "load", "load", "other", "seek", "pause"])
        name = BASE + "b.mkv?r%d" % dice.randrange(6)
        if what in ("ahead", "start"):
            p.ask("open-ahead", name, *([dice.uniform(0, 50)] if what == "start" else []))
            last = name
        elif what == "none":
            p.ask("open-ahead", BASE + "none.mkv")
        elif what == "gone":
            p.ask("open-ahead", "")
        elif what == "load" and last:
            p.ask("loadfile", last, "replace", -1, "start=%.2f" % dice.uniform(0, 50) if dice.random() < 0.5 else "")
        elif what == "other":
            p.ask("loadfile", BASE + dice.choice(["a.mkv?q%d", "c.mkv?q%d"]) % n)
        elif what == "seek":
            p.ask("seek", dice.uniform(0, 55), "absolute+exact")
        else:
            p.ask("set_property", "pause", dice.random() < 0.5)
        time.sleep(dice.choice([0, 0, 0.02, 0.1, 0.4]))
    p.ask("set_property", "pause", False)
    end = BASE + "c.mkv?end"
    p.ask("open-ahead", end)
    p.until(lambda: (p.get("open-ahead") or 0) > 1)
    took = p.load(end)
    t0 = p.get("time-pos") or 0
    time.sleep(1)
    result("%d of these in any order" % steps, took is not None and (p.get("time-pos") or 0) > t0 + 0.5 and len(counted(end)) == 1,
           "the last one plays, asked for %d times" % len(counted(end)))
    p.end()
    return 1 if failures else 0


sys.exit(main())
