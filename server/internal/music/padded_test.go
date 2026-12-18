package music

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"image"
	"image/color"
	"image/png"
	"os"
	"path/filepath"
	"testing"

	"github.com/roxy-media/roxy/server/internal/imaging"
)

// A square cover set in the middle of a wider picture, a flat colour down each side (a
// YouTube song's thumbnail), is kept as the square; any other picture as it is.

var bar = color.RGBA{90, 20, 40, 255}

// paddedPicture is a 160 x 90 PNG: a 90 x 90 cover of stripes (a new colour every 10
// columns, so where it was cut can be told) between bars of left and right.
func paddedPicture(t *testing.T, left, right color.RGBA) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, 160, 90))
	for y := 0; y < 90; y++ {
		for x := 0; x < 160; x++ {
			switch {
			case x < 35:
				img.Set(x, y, left)
			case x >= 125:
				img.Set(x, y, right)
			default:
				img.Set(x, y, stripe(x-35))
			}
		}
	}
	return pngOf(t, img)
}

func stripe(x int) color.RGBA {
	return color.RGBA{uint8(20 + x/10*25), uint8(230 - x/10*20), uint8(40 + (x/10%2)*150), 255}
}

func pngOf(t testing.TB, img image.Image) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestAPaddedCoverIsKeptAsItsSquare(t *testing.T) {
	sq, ok := squareOfPadded(paddedPicture(t, bar, bar))
	if !ok {
		t.Fatal("a cover between two flat bars of one colour is not taken for a padded square")
	}
	img, _, err := imaging.Decode(sq)
	if err != nil {
		t.Fatal(err)
	}
	if b := img.Bounds(); b.Dx() != 90 || b.Dy() != 90 {
		t.Fatalf("the square is %dx%d, not 90x90", b.Dx(), b.Dy())
	}
	// Cut where the cover is: its first and last columns are the cover's, not the bars'.
	for _, x := range []int{2, 45, 87} {
		got := color.RGBAModel.Convert(img.At(x, 45)).(color.RGBA)
		want := stripe(x)
		if !nearRGBA(got, want, 24) {
			t.Errorf("column %d of the square is %v, the cover's is %v", x, got, want)
		}
	}
}

func nearRGBA(a, b color.RGBA, d int) bool {
	diff := func(x, y uint8) int {
		if x > y {
			return int(x - y)
		}
		return int(y - x)
	}
	return diff(a.R, b.R) <= d && diff(a.G, b.G) <= d && diff(a.B, b.B) <= d
}

func TestPicturesThatAreNotPaddedCoversAreLeftAsTheyAre(t *testing.T) {
	noisy := image.NewRGBA(image.Rect(0, 0, 160, 90)) // a wide picture of its own: nothing flat in it
	for y := 0; y < 90; y++ {
		for x := 0; x < 160; x++ {
			noisy.Set(x, y, color.RGBA{uint8(x * 7 % 256), uint8(y * 13 % 256), uint8((x * y) % 256), 255})
		}
	}
	square := image.NewRGBA(image.Rect(0, 0, 90, 90))
	tall := image.NewRGBA(image.Rect(0, 0, 90, 160))
	narrow := image.NewRGBA(image.Rect(0, 0, 96, 90)) // wider by too little to be bars
	for name, data := range map[string][]byte{
		"a wide picture":           pngOf(t, noisy),
		"bars of two colours":      paddedPicture(t, bar, color.RGBA{20, 90, 200, 255}),
		"a square":                 pngOf(t, square),
		"a tall picture":           pngOf(t, tall),
		"a little wider than tall": pngOf(t, narrow),
		"no picture":               []byte("not a picture"),
	} {
		if _, ok := squareOfPadded(data); ok {
			t.Errorf("%s is taken for a padded square", name)
		}
	}
}

