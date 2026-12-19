"""The first AC-3 frame after a seek, decoded (run.sh encoder).

usage: first-frame.py find <decoded.f32> <channels>
           the number of the first frame after the seek: the stream was loud (the tone)
           and the place sought to is silent, so it is the first frame after a loud one
           whose last 1280 samples hold no tone on the front left (an encoder kept from
           before the seek leaves -52 dBFS there, and -18 dBFS on the LFE)
       first-frame.py check <decoded.f32> <channels> <label>
           the file holds the stream from that frame on, decoded by a new decoder (as a
           soundbar that starts afresh at the break hears it): its first frame must be
           silent on every channel, the first 256 samples (the overlap of the encoder's
           transform, where an encoder kept from before the seek puts the end of the old
           place) and the rest, both under -60 dBFS
"""
import array
import math
import sys

FRAME = 1536


def frames(path: str, channels: int, count: int = -1) -> array.array:
    data = array.array("f")
    with open(path, "rb") as f:
        data.frombytes(f.read(count * FRAME * channels * 4 if count > 0 else -1))
    return data


def peak(data: array.array, channels: int, first: int, last: int, only: int = -1) -> float:
    which = range(channels) if only < 0 else [only]
    p = max(abs(data[i * channels + c]) for i in range(first, last) for c in which)
    return -200.0 if p <= 0 else 20 * math.log10(p)


mode, path, channels = sys.argv[1], sys.argv[2], int(sys.argv[3])
if mode == "find":
    data = frames(path, channels)
    loud = False
    for n in range(len(data) // channels // FRAME):
        rest = peak(data, channels, n * FRAME + 256, (n + 1) * FRAME, only=0)
        if rest > -20:
            loud = True
        elif loud:
            print(n)
            sys.exit(0)
    sys.exit("no seek found in " + path)
data = frames(path, channels, 1)
head, rest = peak(data, channels, 0, 256), peak(data, channels, 256, FRAME)
ok = head < -60 and rest < -60
print("%s %s: the first 256 samples %.1f dBFS, the rest %.1f dBFS (both must be under -60)"
      % ("PASS" if ok else "FAIL", sys.argv[4], head, rest))
sys.exit(0 if ok else 1)
