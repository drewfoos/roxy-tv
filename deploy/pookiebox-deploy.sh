#!/usr/bin/env bash
# Deploy Roxy Server on pookiebox from the git checkout (~/roxy-src).
#
# The web app is built into server/internal/web/dist (git-ignored, embedded by go:embed),
# the tests run, then ~/roxy's docker compose builds the image from this checkout (the one
# the script is in, whichever the compose file names). Live
# data stays in ~/roxy/config; nothing here writes to it. On the way:
#   - Nobody may be watching or listening, before the build and again before the switch
#     (an ffmpeg at normal priority in the container, or a connection to the server):
#     --force goes on anyway.
#   - The tests that need the real ffmpeg (server/scripts/ffmpeg-test-packages.sh, whole
#     packages) run in ~/ops/roxy-itest/itest.sh's container, with the new image's own
#     jellyfin-ffmpeg where that script can take it (ROXY_ITEST_FFMPEG_IMAGE).
#   - The running image is kept as roxy-server:previous before the build.
#   - The new image runs its migrations on a copy of the live database (`roxy migrate`)
#     before anything is switched: a migration that fails on the real data stops here.
#   - After the switch the new server must answer GET /healthz?deep=1 healthy within
#     START_WAIT seconds and stay so for HOLD seconds (the music scan runs at start,
#     Discover's sweep two minutes in); if it does not, the previous image is put back by
#     itself and the script says so. An image that failed is kept as roxy-server:rejected.
#
#   deploy/pookiebox-deploy.sh             build, test, rehearse, switch
#   deploy/pookiebox-deploy.sh --pull      git pull first
#   deploy/pookiebox-deploy.sh --force     even while someone watches or listens
#   deploy/pookiebox-deploy.sh --rollback  run roxy-server:previous again (nothing built)
#
# Exit status: 0 done, 1 failed (anything switched was put back), 2 usage, 3 someone is
# watching or listening. Settings (environment): ROXY_LIVE_DIR (~/roxy), ROXY_ITEST
# (~/ops/roxy-itest/itest.sh), ROXY_DEPLOY_URL (http://127.0.0.1:8097),
# ROXY_DEPLOY_START_WAIT (180), ROXY_DEPLOY_HOLD (150), ROXY_BACKUP_DIR (~/backups/roxy).
# deploy/pookiebox-deploy-test.sh runs this script against stand-ins for docker and the rest.
set -euo pipefail

src="$(cd "$(dirname "$0")/.." && pwd)"
live="${ROXY_LIVE_DIR:-$HOME/roxy}"
itest="${ROXY_ITEST:-$HOME/ops/roxy-itest/itest.sh}"
url="${ROXY_DEPLOY_URL:-http://127.0.0.1:8097}"
start_wait="${ROXY_DEPLOY_START_WAIT:-180}"
hold="${ROXY_DEPLOY_HOLD:-150}"
backups="${ROXY_BACKUP_DIR:-$HOME/backups/roxy}"
proc="${ROXY_DEPLOY_PROC:-/proc}"
log="${TMPDIR:-/tmp}/roxy-deploy-tests.log"
container=roxy
image=roxy-server
host_port=8097      # published on the host (compose: 0.0.0.0:8097:8096)
server_port=8096    # the server's own port inside the container
why=""              # what went wrong, said by the step that failed

say() { echo "== $*"; }

# --- Who is there ---------------------------------------------------------------------

# addr_of <hex> prints the address /proc/net/tcp{,6} gives as hex: IPv4 (little-endian
# words), an IPv4 address mapped into IPv6, or "IPv6" for any other IPv6 address.
addr_of() {
  local h="$1"
  if [ "${#h}" -eq 32 ]; then
    [ "${h:0:24}" = "0000000000000000FFFF0000" ] || { echo IPv6; return; }
    h="${h:24:8}"
  fi
  printf '%d.%d.%d.%d\n' "0x${h:6:2}" "0x${h:4:2}" "0x${h:2:2}" "0x${h:0:2}"
}

# shown prints an address to show on screen: one of the home network, Tailscale or Docker
# as it is, any other as words (the house's public address must never be printed).
shown() {
  case "$1" in
    10.*|192.168.*|127.*) echo "$1" ;;
    172.1[6-9].*|172.2[0-9].*|172.3[01].*) echo "$1" ;;
    100.6[4-9].*|100.[7-9][0-9].*|100.1[01][0-9].*|100.12[0-7].*) echo "$1" ;;
    *) echo "an address outside the home network" ;;
  esac
}

