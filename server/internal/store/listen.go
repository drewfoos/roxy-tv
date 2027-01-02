package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Podcasts and audiobooks (docs/api/listen.md): what a reading of a feed or of a folder
// writes, and what the clients read.

func timeText(t time.Time) any {
	if t.IsZero() {
		return nil
	}
	return t.UTC().Format(TimeFormat)
}

// ---- a show and its feed ----

// ListenFeed is a show's feed as it was last asked for. URL may hold a key.
type ListenFeed struct {
	ID, URL, ETag, LastModified string
	AskedAt                     time.Time
	Failures                    int
}

const listenFeedColumns SQL = `s.id, s.feed_url, s.etag, s.last_modified, s.asked_at, s.failures`

func scanListenFeed(rows row) (ListenFeed, error) {
	var f ListenFeed
	err := rows.Scan(&f.ID, &f.URL, &f.ETag, &f.LastModified, timeOf(&f.AskedAt), &f.Failures)
	return f, err
}

// ListenFeedOf is one show's feed; nil when there is no such show.
func (s *Store) ListenFeedOf(ctx context.Context, show string) (*ListenFeed, error) {
	f, ok, err := one(ctx, s.db, scanListenFeed, `SELECT `+listenFeedColumns+` FROM podcast_shows s WHERE s.id = ?`, show)
	if err != nil || !ok {
		return nil, err
	}
	return &f, nil
}

// ListenShowsByFeed is the shows at these addresses, now or before they moved, by address.
func (s *Store) ListenShowsByFeed(ctx context.Context, urls []string) (map[string]string, error) {
	out := map[string]string{}
	if len(urls) == 0 {
		return out, nil
	}
	args := make([]any, 0, 2*len(urls))
	for range 2 {
		for _, u := range urls {
			args = append(args, u)
		}
	}
	in := placeholders(len(urls))
	return out, each(ctx, s.db, func(rows row) error {
		var url, id string
		if err := rows.Scan(&url, &id); err != nil {
			return err
		}
		out[url] = id
		return nil
	}, `SELECT feed_url, show_id FROM podcast_former_feeds WHERE feed_url IN (`+in+`) UNION ALL SELECT feed_url, id FROM podcast_shows WHERE feed_url IN (`+in+`)`, args...)
}

// ListenFeedsDue is the feeds of the followed shows whose time has come, the longest
// waiting first.
func (s *Store) ListenFeedsDue(ctx context.Context, now time.Time) ([]ListenFeed, error) {
	return all(ctx, s.db, scanListenFeed, `SELECT `+listenFeedColumns+` FROM podcast_shows s
		WHERE (s.next_at IS NULL OR s.next_at <= ?) AND EXISTS (SELECT 1 FROM podcast_follows f WHERE f.show_id = s.id) ORDER BY s.next_at`, timeText(now))
}

// ListenAsked is what an asking for a feed came to.
type ListenAsked struct {
	At, NextAt         time.Time
	Trouble            string // "" for well
	ETag, LastModified string // kept when it went well
}

func noteListenAsked(ctx context.Context, r runner, show string, a ListenAsked) error {
	if a.Trouble != "" {
		_, err := execSQL(ctx, r, `UPDATE podcast_shows SET asked_at = ?, next_at = ?, trouble = ?, failures = failures + 1 WHERE id = ?`, timeText(a.At), timeText(a.NextAt), a.Trouble, show)
		return err
	}
	_, err := execSQL(ctx, r, `UPDATE podcast_shows SET asked_at = ?, ok_at = ?, next_at = ?, trouble = '', failures = 0, etag = ?, last_modified = ? WHERE id = ?`,
		timeText(a.At), timeText(a.At), timeText(a.NextAt), a.ETag, a.LastModified, show)
	return err
}

// NoteListenAsked keeps the outcome of an asking that brought nothing to write.
func (s *Store) NoteListenAsked(ctx context.Context, show string, a ListenAsked) error {
	return noteListenAsked(ctx, s.db, show, a)
}

// ListenEpisodeMark is what an episode already known is told by.
type ListenEpisodeMark struct {
	ID, GUID, Media, Title, Said string
	PublishedAt                  time.Time
}

// ListenEpisodeMarks is every episode known of a show.
func (s *Store) ListenEpisodeMarks(ctx context.Context, show string) ([]ListenEpisodeMark, error) {
	return all(ctx, s.db, func(rows row) (ListenEpisodeMark, error) {
		var m ListenEpisodeMark
		err := rows.Scan(&m.ID, &m.GUID, &m.Media, &m.Title, &m.Said, timeOf(&m.PublishedAt))
		return m, err
	}, `SELECT id, guid, media_url, title, said, published_at FROM podcast_episodes WHERE show_id = ?`, show)
}

// ListenEpisodeRow is an episode as a feed says it. Notes is deflated.
type ListenEpisodeRow struct {
	ID, GUID, Media, Title, Number, Part, Image, Link, ChaptersURL, Said string
	PublishedAt                                                          time.Time
	Season                                                               int
	FeedMs                                                               int64
	Fresh                                                                bool
	Notes                                                                []byte
	Chapters                                                             []model.ListenChapter
}

