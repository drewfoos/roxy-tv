-- What the music audit of 2026-12-13 left for the database (second part).

-- An album whose songs are all given another album's name (a title put right), or an
-- artist respelled on all of theirs, takes along what the profiles noted about it. Which
-- old one became which new one was known only to the scan that read the files, in its
-- memory, for the length of one pass: a pass that failed, or a server that stopped, after
-- the songs were saved and before the marks were carried, and the next pass found
-- nothing changed, removed the old album and left its favourite on an id nothing has.
-- It is written down with the song, in the same transaction, and stays until it is settled.
CREATE TABLE music_pending_moves (
    kind     TEXT NOT NULL CHECK (kind IN ('album', 'artist')),
    from_id  TEXT NOT NULL,
    to_id    TEXT NOT NULL,
    noted_at TEXT NOT NULL,
    PRIMARY KEY (kind, from_id, to_id)
);

-- A cover file in a folder is an album's (or an artist's) picture before any song's own.
-- With songs of one album in two music folders, each with a cover file of its own, each
-- folder's scan wrote its picture over the other's: the cover changed at every pass, and
-- so did the library's counter, for good. Which folder a picture came from is kept: the
-- music folder added first that has one gives it, and a folder takes away only its own.
-- (Where a picture comes from is not part of the music: the counter does not go by it.)
ALTER TABLE music_albums ADD COLUMN folder_art_from INTEGER;
ALTER TABLE music_artists ADD COLUMN folder_art_from INTEGER;
