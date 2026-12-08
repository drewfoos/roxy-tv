-- Two counters for clients that keep what they read (a phone app, a browser's cache):
-- one of the music itself, one of what a profile noted about it. A client that finds
-- both where it left them has nothing to read again.

-- music_version counts every change to the songs, albums and artists: a file added,
-- changed, gone or back, a loudness measured, lyrics found. A list read in pages compares
-- it between pages to know that its rows and their order were read from one state.
--
-- A row written with what it already held does not count: the scan brings every album and
-- artist in line with the songs each time it runs (every few minutes), and almost always
-- nothing is different. Nor do the columns that only say how the server got on (when a
-- row was written, how often a measurement was tried, when lyrics were last asked for).
-- The store's test names every column of the three tables as counted or not, so a column
-- added later cannot be left out without anyone deciding so.
CREATE TABLE music_version (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    n  INTEGER NOT NULL
);
INSERT INTO music_version (id, n) VALUES (1, 0);

CREATE TRIGGER music_version_track_insert AFTER INSERT ON music_tracks
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_track_delete AFTER DELETE ON music_tracks
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_track_update AFTER UPDATE ON music_tracks
WHEN (OLD.id, OLD.folder_id, OLD.path, OLD.size, OLD.mtime, OLD.identity, OLD.title, OLD.sort_title,
      OLD.artist, OLD.artist_id, OLD.album_id, OLD.album, OLD.album_artist, OLD.disc, OLD.track, OLD.year,
      OLD.genres, OLD.duration_ms, OLD.container, OLD.codec, OLD.bitrate, OLD.sample_rate, OLD.bit_depth,
      OLD.channels, OLD.art, OLD.lyrics, OLD.lyrics_text, OLD.mb_recording, OLD.mb_album, OLD.gain_track,
      OLD.peak_track, OLD.gain_album, OLD.peak_album, OLD.search, OLD.missing_since, OLD.added_at,
      OLD.loudness, OLD.true_peak, OLD.loudness_blocks, OLD.lyrics_online, OLD.measured_ms)
  IS NOT
     (NEW.id, NEW.folder_id, NEW.path, NEW.size, NEW.mtime, NEW.identity, NEW.title, NEW.sort_title,
      NEW.artist, NEW.artist_id, NEW.album_id, NEW.album, NEW.album_artist, NEW.disc, NEW.track, NEW.year,
      NEW.genres, NEW.duration_ms, NEW.container, NEW.codec, NEW.bitrate, NEW.sample_rate, NEW.bit_depth,
      NEW.channels, NEW.art, NEW.lyrics, NEW.lyrics_text, NEW.mb_recording, NEW.mb_album, NEW.gain_track,
      NEW.peak_track, NEW.gain_album, NEW.peak_album, NEW.search, NEW.missing_since, NEW.added_at,
      NEW.loudness, NEW.true_peak, NEW.loudness_blocks, NEW.lyrics_online, NEW.measured_ms)
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;

CREATE TRIGGER music_version_album_insert AFTER INSERT ON music_albums
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_album_delete AFTER DELETE ON music_albums
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_album_update AFTER UPDATE ON music_albums
WHEN (OLD.id, OLD.album_key, OLD.title, OLD.sort_title, OLD.artist_id, OLD.artist, OLD.year, OLD.art,
      OLD.track_count, OLD.duration_ms, OLD.added_at, OLD.created_at, OLD.loudness, OLD.true_peak)
  IS NOT
     (NEW.id, NEW.album_key, NEW.title, NEW.sort_title, NEW.artist_id, NEW.artist, NEW.year, NEW.art,
      NEW.track_count, NEW.duration_ms, NEW.added_at, NEW.created_at, NEW.loudness, NEW.true_peak)
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;

CREATE TRIGGER music_version_artist_insert AFTER INSERT ON music_artists
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_artist_delete AFTER DELETE ON music_artists
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;
CREATE TRIGGER music_version_artist_update AFTER UPDATE ON music_artists
WHEN (OLD.id, OLD.name_key, OLD.name, OLD.sort_name, OLD.art, OLD.created_at)
  IS NOT
     (NEW.id, NEW.name_key, NEW.name, NEW.sort_name, NEW.art, NEW.created_at)
BEGIN UPDATE music_version SET n = n + 1 WHERE id = 1; END;

-- music_marks_version counts, for each profile, every change to what that profile noted:
-- favourites, plays, its playlists and what is in them. (A profile that noted nothing yet
-- has no row: its count is 0.)
--
-- The row is made by an INSERT that looks first, not by INSERT OR IGNORE: inside a trigger
-- the statement that fired it decides what a conflict does, and the store's own writes to
-- these tables are upserts (a second favourite failed on this table's key).
CREATE TABLE music_marks_version (
    scope_id TEXT PRIMARY KEY,
    n        INTEGER NOT NULL
);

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
CREATE TRIGGER music_marks_data_delete AFTER DELETE ON music_user_data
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
CREATE TRIGGER music_marks_playlist_delete AFTER DELETE ON music_playlists
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT OLD.scope_id, 0 WHERE NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = OLD.scope_id);
    UPDATE music_marks_version SET n = n + 1 WHERE scope_id = OLD.scope_id;
END;

-- What is in a playlist belongs to the playlist's profile. (When a playlist is deleted
-- its entries go with it and find no playlist to ask: the playlist's own trigger counts.)
CREATE TRIGGER music_marks_entry_insert AFTER INSERT ON music_playlist_tracks
BEGIN
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = NEW.playlist_id);
END;
CREATE TRIGGER music_marks_entry_update AFTER UPDATE ON music_playlist_tracks
BEGIN
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = NEW.playlist_id);
END;
CREATE TRIGGER music_marks_entry_delete AFTER DELETE ON music_playlist_tracks
BEGIN
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = OLD.playlist_id);
END;
