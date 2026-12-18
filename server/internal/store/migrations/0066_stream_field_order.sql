-- A video's field order as ffprobe reads it: tt, bb, tb or bt for an interlaced video,
-- progressive for one that is not. An interlaced video is deinterlaced when it is
-- converted and when a picture is taken of it; nothing else is guessed (from a frame rate
-- or a time base). NULL: not read (probed before this, or ffprobe could not tell).
ALTER TABLE media_streams ADD COLUMN field_order TEXT;
