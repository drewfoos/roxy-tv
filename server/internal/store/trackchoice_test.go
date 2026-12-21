package store

import (
	"context"
	"path/filepath"
	"strconv"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// tracks is a file's audio and subtitle tracks: index -> language and title.
type tracks map[int][2]string

func putFile(t *testing.T, s *Store, ctx context.Context, srcID, itemID string, primary bool, audio, subs tracks) {
	t.Helper()
	src := &model.MediaSource{ID: srcID, ItemID: itemID, IsPrimary: primary, Parts: []model.MediaPart{{ID: "p-" + srcID, Path: "/m/" + srcID + ".mkv"}}}
	for kind, set := range map[model.StreamType]tracks{model.StreamAudio: audio, model.StreamSubtitle: subs} {
		for i, lt := range set {
			src.Streams = append(src.Streams, model.MediaStream{Index: i, Type: kind, Codec: "x", Language: lt[0], Title: lt[1]})
		}
	}
	if err := s.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
}

func savedTracks(t *testing.T, s *Store, ctx context.Context, guid string) (audio, sub *int) {
	t.Helper()
	d, err := s.GetUserItemData(ctx, "u", guid)
	if err != nil || d == nil {
		t.Fatalf("watch state: %v", err)
	}
	all, err := s.UserDataForItems(ctx, "u", []string{guid})
	if err != nil {
		t.Fatal(err)
	}
	if a, b := all[guid]; !b || !sameInt(a.AudioStreamIndex, d.AudioStreamIndex) || !sameInt(a.SubtitleStreamIndex, d.SubtitleStreamIndex) {
		t.Fatalf("the list's read (%v %v) differs from the item's (%v %v)", trackStr(a.AudioStreamIndex), trackStr(a.SubtitleStreamIndex), trackStr(d.AudioStreamIndex), trackStr(d.SubtitleStreamIndex))
	}
	return d.AudioStreamIndex, d.SubtitleStreamIndex
}

func sameInt(a, b *int) bool { return (a == nil) == (b == nil) && (a == nil || *a == *b) }

func trackStr(p *int) string {
	if p == nil {
		return "none"
	}
	return strconv.Itoa(*p)
}

func wantTracks(t *testing.T, when string, audio, sub *int, wantAudio, wantSub *int) {
	t.Helper()
	if !sameInt(audio, wantAudio) || !sameInt(sub, wantSub) {
		t.Fatalf("%s: audio %s, subtitles %s; want %s, %s", when, trackStr(audio), trackStr(sub), trackStr(wantAudio), trackStr(wantSub))
	}
}

// A saved audio or subtitle choice is the track it was made on (its language and title),
// not a number: when the item's file is replaced (an upgrade keeps the item), the choice
// follows that track to its new number, and is dropped when the new file has no such
// track. The number alone sent the player to whatever the new file had there: a
// sub-only release replaced by a dual-audio one put English where Japanese had been.
// Subtitles turned off stay off.
func TestASavedTrackChoiceFollowsItsTrack(t *testing.T) {
	s, lib, ctx := openTest(t)
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil { // the profile row does not matter here
		t.Fatal(err)
	}
	if err := s.UpsertItem(ctx, &model.Item{ID: "f", GUID: "g:f", LibraryID: lib.ID, Type: model.TypeMovie, Title: "F"}); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "old", "f", true, tracks{1: {"jpn", ""}, 2: {"eng", "English"}}, tracks{3: {"eng", "Full"}, 4: {"eng", "Signs"}})
	if err := s.SetProgress(ctx, "u", "g:f", 600_000, ip(2), ip(4)); err != nil {
		t.Fatal(err)
	}
	a, sb := savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "as chosen", a, sb, ip(2), ip(4))

	// The same file read again with its tracks in another order (a remux, an upgrade).
	putFile(t, s, ctx, "old", "f", true, tracks{1: {"eng", "English"}, 2: {"jpn", ""}}, tracks{3: {"eng", "Signs"}, 4: {"eng", "Full"}})
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "with the tracks moved", a, sb, ip(1), ip(3))

	// Another file in its place with no such tracks: no choice is better than another language.
	if _, err := s.db.ExecContext(ctx, `DELETE FROM media_sources WHERE id = 'old'`); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "new", "f", true, tracks{1: {"jpn", ""}, 2: {"jpn", "Commentary"}}, tracks{3: {"eng", "Full"}})
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "with no such tracks", a, sb, nil, nil)

	// A choice made now is of this file's tracks; subtitles off stay off whatever the file.
	if err := s.SetProgress(ctx, "u", "g:f", 610_000, ip(2), ip(-1)); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "new", "f", true, tracks{1: {"jpn", "Commentary"}, 2: {"jpn", ""}}, tracks{3: {"eng", "Full"}})
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "the new choice, the tracks moved again", a, sb, ip(1), ip(-1))

	// A report that leaves the tracks out keeps the choice.
	if err := s.SetProgress(ctx, "u", "g:f", 620_000, nil, nil); err != nil {
		t.Fatal(err)
	}
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "after a report without tracks", a, sb, ip(1), ip(-1))
}

