package listen

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"

	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/store"
)

// What there is to hear: Apple's directory of podcasts (its search and its charts need no
// key) and LibriVox's audiobooks, read by volunteers from books nobody owns any more, as the
// Internet Archive keeps them.

// Places are where those are asked. {} stands for what is asked for.
type Places struct{ Search, Lookup, Charts, BookSearch, Book, BookFile string }

// ThePlaces are the real ones.
var ThePlaces = Places{
	Search:     "https://itunes.apple.com/search?media=podcast&entity=podcast&limit=50&country=US&term={}",
	Lookup:     "https://itunes.apple.com/lookup?entity=podcast&country=US&id={}",
	Charts:     "https://rss.marketingtools.apple.com/api/v2/us/podcasts/top/100/podcasts.json",
	BookSearch: "https://archive.org/advancedsearch.php?fl%5B%5D=identifier&fl%5B%5D=title&fl%5B%5D=creator&fl%5B%5D=language&fl%5B%5D=runtime&sort%5B%5D=downloads+desc&rows=50&output=json&q={}",
	Book:       "https://archive.org/metadata/{}",
	BookFile:   "https://archive.org/download/{}",
}

// FoundShow is a podcast of the directory.
type FoundShow struct {
	Title    string     `json:"title"`
	Author   string     `json:"author,omitempty"`
	Image    string     `json:"image,omitempty"`
	Genre    string     `json:"genre,omitempty"`
	Episodes int        `json:"episodes,omitempty"`
	LatestAt *time.Time `json:"latestAt,omitempty"`
	Feed     string     `json:"feed"`             // to add it by
	ShowID   string     `json:"showId,omitempty"` // when it is here already
}

// FoundBook is an audiobook of LibriVox's.
type FoundBook struct {
	Title    string `json:"title"`
	Author   string `json:"author,omitempty"`
	Image    string `json:"image,omitempty"`
	LengthMs int64  `json:"lengthMs,omitempty"`
	Language string `json:"language,omitempty"`
	Ref      string `json:"ref"` // to add it by
	BookID   string `json:"bookId,omitempty"`
}

// Found is an answer. A half that could not be had is said to be so, and is asked again.
type Found struct {
	Shows      []FoundShow `json:"shows"`
	Books      []FoundBook `json:"books"`
	ShowsError bool        `json:"showsError,omitempty"`
	BooksError bool        `json:"booksError,omitempty"`
}

type finds struct {
	mu    sync.Mutex
	kept  map[string]keptFind
	asked []time.Time // of Apple, lately
}

type keptFind struct {
	at       time.Time
	body     any
	pictures map[string]string
}

func (f *finds) init() { f.kept = map[string]keptFind{} }

const (
	findsKeptFor = 24 * time.Hour
	findWait     = 12 * time.Second
	applesAMin   = 15 // it allows about twenty
)

// errBusy: as much was asked of a directory as it likes in a minute.
var errBusy = errors.New("listen: asked too often")

func at(place, what string) string { return strings.Replace(place, "{}", url.QueryEscape(what), 1) }

// kept answers what was found before, or asks; what was found is kept for a day.
func kept[T any](ctx context.Context, s *Service, key string, ask func(ctx context.Context) (T, map[string]string, error)) (T, error) {
	defer s.turns.take("find " + key)()
	f := &s.finds
	f.mu.Lock()
	had, ok := f.kept[key]
	f.mu.Unlock()
	if !ok || s.Now().Sub(had.at) > findsKeptFor {
		ctx, cancel := context.WithTimeout(ctx, findWait)
		defer cancel()
		body, pictures, err := ask(ctx)
		if err != nil {
			if was, good := had.body.(T); good {
				return was, nil // (yesterday's is better than none)
			}
			var none T
			return none, err
		}
		had = keptFind{s.Now(), body, pictures}
		f.mu.Lock()
		if len(f.kept) > 300 {
			clear(f.kept)
		}
		f.kept[key] = had
		f.mu.Unlock()
	}
	body, _ := had.body.(T)
	return body, s.store.SaveListenPictures(ctx, had.pictures)
}

