-- A file's chapters as the viewer is offered them (interop PLAY-11): a list in the player,
-- marks on its seek bar, next and previous chapter. The probe always read them, for the
-- skip markers only; now they are kept with the source (library.ViewerChapters: the
-- file's own chapters in order, two or more, titles as plain text of a bounded length).
--
-- One row a chapter: its place in the list (from 0), where it starts (ms) and its title
-- ('' when the file names none).
CREATE TABLE media_chapters (
    source_id     TEXT NOT NULL REFERENCES media_sources(id) ON DELETE CASCADE,
    chapter_index INTEGER NOT NULL,
    start_ms      INTEGER NOT NULL,
    title         TEXT NOT NULL DEFAULT '',
    PRIMARY KEY (source_id, chapter_index)
);

-- When the source's chapters were kept: the probed_at of the read that kept them. NULL
-- (every file read before this) or another time (read again since by an older build,
-- which keeps no chapters) means they are not known: the server reads those files'
-- chapter lists in the background after a start (store.SourcesWithoutChapters), without
-- probing the files again, and sends a source's chapters only while they are known.
ALTER TABLE media_sources ADD COLUMN chapters_at TEXT;
