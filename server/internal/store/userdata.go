package store

import (
	"context"
	"database/sql"
	"errors"
	"math"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

// UserItemData is per-user watch state, keyed by the item's stable GUID so re-matching
// or re-importing an item never loses history (lesson from Plex's metadata_item_settings).
type UserItemData struct {
	UserID              string
	ItemGUID            string
	PositionMs          int64
	PlayCount           int
	Played              bool
	IsFavorite          bool
	LastPlayedAt        time.Time
	AudioStreamIndex    *int
	SubtitleStreamIndex *int
}

func (s *Store) GetUserItemData(ctx context.Context, userID, guid string) (*UserItemData, error) {
	var d UserItemData
	var played, fav int
	var last sql.NullString
	var audio, sub sql.NullInt64
	err := queryRowSQL(ctx, s.db, `SELECT scope_id, item_guid, position_ms, play_count, played, is_favorite, last_played_at, `+savedAudio+`, `+savedSubtitle+`
		FROM user_item_data WHERE scope_id = ? AND item_guid = ?`, userID, guid).
		Scan(&d.UserID, &d.ItemGUID, &d.PositionMs, &d.PlayCount, &played, &fav, &last, &audio, &sub)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	d.Played, d.IsFavorite = played == 1, fav == 1
	d.LastPlayedAt = ParseTime(last.String)
	d.AudioStreamIndex, d.SubtitleStreamIndex = ptrInt(audio), ptrInt(sub)
	return &d, nil
}

// RewatchMinMs is how far into a watched item a new viewing must get before it counts
// as a rewatch. Past it, the item stops being watched and becomes "in progress" at the
// new position (its play count is kept; finishing it again counts another play).
// Before it, the report is a peek: the item stays watched with no resume point, so an
// episode opened by mistake doesn't lose its tick.
const RewatchMinMs = 30_000

// SetProgress records a playback position (and track selections) for a user/item.
// On a watched item it follows [RewatchMinMs]: a watched item is never also part-way,
// which used to show "Watched" in the episode list and "Resume" on Home at once.
func (s *Store) SetProgress(ctx context.Context, userID, guid string, positionMs int64, audio, sub *int) error {
	_, err := s.setProgress(ctx, userID, guid, positionMs, audio, sub, "", RewatchMinMs, 0)
	return err
}

// SetProgressMin is SetProgress with the item's own minimum resume point [minMs] (see
// MinResumeMs): a position before it is a peek, kept as no resume point at all; a watched
// item stays watched, an unwatched one keeps nothing (it does not land in Continue
// Watching), and neither moves in history (last played is left as it was). With asOf set
// it applies as SetProgressAsOf does.
func (s *Store) SetProgressMin(ctx context.Context, userID, guid string, asOf *time.Time, positionMs, minMs int64, audio, sub *int) (bool, error) {
	stamp := ""
	if asOf != nil {
		stamp = asOfStamp(*asOf)
	}
	return s.setProgress(ctx, userID, guid, positionMs, audio, sub, stamp, minMs, minMs)
}

// SetProgressMinFrom is SetProgressMin for a report that names the file playing: its
// tracks are the ones chosen, and when the item has that file no more the choice saved
// before stays (see PlayedFile). [rewatchMs] is how far into an item the store has as watched the
// position must be to begin a rewatch: [minMs] for a viewer who knew it was watched, more
// for one who did not (see UnknowingRewatchMs).
func (s *Store) SetProgressMinFrom(ctx context.Context, userID, guid string, file PlayedFile, asOf *time.Time, positionMs, minMs, rewatchMs int64, audio, sub *int) (bool, error) {
	stamp := ""
	if asOf != nil {
		stamp = asOfStamp(*asOf)
	}
	return s.setProgressRewatch(ctx, userID, guid, file, positionMs, audio, sub, stamp, minMs, minMs, max(rewatchMs, minMs))
}

// PlayedFile is the file a report was made from: the version's id, and the file's size as
// the player was told it (0: not said). The zero value says nothing: the item's primary
// version is meant.
type PlayedFile struct {
	SourceID string
	Size     int64
}

// UnknowingRewatchMs is where a rewatch begins for a viewer who did not know the item was
// watched: a phone that played its download from what it had last read, while the item
// was finished on another device (offline audit OA-1, 2026-12-20: a minute of an episode
// finished at home, played on the plane from a stale copy, made it "in progress" again on
// every device). Half of the item's length: a viewing that went that far is a rewatch
// whatever the viewer knew, a shorter one leaves the item watched. With no length known,
// never: nothing says how far it went.
func UnknowingRewatchMs(runtimeMs, minMs int64) int64 {
	if runtimeMs <= 0 {
		return math.MaxInt64
	}
	return max(minMs, runtimeMs/2)
}

// MinResumeMs is the minimum resume point for an item [runtimeMs] long (Jellyfin's
// MinResumePct 5%, capped at 2 minutes so stopping 7 minutes into a film still resumes),
// never under [RewatchMinMs]; [RewatchMinMs] when the length is unknown.
func MinResumeMs(runtimeMs int64) int64 {
	if runtimeMs <= 0 {
		return RewatchMinMs
	}
	return max(RewatchMinMs, min(runtimeMs*5/100, 120_000))
}

// ShortItemMs: an item shorter than this keeps no resume point (Jellyfin's
// MinResumeDurationSeconds): past its minimum it counts as watched.
const ShortItemMs = 300_000

// SetProgressAsOf is SetProgress for a report made at [at] and sent later (a phone
// replaying what it watched offline): it applies only if nothing newer was recorded for
// the item meanwhile (last_played_at not after at). The check is part of the same
// statement, so a live report from another device cannot land between a separate check
// and the write and then be wound back. False when it was not applied.
func (s *Store) SetProgressAsOf(ctx context.Context, userID, guid string, at time.Time, positionMs int64, audio, sub *int) (bool, error) {
	return s.setProgress(ctx, userID, guid, positionMs, audio, sub, asOfStamp(at), RewatchMinMs, 0)
}

// asOfStamp is the stored form of a replayed report's time, which is both what it is
// compared against and what it records as last_played_at: the activity happened then,
// not when the phone got round to sending it. Recording the arrival time instead made a
// later replay of activity that really was newer look older and get dropped. A time in
// the future (a device clock running fast) is taken as now, so it cannot outrank
// reports made after it.
func asOfStamp(at time.Time) string {
	if now := time.Now(); at.After(now) {
		at = now
	}
	return at.UTC().Format(TimeFormat)
}

// stampOr is the last_played_at a write records: the report's own time for a replay,
// now for a live report.
func stampOr(asOf string) string {
	if asOf != "" {
		return asOf
	}
	return Now()
}

// unlessNewer is the upsert condition for the AsOf writes: no activity recorded, or none
// after the report's time; activity is playing (last_played_at) and marking watched or
// unwatched (marked_at: unmarking leaves last_played_at as it was, so an older offline
// watched mark used to undo a newer "unwatched"). TimeFormat is fixed width UTC, so the
// text compares in order. An empty asOf applies always. Takes asOf three times.
const unlessNewer = ` WHERE ? = '' OR ((user_item_data.last_played_at IS NULL OR user_item_data.last_played_at = '' OR user_item_data.last_played_at <= ?)
	AND (user_item_data.marked_at IS NULL OR user_item_data.marked_at <= ?))`

// orUnknown lets an end that comes late in after all where unlessNewer would not: the first
// time the item was seen to its end (or marked watched), which happened before somebody
// began it elsewhere and could not know (an episode finished on a phone on a plane, begun
// on the TV at home before the phone was back: it stood in Continue Watching, unwatched,
// at the TV's few minutes). It is watched, as it would be had the end come first and the
// viewing that did not know after it (UnknowingRewatchMs): not past half its length, and
// not after a mark of its own since. An item watched before is left as it is: whoever
// began it again may have known. The newest activity stays the newest (last_played_at), so
// no report older than it is let in after. Takes asOf once.
const orUnknown = ` OR (user_item_data.played = 0 AND user_item_data.play_count = 0
	AND user_item_data.position_ms * 2 < COALESCE((SELECT i.runtime_ms FROM items i WHERE i.guid = user_item_data.item_guid AND i.runtime_ms > 0 LIMIT 1), 9223372036854775807)
	AND (user_item_data.marked_at IS NULL OR user_item_data.marked_at <= ?))`

// setProgress writes a position. On a watched item one under [minMs] is a peek and
// changes nothing, and one past it begins a rewatch: the item is in progress again and
// counts at least the one play it had (a watched row brought in from elsewhere may count
// none, and its rewatch would then look like a first viewing: see regularIn); on an
// unwatched item one under [unwatchedMin] keeps no resume point
// (see SetProgressMin). The callers from before minimum resume points pass 0 there: an
// unwatched item keeps any position. The two are separate arguments because the minimum
// of a short item IS [RewatchMinMs]: telling "no minimum" from the value let a peek at a
// short episode through to Continue Watching.
func (s *Store) setProgress(ctx context.Context, userID, guid string, positionMs int64, audio, sub *int, asOf string, minMs, unwatchedMin int64) (bool, error) {
	return s.setProgressRewatch(ctx, userID, guid, PlayedFile{}, positionMs, audio, sub, asOf, minMs, unwatchedMin, minMs)
}

// setProgressRewatch is setProgress with where a rewatch of a watched item begins given
// apart ([rewatchMs], never under [minMs]): a position under it on a watched item is a
// peek, which changes nothing.
func (s *Store) setProgressRewatch(ctx context.Context, userID, guid string, file PlayedFile, positionMs int64, audio, sub *int, asOf string, minMs, unwatchedMin, rewatchMs int64) (bool, error) {
	newPos, newStamp := positionMs, any(stampOr(asOf))
	if positionMs < unwatchedMin {
		newPos, newStamp = 0, nil
	}
	res, err := execSQL(ctx, s.db, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, last_played_at, audio_stream_index, subtitle_stream_index,
			audio_stream_key, subtitle_stream_key, audio_stream_key_for, subtitle_stream_key_for)
		SELECT ?, ?, ?, ?, `+chosenAudio+`, `+chosenSubtitle+`, `+chosenAudioKey+`, `+chosenSubtitleKey+`, `+chosenAudio+`, `+chosenSubtitle+`
		FROM `+chosen+` WHERE true
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET
			position_ms = CASE WHEN user_item_data.played = 1 AND excluded.position_ms < ? THEN user_item_data.position_ms
				WHEN excluded.position_ms < ? THEN 0 ELSE excluded.position_ms END,
			last_played_at = CASE WHEN excluded.position_ms < ? OR (user_item_data.played = 1 AND excluded.position_ms < ?) THEN user_item_data.last_played_at
				ELSE COALESCE(excluded.last_played_at, user_item_data.last_played_at) END,
			played = CASE WHEN user_item_data.played = 1 AND excluded.position_ms < ? THEN 1 ELSE 0 END,
			play_count = CASE WHEN user_item_data.played = 1 AND excluded.position_ms >= ? THEN MAX(user_item_data.play_count, 1) ELSE user_item_data.play_count END,
			audio_stream_index = COALESCE(excluded.audio_stream_index, user_item_data.audio_stream_index),
			subtitle_stream_index = COALESCE(excluded.subtitle_stream_index, user_item_data.subtitle_stream_index),
			audio_stream_key = CASE WHEN excluded.audio_stream_index IS NULL THEN user_item_data.audio_stream_key ELSE excluded.audio_stream_key END,
			subtitle_stream_key = CASE WHEN excluded.subtitle_stream_index IS NULL THEN user_item_data.subtitle_stream_key ELSE excluded.subtitle_stream_key END,
			audio_stream_key_for = CASE WHEN excluded.audio_stream_index IS NULL THEN user_item_data.audio_stream_key_for ELSE excluded.audio_stream_key_for END,
			subtitle_stream_key_for = CASE WHEN excluded.subtitle_stream_index IS NULL THEN user_item_data.subtitle_stream_key_for ELSE excluded.subtitle_stream_key_for END`+unlessNewer,
		userID, guid, newPos, newStamp,
		intPtrNull(audio), intPtrNull(sub), file.SourceID, guid, file.SourceID, file.Size, file.Size, file.SourceID, file.SourceID,
		rewatchMs, unwatchedMin, minMs, rewatchMs, rewatchMs, rewatchMs, asOf, asOf, asOf)
	return applied(res, err)
}

// A saved audio or subtitle choice is kept with the track it was made on: the track's
// language and title (trackKey, in audio_stream_key / subtitle_stream_key), not its number
// alone. An upgrade keeps the item (and its watch state) and a move carries it to another
// file, where the number can be another language: a sub-only release replaced by a
// dual-audio one put English where Japanese had been. What is read back (savedAudio,
// savedSubtitle) is the number of that track in the item's primary version now, the same
// number when it is still that track, and none when the file has no such track: no choice
// is better than another language. A choice saved with no key (none is made now) is read
// as it is. Subtitles off (-1) is no track and stays as it is. Jellyfin checks only that a
// stream of that number exists.
//
// The number a key was taken from is kept beside it (audio_stream_key_for,
// subtitle_stream_key_for: migration 0069). A build from before keys saved the number
// alone and left the key as it was, so after a rollback the key named the track chosen
// before and undid the choice made under the older build. A key made for another number
// than the one saved, whose track is not at that number, is the older build's leftover:
// the number is read as it is.
const trackKey SQL = `COALESCE(st.language, '') || char(31) || COALESCE(st.title, '')`

// chosen is what a report chose (audio, sub: the numbers it gave) and the version those
// numbers are of (file): the item's primary one when the report names none, else the one
// it names, and only while that is the file it was made from. With its size said (see
// PlayedFile) that is the item's version of that size, under whatever name it has by now
// (a renamed file is another version id), and never another file written over it; without,
// the version of that id. No file: the one that plays has left the library. A television
// goes on playing it from the handle it has, and its "track 1" was looked up in the file
// that had taken its place: the English dub of the old one was saved as the Japanese of
// the new one, and the next opening was in Japanese (2026-12-28).
//
// Takes the two numbers, the source id, the item's GUID, the source id, the size twice,
// and the source id twice.
const chosen SQL = `(SELECT ? AS audio, ? AS sub, ? AS source, (SELECT ms.id FROM media_sources ms JOIN items i ON i.id = ms.item_id
		WHERE i.guid = ? AND CASE WHEN ? = '' THEN 1 WHEN ? > 0 THEN ms.size = ? ELSE ms.id = ? END
		ORDER BY ms.id = ? DESC, ms.is_primary DESC, ms.id LIMIT 1) AS file) chosen`

// chosenAudio and chosenSubtitle are the numbers as they are saved: none (which leaves the
// saved choice as it is) when they are of a file the item has no more. Subtitles off (-1)
// is no track of any file, and stands.
//
// chosenAudioKey and chosenSubtitleKey are the keys of those tracks. When the file has no
// stream of the number the key is empty, which no track's is, so nothing is read back for
// it; an item with no version known, in a report that names none, keeps no key (its number
// is read as it is).
const (
	chosenAudio    SQL = `CASE WHEN chosen.source = '' OR chosen.file IS NOT NULL OR chosen.audio < 0 THEN chosen.audio END`
	chosenSubtitle SQL = `CASE WHEN chosen.source = '' OR chosen.file IS NOT NULL OR chosen.sub < 0 THEN chosen.sub END`
	chosenAudioKey     = `CASE WHEN COALESCE(chosen.audio, -1) >= 0 AND chosen.file IS NOT NULL THEN COALESCE((SELECT ` + trackKey + `
		FROM media_streams st WHERE st.source_id = chosen.file AND st.type = 'audio' AND st.stream_index = chosen.audio), '') END`
	chosenSubtitleKey = `CASE WHEN COALESCE(chosen.sub, -1) >= 0 AND chosen.file IS NOT NULL THEN COALESCE((SELECT ` + trackKey + `
		FROM media_streams st WHERE st.source_id = chosen.file AND st.type = 'subtitle' AND st.stream_index = chosen.sub), '') END`
)

// primaryNow is the item's primary version, inside a read of user_item_data.
const primaryNow SQL = `(SELECT ms.id FROM media_sources ms JOIN items i ON i.id = ms.item_id
		WHERE i.guid = user_item_data.item_guid ORDER BY ms.is_primary DESC, ms.id LIMIT 1)`

// savedAudio and savedSubtitle are the saved choices as read back (see trackKey): two
// columns of a read of user_item_data. The saved number while it is still the track, else
// the first track of the primary version that is (written as two reads: an ORDER BY that
// names the outer row is refused by the SQLite of other tools reading the file).
//
// An audio choice is above all a language, and releases name the same track differently (a
// dub titled "English Dub" gave way to one with no title, 2026-12-28, and the choice was
// lost): with no track of that language and title, it is the first of that language that
// is not a commentary or a description for the blind. Not so for subtitles: a language has
// several kinds of them (dialogue, signs, SDH), and the player's own rule tells them apart.
const (
	savedAudio = `CASE WHEN audio_stream_index IS NULL OR audio_stream_key IS NULL THEN audio_stream_index
		ELSE COALESCE(
			(SELECT st.stream_index FROM media_streams st WHERE st.source_id = ` + primaryNow + ` AND st.stream_index = user_item_data.audio_stream_index
				AND st.type = 'audio' AND ` + trackKey + ` = user_item_data.audio_stream_key),
			CASE WHEN audio_stream_key_for <> audio_stream_index THEN audio_stream_index END,
			(SELECT MIN(st.stream_index) FROM media_streams st WHERE st.source_id = ` + primaryNow + ` AND st.type = 'audio'
				AND ` + trackKey + ` = user_item_data.audio_stream_key),
			(SELECT MIN(st.stream_index) FROM media_streams st WHERE st.source_id = ` + primaryNow + ` AND st.type = 'audio'
				AND st.language <> '' AND st.language = substr(user_item_data.audio_stream_key, 1, instr(user_item_data.audio_stream_key, char(31)) - 1)
				AND COALESCE(st.title, '') NOT LIKE '%comment%' AND COALESCE(st.title, '') NOT LIKE '%descri%')) END`
	savedSubtitle = `CASE WHEN subtitle_stream_index IS NULL OR subtitle_stream_index < 0 OR subtitle_stream_key IS NULL THEN subtitle_stream_index
		ELSE COALESCE(
			(SELECT st.stream_index FROM media_streams st WHERE st.source_id = ` + primaryNow + ` AND st.stream_index = user_item_data.subtitle_stream_index
				AND st.type = 'subtitle' AND ` + trackKey + ` = user_item_data.subtitle_stream_key),
			CASE WHEN subtitle_stream_key_for <> subtitle_stream_index THEN subtitle_stream_index END,
			(SELECT MIN(st.stream_index) FROM media_streams st WHERE st.source_id = ` + primaryNow + ` AND st.type = 'subtitle'
				AND ` + trackKey + ` = user_item_data.subtitle_stream_key)) END`
)

func applied(res sql.Result, err error) (bool, error) {
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n > 0, err
}

// FinishPlay records reaching the end of an item during playback. A player keeps
// reporting its position after the played threshold (every pause, every few seconds,
// the credits), so only the first report of a viewing counts as a play: one already
// marked played and back at position 0 is left alone.
func (s *Store) FinishPlay(ctx context.Context, userID, guid string) error {
	_, err := s.finishPlay(ctx, userID, guid, "")
	return err
}

// FinishPlayAsOf is FinishPlay for a report made at [at] and sent later; like
// SetProgressAsOf it applies only if nothing newer was recorded meanwhile, but for a
// beginning that did not know of it (orUnknown).
func (s *Store) FinishPlayAsOf(ctx context.Context, userID, guid string, at time.Time) (bool, error) {
	return s.finishPlay(ctx, userID, guid, asOfStamp(at))
}

func (s *Store) finishPlay(ctx context.Context, userID, guid, asOf string) (bool, error) {
	res, err := execSQL(ctx, s.db, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, play_count, played, last_played_at)
		VALUES (?, ?, 0, 1, 1, ?)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET
			play_count = user_item_data.play_count + CASE WHEN user_item_data.played = 1 AND user_item_data.position_ms = 0 THEN 0 ELSE 1 END,
			position_ms = 0, played = 1, last_played_at = MAX(COALESCE(user_item_data.last_played_at, ''), excluded.last_played_at)`+unlessNewer+orUnknown,
		userID, guid, stampOr(asOf), asOf, asOf, asOf, asOf)
	return applied(res, err)
}

