-- What a newer build keeps so that an older build's writes are known for what they are
-- (a rollback: an older build run on this database, then this one again).
--
-- audio_stream_key_for, subtitle_stream_key_for: the stream number a saved choice's key
-- (0062) was taken from. A build from before 0062 saves the number alone and leaves the
-- key as it was: read back, the key named the track chosen before, and the choice made
-- under the older build was undone. A key made for another number than the one saved,
-- whose track is not at the number saved, is not read (userdata.go, savedAudio). NULL: a
-- key written before this, by a build that writes the number and the key together.
ALTER TABLE user_item_data ADD COLUMN audio_stream_key_for INTEGER;
ALTER TABLE user_item_data ADD COLUMN subtitle_stream_key_for INTEGER;

-- probe_version, probe_version_at: the revision of the prober that read a source's file
-- (probe.Version), and the probed_at of the write that said so. An older build that reads
-- the file again leaves both as they were and sets probed_at: a source whose
-- probe_version_at is not its probed_at was read by an older prober. Sources read before
-- this have 0, and are read again in the background, as are those (media.go,
-- SourcesToProbeAgain).
ALTER TABLE media_sources ADD COLUMN probe_version INTEGER NOT NULL DEFAULT 0;
ALTER TABLE media_sources ADD COLUMN probe_version_at TEXT;