# The box itself: loopback, Docker's own networks (the container's health check, monitors
# and dashboards on the box) and the box's own addresses (Uptime Kuma, Homepage).
the_box_itself() {
  case "$1" in
    127.*|::1|172.1[6-9].*|172.2[0-9].*|172.3[01].*) return 0 ;;
  esac
  local own
  for own in $(hostname -I 2>/dev/null); do
    [ "$own" = "$1" ] && return 0
  done
  return 1
}

# who_is_there prints a line for each sign of someone watching or listening, nothing when
# there is none.
who_is_there() {
  local pid peers p
  pid=$(docker inspect -f '{{.State.Pid}}' "$container" 2>/dev/null || true)
  case "$pid" in ''|0) return 0 ;; esac
  # An ffmpeg at normal priority: a conversion someone is watching, a song converted for
  # someone. Work nobody waits for runs at nice 10, and is started again after a restart.
  docker top "$container" -o pid,ni,comm 2>/dev/null |
    awk 'NR > 1 && $3 == "ffmpeg" && $2 <= 0 { n++ } END { if (n) print n " ffmpeg run(s) at normal priority: a conversion someone is watching or listening to" }'
  # Connections to the server, read in the container's own network namespace: Docker takes
  # the home network's connections straight to the container, so the host never holds a
  # socket for them. What came through docker-proxy is on the host's port as well.
  peers=$(
    {
      awk -v port="$(printf '%04X' "$server_port")" 'FNR > 1 && $4 == "01" {
        split($2, l, ":"); split($3, r, ":"); if (l[2] == port) print r[1] }' \
        "$proc/$pid/net/tcp" "$proc/$pid/net/tcp6" 2>/dev/null |
        while read -r h; do addr_of "$h"; done
      ss -Htn state established "( sport = :$host_port )" 2>/dev/null |
        awk '{ a = $4; sub(/:[0-9]+$/, "", a); gsub(/^\[|\]$/, "", a); sub(/^::ffff:/, "", a); print a }'
    } | while read -r p; do
      [ -n "$p" ] || continue
      if [ "$p" != IPv6 ] && the_box_itself "$p"; then continue; fi
      if [ "$p" = IPv6 ]; then echo "an IPv6 address"; else shown "$p"; fi
    done | sort | uniq -c
  )
  if [ -n "$peers" ]; then
    printf '%s\n' "$peers" | awk '{ n = $1; $1 = ""; sub(/^ /, ""); print n " connection(s) from " $0 }'
  fi
}

# Refuses (status 3) while someone is there, unless --force.
nobody_there() {
  local there
  [ "$force" = 1 ] && return 0
  there=$(who_is_there)
  [ -z "$there" ] && return 0
  {
    echo "Someone is watching or listening, so Roxy was not $1 (--force goes on anyway):"
    printf '%s\n' "$there" | sed 's/^/  /'
    echo "A connection can be an app left open (idle ones close after two minutes), or a song left"
    echo "paused part-way through its loading: its stream is held up to ten minutes."
  } >&2
  return 1
}

# --- Images ---------------------------------------------------------------------------

running_image() { docker inspect -f '{{.Image}}' "$container" 2>/dev/null || true; }
image_id() { docker image inspect -f '{{.Id}}' "$1" 2>/dev/null || true; }

# name <image id> says which build an image is: its id and the commit it was built from.
name() {
  local c
  c=$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$1" 2>/dev/null || true)
  case "$c" in ''|'<no value>') c=unknown ;; esac
  echo "$(echo "${1#sha256:}" | cut -c1-12) (commit $c)"
}

# drop <image id> removes an image nothing names any more (an earlier previous or rejected).
drop() {
  [ -n "$1" ] || return 0
  if [ "$(docker image inspect -f '{{len .RepoTags}}' "$1" 2>/dev/null || true)" = 0 ]; then
    docker image rm "$1" >/dev/null 2>&1 || true
  fi
}

