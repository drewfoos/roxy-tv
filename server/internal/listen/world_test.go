package listen

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// world is a service with an internet of its own: one host, whose answers a test sets by
// path, and a stand-in ffprobe that says what the file itself says it should.
type world struct {
	*Service
	t     *testing.T
	st    *store.Store
	host  *httptest.Server
	said  *bytes.Buffer // the log
	clock time.Time

	mu      sync.Mutex
	pages   map[string]http.HandlerFunc
	asked   map[string]int
	headers map[string]http.Header // of the last asking
}

const me = "p1"

type syncLog struct {
	mu sync.Mutex
	b  *bytes.Buffer
}

func (l *syncLog) Write(b []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(b)
}

func newWorld(t *testing.T) *world {
	t.Helper()
	dir := t.TempDir()
	safefs.Init(dir)
	probe := filepath.Join(dir, "ffprobe")
	if err := os.WriteFile(probe, []byte("#!/bin/sh\nfor a; do f=\"$a\"; done\ngrep -a '^PROBE:' \"$f\" | sed 's/^PROBE://' | grep . || exit 1\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	st, err := store.Open(filepath.Join(dir, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	w := &world{t: t, st: st, pages: map[string]http.HandlerFunc{}, asked: map[string]int{}, headers: map[string]http.Header{}, said: &bytes.Buffer{}, clock: time.Date(2027, 1, 2, 12, 0, 0, 0, time.UTC)}
	before := slog.Default()
	slog.SetDefault(slog.New(slog.NewTextHandler(&syncLog{b: w.said}, &slog.HandlerOptions{Level: slog.LevelDebug})))
	w.host = httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, r *http.Request) {
		w.mu.Lock()
		page := w.pages[r.URL.Path]
		w.asked[r.URL.Path]++
		w.headers[r.URL.Path] = r.Header.Clone()
		w.mu.Unlock()
		if page == nil {
			http.NotFound(rw, r)
			return
		}
		page(rw, r)
	}))
	w.Service = New(st, &ffmpeg.FFmpeg{FFmpeg: probe, FFprobe: probe}, filepath.Join(dir, "cache"))
	w.Allow = func(net.IP) bool { return true }
	w.Now = func() time.Time { w.mu.Lock(); defer w.mu.Unlock(); return w.clock }
	life, stop := context.WithCancel(context.Background())
	w.cuts.life = life
	t.Cleanup(func() {
		stop()
		w.host.CloseClientConnections()
		w.host.Close()
		for end := time.Now().Add(5 * time.Second); time.Now().Before(end); time.Sleep(5 * time.Millisecond) {
			w.cuts.mu.Lock()
			n := len(w.cuts.flights)
			w.cuts.mu.Unlock()
			if n == 0 {
				break
			}
		}
		st.Close()
		slog.SetDefault(before)
	})
	u := &model.User{ID: "u1", Name: "u1", Role: model.RoleAdmin, IsAdmin: true}
	if err := st.CreateUser(context.Background(), u); err != nil {
		t.Fatal(err)
	}
	if _, err := st.DB().Exec(`INSERT OR IGNORE INTO profiles (id, user_id, name, created_at) VALUES ('p1', 'u1', 'p1', 'x')`); err != nil {
		t.Fatal(err)
	}
	return w
}

func (w *world) tick(by time.Duration) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.clock = w.clock.Add(by)
}

// landed waits until nothing is being fetched any more.
func (w *world) landed() {
	w.t.Helper()
	waitFor(w.t, "the end of the fetching", func() bool {
		w.cuts.mu.Lock()
		defer w.cuts.mu.Unlock()
		return len(w.cuts.flights) == 0
	})
}

func (w *world) at(path string) string { return w.host.URL + path }

func (w *world) page(path string, h http.HandlerFunc) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.pages[path] = h
}

func (w *world) text(path, kind, body string) {
	w.page(path, func(rw http.ResponseWriter, _ *http.Request) {
		rw.Header().Set("Content-Type", kind)
		_, _ = io.WriteString(rw, body)
	})
}

func (w *world) count(path string) int {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.asked[path]
}

func (w *world) header(path string) http.Header {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.headers[path]
}

// sound is a file the stand-in ffprobe takes for one of so many seconds.
func sound(seconds, size int) []byte {
	tail := fmt.Sprintf("\nPROBE:{\"format\":{\"format_name\":\"mp3\",\"duration\":\"%d.0\"},\"streams\":[{\"codec_type\":\"audio\"}],\"chapters\":[{\"start_time\":\"0.0\",\"tags\":{\"title\":\"In\"}},{\"start_time\":\"%d.5\",\"tags\":{\"TITLE\":\"Out\"}}]}\n", seconds, seconds/2)
	return append(append([]byte("ID3"), bytes.Repeat([]byte("s"), max(0, size-3-len(tail)))...), tail...)
}

type ep struct {
	guid, title, at, media string
}

func (w *world) feed(path string, extra string, eps ...ep) {
	var b strings.Builder
	b.WriteString(openFeed + "<title>The Show</title>" + extra)
	for _, e := range eps {
		media := e.media
		if media == "" {
			media = w.at("/media/" + e.title + ".mp3")
		}
		fmt.Fprintf(&b, `<item><guid>%s</guid><title>%s</title><pubDate>%s</pubDate><enclosure url="%s" type="audio/mpeg"/><itunes:duration>100</itunes:duration></item>`, e.guid, e.title, e.at, media)
	}
	b.WriteString(closeFeed)
	w.text(path, "application/rss+xml", b.String())
}

func (w *world) add(path string) string {
	w.t.Helper()
	id, err := w.Add(context.Background(), w.at(path))
	if err != nil {
		w.t.Fatalf("the show was not added: %v", err)
	}
	return id
}

func (w *world) episodes(show string) []model.ListenItem {
	w.t.Helper()
	out, total, err := w.st.ListenEpisodes(context.Background(), me, show, store.ListenEpisodesAsked{Limit: 200})
	if err != nil || total != len(out) {
		w.t.Fatalf("%d of %d episodes: %v", len(out), total, err)
	}
	return out
}

func titles(items []model.ListenItem) string {
	var out []string
	for _, m := range items {
		out = append(out, m.Title)
	}
	return strings.Join(out, " ")
}

func (w *world) news() string {
	w.t.Helper()
	out, err := w.st.ListenNew(context.Background(), me, w.clock.Add(-30*24*time.Hour), 100)
	if err != nil {
		w.t.Fatal(err)
	}
	return titles(out)
}

func (w *world) file(id string) *model.ListenFile {
	w.t.Helper()
	f, err := w.st.GetListenFile(context.Background(), id)
	if err != nil || f == nil {
		w.t.Fatalf("no file %s: %v", id, err)
	}
	return f
}

func must[T any](t *testing.T) func(v T, err error) T {
	return func(v T, err error) T {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
}
