package store

import (
	"context"
	"errors"
	"fmt"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// discoverProfile is a database with a user and its profile, and the profile's id.
func discoverProfile(t *testing.T) (*Store, context.Context, string) {
	t.Helper()
	st, _, ctx := openTest(t)
	if err := st.CreateUser(ctx, &model.User{ID: "u1", Name: "u1", Role: model.RoleAdmin, IsAdmin: true}); err != nil {
		t.Fatal(err)
	}
	scope, err := st.DefaultProfileID(ctx, "u1")
	if err != nil || scope == "" {
		t.Fatalf("the profile: %q, %v", scope, err)
	}
	return st, ctx, scope
}

func askFor(t *testing.T, st *Store, ctx context.Context, scope, n string, atOnce, perDay int, now time.Time) (*MusicGet, bool, error) {
	t.Helper()
	return st.CreateMusicGet(ctx, &MusicGet{ID: "g" + n, Scope: scope, Ref: "ref" + n, SongKey: "song " + n + "\x1fartist", Title: "Song " + n, Artist: "Artist"}, atOnce, perDay, now)
}

// A profile has so many gets under way at once, and asks for so many in a day; both are
// counted where the get is written, and a get taken off the list still counts for the day.
func TestMusicGetsAreHeldToTheirLimits(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	for i := 1; i <= 3; i++ {
		if g, made, err := askFor(t, st, ctx, scope, fmt.Sprint(i), 3, 50, now); err != nil || !made || g.State != GetQueued {
			t.Fatalf("get %d: %+v, %v, %v", i, g, made, err)
		}
	}
	var many *TooManyGets
	if _, _, err := askFor(t, st, ctx, scope, "4", 3, 50, now); !errors.As(err, &many) || many.Day || many.Limit != 3 {
		t.Fatalf("a fourth get at once: %v, want TooManyGets{Limit: 3}", err)
	}
	// One arrives: there is room for another.
	g1, _ := st.GetMusicGet(ctx, scope, "g1")
	g1.State = GetDone
	if moved, err := st.MoveMusicGet(ctx, g1, GetQueued, now); err != nil || !moved {
		t.Fatalf("moving a get on: %v, %v", moved, err)
	}
	if _, made, err := askFor(t, st, ctx, scope, "4", 3, 50, now); err != nil || !made {
		t.Fatalf("a get once one arrived: %v, %v", made, err)
	}
	// The day: five asked for within it, whatever became of them.
	for _, id := range []string{"g2", "g3", "g4"} {
		if was, err := st.TakeMusicGetOff(ctx, scope, id, now); err != nil || was == nil {
			t.Fatalf("taking %s off: %+v, %v", id, was, err)
		}
	}
	if _, made, err := askFor(t, st, ctx, scope, "5", 3, 5, now); err != nil || !made {
		t.Fatalf("the day's fifth: %v, %v", made, err)
	}
	if _, _, err := askFor(t, st, ctx, scope, "6", 3, 5, now); !errors.As(err, &many) || !many.Day || many.Limit != 5 {
		t.Fatalf("the day's sixth: %v, want TooManyGets{Day, 5}", err)
	}
	// A day later the first ones no longer count.
	if _, made, err := askFor(t, st, ctx, scope, "6", 3, 5, now.Add(25*time.Hour)); err != nil || !made {
		t.Fatalf("a get a day later: %v, %v", made, err)
	}
	gets, today, err := st.MusicGetsOf(ctx, scope, now.Add(-time.Hour), now)
	if err != nil || today != 6 {
		t.Fatalf("asked for today: %d, %v; want 6 (the ones taken off the list too)", today, err)
	}
	var ids string
	for _, g := range gets {
		ids += g.ID + ":" + g.State + " "
	}
	if ids != "g6:queued g1:done g5:queued " { // (the newest first; those of one moment by id)
		t.Errorf("the profile's list = %q", ids)
	}
	// Another profile's limits are its own.
	if err := st.CreateUser(ctx, &model.User{ID: "u2", Name: "u2"}); err != nil {
		t.Fatal(err)
	}
	other, _ := st.DefaultProfileID(ctx, "u2")
	if _, made, err := st.CreateMusicGet(ctx, &MusicGet{ID: "o1", Scope: other, Ref: "ref1", SongKey: "k", Title: "T"}, 1, 1, now); err != nil || !made {
		t.Fatalf("another profile's get: %v, %v", made, err)
	}
}

// The same song asked for twice is one get, by its ref or by which song it is.
func TestTheSameSongIsOneGet(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	now := time.Now()
	first, made, err := st.CreateMusicGet(ctx, &MusicGet{ID: "a", Scope: scope, Ref: "ref-a", SongKey: "europapa\x1fjoost", Title: "Europapa"}, 3, 50, now)
	if err != nil || !made {
		t.Fatal(made, err)
	}
	for _, again := range []*MusicGet{
		{ID: "b", Scope: scope, Ref: "ref-a", SongKey: "something else", Title: "Europapa"},
		{ID: "c", Scope: scope, Ref: "another-ref", SongKey: "europapa\x1fjoost", Title: "Europapa (Official Video)"},
	} {
		got, made, err := st.CreateMusicGet(ctx, again, 3, 50, now)
		if err != nil || made || got.ID != first.ID {
			t.Errorf("asked again as %s: %+v, made %v, %v; want the first get", again.ID, got, made, err)
		}
	}
	// One that failed gives way to the one asked for again.
	first.State, first.Reason = GetFailed, "not_found"
	if moved, err := st.MoveMusicGet(ctx, first, GetQueued, now); err != nil || !moved {
		t.Fatal(moved, err)
	}
	again, made, err := st.CreateMusicGet(ctx, &MusicGet{ID: "d", Scope: scope, Ref: "ref-a", SongKey: "europapa\x1fjoost", Title: "Europapa"}, 3, 50, now)
	if err != nil || !made || again.ID != "d" {
		t.Fatalf("asked again after a failure: %+v, %v, %v", again, made, err)
	}
	gets, _, _ := st.MusicGetsOf(ctx, scope, now.Add(-time.Hour), now)
	if len(gets) != 1 || gets[0].ID != "d" {
		t.Errorf("the list after asking again = %+v; want the new get alone", gets)
	}
}

// A get is written only if it still stands as it was read: one taken off the list is
// not brought back by a tracker that read it a moment before.
func TestAGetTakenOffIsNotBroughtBack(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	now := time.Now()
	g, _, err := askFor(t, st, ctx, scope, "1", 3, 50, now)
	if err != nil {
		t.Fatal(err)
	}
	read := *g // the tracker's copy
	was, err := st.TakeMusicGetOff(ctx, scope, g.ID, now)
	if err != nil || was == nil || was.State != GetQueued {
		t.Fatalf("taken off: %+v, %v", was, err)
	}
	read.State, read.FetchID = GetFetching, "f1"
	moved, err := st.MoveMusicGet(ctx, &read, GetQueued, now)
	if err != nil || moved {
		t.Fatalf("a get taken off was moved on: %v, %v", moved, err)
	}
	if under, _ := st.MusicGetsUnderWay(ctx); len(under) != 0 {
		t.Errorf("under way after it was taken off: %+v", under)
	}
	// Taken off twice, or another profile's: nothing.
	if was, err := st.TakeMusicGetOff(ctx, scope, g.ID, now); err != nil || was != nil {
		t.Errorf("taken off twice: %+v, %v", was, err)
	}
	if was, err := st.TakeMusicGetOff(ctx, "someone-else", g.ID, now); err != nil || was != nil {
		t.Errorf("taken off by another profile: %+v, %v", was, err)
	}
}

// What a get carries is what is read back; old ones that ended are trimmed, one under way never.
func TestAGetIsKeptWhole(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	now := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.DB().ExecContext(ctx, q, args...); err != nil {
			t.Fatal(err)
		}
	}
	musicRows(t, st, ctx, 1, 1)
	in := &MusicGet{ID: "g", Scope: scope, Ref: "r", SongKey: "k", Title: "T", Artist: "A & B", Album: "Al", Seconds: 215, Art: "pic"}
	if _, _, err := st.CreateMusicGet(ctx, in, 3, 50, now); err != nil {
		t.Fatal(err)
	}
	retry := now.Add(2 * time.Hour)
	in.State, in.FetchID, in.Reason, in.Message, in.RetryAt = GetLater, "f9", "refused", "Later", &retry
	if moved, err := st.MoveMusicGet(ctx, in, GetQueued, now.Add(time.Minute)); err != nil || !moved {
		t.Fatal(moved, err)
	}
	got, err := st.GetMusicGet(ctx, scope, "g")
	if err != nil || got == nil || got.Artist != "A & B" || got.Album != "Al" || got.Seconds != 215 || got.Art != "pic" || got.FetchID != "f9" ||
		got.State != GetLater || got.Reason != "refused" || got.RetryAt == nil || !got.RetryAt.Equal(retry) || !got.CreatedAt.Equal(now) || !got.UpdatedAt.Equal(now.Add(time.Minute)) {
		t.Fatalf("read back: %+v, %v", got, err)
	}
	got.State, got.TrackID, got.RetryAt = GetDone, "t00001", nil
	if moved, err := st.MoveMusicGet(ctx, got, GetLater, now.Add(2*time.Minute)); err != nil || !moved {
		t.Fatal(moved, err)
	}
	if done, _ := st.GetMusicGet(ctx, scope, "g"); done.TrackID != "t00001" || done.RetryAt != nil {
		t.Fatalf("done: %+v", done)
	}
	// Its song leaves the library: the get stays, without it.
	exec(`DELETE FROM music_tracks WHERE id = 't00001'`)
	if done, _ := st.GetMusicGet(ctx, scope, "g"); done == nil || done.TrackID != "" {
		t.Fatalf("after its song went: %+v", done)
	}
	// Trimmed once old; one under way is kept however old.
	if _, _, err := askFor(t, st, ctx, scope, "2", 3, 50, now.Add(-90*24*time.Hour)); err != nil {
		t.Fatal(err)
	}
	if n, err := st.TrimMusicGets(ctx, now.Add(-time.Hour)); err != nil || n != 0 {
		t.Fatalf("trimmed too soon: %d, %v", n, err)
	}
	if n, err := st.TrimMusicGets(ctx, now.Add(time.Hour)); err != nil || n != 1 {
		t.Fatalf("trimmed: %d, %v; want the one that ended", n, err)
	}
	if under, _ := st.MusicGetsUnderWay(ctx); len(under) != 1 || under[0].ID != "g2" {
		t.Errorf("under way after the trim: %+v", under)
	}
	// A profile that goes takes its gets with it.
	exec(`DELETE FROM profiles WHERE id = ?`, scope)
	if under, _ := st.MusicGetsUnderWay(ctx); len(under) != 0 {
		t.Errorf("gets of a profile that is gone: %+v", under)
	}
}

