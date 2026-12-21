package store

import (
	"context"
	"database/sql"
	"errors"
	"path/filepath"
	"sort"
	"strings"
	"time"
	"unicode"

	"github.com/roxy-media/roxy/server/internal/model"
)

// ReplaceSource writes a probed media source with its parts, streams and attachments in
// one transaction, replacing any previous rows for the same source id.
//
// ffprobe's own output (the last argument) is no longer kept: it was stored with every
// source and never read, and had grown to a third of the database (migration 0047).
func (s *Store) ReplaceSource(ctx context.Context, src *model.MediaSource, _ string) error {
	defer s.mediaChanged()
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()

	now := Now()
	// Which prober read it, and at which write (probe_version_at = probed_at): an older
	// build reading the file again sets probed_at and leaves these (SourcesToProbeAgain).
	// The chapters are kept with this read (chapters_at = probed_at: see SourcesWithoutChapters).
	if _, err := execSQL(ctx, tx, `INSERT INTO media_sources (id, item_id, name, container, size, duration_ms, bitrate, version_label, is_primary, probed_at,
			probe_version, probe_version_at, incomplete, playable_ms, chapters_at)
		VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
		ON CONFLICT(id) DO UPDATE SET item_id=excluded.item_id, name=excluded.name, container=excluded.container, size=excluded.size,
		duration_ms=excluded.duration_ms, bitrate=excluded.bitrate, version_label=excluded.version_label, is_primary=excluded.is_primary,
		probed_at=excluded.probed_at, probe_version=excluded.probe_version, probe_version_at=excluded.probe_version_at,
		incomplete=excluded.incomplete, playable_ms=excluded.playable_ms, chapters_at=excluded.chapters_at`,
		src.ID, src.ItemID, nullStr(src.Name), nullStr(src.Container), src.Size, src.DurationMs, nullInt64(src.Bitrate), nullStr(src.VersionLabel), boolInt(src.IsPrimary), now,
		model.ProbeRevision, now, boolInt(src.Incomplete), nullInt64(src.PlayableMs), now); err != nil {
		return err
	}
	// Raise the sidecar high-water mark past every sidecar number this ingest gives out
	// (it never goes down: see SidecarNextIndex).
	next := 0
	for _, st := range src.Streams {
		if st.IsExternal && st.Index+1 > next {
			next = st.Index + 1
		}
	}
	if next > 0 {
		if _, err := execSQL(ctx, tx, `UPDATE media_sources SET sidecar_next_index = MAX(sidecar_next_index, ?) WHERE id = ?`, next, src.ID); err != nil {
			return err
		}
	}
	// The audio fingerprints are slow to make, so they outlive a re-read of the same
	// file. Another file at the same path (a re-download, an upgrade) is another sound:
	// kept, they had intros and credits matched from the audio of the file that is gone.
	same, err := sameFiles(ctx, tx, src)
	if err != nil {
		return err
	}
	if !same {
		if _, err := execSQL(ctx, tx, `DELETE FROM audio_fingerprints WHERE source_id = ?`, src.ID); err != nil {
			return err
		}
	}
	for _, t := range []SQL{"media_parts", "media_streams", "attachments", "media_segments", "segment_detection", "media_chapters"} {
		if _, err := execSQL(ctx, tx, `DELETE FROM `+t+` WHERE source_id = ?`, src.ID); err != nil {
			return err
		}
	}
	for _, p := range src.Parts {
		if _, err := execSQL(ctx, tx, `INSERT INTO media_parts (id, source_id, part_index, path, size, mtime, duration_ms) VALUES (?,?,?,?,?,?,?)`,
			p.ID, src.ID, p.Index, p.Path, p.Size, p.ModTime.UTC().Format(TimeFormat), nullInt64(p.DurationMs)); err != nil {
			return err
		}
	}
	for _, st := range src.Streams {
		var extSize, extMtime any // NULL unless a sidecar's file details are known
		if st.IsExternal && !st.ExternalModTime.IsZero() {
			extSize, extMtime = st.ExternalSize, st.ExternalModTime.UTC().Format(TimeFormat)
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO media_streams (source_id, stream_index, type, codec, profile, level, bit_depth, pix_fmt, width, height, fps,
			color_primaries, color_transfer, color_space, range_type, dv_profile, channels, channel_layout, sample_rate, bitrate, language, title,
			is_default, is_forced, is_hearing_impaired, is_external, external_path, is_text_format, detected_language, external_size, external_mtime, external_index,
			display_width, display_height, dv_only, field_order, display_fps, variable_rate)
			VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)`,
			src.ID, st.Index, st.Type, st.Codec, nullStr(st.Profile), nullInt(st.Level), nullInt(st.BitDepth), nullStr(st.PixFmt), nullInt(st.Width), nullInt(st.Height), nullFloat(st.FPS),
			nullStr(st.ColorPrimaries), nullStr(st.ColorTransfer), nullStr(st.ColorSpace), nullStr(string(st.RangeType)), nullInt(st.DVProfile), nullInt(st.Channels), nullStr(st.ChannelLayout), nullInt(st.SampleRate), nullInt64(st.Bitrate), nullStr(st.Language), nullStr(st.Title),
			boolInt(st.IsDefault), boolInt(st.IsForced), boolInt(st.IsHearingImpaired), boolInt(st.IsExternal), nullStr(st.ExternalPath), boolInt(st.IsTextFormat), nullStr(st.DetectedLanguage), extSize, extMtime, intPtrNull(st.ExternalIndex),
			nullInt(st.DisplayWidth), nullInt(st.DisplayHeight), boolInt(st.DVOnly), nullStr(st.FieldOrder), nullFloat(st.DisplayFPS), boolInt(st.VariableRate)); err != nil {
			return err
		}
	}
	for _, a := range src.Attachments {
		var at sql.NullString
		if a.ExtractedAt != nil {
			at = nullStr(a.ExtractedAt.UTC().Format(TimeFormat))
		}
		if _, err := execSQL(ctx, tx, `INSERT INTO attachments (source_id, stream_index, filename, mime, extracted_path, extracted_at) VALUES (?,?,?,?,?,?)`,
			src.ID, a.Index, a.Filename, nullStr(a.Mime), nullStr(a.ExtractedPath), at); err != nil {
			return err
		}
	}
	for _, sg := range src.Segments {
		if _, err := execSQL(ctx, tx, `INSERT INTO media_segments (source_id, type, start_ms, end_ms, origin) VALUES (?,?,?,?,?)
			ON CONFLICT(source_id, type) DO UPDATE SET start_ms = excluded.start_ms, end_ms = excluded.end_ms, origin = excluded.origin`,
			src.ID, sg.Type, sg.StartMs, sg.EndMs, sg.Origin); err != nil {
			return err
		}
	}
	if err := insertChapters(ctx, tx, src.ID, src.Chapters); err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) GetSource(ctx context.Context, id string) (*model.MediaSource, error) {
	srcs, err := s.querySources(ctx, `SELECT `+sourceCols+` FROM media_sources WHERE id = ?`, id)
	if err != nil || len(srcs) == 0 {
		return nil, err
	}
	return &srcs[0], nil
}

// SourcesForItem is the item's media sources, primary first.
func (s *Store) SourcesForItem(ctx context.Context, itemID string) ([]model.MediaSource, error) {
	m, err := s.SourcesForItems(ctx, []string{itemID})
	return m[itemID], err
}

// SourcesForItems is SourcesForItem for a whole page of items in a fixed number of
// queries (sources, then parts, streams, attachments and segments for all of them),
// where looping SourcesForItem cost five queries per source.
func (s *Store) SourcesForItems(ctx context.Context, itemIDs []string) (map[string][]model.MediaSource, error) {
	out := map[string][]model.MediaSource{}
	for _, ids := range chunks(itemIDs) {
		srcs, err := s.querySources(ctx, `SELECT `+sourceCols+` FROM media_sources WHERE item_id IN (`+placeholders(len(ids))+`) ORDER BY is_primary DESC, name`, anys(ids)...)
		if err != nil {
			return nil, err
		}
		for _, src := range srcs {
			out[src.ItemID] = append(out[src.ItemID], src)
		}
	}
	return out, nil
}

const sourceCols = `id, item_id, name, container, size, duration_ms, bitrate, version_label, is_primary, incomplete, playable_ms`

// querySources reads media_sources rows (sourceCols, in order) and loads their children.
func (s *Store) querySources(ctx context.Context, query SQL, args ...any) ([]model.MediaSource, error) {
	var srcs []model.MediaSource
	if err := each(ctx, s.db, func(rows row) error {
		var src model.MediaSource
		var name, container, label sql.NullString
		var bitrate, playable sql.NullInt64
		var primary, incomplete int
		if err := rows.Scan(&src.ID, &src.ItemID, &name, &container, &src.Size, &src.DurationMs, &bitrate, &label, &primary, &incomplete, &playable); err != nil {
			return err
		}
		src.Name, src.Container, src.VersionLabel, src.Bitrate, src.IsPrimary = name.String, container.String, label.String, bitrate.Int64, primary == 1
		src.Incomplete, src.PlayableMs = incomplete == 1, playable.Int64
		srcs = append(srcs, src)
		return nil
	}, query, args...); err != nil {
		return nil, err
	}
	ptrs := make([]*model.MediaSource, len(srcs))
	for i := range srcs {
		ptrs[i] = &srcs[i]
	}
	if err := s.loadSourcesChildren(ctx, ptrs); err != nil {
		return nil, err
	}
	return srcs, nil
}

// chunks splits ids into IN-list sized groups (well under SQLite's parameter limit).
func chunks(ids []string) [][]string {
	const size = 500
	var out [][]string
	for len(ids) > size {
		out = append(out, ids[:size])
		ids = ids[size:]
	}
	if len(ids) > 0 {
		out = append(out, ids)
	}
	return out
}

func anys(ids []string) []any {
	out := make([]any, len(ids))
	for i, id := range ids {
		out[i] = id
	}
	return out
}

// FindSourceByPathStem returns the source whose first part's file name (without
// extension) equals stem. Used by the /stream/{name} convenience route.
func (s *Store) FindSourceByPathStem(ctx context.Context, stem string) (*model.MediaSource, error) {
	found := ""
	if err := each(ctx, s.db, func(rows row) error {
		var id, p string
		if err := rows.Scan(&id, &p); err != nil {
			return err
		}
		base := filepath.Base(p)
		if strings.EqualFold(strings.TrimSuffix(base, filepath.Ext(base)), stem) {
			found = id
			return errEnough
		}
		return nil
	}, `SELECT source_id, path FROM media_parts WHERE part_index = 0`); err != nil || found == "" {
		return nil, err
	}
	return s.GetSource(ctx, found)
}

// ItemGUIDForPath is the GUID of the item a media file is recorded under, or "" when the
// file is not in the library.
func (s *Store) ItemGUIDForPath(ctx context.Context, path string) (string, error) {
	var guid string
	err := queryRowSQL(ctx, s.db, `SELECT i.guid FROM media_parts mp JOIN media_sources ms ON ms.id = mp.source_id
		JOIN items i ON i.id = ms.item_id WHERE mp.path = ? LIMIT 1`, path).Scan(&guid)
	if errors.Is(err, sql.ErrNoRows) {
		return "", nil
	}
	return guid, err
}

// RankVersions orders an item's versions (several files of one film or episode): the one
// with the widest picture first, then the tallest, then by name, and marks only that one
// primary, which is the one the apps play. A single version is simply primary. Width,
// as the version labels go by (resolutionClass): by height, a 720x576 DVD beat a
// 1280x536 widescreen 720p encode, so the apps played the version labelled lower.
//
// A version whose label says 3D ("3D_FTAB", "Half SBS") or names it a trailer, a teaser or
// a sample ("Film (2019) trailer") comes after every other: a 3D file of the film's width
// (its name sorting first) and a stray 4K trailer named after the film played by default.
func (s *Store) RankVersions(ctx context.Context, itemID string) error {
	defer s.mediaChanged()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		type version struct {
			id, name, label string
			w, h            int
		}
		vs, err := all(ctx, tx, func(r row) (version, error) {
			var v version
			err := r.Scan(&v.id, &v.name, &v.label, &v.w, &v.h)
			return v, err
		}, `SELECT ms.id, COALESCE(ms.name, ''), COALESCE(ms.version_label, ''), COALESCE(MAX(st.width), 0), COALESCE(MAX(st.height), 0)
			FROM media_sources ms LEFT JOIN media_streams st ON st.source_id = ms.id AND st.type = 'video'
			WHERE ms.item_id = ? GROUP BY ms.id`, itemID)
		if err != nil || len(vs) == 0 {
			return err
		}
		sort.SliceStable(vs, func(i, j int) bool {
			a, b := vs[i], vs[j]
			if la, lb := lesserVersion(a.label), lesserVersion(b.label); la != lb {
				return lb
			}
			if a.w != b.w {
				return a.w > b.w
			}
			if a.h != b.h {
				return a.h > b.h
			}
			return a.name < b.name
		})
		_, err = execSQL(ctx, tx, `UPDATE media_sources SET is_primary = CASE WHEN id = ? THEN 1 ELSE 0 END WHERE item_id = ?`, vs[0].id, itemID)
		return err
	})
}

// lesserVersions are the words of a version's label that make it no film to play first:
// 3D (Jellyfin's 3D formats) and what is not the film at all.
var lesserVersions = map[string]bool{"3d": true, "sbs": true, "hsbs": true, "fsbs": true, "tab": true, "htab": true, "ftab": true, "mvc": true,
	"trailer": true, "teaser": true, "sample": true}

// lesserVersion says whether a version's label holds one of lesserVersions as a word.
func lesserVersion(label string) bool {
	for _, w := range strings.FieldsFunc(strings.ToLower(label), func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsDigit(r) }) {
		if lesserVersions[w] {
			return true
		}
	}
	return false
}

func (s *Store) GetPartByPath(ctx context.Context, path string) (*model.MediaPart, error) {
	var p model.MediaPart
	var mtime string
	var dur sql.NullInt64
	err := queryRowSQL(ctx, s.db, `SELECT id, source_id, part_index, path, size, mtime, duration_ms FROM media_parts WHERE path = ?`, path).
		Scan(&p.ID, &p.SourceID, &p.Index, &p.Path, &p.Size, &mtime, &dur)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	p.ModTime = ParseTime(mtime)
	p.DurationMs = dur.Int64
	return &p, nil
}

// ListPartPaths is the files a library's scan answers for (path -> source id): those in
// its folder, and those of its titles in no library's folder (a library whose folder
// moved keeps its old paths until its scan finds them gone). A file in another library's
// folder is that library's, whatever title it is recorded under: they were listed by the
// title's library, so a title an older release had made one item across two libraries
// (the same id tag in both) listed the other library's file too, and a scan of this one
// alone took it for removed and deleted its record.
func (s *Store) ListPartPaths(ctx context.Context, libraryID int64) (map[string]string, error) {
	parts, err := s.libraryParts(ctx, libraryID)
	if err != nil {
		return nil, err
	}
	out := make(map[string]string, len(parts))
	for p, lp := range parts {
		out[p] = lp.source
	}
	return out, nil
}

// ListPartsFiledElsewhere is the files of a library (as ListPartPaths lists them) recorded
// under a title of another library: an older release's one item for the same id tag in
// two libraries. Its scan ingests them again, so each is filed under a title of its own
// library; left as they were, unchanged files are never looked at again and the title
// stayed missing from this library for good.
func (s *Store) ListPartsFiledElsewhere(ctx context.Context, libraryID int64) (map[string]bool, error) {
	parts, err := s.libraryParts(ctx, libraryID)
	if err != nil {
		return nil, err
	}
	out := map[string]bool{}
	for p, lp := range parts {
		if lp.itemLibrary != libraryID {
			out[p] = true
		}
	}
	return out, nil
}

// libraryPart is a file a library answers for: its source, and the library of the title
// it is recorded under.
type libraryPart struct {
	source      string
	itemLibrary int64
}

// libraryParts is the files a library answers for (see ListPartPaths).
func (s *Store) libraryParts(ctx context.Context, libraryID int64) (map[string]libraryPart, error) {
	roots, err := libraryRoots(ctx, s.db)
	if err != nil {
		return nil, err
	}
	root, ok := roots[libraryID]
	if !ok {
		return map[string]libraryPart{}, nil
	}
	out := map[string]libraryPart{}
	if err := each(ctx, s.db, func(rows row) error {
		var p string
		var lp libraryPart
		if err := rows.Scan(&p, &lp.source, &lp.itemLibrary); err != nil {
			return err
		}
		if owner := ownerOf(p, roots); owner == libraryID || owner == 0 && lp.itemLibrary == libraryID {
			out[p] = lp
		}
		return nil
	}, `SELECT mp.path, mp.source_id, i.library_id FROM media_parts mp
		JOIN media_sources ms ON ms.id = mp.source_id JOIN items i ON i.id = ms.item_id
		WHERE i.library_id = ? OR `+underDirOf("mp.path"), append([]any{libraryID}, underDirArgs(root)...)...); err != nil {
		return nil, err
	}
	return out, nil
}

// libraryRoot is a library's folder; false when there is no such library.
func (s *Store) libraryRoot(ctx context.Context, libraryID int64) (string, bool, error) {
	roots, err := libraryRoots(ctx, s.db)
	if err != nil {
		return "", false, err
	}
	root, ok := roots[libraryID]
	return root, ok, nil
}

// libraryRoots is every library's folder (id -> root).
func libraryRoots(ctx context.Context, r runner) (map[int64]string, error) {
	roots := map[int64]string{}
	err := each(ctx, r, func(rows row) error {
		var id int64
		var root string
		if err := rows.Scan(&id, &root); err != nil {
			return err
		}
		roots[id] = root
		return nil
	}, `SELECT id, root FROM libraries`)
	return roots, err
}

// ownerOf is the library whose folder holds path: the deepest such folder (a library in
// another's folder holds its own files), 0 for none.
func ownerOf(path string, roots map[int64]string) int64 {
	var owner int64
	longest := -1
	for id, root := range roots {
		r := strings.TrimRight(root, `\/`)
		if (path == r || strings.HasPrefix(path, r+"/") || strings.HasPrefix(path, r+`\`)) && len(r) > longest {
			owner, longest = id, len(r)
		}
	}
	return owner
}

// SidecarStat is a sidecar subtitle file as recorded at ingest: its size and modification
// time (TimeFormat; "" when not recorded yet).
type SidecarStat struct {
	Size    int64
	ModTime string
}

// ListSidecarStats maps each source of a library to its recorded sidecar subtitle files,
// so a scan can tell when sidecars were added, removed, renamed or replaced beside a
// video that did not change itself. A library's sources are those of its titles and
// those of the files in its folder (ListPartPaths: a file of its folder recorded under
// another library's title is looked at by its scan).
func (s *Store) ListSidecarStats(ctx context.Context, libraryID int64) (map[string]map[string]SidecarStat, error) {
	root, ok, err := s.libraryRoot(ctx, libraryID)
	if err != nil || !ok {
		return map[string]map[string]SidecarStat{}, err
	}
	out := map[string]map[string]SidecarStat{}
	if err := each(ctx, s.db, func(rows row) error {
		var id, p string
		var st SidecarStat
		if err := rows.Scan(&id, &p, &st.Size, &st.ModTime); err != nil {
			return err
		}
		if out[id] == nil {
			out[id] = map[string]SidecarStat{}
		}
		out[id][p] = st
		return nil
	}, `SELECT st.source_id, st.external_path, COALESCE(st.external_size, 0), COALESCE(st.external_mtime, '') FROM media_streams st
		JOIN media_sources ms ON ms.id = st.source_id JOIN items i ON i.id = ms.item_id
		WHERE (i.library_id = ? OR ms.id IN (SELECT mp.source_id FROM media_parts mp WHERE `+underDirOf("mp.path")+`))
		AND st.is_external = 1 AND st.external_path IS NOT NULL AND st.external_path <> ''`, append([]any{libraryID}, underDirArgs(root)...)...); err != nil {
		return nil, err
	}
	return out, nil
}

// SourceProbedAt is when each of a library's sources (as ListSidecarStats reads them) was
// last ingested (source id -> time).
func (s *Store) SourceProbedAt(ctx context.Context, libraryID int64) (map[string]time.Time, error) {
	root, ok, err := s.libraryRoot(ctx, libraryID)
	if err != nil || !ok {
		return map[string]time.Time{}, err
	}
	out := map[string]time.Time{}
	if err := each(ctx, s.db, func(rows row) error {
		var id, at string
		if err := rows.Scan(&id, &at); err != nil {
			return err
		}
		out[id] = ParseTime(at)
		return nil
	}, `SELECT ms.id, COALESCE(ms.probed_at, '') FROM media_sources ms JOIN items i ON i.id = ms.item_id
		WHERE i.library_id = ? OR ms.id IN (SELECT mp.source_id FROM media_parts mp WHERE `+underDirOf("mp.path")+`)`, append([]any{libraryID}, underDirArgs(root)...)...); err != nil {
		return nil, err
	}
	return out, nil
}

// RemapSubtitleChoices moves every profile's saved subtitle choice for an item from a
// sidecar's old number to its new one (moved: old -> new), in one go (so a chain of
// moves cannot apply twice).
func (s *Store) RemapSubtitleChoices(ctx context.Context, guid string, moved map[int]int) error {
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()

	type change struct {
		scope string
		to    int
	}
	var changes []change
	if err := each(ctx, tx, func(rows row) error {
		var scope string
		var n int
		if err := rows.Scan(&scope, &n); err != nil {
			return err
		}
		if to, ok := moved[n]; ok {
			changes = append(changes, change{scope, to})
		}
		return nil
	}, `SELECT scope_id, subtitle_stream_index FROM user_item_data WHERE item_guid = ? AND subtitle_stream_index IS NOT NULL`, guid); err != nil {
		return err
	}
	for _, c := range changes {
		// (The key is the same track's: it is now made for the new number.)
		if _, err := execSQL(ctx, tx, `UPDATE user_item_data SET subtitle_stream_index = ?,
			subtitle_stream_key_for = CASE WHEN subtitle_stream_key_for IS NULL THEN NULL ELSE ? END WHERE scope_id = ? AND item_guid = ?`, c.to, c.to, c.scope, guid); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// RecordSidecarStat fills in a sidecar's size and modification time where none is
// recorded (rows from before they were kept), without re-ingesting its video.
func (s *Store) RecordSidecarStat(ctx context.Context, sourceID, path string, size int64, modTime time.Time) error {
	defer s.mediaChanged()
	_, err := execSQL(ctx, s.db, `UPDATE media_streams SET external_size = ?, external_mtime = ?
		WHERE source_id = ? AND external_path = ? AND is_external = 1 AND external_mtime IS NULL`,
		size, modTime.UTC().Truncate(time.Millisecond).Format(TimeFormat), sourceID, path)
	return err
}

// ItemPath is a media file and the item (movie or episode) it belongs to.
type ItemPath struct {
	ItemID string
	Path   string
}

// PathsUnder lists the media files of an item: a movie's own, or every episode's under a
// series (for reading .nfo files and artwork next to them).
func (s *Store) PathsUnder(ctx context.Context, itemID string) ([]ItemPath, error) {
	var out []ItemPath
	if err := each(ctx, s.db, func(rows row) error {
		var p ItemPath
		if err := rows.Scan(&p.ItemID, &p.Path); err != nil {
			return err
		}
		out = append(out, p)
		return nil
	}, `WITH RECURSIVE tree(id) AS (
			SELECT id FROM items WHERE id = ?
			UNION ALL
			SELECT i.id FROM items i JOIN tree t ON i.parent_id = t.id
		)
		SELECT ms.item_id, mp.path FROM media_parts mp JOIN media_sources ms ON ms.id = mp.source_id
		WHERE ms.item_id IN (SELECT id FROM tree) ORDER BY mp.path`, itemID); err != nil {
		return nil, err
	}
	return out, nil
}

// SourceIDsUnder lists the media source ids of an item and everything under it.
func (s *Store) SourceIDsUnder(ctx context.Context, itemID string) ([]string, error) {
	var out []string
	if err := each(ctx, s.db, func(rows row) error {
		var id string
		if err := rows.Scan(&id); err != nil {
			return err
		}
		out = append(out, id)
		return nil
	}, `WITH RECURSIVE tree(id) AS (
			SELECT id FROM items WHERE id = ?
			UNION ALL
			SELECT i.id FROM items i JOIN tree t ON i.parent_id = t.id
		)
		SELECT ms.id FROM media_sources ms WHERE ms.item_id IN (SELECT id FROM tree)`, itemID); err != nil {
		return nil, err
	}
	return out, nil
}

// AllSourceIDs lists every media source id, newest items first.
// ToneMappedSourceIDs lists the sources whose video is made SDR wherever the server makes
// a picture of it (model.MediaStream.NeedsToneMapping, said in SQL): HDR10's or HLG's
// light, or Dolby Vision alone. Seek previews made of them before previews were
// tone-mapped are made again (trickplay).
func (s *Store) ToneMappedSourceIDs(ctx context.Context) ([]string, error) {
	return all(ctx, s.db, value[string], `SELECT DISTINCT source_id FROM media_streams WHERE type = 'video'
		AND (color_transfer IN ('smpte2084', 'arib-std-b67') OR dv_only = 1 OR (range_type = 'DV' AND dv_profile = 5))`)
}

func (s *Store) AllSourceIDs(ctx context.Context) ([]string, error) {
	var out []string
	if err := each(ctx, s.db, func(rows row) error {
		var id string
		if err := rows.Scan(&id); err != nil {
			return err
		}
		out = append(out, id)
		return nil
	}, `SELECT ms.id FROM media_sources ms JOIN items i ON i.id = ms.item_id ORDER BY i.date_created DESC`); err != nil {
		return nil, err
	}
	return out, nil
}

// SidecarNextIndex is the lowest stream number a new sidecar subtitle of the source may
// take: above every number its sidecars have ever had (0 for none yet, or no source). A
// saved subtitle choice is a stream number, so a number is never reused for another file.
func (s *Store) SidecarNextIndex(ctx context.Context, sourceID string) (int, error) {
	var n int
	err := queryRowSQL(ctx, s.db, `SELECT sidecar_next_index FROM media_sources WHERE id = ?`, sourceID).Scan(&n)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, nil
	}
	return n, err
}

func (s *Store) DeleteSource(ctx context.Context, id string) error {
	defer s.mediaChanged()
	_, err := execSQL(ctx, s.db, `DELETE FROM media_sources WHERE id = ?`, id)
	return err
}

// loadSourcesChildren fills parts, streams, attachments and segments for srcs, a fixed
// number of queries per IN-list chunk however many sources there are.
func (s *Store) loadSourcesChildren(ctx context.Context, srcs []*model.MediaSource) error {
	byID := map[string]*model.MediaSource{}
	ids := make([]string, 0, len(srcs))
	for _, src := range srcs {
		byID[src.ID] = src
		ids = append(ids, src.ID)
	}
	for _, chunk := range chunks(ids) {
		in, args := placeholders(len(chunk)), anys(chunk)
		if err := s.eachRow(ctx, `SELECT source_id, id, part_index, path, size, mtime, duration_ms FROM media_parts WHERE source_id IN (`+in+`) ORDER BY source_id, part_index`, args, func(rows row) error {
			var p model.MediaPart
			var mtime string
			var dur sql.NullInt64
			if err := rows.Scan(&p.SourceID, &p.ID, &p.Index, &p.Path, &p.Size, &mtime, &dur); err != nil {
				return err
			}
			p.ModTime = ParseTime(mtime)
			p.DurationMs = dur.Int64
			src := byID[p.SourceID]
			src.Parts = append(src.Parts, p)
			return nil
		}); err != nil {
			return err
		}
		if err := s.eachRow(ctx, `SELECT source_id, stream_index, type, codec, profile, level, bit_depth, pix_fmt, width, height, fps,
		color_primaries, color_transfer, color_space, range_type, dv_profile, channels, channel_layout, sample_rate, bitrate, language, title,
		is_default, is_forced, is_hearing_impaired, is_external, external_path, is_text_format, detected_language, external_size, external_mtime, external_index,
		display_width, display_height, dv_only, field_order, display_fps, variable_rate FROM media_streams WHERE source_id IN (`+in+`) ORDER BY source_id, stream_index`, args, func(rows row) error {
			var st model.MediaStream
			var profile, pixFmt, prim, trc, space, rng, layout, lang, title, extPath, detected, extMtime, fieldOrder sql.NullString
			var extSize, extIndex sql.NullInt64
			var level, depth, w, h, dv, ch, sr, dw, dh sql.NullInt64
			var fps, displayFPS sql.NullFloat64
			var br sql.NullInt64
			var def, forced, hi, ext, text, dvOnly, variable int
			if err := rows.Scan(&st.SourceID, &st.Index, &st.Type, &st.Codec, &profile, &level, &depth, &pixFmt, &w, &h, &fps,
				&prim, &trc, &space, &rng, &dv, &ch, &layout, &sr, &br, &lang, &title, &def, &forced, &hi, &ext, &extPath, &text, &detected, &extSize, &extMtime, &extIndex,
				&dw, &dh, &dvOnly, &fieldOrder, &displayFPS, &variable); err != nil {
				return err
			}
			st.DisplayWidth, st.DisplayHeight, st.DVOnly = int(dw.Int64), int(dh.Int64), dvOnly == 1
			st.Profile, st.PixFmt, st.ColorPrimaries, st.ColorTransfer, st.ColorSpace = profile.String, pixFmt.String, prim.String, trc.String, space.String
			st.RangeType = model.RangeType(rng.String)
			st.ChannelLayout, st.Language, st.Title, st.ExternalPath = layout.String, lang.String, title.String, extPath.String
			st.DetectedLanguage, st.FieldOrder = detected.String, fieldOrder.String
			st.ExternalIndex = ptrInt(extIndex)
			if extMtime.Valid {
				if t, err := time.Parse(TimeFormat, extMtime.String); err == nil {
					st.ExternalSize, st.ExternalModTime = extSize.Int64, t
				}
			}
			st.Level, st.BitDepth, st.Width, st.Height, st.DVProfile, st.Channels, st.SampleRate = int(level.Int64), int(depth.Int64), int(w.Int64), int(h.Int64), int(dv.Int64), int(ch.Int64), int(sr.Int64)
			st.FPS, st.Bitrate, st.DisplayFPS, st.VariableRate = fps.Float64, br.Int64, displayFPS.Float64, variable == 1
			st.IsDefault, st.IsForced, st.IsHearingImpaired, st.IsExternal, st.IsTextFormat = def == 1, forced == 1, hi == 1, ext == 1, text == 1
			src := byID[st.SourceID]
			src.Streams = append(src.Streams, st)
			return nil
		}); err != nil {
			return err
		}
		if err := s.eachRow(ctx, `SELECT source_id, stream_index, filename, mime, extracted_path, extracted_at FROM attachments WHERE source_id IN (`+in+`) ORDER BY source_id, stream_index`, args, func(rows row) error {
			var a model.Attachment
			var mime, path, at sql.NullString
			if err := rows.Scan(&a.SourceID, &a.Index, &a.Filename, &mime, &path, &at); err != nil {
				return err
			}
			a.Mime, a.ExtractedPath = mime.String, path.String
			if at.Valid {
				if t := ParseTime(at.String); !t.IsZero() {
					a.ExtractedAt = &t
				}
			}
			src := byID[a.SourceID]
			src.Attachments = append(src.Attachments, a)
			return nil
		}); err != nil {
			return err
		}
		if err := s.eachRow(ctx, `SELECT source_id, type, start_ms, end_ms, origin FROM media_segments WHERE source_id IN (`+in+`) ORDER BY source_id, start_ms`, args, func(rows row) error {
			var sg model.MediaSegment
			var sourceID string
			if err := rows.Scan(&sourceID, &sg.Type, &sg.StartMs, &sg.EndMs, &sg.Origin); err != nil {
				return err
			}
			src := byID[sourceID]
			src.Segments = append(src.Segments, sg)
			return nil
		}); err != nil {
			return err
		}
	}
	return nil
}

// eachRow runs query on the database and calls fn for every row (each, in the form this
// file's readers were written for).
func (s *Store) eachRow(ctx context.Context, query SQL, args []any, fn func(row) error) error {
	return each(ctx, s.db, fn, query, args...)
}

// SetAttachmentsExtracted records where a source's attachments were extracted to, for the
// ones that have a path. Used when a request had to extract them itself: without it every
// later request for a font found none recorded and went through extraction again.
func (s *Store) SetAttachmentsExtracted(ctx context.Context, sourceID string, atts []model.Attachment) error {
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, a := range atts {
		if a.ExtractedPath == "" {
			continue
		}
		var at sql.NullString
		if a.ExtractedAt != nil {
			at = nullStr(a.ExtractedAt.UTC().Format(TimeFormat))
		}
		if _, err := execSQL(ctx, tx, `UPDATE attachments SET extracted_path = ?, extracted_at = ? WHERE source_id = ? AND stream_index = ?`,
			a.ExtractedPath, at, sourceID, a.Index); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// sameFiles reports whether src's parts are the files recorded for the source now: the
// same paths, sizes and modification times, in order.
func sameFiles(ctx context.Context, tx *sql.Tx, src *model.MediaSource) (bool, error) {
	n := 0
	same := true
	if err := each(ctx, tx, func(rows row) error {
		var path, mtime string
		var size int64
		if err := rows.Scan(&path, &size, &mtime); err != nil {
			return err
		}
		if n >= len(src.Parts) || src.Parts[n].Path != path || src.Parts[n].Size != size || src.Parts[n].ModTime.UTC().Format(TimeFormat) != mtime {
			same = false
		}
		n++
		return nil
	}, `SELECT path, size, mtime FROM media_parts WHERE source_id = ? ORDER BY part_index`, src.ID); err != nil {
		return false, err
	}
	return same && n == len(src.Parts), nil
}

// ProbeAgain is a file the library read with an older prober than this build's.
type ProbeAgain struct {
	SourceID  string
	Path      string
	LibraryID int64
}

// toProbeAgain is the condition on media_sources ms of a source read by an older
// prober: before the revision of this build, or by an older build since (it set
// probed_at and left probe_version_at as it was).
const toProbeAgain SQL = `(ms.probe_version < ? OR ms.probe_version_at IS NOT ms.probed_at)`

// SourcesToProbeAgain is the next at most limit files, after the source after (by id),
// that were read by an older prober than this build's and are one file each.
func (s *Store) SourcesToProbeAgain(ctx context.Context, after string, limit int) ([]ProbeAgain, error) {
	return all(ctx, s.db, func(r row) (ProbeAgain, error) {
		var p ProbeAgain
		err := r.Scan(&p.SourceID, &p.Path, &p.LibraryID)
		return p, err
	}, `SELECT ms.id, mp.path, i.library_id FROM media_sources ms
		JOIN media_parts mp ON mp.source_id = ms.id
		JOIN items i ON i.id = ms.item_id
		WHERE `+toProbeAgain+` AND ms.id > ?
			AND (SELECT COUNT(*) FROM media_parts p2 WHERE p2.source_id = ms.id) = 1
		ORDER BY ms.id LIMIT ?`, model.ProbeRevision, after, limit)
}

// CountSourcesToProbeAgain is how many files were read by an older prober than this
// build's.
func (s *Store) CountSourcesToProbeAgain(ctx context.Context) (int, error) {
	n, _, err := one(ctx, s.db, value[int], `SELECT COUNT(*) FROM media_sources ms WHERE `+toProbeAgain, model.ProbeRevision)
	return n, err
}
