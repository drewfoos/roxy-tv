package store

import (
	"testing"

	"github.com/roxy-media/roxy/server/internal/model"
)

// A series whose files are gone has no edition: the shelf shows nothing of it, and stands.
func TestReadingOfASeriesWithoutEditions(t *testing.T) {
	l := &MangaShelf{Editions: map[string][]model.MangaEdition{}}
	if e := l.Reading("gone"); e.ID != "" || len(e.Volumes) != 0 {
		t.Errorf("%+v", e)
	}
}
