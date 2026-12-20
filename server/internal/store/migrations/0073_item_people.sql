-- The people a title's .nfo names (Kodi's <actor>, <director>, <credits>; Jellyfin's
-- <writer>): the cast and crew of a title no provider knows (a home video, a fan edit), and
-- the crew of any. Written by the metadata pass from the .nfo beside the media, as it is
-- (a title whose .nfo names nobody has no rows). kind: 'actor', 'director' or 'writer';
-- sort: the order the .nfo gives (an actor's <order>, else as written); role: an actor's
-- part ('' for none and for crew).
CREATE TABLE item_people (
    item_id TEXT NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    kind    TEXT NOT NULL CHECK (kind IN ('actor', 'director', 'writer')),
    sort    INTEGER NOT NULL,
    name    TEXT NOT NULL,
    role    TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (item_id, kind, sort)
);
