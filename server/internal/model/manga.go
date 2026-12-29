package model

import "time"

// MangaFolder is a folder the server reads manga from.
type MangaFolder struct {
	ID        int64     `json:"id"`
	Name      string    `json:"name"`
	Root      string    `json:"root"`
	CreatedAt time.Time `json:"createdAt"`
}

// MangaPerson made a series: its author, its artist.
type MangaPerson struct {
	Name string `json:"name"`
	Role string `json:"role,omitempty"`
}

// MangaSeries is a series as lists show it.
type MangaSeries struct {
	ID         string        `json:"id"`
	Title      string        `json:"title"`
	OtherTitle string        `json:"otherTitle,omitempty"`
	Year       int           `json:"year,omitempty"`
	Status     string        `json:"status,omitempty"`
	Score      float64       `json:"score,omitempty"`
	Genres     []string      `json:"genres"`
	Authors    []MangaPerson `json:"authors"`
	Overview   string        `json:"overview,omitempty"`
	Color      string        `json:"color,omitempty"`  // of its cover, "#rrggbb"
	Cover      string        `json:"cover,omitempty"`  // a hash for /v1/manga/art/{hash}
	Banner     string        `json:"banner,omitempty"` // the same
	AniListID  int           `json:"anilistId,omitempty"`
	AddedAt    time.Time     `json:"addedAt"` // when its newest volume came
	Volumes    int           `json:"volumes"` // of the edition that has the most, extras apart
	Read       int           `json:"read"`    // of those, finished by the profile
	Favorite   bool          `json:"favorite"`
	ReadAt     *time.Time    `json:"readAt,omitempty"` // when the profile last read in it
	Anime      []int         `json:"-"`                // AniList ids of the anime made of it
}

// MangaEdition is a series' volumes by one publisher or translator, or its extras.
type MangaEdition struct {
	ID      string        `json:"id"`
	Name    string        `json:"name"`
	Kind    string        `json:"kind"` // main, other, extra
	Volumes []MangaVolume `json:"volumes"`
	// Backs are the sheets with the backs of its volumes, in their order (GET /v1/manga/backs).
	Backs []string `json:"backs,omitempty"`
}

// MangaVolume is one archive of pages.
type MangaVolume struct {
	ID          string         `json:"id"`
	EditionID   string         `json:"editionId"`
	Name        string         `json:"name"` // "Volume 3", "Chapter 12", or its own title
	Title       string         `json:"title,omitempty"`
	Unit        string         `json:"unit,omitempty"` // volume, chapter; "" for an artbook or an extra
	Number      *float64       `json:"number,omitempty"`
	NumberEnd   *float64       `json:"numberEnd,omitempty"`
	ChapterFrom *float64       `json:"chapterFrom,omitempty"`
	ChapterTo   *float64       `json:"chapterTo,omitempty"`
	Pages       int            `json:"pages"`
	Strip       bool           `json:"strip"`
	Cover       string         `json:"cover,omitempty"`
	AddedAt     time.Time      `json:"addedAt"`
	Progress    *MangaProgress `json:"progress,omitempty"`
	Publisher   string         `json:"-"`
	CoverSure   bool           `json:"-"` // the cover is in colour: not a page taken for one
}

// MangaProgress is how far a profile is in a volume.
type MangaProgress struct {
	Page     int       `json:"page"` // from 0
	Finished bool      `json:"finished"`
	ReadAt   time.Time `json:"readAt"`
}

// MangaPage is a page as its archive holds it; the width and height are 0 when the
// server cannot read them (AVIF, a damaged picture).
type MangaPage struct {
	Name   string `json:"n"`
	Bytes  int64  `json:"b"`
	Width  int    `json:"w"`
	Height int    `json:"h"`
}

// MangaChapter is where a chapter begins in a volume.
type MangaChapter struct {
	Page  int    `json:"page"` // from 0
	Name  string `json:"name"`
	Title string `json:"title,omitempty"`
}

// MangaChoices is how a profile reads a series; "" where it has chosen nothing.
type MangaChoices struct {
	Mode      string `json:"mode"`      // single, double, strip
	Direction string `json:"direction"` // rtl, ltr
	Shifted   bool   `json:"shifted"`   // pairs begin one page later
	EditionID string `json:"editionId"`
	Favorite  bool   `json:"favorite"`
}

// MangaContinue is a volume to go on with: the one being read, or the next after it.
type MangaContinue struct {
	Series MangaSeries `json:"series"`
	Volume MangaVolume `json:"volume"`
	Next   bool        `json:"next"` // not begun: the one before it was finished
}

// MangaAnime is a title of the video library made of a manga.
type MangaAnime struct {
	ID    string `json:"id"`
	Type  string `json:"type"` // series, movie
	Title string `json:"title"`
}