func TestTheStoreKeepsAPaddedCoverAsItsSquare(t *testing.T) {
	a := newArtStore(t)
	padded := paddedPicture(t, bar, bar)
	hash, err := a.Put(padded)
	if err != nil {
		t.Fatal(err)
	}
	kept, err := os.ReadFile(a.Path(hash))
	if err != nil {
		t.Fatal(err)
	}
	cfg, _, err := imaging.CheckConfig(kept)
	if err != nil || cfg.Width != 90 || cfg.Height != 90 {
		t.Fatalf("kept %dx%d (%v), not the 90x90 square", cfg.Width, cfg.Height, err)
	}
	if sum := sha256.Sum256(kept); hex.EncodeToString(sum[:20]) != hash {
		t.Errorf("the hash is not the square's")
	}
	// The same picture again (each song of an album carries it) is the same square.
	if again, _ := a.Put(padded); again != hash {
		t.Errorf("the same padded picture kept twice under two names")
	}
}

// A library read before padded covers were kept as squares: its songs, which have not
// changed, are not read again by themselves, and would keep the padded picture for good.
// They are read again once, and then show the square; their album too.
func TestSongsKeptWithAPaddedCoverAreReadAgainForTheSquare(t *testing.T) {
	l := newTestLib(t)
	padded := paddedPicture(t, bar, bar)
	l.put("A/Album/1.mp3", song{tags: tags("title", "One", "artist", "A", "album", "Album"), picture: padded})
	l.put("A/Album/2.mp3", song{tags: tags("title", "Two", "artist", "A", "album", "Album"), picture: padded})
	l.put("A/Album/3.mp3", song{tags: tags("title", "Three", "artist", "A", "album", "Album"), picture: testPicture(t, 70)})
	l.scan(false)
	square, other := l.track("One").Art, l.track("Three").Art
	// As a server kept it before: the padded picture itself, under the hash of its bytes.
	sum := sha256.Sum256(padded)
	old := hex.EncodeToString(sum[:20])
	path := l.svc.Art().Path(old)
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, padded, 0o644); err != nil {
		t.Fatal(err)
	}
	for _, q := range []string{`UPDATE music_tracks SET art = ? WHERE art = ?`, `UPDATE music_albums SET art = ? WHERE art = ?`} {
		if _, err := l.st.DB().ExecContext(l.ctx, q, old, square); err != nil {
			t.Fatal(err)
		}
	}
	if l.track("One").Art != old || l.album("Album").Art != old {
		t.Fatal("the library does not begin as it was kept before")
	}
	// Started again (nothing remembered), with the padded picture still in the store.
	l.svc = New(l.st, l.svc.ff, l.svc.Art().Dir())
	calls := l.probeCalls()
	l.scan(false)
	if got := l.track("One").Art; got != square {
		t.Errorf("a song with a padded cover shows %q, not the square %q", got, square)
	}
	if got := l.album("Album").Art; got != square && got != other {
		t.Errorf("the album shows %q", got)
	}
	if l.album("Album").Art == old {
		t.Errorf("the album still shows the padded cover")
	}
	read := calls()
	if read != 2 {
		t.Errorf("%d songs were read again, not the 2 with a padded cover", read)
	}
	for i := 0; i < 3; i++ {
		l.scan(false)
	}
	if calls() != read {
		t.Errorf("songs were read again at later passes too (%d more)", calls()-read)
	}
}

// image160x90 is paddedPicture's picture, for fuzzing seeds (no *testing.T there).
func image160x90() image.Image {
	img := image.NewRGBA(image.Rect(0, 0, 160, 90))
	for y := 0; y < 90; y++ {
		for x := 0; x < 160; x++ {
			switch {
			case x < 35 || x >= 125:
				img.Set(x, y, bar)
			default:
				img.Set(x, y, stripe(x-35))
			}
		}
	}
	return img
}

func decodeConfig(b []byte) (image.Config, error) {
	cfg, _, err := imaging.CheckConfig(b)
	return cfg, err
}
