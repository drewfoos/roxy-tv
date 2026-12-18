-- A music folder as a directory (device, inode, creation time), recorded by the last scan
-- that read it, as libraries.root_identity is for a video library: a folder that is
-- another directory than the one read before and holds far fewer songs (the folder Docker
-- makes for a drive that did not mount, with something written into it) is left alone
-- instead of having every song taken for gone. '' = not known yet.
ALTER TABLE music_folders ADD COLUMN root_identity TEXT NOT NULL DEFAULT '';
