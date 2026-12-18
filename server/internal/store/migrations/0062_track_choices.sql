-- What a saved audio or subtitle choice was made on.
--
-- user_item_data kept a choice as a stream number alone, under the item's GUID. An upgrade
-- keeps the item (and its watch state) and a move carries it to another file, where that
-- number can be another track: a sub-only release replaced by a dual-audio one put English
-- where Japanese had been. The key is the track's language and title, joined by the unit
-- separator (the store's trackKey); the number read back is that track's in the item's
-- file now, or none when the file has no such track (userdata.go, savedAudio).
--
-- A choice saved before is tied to the track the item's primary file has at that number
-- now: the best there is to go by, and a file replaced from here on is caught. A number
-- the file does not have gets the key '', which no track has, so nothing is read back for
-- it; an item with no file known keeps no key (read as it is). Subtitles turned off (-1)
-- is no track and keeps no key.
ALTER TABLE user_item_data ADD COLUMN audio_stream_key TEXT;
ALTER TABLE user_item_data ADD COLUMN subtitle_stream_key TEXT;

UPDATE user_item_data SET audio_stream_key = (
	SELECT CASE WHEN src.id IS NULL THEN NULL ELSE COALESCE((
		SELECT COALESCE(st.language, '') || char(31) || COALESCE(st.title, '') FROM media_streams st
		WHERE st.source_id = src.id AND st.type = 'audio' AND st.stream_index = user_item_data.audio_stream_index), '') END
	FROM (SELECT (SELECT ms.id FROM media_sources ms JOIN items i ON i.id = ms.item_id
		WHERE i.guid = user_item_data.item_guid ORDER BY ms.is_primary DESC, ms.id LIMIT 1) AS id) src)
WHERE audio_stream_index IS NOT NULL AND audio_stream_index >= 0;

UPDATE user_item_data SET subtitle_stream_key = (
	SELECT CASE WHEN src.id IS NULL THEN NULL ELSE COALESCE((
		SELECT COALESCE(st.language, '') || char(31) || COALESCE(st.title, '') FROM media_streams st
		WHERE st.source_id = src.id AND st.type = 'subtitle' AND st.stream_index = user_item_data.subtitle_stream_index), '') END
	FROM (SELECT (SELECT ms.id FROM media_sources ms JOIN items i ON i.id = ms.item_id
		WHERE i.guid = user_item_data.item_guid ORDER BY ms.is_primary DESC, ms.id LIMIT 1) AS id) src)
WHERE subtitle_stream_index IS NOT NULL AND subtitle_stream_index >= 0;