// ListenReading is what a feed said that is to be written.
type ListenReading struct {
	Show     model.ListenShow // Following, New and the counts are not read
	FeedURL  string           // where the feed is now
	Also     []string         // other addresses it was come to by
	New      []ListenEpisodeRow
	Changed  []ListenEpisodeRow
	Pictures map[string]string // what each picture's key stands for
	Asked    ListenAsked
}

// SaveListenReading writes a reading of a feed, all of it or none: a show that is new, or
// what has changed of one that is known.
func (s *Store) SaveListenReading(ctx context.Context, r ListenReading) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		now, m := timeText(r.Asked.At), r.Show
		if _, err := execSQL(ctx, tx, `INSERT INTO podcast_shows (id, feed_url, title, author, description, link, language, image, serial, added_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT (id) DO UPDATE SET title = excluded.title, author = excluded.author, description = excluded.description, link = excluded.link, language = excluded.language, image = excluded.image, serial = excluded.serial`,
			m.ID, r.FeedURL, m.Title, m.Author, m.Description, m.Link, m.Language, m.Image, m.Serial, now); err != nil {
			return err
		}
		if err := moveListenFeed(ctx, tx, m.ID, r.FeedURL); err != nil {
			return err
		}
		for _, was := range r.Also {
			if was == r.FeedURL {
				continue
			}
			if _, err := execSQL(ctx, tx, `INSERT INTO podcast_former_feeds (feed_url, show_id) VALUES (?, ?) ON CONFLICT (feed_url) DO NOTHING`, was, m.ID); err != nil {
				return err
			}
		}
		for _, e := range r.New {
			if _, err := execSQL(ctx, tx, `INSERT INTO podcast_episodes (id, show_id, guid, media_url, title, published_at, first_seen, season, number, part, feed_ms, image, link, chapters_url, fresh, said)
				VALUES (?, ?, ?, ?, ?, ?, ?, NULLIF(?, 0), ?, ?, ?, ?, ?, ?, ?, ?)`,
				e.ID, m.ID, e.GUID, e.Media, e.Title, timeText(e.PublishedAt), now, e.Season, e.Number, e.Part, e.FeedMs, e.Image, e.Link, e.ChaptersURL, e.Fresh, e.Said); err != nil {
				return err
			}
		}
		for _, e := range r.Changed {
			if _, err := execSQL(ctx, tx, `UPDATE podcast_episodes SET guid = ?, media_url = ?, title = ?, published_at = ?, season = NULLIF(?, 0), number = ?, part = ?, feed_ms = ?, image = ?, link = ?, chapters_url = ?, said = ? WHERE id = ?`,
				e.GUID, e.Media, e.Title, timeText(e.PublishedAt), e.Season, e.Number, e.Part, e.FeedMs, e.Image, e.Link, e.ChaptersURL, e.Said, e.ID); err != nil {
				return err
			}
		}
		for _, list := range [][]ListenEpisodeRow{r.New, r.Changed} {
			for _, e := range list {
				chapters, err := json.Marshal(append([]model.ListenChapter{}, e.Chapters...))
				if err != nil {
					return err
				}
				if _, err := execSQL(ctx, tx, `INSERT INTO podcast_notes (episode_id, notes, chapters) VALUES (?, ?, ?) ON CONFLICT (episode_id) DO UPDATE SET notes = excluded.notes, chapters = excluded.chapters`,
					e.ID, e.Notes, string(chapters)); err != nil {
					return err
				}
			}
		}
		if err := saveListenPictures(ctx, tx, r.Pictures); err != nil {
			return err
		}
		return noteListenAsked(ctx, tx, m.ID, r.Asked)
	})
}

// moveListenFeed gives a show another address, and keeps the one it had. An address that is
// another show's stays that show's.
func moveListenFeed(ctx context.Context, tx *sql.Tx, show, url string) error {
	was, _, err := one(ctx, tx, value[string], `SELECT feed_url FROM podcast_shows WHERE id = ?`, show)
	if err != nil || was == url {
		return err
	}
	res, err := execSQL(ctx, tx, `UPDATE OR IGNORE podcast_shows SET feed_url = ? WHERE id = ?`, url, show)
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil || n == 0 {
		return err
	}
	_, err = execSQL(ctx, tx, `INSERT INTO podcast_former_feeds (feed_url, show_id) VALUES (?, ?) ON CONFLICT (feed_url) DO UPDATE SET show_id = excluded.show_id`, was, show)
	return err
}

func saveListenPictures(ctx context.Context, r runner, pictures map[string]string) error {
	for key, url := range pictures {
		if _, err := execSQL(ctx, r, `INSERT INTO listen_pictures (key, url) VALUES (?, ?) ON CONFLICT (key) DO NOTHING`, key, url); err != nil {
			return err
		}
	}
	return nil
}

// SaveListenPictures notes where pictures are.
func (s *Store) SaveListenPictures(ctx context.Context, pictures map[string]string) error {
	if len(pictures) == 0 {
		return nil
	}
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error { return saveListenPictures(ctx, tx, pictures) })
}

// ListenPicture is where a picture is; "" when nothing here has it.
func (s *Store) ListenPicture(ctx context.Context, key string) (string, error) {
	url, _, err := one(ctx, s.db, value[string], `SELECT url FROM listen_pictures WHERE key = ?`, key)
	return url, err
}

// ---- following ----

