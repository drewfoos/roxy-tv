#!/usr/bin/env bash
# Roll back to an older release on this build's database, the way a real rollback happens.
#
#   scripts/rollback-to-release.sh <checkout of the older release> [work dir]
#
# A rollback after a bad deploy is the build from before, started on the database the
# newer build migrated, with no restore. Older builds run on a newer database by rule
# (TestMigrationsLeaveOlderBuildsWorking holds the migrations' text to it); this runs the
# older build's own code on it:
# 1. builds the older release's server from its checkout, and this checkout's;
# 2. makes a small library of real (tiny) videos with ffmpeg: episodes, a film, a
#    sidecar subtitle, a file with two audio tracks;
# 3. has THIS server scan it (the database at this build's migrations) and records watch
#    history and track choices in it;
# 4. has the OLDER server open that database and rescan, forced: every file read and
#    written again by the older build's statements, into this build's tables;
# 5. has the older build's doctor look at it, when it has one;
# 6. has THIS server open it again (its start, its scan) and runs TestUpgradedByNewerBuild
#    on the result: no broken invariants, and every piece of history still on an item
#    that has a file.
# Needs go, ffmpeg and python3. Run from the server folder of this checkout.
set -euo pipefail

OLD_SRC=$(cd "$1" && pwd)
WORK=${2:-$(mktemp -d)}
NEW_SRC=$(pwd)
mkdir -p "$WORK"
echo "work dir: $WORK"

echo "== building"
(cd "$OLD_SRC/server" && CGO_ENABLED=0 go build -buildvcs=false -o "$WORK/roxy-old" ./cmd/roxy)
(cd "$NEW_SRC" && CGO_ENABLED=0 go build -buildvcs=false -o "$WORK/roxy-new" ./cmd/roxy)

echo "== making the library"
M="$WORK/media"
rm -rf "$M" "$WORK/data"
n=0
video() {
	n=$((n + 1))
	mkdir -p "$(dirname "$1")"
	ffmpeg -v error -y -f lavfi -i "testsrc=duration=$((1 + n % 4)):size=320x240:rate=10" \
		-f lavfi -i "sine=frequency=$((200 + n * 13)):duration=$((1 + n % 4))" \
		-c:v libx264 -preset ultrafast -c:a aac -shortest -f matroska "$1"
}
A="$M/Anime/Show A (2020)/Season 01"
for e in 01 02 03; do video "$A/Show A - S01E$e.mkv"; done
printf '1\n00:00:00,500 --> 00:00:01,500\nhello\n' > "$A/Show A - S01E01.en.srt"
video "$M/Movies/Film One (2001)/Film One (2001).mkv"
# Two audio tracks, Japanese then English, for a saved track choice.
mkdir -p "$M/Anime/Show B (2019)/Season 01"
ffmpeg -v error -y -f lavfi -i "testsrc=duration=2:size=320x240:rate=10" \
	-f lavfi -i "sine=frequency=300:duration=2" -f lavfi -i "sine=frequency=500:duration=2" \
	-map 0 -map 1 -map 2 -c:v libx264 -preset ultrafast -c:a aac -shortest \
	-metadata:s:a:0 language=jpn -metadata:s:a:1 language=eng -f matroska \
	"$M/Anime/Show B (2019)/Season 01/Show B - S01E01.mkv"

export ROXY_MEDIA_ROOTS="$M/Anime,$M/Movies" ROXY_DATA_DIR="$WORK/data" ROXY_HWACCEL=none

echo "== this build scans"
"$WORK/roxy-new" scan

echo "== recording watch history and track choices in this build's database"
python3 - "$WORK/data/roxy.db" <<'PY'
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
db.execute("INSERT INTO users (id, name, created_at) VALUES ('u-up', 'tester', '2026-01-01T00:00:00.000Z')")
db.execute("INSERT INTO profiles (id, user_id, name, created_at) VALUES ('p-up', 'u-up', 'tester', '2026-01-01T00:00:00.000Z')")
def guid(like):
    r = db.execute("SELECT i.guid FROM media_parts mp JOIN media_sources ms ON ms.id = mp.source_id JOIN items i ON i.id = ms.item_id WHERE mp.path LIKE ?", (like,)).fetchone()
    if not r:
        sys.exit("not recorded by this build: " + like)
    return r[0]
rows = [
    (guid('%Show A - S01E02.mkv'), 1500, 0, 0, None),
    (guid('%Film One (2001).mkv'), 0, 1, 0, None),
    (guid('%Show A - S01E01.mkv'), 900, 0, 1, None),
    (guid('%Show B - S01E01.mkv'), 700, 0, 0, 1),
]
for g, pos, played, fav, audio in rows:
    db.execute("INSERT OR REPLACE INTO user_item_data (scope_id, item_guid, position_ms, played, is_favorite, last_played_at, audio_stream_index) VALUES ('p-up', ?, ?, ?, ?, '2026-01-02T00:00:00.000Z', ?)", (g, pos, played, fav, audio))
db.commit()
print(len(rows), "pieces of history recorded")
PY
cat > "$WORK/expect.tsv" <<'TSV'
item	%Show A - S01E02.mkv	1500	0	0
item	%Film One (2001).mkv	0	1	0
item	%Show A - S01E01.mkv	900	0	1
item	%Show B - S01E01.mkv	700	0	0
TSV

echo "== the older build opens it and rescans, forced"
"$WORK/roxy-old" scan --force

if "$WORK/roxy-old" doctor >"$WORK/doctor-old.txt" 2>&1; then
	echo "== the older build's doctor: nothing wrong"
elif grep -q 'unknown command' "$WORK/doctor-old.txt"; then
	echo "== the older build has no doctor"
else
	cat "$WORK/doctor-old.txt"
	echo "the older build's doctor found something wrong" >&2
	exit 1
fi

echo "== this build opens it again and scans"
"$WORK/roxy-new" scan

echo "== checking"
ROXY_UPGRADED_DB="$WORK/data/roxy.db" ROXY_UPGRADE_EXPECT="$WORK/expect.tsv" go test -count=1 -v -run TestUpgradedByNewerBuild ./internal/store
