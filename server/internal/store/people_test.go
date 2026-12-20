package store

import (
	"reflect"
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A title's people are kept as given, each kind in its order; given again they stay (and
// nothing is written); none clears them; they go with their title.
func TestItemPeople(t *testing.T) {
	s, lib, ctx := openTest(t)
	film := &model.Item{ID: "film", GUID: "g:film", LibraryID: lib.ID, Type: model.TypeMovie, Title: "Our Wedding"}
	if err := s.UpsertItem(ctx, film); err != nil {
		t.Fatal(err)
	}
	people := []ItemPerson{
		{Kind: "writer", Name: "Aunt Sue"},
		{Kind: "actor", Name: "Bride Person", Role: "Bride"},
		{Kind: "director", Name: "Uncle Bob"},
		{Kind: "actor", Name: "Groom Person", Role: "Groom"},
		{Kind: "nobody", Name: "Left out"},
	}
	if err := s.ReplaceItemPeople(ctx, film.ID, people); err != nil {
		t.Fatal(err)
	}
	want := []ItemPerson{
		{Kind: "actor", Name: "Bride Person", Role: "Bride"},
		{Kind: "actor", Name: "Groom Person", Role: "Groom"},
		{Kind: "director", Name: "Uncle Bob"},
		{Kind: "writer", Name: "Aunt Sue"},
	}
	got, err := s.ItemPeople(ctx, film.ID)
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Fatalf("people %+v (%v), want %+v", got, err, want)
	}
	if err := s.ReplaceItemPeople(ctx, film.ID, want); err != nil {
		t.Fatal(err)
	}
	if got, _ := s.ItemPeople(ctx, film.ID); !reflect.DeepEqual(got, want) {
		t.Fatalf("given again: %+v", got)
	}
	if err := s.ReplaceItemPeople(ctx, film.ID, want[:1]); err != nil {
		t.Fatal(err)
	}
	if got, _ := s.ItemPeople(ctx, film.ID); !reflect.DeepEqual(got, want[:1]) {
		t.Fatalf("fewer: %+v", got)
	}
	if err := s.ReplaceItemPeople(ctx, film.ID, want); err != nil {
		t.Fatal(err)
	}
	if err := s.DeleteItem(ctx, film.ID); err != nil {
		t.Fatal(err)
	}
	var n int
	if err := queryRowSQL(ctx, s.db, `SELECT count(*) FROM item_people`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("%d people left after their title went (%v)", n, err)
	}
	if err := s.ReplaceItemPeople(ctx, "nothing", nil); err != nil {
		t.Fatal(err)
	}
}
