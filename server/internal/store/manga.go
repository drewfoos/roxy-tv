package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"sort"
	"strconv"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// Manga (docs/api/manga.md): what a scan writes, and what the clients read.

// ---- folders ----

func scanMangaFolder(rows row) (model.MangaFolder, error) {
	var f model.MangaFolder
	err := rows.Scan(&f.ID, &f.Name, &f.Root, timeOf(&f.CreatedAt))
	return f, err
}

func (s *Store) MangaFolders(ctx context.Context) ([]model.MangaFolder, error) {
	return all(ctx, s.db, scanMangaFolder, `SELECT id, name, root, created_at FROM manga_folders ORDER BY id`)
}

// GetMangaFolder is one folder, nil when there is none.
func (s *Store) GetMangaFolder(ctx context.Context, id int64) (*model.MangaFolder, error) {
	f, ok, err := one(ctx, s.db, scanMangaFolder, `SELECT id, name, root, created_at FROM manga_folders WHERE id = ?`, id)
	if err != nil || !ok {
		return nil, err
	}
	return &f, nil
}

func (s *Store) CreateMangaFolder(ctx context.Context, f *model.MangaFolder) error {
	now := Now()
	res, err := execSQL(ctx, s.db, `INSERT INTO manga_folders (name, root, created_at) VALUES (?, ?, ?)`, f.Name, f.Root, now)
	if err != nil {
		return err
	}
	f.CreatedAt = ParseTime(now)
	f.ID, err = res.LastInsertId()
	return err
}

