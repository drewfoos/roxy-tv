-- Manga (docs/api/manga.md): apart from items, as music is. A folder holds series, a
-- series one or more editions (the same volumes by another publisher or translator, and a
-- shelf of extras), an edition its volumes; a volume is one archive of pages.
CREATE TABLE manga_folders (
    id            INTEGER PRIMARY KEY,
    name          TEXT NOT NULL,
    root          TEXT NOT NULL UNIQUE,
    root_identity TEXT NOT NULL DEFAULT '',
    created_at    TEXT NOT NULL
);

-- dir is the series' folder below the manga folder. What AniList says of it is in the
-- columns from anilist_id on; asked_at is when it was last asked, asked_ok whether it
-- answered (a series it does not know has asked_ok = 1 and no anilist_id).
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

CREATE TABLE manga_editions (
    id        TEXT PRIMARY KEY,
    series_id TEXT NOT NULL REFERENCES manga_series(id) ON DELETE CASCADE,
    dir       TEXT NOT NULL,                -- below the series' folder; '' for the folder itself
    name      TEXT NOT NULL,
    kind      TEXT NOT NULL CHECK (kind IN ('main', 'other', 'extra')),
    UNIQUE (series_id, dir)
);

-- identity says which file it is by its bytes (its size, beginning and end), so that a
-- volume that was renamed or moved is the same volume, with the reading noted of it.
-- pages and chapters are the archive's own, as the last read found them.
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

-- How far a profile is in a volume. No reference to the volume: a folder taken out of the
-- library and added again finds its reading where it was.
CREATE TABLE manga_progress (
    scope_id    TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
    volume_id   TEXT NOT NULL,
    page        INTEGER NOT NULL,             -- from 0
    finished    INTEGER NOT NULL DEFAULT 0,
    read_at     TEXT NOT NULL,                -- when it was read, by the reader's clock
    PRIMARY KEY (scope_id, volume_id)
);

-- How a profile reads a series: '' or NULL where it has chosen nothing.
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
