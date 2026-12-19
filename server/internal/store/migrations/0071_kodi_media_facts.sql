-- A song's file as the scan last saw it, beside its size and modification time: its change
-- time (ctime, ns; 0 = not known), which no program can set back. A tag edited in place
-- by a tool that keeps the file's time ("preserve modification time": Mp3tag, foobar2000,
-- Picard) into the tag's padding (the size stays) was never read again.
ALTER TABLE music_tracks ADD COLUMN ctime INTEGER NOT NULL DEFAULT 0;

-- The MusicBrainz release group the file is tagged with ('' = none): two albums of one
-- title by one artist (Weezer's "Weezer"s) are kept apart by it.
ALTER TABLE music_tracks ADD COLUMN mb_release_group TEXT NOT NULL DEFAULT '';

-- The rate a display is set to for a video (frames a second), worked out by the probe from
-- the file's own statistics, its declared rate or its packets' times: a standard rate.
-- NULL: not worked out (probed before this, or no one standard rate). variable_rate: the
-- frames come at no one standard rate (a file of mixed rates): no display mode fits it.
ALTER TABLE media_streams ADD COLUMN display_fps REAL;
ALTER TABLE media_streams ADD COLUMN variable_rate INTEGER NOT NULL DEFAULT 0;

-- A file that ends before its own header says (a copy cut short): incomplete, and how far
-- it plays (ms; NULL = not known).
ALTER TABLE media_sources ADD COLUMN incomplete INTEGER NOT NULL DEFAULT 0;
ALTER TABLE media_sources ADD COLUMN playable_ms INTEGER;
