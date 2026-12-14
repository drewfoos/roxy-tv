-- A second counter of the music, for lists read in pages.
--
-- music_version counts every change, and a list read in pages compared it between pages
-- to know that its rows and their order were read from one state. It also counts what the
-- server fills in by itself long after a scan: a song's loudness (one change a song,
-- several a second, for as long as a library is being measured), lyrics found online, a
-- picture. None of those adds, removes or reorders a row, and a client that started a
-- paged read over at each of them never finished it while such a pass ran.
--
-- shape counts only what can change which rows a list has and in what order: a song, an
-- album or an artist that comes or goes, and every column of theirs that music_version
-- counts except the ones filled in later (pictures, loudness, what was measured of a
-- file, lyrics found online). Pages compare shape; version still says "something a client
-- shows may have changed". The store's test names every column as part of one or not.
ALTER TABLE music_version ADD COLUMN shape INTEGER NOT NULL DEFAULT 0;
UPDATE music_version SET shape = n;

CREATE TRIGGER music_shape_track_insert AFTER INSERT ON music_tracks
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_track_delete AFTER DELETE ON music_tracks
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

CREATE TRIGGER music_shape_album_insert AFTER INSERT ON music_albums
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_album_delete AFTER DELETE ON music_albums
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_album_update AFTER UPDATE ON music_albums
WHEN (OLD.id, OLD.album_key, OLD.title, OLD.sort_title, OLD.artist_id, OLD.artist, OLD.year,
      OLD.track_count, OLD.duration_ms, OLD.added_at, OLD.created_at)
  IS NOT
     (NEW.id, NEW.album_key, NEW.title, NEW.sort_title, NEW.artist_id, NEW.artist, NEW.year,
      NEW.track_count, NEW.duration_ms, NEW.added_at, NEW.created_at)
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;

CREATE TRIGGER music_shape_artist_insert AFTER INSERT ON music_artists
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_artist_delete AFTER DELETE ON music_artists
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
CREATE TRIGGER music_shape_artist_update AFTER UPDATE ON music_artists
WHEN (OLD.id, OLD.name_key, OLD.name, OLD.sort_name, OLD.created_at)
  IS NOT
     (NEW.id, NEW.name_key, NEW.name, NEW.sort_name, NEW.created_at)
BEGIN UPDATE music_version SET shape = shape + 1 WHERE id = 1; END;
