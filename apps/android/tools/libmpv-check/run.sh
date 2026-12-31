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
#   tools/libmpv-check/run.sh audiotrack   mpv/0004-0006, 0012, 0014: the Android sound output
#                                          against a stand-in AudioTrack (audiotrack-check.c):
#                                          pauses, seeks, timestamps, the latency below the
#                                          track, a track that died, the timestamps on their own
#                                          clock, the delay until a track gives one, the sound's
#                                          start after a seek (... audiotrack dead: that group
#                                          only)
#   tools/libmpv-check/run.sh subtitles    mpv/0007: subtitles too large for the GPU, drawn
#                                          with vo=gpu (GLES, Mesa's software GL in a virtual
#                                          X server, its texture limit held to 4096 by a
#                                          check-only line) and vo=image (subs-check.py)
#   tools/libmpv-check/run.sh subtime      libass/0003, mpv/0008, 0009, 0013, 0015, 0017-0021: subtitles that
#                                          take long to render (a check-only line makes every
#                                          frame libass renders take as long as the check says):
#                                          a sign that stands is rendered once, a line that moves
#                                          and a sign that takes long to appear do not hold the
#                                          picture, a paused picture waits for them, a change of
#                                          lines after a moving frame takes no line off that goes
#                                          on, nor does a sign written as new lines for every
#                                          picture, a large sign after a large one that moved is
#                                          there when it is due, a player started in the middle shows
#                                          every line on screen there however many, the first
#                                          picture after a skip has its lines, lines on screen
#                                          stay when a file's fonts come later, every picture
#                                          is the same as the old way and on libass's threads as
#                                          on one (subs-time-check.py)
#   tools/libmpv-check/run.sh ahead        mpv/0022: a stream opened beside the one that plays is
#                                          gone on with at once and asked for once, also from the
#                                          middle of a file; the playing one leaves it the line
#                                          meanwhile; refused, let go of, another file loaded
#                                          instead (open-ahead-check.py)
#   tools/libmpv-check/run.sh tracks       mpv/0023-0025: a change of the subtitle or sound track
#                                          reads nothing again and the picture goes on: the track's
#                                          lines and its sound are there at once, and right, also
#                                          after skips, while paused, in a conversion, for Blu-ray
#                                          subtitles and with little memory (tracks-check.py)
#   tools/libmpv-check/run.sh subflat      mpv/0010, 0011: a frame of subtitles many times the
#                                          picture's size is drawn into one picture before the
#                                          GPU gets it and looks the same (against the GPU
#                                          blending libass's images itself, and against the
#                                          exact sum for a stack of faint layers), also after
#                                          what its colours go by changed; a sign over the
#                                          GPU's texture limit is drawn so; the GPU's texture
#                                          for a large frame is let go at a new file
#                                          (subs-flat-check.py)
#   tools/libmpv-check/run.sh subhash      libass/0001-0012 against the 0.17.5 release: on 32-bit
#                                          ARM (the NDK's compiler) the cache asks for no 64-bit
#                                          division and the tag reader for no strtoll(); numbers
#                                          are read and a script is rendered as 0.17.5 does, on
#                                          one thread and on four; the frame's static range
#                                          holds on four; libass's own checks of its filters run
#                                          as built for 32-bit ARM (qemu-arm): the filters with
#                                          NEON are there and give what the C ones give; no lock is
#                                          destroyed twice where no font can be had; a page of
#                                          text that scrolls is drawn once for each place it can
#                                          stand at, not for every frame; made-up scripts, with
#                                          all a player may do to them between the pictures, are
#                                          rendered as without 0008-0011 (libass-random.c); lines
#                                          that stand are laid out once, and what nobody sees is
#                                          not made, but what begins to appear is; an underline
#                                          under letters of two fonts is one piece, a drawing
#                                          needs no font, and the compiler's checks of memory
#                                          and sums find nothing (libass-check.py, libass-check.c,
#                                          libass-blur-check.c)
#   tools/libmpv-check/run.sh wrapper      wrapper.patch: the JNI wrapper's event thread against a
#                                          stand-in JNIEnv that keeps JNI's rule for exceptions
#                                          (wrapper-check.cpp): a callback of the app that throws
#                                          takes no later event with it and leaves nothing
#                                          pending (WRAPPER_UNPATCHED=1: the wrapper as libmpv-
#                                          android has it, to see it fail)
#   tools/libmpv-check/run.sh tls          ffmpeg/0003: a desktop build of the AAR's FFmpeg with
#                                          mbedtls (its list of the system's certificate folders
#                                          set to the check's by a check-only line) opens HTTPS
#                                          servers of this machine: one a trusted authority signed
#                                          is read; an untrusted, a self-signed, another host's
#                                          are refused (tls-check.py, tls-check.c; FFMPEG_UPTO=2:
#                                          without the patch)
#   UPTO=2 tools/libmpv-check/run.sh ...   with the mpv patches up to 0002 only: the checks of
#                                          a later patch then fail (see a check fail without
#                                          its fix)
#   LIBASS_UPTO=0 tools/libmpv-check/run.sh subhash
#                                          the same for libass's patches (0: the release)
#
# Exit status 0 = everything passed. About a quarter of an hour, a quarter of it the desktop build.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
PATCHES=$HERE/../libmpv-patches/mpv
B=${LIBMPV_WORK:-$HOME/build/libmpv}/libmpv-android/buildscripts
WHAT=${1:-all}
GROUP=${2:-}
UPTO=${UPTO:-9999}
LIBASS_UPTO=${LIBASS_UPTO:-9999}
if [ ! -d "$B/deps/mpv/.git" ] || [ ! -d "$B/deps/libplacebo/src" ] || [ ! -d "$B/deps/libass/.git" ]; then
  echo "no mpv sources in $B/deps: run ../libmpv-build/build.sh once" >&2
  exit 2