// DeleteMangaFolder takes a folder out of the library (the files stay on disk). What
// profiles read of it is kept: a volume that comes back has the same id (see
// manga.volumeID).
func (s *Store) DeleteMangaFolder(ctx context.Context, id int64) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM manga_folders WHERE id = ?`, id)
	return err
}

// MangaFolderVolumeCounts says how many volumes (files that are there) each folder holds.
func (s *Store) MangaFolderVolumeCounts(ctx context.Context) (map[int64]int, error) {
	out := map[int64]int{}
	err := each(ctx, s.db, func(rows row) error {
		var id int64
		var n int
		if err := rows.Scan(&id, &n); err != nil {
			return err
		}
		out[id] = n
		return nil
	}, `SELECT s.folder_id, COUNT(*) FROM manga_volumes v JOIN manga_editions e ON e.id = v.edition_id JOIN manga_series s ON s.id = e.series_id
		WHERE v.missing_since IS NULL GROUP BY s.folder_id`)
	return out, err
}

// MangaAny reports whether there is a volume to read.
func (s *Store) MangaAny(ctx context.Context) (bool, error) {
	n, _, err := one(ctx, s.db, value[int], `SELECT EXISTS (SELECT 1 FROM manga_volumes WHERE missing_since IS NULL)`)
	return n == 1, err
}

// ---- what a scan reads and writes ----

// MangaFile is a volume's file as the library knows it.
type MangaFile struct {
	ID, EditionID, Path, Identity string
	Cover                         string // the picture kept of it ("": none)
	Size, Mtime                   int64
	ReadRule                      int
	Missing                       bool
	Row                           MangaVolumeRow // what its name was read as
}

// MangaVolumeRow is what a volume's name says.
type MangaVolumeRow struct {
	Unit                                      string
	Number, NumberEnd, ChapterFrom, ChapterTo *float64
	Title                                     string
}

// Same reports whether two readings of a name are one.
func (a MangaVolumeRow) Same(b MangaVolumeRow) bool {
	eq := func(x, y *float64) bool { return x == nil && y == nil || x != nil && y != nil && *x == *y }
	return a.Unit == b.Unit && a.Title == b.Title && eq(a.Number, b.Number) && eq(a.NumberEnd, b.NumberEnd) && eq(a.ChapterFrom, b.ChapterFrom) && eq(a.ChapterTo, b.ChapterTo)
}

// MangaFiles lists every volume's file in a folder, the missing ones too.
func (s *Store) MangaFiles(ctx context.Context, folder int64) ([]MangaFile, error) {
	return all(ctx, s.db, func(rows row) (MangaFile, error) {
		var f MangaFile
		err := rows.Scan(&f.ID, &f.EditionID, &f.Path, &f.Identity, &f.Cover, &f.Size, &f.Mtime, &f.ReadRule, flag(&f.Missing),
			&f.Row.Unit, realOrNone(&f.Row.Number), realOrNone(&f.Row.NumberEnd), realOrNone(&f.Row.ChapterFrom), realOrNone(&f.Row.ChapterTo), &f.Row.Title)
		return f, err
	}, `SELECT v.id, v.edition_id, v.path, v.identity, v.cover, v.size, v.mtime, v.read_rule, v.missing_since IS NOT NULL, v.unit, v.number, v.number_end, v.chapter_from, v.chapter_to, v.title
		FROM manga_volumes v JOIN manga_editions e ON e.id = v.edition_id JOIN manga_series s ON s.id = e.series_id WHERE s.folder_id = ?`, folder)
}

// MangaVolumeTaken reports whether a volume has this id.
func (s *Store) MangaVolumeTaken(ctx context.Context, id string) (bool, error) {
	n, _, err := one(ctx, s.db, value[int], `SELECT EXISTS (SELECT 1 FROM manga_volumes WHERE id = ?)`, id)
	return n == 1, err
}

// MangaSeriesPlace makes sure of a series and an edition of it, and answers the edition's
// id. The ids are the caller's, used when they are new.
func (s *Store) MangaSeriesPlace(ctx context.Context, folder int64, series MangaSeriesRow, edition model.MangaEdition, editionDir string) (string, error) {
	var editionID string
	err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, `INSERT INTO manga_series (id, folder_id, dir, name, folder_year, title, sort_title, created_at) VALUES (?, ?, ?, ?, NULLIF(?, 0), ?, ?, ?)
			ON CONFLICT (folder_id, dir) DO NOTHING`, series.ID, folder, series.Dir, series.Name, series.Year, series.Name, series.Sort, Now()); err != nil {
			return err
		}
		id, _, err := one(ctx, tx, value[string], `SELECT id FROM manga_series WHERE folder_id = ? AND dir = ?`, folder, series.Dir)
		if err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO manga_editions (id, series_id, dir, name, kind) VALUES (?, ?, ?, ?, ?)
			ON CONFLICT (series_id, dir) DO UPDATE SET name = excluded.name, kind = excluded.kind WHERE name <> excluded.name OR kind <> excluded.kind`,
			edition.ID, id, editionDir, edition.Name, edition.Kind); err != nil {
			return err
		}
		editionID, _, err = one(ctx, tx, value[string], `SELECT id FROM manga_editions WHERE series_id = ? AND dir = ?`, id, editionDir)
		return err
	})
	return editionID, err
}

// MangaSeriesRow is a series as its folder is named.
type MangaSeriesRow struct {
	ID, Dir, Name, Sort string
	Year                int
}

// MangaRead is what was read out of a volume's file.
type MangaRead struct {
	File      MangaFile
	Pages     []model.MangaPage
	Chapters  []model.MangaChapter
	Strip     bool
	Cover     string
	CoverSure bool
	Publisher string
}

// SaveMangaVolume writes a volume that was read: a new one, or the one with its id anew.
func (s *Store) SaveMangaVolume(ctx context.Context, r MangaRead) error {
	pages, err := json.Marshal(r.Pages)
	if err != nil {
		return err
	}
	chapters, err := json.Marshal(append([]model.MangaChapter{}, r.Chapters...))
	if err != nil {
		return err
	}
	f, n := r.File, r.File.Row
	_, err = execSQL(ctx, s.db, `INSERT INTO manga_volumes (id, edition_id, path, size, mtime, identity, unit, number, number_end, title, chapter_from, chapter_to, publisher, page_count, strip, cover, cover_sure, pages, chapters, read_rule, created_at)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (id) DO UPDATE SET edition_id = excluded.edition_id, path = excluded.path, size = excluded.size, mtime = excluded.mtime, identity = excluded.identity,
			unit = excluded.unit, number = excluded.number, number_end = excluded.number_end, title = excluded.title, chapter_from = excluded.chapter_from, chapter_to = excluded.chapter_to,
			publisher = excluded.publisher, page_count = excluded.page_count, strip = excluded.strip, cover = excluded.cover, cover_sure = excluded.cover_sure, pages = excluded.pages, chapters = excluded.chapters,
			read_rule = excluded.read_rule, missing_since = NULL`,
		f.ID, f.EditionID, f.Path, f.Size, f.Mtime, f.Identity, n.Unit, n.Number, n.NumberEnd, n.Title, n.ChapterFrom, n.ChapterTo, r.Publisher, len(r.Pages), r.Strip, r.Cover, r.CoverSure,
		string(pages), string(chapters), f.ReadRule, Now())
	return err
}

