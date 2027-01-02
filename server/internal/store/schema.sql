-- The whole schema, as every migration in migrations/ together leaves it.
-- Written by a test, never by hand (schema_file_test.go says how). Nothing reads
-- this file to make a database: the migrations do that.

-- api_keys
CREATE TABLE api_keys (
    id         TEXT PRIMARY KEY,
    name       TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL
);

-- attachments
CREATE TABLE attachments (
    source_id      TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    stream_index   INTEGER NOT NULL,
    filename       TEXT NOT NULL,
    mime           TEXT,
    extracted_path TEXT,
    extracted_at   TEXT,
    PRIMARY KEY (source_id, stream_index)
);

-- audio_fingerprints
CREATE TABLE audio_fingerprints (
    source_id  TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    kind       TEXT NOT NULL CHECK (kind IN ('head', 'tail')),
    start_ms   INTEGER NOT NULL,
    length_ms  INTEGER NOT NULL,
    points     BLOB NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (source_id, kind)
);

-- book_files
CREATE TABLE book_files (
    id        TEXT PRIMARY KEY,               -- 'f' and 32 letters
    book_id   TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
    rank      INTEGER NOT NULL,
    path      TEXT NOT NULL DEFAULT '',
    url       TEXT NOT NULL DEFAULT '',
    size      INTEGER NOT NULL DEFAULT 0,
    mtime     INTEGER NOT NULL DEFAULT 0,
    length_ms INTEGER NOT NULL,
    kind      TEXT NOT NULL DEFAULT '',       -- its type ("audio/mpeg")
    title     TEXT NOT NULL DEFAULT '',
    UNIQUE (book_id, rank)
);

-- books
CREATE TABLE books (
    id            TEXT PRIMARY KEY,           -- 'b' and 32 letters
    source        TEXT UNIQUE,
    folder_id     INTEGER REFERENCES listen_folders(id) ON DELETE CASCADE,
    place         TEXT NOT NULL DEFAULT '',
    identity      TEXT NOT NULL DEFAULT '',
    title         TEXT NOT NULL,
    author        TEXT NOT NULL DEFAULT '',
    reader        TEXT NOT NULL DEFAULT '',
    series        TEXT NOT NULL DEFAULT '',
    series_number TEXT NOT NULL DEFAULT '',
    year          INTEGER,
    language      TEXT NOT NULL DEFAULT '',
    description   TEXT NOT NULL DEFAULT '',
    image         TEXT NOT NULL DEFAULT '',
    length_ms     INTEGER NOT NULL DEFAULT 0,
    chapters      TEXT NOT NULL DEFAULT '[]', -- JSON [{startMs, title}], through the whole book
    added_at      TEXT NOT NULL,
    missing_since TEXT
);
CREATE INDEX books_folder ON books(folder_id);

-- departures
CREATE TABLE departures (
    id          INTEGER PRIMARY KEY,
    path        TEXT NOT NULL,
    ext         TEXT NOT NULL,              -- lower case, with the dot
    stem        TEXT NOT NULL,              -- lower case file name without extension
    size        INTEGER NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    chain       TEXT NOT NULL,              -- JSON [{id,guid,type,title}]: the item, then its parents
    top_ids     TEXT NOT NULL DEFAULT '{}', -- JSON provider ids of the top item (movie or series)
    season      INTEGER,                    -- an episode's season and episode number
    episode     INTEGER,
    departed_at TEXT NOT NULL
);
CREATE INDEX departures_size ON departures(size);

-- device_codes
CREATE TABLE device_codes (
    code       TEXT PRIMARY KEY,
    secret     TEXT NOT NULL UNIQUE,
    device_id  TEXT,
    client     TEXT,
    user_id    TEXT REFERENCES users(id) ON DELETE CASCADE,
    expires_at TEXT NOT NULL
);

-- devices
CREATE TABLE devices (
    id             TEXT PRIMARY KEY,
    user_id        TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name           TEXT,
    client         TEXT,
    client_version TEXT,
    device_id      TEXT,
    token_hash     TEXT NOT NULL UNIQUE,
    last_seen      TEXT,
    created_at     TEXT NOT NULL
, last_ip TEXT);

-- ended_sign_ins
CREATE TABLE ended_sign_ins (
    token_hash TEXT PRIMARY KEY,
    device_id  TEXT NOT NULL,
    reason     TEXT NOT NULL,
    ended_at   TEXT NOT NULL
);
CREATE INDEX ended_sign_ins_at ON ended_sign_ins(ended_at);
CREATE INDEX ended_sign_ins_device ON ended_sign_ins(device_id);

-- ingest_events
CREATE TABLE ingest_events (
    id           INTEGER PRIMARY KEY,
    source       TEXT NOT NULL,
    event_type   TEXT,
    payload_json TEXT,
    received_at  TEXT NOT NULL,
    processed_at TEXT,
    error        TEXT
);

-- item_images
CREATE TABLE "item_images" (
    item_id    TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    type       TEXT NOT NULL CHECK (type IN ('poster', 'backdrop', 'logo', 'thumb', 'hero')),
    path       TEXT NOT NULL,
    width      INTEGER,
    height     INTEGER,
    source_url TEXT,
    fetched_at TEXT NOT NULL,
    locked     INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (item_id, type)
);

-- item_other_names
CREATE TABLE item_other_names (
    item_id  TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE,
    names    TEXT NOT NULL DEFAULT '[]',
    asked_at TEXT NOT NULL,
    failed   INTEGER NOT NULL DEFAULT 0
);

