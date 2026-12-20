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

# Lato, Cabin and Open Sans as the app bundles them (apps/android/FONTS.md): the web's
# subtitle renderer is handed them for a styled track that names them and does not carry
# them, as the app finds its own (GET /v1/subtitles/stand-ins). Debian's packages of all
# three are other versions, which libass draws 18% (Lato), 21% (Cabin) and 6% (Open Sans)
# wider, so the app's files are fetched from their makers' repositories, each at a commit
# and checked against its sha256 (the app's own), with each family's licence (SIL OFL 1.1)
# beside it. Nothing of it is kept in the repository.
# The folders are made first (WORKDIR, 755): ADD's --chmod applies to a folder it makes as
# well, and a folder of 644 cannot be opened by the server's user.
FROM scratch AS fonts
WORKDIR /roxy/lato
WORKDIR /roxy/cabin
WORKDIR /roxy/open-sans
ADD --chmod=644 --checksum=sha256:d636e4683231f931eda222d588e944d082bfd3bdba02f928bee461c0f185b251 https://raw.githubusercontent.com/google/fonts/15e8fc68b03a0214ace8b52ca0153e1b597345ec/ofl/lato/Lato-Regular.ttf /roxy/lato/
ADD --chmod=644 --checksum=sha256:8a0aace75d33794eece4b28187bfc1df0bbd2888b5d8a56e01788c8d65d16be1 https://raw.githubusercontent.com/google/fonts/15e8fc68b03a0214ace8b52ca0153e1b597345ec/ofl/lato/Lato-Bold.ttf /roxy/lato/
ADD --chmod=644 --checksum=sha256:e399c44efe1387100531d26c7e4800c5d12251b890d6654a3098c7c679cb1786 https://raw.githubusercontent.com/google/fonts/15e8fc68b03a0214ace8b52ca0153e1b597345ec/ofl/lato/Lato-Italic.ttf /roxy/lato/
ADD --chmod=644 --checksum=sha256:62c1b7f0d2e74b45960154c3520efc337b553db0961bfdc950d5618334596cc8 https://raw.githubusercontent.com/google/fonts/15e8fc68b03a0214ace8b52ca0153e1b597345ec/ofl/lato/Lato-BoldItalic.ttf /roxy/lato/
ADD --chmod=644 --checksum=sha256:74ba064d03f1f1c4a952da936c3eb71866c34404916734de3cae73b34357e59e https://raw.githubusercontent.com/google/fonts/15e8fc68b03a0214ace8b52ca0153e1b597345ec/ofl/lato/OFL.txt /roxy/lato/
ADD --chmod=644 --checksum=sha256:000cb4e6208ed687cc7f8a2ed6cdda5f9e2dcb84ac3eeba4818e1b985516fe6f https://raw.githubusercontent.com/impallari/Cabin/29e4fd717ea0e4ddfe9d66a8020136bf1542bc23/fonts/TTF/Cabin-Regular.ttf /roxy/cabin/
ADD --chmod=644 --checksum=sha256:6a88be627ca9fd44fa011aada32f5207c3149f026fcaef04bf3ebce2e9798fd9 https://raw.githubusercontent.com/impallari/Cabin/29e4fd717ea0e4ddfe9d66a8020136bf1542bc23/fonts/TTF/Cabin-Bold.ttf /roxy/cabin/
ADD --chmod=644 --checksum=sha256:965bf33673aec648a3b399185639e502b58e52693d004fc03f6bbdf21b1a0094 https://raw.githubusercontent.com/impallari/Cabin/29e4fd717ea0e4ddfe9d66a8020136bf1542bc23/OFL.txt /roxy/cabin/
ADD --chmod=644 --checksum=sha256:c53aceea2dcf5b4098099c0c4d0a061d17e178a049317b42a422b1a9f7f8eb59 https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/fonts/ttf/OpenSans-Regular.ttf /roxy/open-sans/
ADD --chmod=644 --checksum=sha256:27da758f4dcac9a65abe914c13b463b42982b9909bc65713424099f4810bd1e6 https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/fonts/ttf/OpenSans-Bold.ttf /roxy/open-sans/
ADD --chmod=644 --checksum=sha256:93bc1bb6abf4e6b7c75d7131714061d5b57cc478abcabe4cb3519bb38fb917aa https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/fonts/ttf/OpenSans-Italic.ttf /roxy/open-sans/
ADD --chmod=644 --checksum=sha256:d672a770037104b6af45e1336b3d3c1729c8aea940f81e010f5a8a7319c29a21 https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/fonts/ttf/OpenSans-BoldItalic.ttf /roxy/open-sans/
ADD --chmod=644 --checksum=sha256:4a413711684a9dd564ef0f1c10cb62b5d9f7eb6df2cff962f5341a6ecd5f64ae https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/fonts/ttf/OpenSans-SemiBold.ttf /roxy/open-sans/
ADD --chmod=644 --checksum=sha256:c646a9aefc0e964f66487260639e375685328a6280856faea3e012c43fe9c56d https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/fonts/ttf/OpenSans-SemiBoldItalic.ttf /roxy/open-sans/
ADD --chmod=644 --checksum=sha256:01cd5ffb3a528c219a86e49a814c6c53bd8a69b9a3c305dd237074ba1c811af7 https://raw.githubusercontent.com/googlefonts/opensans/bd7e37632246368c60fdcbd374dbf9bad11969b6/OFL.txt /roxy/open-sans/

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
# fonts-roboto-unhinted (Apache 2.0, 6 MB) is Roboto with the widths of the phone's and
# the TV's own, which the app draws a track that names Roboto in: the web is handed it too.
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
      fonts-liberation2 fonts-crosextra-carlito fonts-dejavu-core fonts-wine fonts-roboto-unhinted \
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

# The app's Lato, Cabin and Open Sans (the fonts stage above).
COPY --from=fonts /roxy/ /usr/share/fonts/truetype/roxy/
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