// PlaceMangaVolume says where a known volume's file is and what its name says now; the
// file is there again if it was missing.
func (s *Store) PlaceMangaVolume(ctx context.Context, f MangaFile) error {
	n := f.Row
	_, err := execSQL(ctx, s.db, `UPDATE manga_volumes SET edition_id = ?, path = ?, size = ?, mtime = ?, unit = ?, number = ?, number_end = ?, title = ?, chapter_from = ?, chapter_to = ?, missing_since = NULL WHERE id = ?`,
		f.EditionID, f.Path, f.Size, f.Mtime, n.Unit, n.Number, n.NumberEnd, n.Title, n.ChapterFrom, n.ChapterTo, f.ID)
	return err
}

// MangaVolumesMissing hides volumes whose files are gone.
func (s *Store) MangaVolumesMissing(ctx context.Context, ids []string) error {
	now := Now()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for _, id := range ids {
			if _, err := execSQL(ctx, tx, `UPDATE manga_volumes SET missing_since = ? WHERE id = ? AND missing_since IS NULL`, now, id); err != nil {
				return err
			}
		}
		return nil
	})
}

// TidyManga drops the volumes whose files have been gone since before `before`, and the
// editions and series left with none. The reading noted of them stays.
func (s *Store) TidyManga(ctx context.Context, before time.Time) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, `DELETE FROM manga_volumes WHERE missing_since IS NOT NULL AND missing_since < ?`, before.UTC().Format(TimeFormat)); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `DELETE FROM manga_editions WHERE NOT EXISTS (SELECT 1 FROM manga_volumes v WHERE v.edition_id = manga_editions.id)`); err != nil {
			return err
		}
		_, err := execSQL(ctx, tx, `DELETE FROM manga_series WHERE NOT EXISTS (SELECT 1 FROM manga_editions e WHERE e.series_id = manga_series.id)`)
		return err
	})
}

// MangaArtInUse is every kept picture something shows.
func (s *Store) MangaArtInUse(ctx context.Context) (map[string]bool, error) {
	return s.mangaArt(ctx, `SELECT cover FROM manga_volumes WHERE cover <> '' UNION SELECT cover FROM manga_series WHERE cover <> '' UNION SELECT banner FROM manga_series WHERE banner <> ''`)
}

// MangaCoversInUse is the covers of what is there now (no banners: a page has one of those).
func (s *Store) MangaCoversInUse(ctx context.Context) (map[string]bool, error) {
	return s.mangaArt(ctx, `SELECT cover FROM manga_volumes WHERE cover <> '' AND missing_since IS NULL UNION SELECT cover FROM manga_series WHERE cover <> ''`)
}

func (s *Store) mangaArt(ctx context.Context, q SQL) (map[string]bool, error) {
	out := map[string]bool{}
	err := each(ctx, s.db, func(rows row) error {
		var h string
		if err := rows.Scan(&h); err != nil {
			return err
		}
		out[h] = true
		return nil
	}, q)
	return out, err
}

// ---- details from AniList ----

// MangaUnasked lists the series whose details are to be asked for: never asked, not
// answered since failedBefore, or unknown to AniList when asked before unknownBefore.
func (s *Store) MangaUnasked(ctx context.Context, failedBefore, unknownBefore time.Time) ([]MangaSeriesRow, error) {
	return all(ctx, s.db, func(rows row) (MangaSeriesRow, error) {
		var r MangaSeriesRow
		err := rows.Scan(&r.ID, &r.Dir, &r.Name, &r.Year)
		return r, err
	}, `SELECT id, dir, name, COALESCE(folder_year, 0) FROM manga_series
		WHERE asked_at IS NULL OR (asked_ok = 0 AND asked_at < ?) OR (asked_ok = 1 AND anilist_id IS NULL AND asked_at < ?) ORDER BY sort_title`,
		failedBefore.UTC().Format(TimeFormat), unknownBefore.UTC().Format(TimeFormat))
}

