package model

import "testing"

func TestProviderIDValid(t *testing.T) {
	for _, c := range []struct {
		provider, value string
		want            bool
	}{
		{"tmdb", "129", true}, {"tmdb", "0", false}, {"tmdb", "-5", false}, {"tmdb", "12a", false}, {"tmdb", "", false},
		{"tmdb", "nm0000123", false}, {"tmdb", "12345678901", false}, {"tmdb", "007", true},
		{"tvdb", "301311", true}, {"anilist", "21", true}, {"mal", "0000", false},
		{"imdb", "tt0245429", true}, {"imdb", "tt12345678", true}, {"imdb", "tt123", false}, {"imdb", "nm0000123", false},
		{"imdb", "tt0000000", false}, {"imdb", "0245429", false},
		{"nfo", "1", true}, {"nfo", "0", false}, {"other", "", false},
	} {
		if got := ProviderIDValid(c.provider, c.value); got != c.want {
			t.Errorf("ProviderIDValid(%q, %q) = %v, want %v", c.provider, c.value, got, c.want)
		}
	}
}
