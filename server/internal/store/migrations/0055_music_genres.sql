-- Genres, to be listed and filtered by. A song's genres were read from its tags and kept
-- with it as a list (music_tracks.genres), which nothing could look into without reading
-- every song: there was no list of genres and no "songs of this genre".
--
-- One row a genre a song: genre_key is the name as it is found and counted by (ASCII
-- letters in lower case, without spaces, hyphens or underscores: "Hip-Hop", "hip hop" and
-- "HipHop" are one genre), genre the name as the file spells it. The list on the song
-- stays: it is what a song's own answer carries.
CREATE TABLE music_track_genres (
    track_id  TEXT NOT NULL REFERENCES music_tracks(id) ON DELETE CASCADE,
    genre_key TEXT NOT NULL,
    genre     TEXT NOT NULL,
    position  INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (track_id, genre_key)
);
CREATE INDEX music_track_genres_key ON music_track_genres(genre_key, track_id);

-- The songs that are there already (a song read from now on writes its own rows).
INSERT OR IGNORE INTO music_track_genres (track_id, genre_key, genre, position)
SELECT t.id, replace(replace(replace(lower(trim(j.value)), ' ', ''), '-', ''), '_', ''), trim(j.value), j.key
FROM music_tracks t, json_each(CASE WHEN json_valid(t.genres) THEN t.genres ELSE '[]' END) j
WHERE j.type = 'text' AND replace(replace(replace(trim(j.value), ' ', ''), '-', ''), '_', '') <> '';