// MangaPictures is the pictures AniList gave of each series it knows, by the series' id.
func (s *Store) MangaPictures(ctx context.Context) (map[string][]string, error) {
	out := map[string][]string{}
	err := each(ctx, s.db, func(rows row) error {
		var id, cover, banner string
		if err := rows.Scan(&id, &cover, &banner); err != nil {
			return err
		}
		for _, hash := range []string{cover, banner} {
			if hash != "" {
				out[id] = append(out[id], hash)
			}
		}
		return nil
	}, `SELECT id, cover, banner FROM manga_series WHERE asked_ok = 1 AND (cover <> '' OR banner <> '')`)
	return out, err
}

// MangaAskAgain has a series asked for anew. What is known of it stays until there is an answer.
func (s *Store) MangaAskAgain(ctx context.Context, id string) error {
	_, err := execSQL(ctx, s.db, `UPDATE manga_series SET asked_at = NULL WHERE id = ?`, id)
	return err
}

// MangaDetails is what AniList says of a series.
type MangaDetails struct {
	AniListID                                        int
	Title, Sort, OtherTitle, Overview, Status, Color string
	Cover, Banner                                    string
	Authors                                          []model.MangaPerson
	Genres                                           []string
	Year                                             int
	Score                                            float64
	Anime                                            []int
}

// SaveMangaDetails keeps the answer about a series; nil: it is not known there (answered)
// or the question failed.
func (s *Store) SaveMangaDetails(ctx context.Context, id string, d *MangaDetails, answered bool) error {
	if d == nil {
		_, err := execSQL(ctx, s.db, `UPDATE manga_series SET asked_at = ?, asked_ok = ? WHERE id = ?`, Now(), answered, id)
		return err
	}
	authors, err := json.Marshal(append([]model.MangaPerson{}, d.Authors...))
	if err != nil {
		return err
	}
	genres, err := json.Marshal(append([]string{}, d.Genres...))
	if err != nil {
		return err
	}
	anime, err := json.Marshal(append([]int{}, d.Anime...))
	if err != nil {
		return err
	}
	_, err = execSQL(ctx, s.db, `UPDATE manga_series SET anilist_id = ?, title = ?, sort_title = ?, other_title = ?, overview = ?, authors = ?, genres = ?, year = NULLIF(?, 0), status = ?, score = NULLIF(?, 0),
		color = ?, cover = ?, banner = ?, anime = ?, asked_at = ?, asked_ok = 1 WHERE id = ?`,
		d.AniListID, d.Title, d.Sort, d.OtherTitle, d.Overview, string(authors), string(genres), d.Year, d.Status, d.Score, d.Color, d.Cover, d.Banner, string(anime), Now(), id)
	return err
}

// ---- what the clients read ----

const mangaVolumeColumns SQL = `v.id, v.edition_id, v.unit, v.number, v.number_end, v.title, v.chapter_from, v.chapter_to, v.publisher, v.page_count, v.strip, v.cover, v.cover_sure, v.created_at, p.page, p.finished, p.read_at`

func scanMangaVolume(rows row) (model.MangaVolume, error) {
	var v model.MangaVolume
	var page *int
	var finished *int
	var readAt *time.Time
	if err := rows.Scan(&v.ID, &v.EditionID, &v.Unit, realOrNone(&v.Number), realOrNone(&v.NumberEnd), &v.Title, realOrNone(&v.ChapterFrom), realOrNone(&v.ChapterTo), &v.Publisher, &v.Pages, flag(&v.Strip), &v.Cover, flag(&v.CoverSure), timeOf(&v.AddedAt),
		numberOrNone(&page), numberOrNone(&finished), timeOrNone(&readAt)); err != nil {
		return v, err
	}
	if page != nil && readAt != nil {
		v.Progress = &model.MangaProgress{Page: min(*page, max(0, v.Pages-1)), Finished: finished != nil && *finished == 1, ReadAt: *readAt}
	}
	v.Name = mangaVolumeName(&v)
	return v, nil
}