func TestMusicHidden(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	song := MusicHidden{Kind: "song", Key: "europapa\x1fjoost", Title: "Europapa", Artist: "Joost"}
	for i := 0; i < 2; i++ { // (hidden twice is hidden once)
		if err := st.SetMusicHidden(ctx, scope, song, true); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.SetMusicHidden(ctx, scope, MusicHidden{Kind: "artist", Key: "joost", Title: "Joost"}, true); err != nil {
		t.Fatal(err)
	}
	hidden, err := st.MusicHiddenOf(ctx, scope)
	if err != nil || len(hidden) != 2 {
		t.Fatalf("hidden = %+v, %v", hidden, err)
	}
	if err := st.SetMusicHidden(ctx, scope, song, false); err != nil {
		t.Fatal(err)
	}
	if hidden, _ := st.MusicHiddenOf(ctx, scope); len(hidden) != 1 || hidden[0].Kind != "artist" {
		t.Fatalf("after showing the song again: %+v", hidden)
	}
	// A profile hides so many and no more.
	if _, err := st.DB().ExecContext(ctx, `WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ?)
		INSERT INTO music_discover_hidden (scope_id, kind, key, hidden_at) SELECT ?, 'song', 'k' || i, 'now' FROM n`, MaxMusicHidden-1, scope); err != nil {
		t.Fatal(err)
	}
	if err := st.SetMusicHidden(ctx, scope, MusicHidden{Kind: "song", Key: "one too many"}, true); !errors.Is(err, ErrTooManyHidden) {
		t.Fatalf("past the most a profile hides: %v", err)
	}
	var n int
	if err := st.DB().QueryRowContext(ctx, `SELECT COUNT(*) FROM music_discover_hidden WHERE scope_id = ?`, scope).Scan(&n); err != nil || n != MaxMusicHidden {
		t.Errorf("kept %d, %v; want %d", n, err, MaxMusicHidden)
	}
}

func TestMusicSourceSongs(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	at := time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)
	a, b := MusicKnown{"music", "aaaaaaaaaaa"}, MusicKnown{"music", "bbbbbbbbbbb"}
	if err := st.SaveMusicSourceSongs(ctx, []MusicSourceSong{
		{Known: a, Ref: "ref-a", Title: "A", Artists: []MusicSourceArtist{{Name: "X", Ref: "ax"}, {Name: "Y"}}, Album: "Al", AlbumRef: "b1", Seconds: 200, Year: 2024, Art: "p", ResolvedAt: at},
		{Known: b, ResolvedAt: at}, // not known to the source
	}); err != nil {
		t.Fatal(err)
	}
	got, err := st.MusicSourceSongs(ctx, []MusicKnown{a, b, {"music", "ccccccccccc"}})
	if err != nil || len(got) != 2 {
		t.Fatalf("kept = %+v, %v", got, err)
	}
	if s := got[a]; s.Ref != "ref-a" || len(s.Artists) != 2 || s.Artists[0].Ref != "ax" || s.Album != "Al" || s.AlbumRef != "b1" || s.Seconds != 200 || s.Year != 2024 || s.Art != "p" || !s.ResolvedAt.Equal(at) {
		t.Errorf("a = %+v", s)
	}
	if s := got[b]; s.Ref != "" || len(s.Artists) != 0 {
		t.Errorf("b = %+v", s)
	}
	// The newer word replaces the older.
	if err := st.SaveMusicSourceSongs(ctx, []MusicSourceSong{{Known: b, Ref: "ref-b", Title: "B", ResolvedAt: at.Add(time.Hour)}}); err != nil {
		t.Fatal(err)
	}
	if got, _ := st.MusicSourceSongs(ctx, []MusicKnown{b}); got[b].Ref != "ref-b" {
		t.Errorf("b after it was asked again = %+v", got[b])
	}
	// Another source: what the old one said goes, and what it was fetching ends.
	g, _, err := askFor(t, st, ctx, scope, "1", 3, 50, at)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.ForgetMusicSource(ctx, "source_changed", at); err != nil {
		t.Fatal(err)
	}
	if got, _ := st.MusicSourceSongs(ctx, []MusicKnown{a, b}); len(got) != 0 {
		t.Errorf("kept after the source changed: %+v", got)
	}
	if after, _ := st.GetMusicGet(ctx, scope, g.ID); after.State != GetFailed || after.Reason != "source_changed" {
		t.Errorf("a get under way after the source changed: %+v", after)
	}
}