// Find looks for shows and books by words; without any it answers what is heard most.
func (s *Service) Find(ctx context.Context, words string) (*Found, error) {
	words = oneLine(cutText(words, 200))
	key := strings.ToLower(words)
	var shows []FoundShow
	var books []FoundBook
	var noShows, noBooks error
	done := make(chan struct{})
	safe.Go("podcasts: looking for books", func() {
		defer close(done)
		books, noBooks = kept(ctx, s, "books "+key, func(ctx context.Context) ([]FoundBook, map[string]string, error) { return s.findBooks(ctx, words) })
	})
	shows, noShows = kept(ctx, s, "shows "+key, func(ctx context.Context) ([]FoundShow, map[string]string, error) { return s.findShows(ctx, words) })
	<-done
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	for _, err := range []error{noShows, noBooks} {
		if err != nil {
			slog.Info("podcasts: a directory did not answer", "err", err)
		}
	}
	out := &Found{Shows: append([]FoundShow{}, shows...), Books: append([]FoundBook{}, books...), ShowsError: noShows != nil, BooksError: noBooks != nil}
	feeds, refs := make([]string, len(shows)), make([]string, len(books))
	for i, m := range shows {
		feeds[i] = m.Feed
	}
	for i, m := range books {
		refs[i] = m.Ref
	}
	here, err := s.store.ListenShowsByFeed(ctx, feeds)
	if err != nil {
		return nil, err
	}
	mine, err := s.store.ListenBooksBySource(ctx, refs)
	if err != nil {
		return nil, err
	}
	for i := range out.Shows {
		out.Shows[i].ShowID = here[out.Shows[i].Feed]
	}
	for i := range out.Books {
		out.Books[i].BookID = mine[out.Books[i].Ref]
	}
	return out, nil
}

// ---- Apple ----

func (s *Service) apple(ctx context.Context, address string) ([]byte, error) {
	f := &s.finds
	f.mu.Lock()
	now := s.Now()
	f.asked = slices.DeleteFunc(f.asked, func(t time.Time) bool { return now.Sub(t) > time.Minute })
	if len(f.asked) >= applesAMin {
		f.mu.Unlock()
		return nil, errBusy
	}
	f.asked = append(f.asked, now)
	f.mu.Unlock()
	return s.read(ctx, address, 8<<20)
}

func (s *Service) findShows(ctx context.Context, words string) ([]FoundShow, map[string]string, error) {
	if words != "" {
		data, err := s.apple(ctx, at(s.Places.Search, words))
		if err != nil {
			return nil, nil, err
		}
		return readDirectory(data, nil)
	}
	data, err := s.apple(ctx, s.Places.Charts)
	if err != nil {
		return nil, nil, err
	}
	ids, err := readChart(data)
	if err != nil {
		return nil, nil, err
	}
	if data, err = s.apple(ctx, strings.Replace(s.Places.Lookup, "{}", strings.Join(ids, ","), 1)); err != nil {
		return nil, nil, err
	}
	return readDirectory(data, ids)
}

var errOdd = errors.New("listen: a directory's answer could not be read")

// readChart is the ids of a chart, in its order.
func readChart(data []byte) ([]string, error) {
	var a struct {
		Feed struct {
			Results []struct {
				ID string `json:"id"`
			} `json:"results"`
		} `json:"feed"`
	}
	if err := json.Unmarshal(data, &a); err != nil {
		return nil, errOdd
	}
	var ids []string
	for _, m := range a.Feed.Results {
		if _, err := strconv.ParseInt(m.ID, 10, 64); err == nil && len(ids) < 100 {
			ids = append(ids, m.ID)
		}
	}
	if len(ids) == 0 {
		return nil, errOdd
	}
	return ids, nil
}

