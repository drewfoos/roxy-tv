package metadata

import (
	"fmt"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/roxy-media/roxy/server/internal/store"
)

// The cast and crew of a title its .nfo describes (a home video, a fan edit, a title no
// provider has) are the .nfo's: its actors in their <order>, its directors, its writers
// (Kodi's <credits>, Jellyfin's <writer>). They were never read, and such a title had no
// cast at all (interop audit 2026-12-20, META-2). A title matched by its .nfo's ids keeps
// them too; an .nfo that names nobody, or none, leaves none.
func TestNFOCastIsTheCastOfATitleNoProviderKnows(t *testing.T) {
	f := newFixture(t, false)
	dir := filepath.Join(f.lib.Root, "Home Video (2008)")
	writeFile(t, filepath.Join(dir, "Home Video (2008).nfo"), `<?xml version="1.0" encoding="UTF-8" standalone="yes" ?>
<movie>
  <title>Our Wedding</title>
  <director>Uncle Bob</director>
  <credits>Aunt Sue</credits>
  <writer>Aunt Sue</writer>
  <writer>Cousin Al / Cousin Jo</writer>
  <actor><name>Groom Person</name><role>Groom</role><order>1</order></actor>
  <actor><name>Bride Person</name><role>Bride</role><order>0</order></actor>
  <actor><name>Flower   Girl</name></actor>
  <actor><name> </name><role>Nobody</role></actor>
</movie>`)
	film := f.film("home", filepath.Join(dir, "Home Video (2008).mkv"))
	if handled, err := f.svc.applyLocal(f.ctx, film); err != nil || !handled {
		t.Fatalf("applyLocal: %v %v", handled, err)
	}
	got, err := f.st.ItemPeople(f.ctx, "home")
	if err != nil {
		t.Fatal(err)
	}
	want := []store.ItemPerson{
		{Kind: "actor", Name: "Bride Person", Role: "Bride"},
		{Kind: "actor", Name: "Groom Person", Role: "Groom"},
		{Kind: "actor", Name: "Flower Girl"},
		{Kind: "director", Name: "Uncle Bob"},
		{Kind: "writer", Name: "Aunt Sue"},
		{Kind: "writer", Name: "Cousin Al"},
		{Kind: "writer", Name: "Cousin Jo"},
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("people %+v\nwant %+v", got, want)
	}

	// Matched by its ids: the lookup runs, and the .nfo's people are kept beside it.
	dir2 := filepath.Join(f.lib.Root, "Kodi Full (2001)")
	writeFile(t, filepath.Join(dir2, "movie.nfo"), `<movie><title>Kodi Full</title><uniqueid type="tmdb">11111</uniqueid>
		<director>Director One</director><credits>Writer One</credits><actor><name>Actor One</name><role>Hero</role><order>0</order></actor></movie>`)
	matched := f.film("kodi", filepath.Join(dir2, "Kodi Full (2001).mkv"))
	f.tmdb.result = &Result{Provider: "tmdb", Title: "Kodi Full", ProviderIDs: map[string]string{"tmdb": "11111"}}
	if err := f.svc.process(f.ctx, job{itemID: matched.ID, force: true}); err != nil {
		t.Fatal(err)
	}
	if got, _ := f.st.ItemPeople(f.ctx, "kodi"); len(got) != 3 || got[0].Name != "Actor One" || got[1].Name != "Director One" || got[2].Name != "Writer One" {
		t.Errorf("a matched title's .nfo people: %+v", got)
	}

	// The .nfo names nobody now: nobody.
	writeFile(t, filepath.Join(dir2, "movie.nfo"), `<movie><title>Kodi Full</title><uniqueid type="tmdb">11111</uniqueid></movie>`)
	if err := f.svc.process(f.ctx, job{itemID: matched.ID, force: true}); err != nil {
		t.Fatal(err)
	}
	if got, _ := f.st.ItemPeople(f.ctx, "kodi"); len(got) != 0 {
		t.Errorf("people the .nfo no longer names: %+v", got)
	}
}

// An .nfo comes with whatever a download carries: the people taken from it are bounded
// (200 actors, 50 directors and 50 writers, 256 characters a name or a part).
func TestNFOPeopleAreBounded(t *testing.T) {
	var b strings.Builder
	b.WriteString("<movie>")
	for i := 0; i < 300; i++ {
		fmt.Fprintf(&b, "<actor><name>Actor %d</name><role>%s</role></actor><director>Director %d</director><credits>Writer %d</credits>", i, strings.Repeat("x", 400), i, i)
	}
	fmt.Fprintf(&b, "<director>%s</director></movie>", strings.Repeat("ü", 1000))
	docs, err := decodeNFO([]byte(b.String()))
	if err != nil {
		t.Fatal(err)
	}
	n := map[string]int{}
	for _, p := range docs[0].people() {
		n[p.Kind]++
		if len([]rune(p.Name)) > nfoMaxPersonText || len([]rune(p.Role)) > nfoMaxPersonText {
			t.Fatalf("a name or part of %d characters", max(len([]rune(p.Name)), len([]rune(p.Role))))
		}
	}
	if n["actor"] != nfoMaxActors || n["director"] != nfoMaxCrew || n["writer"] != nfoMaxCrew {
		t.Errorf("kept %v", n)
	}
}