// FollowListenShow has a profile follow a show.
func (s *Store) FollowListenShow(ctx context.Context, scope, show string, at time.Time) error {
	_, err := execSQL(ctx, s.db, `INSERT INTO podcast_follows (scope_id, show_id, followed_at, first_episode)
		SELECT ?, id, ?, COALESCE((SELECT e.id FROM podcast_episodes e WHERE e.show_id = s.id AND (s.serial = 0 OR e.part = 'full')
			ORDER BY CASE WHEN s.serial THEN e.published_at END, e.published_at DESC LIMIT 1), '') FROM podcast_shows s WHERE id = ?
		ON CONFLICT (scope_id, show_id) DO NOTHING`, scope, timeText(at), show)
	return err
}

// UnfollowListenShow ends it. The show's episodes that were begun stay as they are.
func (s *Store) UnfollowListenShow(ctx context.Context, scope, show string) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM podcast_follows WHERE scope_id = ? AND show_id = ?`, scope, show)
	return err
}

// TidyListen drops the shows nobody follows, has begun or has lined up, that came before
// `before`, and the pictures nothing names.
func (s *Store) TidyListen(ctx context.Context, before time.Time) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, `DELETE FROM podcast_shows WHERE added_at < ? AND COALESCE(asked_at, '') < ?
			AND NOT EXISTS (SELECT 1 FROM podcast_follows f WHERE f.show_id = podcast_shows.id)
			AND id NOT IN (SELECT e.show_id FROM podcast_episodes e JOIN listen_progress p ON p.item_id = e.id)
			AND id NOT IN (SELECT e.show_id FROM podcast_episodes e JOIN listen_queue q ON q.item_id = e.id)`, timeText(before), timeText(before)); err != nil {
			return err
		}
		_, err := execSQL(ctx, tx, `DELETE FROM listen_pictures WHERE key NOT IN (SELECT image FROM podcast_shows UNION SELECT image FROM podcast_episodes UNION SELECT image FROM books)`)
		return err
	})
}

// ---- what the clients read: shows ----

const listenShowColumns SQL = `s.id, s.title, s.author, s.description, s.link, s.language, s.image, s.serial, s.trouble, s.ok_at, f.show_id IS NOT NULL,
	(SELECT COUNT(*) FROM podcast_episodes e WHERE e.show_id = s.id), (SELECT MAX(e.published_at) FROM podcast_episodes e WHERE e.show_id = s.id)`

func scanListenShow(rows row) (model.ListenShow, error) {
	var m model.ListenShow
	err := rows.Scan(&m.ID, &m.Title, &m.Author, &m.Description, &m.Link, &m.Language, &m.Image, flag(&m.Serial), &m.Trouble, timeOrNone(&m.ReadAt), flag(&m.Following), &m.Episodes, timeOrNone(&m.LatestAt))
	return m, err
}

// ListenShows is the shows a profile follows, the one with the newest episode first.
func (s *Store) ListenShows(ctx context.Context, scope string) ([]model.ListenShow, error) {
	return all(ctx, s.db, scanListenShow, `SELECT `+listenShowColumns+` FROM podcast_follows f JOIN podcast_shows s ON s.id = f.show_id WHERE f.scope_id = ? ORDER BY 13 DESC, s.title`, scope)
}

// GetListenShow is one show; nil when there is none.
func (s *Store) GetListenShow(ctx context.Context, scope, id string) (*model.ListenShow, error) {
	m, ok, err := one(ctx, s.db, scanListenShow, `SELECT `+listenShowColumns+` FROM podcast_shows s LEFT JOIN podcast_follows f ON f.show_id = s.id AND f.scope_id = ? WHERE s.id = ?`, scope, id)
	if err != nil || !ok {
		return nil, err
	}
	return &m, nil
}

// ListenAddresses is where the shows a profile follows are, for the list it takes away
// with it: title, feed, page.
func (s *Store) ListenAddresses(ctx context.Context, scope string) (out [][3]string, err error) {
	return all(ctx, s.db, func(rows row) (a [3]string, err error) {
		return a, rows.Scan(&a[0], &a[1], &a[2])
	}, `SELECT s.title, s.feed_url, s.link FROM podcast_follows f JOIN podcast_shows s ON s.id = f.show_id WHERE f.scope_id = ? ORDER BY s.title`, scope)
}

// ---- what the clients read: items ----

const listenEpisodeColumns SQL = `e.id, 'episode', e.title, e.show_id, s.title, s.author, '', '', '', 0, '', COALESCE(NULLIF(e.image, ''), s.image), e.published_at, NULL, COALESCE(e.season, 0), e.number,
	CASE e.part WHEN 'full' THEN '' ELSE e.part END, COALESCE(c.length_ms, e.feed_ms), c.length_ms IS NOT NULL, p.position_ms, p.of_ms, p.finished, p.heard_at`

const listenEpisodeFrom SQL = ` FROM podcast_episodes e JOIN podcast_shows s ON s.id = e.show_id LEFT JOIN listen_cuts c ON c.file_id = e.id LEFT JOIN listen_progress p ON p.scope_id = ? AND p.item_id = e.id `

const listenBookColumns SQL = `b.id, 'book', b.title, '', '', b.author, b.reader, b.series, b.series_number, COALESCE(b.year, 0), b.language, b.image, NULL, b.added_at, 0, '', '', b.length_ms, 1, p.position_ms, p.of_ms, p.finished, p.heard_at`

const listenBookFrom SQL = ` FROM books b LEFT JOIN listen_progress p ON p.scope_id = ? AND p.item_id = b.id WHERE b.missing_since IS NULL `

func scanListenItem(rows row) (model.ListenItem, error) {
	var m model.ListenItem
	var at, of *int64
	var finished bool
	var heard time.Time
	if err := rows.Scan(&m.ID, &m.Kind, &m.Title, &m.ShowID, &m.ShowTitle, &m.Author, &m.Reader, &m.Series, &m.SeriesPart, &m.Year, &m.Language, &m.Image, timeOrNone(&m.PublishedAt), timeOrNone(&m.AddedAt),
		&m.Season, &m.Number, &m.Part, &m.LengthMs, flag(&m.Measured), bigOrNone(&at), bigOrNone(&of), flag(&finished), timeOf(&heard)); err != nil {
		return m, err
	}
	if at != nil && of != nil {
		m.Place = &model.ListenPlace{PositionMs: *at, OfMs: *of, Finished: finished, HeardAt: heard}
	}
	return m, nil
}

// ListenItems is the items with these ids that are there, in their order.
func (s *Store) ListenItems(ctx context.Context, scope string, ids []string) ([]model.ListenItem, error) {
	episodes, books := []any{scope}, []any{scope}
	for _, id := range ids {
		if strings.HasPrefix(id, "b") {
			books = append(books, id)
		} else {
			episodes = append(episodes, id)
		}
	}
	found := map[string]model.ListenItem{}
	keep := func(rows row) error {
		m, err := scanListenItem(rows)
		found[m.ID] = m
		return err
	}
	if n := len(episodes) - 1; n > 0 {
		if err := each(ctx, s.db, keep, `SELECT `+listenEpisodeColumns+listenEpisodeFrom+`WHERE e.id IN (`+placeholders(n)+`)`, episodes...); err != nil {
			return nil, err
		}
	}
	if n := len(books) - 1; n > 0 {
		if err := each(ctx, s.db, keep, `SELECT `+listenBookColumns+listenBookFrom+`AND b.id IN (`+placeholders(n)+`)`, books...); err != nil {
			return nil, err
		}
	}
	out := make([]model.ListenItem, 0, len(ids))
	for _, id := range ids {
		if m, ok := found[id]; ok {
			out = append(out, m)
		}
	}
	return out, nil
}

// ListenEpisodesAsked is which of a show's episodes are wanted.
type ListenEpisodesAsked struct {
	Words         string // in the title
	OldestFirst   bool
	Unfinished    bool
	Offset, Limit int
}

// ListenEpisodes is a part of a show's episodes, and how many there are in all.
func (s *Store) ListenEpisodes(ctx context.Context, scope, show string, a ListenEpisodesAsked) (out []model.ListenItem, total int, err error) {
	where, args := SQL(`WHERE e.show_id = ?`), []any{scope, show}
	if a.Words != "" {
		where += ` AND e.title LIKE ? ESCAPE '\'`
		args = append(args, "%"+strings.NewReplacer(`\`, `\\`, `%`, `\%`, `_`, `\_`).Replace(a.Words)+"%")
	}
	if a.Unfinished {
		where += ` AND COALESCE(p.finished, 0) = 0`
	}
	order := SQL(` ORDER BY e.published_at DESC, e.rowid`)
	if a.OldestFirst {
		order = ` ORDER BY e.published_at, e.rowid DESC`
	}
	err = s.view(ctx, func(ctx context.Context, tx *sql.Tx) (err error) {
		if total, _, err = one(ctx, tx, value[int], `SELECT COUNT(*) FROM podcast_episodes e LEFT JOIN listen_progress p ON p.scope_id = ? AND p.item_id = e.id `+where, args...); err != nil {
			return err
		}
		out, err = all(ctx, tx, scanListenItem, `SELECT `+listenEpisodeColumns+listenEpisodeFrom+where+order+` LIMIT ? OFFSET ?`, append(args, a.Limit, a.Offset)...)
		return err
	})
	return out, total, err
}

// ListenBegun is what a profile is in the middle of, the last heard first.
func (s *Store) ListenBegun(ctx context.Context, scope string, most int) ([]model.ListenItem, error) {
	ids, err := all(ctx, s.db, value[string], `SELECT item_id FROM listen_progress WHERE scope_id = ? AND finished = 0 AND position_ms > 0 ORDER BY heard_at DESC LIMIT ?`, scope, most*3)
	if err != nil {
		return nil, err
	}
	out, err := s.ListenItems(ctx, scope, ids)
	return out[:min(len(out), most)], err
}

// ListenNew is the episodes of followed shows that came since `since` while they were
// followed, and the first one offered of each, as long as the profile has done nothing with
// them: the newest first.
func (s *Store) ListenNew(ctx context.Context, scope string, since time.Time, most int) ([]model.ListenItem, error) {
	ids, err := all(ctx, s.db, value[string], `SELECT id FROM (
			SELECT e.id, e.published_at FROM podcast_follows f JOIN podcast_episodes e ON e.show_id = f.show_id AND e.published_at >= ?
				WHERE f.scope_id = ? AND e.fresh = 1 AND e.first_seen >= f.followed_at
			UNION SELECT e.id, e.published_at FROM podcast_follows f JOIN podcast_episodes e ON e.id = f.first_episode WHERE f.scope_id = ?) n
		WHERE NOT EXISTS (SELECT 1 FROM listen_progress p WHERE p.scope_id = ? AND p.item_id = n.id) ORDER BY published_at DESC LIMIT ?`,
		timeText(since), scope, scope, scope, most)
	if err != nil {
		return nil, err
	}
	return s.ListenItems(ctx, scope, ids)
}

// ListenBooks is every book there is.
func (s *Store) ListenBooks(ctx context.Context, scope string) ([]model.ListenItem, error) {
	return all(ctx, s.db, scanListenItem, `SELECT `+listenBookColumns+listenBookFrom+`ORDER BY b.author, b.series, b.series_number, b.title`, scope)
}

// ListenInside is what an item's own page has beyond its row.
type ListenInside struct {
	Source                         string // where a free book was taken in from; "" for an episode and for one of a folder's
	Link, ChaptersURL, Description string
	Notes                          []byte // an episode's, deflated
	Chapters                       []model.ListenChapter
	CutChapters                    []model.ListenChapter // those inside the copy held of it
	Files                          []model.ListenFile
}

func chaptersOf(texts ...string) (out [][]model.ListenChapter, err error) {
	out = make([][]model.ListenChapter, len(texts))
	for i, t := range texts {
		if t != "" {
			err = errors.Join(err, json.Unmarshal([]byte(t), &out[i]))
		}
	}
	return out, err
}

// ListenInsideOf reads it; nil when there is no such item.
func (s *Store) ListenInsideOf(ctx context.Context, id string) (*ListenInside, error) {
	if strings.HasPrefix(id, "b") {
		in, ok, err := one(ctx, s.db, func(rows row) (in ListenInside, err error) {
			var chapters string
			if err := rows.Scan(&in.Description, &chapters, text(&in.Source)); err != nil {
				return in, err
			}
			all, err := chaptersOf(chapters)
			in.Chapters = all[0]
			return in, err
		}, `SELECT description, chapters, source FROM books WHERE id = ? AND missing_since IS NULL`, id)
		if err != nil || !ok {
			return nil, err
		}
		in.Files, err = all(ctx, s.db, scanListenFile, `SELECT `+listenBookFileColumns+` WHERE f.book_id = ? ORDER BY f.rank`, id)
		for i, at := 0, int64(0); i < len(in.Files); i++ {
			in.Files[i].StartMs = at
			at += in.Files[i].LengthMs
		}
		return &in, err
	}
	in, ok, err := one(ctx, s.db, func(rows row) (in ListenInside, err error) {
		var chapters, cut string
		f := model.ListenFile{ID: id}
		if err := rows.Scan(&in.Link, &in.ChaptersURL, &in.Notes, text(&chapters), &f.LengthMs, &f.Size, &f.Kind, &cut, &f.URL); err != nil {
			return in, err
		}
		all, err := chaptersOf(chapters, cut)
		in.Chapters, in.CutChapters, in.Files = all[0], all[1], []model.ListenFile{f}
		return in, err
	}, `SELECT e.link, e.chapters_url, n.notes, n.chapters, COALESCE(c.length_ms, 0), COALESCE(c.size, 0), COALESCE(c.kind, ''), COALESCE(c.chapters, ''), e.media_url
		FROM podcast_episodes e LEFT JOIN podcast_notes n ON n.episode_id = e.id LEFT JOIN listen_cuts c ON c.file_id = e.id WHERE e.id = ?`, id)
	if err != nil || !ok {
		return nil, err
	}
	return &in, nil
}

// (A book's file is as long as the book says, not as the copy of it measures: where each
// begins in the book would move with every one that is fetched, and the place kept with it.)
const listenBookFileColumns SQL = `f.id, f.length_ms, COALESCE(NULLIF(f.kind, ''), c.kind, ''), COALESCE(c.size, f.size), f.title, f.book_id, f.path, f.url, f.mtime FROM book_files f LEFT JOIN listen_cuts c ON c.file_id = f.id`

func scanListenFile(rows row) (model.ListenFile, error) {
	var f model.ListenFile
	err := rows.Scan(&f.ID, &f.LengthMs, &f.Kind, &f.Size, &f.Title, &f.BookID, &f.Path, &f.URL, &f.Mtime)
	return f, err
}

// GetListenFile is one file to play: an episode's or a book's; nil when there is none.
func (s *Store) GetListenFile(ctx context.Context, id string) (*model.ListenFile, error) {
	var f model.ListenFile
	var ok bool
	var err error
	if strings.HasPrefix(id, "f") {
		f, ok, err = one(ctx, s.db, scanListenFile, `SELECT `+listenBookFileColumns+` WHERE f.id = ?`, id)
	} else {
		f, ok, err = one(ctx, s.db, func(rows row) (f model.ListenFile, err error) {
			return f, rows.Scan(&f.ID, &f.URL, &f.ChaptersURL)
		}, `SELECT e.id, e.media_url, CASE WHEN COALESCE(n.chapters, '[]') = '[]' THEN e.chapters_url ELSE '' END FROM podcast_episodes e LEFT JOIN podcast_notes n ON n.episode_id = e.id WHERE e.id = ?`, id)
	}
	if err != nil || !ok {
		return nil, err
	}
	return &f, nil
}

// SaveListenChapters keeps the chapters an episode's feed has elsewhere.
func (s *Store) SaveListenChapters(ctx context.Context, episode string, chapters []model.ListenChapter) error {
	text, err := json.Marshal(append([]model.ListenChapter{}, chapters...))
	if err != nil {
		return err
	}
	_, err = execSQL(ctx, s.db, `UPDATE podcast_notes SET chapters = ? WHERE episode_id = ?`, string(text), episode)
	return err
}

// ---- the copies held ----

// ListenCut is a copy the server holds.
type ListenCut struct {
	FileID, Kind   string
	Size, LengthMs int64
	Chapters       []model.ListenChapter
	UsedAt         time.Time // (when it is saved: when it came)
	// Wanted says how much it is: 2 lined up, or begun and not finished since a month ago;
	// 1 neither; 0 finished by everyone who began it.
	Wanted int
}

// SaveListenCut notes a copy that is there.
func (s *Store) SaveListenCut(ctx context.Context, c ListenCut) error {
	chapters, err := json.Marshal(append([]model.ListenChapter{}, c.Chapters...))
	if err != nil {
		return err
	}
	now := timeText(c.UsedAt)
	_, err = execSQL(ctx, s.db, `INSERT INTO listen_cuts (file_id, size, length_ms, kind, chapters, fetched_at, used_at) VALUES (?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (file_id) DO UPDATE SET size = excluded.size, length_ms = excluded.length_ms, kind = excluded.kind, chapters = excluded.chapters, fetched_at = excluded.fetched_at, used_at = excluded.used_at`,
		c.FileID, c.Size, c.LengthMs, c.Kind, string(chapters), now, now)
	return err
}

// GetListenCut is the copy of a file; nil when none is noted.
func (s *Store) GetListenCut(ctx context.Context, file string) (*ListenCut, error) {
	c, ok, err := one(ctx, s.db, func(rows row) (c ListenCut, err error) {
		return c, rows.Scan(&c.FileID, &c.Kind, &c.Size, &c.LengthMs, timeOf(&c.UsedAt))
	}, `SELECT file_id, kind, size, length_ms, used_at FROM listen_cuts WHERE file_id = ?`, file)
	if err != nil || !ok {
		return nil, err
	}
	return &c, nil
}

// ListenCuts is every copy, those wanted least first.
func (s *Store) ListenCuts(ctx context.Context, begunSince time.Time) ([]ListenCut, error) {
	return all(ctx, s.db, func(rows row) (c ListenCut, err error) {
		return c, rows.Scan(&c.FileID, &c.Kind, &c.Size, &c.LengthMs, timeOf(&c.UsedAt), &c.Wanted)
	}, `SELECT c.file_id, c.kind, c.size, c.length_ms, c.used_at,
			CASE WHEN EXISTS (SELECT 1 FROM listen_queue q WHERE q.item_id = i.item) OR EXISTS (SELECT 1 FROM listen_progress p WHERE p.item_id = i.item AND p.finished = 0 AND p.heard_at >= ?) THEN 2
				WHEN EXISTS (SELECT 1 FROM listen_progress p WHERE p.item_id = i.item AND p.finished = 1) AND NOT EXISTS (SELECT 1 FROM listen_progress p WHERE p.item_id = i.item AND p.finished = 0) THEN 0 ELSE 1 END AS wanted
		FROM listen_cuts c JOIN (SELECT c.file_id, COALESCE(f.book_id, c.file_id) AS item FROM listen_cuts c LEFT JOIN book_files f ON f.id = c.file_id) i ON i.file_id = c.file_id
		ORDER BY wanted, c.used_at`, timeText(begunSince))
}

// ListenCutUsed notes that a copy was played.
func (s *Store) ListenCutUsed(ctx context.Context, file string, at time.Time) error {
	_, err := execSQL(ctx, s.db, `UPDATE listen_cuts SET used_at = ? WHERE file_id = ?`, timeText(at), file)
	return err
}

// ForgetListenCut drops the note of a copy.
func (s *Store) ForgetListenCut(ctx context.Context, file string) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM listen_cuts WHERE file_id = ?`, file)
	return err
}

// ---- what a profile did ----

// SaveListenPlace notes where a profile is, unless something later is noted already, and
// answers what is noted now. What is finished is taken out of what comes next.
func (s *Store) SaveListenPlace(ctx context.Context, scope, item string, p model.ListenPlace) (now model.ListenPlace, err error) {
	err = s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, `INSERT INTO listen_progress (scope_id, item_id, position_ms, of_ms, finished, heard_at) VALUES (?, ?, ?, ?, ?, ?)
			ON CONFLICT (scope_id, item_id) DO UPDATE SET position_ms = excluded.position_ms, of_ms = excluded.of_ms, finished = excluded.finished, heard_at = excluded.heard_at WHERE excluded.heard_at >= listen_progress.heard_at`,
			scope, item, p.PositionMs, p.OfMs, p.Finished, timeText(p.HeardAt)); err != nil {
			return err
		}
		now, _, err = one(ctx, tx, func(rows row) (p model.ListenPlace, err error) {
			return p, rows.Scan(&p.PositionMs, &p.OfMs, flag(&p.Finished), timeOf(&p.HeardAt))
		}, `SELECT position_ms, of_ms, finished, heard_at FROM listen_progress WHERE scope_id = ? AND item_id = ?`, scope, item)
		if err != nil || !now.Finished {
			return err
		}
		_, err = execSQL(ctx, tx, `DELETE FROM listen_queue WHERE scope_id = ? AND item_id = ?`, scope, item)
		return err
	})
	return now, err
}