-- item_people
CREATE TABLE item_people (
    item_id TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    kind    TEXT NOT NULL CHECK (kind IN ('actor', 'director', 'writer')),
    sort    INTEGER NOT NULL,
    name    TEXT NOT NULL,
    role    TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (item_id, kind, sort)
);

-- item_provider_ids
CREATE TABLE item_provider_ids (
    item_id  TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    provider TEXT NOT NULL,
    value    TEXT NOT NULL,
    PRIMARY KEY (item_id, provider)
);
CREATE INDEX item_provider_lookup ON item_provider_ids(provider, value);

-- item_redirects
CREATE TABLE item_redirects (
    old_id     TEXT PRIMARY KEY,
    new_id     TEXT NOT NULL,
    created_at TEXT NOT NULL
);

-- item_relations
CREATE TABLE item_relations (
    item_id     TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    provider    TEXT NOT NULL,
    provider_id TEXT NOT NULL,
    relation    TEXT NOT NULL,
    title       TEXT NOT NULL,
    format      TEXT,
    year        INTEGER,
    poster_url  TEXT,
    episodes    INTEGER, story INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (item_id, provider, provider_id)
);
CREATE INDEX item_relations_target ON item_relations(provider, provider_id);

-- items
CREATE TABLE items (
    id             TEXT PRIMARY KEY,
    guid           TEXT NOT NULL UNIQUE,
    library_id     INTEGER NOT NULL REFERENCES libraries(id) ON DELETE CASCADE,
    type           TEXT NOT NULL CHECK (type IN ('movie', 'series', 'season', 'episode', 'extra')),
    parent_id      TEXT REFERENCES items(id) ON DELETE CASCADE,
    title          TEXT NOT NULL,
    sort_title     TEXT,
    year           INTEGER,
    overview       TEXT,
    premiere_date  TEXT,
    index_aired    INTEGER,
    season_aired   INTEGER,
    index_absolute INTEGER,
    index_anidb    INTEGER,
    season_anidb   INTEGER,
    runtime_ms     INTEGER,
    date_created   TEXT NOT NULL,
    date_modified  TEXT NOT NULL
, tagline TEXT, genres TEXT, community_rating REAL, official_rating TEXT, status TEXT, studio TEXT, metadata_refreshed_at TEXT, is_virtual INTEGER NOT NULL DEFAULT 0, season_count INTEGER, related_count INTEGER NOT NULL DEFAULT 0, advisories TEXT, metadata_locked INTEGER NOT NULL DEFAULT 0, metadata_attempted_at TEXT, index_aired_end INTEGER, airs_before_season INTEGER, airs_before_episode INTEGER, airs_after_season INTEGER, extra_type TEXT, rating_count INTEGER);
CREATE INDEX items_created      ON items(date_created DESC);
CREATE INDEX items_library_type ON items(library_id, type);
CREATE INDEX items_parent       ON items(parent_id);
CREATE INDEX items_type_created ON items(type, date_created DESC);
CREATE INDEX items_virtual ON items(is_virtual);
CREATE TRIGGER items_version_delete AFTER DELETE ON items BEGIN UPDATE items_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER items_version_insert AFTER INSERT ON items BEGIN UPDATE items_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER items_version_update AFTER UPDATE ON items BEGIN UPDATE items_version SET n = n + 1 WHERE id = 1; END;

-- items_fts
CREATE VIRTUAL TABLE items_fts USING fts5(title, content='items', content_rowid='rowid');

-- items_version
CREATE TABLE items_version (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    n  INTEGER NOT NULL
);

-- libraries
CREATE TABLE libraries (
    id          INTEGER PRIMARY KEY,
    name        TEXT    NOT NULL,
    kind        TEXT    NOT NULL CHECK (kind IN ('movies', 'series')),
    root        TEXT    NOT NULL UNIQUE,
    anime_mode  INTEGER NOT NULL DEFAULT 0,
    created_at  TEXT    NOT NULL
, root_identity TEXT NOT NULL DEFAULT '');

-- listen_choices
CREATE TABLE listen_choices (
    scope_id      TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    about_id      TEXT NOT NULL,
    speed         REAL NOT NULL DEFAULT 0,
    skip_start_ms INTEGER NOT NULL DEFAULT 0,
    skip_end_ms   INTEGER NOT NULL DEFAULT 0,
    oldest_first  INTEGER,                    -- NULL: as the show is told
    PRIMARY KEY (scope_id, about_id)
);

-- listen_cuts
CREATE TABLE listen_cuts (
    file_id    TEXT PRIMARY KEY,
    size       INTEGER NOT NULL,
    length_ms  INTEGER NOT NULL,
    kind       TEXT NOT NULL,
    chapters   TEXT NOT NULL DEFAULT '[]',
    fetched_at TEXT NOT NULL,
    used_at    TEXT NOT NULL
);

-- listen_folders
CREATE TABLE listen_folders (
    id            INTEGER PRIMARY KEY,
    root          TEXT NOT NULL UNIQUE,
    root_identity TEXT NOT NULL DEFAULT '',
    created_at    TEXT NOT NULL
);

-- listen_pictures
CREATE TABLE listen_pictures (
    key TEXT PRIMARY KEY,
    url TEXT NOT NULL
);

-- listen_progress
CREATE TABLE listen_progress (
    scope_id    TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    item_id     TEXT NOT NULL,
    position_ms INTEGER NOT NULL,
    of_ms       INTEGER NOT NULL DEFAULT 0,
    finished    INTEGER NOT NULL DEFAULT 0,
    heard_at    TEXT NOT NULL,
    PRIMARY KEY (scope_id, item_id)
);
CREATE INDEX listen_progress_heard ON listen_progress(scope_id, heard_at);

