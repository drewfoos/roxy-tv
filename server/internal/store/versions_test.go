package store

import (
	"context"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Two versions of a film: after ranking, the 2160p one is first and the only primary
// (the apps play the primary); they used to be both primary, in name order (1080p first).
func TestRankVersions(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "M", Kind: model.KindMovies, Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	if err := s.UpsertItem(ctx, &model.Item{ID: "f", GUID: "f", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Film"}); err != nil {
		t.Fatal(err)
	}
	for _, v := range []struct {
		id, name string
		h        int
	}{{"a", "Film - 1080p.mkv", 1080}, {"b", "Film - 2160p.mkv", 2160}} {
		if err := s.ReplaceSource(ctx, &model.MediaSource{ID: v.id, ItemID: "f", Name: v.name, IsPrimary: true,
			Parts:   []model.MediaPart{{ID: "p" + v.id, Path: "/m/" + v.name}},
			Streams: []model.MediaStream{{Index: 0, Type: model.StreamVideo, Codec: "hevc", Height: v.h}}}, "{}"); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.RankVersions(ctx, "f"); err != nil {
		t.Fatal(err)
	}
	srcs, err := s.SourcesForItem(ctx, "f")
	if err != nil {
		t.Fatal(err)
	}
	if len(srcs) != 2 || srcs[0].ID != "b" || !srcs[0].IsPrimary || srcs[1].IsPrimary {
		t.Fatalf("order: %s(%v) %s(%v)", srcs[0].ID, srcs[0].IsPrimary, srcs[1].ID, srcs[1].IsPrimary)
	}
}

// A 3D version ("- 3D_FTAB", "SBS") or one named as a trailer or a sample after the film's
// name ("Film (2019) trailer.mp4", a 2160p one) is never the version that plays while
// another is there: the widest picture played, so the 3D file of the same width as the
// film (its name sorted first) and the 4K trailer were the film's default.
func TestA3DOrTrailerVersionIsNotTheDefault(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	ctx := context.Background()
	lib := &model.Library{Name: "M", Kind: model.KindMovies, Root: t.TempDir()}
	if err := s.CreateLibrary(ctx, lib); err != nil {
		t.Fatal(err)
	}
	type version struct {
		id, name, label string
		w               int
	}
	for film, c := range map[string]struct {
		versions []version
		want     string
	}{
		"3d":      {[]version{{"3d-a", "Awesome 3D Movie (2022) - 3D_FTAB.mp4", "3D_FTAB", 1920}, {"3d-b", "Awesome 3D Movie (2022).mp4", "1080p", 1920}}, "3d-b"},
		"sbs":     {[]version{{"sbs-a", "Film - Half SBS.mkv", "Half SBS", 3840}, {"sbs-b", "Film - 1080p.mkv", "1080p", 1920}}, "sbs-b"},
		"trailer": {[]version{{"tr-a", "Best_Movie_Ever (2019) trailer.mp4", "trailer", 3840}, {"tr-b", "Best_Movie_Ever (2019).mp4", "1080p", 1920}}, "tr-b"},
		"only3d":  {[]version{{"o-a", "Film - 3D.mkv", "3D", 1920}, {"o-b", "Film - 3D 4K.mkv", "3D 4K", 3840}}, "o-b"},
		"plain":   {[]version{{"p-a", "Film - 1080p.mkv", "1080p", 1920}, {"p-b", "Film - 2160p.mkv", "2160p", 3840}}, "p-b"},
	} {
		if err := s.UpsertItem(ctx, &model.Item{ID: film, GUID: film, LibraryID: lib.ID, Type: model.TypeMovie, Title: film}); err != nil {
			t.Fatal(err)
		}
		for _, v := range c.versions {
			if err := s.ReplaceSource(ctx, &model.MediaSource{ID: v.id, ItemID: film, Name: v.name, VersionLabel: v.label, IsPrimary: true,
				Parts:   []model.MediaPart{{ID: "p" + v.id, Path: "/m/" + film + "/" + v.name}},
				Streams: []model.MediaStream{{Index: 0, Type: model.StreamVideo, Codec: "h264", Width: v.w, Height: v.w * 9 / 16}}}, "{}"); err != nil {
				t.Fatal(err)
			}
		}
		if err := s.RankVersions(ctx, film); err != nil {
			t.Fatal(err)
		}
		srcs, err := s.SourcesForItem(ctx, film)
		if err != nil {
			t.Fatal(err)
		}
		if !srcs[0].IsPrimary || srcs[0].ID != c.want || srcs[1].IsPrimary {
			t.Errorf("%s: %s plays (primary %v), want %s", film, srcs[0].ID, srcs[0].IsPrimary, c.want)
		}
	}
}
