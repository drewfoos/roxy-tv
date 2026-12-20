package metadata

import (
	"path/filepath"
	"reflect"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// The .nfo forms of the Kodi audit of 2026-12-18 (library finding 5).

// A tvshow.nfo that names its show only by its episode guide (Kodi up to 16 and
// Jellyfin's writer: <id> and the address of TVDB's list; Kodi 20: a JSON object of ids)
// names it: the lookup runs with those ids. Such an .nfo gave no id, and was taken for the
// whole of the show's metadata, with no lookup ever.
func TestOlderNFOFormsNameTheirShow(t *testing.T) {
	for name, c := range map[string]struct {
		body string
		want map[string]string
	}{
		"Kodi 16 / Jellyfin, TVDB": {`<tvshow><title>Breaking Bad</title><id>81189</id><episodeguide><url cache="81189-en.xml">http://thetvdb.com/api/1D62F2F90030C444/series/81189/all/en.zip</url></episodeguide></tvshow>`,
			map[string]string{"tvdb": "81189"}},
		"Kodi 16, TMDB's scraper": {`<tvshow><title>Breaking Bad</title><id>1396</id><episodeguide><url cache="tmdb-1396-en.json">http://api.themoviedb.org/3/tv/1396?api_key=x&amp;language=en</url></episodeguide></tvshow>`,
			map[string]string{"tmdb": "1396"}},
		"Kodi 20 JSON": {`<tvshow><title>Breaking Bad</title><episodeguide>{"tvdb": "81189", "tmdb": "1396", "imdb": "tt0903747"}</episodeguide></tvshow>`,
			map[string]string{"tvdb": "81189", "tmdb": "1396", "imdb": "tt0903747"}},
		"Kodi 20 JSON, escaped, a number": {`<tvshow><title>Breaking Bad</title><episodeguide>{&quot;tvdb&quot;: 81189, &quot;tvmaze&quot;: &quot;169&quot;}</episodeguide></tvshow>`,
			map[string]string{"tvdb": "81189"}},
		"a uniqueid still wins": {`<tvshow><uniqueid type="tvdb">5</uniqueid><episodeguide>{"tvdb": "81189"}</episodeguide></tvshow>`,
			map[string]string{"tvdb": "5"}},
		"an id of no provider's shape": {`<tvshow><episodeguide>{"tvdb": "0", "imdb": "81189"}</episodeguide></tvshow>`,
			map[string]string{}},
		// Jellyfin's series writer (BaseNfoSaver): the IMDb id as <imdb_id>, which was lost
		// (interop audit 2026-12-20, META-4).
		"Jellyfin's series writer": {`<tvshow><title>Jelly Show</title><imdb_id>tt0444444</imdb_id><tmdbid>4444</tmdbid><id>444444</id>
			<episodeguide><url cache="444444.xml">http://www.thetvdb.com/api/1D62F2F90030C444/series/444444/all/en.zip</url></episodeguide></tvshow>`,
			map[string]string{"tvdb": "444444", "tmdb": "4444", "imdb": "tt0444444"}},
	} {
		docs, err := decodeNFO([]byte(c.body))
		if err != nil {
			t.Fatalf("%s: %v", name, err)
		}
		if got := docs[0].ids(model.TypeSeries); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%s: ids %v, want %v", name, got, c.want)
		}
	}

	// And so the show is looked up, with those ids, its .nfo laid over what comes back.
	f := newFixture(t, false)
	show := filepath.Join(f.lib.Root, "Show")
	writeFile(t, filepath.Join(show, "tvshow.nfo"), `<tvshow><title>Breaking Bad</title><id>81189</id><episodeguide><url cache="81189-en.xml">http://thetvdb.com/api/1D62F2F90030C444/series/81189/all/en.zip</url></episodeguide></tvshow>`)
	f.nfoEpisode(filepath.Join(show, "Season 01"), "Show - S01E01.mkv", "e1", 1, 1)
	f.tmdb.result = &Result{Provider: "tmdb", ID: "1396", Title: "Breaking Bad", Overview: "A teacher.", ProviderIDs: map[string]string{"tmdb": "1396", "tvdb": "81189"}}
	if err := f.run(true); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, f.series.ID)
	if f.tmdb.matches != 1 || it.ProviderIDs["tvdb"] != "81189" || it.ProviderIDs["nfo"] != "" || it.Overview != "A teacher." {
		t.Errorf("looked up %d time(s); ids %v, overview %q: want the lookup, tvdb 81189 and no .nfo mark", f.tmdb.matches, it.ProviderIDs, it.Overview)
	}
}

