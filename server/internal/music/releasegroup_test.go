package music

import (
	"sort"
	"testing"
)

// albumsTitled says how many songs each album of that title holds, fewest first.
func (l *testLib) albumsTitled(title string) []int {
	l.t.Helper()
	counts := map[string]int{}
	for _, tr := range l.tracks() {
		if tr.Album == title {
			counts[tr.AlbumID]++
		}
	}
	var out []int
	for _, n := range counts {
		out = append(out, n)
	}
	sort.Ints(out)
	return out
}

func weezer(title, track, rg string) song {
	kv := []string{"title", title, "artist", "Weezer", "album", "Weezer", "album_artist", "Weezer", "track", track}
	if rg != "" {
		kv = append(kv, "MusicBrainz Release Group Id", rg)
	}
	return song{tags: tags(kv...)}
}

// Two albums of one title by one artist (Weezer's "Weezer"s) are two albums when their
// songs carry different MusicBrainz release groups; a song without one beside the songs
// of one of them is on theirs; the releases of one group (a standard and a deluxe
// edition) and songs with no group at all stay one album.
func TestOneTitleTwoReleaseGroupsAreTwoAlbums(t *testing.T) {
	l := newTestLib(t)
	l.put("Weezer/Weezer (1994)/01 My Name Is Jonas.mp3", weezer("My Name Is Jonas", "1", "rg-blue"))
	l.put("Weezer/Weezer (1994)/02 No One Else.mp3", weezer("No One Else", "2", "rg-blue"))
	l.put("Weezer/Weezer (1994)/03 The World Has Turned.mp3", weezer("The World Has Turned", "3", ""))
	l.scan(false)
	if got := l.albumsTitled("Weezer"); len(got) != 1 || got[0] != 3 {
		t.Fatalf("one release group and a song without one: albums of %v songs, want one of 3", got)
	}
	// The other "Weezer" comes in a later pass: the first one's songs, saved as the only
	// "Weezer" there was, are put on an album of their own.
	l.put("Weezer/Weezer (2001)/01 Don't Let Go.mp3", weezer("Don't Let Go", "1", "rg-green"))
	l.put("Weezer/Weezer (2001)/02 Photograph.mp3", weezer("Photograph", "2", ""))
	l.scan(false)
	if got := l.albumsTitled("Weezer"); len(got) != 2 || got[0] != 2 || got[1] != 3 {
		t.Errorf("two release groups: albums of %v songs, want one of 2 and one of 3", got)
	}
	// Read again whole, it stays so.
	l.scan(true)
	if got := l.albumsTitled("Weezer"); len(got) != 2 || got[0] != 2 || got[1] != 3 {
		t.Errorf("read again: albums of %v songs, want one of 2 and one of 3", got)
	}
}

// One album from two places, one with ids and one without (a release from the music
// manager and the same album fetched elsewhere): one album.
func TestAnAlbumWithIdsAndOneWithoutStayOne(t *testing.T) {
	l := newTestLib(t)
	l.put("Panic/Death of a Bachelor/01 Victorious.mp3", song{tags: tags("title", "Victorious", "artist", "Panic", "album", "Death of a Bachelor",
		"album_artist", "Panic", "MusicBrainz Release Group Id", "rg-dob")})
	l.put("YouTube/Panic/LA Devotee.mp3", song{tags: tags("title", "LA Devotee", "artist", "Panic", "album", "Death of a Bachelor", "album_artist", "Panic")})
	l.scan(false)
	if got := l.albumsTitled("Death of a Bachelor"); len(got) != 1 || got[0] != 2 {
		t.Errorf("albums of %v songs, want one of 2", got)
	}
}