-- listen_queue
CREATE TABLE listen_queue (
    scope_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    item_id  TEXT NOT NULL,
    rank     INTEGER NOT NULL,
    PRIMARY KEY (scope_id, item_id)
);

-- manga_editions
CREATE TABLE manga_editions (
    id        TEXT PRIMARY KEY,
    series_id TEXT NOT NULL REFERENCES manga_series(id) ON DELETE CASCADE,
    dir       TEXT NOT NULL,                -- below the series' folder; '' for the folder itself
    name      TEXT NOT NULL,
    kind      TEXT NOT NULL CHECK (kind IN ('main', 'other', 'extra')),
    UNIQUE (series_id, dir)
);

-- manga_folders
CREATE TABLE manga_folders (
    id            INTEGER PRIMARY KEY,
    name          TEXT NOT NULL,
    root          TEXT NOT NULL UNIQUE,
    root_identity TEXT NOT NULL DEFAULT '',
    created_at    TEXT NOT NULL
);

-- manga_progress
CREATE TABLE manga_progress (
    scope_id    TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    volume_id   TEXT NOT NULL,
    page        INTEGER NOT NULL,             -- from 0
    finished    INTEGER NOT NULL DEFAULT 0,
    read_at     TEXT NOT NULL,                -- when it was read, by the reader's clock
    PRIMARY KEY (scope_id, volume_id)
);

-- manga_series
CREATE TABLE manga_series (
    id          TEXT PRIMARY KEY,
    folder_id   INTEGER NOT NULL REFERENCES manga_folders(id) ON DELETE CASCADE,
    dir         TEXT NOT NULL,
    name        TEXT NOT NULL,              -- as the folder is named
    folder_year INTEGER,
    title       TEXT NOT NULL,              -- as it is shown
    sort_title  TEXT NOT NULL,
    created_at  TEXT NOT NULL,
    anilist_id  INTEGER,
    other_title TEXT NOT NULL DEFAULT '',
    overview    TEXT NOT NULL DEFAULT '',
    authors     TEXT NOT NULL DEFAULT '[]', -- JSON [{name, role}]
    genres      TEXT NOT NULL DEFAULT '[]', -- JSON [name]
    year        INTEGER,
    status      TEXT NOT NULL DEFAULT '',
    score       REAL,
    color       TEXT NOT NULL DEFAULT '',
    cover       TEXT NOT NULL DEFAULT '',   -- hashes of kept pictures
    banner      TEXT NOT NULL DEFAULT '',
    anime       TEXT NOT NULL DEFAULT '[]', -- JSON [AniList id]: the anime made of it
    asked_at    TEXT,
    asked_ok    INTEGER NOT NULL DEFAULT 0,
    UNIQUE (folder_id, dir)
);

-- manga_series_choices
CREATE TABLE manga_series_choices (
    scope_id   TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    series_id  TEXT NOT NULL,
    mode       TEXT NOT NULL DEFAULT '',      -- 'single', 'double', 'strip'
    direction  TEXT NOT NULL DEFAULT '',      -- 'rtl', 'ltr'
    shifted    INTEGER NOT NULL DEFAULT 0,    -- pairs begin one page later
    edition_id TEXT NOT NULL DEFAULT '',
    favorite   INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (scope_id, series_id)
);

-- manga_volumes
CREATE TABLE manga_volumes (
    id            TEXT PRIMARY KEY,
    edition_id    TEXT NOT NULL REFERENCES manga_editions(id) ON DELETE CASCADE,
    path          TEXT NOT NULL UNIQUE,
    size          INTEGER NOT NULL,
    mtime         INTEGER NOT NULL,
    identity      TEXT NOT NULL,
    unit          TEXT NOT NULL CHECK (unit IN ('volume', 'chapter', '')),
    number        REAL,
    number_end    REAL,
    title         TEXT NOT NULL DEFAULT '',
    chapter_from  REAL,
    chapter_to    REAL,
    publisher     TEXT NOT NULL DEFAULT '',   -- when its pages' names say whose edition it is
    page_count    INTEGER NOT NULL,
    strip         INTEGER NOT NULL DEFAULT 0, -- its pages are the pieces of one long strip
    cover         TEXT NOT NULL DEFAULT '',
    cover_sure    INTEGER NOT NULL DEFAULT 0, -- in colour, as covers are: not a page taken for one
    pages         TEXT NOT NULL,              -- JSON [{n, b, w, h}]
    chapters      TEXT NOT NULL DEFAULT '[]', -- JSON [{page, name, title}]
    read_rule     INTEGER NOT NULL,           -- which reading of archives found these
    created_at    TEXT NOT NULL,
    missing_since TEXT
);
CREATE INDEX manga_volumes_edition ON manga_volumes(edition_id);
CREATE INDEX manga_volumes_identity ON manga_volumes(identity);

-- media_chapters
CREATE TABLE media_chapters (
    source_id     TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    chapter_index INTEGER NOT NULL,
    start_ms      INTEGER NOT NULL,
    title         TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (source_id, chapter_index)
);

-- media_parts
CREATE TABLE media_parts (
    id          TEXT PRIMARY KEY,
    source_id   TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    part_index  INTEGER NOT NULL DEFAULT 0,
    path        TEXT NOT NULL UNIQUE,
    size        INTEGER NOT NULL DEFAULT 0,
    mtime       TEXT NOT NULL,
    duration_ms INTEGER
);
CREATE INDEX media_parts_source ON media_parts(source_id);

