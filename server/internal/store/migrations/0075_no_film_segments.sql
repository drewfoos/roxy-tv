-- A film has no intro or outro to skip. A scan took any film whose chapters had the
-- shape of an anime episode's (a 60-120 s chapter in the first four minutes, another in
-- the last five) for an OP and an ED, and the players offered "Skip intro" and "Skip
-- credits" in films (Drew 2026-12-21: "movies still have skip intro and outro I dont
-- think they should"). The scan makes none for a film any more; this takes away those
-- it made before. Episodes' segments are not touched.
DELETE FROM media_segments
WHERE source_id IN (
    SELECT ms.id FROM media_sources ms JOIN items i ON i.id = ms.item_id WHERE i.type = 'movie'
);