// MarkPlayed sets played or unplayed (resetting position). Marking an unplayed item
// watched counts a play now; an item already played keeps its play count and last
// played time, so "mark all watched" over a season half seen does not count the seen
// half again or move it to the top of history.
func (s *Store) MarkPlayed(ctx context.Context, userID, guid string, played bool) error {
	return markPlayed(ctx, s.db, userID, guid, played)
}

// MarkPlayedAsOf is MarkPlayed(played) for a mark made at [at] and sent later (a phone
// replaying an episode it finished offline): like SetProgressAsOf it applies only if
// nothing newer was recorded for the item meanwhile, so a rewatch on another device since
// is not flipped back to watched (a beginning that did not know of the end is no rewatch:
// orUnknown). The check is part of the same statement. False when it was not applied.
func (s *Store) MarkPlayedAsOf(ctx context.Context, userID, guid string, at time.Time) (bool, error) {
	asOf := asOfStamp(at)
	res, err := execSQL(ctx, s.db, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, play_count, played, last_played_at, marked_at)
		VALUES (?, ?, 0, 1, 1, ?, ?)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET position_ms = 0,
			play_count = user_item_data.play_count + CASE WHEN user_item_data.played = 1 THEN 0 ELSE 1 END,
			last_played_at = CASE WHEN user_item_data.played = 1 THEN user_item_data.last_played_at ELSE MAX(COALESCE(user_item_data.last_played_at, ''), excluded.last_played_at) END,
			played = 1, marked_at = excluded.marked_at`+unlessNewer+orUnknown,
		userID, guid, asOf, asOf, asOf, asOf, asOf, asOf)
	return applied(res, err)
}

// UnmarkPlayedAsOf is MarkPlayed(false) for an unmark made at [at] and sent later: it
// applies only if nothing newer was recorded for the item meanwhile.
func (s *Store) UnmarkPlayedAsOf(ctx context.Context, userID, guid string, at time.Time) (bool, error) {
	asOf := asOfStamp(at)
	res, err := execSQL(ctx, s.db, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, played, marked_at) VALUES (?, ?, 0, 0, ?)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET position_ms = 0, played = 0, marked_at = excluded.marked_at`+unlessNewer,
		userID, guid, asOf, asOf, asOf, asOf)
	return applied(res, err)
}