// What the rows are made from: the history's songs the library lacks, the songs played
// most of late, and the names a history has for the library's songs.
func TestWhatMusicDiscoverReads(t *testing.T) {
	st, ctx, scope := discoverProfile(t)
	musicRows(t, st, ctx, 3, 2)
	exec := func(q string, args ...any) {
		t.Helper()
		if _, err := st.DB().ExecContext(ctx, q, args...); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	entry := func(service, video, title, artist, at, track, outcome string) {
		var tr any
		if track != "" {
			tr = track
		}
		exec(`INSERT INTO music_imported (scope_id, service, video, title, artist, played_at, track_id, outcome) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
			scope, service, video, title, artist, at, tr, outcome)
	}
	// Europapa: four plays under two spellings and two ids, the newest "EUROPAPA" / new.
	entry("music", "old", "Europapa", "Joost", "2026-01-01T00:00:00.000Z", "", "")
	entry("music", "old", "Europapa", "Joost", "2026-02-01T00:00:00.000Z", "", "")
	entry("music", "old", "europapa", "joost", "2026-03-01T00:00:00.000Z", "", "")
	entry("music", "new", "EUROPAPA", "Joost", "2026-12-01T00:00:00.000Z", "", "")
	// Played twice: under the least asked for. On the main site: not the music service's.
	entry("music", "twi", "Twice", "Someone", "2026-05-01T00:00:00.000Z", "", "")
	entry("music", "twi", "Twice", "Someone", "2026-05-02T00:00:00.000Z", "", "")
	for i := 0; i < 5; i++ {
		entry("video", "vid", "A Video", "Channel", fmt.Sprintf("2026-06-0%dT00:00:00.000Z", i+1), "", "")
		// A song of the library, counted: not a miss.
		entry("music", "lib", "Song 1", "Artist 1", fmt.Sprintf("2026-07-0%dT00:00:00.000Z", i+1), "t00001", "listen")
	}
	entry("music", "li2", "Song 1 (Live)", "Artist 1", "2026-08-01T00:00:00.000Z", "t00001", "short")
	for i := 0; i < 3; i++ {
		entry("music", "thr", "Three", "Other", fmt.Sprintf("2026-09-0%dT00:00:00.000Z", i+1), "", "")
	}
	misses, err := st.MusicImportedMisses(ctx, scope, 3, 100)
	if err != nil || len(misses) != 2 {
		t.Fatalf("misses = %+v, %v; want Europapa and Three", misses, err)
	}
	if m := misses[0]; m.Title != "EUROPAPA" || m.Known != (MusicKnown{"music", "new"}) || m.Plays != 4 || m.LastAt.Month() != time.December {
		t.Errorf("the most played miss = %+v", m)
	}
	if m := misses[1]; m.Title != "Three" || m.Plays != 3 {
		t.Errorf("the second miss = %+v", m)
	}
	if one, _ := st.MusicImportedMisses(ctx, scope, 3, 1); len(one) != 1 {
		t.Errorf("limit 1 gave %d", len(one))
	}

	// The names a history has for the library's songs, the one most entries gave first.
	names, err := st.MusicKnownNames(ctx, []string{"t00001", "t00002"})
	if err != nil || len(names) != 1 || len(names["t00001"]) != 2 || names["t00001"][0] != (MusicKnown{"music", "lib"}) {
		t.Fatalf("known names = %+v, %v", names, err)
	}

	// Played most since a day: t00002 three times, t00003 once, t00001 only before it.
	play := func(track, at string, n int) {
		exec(`INSERT INTO music_plays (scope_id, track_id, reported, played_at) VALUES (?, ?, ?, ?)`, scope, track, n, at)
	}
	play("t00001", "2026-01-01T00:00:00.000Z", 1)
	play("t00002", "2026-12-01T00:00:00.000Z", 2)
	play("t00002", "2026-12-02T00:00:00.000Z", 3)
	play("t00002", "2026-12-03T00:00:00.000Z", 4)
	play("t00003", "2026-12-04T00:00:00.000Z", 5)
	most, err := st.MusicPlayedMostSince(ctx, scope, time.Date(2026, 11, 20, 0, 0, 0, 0, time.UTC), 10)
	if err != nil || len(most) != 2 || most[0] != "t00002" || most[1] != "t00003" {
		t.Fatalf("played most of late = %v, %v", most, err)
	}
	// A song whose file is gone is no seed.
	exec(`UPDATE music_tracks SET missing_since = 'now' WHERE id = 't00002'`)
	if most, _ := st.MusicPlayedMostSince(ctx, scope, time.Date(2026, 11, 20, 0, 0, 0, 0, time.UTC), 10); len(most) != 1 || most[0] != "t00003" {
		t.Errorf("played most of late, one gone = %v", most)
	}

	exec(`INSERT INTO music_albums (id, album_key, title, sort_title, artist_id, artist, track_count, added_at, created_at) VALUES ('al1', 'k1', 'Unity', 'unity', 'ar1', 'Artist 1', 2, 'now', 'now'), ('al2', 'k2', 'Empty', 'empty', 'ar1', 'Artist 1', 0, 'now', 'now')`)
	albums, err := st.MusicAlbumsToMatch(ctx)
	if err != nil || len(albums) != 1 || albums[0] != (MusicAlbumToMatch{"Unity", "Artist 1"}) {
		t.Fatalf("albums = %+v, %v", albums, err)
	}
}