# unbuild <old> <new> [keep]: the switch will not happen: latest names the running image
# again (so nothing starts the new one by accident); the new one is kept as rejected
# unless "keep" says it was refused for no fault of its own.
unbuild() {
  local old="$1" new="$2" earlier
  if [ -n "$new" ] && [ "$new" != "$old" ] && [ "${3:-}" != keep ]; then
    earlier=$(image_id "$image:rejected")
    docker tag "$new" "$image:rejected"
    [ "$earlier" = "$new" ] || drop "$earlier"
  fi
  if [ -n "$old" ]; then
    docker tag "$old" "$image:latest"
  fi
}

# --- Health ---------------------------------------------------------------------------

# health prints the server's answer to the deep check: ok, plain (a build without the deep
# check answered its plain /healthz), failing:<what>, or down.
health() {
  local out code body
  out=$(curl -s -m 5 -w '\n%{http_code}' "$url/healthz?deep=1" 2>/dev/null) || { echo down; return 0; }
  code=${out##*$'\n'}
  body=${out%$'\n'*}
  case "$code" in
    200) case "$body" in *'"uptime"'*) echo plain ;; *) echo ok ;; esac ;;
    503) echo "failing:$(printf '%s' "$body" | sed -n 's/.*"problems":\[\([^]]*\)\].*/\1/p' | tr -d '"')" ;;
    *) echo down ;;
  esac
}

# healthy_within <image id>: the container runs that image and answers healthy within
# START_WAIT seconds, then stays running, unrestarted and healthy for HOLD seconds.
healthy_within() {
  local want="$1" waited=0 state="" first bad=0 held=0 now
  while :; do
    if [ "$(running_image)" = "$want" ]; then
      state=$(health)
      case "$state" in ok|plain) break ;; esac
    fi
    if [ "$waited" -ge "$start_wait" ]; then
      why="it did not answer healthy within ${start_wait}s (last answer: ${state:-none from that image})"
      return 1
    fi
    sleep 3
    waited=$((waited + 3))
  done
  [ "$state" = plain ] && echo "   (this build has no deep health check: its plain /healthz answered)"
  echo "   healthy after ${waited}s; watching it for ${hold}s"
  first=$(docker inspect -f '{{.State.Running}} {{.RestartCount}}' "$container" 2>/dev/null || true)
  while [ "$held" -lt "$hold" ]; do
    sleep 10
    held=$((held + 10))
    now=$(docker inspect -f '{{.State.Running}} {{.RestartCount}} {{if .State.Health}}{{.State.Health.Status}}{{end}}' "$container" 2>/dev/null || true)
    if [ "${now% *}" != "$first" ] || [ "$(running_image)" != "$want" ]; then
      why="it stopped or restarted ${held}s after it first answered"
      return 1
    fi
    if [ "${now##* }" = unhealthy ]; then
      why="Docker's health check called it unhealthy ${held}s after it first answered"
      return 1
    fi
    state=$(health)
    case "$state" in
      ok|plain) bad=0 ;;
      *)
        bad=$((bad + 1))
        if [ "$bad" -ge 2 ]; then
          why="it answered healthy, then ${state} ${held}s later"
          return 1
        fi
        ;;
    esac
  done
}

# put_back <image id> <failed image id>: run the given image again, after a failed switch
# or by --rollback. The database keeps whatever the newer build migrated: older builds run
# on a newer database.
put_back() {
  local back="$1" failed="$2" earlier
  if [ -n "$failed" ] && [ "$failed" != "$back" ]; then
    earlier=$(image_id "$image:rejected")
    docker tag "$failed" "$image:rejected"
    [ "$earlier" = "$failed" ] || drop "$earlier"
  fi
  docker tag "$back" "$image:latest"
  if ! (cd "$live" && docker compose up -d --no-build); then
    why="docker compose up failed"
    return 1
  fi
  healthy_within "$back"
}

# --- Tests ----------------------------------------------------------------------------

# itest_takes_an_image: the itest script can run the tests with an image's ffmpeg.
itest_takes_an_image() { grep -q ROXY_ITEST_FFMPEG_IMAGE "$itest" 2>/dev/null; }

