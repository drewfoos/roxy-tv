-- What a sweep of the music side found in the schema.

-- An album's or an artist's picture from a file in its folder (cover.jpg, artist.jpg) is
-- kept apart from the picture taken from the songs. It was written over `art`, after
-- `art` had been reset to the songs' picture for EVERY album and artist, by the scan of
-- each folder: with two music folders only the folder scanned last kept its covers,
-- removing a folder took every remaining cover away until the next scan, and every scan
-- of a library with one such cover changed rows twice that ended as they were (the
-- library's counter moved with nothing changed). `art` is what is shown: the folder's
-- picture when there is one, else the songs'.
ALTER TABLE music_albums ADD COLUMN folder_art TEXT NOT NULL DEFAULT '';
ALTER TABLE music_artists ADD COLUMN folder_art TEXT NOT NULL DEFAULT '';

-- The library's counter also counts loudness_mtime: whether a song's measurement belongs
-- to its file as it is now. A list says `measuredMs` only while it does. A file touched or
-- retagged lost it (the counter moved), the measurement made again wrote the same figures
-- with the new time, `measuredMs` was back, and the counter had not moved: a client that
-- keeps lists by the counter never learned of it.
DROP TRIGGER music_version_track_update;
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

-- A file with one channel was measured as one speaker; it is played on two, 3 LU louder
-- than that (the meter now counts it so). Songs measured the old way are measured again.
UPDATE music_tracks SET loudness_mtime = 0 WHERE channels = 1 AND loudness IS NOT NULL;