// ForgetListenPlace takes back that a profile heard anything of it.
func (s *Store) ForgetListenPlace(ctx context.Context, scope, item string) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM listen_progress WHERE scope_id = ? AND item_id = ?`, scope, item)
	return err
}

// ListenQueue is the ids of what a profile hears next, in order.
func (s *Store) ListenQueue(ctx context.Context, scope string) ([]string, error) {
	return all(ctx, s.db, value[string], `SELECT item_id FROM listen_queue WHERE scope_id = ? ORDER BY rank`, scope)
}

// ChangeListenQueue gives a profile's queue to change, and keeps what comes back: nothing
// else changes it in between. (change runs within the writing, so it asks the store nothing.)
func (s *Store) ChangeListenQueue(ctx context.Context, scope string, change func(ids []string) []string) (after []string, err error) {
	err = s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		was, err := all(ctx, tx, value[string], `SELECT item_id FROM listen_queue WHERE scope_id = ? ORDER BY rank`, scope)
		if err != nil {
			return err
		}
		after = nil
		seen := map[string]bool{}
		for _, id := range change(was) {
			if !seen[id] {
				seen[id] = true
				after = append(after, id)
			}
		}
		if _, err := execSQL(ctx, tx, `DELETE FROM listen_queue WHERE scope_id = ?`, scope); err != nil {
			return err
		}
		for i, id := range after {
			if _, err := execSQL(ctx, tx, `INSERT INTO listen_queue (scope_id, item_id, rank) VALUES (?, ?, ?)`, scope, id, i); err != nil {
				return err
			}
		}
		return nil
	})
	return after, err
}

// ListenChoicesOf is how a profile hears a show or a book.
func (s *Store) ListenChoicesOf(ctx context.Context, scope, about string) (model.ListenChoices, error) {
	c, _, err := one(ctx, s.db, func(rows row) (c model.ListenChoices, err error) {
		var oldest *int
		err = rows.Scan(&c.Speed, &c.SkipStartMs, &c.SkipEndMs, numberOrNone(&oldest))
		if oldest != nil {
			first := *oldest == 1
			c.OldestFirst = &first
		}
		return c, err
	}, `SELECT speed, skip_start_ms, skip_end_ms, oldest_first FROM listen_choices WHERE scope_id = ? AND about_id = ?`, scope, about)
	return c, err
}

// SaveListenChoices keeps it.
func (s *Store) SaveListenChoices(ctx context.Context, scope, about string, c model.ListenChoices) error {
	var oldest any
	if c.OldestFirst != nil {
		oldest = *c.OldestFirst
	}
	_, err := execSQL(ctx, s.db, `INSERT INTO listen_choices (scope_id, about_id, speed, skip_start_ms, skip_end_ms, oldest_first) VALUES (?, ?, ?, ?, ?, ?)
		ON CONFLICT (scope_id, about_id) DO UPDATE SET speed = excluded.speed, skip_start_ms = excluded.skip_start_ms, skip_end_ms = excluded.skip_end_ms, oldest_first = excluded.oldest_first`,
		scope, about, c.Speed, c.SkipStartMs, c.SkipEndMs, oldest)
	return err
}

// ---- books ----

// ListenBook is a book to be written.
type ListenBook struct {
	Item                                 model.ListenItem
	Source, Place, Identity, Description string
	FolderID                             int64
	Chapters                             []model.ListenChapter
	Files                                []model.ListenFile
	Pictures                             map[string]string
}

// SaveListenBook writes a book, a new one or the one with its id anew. Its files keep their
// ids as long as they are given with them.
func (s *Store) SaveListenBook(ctx context.Context, b ListenBook) error {
	chapters, err := json.Marshal(append([]model.ListenChapter{}, b.Chapters...))
	if err != nil {
		return err
	}
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		m := b.Item
		if _, err := execSQL(ctx, tx, `INSERT INTO books (id, source, folder_id, place, identity, title, author, reader, series, series_number, year, language, description, image, length_ms, chapters, added_at)
			VALUES (?, NULLIF(?, ''), NULLIF(?, 0), ?, ?, ?, ?, ?, ?, ?, NULLIF(?, 0), ?, ?, ?, ?, ?, ?)
			ON CONFLICT (id) DO UPDATE SET folder_id = excluded.folder_id, place = excluded.place, identity = excluded.identity, title = excluded.title, author = excluded.author, reader = excluded.reader,
				series = excluded.series, series_number = excluded.series_number, year = excluded.year, language = excluded.language, description = excluded.description, image = excluded.image,
				length_ms = excluded.length_ms, chapters = excluded.chapters, missing_since = NULL`,
			m.ID, b.Source, b.FolderID, b.Place, b.Identity, m.Title, m.Author, m.Reader, m.Series, m.SeriesPart, m.Year, m.Language, b.Description, m.Image, m.LengthMs, string(chapters), Now()); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `DELETE FROM book_files WHERE book_id = ?`, m.ID); err != nil {
			return err
		}
		for i, f := range b.Files {
			if _, err := execSQL(ctx, tx, `INSERT INTO book_files (id, book_id, rank, path, url, size, mtime, length_ms, kind, title) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
				f.ID, m.ID, i, f.Path, f.URL, f.Size, f.Mtime, f.LengthMs, f.Kind, f.Title); err != nil {
				return err
			}
		}
		return saveListenPictures(ctx, tx, b.Pictures)
	})
}