fi
JNI=$(ls "$B"/sdk/android-sdk-linux/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/jni.h | head -n 1)

W=$(mktemp -d "${TMPDIR:-/tmp}/libmpv-check.XXXXXX")
trap 'rm -r -- "$W"' EXIT
mkdir -p "$W/mpv/subprojects/libplacebo" "$W/jni" "$W/libass"
cp "$JNI" "$W/jni/"

# libass as its tag has it, then Roxy's patches: the AAR's mpv is built against that one (mpv/0008
# asks it how long a frame holds, mpv/0015 for its threads), not Debian's.
git -C "$B/deps/libass" archive HEAD | tar -x -C "$W/libass"
for p in "$PATCHES"/../libass/*.patch; do
  [ -f "$p" ] || continue
  n=$(basename "$p" | cut -c1-4)
  # (the release as it is, for the checks of what the patches may not change)
  if [ "$((10#$n))" -eq 1 ]; then cp -r "$W/libass" "$W/libass-before"; fi
  # (and as it was before what may not change a picture either: libass/0008-0011)
  if [ "$((10#$n))" -eq 8 ]; then cp -r "$W/libass" "$W/libass-0007"; fi
  [ "$((10#$n))" -le "$LIBASS_UPTO" ] || continue
  (cd "$W/libass" && git apply "$p")
  echo "with libass/$(basename "$p")"
done
[ -d "$W/libass-before" ] || cp -r "$W/libass" "$W/libass-before"
[ -d "$W/libass-0007" ] || cp -r "$W/libass" "$W/libass-0007"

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
# Another check-only line: every frame libass renders takes ROXY_CHECK_SUB_RENDER_MS longer (when
# set), as on a processor that needs that long for it; ROXY_CHECK_SUB_INK_MS: every one with
# something on it (an empty frame costs nothing).
sed -i -e '1i #include <stdlib.h>\n#include "osdep/timer.h"' \
  -e 's|^\(.*\)imgs = ass_render_frame(renderer, track, ts, &changed);$|&\n    if (getenv("ROXY_CHECK_SUB_RENDER_MS")) mp_sleep_ns(atoi(getenv("ROXY_CHECK_SUB_RENDER_MS")) * INT64_C(1000000));\n    if (imgs \&\& getenv("ROXY_CHECK_SUB_INK_MS")) mp_sleep_ns(atoi(getenv("ROXY_CHECK_SUB_INK_MS")) * INT64_C(1000000));|' \
  "$W/mpv/sub/sd_ass.c"
grep -q ROXY_CHECK_SUB_RENDER_MS "$W/mpv/sub/sd_ass.c" || { echo "the render time line did not apply" >&2; exit 2; }
# The libplacebo the AAR's mpv needs (7.387; Debian has an older one), built with it.
(cd "$B/deps/libplacebo" && tar -c --exclude=./.git --exclude='./_build*' .) | tar -x -C "$W/mpv/subprojects/libplacebo"

docker build -q -t roxy-libmpv-check "$HERE" >/dev/null
# The NDK's compiler, and the headers and static libraries of the AAR's 32-bit ARM build, where the
# libmpv build left them: libass-check.py compiles libass for the TV's processor with them.
ARM=()
NDK=$(ls -d "$B"/sdk/android-sdk-linux/ndk/*/toolchains/llvm/prebuilt/linux-x86_64 2>/dev/null | head -n 1 || true)
if [ -n "$NDK" ] && [ -d "$B/prefix/armeabi-v7a/include/freetype2" ]; then
  ARM=(-v "$NDK:/ndk:ro" -v "$B/prefix/armeabi-v7a/include:/armhdr:ro" -v "$B/prefix/armeabi-v7a/lib:/armlib:ro")
