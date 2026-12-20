# Roxy Server image. Multi-stage: build the Go binary, then a slim runtime with
# jellyfin-ffmpeg, which bundles its own libva, AMD (radeonsi) and Intel (iHD, i965)
# VAAPI drivers and Quick Sync runtime, and loads NVIDIA's NVENC/CUDA libraries that the
# NVIDIA Container Toolkit mounts in at run time. So one image covers every GPU.
#
# Build (from the repo root):  docker build -f deploy/Dockerfile -t roxy-server:dev .
# Run:                         see deploy/docker-compose.yml

ARG GO_VERSION=1.27
ARG JELLYFIN_FFMPEG_VERSION=8.1.3-2
# The sha256 of that release's .deb for each architecture: the program that reads every
# media file is not taken on trust from a download (apt checks no signature on a .deb it
# is handed). Taken from the release's own listing and checked against a download
# (2026-12-18); a new version needs both anew. CI installs the same file, checked the same.
ARG JELLYFIN_FFMPEG_SHA256_amd64=75558a2282c6f6f3ce88dd10e87c4b4d3af4736a1a1c812a57c1c57f849b58f6
ARG JELLYFIN_FFMPEG_SHA256_arm64=de728a7e4cb2a6458b043afbb1c6d59f2df35ab894070c010ba8d51db6349e12

# Roxy Web: the browser app, embedded in the server binary (server/internal/web/dist).
FROM node:24-bookworm-slim AS web
WORKDIR /src/apps/web
COPY apps/web/package.json apps/web/package-lock.json ./
RUN npm ci
COPY apps/web ./
RUN npm run build

FROM golang:${GO_VERSION}-bookworm AS build
WORKDIR /src/server
COPY server/go.mod server/go.sum ./
RUN go mod download
COPY server ./
COPY --from=web /src/server/internal/web/dist ./internal/web/dist
# Pure Go (modernc.org/sqlite), so a static binary runs on any base image.
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/roxy ./cmd/roxy

FROM debian:bookworm-slim AS runtime
ARG JELLYFIN_FFMPEG_VERSION
ARG JELLYFIN_FFMPEG_SHA256_amd64
ARG JELLYFIN_FFMPEG_SHA256_arm64
ARG TARGETARCH
ENV DEBIAN_FRONTEND=noninteractive

# fonts-droid-fallback (Apache 2.0) draws Chinese, Japanese and Korean: the server hands
# its 3.4 MB DroidSansFallback.ttf to the web's subtitle renderer for plain subtitles in
# those scripts (GET /v1/subtitles/fallback-font). fonts-noto-ui-core (OFL 1.1, 5 MB)
# does the same for Arabic and Thai (Noto Sans Arabic UI, Noto Sans Thai UI: ?script=arab,
# ?script=thai). No font is kept in the repository.
#
# fonts-liberation2 (OFL 1.1), fonts-crosextra-carlito (OFL 1.1), fonts-dejavu-core (free)
# and fonts-wine (LGPL 2.1; its Tahoma) are the fonts made with the widths of Arial, Times
# New Roman, Courier New, Calibri, Verdana and Tahoma: the web's subtitle renderer stands
# them in for those when a file does not carry them, as the app does (GET
# /v1/subtitles/stand-ins, server/internal/api/standinfont.go; about 12 MB).
#
# Debian's security fixes come out between two builds of the base image, so the packages
# are brought up to date here (upgrade): the weekly scan found six fixed holes (PAM, zlib,
# zstd) in an image built that day from the newest base. A build from Docker's cache
# would keep this layer, and its packages, for as long as nothing above it changes:
# APT_REFRESH, when it is given a value that changes (the deploy script gives the week),
# has the layer made again.
ARG APT_REFRESH=unset
# Asset naming verified against the v8.1.3-2 release: jellyfin-ffmpeg8_8.1.3-2-bookworm_{amd64,arm64}.deb
RUN echo "system packages as of: ${APT_REFRESH}" \
  && apt-get update && apt-get upgrade -y && apt-get install -y --no-install-recommends \
      ca-certificates curl wget gosu tzdata fonts-droid-fallback fonts-noto-ui-core \
      fonts-liberation2 fonts-crosextra-carlito fonts-dejavu-core fonts-wine \
  && case "${TARGETARCH:-amd64}" in \
       amd64) sum="${JELLYFIN_FFMPEG_SHA256_amd64}" ;; \
       arm64) sum="${JELLYFIN_FFMPEG_SHA256_arm64}" ;; \
       *) echo "no sha256 for jellyfin-ffmpeg on ${TARGETARCH}" >&2; exit 1 ;; \
     esac \
  && curl -fsSL -o /tmp/jellyfin-ffmpeg.deb \
      "https://github.com/jellyfin/jellyfin-ffmpeg/releases/download/v${JELLYFIN_FFMPEG_VERSION}/jellyfin-ffmpeg8_${JELLYFIN_FFMPEG_VERSION}-bookworm_${TARGETARCH:-amd64}.deb" \
  && echo "${sum}  /tmp/jellyfin-ffmpeg.deb" | sha256sum -c - \
  && apt-get install -y --no-install-recommends /tmp/jellyfin-ffmpeg.deb \
  && apt-get purge -y curl && apt-get autoremove -y \
  && rm -rf /tmp/*.deb /var/lib/apt/lists/*

COPY --from=build /out/roxy /usr/local/bin/roxy
COPY deploy/entrypoint.sh /entrypoint.sh
RUN sed -i 's/\r$//' /entrypoint.sh && chmod +x /entrypoint.sh && mkdir -p /config

# /config holds roxy.db and the caches (ROXY_DATA_DIR). Media is mounted wherever you
# like (TRaSH: /data) and listed in ROXY_MEDIA_ROOTS.
ENV ROXY_DATA_DIR=/config \
    ROXY_FFMPEG_PATH=/usr/lib/jellyfin-ffmpeg/ffmpeg \
    ROXY_FFPROBE_PATH=/usr/lib/jellyfin-ffmpeg/ffprobe \
    ROXY_LISTEN=:8096 \
    ROXY_HWACCEL=auto \
    NVIDIA_DRIVER_CAPABILITIES=compute,video,utility \
    PUID=1000 PGID=1000

WORKDIR /config
VOLUME ["/config"]
EXPOSE 8096 8096/udp
# --no-proxy: an http_proxy set for the server's own calls out (TMDB, say) must not carry
# the container's question to itself away to the proxy, which would call it unhealthy.
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
  CMD wget --no-proxy -qO- http://127.0.0.1:8096/healthz || exit 1

ENTRYPOINT ["/entrypoint.sh"]
CMD ["roxy", "serve"]

# The commit the image was built from (the deploy script passes it), so an image kept to go
# back to can be named. Last, where a new value changes no layer above it.
ARG ROXY_COMMIT=unknown
LABEL org.opencontainers.image.revision=${ROXY_COMMIT}
