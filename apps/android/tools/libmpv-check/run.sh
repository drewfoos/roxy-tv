#!/bin/bash
# Checks what Roxy's mpv patches (../libmpv-patches/mpv) do, on this machine, without a
# device: in a container (Dockerfile beside it), with the sources the libmpv build fetched
# ($LIBMPV_WORK, default ~/build/libmpv: ../libmpv-build/build.sh has run once). Nothing is
# installed on the machine itself, and nothing is left behind.
#
#   tools/libmpv-check/run.sh              every check
#   tools/libmpv-check/run.sh encoder      mpv/0003: a desktop build of the AAR's mpv encodes
#                                          surround to Dolby Digital across a seek, as the
#                                          TV does; the first frame after the seek must hold
#                                          nothing of the old place (heard by a new decoder,
#                                          as a soundbar that starts afresh at the break)
#   tools/libmpv-check/run.sh audiotrack   mpv/0004-0006: the Android sound output against a
#                                          stand-in AudioTrack (audiotrack-check.c): pauses,
#                                          seeks, timestamps, the latency below the track, a
#                                          track that died (... audiotrack dead: that group only)
#   tools/libmpv-check/run.sh subtitles    mpv/0007: subtitles too large for the GPU, drawn
#                                          with vo=gpu (GLES, Mesa's software GL in a virtual
#                                          X server, its texture limit held to 4096 by a
#                                          check-only line) and vo=image (subs-check.py)
#   UPTO=2 tools/libmpv-check/run.sh ...   with the mpv patches up to 0002 only: the checks of
#                                          a later patch then fail (see a check fail without
#                                          its fix)
#
# Exit status 0 = everything passed. About three minutes, most of it the desktop build.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
PATCHES=$HERE/../libmpv-patches/mpv
B=${LIBMPV_WORK:-$HOME/build/libmpv}/libmpv-android/buildscripts
WHAT=${1:-all}
GROUP=${2:-}
UPTO=${UPTO:-9999}
if [ ! -d "$B/deps/mpv/.git" ] || [ ! -d "$B/deps/libplacebo/src" ]; then
  echo "no mpv sources in $B/deps: run ../libmpv-build/build.sh once" >&2
  exit 2
fi
JNI=$(ls "$B"/sdk/android-sdk-linux/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/jni.h | head -n 1)

W=$(mktemp -d "${TMPDIR:-/tmp}/libmpv-check.XXXXXX")
trap 'rm -r -- "$W"' EXIT
mkdir -p "$W/mpv/subprojects/libplacebo" "$W/jni"
cp "$JNI" "$W/jni/"

