package store

// A measuring tool, not a test of right and wrong: one database, many callers at once.
// A made-up mixed load on a made-up library of 100,000 songs and some video: browsing
// clients, players reporting progress, a scan saving songs, a loudness pass, favourites.
// It prints, for every kind of request, how long it took (p50, p95, p99), how long callers
// waited for the connection, and the statements that cost the most. Run it before and
// after a change to the database layer (docs/DATABASE.md, "Measuring"):
//
//	ROXY_MIXED=1 go test ./internal/store -run MixedWorkload -v -timeout 60m
//
// ROXY_MIXED_SECONDS (default 20), ROXY_MIXED_CLIENTS (default 8), ROXY_MIXED_THINK_MS
// (default 200), ROXY_MIXED_SONGS (default 100000), ROXY_MIXED_BASE (a file to keep the
// made-up library in, so the next run need not make it again), ROXY_MIXED_SIGNIN (what a
// request asks of the store to know who is asking: "each" = the device by its token, its
// user, a note of when it was last seen and its profile, at every request, as it was
// until 2026-12-14; "remembered", the default = nothing, as it is since: the answer is
// remembered and the note written once a minute).

import (
	"context"
	"fmt"
	"io"
	"math/rand"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

func envInt(name string, def int) int {
	if n, err := strconv.Atoi(os.Getenv(name)); err == nil {
		return n
	}
	return def
}

type lat struct {
	mu sync.Mutex
	d  map[string][]time.Duration
}

func (l *lat) add(class string, d time.Duration) {
	l.mu.Lock()
	l.d[class] = append(l.d[class], d)
	l.mu.Unlock()
}

func pct(d []time.Duration, p float64) time.Duration {
	if len(d) == 0 {
		return 0
	}
	i := int(float64(len(d)-1) * p)
	return d[i]
}

func ms(d time.Duration) string { return fmt.Sprintf("%8.2f", float64(d.Microseconds())/1000) }

func copyFile(t *testing.T, from, to string) {
	t.Helper()
	in, err := os.Open(from)
	if err != nil {
		t.Fatal(err)
	}
	defer in.Close()
	out, err := os.Create(to)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := io.Copy(out, in); err != nil {
		t.Fatal(err)
	}
	// On the disk before the clock starts: on a slow one (3 MB a second) the copy was
	// still being written out for the whole run, and the first write that asked the disk
	// to make the database's file safe waited for all 64 MB of it: 23 s, with every
	// request behind it. That measured the copying, not the server.
	if err := out.Sync(); err != nil {
		t.Fatal(err)
	}
	if err := out.Close(); err != nil {
		t.Fatal(err)
	}
}

func TestMixedWorkload(t *testing.T) {
	if os.Getenv("ROXY_MIXED") == "" {
		t.Skip("set ROXY_MIXED=1")
	}
	songs := envInt("ROXY_MIXED_SONGS", 100000)
	seconds := envInt("ROXY_MIXED_SECONDS", 20)
	clients := envInt("ROXY_MIXED_CLIENTS", 8)
	think := time.Duration(envInt("ROXY_MIXED_THINK_MS", 200)) * time.Millisecond
	ctx := context.Background()
	dir := t.TempDir()
	base := filepath.Join(dir, "base.db")
	signInEach := os.Getenv("ROXY_MIXED_SIGNIN") == "each"
	// ROXY_MIXED_LOG_MB: the size past which the write-ahead log is emptied on purpose
	// (32 MB in the server), to see emptyings and what they hold back in a short run.
	if mb := envInt("ROXY_MIXED_LOG_MB", 0); mb > 0 {
		during(t, &walEmptiedPast, int64(mb)<<20)
		during(t, &walLookedAtEvery, time.Second)
	}
	// ROXY_MIXED_BASE: a library made by an earlier run, kept for the next.
	made := false
	if kept := os.Getenv("ROXY_MIXED_BASE"); kept != "" {
		base = kept
		_, err := os.Stat(base)
		made = err == nil
	}

	// ---- the library, made once ----
	st, err := Open(base)
	if err != nil {
		t.Fatal(err)
	}
	lib := &model.Library{ID: 1, Name: "TV", Kind: "series", Root: dir}
	var ids []string
	if made {
		for i := 0; i < songs; i++ {
			ids = append(ids, "t"+strconv.Itoa(i))
		}
	} else {
		if err := st.CreateLibrary(ctx, lib); err != nil {
			t.Fatal(err)
		}
		ids = bigMusicInto(t, st, ctx, songs, 10, 2000)
	}
	// Video: 400 films, 60 series of 3 seasons of 12 episodes; p1 has seen some.
	p := func(v string) *string { return &v }
	var episodes, series, films []string
	put := func(it *model.Item) {
		if made {
			return
		}
		it.GUID, it.LibraryID = "g:"+it.ID, lib.ID
		if it.Title == "" {
			it.Title = it.ID
		}
		if err := st.UpsertItem(ctx, it); err != nil {
			t.Fatal(err)
		}
	}
	for f := 0; f < 400; f++ {
		id := "film" + strconv.Itoa(f)
		put(&model.Item{ID: id, Type: model.TypeMovie})
		films = append(films, id)
	}
	for s := 0; s < 60; s++ {
		sid := "show" + strconv.Itoa(s)
		put(&model.Item{ID: sid, Type: model.TypeSeries})
		series = append(series, sid)
		for n := 1; n <= 3; n++ {
			season := sid + "s" + strconv.Itoa(n)
			put(&model.Item{ID: season, Type: model.TypeSeason, ParentID: p(sid), IndexAired: ip(n)})
			for e := 1; e <= 12; e++ {
				id := season + "e" + strconv.Itoa(e)
				put(&model.Item{ID: id, Type: model.TypeEpisode, ParentID: p(season), IndexAired: ip(e)})
				episodes = append(episodes, id)
			}
		}
	}
	for i, id := range episodes {
		if i%3 == 0 && !made {
			if err := st.SetProgress(ctx, "p1", "g:"+id, int64(60000+i), nil, nil); err != nil {
				t.Fatal(err)
			}
		}
	}
	dev := &model.Device{ID: "dev1", UserID: "u1", Name: "phone", TokenHash: "hash-of-a-token"}
	if !made {
		if err := st.CreateDevice(ctx, dev); err != nil {
			t.Fatal(err)
		}
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	t.Logf("library made: %d songs, %d episodes, %d films", songs, len(episodes), len(films))

	{
		path := filepath.Join(dir, "run.db")
		copyFile(t, base, path)
		st, err := Open(path)
		if err != nil {
			t.Fatal(err)
		}
		var ru0 syscall.Rusage
		syscall.Getrusage(syscall.RUSAGE_SELF, &ru0)
		l := &lat{d: map[string][]time.Duration{}}
		stop := make(chan struct{})
		var wg sync.WaitGroup
		var warm atomic.Bool
		var failed atomic.Int64
		var firstErr atomic.Value
		do := func(class string, f func() error) {
			start := time.Now()
			err := f()
			took := time.Since(start)
			if err != nil {
				failed.Add(1)
				firstErr.CompareAndSwap(nil, class+": "+err.Error())
				return
			}
			if warm.Load() {
				l.add(class, took)
			} else {
				l.add("cold:"+class, took)
			}
		}
		every := func(d time.Duration, f func(r *rand.Rand, n int), seed int64) {
			wg.Add(1)
			go func() {
				defer wg.Done()
				r := rand.New(rand.NewSource(seed))
				for n := 0; ; n++ {
					select {
					case <-stop:
						return
					default:
					}
					f(r, n)
					if d > 0 {
						select {
						case <-stop:
							return
						case <-time.After(d):
						}
					}
				}
			}()
		}
		groups := songs / 10
		// ---- browsing clients ----
		for c := 0; c < clients; c++ {
			every(think, func(r *rand.Rand, _ int) {
				// A request is timed whole: knowing who is asking (see ROXY_MIXED_SIGNIN at
				// the top), then its own questions. Timed apart, the first of the two takes
				// the wait for the connection and the second looks quick.
				do := func(class string, page func() error) {
					do(class, func() error {
						if signInEach {
							d, err := st.GetDeviceByTokenHash(ctx, "hash-of-a-token")
							if err != nil || d == nil {
								return err
							}
							if _, err := st.GetUser(ctx, d.UserID); err != nil {
								return err
							}
							if _, err := st.DB().ExecContext(ctx, `UPDATE devices SET last_seen = ?, last_ip = COALESCE(NULLIF(?, ''), last_ip) WHERE id = ?`, Now(), "192.0.2.1", d.ID); err != nil {
								return err
							}
							if _, err := st.DefaultProfileID(ctx, d.UserID); err != nil {
								return err
							}
						}
						return page()
					})
				}
				scope := "p1"
				if r.Intn(4) == 0 {
					scope = "p2"
				}
				switch x := r.Intn(100); {
				case x < 28: // an album's page
					al := "al" + strconv.Itoa(r.Intn(groups))
					do("album page", func() error {
						if _, err := st.GetMusicAlbum(ctx, scope, al); err != nil {
							return err
						}
						_, _, err := st.ListMusicTracks(ctx, scope, MusicTrackQuery{AlbumID: al, Sort: "album", Limit: 1000})
						return err
					})
				case x < 40: // a page of albums
					do("albums list", func() error {
						_, _, err := st.ListMusicAlbums(ctx, scope, MusicAlbumQuery{Sort: []string{"title", "added", "year"}[r.Intn(3)], Limit: 100, Offset: r.Intn(groups - 100)})
						return err
					})
				case x < 48: // a page of songs (the heavy one)
					do("songs list", func() error {
						_, _, err := st.ListMusicTracks(ctx, scope, MusicTrackQuery{Sort: []string{"title", "added", "plays"}[r.Intn(3)], Limit: 100, Offset: r.Intn(songs - 1000)})
						return err
					})
				case x < 53:
					do("artists list", func() error {
						_, _, err := st.ListMusicArtists(ctx, scope, MusicArtistQuery{Limit: 100, Offset: r.Intn(groups - 100)})
						return err
					})
				case x < 63: // an artist's page
					ar := "ar" + strconv.Itoa(r.Intn(groups))
					do("artist page", func() error {
						if _, err := st.GetMusicArtist(ctx, scope, ar); err != nil {
							return err
						}
						if _, _, err := st.ListMusicTracks(ctx, scope, MusicTrackQuery{ArtistID: ar, Sort: "plays", Limit: 1000}); err != nil {
							return err
						}
						_, _, err := st.ListMusicAlbums(ctx, scope, MusicAlbumQuery{ArtistID: ar, Sort: "year", Limit: 1000})
						return err
					})
				case x < 67:
					do("genres", func() error { _, err := st.ListMusicGenres(ctx); return err })
				case x < 72:
					do("playlists", func() error { _, err := st.ListMusicPlaylists(ctx, scope); return err })
				case x < 77:
					do("playlist page", func() error {
						_, err := st.MusicPlaylistPage(ctx, "p1", "pl"+strconv.Itoa(r.Intn(10)), 100, r.Intn(1900))
						return err
					})
				case x < 82:
					do("counters", func() error {
						if _, _, err := st.MusicVersions(ctx); err != nil {
							return err
						}
						_, err := st.MusicMarksVersion(ctx, scope)
						return err
					})
				case x < 88: // a series' page: its seasons and episodes, with what was watched
					show := series[r.Intn(len(series))]
					do("series page", func() error {
						if _, err := st.GetItem(ctx, show); err != nil {
							return err
						}
						items, _, err := st.ListItems(ctx, ItemQuery{ParentID: show, Recursive: true, SortBy: "index"})
						if err != nil {
							return err
						}
						guids := make([]string, len(items))
						for i := range items {
							guids[i] = items[i].GUID
						}
						_, err = st.UserDataForItems(ctx, scope, guids)
						return err
					})
				case x < 94: // a page of films
					do("films list", func() error {
						_, _, err := st.ListItems(ctx, ItemQuery{LibraryID: lib.ID, Types: []model.ItemType{model.TypeMovie}, SortBy: "title", Limit: 50, Offset: r.Intn(350)})
						return err
					})
				default: // the home page's "continue watching"
					do("continue", func() error { _, err := st.ContinueItems(ctx, scope, 20); return err })
				}
			}, int64(1000+c))
		}
		// ---- writers ----
		// Two players say where they are (a video's place; a song counted).
		for w := 0; w < 2; w++ {
			every(250*time.Millisecond, func(r *rand.Rand, n int) {
				if n%2 == 0 {
					ep := episodes[r.Intn(len(episodes))]
					do("w progress", func() error { return st.SetProgress(ctx, "p1", "g:"+ep, int64(r.Intn(1200000)), nil, nil) })
				} else {
					id := ids[r.Intn(len(ids))]
					do("w listen", func() error {
						_, err := st.RecordMusicPlay(ctx, "p1", id, time.Now(), time.Now().UnixMilli())
						return err
					})
				}
			}, int64(2000+w))
		}
		every(500*time.Millisecond, func(r *rand.Rand, n int) {
			id := ids[r.Intn(len(ids))]
			do("w favourite", func() error { return st.SetMusicFavorite(ctx, "p1", "track", id, n%2 == 0) })
		}, 3000)
		// A scan saving the songs it reads, some two hundred a second, and bringing the
		// albums and artists in line every five seconds.
		artist := MusicArtistRow{ID: "scan-artist", Key: "scan artist", Name: "Scan Artist", SortName: "scan artist"}
		every(5*time.Millisecond, func(r *rand.Rand, n int) {
			id := "new-" + strconv.Itoa(n)
			album := &MusicAlbumRow{ID: "scan-album-" + strconv.Itoa(n/12), Key: "scan artist\x1falbum " + strconv.Itoa(n/12), Title: "Scan " + strconv.Itoa(n/12), SortTitle: "scan " + strconv.Itoa(n/12), Artist: artist}
			row := MusicTrackRow{ID: id, FolderID: 1, Path: "/m/new/" + id + ".mp3", Size: int64(1000 + n), Mtime: 1, Identity: "i-" + id, Title: "New " + id, SortTitle: "new " + id,
				Artist: "Scan Artist", Credits: []MusicArtistRow{artist}, Album: album, Genres: []string{"Rock"}, DurationMs: 200000, Search: "new " + id}
			do("w scan save", func() error { return st.SaveMusicTrack(ctx, &row) })
		}, 4000)
		every(5*time.Second, func(r *rand.Rand, n int) {
			if n == 0 {
				return
			}
			do("w catalog", func() error { return st.RefreshMusicCatalog(ctx, 1, map[string]string{}, map[string]string{}) })
		}, 5000)
		// A loudness pass: a song measured every tenth of a second.
		every(100*time.Millisecond, func(r *rand.Rand, n int) {
			id := ids[r.Intn(len(ids))]
			do("w loudness", func() error { return st.SetMusicLoudness(ctx, id, 1, -9.5, -0.5, []byte{1, 2, 3}, 200000) })
		}, 6000)

		// The log beside the database: how large it gets.
		var walMax atomic.Int64
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stop:
					return
				case <-time.After(100 * time.Millisecond):
					fi, err := os.Stat(path + "-wal")
					if err != nil {
						continue
					}
					if fi.Size() > walMax.Load() {
						walMax.Store(fi.Size())
					}
				}
			}
		}()

		time.Sleep(2 * time.Second)
		warm.Store(true)
		st.watch.Reset()
		began := time.Now()
		time.Sleep(time.Duration(seconds) * time.Second)
		close(stop)
		wg.Wait()
		ran := time.Since(began)
		var ru1 syscall.Rusage
		syscall.Getrusage(syscall.RUSAGE_SELF, &ru1)
		cpu := time.Duration(ru1.Utime.Nano()+ru1.Stime.Nano()-ru0.Utime.Nano()-ru0.Stime.Nano()) * time.Nanosecond
		var m runtime.MemStats
		runtime.ReadMemStats(&m)
		rss := 0
		if b, err := os.ReadFile("/proc/self/statm"); err == nil {
			if f := strings.Fields(string(b)); len(f) > 1 {
				pages, _ := strconv.Atoi(f[1])
				rss = pages * os.Getpagesize() >> 20
			}
		}
		pool := st.db.Stats()
		seen := st.watch.Snapshot()
		rd := st.readersInfo()

		classes := make([]string, 0, len(l.d))
		for c := range l.d {
			classes = append(classes, c)
		}
		sort.Strings(classes)
		var reads, writes []time.Duration
		t.Logf("===== clients=%d think=%v  sign-in at each request=%v  %ds =====", clients, think, signInEach, seconds)
		t.Logf("%-18s %7s %8s %8s %8s %8s %8s", "what", "n", "p50 ms", "p95 ms", "p99 ms", "max ms", "per s")
		for _, c := range classes {
			d := l.d[c]
			sort.Slice(d, func(i, j int) bool { return d[i] < d[j] })
			if !strings.HasPrefix(c, "cold:") {
				if strings.HasPrefix(c, "w ") {
					writes = append(writes, d...)
				} else {
					reads = append(reads, d...)
				}
			}
			t.Logf("%-18s %7d %s %s %s %s %8.1f", c, len(d), ms(pct(d, 0.50)), ms(pct(d, 0.95)), ms(pct(d, 0.99)), ms(d[len(d)-1]), float64(len(d))/ran.Seconds())
		}
		for name, d := range map[string][]time.Duration{"ALL READS": reads, "ALL WRITES": writes} {
			sort.Slice(d, func(i, j int) bool { return d[i] < d[j] })
			if len(d) > 0 {
				t.Logf("%-18s %7d %s %s %s %s %8.1f", name, len(d), ms(pct(d, 0.50)), ms(pct(d, 0.95)), ms(pct(d, 0.99)), ms(d[len(d)-1]), float64(len(d))/ran.Seconds())
			}
		}
		t.Logf("errors %d (%v); cpu %.1fs over %.1fs; heap in use %d MB; rss %d MB; wal max %d MB", failed.Load(), firstErr.Load(), cpu.Seconds(), ran.Seconds()+2, m.HeapInuse>>20, rss, walMax.Load()>>20)
		t.Logf("the connection: %d waits, %v waited in all; %d statements, %d failed; %d transactions, the longest open %v",
			pool.WaitCount, pool.WaitDuration.Round(time.Millisecond), seen.Statements, seen.Errors, seen.Tx, seen.TxMax.Round(time.Millisecond))
		if rd.Readers > 0 {
			t.Logf("the %d read-only connections: %d waits, %v waited in all; the log emptied %d times (given up %d), last at %d MB with reads held %v",
				rd.Readers, rd.Waits, rd.Waited.Round(time.Millisecond), rd.Emptied, rd.GaveUp, rd.LastBytes>>20, rd.LastPaused.Round(time.Millisecond))
		}
		for i, s := range seen.Stats {
			if i == 8 {
				break
			}
			t.Logf("  %9.1f ms in all, %6d runs, slowest %7.1f ms  %s", float64(s.Total.Microseconds())/1000, s.Count, float64(s.Max.Microseconds())/1000, OneLine(s.Text, 110))
		}
		if err := st.Close(); err != nil {
			t.Fatal(err)
		}
		if fi, err := os.Stat(path + "-wal"); err == nil {
			t.Logf("wal after close: %d bytes", fi.Size())
		}
	}
}