-- media_segments
CREATE TABLE media_segments (
    source_id TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    type      TEXT NOT NULL CHECK (type IN ('intro', 'outro', 'recap', 'preview')),
    start_ms  INTEGER NOT NULL,
    end_ms    INTEGER NOT NULL,
    origin    TEXT NOT NULL,
    PRIMARY KEY (source_id, type)
);

-- media_sources
CREATE TABLE media_sources (
    id            TEXT PRIMARY KEY,
    item_id       TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    name          TEXT,
    container     TEXT,
    size          INTEGER NOT NULL DEFAULT 0,
    duration_ms   INTEGER NOT NULL DEFAULT 0,
    bitrate       INTEGER,
    version_label TEXT,
    is_primary    INTEGER NOT NULL DEFAULT 1,
    probed_at     TEXT,
    probe_json    TEXT
, sidecar_next_index INTEGER NOT NULL DEFAULT 0, probe_version INTEGER NOT NULL DEFAULT 0, probe_version_at TEXT, incomplete INTEGER NOT NULL DEFAULT 0, playable_ms INTEGER, chapters_at TEXT);
CREATE INDEX media_sources_item ON media_sources(item_id);

-- media_streams
CREATE TABLE media_streams (
    source_id           TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    stream_index        INTEGER NOT NULL,
    type                TEXT NOT NULL CHECK (type IN ('video', 'audio', 'subtitle')),
    codec               TEXT NOT NULL,
    profile             TEXT,
    level               INTEGER,
    bit_depth           INTEGER,
    pix_fmt             TEXT,
    width               INTEGER,
    height              INTEGER,
    fps                 REAL,
    color_primaries     TEXT,
    color_transfer      TEXT,
    color_space         TEXT,
    range_type          TEXT,
    dv_profile          INTEGER,
    channels            INTEGER,
    channel_layout      TEXT,
    sample_rate         INTEGER,
    bitrate             INTEGER,
    language            TEXT,
    title               TEXT,
    is_default          INTEGER NOT NULL DEFAULT 0,
    is_forced           INTEGER NOT NULL DEFAULT 0,
    is_hearing_impaired INTEGER NOT NULL DEFAULT 0,
    is_external         INTEGER NOT NULL DEFAULT 0,
    external_path       TEXT,
    is_text_format      INTEGER NOT NULL DEFAULT 0, detected_language TEXT, external_size INTEGER, external_mtime TEXT, external_index INTEGER, display_width INTEGER, display_height INTEGER, dv_only INTEGER NOT NULL DEFAULT 0, field_order TEXT, display_fps REAL, variable_rate INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (source_id, stream_index)
);

-- music_albums
CREATE TABLE music_albums (
    id          TEXT PRIMARY KEY,
    album_key   TEXT NOT NULL UNIQUE,
    title       TEXT NOT NULL,
    sort_title  TEXT NOT NULL,
    artist_id   TEXT NOT NULL REFERENCES music_artists(id),
    artist      TEXT NOT NULL,
    year        INTEGER NOT NULL DEFAULT 0,
    art         TEXT NOT NULL DEFAULT '',
    track_count INTEGER NOT NULL DEFAULT 0,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    added_at    TEXT NOT NULL,
    created_at  TEXT NOT NULL
, loudness REAL, true_peak REAL, folder_art TEXT NOT NULL DEFAULT '', folder_art_from INTEGER);
CREATE INDEX music_albums_artist ON music_albums(artist_id);
CREATE TRIGGER music_shape_album_delete AFTER DELETE ON music_albums
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_album_insert AFTER INSERT ON music_albums
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_album_update AFTER UPDATE ON music_albums
WHEN (OLD.id, OLD.album_key, OLD.title, OLD.sort_title, OLD.artist_id, OLD.artist, OLD.year,
      OLD.track_count, OLD.duration_ms, OLD.added_at, OLD.created_at)
  IS NOT
     (NEW.id, NEW.album_key, NEW.title, NEW.sort_title, NEW.artist_id, NEW.artist, NEW.year,
      NEW.track_count, NEW.duration_ms, NEW.added_at, NEW.created_at)
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_album_delete AFTER DELETE ON music_albums
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_album_insert AFTER INSERT ON music_albums
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_album_update AFTER UPDATE ON music_albums
WHEN (OLD.id, OLD.album_key, OLD.title, OLD.sort_title, OLD.artist_id, OLD.artist, OLD.year, OLD.art,
      OLD.track_count, OLD.duration_ms, OLD.added_at, OLD.created_at, OLD.loudness, OLD.true_peak)
  IS NOT
     (NEW.id, NEW.album_key, NEW.title, NEW.sort_title, NEW.artist_id, NEW.artist, NEW.year, NEW.art,
      NEW.track_count, NEW.duration_ms, NEW.added_at, NEW.created_at, NEW.loudness, NEW.true_peak)
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;