// mangaVolumeName is what a volume is called: by its number, else by its own title.
func mangaVolumeName(v *model.MangaVolume) string {
	if v.Number == nil {
		if v.Title != "" {
			return v.Title
		}
		return "Volume"
	}
	n := strconv.FormatFloat(*v.Number, 'f', -1, 64)
	if v.NumberEnd != nil {
		n += "–" + strconv.FormatFloat(*v.NumberEnd, 'f', -1, 64)
	}
	if v.Unit == "chapter" {
		return "Chapter " + n
	}
	return "Volume " + n
}

// mangaOrder puts an edition's volumes in order: by number, the ones without one last.
func mangaOrder(vs []model.MangaVolume) {
	sort.SliceStable(vs, func(i, j int) bool {
		a, b := vs[i], vs[j]
		if (a.Number == nil) != (b.Number == nil) {
			return a.Number != nil
		}
		if a.Unit != b.Unit {
			return a.Unit == "volume"
		}
		if a.Number != nil && *a.Number != *b.Number {
			return *a.Number < *b.Number
		}
		return a.Title < b.Title
	})
}

const mangaSeriesColumns SQL = `s.id, s.title, s.other_title, COALESCE(s.year, s.folder_year, 0), s.status, COALESCE(s.score, 0), s.genres, s.authors, s.overview, s.color, s.cover, s.banner, COALESCE(s.anilist_id, 0), s.anime, s.created_at, COALESCE(c.favorite, 0)`

func scanMangaSeries(rows row) (model.MangaSeries, error) {
	var m model.MangaSeries
	var genres, authors, anime string
	if err := rows.Scan(&m.ID, &m.Title, &m.OtherTitle, &m.Year, &m.Status, &m.Score, &genres, &authors, &m.Overview, &m.Color, &m.Cover, &m.Banner, &m.AniListID, &anime, timeOf(&m.AddedAt), flag(&m.Favorite)); err != nil {
		return m, err
	}
	return m, errors.Join(json.Unmarshal([]byte(genres), &m.Genres), json.Unmarshal([]byte(authors), &m.Authors), json.Unmarshal([]byte(anime), &m.Anime))
}

// MangaShelf is the whole library as one profile sees it: every series with its editions
// and their volumes in order. A manga library is some hundreds of rows with no page lists
// in them, and every list and row of the front page is made of it.
type MangaShelf struct {
	Series   []model.MangaSeries
	Editions map[string][]model.MangaEdition // by series
}

// MangaShelfOf reads the library for a profile; only: one series ("" for all).
func (s *Store) MangaShelfOf(ctx context.Context, scope, only string) (*MangaShelf, error) {
	out := &MangaShelf{Editions: map[string][]model.MangaEdition{}}
	err := s.view(ctx, func(ctx context.Context, tx *sql.Tx) error {
		series, err := all(ctx, tx, scanMangaSeries, `SELECT `+mangaSeriesColumns+` FROM manga_series s
			LEFT JOIN manga_series_choices c ON c.scope_id = ? AND c.series_id = s.id WHERE (? = '' OR s.id = ?) ORDER BY s.sort_title, s.id`, scope, only, only)
		if err != nil {
			return err
		}
		volumes := map[string][]model.MangaVolume{}
		if err := each(ctx, tx, func(rows row) error {
			v, err := scanMangaVolume(rows)
			if err == nil {
				volumes[v.EditionID] = append(volumes[v.EditionID], v)
			}
			return err
		}, `SELECT `+mangaVolumeColumns+` FROM manga_volumes v JOIN manga_editions e ON e.id = v.edition_id
			LEFT JOIN manga_progress p ON p.scope_id = ? AND p.volume_id = v.id
			WHERE v.missing_since IS NULL AND (? = '' OR e.series_id = ?)`, scope, only, only); err != nil {
			return err
		}
		if err := each(ctx, tx, func(rows row) error {
			var e model.MangaEdition
			var of string
			if err := rows.Scan(&e.ID, &of, &e.Name, &e.Kind); err != nil {
				return err
			}
			if e.Volumes = volumes[e.ID]; len(e.Volumes) > 0 {
				mangaOrder(e.Volumes)
				if e.Kind == "extra" {
					for i := range e.Volumes { // an extra is called what it is ("Colored Extras"), whatever it counts
						if v := &e.Volumes[i]; v.Title != "" {
							v.Name = v.Title
						}
					}
				}
				out.Editions[of] = append(out.Editions[of], e)
			}
			return nil
		}, `SELECT id, series_id, name, kind FROM manga_editions WHERE (? = '' OR series_id = ?)
			ORDER BY CASE kind WHEN 'main' THEN 0 WHEN 'other' THEN 1 ELSE 2 END, name`, only, only); err != nil {
			return err
		}
		for _, m := range series {
			if eds := out.Editions[m.ID]; len(eds) > 0 {
				nameEditions(eds)
				shareCovers(eds)
				sumSeries(&m, eds)
				out.Series = append(out.Series, m)
			}
		}
		return nil
	})
	return out, err
}