// A provider's address before the XML names an id as one after it does. It was lost.
func TestALinkBeforeTheXML(t *testing.T) {
	for _, c := range []struct {
		body string
		kind model.ItemType
		want map[string]string
	}{
		{"https://www.themoviedb.org/movie/278\n<movie><title>Shawshank</title></movie>", model.TypeMovie, map[string]string{"tmdb": "278"}},
		{"https://www.imdb.com/title/tt0111161/\r\n<?xml version=\"1.0\"?>\r\n<movie><title>Shawshank</title></movie>\r\n", model.TypeMovie, map[string]string{"imdb": "tt0111161"}},
		{"<movie><title>Shawshank</title></movie>\nhttps://www.themoviedb.org/movie/278", model.TypeMovie, map[string]string{"tmdb": "278"}},
		// Still: an address inside the XML is the XML's business.
		{"<movie><title>X</title><trailer>https://www.themoviedb.org/movie/77</trailer></movie>", model.TypeMovie, map[string]string{}},
	} {
		docs, err := decodeNFO([]byte(c.body))
		if err != nil {
			t.Fatalf("%q: %v", c.body, err)
		}
		if docs[0].Title != "Shawshank" && docs[0].Title != "X" {
			t.Errorf("%q: the document was not read: %+v", c.body, docs[0])
		}
		if got := docs[0].ids(c.kind); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%q: ids %v, want %v", c.body, got, c.want)
		}
	}
}

// A release's .nfo is text, not XML: a stray tag in it ("<b>Notes</b>") is no document.
// It was one, with nothing in it: the film was "described" by it (no lookup, nothing
// shown) and the IMDb address in it was lost. An element other than an .nfo's own before
// the document is passed over the same way.
func TestAStrayTagIsNoNFODocument(t *testing.T) {
	docs, err := decodeNFO([]byte(" http://www.imdb.com/title/tt0111161/\r\n <b>Notes</b> enjoy\r\n"))
	if err != nil {
		t.Fatal(err)
	}
	if len(docs) != 1 || docs[0].XMLName.Local != "" || !reflect.DeepEqual(docs[0].ids(model.TypeMovie), map[string]string{"imdb": "tt0111161"}) {
		t.Errorf("a release .nfo with a stray tag: %d document(s), root %q, ids %v; want only its address's id", len(docs), docs[0].XMLName.Local, docs[0].ids(model.TypeMovie))
	}
	docs, err = decodeNFO([]byte("<html><body>nothing</body></html>\n<movie><title>Z</title></movie>"))
	if err != nil {
		t.Fatal(err)
	}
	if len(docs) != 1 || docs[0].Title != "Z" {
		t.Errorf("an element before the document: %d document(s), the first %q; want the film Z", len(docs), docs[0].Title)
	}
	if _, err := decodeNFO([]byte("<b>Notes</b> just words\r\n")); err == nil {
		t.Error("a stray tag and words with no address were read as an .nfo")
	}

	// A film with such an .nfo beside it is looked up by that id, not described by it.
	f := newFixture(t, false)
	if err := f.st.UpsertItem(f.ctx, &model.Item{ID: "film", GUID: "path:movie:film", LibraryID: f.lib.ID, Type: model.TypeMovie, Title: "Film"}); err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join(f.lib.Root, "Film (1994)")
	writeFile(t, filepath.Join(dir, "Film (1994).nfo"), " http://www.imdb.com/title/tt0111161/\r\n <b>Notes</b> enjoy\r\n")
	writeFile(t, filepath.Join(dir, "Film (1994).mkv"), "x")
	if err := f.st.ReplaceSource(f.ctx, &model.MediaSource{ID: "srcf", ItemID: "film", IsPrimary: true, Parts: []model.MediaPart{{ID: "pf", Path: filepath.Join(dir, "Film (1994).mkv")}}}, "{}"); err != nil {
		t.Fatal(err)
	}
	f.tmdb.result = &Result{Provider: "tmdb", ID: "278", Title: "The Shawshank Redemption", ProviderIDs: map[string]string{"tmdb": "278", "imdb": "tt0111161"}}
	if err := f.svc.process(f.ctx, job{itemID: "film", force: true}); err != nil {
		t.Fatal(err)
	}
	it, _ := f.st.GetItem(f.ctx, "film")
	if f.tmdb.matches != 1 || it.Title != "The Shawshank Redemption" || it.ProviderIDs["nfo"] != "" {
		t.Errorf("looked up %d time(s); %q ids %v: want the lookup by the .nfo's address", f.tmdb.matches, it.Title, it.ProviderIDs)
	}
}
