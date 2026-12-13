package music

import (
	"context"
	"errors"
	"strings"
	"testing"
)

// What an audit found in the asking for lyrics online (2026-12-13).

// The service takes a length of an hour at most, and answers a question with a longer
// one "400": that was read as "the service is away". Such a song was never marked as
// asked about, and four of them in a row ended every pass.
func TestALongSongIsAskedAboutByItsNames(t *testing.T) {
	svc := newLyricsService(t)
	svc.get = func(title string) (int, any) {
		// As the service does: a length over an hour is refused.
		return 404, map[string]any{"code": 404}
	}
	f := svc.finder()
	_, found, err := f.Find(context.Background(), LyricsQuery{Title: "A Long Mix", Artist: "Somebody", Album: "Mixes", DurationSec: 7200})
	if err != nil || found {
		t.Fatalf("a two-hour song: found %v, %v", found, err)
	}
	for _, q := range svc.questions() {
		if strings.HasPrefix(q, "get ") && !strings.HasSuffix(q, "|") {
			t.Errorf("asked with its length: %q (the service refuses a length over an hour)", q)
		}
	}
	// A song of an hour and under is asked about with its length, as before.
	svc.asked = nil
	f.Find(context.Background(), LyricsQuery{Title: "A Song", Artist: "Somebody", DurationSec: 3600})
	if q := svc.questions(); len(q) == 0 || !strings.HasSuffix(q[0], "|3600") {
		t.Errorf("an hour-long song: %q", q)
	}
}

// A question the service refuses (400) is about that song: nothing found, and the
// service is there. Too many requests, or a failure of its own, is "not now".
func TestARefusedQuestionIsNotTheServiceBeingAway(t *testing.T) {
	svc := newLyricsService(t)
	for code, away := range map[int]bool{400: false, 422: false, 429: true, 500: true, 503: true} {
		svc.get = func(string) (int, any) { return code, map[string]any{"message": "no"} }
		svc.find = func(string) (int, any) { return code, map[string]any{"message": "no"} }
		_, found, err := svc.finder().Find(context.Background(), LyricsQuery{Title: "A Song", Artist: "Somebody", DurationSec: 200})
		if found {
			t.Errorf("HTTP %d: found", code)
		}
		if got := errors.Is(err, ErrLyricsBusy); got != away {
			t.Errorf("HTTP %d: taken for the service being away: %v, want %v (%v)", code, got, away, err)
		}
	}
}

// An entry that states no length cannot be told to be this recording: one of the right
// length is taken before it.
func TestAnEntryOfTheRightLengthComesBeforeOneOfNone(t *testing.T) {
	svc := newLyricsService(t)
	svc.find = func(string) (int, any) {
		return 200, []map[string]any{
			{"trackName": "A Song", "artistName": "Somebody", "duration": 0, "plainLyrics": "words of an entry with no length"},
			{"trackName": "A Song", "artistName": "Somebody", "duration": 201, "plainLyrics": "words of the recording, a second off"},
		}
	}
	text, found, err := svc.finder().Find(context.Background(), LyricsQuery{Title: "A Song", Artist: "Somebody", DurationSec: 200})
	if err != nil || !found || !strings.Contains(text, "a second off") {
		t.Errorf("%q %v %v", text, found, err)
	}
	// With nothing else there, the entry without a length is still better than nothing.
	svc.find = func(string) (int, any) {
		return 200, []map[string]any{{"trackName": "A Song", "artistName": "Somebody", "duration": 0, "plainLyrics": "the only words there are"}}
	}
	if text, found, _ := svc.finder().Find(context.Background(), LyricsQuery{Title: "A Song", Artist: "Somebody", DurationSec: 200}); !found || !strings.Contains(text, "the only words") {
		t.Errorf("the only entry: %q %v", text, found)
	}
}