# ffmpeg_tests [image]: every package whose tests need the real ffmpeg, whole, in the
# itest container: with the image's own jellyfin-ffmpeg when one is given.
ffmpeg_tests() {
  local with="${1:-}" p failed=""
  if [ ! -f "$itest" ]; then
    why="there is no $itest to run the ffmpeg tests with"
    return 1
  fi
  for p in $(sh "$src/server/scripts/ffmpeg-test-packages.sh"); do
    if ! ROXY_SRC="$src/server" ROXY_ITEST_FFMPEG_IMAGE="$with" sh "$itest" "$p" >>"$log" 2>&1; then
      failed="$failed $p"
    fi
  done
  if [ -n "$failed" ]; then
    tail -40 "$log"
    why="ffmpeg tests failed in:$failed (all of it in $log)"
    return 1
  fi
}

# rehearse <image id>: the new build's migrations, run on a copy of the live database in
# a container of their own (no network, the copy only). A copy made online with SQLite's
# backup (as the nightly backup is), or the newest nightly backup if that fails.
rehearse() {
  local copy out rc=0 newest
  copy=$(mktemp -d "${TMPDIR:-/tmp}/roxy-rehearsal.XXXXXX")
  if ! python3 - "$live/config/roxy.db" "$copy/roxy.db" 2>/dev/null <<'EOF'
import sqlite3, sys
s = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True)
d = sqlite3.connect(sys.argv[2])
with d:
    s.backup(d)
s.close(); d.close()
EOF
  then
    newest=$(ls -1t "$backups"/roxy-*.tar.gz 2>/dev/null | head -1 || true)
    if [ -z "$newest" ] || ! tar -xzf "$newest" -C "$copy" ./roxy.db 2>/dev/null; then
      rm -rf -- "$copy"
      why="no copy of the live database could be made to rehearse the migrations on (online copy failed, no backup in $backups)"
      return 1
    fi
    echo "   (the online copy failed: the newest nightly backup, $(basename "$newest"), is used)"
  fi
  out=$(docker run --rm --network none --cap-drop ALL --security-opt no-new-privileges \
    -u "$(id -u):$(id -g)" -v "$copy":/config --entrypoint roxy "$1" migrate 2>&1) || rc=$?
  rm -rf -- "$copy"
  if [ "$rc" = 0 ]; then
    echo "   the migrations ran on a copy of the live database"
    return 0
  fi
  # (The log quotes the error, so its own quotes come with backslashes.)
  if printf '%s' "$out" | grep -qE 'unknown command \\?"migrate\\?"'; then
    echo "   skipped: this build has no \`roxy migrate\` (its image was built before the command was added)"
    return 0
  fi
  why="the new build's migrations failed on a copy of the live database (status $rc):
$(printf '%s\n' "$out" | tail -15)"
  return 1
}

# --- The two ways through ---------------------------------------------------------------

rollback() {
  local current previous
  previous=$(image_id "$image:previous")
  if [ -z "$previous" ]; then
    echo "There is no $image:previous to go back to." >&2
    exit 1
  fi
  current=$(running_image)
  if [ "$current" = "$previous" ]; then
    echo "$image:previous is what runs already: $(name "$previous")."
    exit 0
  fi
  nobody_there "rolled back" || exit 3
  say "rolling back from $(name "${current:-none}") to $(name "$previous")"
  if put_back "$previous" "$current"; then
    echo "Rolled back: $(name "$previous") runs."
    exit 0
  fi
  echo "The rollback to $(name "$previous") is not healthy either: $why" >&2
  echo "docker logs --tail 50 $container" >&2
  exit 1
}

