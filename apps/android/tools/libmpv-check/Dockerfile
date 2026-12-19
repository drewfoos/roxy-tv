# Checks of Roxy's mpv patches on a desktop (run.sh beside it): a desktop build of the mpv the
# AAR is made from, and a compiler for the stand-in AudioTrack. Debian's FFmpeg (7.1) is used
# for the desktop build; the encoder and S/PDIF parts the checks use are the same in 8.1.
# The build draws with OpenGL ES as the app does (vo=gpu): on Mesa's software GL, in a
# virtual X server, with a font for the subtitles the checks make up.
FROM debian:trixie
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
      build-essential meson ninja-build pkg-config python3 ca-certificates \
      libavcodec-dev libavformat-dev libavfilter-dev libavutil-dev libswresample-dev libswscale-dev \
      libass-dev zlib1g-dev ffmpeg \
      libx11-dev libxext-dev libxpresent-dev libxrandr-dev libxss-dev libegl-dev libgl-dev libgles-dev \
      xvfb xauth libgl1-mesa-dri libegl-mesa0 fontconfig fonts-dejavu-core \
    && rm -rf /var/lib/apt/lists/*