// readDirectory reads Apple's answer; order: the ids in the order they are wanted in.
func readDirectory(data []byte, order []string) ([]FoundShow, map[string]string, error) {
	var a struct {
		Results []struct {
			ID      int64     `json:"collectionId"`
			Title   string    `json:"collectionName"`
			Author  string    `json:"artistName"`
			Feed    string    `json:"feedUrl"`
			Picture string    `json:"artworkUrl600"`
			Genre   string    `json:"primaryGenreName"`
			Count   int       `json:"trackCount"`
			Latest  time.Time `json:"releaseDate"`
		} `json:"results"`
	}
	if err := json.Unmarshal(data, &a); err != nil {
		return nil, nil, errOdd
	}
	place := map[string]int{}
	for i, v := range order {
		place[v] = i
	}
	type placed struct {
		FoundShow
		at int
	}
	var all []placed
	pictures, seen := map[string]string{}, map[string]bool{}
	for i, m := range a.Results {
		feed := Address(m.Feed)
		if feed == "" || seen[feed] || oneLine(m.Title) == "" {
			continue // (some of its shows are Apple's own, and have no feed)
		}
		seen[feed] = true
		one := placed{FoundShow{Title: oneLine(m.Title), Author: oneLine(m.Author), Genre: m.Genre, Episodes: m.Count, Feed: feed}, i}
		if p, ok := place[strconv.FormatInt(m.ID, 10)]; ok {
			one.at = p
		}
		if !m.Latest.IsZero() {
			one.LatestAt = &m.Latest
		}
		if pic := resolve(nil, m.Picture); pic != "" {
			one.Image = PictureKey(pic)
			pictures[one.Image] = pic
		}
		all = append(all, one)
	}
	slices.SortStableFunc(all, func(x, y placed) int { return x.at - y.at })
	out := make([]FoundShow, len(all))
	for i, m := range all {
		out[i] = m.FoundShow
	}
	return out, pictures, nil
}

// ---- LibriVox, at the Internet Archive ----

const archivePrefix = "archive:"

// archivePage is where a free book can be read about, and is told of its makers.
const archivePage = "https://archive.org/details/"