// nameEditions calls an edition by its publisher when most of its volumes name one, which
// says more than the folder does ("VIZ Media" for "Alt Edition").
func nameEditions(eds []model.MangaEdition) {
	used := map[string]bool{}
	for i := range eds {
		e := &eds[i]
		if e.Kind == "extra" {
			continue
		}
		by := map[string]int{}
		for _, v := range e.Volumes {
			by[v.Publisher]++
		}
		for p, n := range by {
			if p != "" && n*2 > len(e.Volumes) && !used[p] {
				e.Name = p
				used[p] = true
			}
		}
		if e.Name == "" {
			e.Name = "Main edition"
		}
	}
}

// shareCovers gives a volume that begins without its cover the one the same volume has in
// another edition.
func shareCovers(eds []model.MangaEdition) {
	sure := map[string]string{}
	key := func(v model.MangaVolume) string { return v.Unit + " " + strconv.FormatFloat(*v.Number, 'f', -1, 64) }
	for _, e := range eds {
		for _, v := range e.Volumes {
			if e.Kind != "extra" && v.Number != nil && v.CoverSure && sure[key(v)] == "" {
				sure[key(v)] = v.Cover
			}
		}
	}
	for _, e := range eds {
		for i, v := range e.Volumes {
			if e.Kind != "extra" && v.Number != nil && !v.CoverSure && sure[key(v)] != "" {
				e.Volumes[i].Cover = sure[key(v)]
			}
		}
	}
}

// sumSeries fills in what a series' volumes add up to.
func sumSeries(m *model.MangaSeries, eds []model.MangaEdition) {
	for _, e := range eds {
		read := 0
		for _, v := range e.Volumes {
			if v.AddedAt.After(m.AddedAt) {
				m.AddedAt = v.AddedAt
			}
			if p := v.Progress; p != nil {
				if p.Finished {
					read++
				}
				if m.ReadAt == nil || p.ReadAt.After(*m.ReadAt) {
					at := p.ReadAt
					m.ReadAt = &at
				}
			}
		}
		// The edition being read says how far the series is, else the fullest one.
		if e.Kind != "extra" && (m.Volumes == 0 || read > m.Read || read == m.Read && len(e.Volumes) > m.Volumes) {
			m.Volumes, m.Read = len(e.Volumes), read
		}
	}
	if m.Volumes == 0 { // nothing but extras: an artbook on its own
		m.Volumes = len(eds[0].Volumes)
	}
	// The first volume's own cover: of the edition that is here, and larger than AniList's.
	// AniList's where that may be no cover: a volume can begin with its credits or in the
	// middle of a drawing, and a strip has none at all.
	if v := eds[0].Volumes[0]; v.CoverSure || m.Cover == "" {
		m.Cover = v.Cover
	}
}