// The version a choice was made in names its track (a report's sourceId); the player then
// starts the item's primary version, where the same track is looked for.
func TestATrackChoiceMadeInAnotherVersion(t *testing.T) {
	s, lib, ctx := openTest(t)
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil { // the profile row does not matter here
		t.Fatal(err)
	}
	if err := s.UpsertItem(ctx, &model.Item{ID: "f", GUID: "g:f", LibraryID: lib.ID, Type: model.TypeMovie, Title: "F"}); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "cut", "f", true, tracks{1: {"eng", ""}, 2: {"jpn", ""}}, nil)
	putFile(t, s, ctx, "extended", "f", false, tracks{1: {"jpn", ""}, 2: {"eng", ""}}, nil)
	if _, err := s.SetProgressMinFrom(ctx, "u", "g:f", "extended", nil, 600_000, 30_000, 30_000, ip(1), nil); err != nil {
		t.Fatal(err)
	}
	a, sb := savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "Japanese chosen in the extended cut", a, sb, ip(2), nil)
}

// Choices saved before a choice knew its track are tied to the track the item's file has
// at that number when the database is upgraded (the best there is to go by), so a file
// replaced later is caught as well; one whose number the file no longer has is dropped,
// and one of an item with no file known is read as it is.
func TestTrackChoicesSavedBeforeTheUpgrade(t *testing.T) {
	path := filepath.Join(t.TempDir(), "roxy.db")
	old, err := openUpTo(path, "0061_music_imported_listens.sql")
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	for _, q := range []string{
		`PRAGMA foreign_keys = OFF`,
		`INSERT INTO libraries (id, name, kind, root, created_at) VALUES (1, 'Films', 'movies', '/m', 'x')`,
		`INSERT INTO items (id, guid, library_id, type, title, date_created, date_modified) VALUES ('f', 'g:f', 1, 'movie', 'F', 'x', 'x'), ('h', 'g:h', 1, 'movie', 'H', 'x', 'x'),
			('p', 'g:p', 1, 'movie', 'P', 'x', 'x')`,
		`INSERT INTO media_sources (id, item_id, is_primary) VALUES ('sf', 'f', 1), ('sh', 'h', 1)`,
		`INSERT INTO media_streams (source_id, stream_index, type, codec, language, title) VALUES
			('sf', 1, 'audio', 'x', 'jpn', NULL), ('sf', 2, 'audio', 'x', 'eng', 'English'), ('sf', 3, 'subtitle', 'x', 'eng', 'Signs'),
			('sh', 1, 'audio', 'x', 'jpn', NULL)`,
		`INSERT INTO user_item_data (scope_id, item_guid, position_ms, audio_stream_index, subtitle_stream_index) VALUES
			('u', 'g:f', 600000, 2, 3), ('u', 'g:h', 600000, 5, -1), ('u', 'g:p', 600000, 2, NULL)`,
	} {
		if _, err := old.db.ExecContext(ctx, q); err != nil {
			t.Fatalf("%s: %v", q, err)
		}
	}
	if err := old.Close(); err != nil {
		t.Fatal(err)
	}
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	a, sb := savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "after the upgrade", a, sb, ip(2), ip(3))
	a, sb = savedTracks(t, s, ctx, "g:h")
	wantTracks(t, "a number the file does not have", a, sb, nil, ip(-1))
	a, sb = savedTracks(t, s, ctx, "g:p")
	wantTracks(t, "an item with no file known", a, sb, ip(2), nil)
	// The file replaced afterwards: the choices follow their tracks.
	if _, err := s.db.ExecContext(ctx, `UPDATE media_streams SET stream_index = stream_index + 10 WHERE source_id = 'sf'`); err != nil {
		t.Fatal(err)
	}
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "the file's tracks renumbered", a, sb, ip(12), ip(13))
}

