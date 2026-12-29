#!/usr/bin/env bash
# Tests of pookiebox-deploy.sh, run against stand-ins: docker, curl, ss, git, npm, go,
# python3, hostname and sleep are small scripts that answer from a state folder and write
# down every call, and the container's TCP table is a made-up /proc. Nothing real is
# built, started or asked. CI runs it (the server job); no Docker needed.
#
#   bash deploy/pookiebox-deploy-test.sh
#   DEPLOY_SCRIPT=<another copy> bash deploy/pookiebox-deploy-test.sh   # try an older script
set -u
here="$(cd "$(dirname "$0")" && pwd)"
deploy="${DEPLOY_SCRIPT:-$here/pookiebox-deploy.sh}"
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
fails=0 cases=0

# --- Stand-ins --------------------------------------------------------------------------

cat >"$T/bin/docker" <<'EOF'
#!/usr/bin/env bash
st="$DEPLOY_TEST_STATE"
echo "docker $*" >>"$st/calls"
tagfile() { echo "$st/tags/$(echo "$1" | tr ':/' '__')"; }
resolve() {
  case "$1" in
    sha256:*) echo "$1" ;;
    *) [ -f "$(tagfile "$1")" ] && cat "$(tagfile "$1")" ;;
  esac
}
count() { n=$(( $(cat "$st/$1" 2>/dev/null || echo 0) + 1 )); echo "$n" >"$st/$1"; echo "$n"; }
case "$1" in
  inspect)
    [ -s "$st/running" ] || { echo "Error: No such object: $4" >&2; exit 1; }
    case "$3" in
      '{{.Image}}') cat "$st/running" ;;
      '{{.State.Pid}}') echo 4242 ;;
      '{{.State.Running}} {{.RestartCount}}') echo "true $(cat "$st/restarts")" ;;
      *'.State.Health.Status'*)
        n=$(count inspects)
        if [ -f "$st/restart_at" ] && [ "$(cat "$st/running")" = "$(cat "$st/restart_image")" ] && [ "$n" -ge "$(cat "$st/restart_at")" ]; then
          echo 1 >"$st/restarts"
        fi
        echo "true $(cat "$st/restarts") healthy"
        ;;
      *) echo "stand-in docker: unknown format $3" >&2; exit 1 ;;
    esac
    ;;
  image)
    case "$2" in
      inspect)
        id=$(resolve "$5")
        [ -n "$id" ] || exit 1
        case "$4" in
          '{{.Id}}') echo "$id" ;;
          *revision*) cat "$st/labels/${id#sha256:}" 2>/dev/null || echo '<no value>' ;;
          '{{len .RepoTags}}') grep -lx -- "$id" "$st"/tags/* 2>/dev/null | wc -l ;;
        esac
        ;;
      rm) echo "$3" >>"$st/removed" ;;
    esac
    ;;
  tag)
    id=$(resolve "$2")
    [ -n "$id" ] || exit 1
    echo "$id" >"$(tagfile "$3")"
    ;;
  top)
    [ -s "$st/running" ] || exit 1
    echo "PID NI COMMAND"
    echo "100 0 roxy"
    cat "$st/top" 2>/dev/null
    ;;
  compose)
    case "$2" in
      build)
        [ -n "${COMPOSE_FILE:-}" ] && sed 's/^/build file: /' "${COMPOSE_FILE##*:}" >>"$st/calls"
        id=$(cat "$st/new_id")
        echo "$id" >"$(tagfile roxy-server:latest)"
        for a in "$@"; do
          case "$a" in ROXY_COMMIT=*) echo "${a#ROXY_COMMIT=}" >"$st/labels/${id#sha256:}" ;; esac
        done
        # Someone who starts watching while the image is built.
        [ -f "$st/top_later" ] && cp "$st/top_later" "$st/top"
        ;;
      up)
        cat "$(tagfile roxy-server:latest)" >"$st/running"
        echo 0 >"$st/restarts"
        echo 0 >"$st/inspects"
        echo 0 >"$st/curls"
        ;;
    esac
    ;;
  run)
    case "$(cat "$st/migrate")" in
      ok) echo "migrations: 2 applied" ;;
      unknown) echo 'level=ERROR msg=fatal err="unknown command \"migrate\""'; exit 1 ;;
      fail) echo 'level=ERROR msg=fatal err="migration 0099_made_up.sql: no such column: y; the database was put back as it was before this start"'; exit 1 ;;
    esac
    ;;
esac
exit 0
EOF

cat >"$T/bin/curl" <<'EOF'
#!/usr/bin/env bash
st="$DEPLOY_TEST_STATE"
echo "curl $*" >>"$st/calls"
id=$(cat "$st/running" 2>/dev/null)
mode=$(cat "$st/health/${id#sha256:}" 2>/dev/null || echo down)
n=$(( $(cat "$st/curls" 2>/dev/null || echo 0) + 1 )); echo "$n" >"$st/curls"
case "$mode" in
  ok) printf '{"status":"ok"}\n200' ;;
  plain) printf '{"status":"ok","uptime":"3.2s"}\n200' ;;
  failing) printf '{"status":"failing","problems":["database","disk"]}\n503' ;;
  late-fail) if [ "$n" -le 3 ]; then printf '{"status":"ok"}\n200'; else printf '{"status":"failing","problems":["library"]}\n503'; fi ;;
  *) printf '\n000'; exit 7 ;;
esac
EOF

cat >"$T/bin/ss" <<'EOF'
#!/bin/sh
cat "$DEPLOY_TEST_STATE/ss" 2>/dev/null
EOF
cat >"$T/bin/hostname" <<'EOF'
#!/bin/sh
echo "192.168.1.10 172.30.0.1 100.100.1.1 fd7a:115c:a1e0::1"
EOF
cat >"$T/bin/sleep" <<'EOF'
#!/bin/sh
exit 0
EOF
cat >"$T/bin/git" <<'EOF'
#!/bin/sh
echo "git $*" >>"$DEPLOY_TEST_STATE/calls"
case "$*" in
  *rev-parse*) echo abc1234 ;;
esac
exit 0
EOF
cat >"$T/bin/npm" <<'EOF'
#!/bin/sh
echo "npm $*" >>"$DEPLOY_TEST_STATE/calls"
EOF
cat >"$T/bin/go" <<'EOF'
#!/bin/sh
echo "go $*" >>"$DEPLOY_TEST_STATE/calls"
case "$1" in
  list) printf '%s\n' example.org/server/internal/api example.org/server/internal/store example.org/server/internal/ffmpeg example.org/server/cmd/roxy ;;
  test) exit "$(cat "$DEPLOY_TEST_STATE/go_test_rc" 2>/dev/null || echo 0)" ;;
esac
exit 0
EOF
cat >"$T/bin/python3" <<'EOF'
#!/bin/sh
# python3 - <live db> <copy>: the online copy, here a plain one.
cat >/dev/null
echo "python3 $*" >>"$DEPLOY_TEST_STATE/calls"
[ -f "$DEPLOY_TEST_STATE/copyfail" ] && exit 1
cp "$2" "$3"
EOF
cat >"$T/itest.sh" <<'EOF'
#!/bin/sh
# A stand-in for ~/ops/roxy-itest/itest.sh that takes ROXY_ITEST_FFMPEG_IMAGE.
echo "itest $1 image=${ROXY_ITEST_FFMPEG_IMAGE:-} src=$ROXY_SRC" >>"$DEPLOY_TEST_STATE/calls"
exit "$(cat "$DEPLOY_TEST_STATE/itest_rc" 2>/dev/null || echo 0)"
EOF
chmod +x "$T"/bin/* "$T/itest.sh"

# --- Cases --------------------------------------------------------------------------------

old=sha256:aaaa1111aaaa1111
new=sha256:bbbb2222bbbb2222
st="$T/st"

# fresh: Roxy runs the old image (healthy), the build will make the new one (healthy),
# nobody is there, the migrations rehearse fine.
fresh() {
  rm -rf "$st" "$T/live" "$T/tmp" "$T/backups" "$T/out" "$T/rc"
  mkdir -p "$st/tags" "$st/labels" "$st/health" "$st/proc/4242/net" "$T/live/config" "$T/tmp" "$T/backups"
  : >"$st/calls"
  echo "$old" >"$st/running"
  echo "$old" >"$st/tags/roxy-server_latest"
  echo "0f0f0f0" >"$st/labels/${old#sha256:}"
  echo "$new" >"$st/new_id"
  echo ok >"$st/health/${old#sha256:}"
  echo ok >"$st/health/${new#sha256:}"
  echo ok >"$st/migrate"
  echo 0 >"$st/restarts"
  echo "a database" >"$T/live/config/roxy.db"
  echo "services: {}" >"$T/live/docker-compose.yml"
  header='  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode'
  echo "$header" >"$st/proc/4242/net/tcp"
  echo "$header" >"$st/proc/4242/net/tcp6"
}

# connection <hex local> <hex remote> <file>: an established socket in the made-up table.
connection() { echo "   0: $1 $2 01 00000000:00000000 00:00000000 00000000  1000        0 1 1" >>"$st/proc/4242/net/$3"; }

run() {
  (
    cd "$T" &&
      PATH="$T/bin:$PATH" DEPLOY_TEST_STATE="$st" ROXY_LIVE_DIR="$T/live" ROXY_ITEST="${ITEST:-$T/itest.sh}" \
        ROXY_DEPLOY_PROC="$st/proc" ROXY_BACKUP_DIR="$T/backups" TMPDIR="$T/tmp" \
        ROXY_DEPLOY_START_WAIT=30 ROXY_DEPLOY_HOLD=60 bash "$deploy" "$@" >"$T/out" 2>&1
  )
  echo $? >"$T/rc"
}

current="" failed_case=""
case_() { current="$1"; cases=$((cases + 1)); fresh; }
fail() {
  echo "FAIL: $current: $1"
  if [ "$failed_case" != "$current" ]; then
    sed 's/^/    | /' "$T/out" | tail -15
    failed_case="$current"
    fails=$((fails + 1))
  fi
}
expect_rc() { [ "$(cat "$T/rc")" = "$1" ] || fail "exit status $(cat "$T/rc"), want $1"; }
says() { grep -qF -- "$1" "$T/out" || fail "does not say: $1"; }
never_says() { ! grep -qF -- "$1" "$T/out" || fail "says what it must not: $1"; }
called() { grep -qF -- "$1" "$st/calls" || fail "never called: $1"; }
not_called() { ! grep -qF -- "$1" "$st/calls" || fail "called: $1"; }
tag_is() { [ "$(cat "$st/tags/$(echo "$1" | tr ':/' '__')" 2>/dev/null)" = "$2" ] || fail "$1 is $(cat "$st/tags/$(echo "$1" | tr ':/' '__')" 2>/dev/null || echo nothing), want $2"; }
runs() { [ "$(cat "$st/running")" = "$1" ] || fail "runs $(cat "$st/running"), want $1"; }
before() {
  local a b
  a=$(grep -nF -- "$1" "$st/calls" | head -1 | cut -d: -f1)
  b=$(grep -nF -- "$2" "$st/calls" | head -1 | cut -d: -f1)
  [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] || fail "\"$1\" (call ${a:-never}) is not before \"$2\" (call ${b:-never})"
}

case_ "a deploy that goes well"
echo sha256:9999 >"$st/tags/roxy-server_previous"
run
expect_rc 0
before "docker tag $old roxy-server:previous" "docker compose build"
called "ROXY_COMMIT=abc1234"
called "context: \"$(cd "$(dirname "$deploy")/.." && pwd)\"" # what was tested is what is built, whatever the compose file names
called "itest ./internal/api image=$new"
called "itest ./internal/probe image=$new"
called "--network none"
called "--entrypoint roxy $new migrate"
before "--entrypoint roxy $new migrate" "docker compose up -d --no-build"
called "curl -s -m 5 -w"
called "healthz?deep=1"
tag_is roxy-server:previous "$old"
tag_is roxy-server:latest "$new"
runs "$new"
grep -qx sha256:9999 "$st/removed" 2>/dev/null || fail "the earlier previous image was not removed"
says "Roxy is up"
says "commit abc1234"
says "--rollback"

case_ "an ffmpeg at normal priority stops it before anything is built"
echo "200 0 ffmpeg" >"$st/top"
run
expect_rc 3
says "1 ffmpeg run(s) at normal priority"
not_called "docker compose build"
not_called "go vet"
runs "$old"

case_ "an ffmpeg at nice 10 (previews) is nobody"
echo "201 10 ffmpeg" >"$st/top"
run
expect_rc 0
runs "$new"

case_ "a connection from the home network stops it"
connection 020011AC:1FA0 3201A8C0:C350 tcp
connection 020011AC:1FA0 3201A8C0:C351 tcp
run
expect_rc 3
says "2 connection(s) from 192.168.1.50"
# A paused song's stream is held by the server for up to ten minutes (its send stall), not two.
says "held up to ten minutes"
not_called "docker compose build"

case_ "the box itself, Docker's networks and outgoing calls are nobody"
connection 020011AC:1FA0 0100007F:C350 tcp
connection 020011AC:1FA0 01001EAC:C351 tcp
connection 020011AC:1FA0 0A01A8C0:C352 tcp
connection 020011AC:A2A6 7D01A8C0:1EC6 tcp
echo "0 0 127.0.0.1:8097 127.0.0.1:40000" >"$st/ss"
run
expect_rc 0
runs "$new"

case_ "an address outside the home network is not printed"
connection 020011AC:1FA0 04040808:C350 tcp
connection 0000000000000000FFFF0000020011AC:1FA0 20010DB8000000000000000000000001:C351 tcp6
connection 0000000000000000FFFF0000020011AC:1FA0 0000000000000000FFFF00003201A8C0:C352 tcp6
echo "0 0 192.168.1.10:8097 [::ffff:100.101.102.103]:40000" >"$st/ss"
run
expect_rc 3
says "1 connection(s) from an address outside the home network"
says "1 connection(s) from an IPv6 address"
says "1 connection(s) from 192.168.1.50"
says "1 connection(s) from 100.101.102.103"
never_says "8.8.4.4"
never_says "2001"

case_ "--force goes on while someone watches"
echo "200 0 ffmpeg" >"$st/top"
run --force
expect_rc 0
runs "$new"

case_ "someone who starts watching during the build stops the switch"
echo "200 0 ffmpeg" >"$st/top_later"
run
expect_rc 3
not_called "docker compose up"
tag_is roxy-server:latest "$old"
[ ! -f "$st/tags/roxy-server_rejected" ] || fail "an image refused for nobody's fault was called rejected"
says "Docker's cache"

case_ "a migration that fails on the copy stops it, and the new image is not left as latest"
echo fail >"$st/migrate"
run
expect_rc 1
not_called "docker compose up"
tag_is roxy-server:latest "$old"
tag_is roxy-server:rejected "$new"
says "migrations failed on a copy of the live database"
says "0099_made_up.sql"
runs "$old"

case_ "an image without roxy migrate is said, and goes on"
echo unknown >"$st/migrate"
run
expect_rc 0
says "this build has no \`roxy migrate\`"
runs "$new"

case_ "the online copy failing, the newest nightly backup is rehearsed on"
touch "$st/copyfail"
mkdir -p "$T/tmp/b" && echo "backed up" >"$T/tmp/b/roxy.db" && tar -czf "$T/backups/roxy-20261218-031501.tar.gz" -C "$T/tmp/b" ./roxy.db
run
expect_rc 0
says "roxy-20261218-031501.tar.gz"
called "--entrypoint roxy $new migrate"

case_ "no copy at all stops it"
touch "$st/copyfail"
run
expect_rc 1
says "no copy of the live database"
not_called "docker compose up"
tag_is roxy-server:latest "$old"

case_ "ffmpeg tests failing stop it before the switch"
echo 1 >"$st/itest_rc"
run
expect_rc 1
says "ffmpeg tests failed in: ./internal/api"
not_called "docker compose up"
tag_is roxy-server:latest "$old"
tag_is roxy-server:rejected "$new"

case_ "the host's tests failing stop it before anything is built"
echo 1 >"$st/go_test_rc"
run
expect_rc 1
not_called "docker compose build"
not_called "docker tag"

case_ "an itest script that cannot take an image runs the ffmpeg tests before the build"
printf '#!/bin/sh\necho "itest $1 old-script" >>"$DEPLOY_TEST_STATE/calls"\n' >"$T/old-itest.sh"
ITEST="$T/old-itest.sh" run
expect_rc 0
before "itest ./internal/api old-script" "docker compose build"
says "cannot take an image"

case_ "the packages that need ffmpeg are not run on the host as well"
run
grep -E '^go test' "$st/calls" | grep -q 'internal/store' || fail "the host's go test did not run the other packages"
! grep -E '^go test' "$st/calls" | grep -qE 'internal/(api|ffmpeg)( |$)' || fail "the host's go test ran an ffmpeg package (it runs in itest)"

case_ "a new build that answers failing is put back by itself"
echo failing >"$st/health/${new#sha256:}"
run
expect_rc 1
runs "$old"
tag_is roxy-server:latest "$old"
tag_is roxy-server:rejected "$new"
says "failing:database,disk"
says "Putting"
says "Put back"

case_ "a new build that never answers is put back by itself"
echo down >"$st/health/${new#sha256:}"
run
expect_rc 1
runs "$old"
says "did not answer healthy within 30s"

case_ "a new build that answers, then fails, is put back"
echo late-fail >"$st/health/${new#sha256:}"
run
expect_rc 1
runs "$old"
says "then failing:library"

case_ "a new build that restarts after it answered is put back"
echo 3 >"$st/restart_at"
echo "$new" >"$st/restart_image"
run
expect_rc 1
runs "$old"
says "stopped or restarted"

case_ "a build without the deep check is taken on its plain /healthz"
echo plain >"$st/health/${new#sha256:}"
run
expect_rc 0
runs "$new"
says "no deep health check"

case_ "the first deploy, with nothing running, keeps nothing"
: >"$st/running"
run
expect_rc 0
not_called "roxy-server:previous"
runs "$new"

case_ "--rollback runs the previous image again"
echo "$new" >"$st/running"
echo "$new" >"$st/tags/roxy-server_latest"
echo "$old" >"$st/tags/roxy-server_previous"
run --rollback
expect_rc 0
runs "$old"
tag_is roxy-server:latest "$old"
tag_is roxy-server:rejected "$new"
not_called "docker compose build"
says "Rolled back"

case_ "--rollback waits for nobody to be watching"
echo "$new" >"$st/running"
echo "$old" >"$st/tags/roxy-server_previous"
echo "200 0 ffmpeg" >"$st/top"
run --rollback
expect_rc 3
runs "$new"

echo "$((cases - fails)) of $cases cases passed"
[ "$fails" = 0 ]
