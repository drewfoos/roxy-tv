-- Listens brought in from another service (a Google Takeout of the music history).
--
-- music_imported is the history as it was read, one row an entry, whether or not it names
-- a song of the library: a song that comes later takes its listens then. outcome says what
-- became of the entry: '' (no song of the library is it), 'listen' (counted as a listen of
-- track_id), 'short' (the song, but the next entry began before it could be a listen),
-- 'other' (a video of the service's main site, not counted while the profile has not asked
-- for those). The key makes the same file read twice the same rows.
--
-- A listen counted from it carries source 'takeout' in music_plays, so that the history and
-- the counts can tell it from the players' own, and an import can be taken back.
ALTER TABLE music_plays ADD COLUMN source TEXT NOT NULL DEFAULT '';

CREATE TABLE music_imported (
    scope_id  TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    service   TEXT NOT NULL CHECK (service IN ('music', 'video')),
    video     TEXT NOT NULL,
    title     TEXT NOT NULL,
    artist    TEXT NOT NULL,
    played_at TEXT NOT NULL,
    track_id  TEXT REFERENCES music_tracks(id) ON DELETE SET NULL,
    outcome   TEXT NOT NULL DEFAULT '' CHECK (outcome IN ('', 'listen', 'short', 'other')),
    PRIMARY KEY (scope_id, played_at, video)
);
