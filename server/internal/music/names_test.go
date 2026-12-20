package music

import (
	"reflect"
	"testing"
)

func TestFold(t *testing.T) {
	for in, want := range map[string]string{
		"Fryslân":            "fryslan",
		"FRYSLAN":            "fryslan",
		"Beyoncé":            "beyonce",
		"Beyoncé":           "beyonce", // the accent as its own character
		"AC/DC":              "ac dc",
		"  The   Beatles  ":  "the beatles",
		"Tyler, The Creator": "tyler the creator",
		"Sigur Rós":          "sigur ros",
		"Motörhead":          "motorhead",
		"Straße":             "strasse",
		"!!!":                "!!!",
		"宇多田ヒカル":             "宇多田ヒカル",
		"":                   "",
	} {
		if got := Fold(in); got != want {
			t.Errorf("Fold(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestSortName(t *testing.T) {
	for in, want := range map[string]string{
		"The Beatles":         "beatles",
		"A Perfect Circle":    "perfect circle",
		"the  national":       "national",
		"The":                 "the", // nothing left without it
		"Theory of a Deadman": "theory of a deadman",
		// An article only before a space as written: "a-ha" is not "ha" under H.
		"a-ha":        "a ha",
		"A.R. Rahman": "a r rahman",
		"A.B.C-Z":     "a b c z",
		"The-Dream":   "the dream",
		"Ōkami":       "okami",
		"Vol. 2":      "vol 0000000002",
		"The 1975":    "0000001975",
	} {
		if got := SortName(in); got != want {
			t.Errorf("SortName(%q) = %q, want %q", in, got, want)
		}
	}
	// Numbers go by their size, and accented first letters with their letter.
	for _, pair := range [][2]string{{"Vol. 2", "Vol. 10"}, {"Part 9: X", "Part 10: Y"}, {"Ōkami", "Pokémon"}, {"Ōkami Den", "Zelda"}} {
		if a, b := SortName(pair[0]), SortName(pair[1]); a >= b {
			t.Errorf("%q (%q) does not come before %q (%q)", pair[0], a, pair[1], b)
		}
	}
}

// The same artist has the same id however the name is cased or accented.
func TestArtistIDFollowsTheName(t *testing.T) {
	if ArtistID("Bring Me the Horizon") != ArtistID("BRING ME THE HORIZON") {
		t.Error("case changed the id")
	}
	if ArtistID("Joost") == ArtistID("Joost Klein") {
		t.Error("two names share an id")
	}
}

func TestCredits(t *testing.T) {
	// The library's artist folders, folded.
	folders := map[string]bool{
		"joost": true, "bring me the horizon": true, "the beatles": true, "ajr": true,
		"arcane": true, "dua lipa": true, "b o b": true, "24kgoldn": true,
	}
	known := func(f string) bool { return folders[f] }
	for _, c := range []struct {
		tag, hint string
		want      []string
	}{
		// Forms found in a real library.
		{"24kGoldn, iann dior", "24kGoldn", []string{"24kGoldn", "iann dior"}},
		{"AJR, Steve Aoki", "AJR", []string{"AJR", "Steve Aoki"}},
		{"Joost, Otto Waalkes & Ski Aggu", "Joost", []string{"Joost", "Otto Waalkes", "Ski Aggu"}},
		{"Joost, Aldo2Swag & Jungle Bobby", "Joost", []string{"Joost", "Aldo2Swag", "Jungle Bobby"}},
		{"Bring Me the Horizon feat. Amy Lee", "Bring Me the Horizon", []string{"Bring Me the Horizon", "Amy Lee"}},
		{"Bring Me the Horizon with YUNGBLUD", "Bring Me the Horizon", []string{"Bring Me the Horizon", "YUNGBLUD"}},
		{"The Beatles • Billy Preston", "The Beatles", []string{"The Beatles", "Billy Preston"}},
		{"B.o.B, Hayley Williams of Paramore", "B.o.B", []string{"B.o.B", "Hayley Williams of Paramore"}},
		{"Aaron Smith, Krono, Luvli, Krono", "Aaron Smith", []string{"Aaron Smith", "Krono", "Luvli"}},
		// Filed under one of the guests: the folder's artist leads.
		{"Ashnikko, Arcane, League of Legends", "Arcane", []string{"Arcane", "Ashnikko", "League of Legends"}},
		// One artist.
		{"Dua Lipa", "Dua Lipa", []string{"Dua Lipa"}},
		{"Tones and I", "Tones", []string{"Tones and I"}},
		// Names that hold a separator stay whole: by the folder, by the library, by fame.
		{"Tyler, The Creator", "Tyler, The Creator", []string{"Tyler, The Creator"}},
		{"Earth, Wind & Fire", "", []string{"Earth, Wind & Fire"}},
		{"Simon & Garfunkel", "", []string{"Simon & Garfunkel"}},
		{"Hall & Oates", "", []string{"Hall & Oates"}},
		{"Mumford & Sons, Baaba Maal", "", []string{"Mumford & Sons", "Baaba Maal"}},
		{"Dua Lipa, Tyler, The Creator", "Dua Lipa", []string{"Dua Lipa", "Tyler, The Creator"}},
		{"Someone & Someone Else", "", []string{"Someone & Someone Else"}}, // nobody known: left alone
		// An ampersand or "x" between two artists, one of them known.
		{"Joost & Ski Aggu", "Joost", []string{"Joost", "Ski Aggu"}},
		{"Ski Aggu x Joost", "", []string{"Ski Aggu", "Joost"}},
		// Other joins.
		{"A; B;C", "", []string{"A", "B", "C"}},
		{"Artist One / Artist Two", "", []string{"Artist One", "Artist Two"}},
		{"Artist FEAT. Guest", "", []string{"Artist", "Guest"}},
		{"Artist ft. Guest", "", []string{"Artist", "Guest"}},
		{"AC/DC", "", []string{"AC/DC"}}, // no spaces around the slash: one name
		// Names that hold a strong separator, met as guests outside their own folder.
		{"Kairon; IRSE!", "", []string{"Kairon; IRSE!"}},
		{"Someone feat. Kairon; IRSE!", "", []string{"Someone", "Kairon; IRSE!"}},
		{"LOONA / ODD EYE CIRCLE feat. Guest", "", []string{"LOONA / ODD EYE CIRCLE", "Guest"}},
		{"Guest / LOONA / yyxy", "", []string{"Guest", "LOONA / yyxy"}},
		{"R!N / Gemie, Someone", "", []string{"R!N / Gemie", "Someone"}},
		{"We;Na; Other", "", []string{"We;Na", "Other"}},
		// Brackets inside a name stay; brackets around a whole name go.
		{"Nodoka Toyohama(CV:Maaya Uchida)", "", []string{"Nodoka Toyohama(CV:Maaya Uchida)"}},
		{"Artist feat. (Guest)", "", []string{"Artist", "Guest"}},
		{"", "", []string{UnknownArtist}},
		{"   ", "Joost", []string{UnknownArtist}},
	} {
		if got := Credits(c.tag, c.hint, known); !reflect.DeepEqual(got, c.want) {
			t.Errorf("Credits(%q, folder %q) = %q, want %q", c.tag, c.hint, got, c.want)
		}
	}
}

// Without anything known about the library, only what always separates artists does.
func TestCreditsWithNoLibrary(t *testing.T) {
	if got := Credits("A & B", "", nil); !reflect.DeepEqual(got, []string{"A & B"}) {
		t.Errorf("an ampersand with nobody known split the name: %q", got)
	}
	if got := Credits("A, B", "", nil); !reflect.DeepEqual(got, []string{"A", "B"}) {
		t.Errorf("a comma list was not read: %q", got)
	}
}

// A tag that is a list joined by ";" is shown as names (interop audit MUS-11): ffprobe
// joins a field a file has several of with it ("The Beatles;Billy Preston", a FLAC's two
// ARTIST fields), and so does the file's own tag's list.
func TestASeveralValuedArtistTagIsShownJoined(t *testing.T) {
	known := func(name string) bool { return wholeNames[Fold(name)] }
	for tag, want := range map[string]string{
		"The Beatles;Billy Preston": "The Beatles & Billy Preston",
		"A;B;C":                     "A, B & C",
		"A ; B":                     "A & B",
		"Simon & Garfunkel;Paul":    "Simon & Garfunkel; Paul",
		"We;Na":                     "We;Na", // a name that holds one
		"Kairon; IRSE!":             "Kairon; IRSE!",
		"We;Na;Guest":               "We;Na & Guest",
		"A feat. B":                 "A feat. B",
		"Solo;":                     "Solo;",
	} {
		if got := shownArtist(tag, known); got != want {
			t.Errorf("%q shown as %q, want %q", tag, got, want)
		}
		if Fold(shownArtist(tag, known)) != Fold(tag) {
			t.Errorf("%q: what it is matched by moved", tag)
		}
	}
	// Through the scan: the song is shown so, and is the same song with the same credits.
	l := newTestLib(t)
	l.put("The Beatles/1967-1970/Get Back.flac", song{codec: "flac", tags: tags("title", "Get Back", "artist", "The Beatles;Billy Preston", "album_artist", "The Beatles", "album", "1967-1970")})
	l.scan(false)
	tr := l.track("Get Back")
	if tr.Artist != "The Beatles & Billy Preston" {
		t.Errorf("shown as %q", tr.Artist)
	}
	var identity string
	if err := l.st.DB().QueryRowContext(l.ctx, `SELECT identity FROM music_tracks WHERE id = ?`, tr.ID).Scan(&identity); err != nil {
		t.Fatal(err)
	}
	if identity != Identity("The Beatles", "Get Back") || len(tr.Artists) != 2 || tr.Artists[0].Name != "The Beatles" || tr.Artists[1].Name != "Billy Preston" {
		t.Errorf("identity %q, credits %+v", identity, tr.Artists)
	}
	// An ID3v2.4 artist tag of two values, in the duo's folder (whose name, folded, is
	// the two names folded: the list is shown as its values, not as one name).
	tag := id3Tag(4, id3Frame(4, "TIT2", id3Text("Again")), id3Frame(4, "TPE1", id3Text("Kestrel", "Marlowe")))
	l.put("Kestrel & Marlowe/Together Again/01 Again.mp3", song{tags: tags("title", "Again", "artist", "Kestrel;"), contents: string(tag) + "audio"})
	l.scan(false)
	if tr := l.track("Again"); tr.Artist != "Kestrel & Marlowe" || len(tr.Artists) != 2 {
		t.Errorf("a list of two values: shown as %q, credits %+v", tr.Artist, tr.Artists)
	}
	// Joined by ffprobe (a FLAC's two ARTIST and two ALBUMARTIST fields), in the duo's
	// folder: kept as one name, as the folder says, and shown as the two.
	l.put("Kestrel & Marlowe/Together/01 Together.flac", song{codec: "flac", tags: tags("title", "Together", "artist", "Kestrel;Marlowe", "album_artist", "Kestrel;Marlowe", "album", "Together")})
	l.put("Kestrel & Marlowe/Together/02 Apart.flac", song{codec: "flac", tags: tags("title", "Apart", "artist", "Kestrel;Marlowe", "album_artist", "Kestrel;Marlowe", "album", "Together")})
	l.scan(false)
	if tr := l.track("Together"); tr.Artist != "Kestrel & Marlowe" {
		t.Errorf("a joined list in the duo's folder: shown as %q", tr.Artist)
	}
	if a := l.album("Together"); a.Artist != "Kestrel & Marlowe" || a.ArtistID != ArtistID("Kestrel & Marlowe") {
		t.Errorf("the album's artist: %q (%s)", a.Artist, a.ArtistID)
	}
}
