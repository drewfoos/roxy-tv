-- A music folder as a directory (device, inode, creation time), recorded by the last scan
-- that read it, as libraries.root_identity is for a video library: a folder that is
-- another directory than the one read before and holds far fewer songs (the folder Docker
-- makes for a drive that did not mount, with something written into it) is left alone
-- instead of having every song taken for gone. '' = not known yet.
ALTER TABLE music_folders ADD COLUMN root_identity TEXT NOT NULL DEFAULT '';

-- When an admin took the folder out of the library (NULL: it is in it). Its songs are kept
-- hidden, with their listens, favourites and playlist places, for as long as a song whose
-- file is gone is (30 days): a folder that brings the same songs back (the folder moved,
-- added again, or another holding the same files) takes them over. Removing a folder used
-- to delete its songs, and with them every listen of theirs.
ALTER TABLE music_folders ADD COLUMN removed_at TEXT;
