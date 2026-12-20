-- Music Discover: songs the library does not have, suggested by a music source the owner
-- set up (docs/api/music-source.md), and the getting of one of them.
--
-- music_gets is one row a song a profile asked for. ref is the source's own name for the
-- song (opaque here), fetch_id its name for the fetch once it took it. song_key says
-- which song it is whoever names it (the bare title and the first artist, folded): a
-- second press, or the same song on another card, is the same get. state: 'queued' (asked
-- for; the source has it waiting or has not been told yet), 'fetching', 'later' (the
-- source is holding back until retry_at), 'done' (it arrived and is track_id), 'failed'
-- (reason says why, in a word), 'found' (the library came to have it another way), 'gone'
-- (the profile took it off its list; kept, so that it still counts for the day's limit).
CREATE TABLE music_gets (
    id         TEXT PRIMARY KEY,
    scope_id   TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    ref        TEXT NOT NULL,
    song_key   TEXT NOT NULL,
    title      TEXT NOT NULL,
    artist     TEXT NOT NULL DEFAULT '',
    album      TEXT NOT NULL DEFAULT '',
    seconds    INTEGER NOT NULL DEFAULT 0,
    art        TEXT NOT NULL DEFAULT '',
    state      TEXT NOT NULL,
    fetch_id   TEXT NOT NULL DEFAULT '',
    reason     TEXT NOT NULL DEFAULT '',
    message    TEXT NOT NULL DEFAULT '',
    retry_at   TEXT,
    track_id   TEXT REFERENCES music_tracks(id) ON DELETE SET NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX music_gets_scope ON music_gets(scope_id, created_at);
CREATE INDEX music_gets_state ON music_gets(state);

-- What a profile said it does not want suggested ("Not interested"): a song, an album or
-- an artist, by a key that names it whoever suggests it (folded title and first artist;
-- an artist's folded name).
CREATE TABLE music_discover_hidden (
    scope_id  TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    kind      TEXT NOT NULL,
    key       TEXT NOT NULL,
    title     TEXT NOT NULL DEFAULT '',
    artist    TEXT NOT NULL DEFAULT '',
    hidden_at TEXT NOT NULL,
    PRIMARY KEY (scope_id, kind, key)
);

-- What the source said of a song an imported history names (music_imported's service and
-- video), kept so that it is asked once: its ref there, its length, its picture. ref ''
-- = the source did not know the song (asked again after a while). Emptied when the
-- source's address changes: a ref is one source's.
CREATE TABLE music_source_songs (
    service     TEXT NOT NULL,
    video       TEXT NOT NULL,
    ref         TEXT NOT NULL DEFAULT '',
    title       TEXT NOT NULL DEFAULT '',
    artists     TEXT NOT NULL DEFAULT '[]',
    album       TEXT NOT NULL DEFAULT '',
    album_ref   TEXT NOT NULL DEFAULT '',
    seconds     INTEGER NOT NULL DEFAULT 0,
    year        INTEGER NOT NULL DEFAULT 0,
    art         TEXT NOT NULL DEFAULT '',
    resolved_at TEXT NOT NULL,
    PRIMARY KEY (service, video)
);
