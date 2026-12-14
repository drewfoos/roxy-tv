package store

import (
	"context"
	"fmt"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// What the server's small questions and saves cost, one at a time, in a library of 5,000
// songs and a few hundred items: the figures a change to the database layer is held
// against (docs/DATABASE.md, "Measuring").
//
//	go test ./internal/store -run XXX -bench PointReadsAndSaves -benchmem -count 5
func BenchmarkPointReadsAndSaves(b *testing.B) {
	st, err := Open(b.TempDir() + "/p.db")
	if err != nil {
		b.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	bigMusicInto(b, st, ctx, 5000, 0, 0)
	lib := &model.Library{Name: "TV", Kind: "series", Root: b.TempDir()}
	if err := st.CreateLibrary(ctx, lib); err != nil {
		b.Fatal(err)
	}
	for i := 0; i < 300; i++ {
		it := &model.Item{ID: fmt.Sprintf("m%d", i), GUID: fmt.Sprintf("g:m%d", i), LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film",
			ProviderIDs: map[string]string{"tmdb": fmt.Sprint(i), "imdb": fmt.Sprintf("tt%d", i)}}
		if err := st.UpsertItem(ctx, it); err != nil {
			b.Fatal(err)
		}
	}
	artist := MusicArtistRow{ID: "bench-artist", Key: "bench artist", Name: "Bench Artist", SortName: "bench artist"}
	song := func(i int) *MusicTrackRow {
		id := fmt.Sprintf("bench-%d", i)
		return &MusicTrackRow{ID: id, FolderID: 1, Path: "/m/bench/" + id + ".mp3", Size: 1000, Mtime: 1, Identity: "i-" + id, Title: "Bench " + id, SortTitle: "bench " + id,
			Artist: "Bench Artist", Credits: []MusicArtistRow{artist}, Genres: []string{"Rock"}, DurationMs: 200000, Search: "bench " + id,
			Album: &MusicAlbumRow{ID: "bench-album", Key: "bench artist\x1fbench", Title: "Bench", SortTitle: "bench", Artist: artist}}
	}
	// Warmed: each is run a few times first, as a server that has been up a minute has.
	warm := func(f func(i int) error) {
		for i := 0; i < 4; i++ {
			if err := f(-1 - i); err != nil {
				b.Fatal(err)
			}
		}
		if st.stmts != nil {
			st.stmts.settled(ctx)
		}
	}
	for _, c := range []struct {
		name string
		f    func(i int) error
	}{
		{"one song", func(int) error { _, err := st.GetMusicTrack(ctx, "p1", "t7"); return err }},
		{"one album", func(int) error { _, err := st.GetMusicAlbum(ctx, "p1", "al7"); return err }},
		{"one artist", func(int) error { _, err := st.GetMusicArtist(ctx, "p1", "ar7"); return err }},
		{"an album's songs", func(int) error {
			_, _, err := st.ListMusicTracks(ctx, "p1", MusicTrackQuery{AlbumID: "al7", Sort: "album", Limit: 100})
			return err
		}},
		{"the counters", func(int) error { _, _, err := st.MusicVersions(ctx); return err }},
		{"one item", func(int) error { _, err := st.GetItem(ctx, "m7"); return err }},
		{"a setting", func(int) error { var v string; _, err := st.GetSetting(ctx, "server.name", &v); return err }},
		{"a listen counted", func(int) error { return st.SetProgress(ctx, "p1", "g:m7", 1000, nil, nil) }},
		{"a song saved again", func(int) error { return st.SaveMusicTrack(ctx, song(0)) }},
		{"a new song saved", func(i int) error { return st.SaveMusicTrack(ctx, song(i+10)) }},
		{"an item saved again", func(int) error {
			return st.UpsertItem(ctx, &model.Item{ID: "m7", GUID: "g:m7", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film", ProviderIDs: map[string]string{"tmdb": "7", "imdb": "tt7"}})
		}},
	} {
		warm(c.f)
		b.Run(c.name, func(b *testing.B) {
			b.ReportAllocs()
			for i := 0; i < b.N; i++ {
				if err := c.f(i); err != nil {
					b.Fatal(err)
				}
			}
		})
	}
}
