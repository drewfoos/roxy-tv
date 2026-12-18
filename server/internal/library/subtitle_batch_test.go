package library

import (
	"context"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/room"
)

// The text subtitle tracks of a file are extracted on import in one read of it. One run a
// track read a 1.6 GB episode again for each of its twenty tracks (about 32 GB of reads
// where one pass is 1.6), and four such runs went at once beside whoever was watching.
// Each track's language is still read from its own text.
func TestTextTracksOfAFileAreExtractedInOneRead(t *testing.T) {
	ctx := context.Background()
	l, st, lib, root, _ := fakeProbeLib(t)
	film := filepath.Join(root, "Tracks (2001)", "Tracks (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 tracks"), 0o644); err != nil {
		t.Fatal(err)
	}
	lines := map[string]string{
		"eng": "Where are you going tonight? I told you that we should have stayed at home with the others.",
		"fra": "Où est-ce que tu vas ce soir ? Je t'avais dit que nous aurions dû rester à la maison avec les autres.",
		"deu": "Wohin gehst du heute Abend? Ich habe dir gesagt, dass wir mit den anderen zu Hause hätten bleiben sollen.",
		"spa": "¿Adónde vas esta noche? Te dije que deberíamos habernos quedado en casa con los demás.",
		"ita": "Dove vai stasera? Ti avevo detto che saremmo dovuti restare a casa con gli altri.",
	}
	order := []string{"eng", "fra", "deu", "spa", "ita"}
	streams := []fakeStream{{"video", "h264", ""}}
	for n, lang := range order {
		streams = append(streams, fakeStream{"subtitle", "subrip", ""})
		var b strings.Builder
		for i := 1; i <= 6; i++ {
			b.WriteString(strconv.Itoa(i) + "\n00:00:0" + strconv.Itoa(i) + ",000 --> 00:00:0" + strconv.Itoa(i) + ",900\n" + lines[lang] + "\n\n")
		}
		if err := os.WriteFile(film+".s"+strconv.Itoa(n+1), []byte(b.String()), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	writeProbe(t, film, streams...)
	runs := filepath.Join(filepath.Dir(l.ff.FFmpeg), "ffmpeg-runs")
	os.Remove(runs)
	if err := l.AddFile(ctx, lib, film); err != nil {
		t.Fatal(err)
	}
	b, _ := os.ReadFile(runs)
	if n := strings.Count(string(b), "run"); n != 1 {
		t.Errorf("ffmpeg ran %d times for the file's %d tracks, want once", n, len(order))
	}
	src := sourceFor(t, st, film)
	got := map[int]string{}
	for _, s := range src.Streams {
		got[s.Index] = s.DetectedLanguage
	}
	for n, lang := range order {
		if got[n+1] != lang {
			t.Errorf("track %d: detected %q, want %q", n+1, got[n+1], lang)
		}
	}
}

// An import's extraction is the server's own work: held to the whole floor of free room
// (room.Floor), not to the small one a player's request is held to.
func TestAnImportsSubtitlesAreHeldToTheWholeFloor(t *testing.T) {
	ctx := context.Background()
	l, _, lib, root, _ := fakeProbeLib(t)
	oldFloor, oldWaited := room.Floor, room.WaitedFloor
	t.Cleanup(func() { room.Floor, room.WaitedFloor = oldFloor, oldWaited })
	room.Floor, room.WaitedFloor = 1<<62, 1
	film := filepath.Join(root, "Tracks (2001)", "Tracks (2001).mkv")
	if err := os.MkdirAll(filepath.Dir(film), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film, []byte("\x1a\x45\xdf\xa3 tracks"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(film+".s1", []byte("1\n00:00:01,000 --> 00:00:01,900\nWhere are you going tonight?\n\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	writeProbe(t, film, fakeStream{"video", "h264", ""}, fakeStream{"subtitle", "subrip", ""})
	runs := filepath.Join(filepath.Dir(l.ff.FFmpeg), "ffmpeg-runs")
	os.Remove(runs)
	if err := l.AddFile(ctx, lib, film); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(runs); strings.Contains(string(b), "run") {
		t.Errorf("an import extracted subtitles below the floor: %q", b)
	}
}