// Continue is what the profile reads on with, the last read first: the volume it is in
// the middle of, or the one after the last it finished.
func (l *MangaShelf) Continue(limit int) []model.MangaContinue {
	out := []model.MangaContinue{}
	for _, m := range l.Series {
		if c, ok := l.GoOn(m); ok {
			out = append(out, c)
		}
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Series.ReadAt.After(*out[j].Series.ReadAt) })
	return out[:min(limit, len(out))]
}

// GoOn finds the volume to go on with in one series; none when it was never opened, or
// when the edition last read is finished.
func (l *MangaShelf) GoOn(m model.MangaSeries) (model.MangaContinue, bool) {
	var last *model.MangaVolume
	var in *model.MangaEdition
	at := 0
	eds := l.Editions[m.ID]
	for i := range eds {
		for j := range eds[i].Volumes {
			if v := &eds[i].Volumes[j]; v.Progress != nil && (last == nil || v.Progress.ReadAt.After(last.Progress.ReadAt)) {
				last, in, at = v, &eds[i], j
			}
		}
	}
	if last == nil {
		return model.MangaContinue{}, false
	}
	if !last.Progress.Finished || last.Progress.Page < last.Pages-1 { // (finished, and being read again)
		return model.MangaContinue{Series: m, Volume: *last}, true
	}
	if in.Kind == "extra" {
		return model.MangaContinue{}, false
	}
	for _, v := range in.Volumes[at+1:] {
		if v.Progress == nil || !v.Progress.Finished {
			return model.MangaContinue{Series: m, Volume: v, Next: v.Progress == nil}, true
		}
	}
	return model.MangaContinue{}, false
}

// Reading is the edition of a series the profile read in last, else its first.
func (l *MangaShelf) Reading(series string) model.MangaEdition {
	eds := l.Editions[series]
	if len(eds) == 0 {
		return model.MangaEdition{}
	}
	best, last := 0, time.Time{}
	for i, e := range eds {
		for _, v := range e.Volumes {
			if e.Kind != "extra" && v.Progress != nil && v.Progress.ReadAt.After(last) {
				best, last = i, v.Progress.ReadAt
			}
		}
	}
	return eds[best]
}

// MangaVolumeFile is where a volume's file is, as the last scan saw it.
type MangaVolumeFile struct {
	Path        string
	Size, Mtime int64
	Pages       int
}

// GetMangaVolumeFile finds a volume's file; nil when there is no such volume, or its file is gone.
func (s *Store) GetMangaVolumeFile(ctx context.Context, id string) (*MangaVolumeFile, error) {
	f, ok, err := one(ctx, s.db, func(rows row) (MangaVolumeFile, error) {
		var f MangaVolumeFile
		return f, rows.Scan(&f.Path, &f.Size, &f.Mtime, &f.Pages)
	}, `SELECT path, size, mtime, page_count FROM manga_volumes WHERE id = ? AND missing_since IS NULL`, id)
	if err != nil || !ok {
		return nil, err
	}
	return &f, nil
}

// MangaVolumeInside is a volume's pages and chapters, and which series it is of.
type MangaVolumeInside struct {
	SeriesID string
	Pages    []model.MangaPage
	Chapters []model.MangaChapter
	Mtime    int64
	Size     int64
}

// GetMangaVolumeInside reads a volume's pages; nil when there is no such volume.
func (s *Store) GetMangaVolumeInside(ctx context.Context, id string) (*MangaVolumeInside, error) {
	v, ok, err := one(ctx, s.db, func(rows row) (MangaVolumeInside, error) {
		var v MangaVolumeInside
		var pages, chapters string
		if err := rows.Scan(&v.SeriesID, &pages, &chapters, &v.Mtime, &v.Size); err != nil {
			return v, err
		}
		return v, errors.Join(json.Unmarshal([]byte(pages), &v.Pages), json.Unmarshal([]byte(chapters), &v.Chapters))
	}, `SELECT e.series_id, v.pages, v.chapters, v.mtime, v.size FROM manga_volumes v JOIN manga_editions e ON e.id = v.edition_id WHERE v.id = ? AND v.missing_since IS NULL`, id)
	if err != nil || !ok {
		return nil, err
	}
	return &v, nil
}