// ListenBooksBySource finds the books that came from a library of free ones: source to id.
func (s *Store) ListenBooksBySource(ctx context.Context, sources []string) (map[string]string, error) {
	out := map[string]string{}
	if len(sources) == 0 {
		return out, nil
	}
	args := make([]any, len(sources))
	for i, v := range sources {
		args[i] = v
	}
	return out, each(ctx, s.db, func(rows row) error {
		var source, id string
		err := rows.Scan(&source, &id)
		out[source] = id
		return err
	}, `SELECT source, id FROM books WHERE source IN (`+placeholders(len(sources))+`)`, args...)
}

// RemoveListenBook takes a book from a library of free ones out again; false when there is
// no such book of theirs. Where profiles were in it is kept.
func (s *Store) RemoveListenBook(ctx context.Context, id string) (bool, error) {
	res, err := execSQL(ctx, s.db, `DELETE FROM books WHERE id = ? AND source IS NOT NULL`, id)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n > 0, err
}

// ---- folders of audiobooks ----

func scanListenFolder(rows row) (model.ListenFolder, error) {
	var f model.ListenFolder
	return f, rows.Scan(&f.ID, &f.Root, &f.Identity)
}

// ListenFolders is the folders audiobooks are read from.
func (s *Store) ListenFolders(ctx context.Context) ([]model.ListenFolder, error) {
	return all(ctx, s.db, scanListenFolder, `SELECT id, root, root_identity FROM listen_folders ORDER BY id`)
}

