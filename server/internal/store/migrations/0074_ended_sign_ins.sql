-- Sign-ins the server ended, and why: a device that comes back with its token is told
-- why it was signed out ("the password was changed", "signed out from another device",
-- "unused for six months") rather than only "Not signed in." (docs/api/errors.md,
-- `unauthorized`). Nothing that is here already changes.
--
-- One row a device sign-in that ended: the hash its token was kept by (the token itself
-- never was), the device's id (a media token and the media cookie name the device, not
-- the token), the reason (store.Ended*) and when. Written with the deletion of the
-- device, in the same transaction; a row is kept 30 days (store.EndedSignInsKept), after
-- which the device is told only that it is not signed in.
CREATE TABLE ended_sign_ins (
    token_hash TEXT PRIMARY KEY,
    device_id  TEXT NOT NULL,
    reason     TEXT NOT NULL,
    ended_at   TEXT NOT NULL
);
CREATE INDEX ended_sign_ins_device ON ended_sign_ins(device_id);
CREATE INDEX ended_sign_ins_at ON ended_sign_ins(ended_at);
