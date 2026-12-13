-- What an audit of the music found (2026-12-13) that is the database's to put right.

-- A listen is kept under its profile first (the table's key). Removing a song, and
-- moving a song's listens to the copy of it that stays, look by the song alone: without
-- an index of their own they read the whole log, once for every song.
CREATE INDEX music_plays_track ON music_plays(track_id);

-- What is in a playlist belongs to the playlist's profile, and a change to it moves that
-- profile's counter. The three triggers of 0056 only moved a counter that was there: a
-- profile whose playlists are older than the counter, and that has noted nothing since,
-- has none, and a song taken out of its playlist (its file gone for good) changed the
-- playlist with the counter standing still at "0". They make the counter first now, as
-- every other trigger of the marks does. (When a playlist is deleted its entries go with
-- it and find no playlist to ask: the playlist's own trigger counts.)
DROP TRIGGER music_marks_entry_insert;
DROP TRIGGER music_marks_entry_update;
DROP TRIGGER music_marks_entry_delete;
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
CREATE TRIGGER music_marks_entry_delete AFTER DELETE ON music_playlist_tracks
BEGIN
    INSERT INTO music_marks_version (scope_id, n)
        SELECT pl.scope_id, 0 FROM music_playlists pl WHERE pl.id = OLD.playlist_id
           AND NOT EXISTS (SELECT 1 FROM music_marks_version WHERE scope_id = pl.scope_id);
    UPDATE music_marks_version SET n = n + 1
     WHERE scope_id = (SELECT scope_id FROM music_playlists WHERE id = OLD.playlist_id);
END;

-- A song's peak was the highest sample of its file. One damaged frame decodes to a spike
-- far over full scale, and the song (and its album) was then played that much quieter
-- than everything else. The measuring leaves such a spike out now (music/loudness.go):
-- the songs it can have been are measured once more. No sound that is not damage peaks
-- more than 4 dB over full scale.
UPDATE music_tracks SET loudness_mtime = 0 WHERE true_peak > 4;