// CreateListenFolder adds one, and sets its id.
func (s *Store) CreateListenFolder(ctx context.Context, f *model.ListenFolder) error {
	res, err := execSQL(ctx, s.db, `INSERT INTO listen_folders (root, created_at) VALUES (?, ?)`, f.Root, Now())
	if err != nil {
		return err
	}
	f.ID, err = res.LastInsertId()
	return err
}

// DeleteListenFolder takes a folder and its books out; its files stay where they are, and
// where profiles were in them is kept: added again, they are the same books.
func (s *Store) DeleteListenFolder(ctx context.Context, id int64) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM listen_folders WHERE id = ?`, id)
	return err
}

// SetListenFolderIdentity notes which directory a folder is.
func (s *Store) SetListenFolderIdentity(ctx context.Context, id int64, identity string) error {
	_, err := execSQL(ctx, s.db, `UPDATE listen_folders SET root_identity = ? WHERE id = ?`, identity, id)
	return err
}

// ListenFolderCounts says how many books that are there each folder has.
func (s *Store) ListenFolderCounts(ctx context.Context) (map[int64]int, error) {
	out := map[int64]int{}
	return out, each(ctx, s.db, func(rows row) error {
		var id int64
		var n int
		err := rows.Scan(&id, &n)
		out[id] = n
		return err
	}, `SELECT folder_id, COUNT(*) FROM books WHERE folder_id IS NOT NULL AND missing_since IS NULL GROUP BY folder_id`)
}

// ListenFolderBook is a book of a folder's as it is known: where it is, and its files' paths,
// sizes and times.
type ListenFolderBook struct {
	ID, Place, Identity string
	Missing             bool
	Files               []model.ListenFile
}

// ListenFolderBooks is a folder's books, the missing ones too.
func (s *Store) ListenFolderBooks(ctx context.Context, folder int64) ([]ListenFolderBook, error) {
	books, err := all(ctx, s.db, func(rows row) (b ListenFolderBook, err error) {
		return b, rows.Scan(&b.ID, &b.Place, &b.Identity, flag(&b.Missing))
	}, `SELECT id, place, identity, missing_since IS NOT NULL FROM books WHERE folder_id = ? ORDER BY place`, folder)
	if err != nil {
		return nil, err
	}
	at := map[string]int{}
	for i, b := range books {
		at[b.ID] = i
	}
	return books, each(ctx, s.db, func(rows row) error {
		var f model.ListenFile
		if err := rows.Scan(&f.BookID, &f.Path, &f.Size, &f.Mtime); err != nil {
			return err
		}
		if i, ok := at[f.BookID]; ok {
			books[i].Files = append(books[i].Files, f)
		}
		return nil
	}, `SELECT f.book_id, f.path, f.size, f.mtime FROM book_files f JOIN books b ON b.id = f.book_id WHERE b.folder_id = ? ORDER BY f.book_id, f.rank`, folder)
}

// ListenBooksMissing marks books whose files are not there; with no time given, they are back.
func (s *Store) ListenBooksMissing(ctx context.Context, ids []string, since time.Time) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for _, id := range ids {
			if _, err := execSQL(ctx, tx, `UPDATE books SET missing_since = ? WHERE id = ?`, timeText(since), id); err != nil {
				return err
			}
		}
		return nil
	})
}

// ForgetMissingListenBooks removes those that have been missing since before that.
func (s *Store) ForgetMissingListenBooks(ctx context.Context, before time.Time) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM books WHERE missing_since < ?`, timeText(before))
	return err
}
