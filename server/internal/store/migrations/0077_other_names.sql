-- The other names a series or a film goes by: its original title, the title in Latin
-- letters, nicknames ("Kusuriya no Hitorigoto", "BNHA", "Roshidere"), as TMDB lists them.
-- A search finds the title by any of them. Nothing that is here already changes.
--
-- One row a title once it was asked about: names is a JSON list (empty when there are
-- none), asked_at when, so that it is asked again after some months. A title whose
-- question failed has its row with failed = 1, and is asked again the next day.
CREATE TABLE item_other_names (
    item_id  TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE,
    names    TEXT NOT NULL DEFAULT '[]',
    asked_at TEXT NOT NULL,
    failed   INTEGER NOT NULL DEFAULT 0
);