var archiveID = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{1,120}$`)

// words1 is a text of the archive's, which it writes as one or as a list of them.
type words1 string

func (w *words1) UnmarshalJSON(b []byte) error {
	var one string
	if json.Unmarshal(b, &one) == nil {
		*w = words1(oneLine(one))
		return nil
	}
	var many []string
	if json.Unmarshal(b, &many) == nil {
		*w = words1(oneLine(strings.Join(many, ", ")))
		return nil
	}
	*w = ""
	return nil
}

func (s *Service) findBooks(ctx context.Context, words string) ([]FoundBook, map[string]string, error) {
	// (Letters and figures alone: the rest is its query language.)
	plain := oneLine(strings.Map(func(r rune) rune {
		if unicode.IsLetter(r) || unicode.IsDigit(r) || unicode.IsMark(r) {
			return unicode.ToLower(r) // ("OR" is a word of that language too)
		}
		return ' '
	}, words))
	if plain == "" && words != "" {
		return nil, nil, nil
	}
	q := "collection:librivoxaudio AND mediatype:audio AND language:(eng OR English)"
	if plain != "" {
		q = "collection:librivoxaudio AND mediatype:audio AND (title:(" + plain + ") OR creator:(" + plain + "))"
	}
	data, err := s.read(ctx, at(s.Places.BookSearch, q), 8<<20)
	if err != nil {
		return nil, nil, err
	}
	return s.readBookSearch(data)
}

func (s *Service) readBookSearch(data []byte) ([]FoundBook, map[string]string, error) {
	var a struct {
		Response struct {
			Docs []struct {
				ID       words1 `json:"identifier"`
				Title    words1 `json:"title"`
				Creator  words1 `json:"creator"`
				Language words1 `json:"language"`
				Runtime  words1 `json:"runtime"`
			} `json:"docs"`
		} `json:"response"`
	}
	if err := json.Unmarshal(data, &a); err != nil {
		return nil, nil, errOdd
	}
	var out []FoundBook
	pictures := map[string]string{}
	for _, d := range a.Response.Docs {
		if !archiveID.MatchString(string(d.ID)) || d.Title == "" {
			continue
		}
		pic := strings.Replace(s.Places.BookFile, "{}", string(d.ID), 1) + "/__ia_thumb.jpg"
		b := FoundBook{Title: bookTitle(string(d.Title), string(d.Creator)), Author: string(d.Creator), Language: languageOf(string(d.Language)), LengthMs: duration(string(d.Runtime)), Ref: archivePrefix + string(d.ID), Image: PictureKey(pic)}
		pictures[b.Image] = pic
		out = append(out, b)
	}
	return out, pictures, nil
}

// languageOf: the archive writes a language's code or its name.
func languageOf(s string) string {
	if strings.EqualFold(s, "English") {
		return "eng"
	}
	return strings.ToLower(s)
}

// ErrNoBook: the archive has no such book, or none that can be played.
var ErrNoBook = errors.New("listen: no such book")

// AddBook makes sure of a book by where Find said it is, and answers its id.
func (s *Service) AddBook(ctx context.Context, ref string) (string, error) {
	name, ok := strings.CutPrefix(ref, archivePrefix)
	if !ok || !archiveID.MatchString(name) {
		return "", ErrNoBook
	}
	defer s.turns.take("book " + ref)()
	here, err := s.store.ListenBooksBySource(ctx, []string{ref})
	if err != nil || here[ref] != "" {
		return here[ref], err
	}
	data, err := s.read(ctx, strings.Replace(s.Places.Book, "{}", name, 1), 32<<20)
	if err != nil {
		return "", err
	}
	b, err := s.readBook(ref, name, data)
	if err != nil {
		return "", err
	}
	return b.Item.ID, s.store.SaveListenBook(ctx, *b)
}

var (
	readBy = regexp.MustCompile(`(?i)\bread (?:in [A-Za-z]+ )?by ([^.;:()<>\n]{3,80})`)
	// (The number in front alone goes: "01 - Introduction", not "Chapter 1".)
	numbered  = regexp.MustCompile(`^(\d{1,3}\s*[-–—:.]\s*|0\d{1,2}\s+|\d{1,3}$)`)
	trackOnly = regexp.MustCompile(`(?i)^(track|file|audio|part)?\s*\d+$`)
)

// bookTitle is a title without its author's name after it, which stands beside it anyway.
func bookTitle(title, author string) string {
	title = oneLine(title)
	if n := len(title) - len(author); author != "" && n > 4 && strings.EqualFold(title[n:], author) {
		if short, ok := strings.CutSuffix(strings.TrimRight(title[:n], " "), " by"); ok {
			return strings.TrimRight(short, " ,;:-")
		}
	}
	return title
}

// partTitle is what the i-th part of a book is called: "Part 3" when all there is is the
// name of a file.
func partTitle(title string, i int) string {
	said := oneLine(strings.ReplaceAll(title, "_", " "))
	said = strings.TrimSpace(numbered.ReplaceAllString(said, ""))
	if said == "" || trackOnly.MatchString(said) || !strings.Contains(strings.TrimSpace(title), " ") && strings.ContainsAny(said[len(said)-1:], "0123456789") {
		return "Part " + strconv.Itoa(i+1)
	}
	return said
}

// soundKinds are the archive's names for what it has of a recording, the best first: what
// was sent in, then what it made of it.
var soundKinds = []string{"128Kbps MP3", "VBR MP3", "64Kbps MP3"}

func (s *Service) readBook(ref, name string, data []byte) (*store.ListenBook, error) {
	type file struct {
		Name   string `json:"name"`
		Format string `json:"format"`
		Length words1 `json:"length"`
		Title  words1 `json:"title"`
		Track  words1 `json:"track"`
		Size   words1 `json:"size"`
	}
	var a struct {
		Metadata struct {
			Title       words1 `json:"title"`
			Creator     words1 `json:"creator"`
			Language    words1 `json:"language"`
			Description words1 `json:"description"`
			Runtime     words1 `json:"runtime"`
		} `json:"metadata"`
		Files []file `json:"files"`
	}
	if err := json.Unmarshal(data, &a); err != nil {
		return nil, errOdd
	}
	kinds := map[string][]file{}
	picture, largest := "", int64(0)
	for _, f := range a.Files {
		size, _ := strconv.ParseInt(string(f.Size), 10, 64)
		switch {
		case slices.Contains(soundKinds, f.Format) && duration(string(f.Length)) > 0:
			kinds[f.Format] = append(kinds[f.Format], f)
		case f.Format == "JPEG" && size > largest && size < pictureMost:
			picture, largest = f.Name, size
		}
	}
	var sound []file
	for _, k := range soundKinds {
		if len(kinds[k]) > len(sound) {
			sound = kinds[k]
		}
	}
	if len(sound) == 0 || len(sound) > 2000 || a.Metadata.Title == "" {
		return nil, ErrNoBook
	}
	track := func(f file) int {
		n, _, _ := strings.Cut(string(f.Track), "/")
		v, err := strconv.Atoi(strings.TrimSpace(n))
		if err != nil {
			return 1 << 30
		}
		return v
	}
	slices.SortStableFunc(sound, func(x, y file) int {
		if d := track(x) - track(y); d != 0 {
			return d
		}
		return natural(x.Name, y.Name)
	})
	base := strings.Replace(s.Places.BookFile, "{}", name, 1) + "/"
	if picture == "" {
		picture = "__ia_thumb.jpg"
	}
	picture = base + (&url.URL{Path: picture}).EscapedPath()
	words := string(a.Metadata.Description)
	b := &store.ListenBook{Source: ref, Description: words, Pictures: map[string]string{PictureKey(picture): picture}}
	b.Item = model.ListenItem{ID: id("b", ref), Title: bookTitle(string(a.Metadata.Title), string(a.Metadata.Creator)), Author: string(a.Metadata.Creator), Language: languageOf(string(a.Metadata.Language)), Image: PictureKey(picture)}
	if m := readBy.FindStringSubmatch(plainOf(words)); m != nil {
		b.Item.Reader = oneLine(m[1])
	}
	for i, f := range sound {
		long := duration(string(f.Length))
		size, _ := strconv.ParseInt(string(f.Size), 10, 64)
		title := partTitle(plainOf(string(f.Title)), i)
		b.Chapters = append(b.Chapters, Chapter{StartMs: b.Item.LengthMs, Title: title})
		b.Files = append(b.Files, model.ListenFile{ID: id("f", b.Item.ID, f.Name), URL: base + (&url.URL{Path: f.Name}).EscapedPath(), LengthMs: long, Size: size, Kind: "audio/mpeg", Title: title})
		b.Item.LengthMs += long
	}
	b.Chapters = TidyChapters(b.Chapters, b.Item.LengthMs)
	return b, nil
}

// natural puts "file2" before "file10".
func natural(a, b string) int {
	for a != "" && b != "" {
		da, db := digits(a), digits(b)
		if da > 0 && db > 0 {
			x, y := strings.TrimLeft(a[:da], "0"), strings.TrimLeft(b[:db], "0")
			if len(x) != len(y) {
				return len(x) - len(y)
			}
			if c := strings.Compare(x, y); c != 0 {
				return c
			}
			a, b = a[da:], b[db:]
			continue
		}
		ra, na := firstLower(a)
		rb, nb := firstLower(b)
		if ra != rb {
			return int(ra) - int(rb)
		}
		a, b = a[na:], b[nb:]
	}
	return len(a) - len(b)
}

func digits(s string) int {
	n := 0
	for n < len(s) && s[n] >= '0' && s[n] <= '9' {
		n++
	}
	return n
}

func firstLower(s string) (rune, int) {
	for _, r := range s {
		return unicode.ToLower(r), max(1, len(string(r)))
	}
	return 0, 0
}
