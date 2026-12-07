#!/usr/bin/env python3
"""Checks the rule of mpv/0002-audiotrack-raw-passthrough.patch against FFmpeg itself.

The patch takes each frame out of the IEC 61937 burst mpv's spdif "decoder" (FFmpeg's
S/PDIF muxer) put it in, and writes it to the sound output as it was. This applies the
same rule (raw_write_bursts in audio/out/ao_audiotrack.c) to a stream that muxer made and
compares the frames with the plain stream of the same sound: they must be the same bytes.

  ffmpeg -i film.mkv -map 0:a:0 -c copy -f spdif a.spdif -map 0:a:0 -c copy -f ac3 a.ac3
  check-raw-passthrough.py a.spdif a.ac3
  ffmpeg -i film.mkv -map 0:a:0 -c copy -f spdif d.spdif -map 0:a:0 -c copy -bsf:a dca_core -f dts d.dts
  check-raw-passthrough.py d.spdif d.dts
"""
import sys

BURSTS = {0x01: 1536 * 4, 0x0B: 512 * 4, 0x0C: 1024 * 4, 0x0D: 2048 * 4}  # AC-3, DTS I to III


def frames(spdif: bytes) -> tuple[bytes, int, int]:
    out, pos, bursts, skipped = bytearray(), 0, 0, 0
    while len(spdif) - pos >= 8:
        head, burst, length = spdif[pos:pos + 8], 0, 0
        if head[:4] == b"\x72\xf8\x1f\x4e":
            burst = BURSTS.get(head[4] & 0x1F, 0)
            length = (head[6] | head[7] << 8) >> 3
        if not burst or length < 2 or length > burst - 8:
            pos += 4
            skipped += 4
            continue
        if len(spdif) - pos < burst:
            break
        body = spdif[pos + 8:pos + 8 + length]
        for i in range(0, length - 1, 2):
            out += bytes((body[i + 1], body[i]))
        pos += burst
        bursts += 1
    return bytes(out), bursts, skipped


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    wrapped, plain = open(sys.argv[1], "rb").read(), open(sys.argv[2], "rb").read()
    got, bursts, skipped = frames(wrapped)
    same = got == plain
    print(f"{bursts} bursts, {skipped} bytes passed over, {len(got)} bytes of frames, "
          f"{len(plain)} in the plain stream: {'the same' if same else 'NOT the same'}")
    return 0 if same and bursts else 1


if __name__ == "__main__":
    sys.exit(main())
