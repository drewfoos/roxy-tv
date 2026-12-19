package music

import (
	"reflect"
	"testing"
)

// A bare "/" stands between artists only after the artist the file's own album-artist
// tag names: Joost's songs credited only to "Joost/bbno$" were missing from his page,
// and "AC/DC" (in a folder a download tool cut at the slash: "AC") must stay one.
func TestASlashAfterTheAlbumArtistSeparates(t *testing.T) {
	for _, c := range []struct {
		artist, albumArtist, folder string
		want                        []string
	}{
		{"Joost/bbno$", "Joost", "Joost", []string{"Joost", "bbno$"}},
		{"Joost/Donnie/Tice", "Joost", "Joost", []string{"Joost", "Donnie", "Tice"}},
		{"joost/Daan Koens", "Joost", "", []string{"joost", "Daan Koens"}},
		{"AC/DC", "", "AC", []string{"AC/DC"}},
		{"AC/DC", "AC/DC", "AC", []string{"AC/DC"}},
		{"HUNTR/X, EJAE", "", "HUNTR", []string{"HUNTR/X", "EJAE"}},
		{"K/DA, Madison Beer", "", "K", []string{"K/DA", "Madison Beer"}},
		// Never by a folder's name alone.
		{"Joost/bbno$", "", "Joost", []string{"Joost/bbno$"}},
		{"Joost/bbno$", "Various Artists", "Joost", []string{"Joost/bbno$"}},
	} {
		r := read{file: diskFile{path: "/m/" + c.folder + "/x.mp3", top: c.folder},
			info: &FileInfo{Title: "Song", Artist: c.artist, AlbumArtist: c.albumArtist, Album: "Album"}}
		row := buildRow(1, r, func(string) bool { return false })
		var got []string
		for _, a := range row.Credits {
			got = append(got, a.Name)
		}
		if !reflect.DeepEqual(got, c.want) {
			t.Errorf("%q (album artist %q, folder %q): credits %q, want %q", c.artist, c.albumArtist, c.folder, got, c.want)
		}
		if row.Artist != c.artist {
			t.Errorf("%q: the artist tag is kept as written, got %q", c.artist, row.Artist)
		}
	}
}