# mpv as its tag has it, then Roxy's patches (the build applies them the same way).
git -C "$B/deps/mpv" archive HEAD | tar -x -C "$W/mpv"
for p in "$PATCHES"/*.patch; do
  n=$(basename "$p" | cut -c1-4)
  [ "$((10#$n))" -le "$UPTO" ] || continue
  (cd "$W/mpv" && git apply "$p")
  echo "with mpv/$(basename "$p")"
done
# A check-only line, never in the AAR: the GPU's texture limit held to ROXY_CHECK_MAX_TEXTURE
# (when set), as a GPU with a smaller one has it.
sed -i -e '1i #include <stdlib.h>' -e 's|^    ra->max_texture_wh = ival;$|&\n    if (getenv("ROXY_CHECK_MAX_TEXTURE")) ra->max_texture_wh = MPMIN(ra->max_texture_wh, atoi(getenv("ROXY_CHECK_MAX_TEXTURE")));|' \
  "$W/mpv/video/out/opengl/ra_gl.c"
grep -q ROXY_CHECK_MAX_TEXTURE "$W/mpv/video/out/opengl/ra_gl.c" || { echo "the texture limit line did not apply" >&2; exit 2; }
# The libplacebo the AAR's mpv needs (7.387; Debian has an older one), built with it.
(cd "$B/deps/libplacebo" && tar -c --exclude=./.git --exclude='./_build*' .) | tar -x -C "$W/mpv/subprojects/libplacebo"

docker build -q -t roxy-libmpv-check "$HERE" >/dev/null
RUN=(docker run --rm --init --network none --cpus 4 --memory 4g -u "$(id -u):$(id -g)" -e HOME=/tmp -v "$W:/w" -v "$HERE:/h:ro" roxy-libmpv-check)

echo "== a desktop mpv from those sources"
if ! "${RUN[@]}" sh -c 'cd /w/mpv && meson setup build --buildtype=release -Dauto_features=disabled -Dlua=disabled \
      -Dlibmpv=false -Dcplayer=true -Dgpl=true -Dgl=enabled -Degl=enabled -Dx11=enabled -Degl-x11=enabled -Dvulkan=disabled \
      --force-fallback-for=libplacebo -Dlibplacebo:demos=false -Dlibplacebo:vulkan=disabled -Dlibplacebo:opengl=enabled \
      >/w/meson.log 2>&1 && ninja -C build >/w/ninja.log 2>&1'; then
  tail -n 30 "$W/meson.log" "$W/ninja.log" 2>/dev/null
  exit 2
fi

failed=0

if [ "$WHAT" = all ] || [ "$WHAT" = encoder ]; then
  echo "== mpv/0003: Dolby Digital encoded across a seek"
  # 8 s, 5.1, silent but for a 1 kHz tone at -6 dBFS from 3 to 6 s. Played from the start to
  # 5 s (in the tone), then a seek back to 1 s (silence): encoded by the app's own filter.
  "${RUN[@]}" ffmpeg -v error -y -f lavfi -i "testsrc2=s=320x180:r=24000/1001:d=8" \
    -f lavfi -i "aevalsrc=exprs='if(between(t\,3\,6)\,0.5*sin(2*PI*1000*t)\,0)':s=48000:c=5.1:d=8" \
    -map 0:v -map 1:a -c:v mpeg4 -c:a flac -shortest /w/seek51.mkv
  "${RUN[@]}" /w/mpv/build/mpv --no-config --really-quiet --vo=null --ao=pcm --ao-pcm-file=/w/seek.spdif \
    --ao-pcm-waveheader=no --audio-spdif=ac3 --af=lavcac3enc=tospdif=yes:bitrate=640:minch=3 \
    --ab-loop-a=1 --ab-loop-b=5 --ab-loop-count=1 /w/seek51.mkv
  "${RUN[@]}" ffmpeg -v error -y -f spdif -i /w/seek.spdif -f f32le -c:a pcm_f32le /w/all.f32
  at=$("${RUN[@]}" python3 -I /h/first-frame.py find /w/all.f32 6)
  # Each burst of the S/PDIF stream is one AC-3 frame: 6144 bytes.
  dd if="$W/seek.spdif" of="$W/after.spdif" bs=6144 skip="$at" status=none
  "${RUN[@]}" ffmpeg -v error -y -f spdif -i /w/after.spdif -f f32le -c:a pcm_f32le /w/after.f32
  "${RUN[@]}" python3 -I /h/first-frame.py check /w/after.f32 6 "frame $at, Dolby Digital encoded by lavcac3enc" || failed=1
fi

if [ "$WHAT" = all ] || [ "$WHAT" = audiotrack ]; then
  echo "== mpv/0004-0006: ao_audiotrack against a stand-in AudioTrack"
  if "${RUN[@]}" gcc -D_GNU_SOURCE -std=gnu11 -O1 -g -fsanitize=address,undefined -fno-omit-frame-pointer \
      -Wall -Wno-unused-function -Wno-unused-variable -I/w/jni -I/w/mpv/build -I/w/mpv \
      -o /w/audiotrack-check /h/audiotrack-check.c /w/mpv/ta/ta.c /w/mpv/ta/ta_talloc.c /w/mpv/ta/ta_utils.c -lpthread -lm; then
    "${RUN[@]}" env ASAN_OPTIONS=detect_leaks=0 /w/audiotrack-check $GROUP || failed=1
  else
    failed=1
  fi
fi

if [ "$WHAT" = all ] || [ "$WHAT" = subtitles ]; then
  echo "== mpv/0007: subtitles too large for the GPU"
  "${RUN[@]}" env ROXY_CHECK_MAX_TEXTURE=4096 xvfb-run -a -s "-screen 0 1920x1080x24" \
    python3 -I /h/subs-check.py /w/mpv/build/mpv /w || failed=1
fi

exit $failed