deploy() {
  local week commit old new previous from built=0
  nobody_there "deployed" || exit 3

  if [ "$pull" = 1 ]; then
    git -C "$src" pull --ff-only
  fi
  commit=$(git -C "$src" rev-parse --short HEAD)
  git -C "$src" diff --quiet HEAD -- 2>/dev/null || commit="$commit+changes"

  say "web app"
  (cd "$src/apps/web" && { [ -d node_modules ] || npm ci --silent; } && npm run -s build)

  say "server tests"
  local ffpkgs others
  ffpkgs=$(sh "$src/server/scripts/ffmpeg-test-packages.sh" | sed 's|^\./||' | paste -sd '|' -)
  (
    cd "$src/server"
    go vet ./...
    # The packages that need ffmpeg run whole in the itest container below.
    others=$(go list ./... | grep -vE "/($ffpkgs)\$")
    # shellcheck disable=SC2086 # one package a word
    go test $others >"$log" 2>&1
  ) || { tail -40 "$log"; echo "tests failed; not deploying" >&2; exit 1; }
  if ! itest_takes_an_image; then
    say "ffmpeg tests (Debian's ffmpeg: $itest cannot take an image's)"
    ffmpeg_tests "" || { echo "$why; not deploying" >&2; exit 1; }
  fi

  old=$(running_image)
  if [ -n "$old" ]; then
    previous=$(image_id "$image:previous")
    docker tag "$old" "$image:previous"
    [ "$previous" = "$old" ] || drop "$previous"
    say "kept the running image as $image:previous: $(name "$old")"
  else
    say "no running $container container: nothing to keep or to go back to"
  fi

  say "build ($live, from $src @ $commit)"
  # The base images first (Go, Node, Debian): a build from a stale local copy ships their
  # old holes. Best effort: with the registry out of reach the copies at hand are used.
  # And Debian's security fixes with them, once a week (the Dockerfile's APT_REFRESH).
  week="$(date +%G-W%V)"
  # The compose file names a checkout too. Run from another one, this tested the one and
  # shipped the other, with whatever unfinished work lay in it.
  from=$(mktemp "${TMPDIR:-/tmp}/roxy-build-from.XXXXXX")
  printf 'services:\n  %s:\n    build:\n      context: "%s"\n' "$container" "$src" >"$from"
  (cd "$live" && export COMPOSE_FILE="docker-compose.yml:$from" &&
    { docker compose build --pull --build-arg "APT_REFRESH=$week" --build-arg "ROXY_COMMIT=$commit" ||
      docker compose build --build-arg "APT_REFRESH=$week" --build-arg "ROXY_COMMIT=$commit"; }) || built=$?
  rm -f -- "$from"
  [ "$built" = 0 ] || exit "$built"
  new=$(image_id "$image:latest")

  if itest_takes_an_image; then
    say "ffmpeg tests, with the new image's jellyfin-ffmpeg"
    if ! ffmpeg_tests "$new"; then
      unbuild "$old" "$new"
      echo "$why; not deploying (the new image is kept as $image:rejected)" >&2
      exit 1
    fi
  fi

  say "migrations, rehearsed on a copy of the live database"
  if ! rehearse "$new"; then
    unbuild "$old" "$new"
    printf '%s\n' "$why" >&2
    echo "Not deployed: $(name "$old") goes on running; the new image is kept as $image:rejected." >&2
    exit 1
  fi

  if [ -n "$old" ] && [ "$new" = "$old" ]; then
    echo "The image did not change: $(name "$new") runs already."
    exit 0
  fi
  if ! nobody_there "switched over"; then
    unbuild "$old" "$new" keep
    echo "(The build is in Docker's cache: the next run is quick.)" >&2
    exit 3
  fi

  say "switch to $(name "$new")"
  why="docker compose up failed"
  if (cd "$live" && docker compose up -d --no-build) && healthy_within "$new"; then
    echo "Roxy is up: $(name "$new")."
    [ -n "$old" ] && echo "To go back: $0 --rollback ($(name "$old"))."
    exit 0
  fi
  local failed="$why"
  if [ -z "$old" ]; then
    echo "The new build is not healthy: $failed. There is no earlier image to put back: docker logs --tail 50 $container" >&2
    exit 1
  fi
  echo "The new build is not healthy: $failed. Putting $(name "$old") back." >&2
  if put_back "$old" "$new"; then
    echo "Put back: $(name "$old") runs again. The new image is kept as $image:rejected; docker logs of it are gone with its container, journalctl CONTAINER_NAME=$container keeps them when the journald log driver is on." >&2
  else
    echo "The image put back is not healthy either: $why. docker logs --tail 50 $container" >&2
  fi
  exit 1
}

main() {
  pull=0 force=0 back=0
  local a
  for a in "$@"; do
    case "$a" in
      --pull) pull=1 ;;
      --force) force=1 ;;
      --rollback) back=1 ;;
      -h | --help)
        sed -n '2,/^set -euo/p' "$0" | sed '/^set -euo/d; s/^# \{0,1\}//'
        exit 0
        ;;
      *)
        echo "unknown option: $a (see --help)" >&2
        exit 2
        ;;
    esac
  done
  if [ ! -f "$live/docker-compose.yml" ]; then
    echo "no compose file in $live (ROXY_LIVE_DIR)" >&2
    exit 2
  fi
  if [ "$back" = 1 ]; then
    rollback
  fi
  deploy
}

main "$@"
