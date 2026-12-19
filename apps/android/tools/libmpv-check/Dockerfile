# Checks of Roxy's mpv patches on a desktop (run.sh beside it): a desktop build of the mpv the
# AAR is made from, and a compiler for the stand-in AudioTrack. Debian's FFmpeg (7.1) is used
# for the desktop build; the encoder and S/PDIF parts the checks use are the same in 8.1.
FROM debian:trixie
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
      build-essential meson ninja-build pkg-config python3 ca-certificates \
      libavcodec-dev libavformat-dev libavfilter-dev libavutil-dev libswresample-dev libswscale-dev \
      libass-dev zlib1g-dev ffmpeg \
    && rm -rf /var/lib/apt/lists/*