// SaveMangaProgress notes how far a profile is. An older word than the one kept changes
// nothing (a phone that was offline tells its evening after the web told its morning):
// saved is false then. A volume that was finished stays so while it is read again; only
// ForgetMangaProgress takes that back.
func (s *Store) SaveMangaProgress(ctx context.Context, scope, volume string, p model.MangaProgress) (saved bool, err error) {
	res, err := execSQL(ctx, s.db, `INSERT INTO manga_progress (scope_id, volume_id, page, finished, read_at) VALUES (?, ?, ?, ?, ?)
		ON CONFLICT (scope_id, volume_id) DO UPDATE SET page = excluded.page, finished = max(finished, excluded.finished), read_at = excluded.read_at WHERE excluded.read_at >= manga_progress.read_at`,
		scope, volume, p.Page, p.Finished, p.ReadAt.UTC().Format(TimeFormat))
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n > 0, err
}

// ForgetMangaProgress takes back what was noted of volumes: not read.
func (s *Store) ForgetMangaProgress(ctx context.Context, scope string, volumes []string) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for _, id := range volumes {
			if _, err := execSQL(ctx, tx, `DELETE FROM manga_progress WHERE scope_id = ? AND volume_id = ?`, scope, id); err != nil {
				return err
			}
		}
		return nil
	})
}

// FinishManga marks volumes read. One already finished keeps the time it was read.
func (s *Store) FinishManga(ctx context.Context, scope string, volumes []string) error {
	now := Now()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		for _, id := range volumes {
			if _, err := execSQL(ctx, tx, `INSERT INTO manga_progress (scope_id, volume_id, page, finished, read_at)
				SELECT ?, id, max(0, page_count - 1), 1, ? FROM manga_volumes WHERE id = ?
				ON CONFLICT (scope_id, volume_id) DO UPDATE SET page = excluded.page, finished = 1, read_at = excluded.read_at WHERE finished = 0`, scope, now, id); err != nil {
				return err
			}
		}
		return nil
	})
}

// MangaChoicesOf is how a profile reads a series.
func (s *Store) MangaChoicesOf(ctx context.Context, scope, series string) (model.MangaChoices, error) {
	c, _, err := one(ctx, s.db, func(rows row) (model.MangaChoices, error) {
		var c model.MangaChoices
		return c, rows.Scan(&c.Mode, &c.Direction, flag(&c.Shifted), &c.EditionID, flag(&c.Favorite))
	}, `SELECT mode, direction, shifted, edition_id, favorite FROM manga_series_choices WHERE scope_id = ? AND series_id = ?`, scope, series)
	return c, err
}

// SaveMangaChoices keeps how a profile reads a series.
func (s *Store) SaveMangaChoices(ctx context.Context, scope, series string, c model.MangaChoices) error {
	_, err := execSQL(ctx, s.db, `INSERT INTO manga_series_choices (scope_id, series_id, mode, direction, shifted, edition_id, favorite) VALUES (?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT (scope_id, series_id) DO UPDATE SET mode = excluded.mode, direction = excluded.direction, shifted = excluded.shifted, edition_id = excluded.edition_id, favorite = excluded.favorite`,
		scope, series, c.Mode, c.Direction, c.Shifted, c.EditionID, c.Favorite)
	return err
}

// AnimeByAniList finds the series and films of the library with these AniList ids.
func (s *Store) AnimeByAniList(ctx context.Context, ids []int) ([]model.MangaAnime, error) {
	if len(ids) == 0 {
		return nil, nil
	}
	ids = ids[:min(len(ids), 50)]
	args := make([]any, len(ids))
	for i, id := range ids {
		args[i] = strconv.Itoa(id)
	}
	return all(ctx, s.db, func(rows row) (model.MangaAnime, error) {
		var a model.MangaAnime
		return a, rows.Scan(&a.ID, &a.Type, &a.Title)
	}, `SELECT DISTINCT i.id, i.type, i.title FROM item_provider_ids p JOIN items i ON i.id = p.item_id
		WHERE p.provider = 'anilist' AND p.value IN (`+placeholders(len(ids))+`) AND i.type IN ('series', 'movie') AND i.is_virtual = 0 ORDER BY i.type DESC, i.title`, args...)
}