-- music_artists
CREATE TABLE music_artists (
    id         TEXT PRIMARY KEY,
    name_key   TEXT NOT NULL UNIQUE,
    name       TEXT NOT NULL,
    sort_name  TEXT NOT NULL,
    art        TEXT NOT NULL DEFAULT '',   -- picture (content hash); '' = none
    created_at TEXT NOT NULL
, folder_art TEXT NOT NULL DEFAULT '', folder_art_from INTEGER);
CREATE TRIGGER music_shape_artist_delete AFTER DELETE ON music_artists
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_artist_insert AFTER INSERT ON music_artists
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_artist_update AFTER UPDATE ON music_artists
WHEN (OLD.id, OLD.name_key, OLD.name, OLD.sort_name, OLD.created_at)
  IS NOT
     (NEW.id, NEW.name_key, NEW.name, NEW.sort_name, NEW.created_at)
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_artist_delete AFTER DELETE ON music_artists
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_artist_insert AFTER INSERT ON music_artists
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_artist_update AFTER UPDATE ON music_artists
WHEN (OLD.id, OLD.name_key, OLD.name, OLD.sort_name, OLD.art, OLD.created_at)
  IS NOT
     (NEW.id, NEW.name_key, NEW.name, NEW.sort_name, NEW.art, NEW.created_at)
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;

-- music_discover_hidden
CREATE TABLE music_discover_hidden (
    scope_id  TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    kind      TEXT NOT NULL,
    key       TEXT NOT NULL,
    title     TEXT NOT NULL DEFAULT '',
    artist    TEXT NOT NULL DEFAULT '',
    hidden_at TEXT NOT NULL,
    PRIMARY KEY (scope_id, kind, key)
);

-- music_folders
CREATE TABLE music_folders (
    id         INTEGER PRIMARY KEY,
    name       TEXT NOT NULL,
    root       TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL
, root_identity TEXT NOT NULL DEFAULT '', removed_at TEXT);

-- music_gets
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

-- music_imported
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

-- music_marks_version
CREATE TABLE music_marks_version (
    scope_id TEXT PRIMARY KEY,
    n        INTEGER NOT NULL
);

-- music_pending_moves
CREATE TABLE music_pending_moves (
    kind     TEXT NOT NULL CHECK (kind IN ('album', 'artist')),
    from_id  TEXT NOT NULL,
    to_id    TEXT NOT NULL,
    noted_at TEXT NOT NULL,
    PRIMARY KEY (kind, from_id, to_id)
);

-- music_playlist_tracks
CREATE TABLE music_playlist_tracks (
    id          INTEGER PRIMARY KEY,
    playlist_id TEXT NOT NULL REFERENCES music_playlists(id) ON DELETE CASCADE,
    track_id    TEXT NOT NULL REFERENCES music_tracks(id) ON DELETE CASCADE,
    position    INTEGER NOT NULL,
    added_at    TEXT NOT NULL
);
CREATE INDEX music_playlist_tracks_list  ON music_playlist_tracks(playlist_id, position);
CREATE INDEX music_playlist_tracks_track ON music_playlist_tracks(track_id);
CREATE TRIGGER music_marks_entry_delete AFTER DELETE ON music_playlist_tracks
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT pl.scope_id, 0 FROM music_playlists pl WHERE pl.id = OLD.playlist_id
           AND NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = pl.scope_id);
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = OLD.playlist_id);
END;
CREATE TRIGGER music_marks_entry_insert AFTER INSERT ON music_playlist_tracks
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT pl.scope_id, 0 FROM music_playlists pl WHERE pl.id = NEW.playlist_id
           AND NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = pl.scope_id);
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = NEW.playlist_id);
END;
CREATE TRIGGER music_marks_entry_update AFTER UPDATE ON music_playlist_tracks
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT pl.scope_id, 0 FROM music_playlists pl WHERE pl.id = NEW.playlist_id
           AND NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = pl.scope_id);
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = NEW.playlist_id);
END;

