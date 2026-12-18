package trickplay

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

const tonemapxListed = "case \"$*\" in *-filters*) echo ' TSC tonemapx          V->V       SIMD optimized HDR to SDR tonemapping'; exit 0;; esac\n"

// hdrSource gives the service's film a video stream: HDR10 or SDR.
func hdrSource(t *testing.T, s *Service, id string, hdr bool) {
	t.Helper()
	ctx := context.Background()
	src, err := s.store.GetSource(ctx, id)
	if err != nil || src == nil {
		t.Fatal(src, err)
	}
	v := model.MediaStream{Index: 0, Type: model.StreamVideo, Codec: "hevc", ColorTransfer: "bt709", RangeType: model.RangeSDR}
	if hdr {
		v.ColorTransfer, v.RangeType = "smpte2084", model.RangeHDR10
	}
	src.Streams = []model.MediaStream{v}
	if err := s.store.ReplaceSource(ctx, src, "{}"); err != nil {
		t.Fatal(err)
	}
}

// Seek previews of an HDR file are tone-mapped as the file is when converted (they were
// grey and washed out), the keyframe pass and the frames fetched by seeking alike. An SDR
// file's are not.
func TestPreviewsOfHDRAreToneMapped(t *testing.T) {
	for _, hdr := range []bool{true, false} {
		cfg, media := setup(t)
		video := filepath.Join(media, "Film.mkv")
		if err := os.WriteFile(video, []byte("a video"), 0o644); err != nil {
			t.Fatal(err)
		}
		args := filepath.Join(t.TempDir(), "args")
		s, id := service(t, cfg, fakeFFmpeg(t, tonemapxListed+"echo \"$*\" >> '"+args+"'\nexit 1"), video, 30_000)
		hdrSource(t, s, id, hdr)
		_ = s.generate(context.Background(), id)
		tmp := filepath.Join(t.TempDir(), "work")
		if err := os.MkdirAll(filepath.Join(tmp, framesDir), 0o755); err != nil {
			t.Fatal(err)
		}
		s.fillGaps(context.Background(), tmp, video, ToneMapFor(s.ff, mustSource(t, s, id).Streams), []frame{{"x.jpg", 0}}, []int{0, 0, 0}, 10)
		b, _ := os.ReadFile(args)
		runs := strings.Split(strings.TrimSpace(string(b)), "\n")
		if len(runs) < 2 {
			t.Fatalf("hdr %v: ffmpeg ran %q, want the keyframe pass and a frame fetched", hdr, runs)
		}
		for _, run := range runs {
			if got := strings.Contains(run, "tonemapx="); got != hdr {
				t.Errorf("hdr %v: tone-mapped %v in %s", hdr, got, run)
			}
		}
	}
}

func mustSource(t *testing.T, s *Service, id string) *model.MediaSource {
	t.Helper()
	src, err := s.store.GetSource(context.Background(), id)
	if err != nil || src == nil {
		t.Fatal(src, err)
	}
	return src
}

// An HDR file's sheets made before previews were tone-mapped are made again (behind the
// files with none); an SDR file's sheets of this generator stay, and so do an HDR file's
// made tone-mapped.
func TestHDRSheetsMadeBeforeToneMappingAreMadeAgain(t *testing.T) {
	for _, c := range []struct {
		hdr, toneMaps, remade bool
	}{
		{hdr: true, toneMaps: false, remade: true},
		{hdr: false, toneMaps: false, remade: false},
		{hdr: true, toneMaps: true, remade: false},
	} {
		cfg, media := setup(t)
		video := filepath.Join(media, "Film.mkv")
		if err := os.WriteFile(video, []byte("a video"), 0o644); err != nil {
			t.Fatal(err)
		}
		s, id := service(t, cfg, fakeFFmpeg(t, "exit 1"), video, 30_000)
		hdrSource(t, s, id, c.hdr)
		oldManifest(t, cfg, id)
		m := s.Manifest(id)
		m.Version, m.ToneMaps = manifestVersion, c.toneMaps
		b, _ := json.Marshal(m)
		if err := os.WriteFile(s.manifestPath(id), b, 0o644); err != nil {
			t.Fatal(err)
		}
		s.SweepMissing(context.Background())
		if got := len(s.redo) == 1; got != c.remade || len(s.queue) != 0 {
			t.Errorf("%+v: %d to remake, %d with none", c, len(s.redo), len(s.queue))
		}
	}
}