func markPlayed(ctx context.Context, db runner, userID, guid string, played bool) error {
	return markPlayedAt(ctx, db, userID, guid, played, Now())
}

// markPlayedAt is markPlayed with the time given, so one "mark all" stamps every episode
// alike (see MarkPlayedUnder).
func markPlayedAt(ctx context.Context, db runner, userID, guid string, played bool, now string) error {
	if played {
		_, err := execSQL(ctx, db, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, play_count, played, last_played_at, marked_at)
			VALUES (?, ?, 0, 1, 1, ?, ?)
			ON CONFLICT(scope_id, item_guid) DO UPDATE SET position_ms = 0,
				play_count = user_item_data.play_count + CASE WHEN user_item_data.played = 1 THEN 0 ELSE 1 END,
				last_played_at = CASE WHEN user_item_data.played = 1 THEN user_item_data.last_played_at ELSE excluded.last_played_at END,
				played = 1, marked_at = excluded.marked_at`,
			userID, guid, now, now)
		return err
	}
	// The time of the unmark is kept (marked_at): an offline report older than it does
	// not mark the item watched again.
	_, err := execSQL(ctx, db, `INSERT INTO user_item_data (scope_id, item_guid, position_ms, played, marked_at) VALUES (?, ?, 0, 0, ?)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET position_ms = 0, played = 0, marked_at = excluded.marked_at`, userID, guid, now)
	return err
}

// MarkPlayedUnder flags every episode beneath a series or season, so "mark all as
// watched" on a title page is one call. The parent row itself carries no flag: a
// series' progress is derived from its episodes. Marking watched skips placeholders
// (missing or unaired episodes): they share the GUID of the file that arrives later,
// which would otherwise show up already watched. Marking unwatched clears them too.
// One transaction: a failure part way leaves the season as it was, not half marked.
// Every episode gets the same time: with a time of its own each, whichever happened to
// be written last looked like the episode finished most recently.
func (s *Store) MarkPlayedUnder(ctx context.Context, userID, itemID string, played bool) error {
	q := SQL(`WITH RECURSIVE tree(id) AS (
			SELECT id FROM items WHERE id = ?
			UNION ALL
			SELECT i.id FROM items i JOIN tree t ON i.parent_id = t.id
		)
		SELECT guid FROM items WHERE type = 'episode' AND id IN (SELECT id FROM tree)`)
	if played {
		q += ` AND is_virtual = 0`
	}
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()

	var guids []string
	if err := each(ctx, tx, func(rows row) error {
		var g string
		if err := rows.Scan(&g); err != nil {
			return err
		}
		guids = append(guids, g)
		return nil
	}, q, itemID); err != nil {
		return err
	}
	now := Now()
	for _, g := range guids {
		if err := markPlayedAt(ctx, tx, userID, g, played, now); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// HideFromContinue takes a show ([guid]: its series) or a film off the profile's Continue
// Watching until it is played again: ContinueItems and ResumeItems leave out what had no
// activity after this moment. A peek (a report under the minimum resume point) is no
// activity; a viewing past it, a finish or a watched mark of an unwatched episode are.
func (s *Store) HideFromContinue(ctx context.Context, scopeID, guid string) error {
	_, err := execSQL(ctx, s.db, `INSERT INTO user_item_data (scope_id, item_guid, continue_hidden_at) VALUES (?, ?, ?)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET continue_hidden_at = excluded.continue_hidden_at`, scopeID, guid, Now())
	return err
}

func (s *Store) SetFavorite(ctx context.Context, userID, guid string, fav bool) error {
	_, err := execSQL(ctx, s.db, `INSERT INTO user_item_data (scope_id, item_guid, is_favorite) VALUES (?, ?, ?)
		ON CONFLICT(scope_id, item_guid) DO UPDATE SET is_favorite = excluded.is_favorite`, userID, guid, boolInt(fav))
	return err
}

// ResumeItems lists in-progress items (position > 0), most recent first. A played item
// with a position is a rewatch under way (finishing resets the position to 0), so it
// counts as in progress too. Placeholders (an episode whose file is gone, kept as
// "missing" under the same GUID) are left out: there is nothing to resume. So is a film,
// or an episode of a show, taken off Continue Watching and not played since
// (HideFromContinue).
func (s *Store) ResumeItems(ctx context.Context, userID string, limit int) ([]model.Item, error) {
	if limit <= 0 {
		limit = 20
	}
	// One entry per show: for episodes, keep only the most recently played episode of
	// each series (grouped by the season's parent); movies stand on their own.

	var out []model.Item
	if err := each(ctx, s.db, func(rows row) error {
		it, err := scanItem(rows)
		if err != nil {
			return err
		}
		out = append(out, *it)
		return nil
	}, `SELECT `+itemCols+` FROM items i
		JOIN user_item_data u ON u.item_guid = i.guid AND u.scope_id = ?
		WHERE u.position_ms > 0 AND i.type IN ('movie', 'episode') AND i.is_virtual = 0
		  AND (u.continue_hidden_at IS NULL OR u.continue_hidden_at < COALESCE(u.last_played_at, ''))
		  AND NOT EXISTS (
		    SELECT 1 FROM items s1 JOIN items sr ON sr.id = s1.parent_id
		    JOIN user_item_data h ON h.item_guid = sr.guid AND h.scope_id = u.scope_id
		    WHERE i.type = 'episode' AND s1.id = i.parent_id AND h.continue_hidden_at >= COALESCE(u.last_played_at, '')
		  )
		  AND NOT EXISTS (
		    SELECT 1 FROM items i2
		    JOIN user_item_data u2 ON u2.item_guid = i2.guid AND u2.scope_id = u.scope_id
		    JOIN items s1 ON s1.id = i.parent_id
		    JOIN items s2 ON s2.id = i2.parent_id
		    WHERE i.type = 'episode' AND i2.type = 'episode' AND i2.id <> i.id
		      AND s1.parent_id = s2.parent_id AND i2.is_virtual = 0
		      AND u2.position_ms > 0
		      AND (u2.last_played_at > u.last_played_at OR (u2.last_played_at = u.last_played_at AND i2.id > i.id))
		  )
		ORDER BY u.last_played_at DESC LIMIT ?`, userID, limit); err != nil {
		return nil, err
	}
	return out, s.fillItemExtras(ctx, out)
}

// HistoryItems lists the episodes and movies the profile has played (started or
// finished), most recently played first: My Lists' History tab. Placeholders of removed
// files are left out, as in ResumeItems.
func (s *Store) HistoryItems(ctx context.Context, userID string, limit int) ([]model.Item, error) {
	if limit <= 0 || limit > 500 {
		limit = 100
	}

	var out []model.Item
	if err := each(ctx, s.db, func(rows row) error {
		it, err := scanItem(rows)
		if err != nil {
			return err
		}
		out = append(out, *it)
		return nil
	}, `SELECT `+itemCols+` FROM items i
		JOIN user_item_data u ON u.item_guid = i.guid AND u.scope_id = ?
		WHERE (u.position_ms > 0 OR u.played = 1) AND u.last_played_at IS NOT NULL AND u.last_played_at <> ''
		  AND i.type IN ('movie', 'episode') AND i.is_virtual = 0
		ORDER BY u.last_played_at DESC, i.id DESC LIMIT ?`, userID, limit); err != nil {
		return nil, err
	}
	return out, s.fillItemExtras(ctx, out)
}

// UserDataForItems fetches watch state for many items (by GUID) in one query.
func (s *Store) UserDataForItems(ctx context.Context, userID string, guids []string) (map[string]*UserItemData, error) {
	out := map[string]*UserItemData{}
	if len(guids) == 0 {
		return out, nil
	}
	const chunk = 500
	for start := 0; start < len(guids); start += chunk {
		end := start + chunk
		if end > len(guids) {
			end = len(guids)
		}
		part := guids[start:end]
		ph := placeholders(len(part))
		args := make([]any, 0, len(part)+1)
		args = append(args, userID)
		for _, g := range part {
			args = append(args, g)
		}

		if err := each(ctx, s.db, func(rows row) error {
			var d UserItemData
			var played, fav int
			var last sql.NullString
			var audio, sub sql.NullInt64
			if err := rows.Scan(&d.UserID, &d.ItemGUID, &d.PositionMs, &d.PlayCount, &played, &fav, &last, &audio, &sub); err != nil {
				return err
			}
			d.Played, d.IsFavorite = played == 1, fav == 1
			d.LastPlayedAt = ParseTime(last.String)
			d.AudioStreamIndex, d.SubtitleStreamIndex = ptrInt(audio), ptrInt(sub)
			dd := d
			out[d.ItemGUID] = &dd
			return nil
		}, `SELECT scope_id, item_guid, position_ms, play_count, played, is_favorite, last_played_at, `+savedAudio+`, `+savedSubtitle+`
			FROM user_item_data WHERE scope_id = ? AND item_guid IN (`+ph+`)`, args...); err != nil {
			return nil, err
		}
	}
	return out, nil
}

// Native renders the watch state as the native API's userData object (never nil).
func (d *UserItemData) Native() *model.UserData {
	if d == nil {
		return &model.UserData{}
	}
	u := &model.UserData{PositionMs: d.PositionMs, Played: d.Played, PlayCount: d.PlayCount, IsFavorite: d.IsFavorite,
		AudioIndex: d.AudioStreamIndex, SubtitleIndex: d.SubtitleStreamIndex}
	if !d.LastPlayedAt.IsZero() {
		t := d.LastPlayedAt
		u.LastPlayedAt = &t
	}
	return u
}