-- music_playlists
CREATE TABLE music_playlists (
    id         TEXT PRIMARY KEY,
    scope_id   TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX music_playlists_scope ON music_playlists(scope_id);
CREATE TRIGGER music_marks_playlist_delete AFTER DELETE ON music_playlists
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT OLD.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = OLD.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = OLD.scope_id;
END;
CREATE TRIGGER music_marks_playlist_insert AFTER INSERT ON music_playlists
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT NEW.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = NEW.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = NEW.scope_id;
END;
CREATE TRIGGER music_marks_playlist_update AFTER UPDATE ON music_playlists
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT NEW.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = NEW.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = NEW.scope_id;
END;

-- music_plays
CREATE TABLE music_plays (
    scope_id  TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    track_id  TEXT NOT NULL REFERENCES music_tracks(id) ON DELETE CASCADE,
    reported  INTEGER NOT NULL,
    played_at TEXT NOT NULL, source TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (scope_id, track_id, reported)
);
CREATE INDEX music_plays_recent ON music_plays(scope_id, played_at DESC);
CREATE INDEX music_plays_track ON music_plays(track_id);

-- music_source_songs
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

-- music_track_artists
CREATE TABLE music_track_artists (
    track_id  TEXT NOT NULL REFERENCES music_tracks(id) ON DELETE CASCADE,
    artist_id TEXT NOT NULL REFERENCES music_artists(id) ON DELETE CASCADE,
    position  INTEGER NOT NULL,
    PRIMARY KEY (track_id, artist_id)
);
CREATE INDEX music_track_artists_artist ON music_track_artists(artist_id);

-- music_track_genres
CREATE TABLE music_track_genres (
    track_id  TEXT NOT NULL REFERENCES music_tracks(id) ON DELETE CASCADE,
    genre_key TEXT NOT NULL,
    genre     TEXT NOT NULL,
    position  INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (track_id, genre_key)
);
CREATE INDEX music_track_genres_key ON music_track_genres(genre_key, track_id);

-- music_tracks
CREATE TABLE music_tracks (
    id            TEXT PRIMARY KEY,
    folder_id     INTEGER NOT NULL REFERENCES music_folders(id) ON DELETE CASCADE,
    path          TEXT NOT NULL UNIQUE,
    size          INTEGER NOT NULL,
    mtime         INTEGER NOT NULL,            -- unix nanoseconds
    identity      TEXT NOT NULL,
    title         TEXT NOT NULL,
    sort_title    TEXT NOT NULL,
    artist        TEXT NOT NULL,               -- as tagged ("A feat. B")
    artist_id     TEXT NOT NULL REFERENCES music_artists(id),
    album_id      TEXT REFERENCES music_albums(id) ON DELETE SET NULL,
    album         TEXT NOT NULL DEFAULT '',    -- as tagged
    album_artist  TEXT NOT NULL DEFAULT '',    -- the album's artist, one name
    disc          INTEGER NOT NULL DEFAULT 0,
    track         INTEGER NOT NULL DEFAULT 0,
    year          INTEGER NOT NULL DEFAULT 0,
    genres        TEXT NOT NULL DEFAULT '',    -- JSON list
    duration_ms   INTEGER NOT NULL DEFAULT 0,
    container     TEXT NOT NULL DEFAULT '',
    codec         TEXT NOT NULL DEFAULT '',
    bitrate       INTEGER NOT NULL DEFAULT 0,  -- bits per second
    sample_rate   INTEGER NOT NULL DEFAULT 0,
    bit_depth     INTEGER NOT NULL DEFAULT 0,
    channels      INTEGER NOT NULL DEFAULT 0,
    art           TEXT NOT NULL DEFAULT '',    -- the file's own picture (content hash)
    lyrics        TEXT NOT NULL DEFAULT '',    -- where lyrics are: 'lrc' | 'txt' | 'embedded' | ''
    lyrics_text   TEXT NOT NULL DEFAULT '',    -- the lyrics the file itself carries
    mb_recording  TEXT NOT NULL DEFAULT '',
    mb_album      TEXT NOT NULL DEFAULT '',
    gain_track    REAL,                        -- ReplayGain, dB, as tagged
    peak_track    REAL,
    gain_album    REAL,
    peak_album    REAL,
    search        TEXT NOT NULL DEFAULT '',    -- folded title, artist and album
    missing_since TEXT,
    added_at      TEXT NOT NULL,
    updated_at    TEXT NOT NULL
, loudness REAL, true_peak REAL, loudness_mtime INTEGER NOT NULL DEFAULT 0, loudness_tries INTEGER NOT NULL DEFAULT 0, loudness_blocks BLOB, lyrics_online TEXT NOT NULL DEFAULT '', lyrics_online_at INTEGER NOT NULL DEFAULT 0, measured_ms INTEGER, ctime INTEGER NOT NULL DEFAULT 0, mb_release_group TEXT NOT NULL DEFAULT '');
CREATE INDEX music_tracks_added    ON music_tracks(added_at DESC);
CREATE INDEX music_tracks_album    ON music_tracks(album_id);
CREATE INDEX music_tracks_artist   ON music_tracks(artist_id);
CREATE INDEX music_tracks_identity ON music_tracks(identity);
CREATE TRIGGER music_shape_track_delete AFTER DELETE ON music_tracks
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_track_insert AFTER INSERT ON music_tracks
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_track_update AFTER UPDATE ON music_tracks
WHEN (OLD.id, OLD.folder_id, OLD.path, OLD.size, OLD.mtime, OLD.identity, OLD.title, OLD.sort_title,
      OLD.artist, OLD.artist_id, OLD.album_id, OLD.album, OLD.album_artist, OLD.disc, OLD.track, OLD.year,
      OLD.genres, OLD.duration_ms, OLD.container, OLD.codec, OLD.bitrate, OLD.sample_rate, OLD.bit_depth,
      OLD.channels, OLD.lyrics, OLD.lyrics_text, OLD.mb_recording, OLD.mb_album, OLD.gain_track,
      OLD.peak_track, OLD.gain_album, OLD.peak_album, OLD.search, OLD.missing_since, OLD.added_at)
  IS NOT
     (NEW.id, NEW.folder_id, NEW.path, NEW.size, NEW.mtime, NEW.identity, NEW.title, NEW.sort_title,
      NEW.artist, NEW.artist_id, NEW.album_id, NEW.album, NEW.album_artist, NEW.disc, NEW.track, NEW.year,
      NEW.genres, NEW.duration_ms, NEW.container, NEW.codec, NEW.bitrate, NEW.sample_rate, NEW.bit_depth,
      NEW.channels, NEW.lyrics, NEW.lyrics_text, NEW.mb_recording, NEW.mb_album, NEW.gain_track,
      NEW.peak_track, NEW.gain_album, NEW.peak_album, NEW.search, NEW.missing_since, NEW.added_at)
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_track_delete AFTER DELETE ON music_tracks
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_track_insert AFTER INSERT ON music_tracks
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_track_update AFTER UPDATE ON music_tracks
WHEN (OLD.id, OLD.folder_id, OLD.path, OLD.size, OLD.mtime, OLD.identity, OLD.title, OLD.sort_title,
      OLD.artist, OLD.artist_id, OLD.album_id, OLD.album, OLD.album_artist, OLD.disc, OLD.track, OLD.year,
      OLD.genres, OLD.duration_ms, OLD.container, OLD.codec, OLD.bitrate, OLD.sample_rate, OLD.bit_depth,
      OLD.channels, OLD.art, OLD.lyrics, OLD.lyrics_text, OLD.mb_recording, OLD.mb_album, OLD.gain_track,
      OLD.peak_track, OLD.gain_album, OLD.peak_album, OLD.search, OLD.missing_since, OLD.added_at,
      OLD.loudness, OLD.true_peak, OLD.loudness_blocks, OLD.lyrics_online, OLD.measured_ms, OLD.loudness_mtime)
  IS NOT
     (NEW.id, NEW.folder_id, NEW.path, NEW.size, NEW.mtime, NEW.identity, NEW.title, NEW.sort_title,
      NEW.artist, NEW.artist_id, NEW.album_id, NEW.album, NEW.album_artist, NEW.disc, NEW.track, NEW.year,
      NEW.genres, NEW.duration_ms, NEW.container, NEW.codec, NEW.bitrate, NEW.sample_rate, NEW.bit_depth,
      NEW.channels, NEW.art, NEW.lyrics, NEW.lyrics_text, NEW.mb_recording, NEW.mb_album, NEW.gain_track,
      NEW.peak_track, NEW.gain_album, NEW.peak_album, NEW.search, NEW.missing_since, NEW.added_at,
      NEW.loudness, NEW.true_peak, NEW.loudness_blocks, NEW.lyrics_online, NEW.measured_ms, NEW.loudness_mtime)
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;

-- music_user_data
CREATE TABLE music_user_data (
    scope_id       TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    kind           TEXT NOT NULL CHECK (kind IN ('track', 'album', 'artist')),
    ref_id         TEXT NOT NULL,
    play_count     INTEGER NOT NULL DEFAULT 0,
    last_played_at TEXT,
    is_favorite    INTEGER NOT NULL DEFAULT 0,
    favorited_at   TEXT,
    PRIMARY KEY (scope_id, kind, ref_id)
);
CREATE INDEX music_user_data_ref ON music_user_data(kind, ref_id);
CREATE TRIGGER music_marks_data_delete AFTER DELETE ON music_user_data
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT OLD.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = OLD.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = OLD.scope_id;
END;
CREATE TRIGGER music_marks_data_insert AFTER INSERT ON music_user_data
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT NEW.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = NEW.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = NEW.scope_id;
END;
CREATE TRIGGER music_marks_data_update AFTER UPDATE ON music_user_data
WHEN (OLD.scope_id, OLD.kind, OLD.ref_id, OLD.play_count, OLD.last_played_at, OLD.is_favorite, OLD.favorited_at)
  IS NOT
     (NEW.scope_id, NEW.kind, NEW.ref_id, NEW.play_count, NEW.last_played_at, NEW.is_favorite, NEW.favorited_at)
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT NEW.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = NEW.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = NEW.scope_id;
END;

-- music_version
CREATE TABLE music_version (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    n  INTEGER NOT NULL
, shape INTEGER NOT NULL DEFAULT 0);

-- podcast_episodes
CREATE TABLE podcast_episodes (
    id           TEXT PRIMARY KEY,            -- 'e' and 32 letters
    show_id      TEXT NOT NULL REFERENCES podcast_shows(id) ON DELETE CASCADE,
    guid         TEXT NOT NULL DEFAULT '',
    media_url    TEXT NOT NULL,
    title        TEXT NOT NULL,
    published_at TEXT,
    first_seen   TEXT NOT NULL,
    season       INTEGER,
    number       TEXT NOT NULL DEFAULT '',
    part         TEXT NOT NULL DEFAULT 'full' CHECK (part IN ('full', 'trailer', 'bonus')),
    feed_ms      INTEGER NOT NULL DEFAULT 0,
    image        TEXT NOT NULL DEFAULT '',
    link         TEXT NOT NULL DEFAULT '',
    chapters_url TEXT NOT NULL DEFAULT '',
    fresh        INTEGER NOT NULL DEFAULT 0,
    said         TEXT NOT NULL
);
CREATE INDEX podcast_episodes_show ON podcast_episodes(show_id, published_at);

-- podcast_follows
CREATE TABLE podcast_follows (
    scope_id      TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    show_id       TEXT NOT NULL REFERENCES podcast_shows(id) ON DELETE CASCADE,
    followed_at   TEXT NOT NULL,
    first_episode TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (scope_id, show_id)
);
CREATE INDEX podcast_follows_show ON podcast_follows(show_id);

-- podcast_former_feeds
CREATE TABLE podcast_former_feeds (
    feed_url TEXT PRIMARY KEY,
    show_id  TEXT NOT NULL REFERENCES podcast_shows(id) ON DELETE CASCADE
);
CREATE INDEX podcast_former_feeds_show ON podcast_former_feeds(show_id);

-- podcast_notes
CREATE TABLE podcast_notes (
    episode_id TEXT PRIMARY KEY REFERENCES podcast_episodes(id) ON DELETE CASCADE,
    notes      BLOB NOT NULL,
    chapters   TEXT NOT NULL DEFAULT '[]'     -- JSON [{startMs, title}]
);

-- podcast_shows
CREATE TABLE podcast_shows (
    id            TEXT PRIMARY KEY,           -- 's' and 32 letters
    feed_url      TEXT NOT NULL UNIQUE,
    title         TEXT NOT NULL,
    author        TEXT NOT NULL DEFAULT '',
    description   TEXT NOT NULL DEFAULT '',   -- HTML or plain, as the feed has it
    link          TEXT NOT NULL DEFAULT '',
    language      TEXT NOT NULL DEFAULT '',
    image         TEXT NOT NULL DEFAULT '',
    serial        INTEGER NOT NULL DEFAULT 0, -- told in order: its first episode comes first
    etag          TEXT NOT NULL DEFAULT '',
    last_modified TEXT NOT NULL DEFAULT '',
    added_at      TEXT NOT NULL,
    asked_at      TEXT,
    ok_at         TEXT,
    next_at       TEXT,
    failures      INTEGER NOT NULL DEFAULT 0,
    trouble       TEXT NOT NULL DEFAULT ''    -- gone, missing, locked, no_feed, too_large, away
);

-- profiles
CREATE TABLE profiles (
    id          TEXT PRIMARY KEY,
    user_id     TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name        TEXT NOT NULL,
    avatar_url  TEXT,          -- where the picture came from (AniList character image)
    avatar_path TEXT,          -- cached copy on disk
    avatar_name TEXT,          -- the character's name, for the picker
    is_default  INTEGER NOT NULL DEFAULT 0,
    created_at  TEXT NOT NULL
);
CREATE UNIQUE INDEX profiles_one_default ON profiles(user_id) WHERE is_default = 1;
CREATE INDEX profiles_user ON profiles(user_id);

-- requests
CREATE TABLE "requests" (
    id           TEXT PRIMARY KEY,
    media_type   TEXT NOT NULL CHECK (media_type IN ('tv', 'movie')),
    tmdb_id      INTEGER NOT NULL,
    title        TEXT NOT NULL,
    year         INTEGER,
    poster_path  TEXT,
    user_id      TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status       TEXT NOT NULL CHECK (status IN ('pending', 'sent', 'failed', 'approval', 'declined')),
    arr_id       INTEGER,
    error        TEXT,
    created_at   TEXT NOT NULL,
    updated_at   TEXT NOT NULL,
    seasons      TEXT,
    requested_by TEXT,
    episodes     TEXT, film_scope TEXT NOT NULL DEFAULT '',
    UNIQUE (media_type, tmdb_id)
);

-- schema_migrations
CREATE TABLE schema_migrations (version TEXT PRIMARY KEY, applied_at TEXT NOT NULL);

-- segment_detection
CREATE TABLE segment_detection (
    source_id   TEXT PRIMARY KEY REFERENCES media_sources(id) ON DELETE CASCADE,
    version     INTEGER NOT NULL,
    detected_at TEXT NOT NULL,
    aniskip_mal TEXT
, failed_passes INTEGER NOT NULL DEFAULT 0);

-- series_characters
CREATE TABLE series_characters (
    series_id    TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    pos          INTEGER NOT NULL,          -- order in the cast, leads first
    source       TEXT NOT NULL,             -- anilist | tmdb
    char_id      INTEGER NOT NULL,          -- AniList character id; minus the TMDB person id
    name         TEXT NOT NULL,
    image        TEXT NOT NULL,
    series_title TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (series_id, pos)
);

-- series_characters_state
CREATE TABLE series_characters_state (
    series_id  TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE,
    fetched_at TEXT NOT NULL,
    ok         INTEGER NOT NULL,
    attempts   INTEGER NOT NULL DEFAULT 1
);

-- settings
CREATE TABLE settings (
    key        TEXT PRIMARY KEY,
    value      TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

-- user_item_data
CREATE TABLE "user_item_data" (
    scope_id              TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    item_guid             TEXT NOT NULL,
    position_ms           INTEGER NOT NULL DEFAULT 0,
    play_count            INTEGER NOT NULL DEFAULT 0,
    played                INTEGER NOT NULL DEFAULT 0,
    is_favorite           INTEGER NOT NULL DEFAULT 0,
    last_played_at        TEXT,
    audio_stream_index    INTEGER,
    subtitle_stream_index INTEGER, marked_at TEXT, audio_stream_key TEXT, subtitle_stream_key TEXT, continue_hidden_at TEXT, audio_stream_key_for INTEGER, subtitle_stream_key_for INTEGER,
    PRIMARY KEY (scope_id, item_guid)
);
CREATE INDEX user_item_data_guid ON user_item_data(item_guid);

-- user_library_access
CREATE TABLE user_library_access (
    user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    library_id INTEGER NOT NULL REFERENCES libraries(id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, library_id)
);

-- users
CREATE TABLE users (
    id                       TEXT PRIMARY KEY,
    name                     TEXT NOT NULL UNIQUE COLLATE NOCASE,
    password_hash            TEXT,
    is_admin                 INTEGER NOT NULL DEFAULT 0,
    is_disabled              INTEGER NOT NULL DEFAULT 0,
    max_parental_rating      INTEGER,
    remote_bitrate_cap       INTEGER,
    subtitle_mode            TEXT NOT NULL DEFAULT 'default',
    subtitle_language        TEXT,
    audio_language           TEXT,
    remember_track_selection INTEGER NOT NULL DEFAULT 1,
    created_at               TEXT NOT NULL
, accepted_terms TEXT, role TEXT NOT NULL DEFAULT 'requester');

-- webhook_events
CREATE TABLE webhook_events (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    at         TEXT NOT NULL,
    source     TEXT NOT NULL,          -- sonarr | radarr
    event_type TEXT NOT NULL,          -- Download, Rename, EpisodeFileDelete, ...
    title      TEXT NOT NULL DEFAULT '',
    path       TEXT NOT NULL DEFAULT '',
    result     TEXT NOT NULL DEFAULT '' -- ingested | removed | renamed | ignored | error: ...
);
CREATE INDEX webhook_events_at ON webhook_events(at);
