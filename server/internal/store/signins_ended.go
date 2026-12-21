package store

import (
	"context"
	"database/sql"
	"time"
)

// Why a device's sign-in ended (ended_sign_ins.reason; docs/api/errors.md, the
// `reason` of `unauthorized`). A device that comes back with its token is told it.
const (
	EndedSignedOut = "signed_out"       // the device signed itself out (another tab, a second copy of an app)
	EndedRemoved   = "removed"          // signed out from Devices on another device, or by an admin
	EndedIdle      = "idle"             // nobody used it for DeviceIdleExpiry
	EndedPassword  = "password"         // the account's password was changed or reset
	EndedDisabled  = "account_disabled" // an admin turned the account off
	EndedDeleted   = "account_deleted"  // an admin deleted the account
)

// EndedSignInsKept is how long the reason a sign-in ended is kept.
const EndedSignInsKept = 30 * 24 * time.Hour

// noteEnded writes why the devices that where picks are being signed out, in the
// transaction that deletes them (and before it does).
func noteEnded(ctx context.Context, tx *sql.Tx, reason string, where SQL, args ...any) error {
	_, err := execSQL(ctx, tx, `INSERT OR REPLACE INTO ended_sign_ins (token_hash, device_id, reason, ended_at)
		SELECT token_hash, id, ?, ? FROM devices WHERE `+where, append([]any{reason, Now()}, args...)...)
	return err
}

// EndDevice signs one device out, noting why.
func (s *Store) EndDevice(ctx context.Context, id, reason string) error {
	defer s.signInsChanged()
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := noteEnded(ctx, tx, reason, `id = ?`, id); err != nil {
			return err
		}
		_, err := execSQL(ctx, tx, `DELETE FROM devices WHERE id = ?`, id)
		return err
	})
}

// SignInEnded says why the sign-in of a token (by its hash) or of a device (by its id: a
// media token's, the media cookie's) ended, when the server ended it within
// EndedSignInsKept; "" when it does not know.
func (s *Store) SignInEnded(ctx context.Context, tokenHash, deviceID string) (string, error) {
	if tokenHash == "" && deviceID == "" {
		return "", nil
	}
	since := time.Now().Add(-EndedSignInsKept).UTC().Format(TimeFormat)
	reason, _, err := one(ctx, s.db, func(r row) (v string, err error) { return v, r.Scan(&v) },
		`SELECT reason FROM ended_sign_ins WHERE (token_hash = ? OR device_id = ?) AND ended_at >= ?
		ORDER BY ended_at DESC LIMIT 1`, tokenHash, deviceID, since)
	return reason, err
}

// KeyOrEnded looks a token (by its hash) that is no device's up as the sign-in asks: is
// it an API key, and if not, why did the server end it (within EndedSignInsKept; "" when
// it did not). One statement, as the key's look-up alone was: a refused sign-in costs
// what it did (an address sending made-up tokens is metered by how many it may).
func (s *Store) KeyOrEnded(ctx context.Context, hash string) (key bool, ended string, err error) {
	since := time.Now().Add(-EndedSignInsKept).UTC().Format(TimeFormat)
	var id, why sql.NullString
	err = queryRowSQL(ctx, s.db, `SELECT (SELECT id FROM api_keys WHERE token_hash = ?),
		(SELECT reason FROM ended_sign_ins WHERE token_hash = ? AND ended_at >= ?)`, hash, hash, since).Scan(&id, &why)
	return id.Valid, why.String, err
}

// ForgetEndedSignIns drops the reasons kept longer than EndedSignInsKept, and says how many.
func (s *Store) ForgetEndedSignIns(ctx context.Context, now time.Time) (int64, error) {
	res, err := execSQL(ctx, s.db, `DELETE FROM ended_sign_ins WHERE ended_at < ?`, now.Add(-EndedSignInsKept).UTC().Format(TimeFormat))
	if err != nil {
		return 0, err
	}
	return res.RowsAffected()
}