// A choice carried to the item a file moved to goes with its track: merged with what the
// new item had, it is still read back as that track in the new file.
func TestATrackChoiceMovesWithItsTrack(t *testing.T) {
	s, lib, ctx := openTest(t)
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil {
		t.Fatal(err)
	}
	for _, id := range []string{"old", "new"} {
		if err := s.UpsertItem(ctx, &model.Item{ID: id, GUID: "g:" + id, LibraryID: lib.ID, Type: model.TypeMovie, Title: id}); err != nil {
			t.Fatal(err)
		}
	}
	putFile(t, s, ctx, "s-old", "old", true, tracks{1: {"jpn", ""}, 2: {"eng", "English"}}, nil)
	if err := s.SetProgress(ctx, "u", "g:new", 5_000, nil, nil); err != nil { // the new item has a row of its own
		t.Fatal(err)
	}
	if err := s.SetProgress(ctx, "u", "g:old", 600_000, ip(2), nil); err != nil {
		t.Fatal(err)
	}
	// The file moved: gone from the old item, in the new one with its tracks in another order.
	if _, err := s.db.ExecContext(ctx, `DELETE FROM media_sources WHERE id = 's-old'`); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "s-new", "new", true, tracks{1: {"eng", "English"}, 2: {"jpn", ""}}, nil)
	chain, err := s.ItemChain(ctx, "old")
	if err != nil {
		t.Fatal(err)
	}
	if ok, err := s.CarryChain(ctx, chain, "new"); err != nil || !ok {
		t.Fatal(ok, err)
	}
	a, sb := savedTracks(t, s, ctx, "g:new")
	wantTracks(t, "after the move", a, sb, ip(1), nil)
}

// A rollback: an older build run on this database, then this one again. A build from
// before track keys saves the number alone and leaves the key as it was, and the key,
// read back, named the track chosen before: the choice made under the older build was
// undone (reproduced with a dual-audio episode: English chosen under the older build,
// Japanese again under the newer). The number a key was taken from is kept with it, and
// a key made for another number is the older build's leftover.
func TestAChoiceSavedByAnOlderBuildIsNotUndone(t *testing.T) {
	s, lib, ctx := openTest(t)
	if _, err := s.db.ExecContext(ctx, `PRAGMA foreign_keys = OFF`); err != nil { // the profile row does not matter here
		t.Fatal(err)
	}
	if err := s.UpsertItem(ctx, &model.Item{ID: "f", GUID: "g:f", LibraryID: lib.ID, Type: model.TypeEpisode, Title: "E"}); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "ep", "f", true, tracks{1: {"jpn", ""}, 2: {"eng", ""}}, tracks{3: {"eng", "Full"}, 4: {"eng", "Signs"}})
	if err := s.SetProgress(ctx, "u", "g:f", 600_000, ip(1), ip(3)); err != nil {
		t.Fatal(err)
	}
	a, sb := savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "chosen by this build", a, sb, ip(1), ip(3))

	// The older build (before keys: migration 0062) saves English and Signs, by number
	// alone, as its statement did.
	if _, err := s.db.ExecContext(ctx, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, last_played_at, audio_stream_index, subtitle_stream_index)
		VALUES ('u', 'g:f', 700000, 'x', 2, 4)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET position_ms = excluded.position_ms,
			audio_stream_index = COALESCE(excluded.audio_stream_index, user_item_data.audio_stream_index),
			subtitle_stream_index = COALESCE(excluded.subtitle_stream_index, user_item_data.subtitle_stream_index)`); err != nil {
		t.Fatal(err)
	}
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "chosen by the older build, read by this one", a, sb, ip(2), ip(4))

	// This build again: its own choice is kept with its track, and follows it when the
	// file is replaced.
	if err := s.SetProgress(ctx, "u", "g:f", 710_000, ip(2), ip(4)); err != nil {
		t.Fatal(err)
	}
	putFile(t, s, ctx, "ep", "f", true, tracks{1: {"eng", ""}, 2: {"jpn", ""}}, tracks{3: {"eng", "Signs"}, 4: {"eng", "Full"}})
	a, sb = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "the file replaced after this build's choice", a, sb, ip(1), ip(3))

	// A build that writes the number and the key together (0062 to 0066) but not the
	// number the key was taken from: its choice stands too.
	if _, err := s.db.ExecContext(ctx, `UPDATE user_item_data SET audio_stream_index = 1, audio_stream_key = 'eng' || char(31) || '' WHERE item_guid = 'g:f'`); err != nil {
		t.Fatal(err)
	}
	a, _ = savedTracks(t, s, ctx, "g:f")
	wantTracks(t, "chosen by a build with keys", a, ip(3), ip(1), ip(3))
}