fi
RUN=(docker run --rm --init --network none --cpus 4 --memory 4g -u "$(id -u):$(id -g)" -e HOME=/tmp
     -e LD_LIBRARY_PATH=/w/prefix/lib/x86_64-linux-gnu -e PKG_CONFIG_PATH=/w/prefix/lib/x86_64-linux-gnu/pkgconfig
     -v "$W:/w" -v "$HERE:/h:ro" "${ARM[@]}" roxy-libmpv-check)

# The JNI wrapper's sources as libmpv-android's tag has them, then wrapper.patch's part of them.
mkdir -p "$W/wrapper"
git -C "$B/.." archive HEAD libmpv/src/main/cpp | tar -x -C "$W/wrapper"
if [ -z "${WRAPPER_UNPATCHED:-}" ]; then
  (cd "$W/wrapper" && git apply --include='libmpv/src/main/cpp/*' "$PATCHES/../wrapper.patch")
fi

if [ "$WHAT" = all ] || [ "$WHAT" = tls ]; then
  # FFmpeg and mbedtls as the AAR has them, FFmpeg's patches up to FFMPEG_UPTO, built for this
  # machine with no more than TLS over TCP and HTTP. A check-only line: the system's
  # certificate folders are the check's own (on Android: Conscrypt's, then /system's).
  mkdir -p "$W/ffmpeg" "$W/mbedtls"
  git -C "$B/deps/ffmpeg" archive HEAD | tar -x -C "$W/ffmpeg"
  for p in "$PATCHES"/../ffmpeg/*.patch; do
    n=$(basename "$p" | cut -c1-4)
    [ "$((10#$n))" -le "${FFMPEG_UPTO:-9999}" ] || continue
    (cd "$W/ffmpeg" && git apply "$p")
    echo "with ffmpeg/$(basename "$p")"
  done
  sed -i '1i #define TLS_SYSTEM_CA_DIRS "/w/tls/apex", "/w/tls/system"' "$W/ffmpeg/libavformat/tls_mbedtls.c"
  (cd "$B/deps/mbedtls" && tar -c --exclude=.git --exclude='*.o' --exclude='*.a' .) | tar -x -C "$W/mbedtls"
fi

if [ "$WHAT" != wrapper ] && [ "$WHAT" != tls ]; then
echo "== HarfBuzz, libass and a desktop mpv from those sources"
# The HarfBuzz the AAR has (Debian's is older, and makes its fonts otherwise: libass/0004).
mkdir -p "$W/harfbuzz"
git -C "$B/deps/harfbuzz" archive HEAD | tar -x -C "$W/harfbuzz"
if ! "${RUN[@]}" sh -c 'cd /w/harfbuzz && meson setup build --buildtype=release --prefix=/w/prefix -Dtests=disabled -Ddocs=disabled \
      -Dutilities=disabled -Dintrospection=disabled -Dglib=disabled -Dgobject=disabled -Dcairo=disabled -Dchafa=disabled \
      -Dicu=disabled -Dpng=disabled -Dzlib=disabled -Dfreetype=enabled -Draster=disabled -Dvector=disabled -Dgpu=disabled \
      -Dsubset=disabled >/w/meson-harfbuzz.log 2>&1 && ninja -j4 -C build install >/w/ninja-harfbuzz.log 2>&1'; then
  tail -n 30 "$W/meson-harfbuzz.log" "$W/ninja-harfbuzz.log" 2>/dev/null
  exit 2
fi
if ! "${RUN[@]}" sh -c 'cd /w/libass && meson setup build --buildtype=release --prefix=/w/prefix -Dasm=disabled \
      -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled -Dcheckasm=disabled >/w/meson-libass.log 2>&1 \
      && ninja -C build install >/w/ninja-libass.log 2>&1'; then
  tail -n 30 "$W/meson-libass.log" "$W/ninja-libass.log" 2>/dev/null
  exit 2
fi
if [ "$WHAT" != subhash ] && ! "${RUN[@]}" sh -c 'cd /w/mpv && meson setup build --buildtype=release -Dauto_features=disabled -Dlua=disabled \
      -Dlibmpv=false -Dcplayer=true -Dgpl=true -Dgl=enabled -Degl=enabled -Dx11=enabled -Degl-x11=enabled -Dvulkan=disabled \
      --force-fallback-for=libplacebo -Dlibplacebo:demos=false -Dlibplacebo:vulkan=disabled -Dlibplacebo:opengl=enabled \
      >/w/meson.log 2>&1 && ninja -C build >/w/ninja.log 2>&1'; then
  tail -n 30 "$W/meson.log" "$W/ninja.log" 2>/dev/null
  exit 2
fi
fi

failed=0

if [ "$WHAT" = all ] || [ "$WHAT" = tls ]; then
  echo "== ffmpeg/0003: HTTPS verified against the system's certificates"
  if "${RUN[@]}" sh -c 'cd /w/mbedtls && make -j4 -C library CC=gcc >/w/mbedtls.log 2>&1 && cd /w/ffmpeg && \
        ./configure --cc=gcc --disable-everything --disable-programs --disable-doc --disable-avdevice --disable-swscale \
          --disable-avfilter --disable-swresample --disable-x86asm --enable-version3 --enable-mbedtls --enable-protocol=https \
          --enable-protocol=http --enable-protocol=tcp --enable-protocol=udp --enable-protocol=tls \
          --extra-cflags=-I/w/mbedtls/include --extra-ldflags=-L/w/mbedtls/library >/w/ffmpeg-configure.log 2>&1 && \
        make -j4 >/w/ffmpeg-make.log 2>&1 && \
        gcc -O1 -I/w/ffmpeg -o /w/tls-check /h/tls-check.c /w/ffmpeg/libavformat/libavformat.a /w/ffmpeg/libavcodec/libavcodec.a \
          /w/ffmpeg/libavutil/libavutil.a -L/w/mbedtls/library -lmbedtls -lmbedx509 -lmbedcrypto -lz -lpthread -lm'; then
    "${RUN[@]}" python3 -I /h/tls-check.py /w/tls-check /w || failed=1
  else
    tail -n 30 "$W/mbedtls.log" "$W/ffmpeg-configure.log" "$W/ffmpeg-make.log" 2>/dev/null
    failed=1
  fi
fi

if [ "$WHAT" = all ] || [ "$WHAT" = wrapper ]; then
  echo "== wrapper.patch: the JNI wrapper's event thread after a callback that threw"
  if "${RUN[@]}" g++ -std=c++17 -O1 -g -fsanitize=address,undefined -fno-omit-frame-pointer -Wall -Wno-unused-function \
      -I/h/android-stub -I/w/jni -I/w/mpv/include -I/w/wrapper/libmpv/src/main/cpp \
      -o /w/wrapper-check /h/wrapper-check.cpp -lpthread; then
    "${RUN[@]}" env ASAN_OPTIONS=detect_leaks=0 /w/wrapper-check || failed=1
  else
    failed=1
  fi
fi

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
  echo "== mpv/0004-0006, 0012, 0014: ao_audiotrack against a stand-in AudioTrack"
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

if [ "$WHAT" = all ] || [ "$WHAT" = subtime ]; then
  echo "== libass/0003, mpv/0008, 0009, 0013, 0015, 0017-0021: subtitles that take long to render"
  "${RUN[@]}" xvfb-run -a -s "-screen 0 1920x1080x24" python3 -I /h/subs-time-check.py /w/mpv/build/mpv /w || failed=1
fi

if [ "$WHAT" = all ] || [ "$WHAT" = ahead ]; then
  echo "== mpv/0022: a stream opened beside the one that plays"
  "${RUN[@]}" python3 -I /h/open-ahead-check.py /w/mpv/build/mpv /w || failed=1
fi

if [ "$WHAT" = all ] || [ "$WHAT" = tracks ]; then
  echo "== mpv/0023-0025: a change of the subtitle or sound track"
  "${RUN[@]}" python3 -I /h/tracks-check.py /w/mpv/build/mpv /w || failed=1
fi

if [ "$WHAT" = all ] || [ "$WHAT" = subflat ]; then
  echo "== mpv/0010, 0011: frames of subtitles many times the picture's size"
  "${RUN[@]}" xvfb-run -a -s "-screen 0 1920x1080x24" python3 -I /h/subs-flat-check.py /w/mpv/build/mpv /w || failed=1
fi

if [ "$WHAT" = all ] || [ "$WHAT" = subhash ]; then
  echo "== libass/0001-0012: upstream since 0.17.5, the threads, the static range per event, the font lock, 32-bit ARM, what is kept, what is not made"
  # (Docker's filter of system calls refuses the question Android's C library asks the kernel at a
  # program's start, "personality", as qemu-arm hands it on: off for this container, which has no
  # network and no privileges.)
  "${RUN[@]:0:3}" --security-opt seccomp=unconfined --security-opt no-new-privileges "${RUN[@]:3}" \
    python3 -I /h/libass-check.py /w || failed=1
fi

exit $failed
