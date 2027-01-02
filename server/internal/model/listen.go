package model

import "time"

// Podcasts and audiobooks: docs/api/listen.md.

// ListenShow is a podcast.
type ListenShow struct {
	ID          string     `json:"id"`
	Title       string     `json:"title"`
	Author      string     `json:"author,omitempty"`
	Description string     `json:"-"` // as its feed has it; its page answers it as paragraphs
	Link        string     `json:"link,omitempty"`
	Language    string     `json:"language,omitempty"`
	Image       string     `json:"image,omitempty"` // a key for /v1/listen/art/{key}
	Serial      bool       `json:"serial,omitempty"`
	Episodes    int        `json:"episodes"`
	LatestAt    *time.Time `json:"latestAt,omitempty"`
	Following   bool       `json:"following"`
	New         int        `json:"new,omitempty"` // of the profile's new episodes, those of it
	// Trouble is why its feed could not be read the last time: gone, missing, locked, no_feed,
	// too_large, away; "" when it could.
	Trouble string     `json:"trouble,omitempty"`
	ReadAt  *time.Time `json:"readAt,omitempty"` // when its feed was last read well
}

// ListenItem is one thing to hear: an episode or a book.
type ListenItem struct {
	ID          string       `json:"id"`
	Kind        string       `json:"kind"` // episode, book
	Title       string       `json:"title"`
	ShowID      string       `json:"showId,omitempty"`
	ShowTitle   string       `json:"showTitle,omitempty"`
	Author      string       `json:"author,omitempty"`
	Reader      string       `json:"reader,omitempty"`
	Series      string       `json:"series,omitempty"`
	SeriesPart  string       `json:"seriesPart,omitempty"`
	Year        int          `json:"year,omitempty"`
	Language    string       `json:"language,omitempty"`
	Image       string       `json:"image,omitempty"`
	PublishedAt *time.Time   `json:"publishedAt,omitempty"`
	AddedAt     *time.Time   `json:"addedAt,omitempty"` // a book: when it came
	Season      int          `json:"season,omitempty"`
	Number      string       `json:"number,omitempty"`
	Part        string       `json:"part,omitempty"`     // trailer, bonus; "" for a whole episode
	LengthMs    int64        `json:"lengthMs,omitempty"` // the file's own when the server holds it, else what the feed says
	Measured    bool         `json:"measured,omitempty"` // it is the file's own
	Place       *ListenPlace `json:"place,omitempty"`
}

// ListenPlace is where a profile is in one.
type ListenPlace struct {
	PositionMs int64     `json:"positionMs"`
	OfMs       int64     `json:"ofMs,omitempty"` // how long it was when that was noted
	Finished   bool      `json:"finished,omitempty"`
	HeardAt    time.Time `json:"heardAt"`
}

// ListenFile is one of the files an item is heard from.
type ListenFile struct {
	ID       string `json:"id"` // for /v1/listen/files/{id}
	StartMs  int64  `json:"startMs"`
	LengthMs int64  `json:"lengthMs,omitempty"`
	Kind     string `json:"type,omitempty"`
	Size     int64  `json:"size,omitempty"`
	Title    string `json:"-"`
	BookID   string `json:"-"`
	Path     string `json:"-"`
	URL      string `json:"-"`
	Mtime    int64  `json:"-"`
	// ChaptersURL is where an episode's feed has its chapters, as long as they are not here.
	ChaptersURL string `json:"-"`
}

// ListenChapter begins at StartMs and lasts until the next one.
type ListenChapter struct {
	StartMs int64  `json:"startMs"`
	Title   string `json:"title"`
}

// ListenChoices is how a profile hears a show or a book.
type ListenChoices struct {
	Speed       float64 `json:"speed,omitempty"` // 0: as the rest
	SkipStartMs int64   `json:"skipStartMs,omitempty"`
	SkipEndMs   int64   `json:"skipEndMs,omitempty"`
	OldestFirst *bool   `json:"oldestFirst,omitempty"` // nil: as the show is told
}

// ListenFolder is a folder the server reads audiobooks from.
type ListenFolder struct {
	ID       int64  `json:"id"`
	Root     string `json:"root"`
	Identity string `json:"-"` // which directory that was when books were last read there (rootid.Of)
}
