-- What the probe now records of a video stream (both filled in when a file is probed;
-- NULL for one probed before, until it is probed again: a forced scan does it).
--
-- display_width and display_height: the picture as it is shown, the stored width
-- stretched by the shape of its pixels and turned by the file's rotation. A DVD's 720x480
-- at 10:11 is shown 655x480; the phone's player box took the stored 3:2 for it.
--
-- dv_only: Dolby Vision with no picture underneath that a player without it shows in the
-- right colours (profile 5, or a record that names no compatible base layer).
ALTER TABLE media_streams ADD COLUMN display_width INTEGER;
ALTER TABLE media_streams ADD COLUMN display_height INTEGER;
ALTER TABLE media_streams ADD COLUMN dv_only INTEGER NOT NULL DEFAULT 0;
