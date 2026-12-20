package musicdiscover_test

import (
	"bytes"
	"context"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/musicsource"
	"github.com/roxy-media/roxy/server/internal/musicsource/sourcetest"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"github.com/roxy-media/roxy/server/internal/store"
)

// A test's database starts as a copy of one made once, not through every migration again.
// And the background's calls to the stand-in go a few milliseconds apart, not a second
// (the test of the gap sets its own).
func init() {
	store.NewDatabasesStartAsCopies()
	musicsource.BackgroundGap = 5 * time.Millisecond
}

// world is music Discover over a database with a library written straight into it, a
// stand-in source, and a clock the test moves. The tracker is not started: a test looks
// at the gets itself (TrackOnce), so that each step is one look.
type world struct {
	t     *testing.T
	ctx   context.Context
	st    *store.Store
	ms    *music.Service
	src   *sourcetest.Source
	d     *musicdiscover.Service
	scope string // the profile "Drew"
	data  string

	mu    sync.Mutex
	now   time.Time
	songs int
	scans int
	// arrives: what the next scans "find" (the songs a fetch wrote).
	arrives [][3]string
}

func newWorld(t *testing.T) *world {
	t.Helper()
	w := &world{t: t, ctx: context.Background(), now: time.Date(2026, 12, 19, 12, 0, 0, 0, time.UTC)}
	w.data = t.TempDir()
	safefs.Init(w.data)
	st, err := store.Open(filepath.Join(w.data, "roxy.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	w.st = st
	if err := st.CreateUser(w.ctx, &model.User{ID: "u1", Name: "u1", Role: model.RoleAdmin, IsAdmin: true}); err != nil {
		t.Fatal(err)
	}
	p, err := st.CreateProfile(w.ctx, "u1", "Drew", "", "")
	if err != nil {
		t.Fatal(err)
	}
	w.scope = p.ID
	w.exec(`INSERT INTO music_folders (id, name, root, created_at) VALUES (1, 'M', '/m', 'now')`)
	w.ms = music.New(st, &ffmpeg.FFmpeg{}, filepath.Join(w.data, "cache", "music", "art"))
	w.src = sourcetest.New(t)
	w.d = w.service(w.src.Config())
	return w
}

// service is a Discover service over this world's database, as a server just started
// with that source in its environment would make it.
func (w *world) service(cfg musicsource.Config) *musicdiscover.Service {
	d := musicdiscover.New(w.st, w.ms, &config.Config{DataDir: w.data, MusicSourceURL: cfg.URL, MusicSourceKey: cfg.APIKey}, filepath.Join(w.data, "cache", "music", "discover"))
	d.Now = w.clock
	d.Scan = w.scan
	w.t.Cleanup(d.Wait)
	return d
}

// ctxFor is a context that ends with the test (for a service whose background work is started).
func (w *world) ctxFor(t *testing.T) context.Context {
	ctx, cancel := context.WithCancel(w.ctx)
	t.Cleanup(cancel)
	return ctx
}

func (w *world) clock() time.Time {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.now
}

func (w *world) later(d time.Duration) {
	w.mu.Lock()
	w.now = w.now.Add(d)
	w.mu.Unlock()
}

func (w *world) exec(q string, args ...any) {
	w.t.Helper()
	if _, err := w.st.DB().ExecContext(w.ctx, q, args...); err != nil {
		w.t.Fatalf("%s: %v", q, err)
	}
}

// song puts a song into the library and answers its id. artists: everyone it credits,
// the main artist first.
func (w *world) song(title string, artists ...string) string {
	w.t.Helper()
	w.mu.Lock()
	w.songs++
	n := w.songs
	w.mu.Unlock()
	id := fmt.Sprintf("t%03d", n)
	var ids []string
	for _, a := range artists {
		aid := "ar-" + sourcetest.Slug(a)
		w.exec(`INSERT OR IGNORE INTO music_artists (id, name_key, name, sort_name, created_at) VALUES (?, ?, ?, ?, 'now')`, aid, music.Fold(a), a, a)
		ids = append(ids, aid)
	}
	added := w.clock().Add(time.Duration(n) * time.Second).UTC().Format(store.TimeFormat)
	w.exec(`INSERT INTO music_tracks (id, folder_id, path, size, mtime, identity, title, sort_title, artist, artist_id, duration_ms, added_at, updated_at)
		VALUES (?, 1, ?, 1, 1, ?, ?, ?, ?, ?, 200000, ?, ?)`, id, "/m/"+id+".mp3", "i"+id, title, title, strings.Join(artists, ", "), ids[0], added, added)
	for i, aid := range ids {
		w.exec(`INSERT INTO music_track_artists (track_id, artist_id, position) VALUES (?, ?, ?)`, id, aid, i)
	}
	return id
}

// played notes that the profile played a song n times, the last of them `ago` before now.
func (w *world) played(track string, n int, ago time.Duration) {
	w.t.Helper()
	for i := 0; i < n; i++ {
		at := w.clock().Add(-ago - time.Duration(i)*time.Hour)
		if _, err := w.st.RecordMusicPlay(w.ctx, w.scope, track, at, at.UnixMilli()); err != nil {
			w.t.Fatal(err)
		}
	}
}

// heard puts n entries of a song into the profile's imported history: a song of the
// music service the library lacks (unless track names the song of the library it is).
func (w *world) heard(video, title, artist string, n int, ago time.Duration, track string) {
	w.t.Helper()
	for i := 0; i < n; i++ {
		at := w.clock().Add(-ago - time.Duration(i)*time.Hour).UTC().Format(store.TimeFormat)
		var tr any
		outcome := ""
		if track != "" {
			tr, outcome = track, "listen"
		}
		w.exec(`INSERT INTO music_imported (scope_id, service, video, title, artist, played_at, track_id, outcome) VALUES (?, 'music', ?, ?, ?, ?, ?, ?)`,
			w.scope, video, title, artist, at, tr, outcome)
	}
}

// scan stands in for the music scanner: it "finds" the songs said to have arrived.
func (w *world) scan(context.Context) {
	w.mu.Lock()
	w.scans++
	found := w.arrives
	w.arrives = nil
	w.mu.Unlock()
	for _, s := range found {
		w.song(s[0], strings.Split(s[1], "|")...)
	}
}

// arriving says what the next scan finds: a song by these artists ("A|B").
func (w *world) arriving(title, artists string) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.arrives = append(w.arrives, [3]string{title, artists})
}

func (w *world) scanned() int {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.scans
}

// rows is the profile's page once whatever was being made is made.
func (w *world) rows() *musicdiscover.Page {
	w.t.Helper()
	if _, err := w.d.Rows(w.ctx, w.scope); err != nil {
		w.t.Fatal(err)
	}
	w.d.Wait()
	page, err := w.d.Rows(w.ctx, w.scope)
	if err != nil {
		w.t.Fatal(err)
	}
	return page
}

// titles is a row's cards as "Title | Title".
func titles(cards []musicdiscover.Card) string {
	out := make([]string, len(cards))
	for i, c := range cards {
		out[i] = c.Title
	}
	return strings.Join(out, " | ")
}

// without is a row's titles without the ones that begin so.
func without(cards []musicdiscover.Card, prefix string) string {
	var out []string
	for _, c := range cards {
		if !strings.HasPrefix(c.Title, prefix) {
			out = append(out, c.Title)
		}
	}
	return strings.Join(out, " | ")
}

// row is the row of that key (or whose key begins so), nil when the page has none.
func row(page *musicdiscover.Page, key string) *musicdiscover.Row {
	for i := range page.Rows {
		if page.Rows[i].Key == key || strings.HasPrefix(page.Rows[i].Key, key+":") {
			return &page.Rows[i]
		}
	}
	return nil
}

func keys(page *musicdiscover.Page) string {
	out := make([]string, len(page.Rows))
	for i, r := range page.Rows {
		k, _, _ := strings.Cut(r.Key, ":")
		out[i] = k
	}
	return strings.Join(out, " ")
}

// picture is a PNG of that size, in one colour.
func picture(t *testing.T, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{200, 40, 40, 255})
		}
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}
