package store

import (
	"context"
	"database/sql"
	"time"
)

// DeleteIdleDevices signs out every device whose sign-in nobody has used since before
// cutoff (DeviceIdleExpiry ago, as a rule), and says how many. Such a device was signed
// out only when its token was used again (auth), so one never used again stayed in
// Device Management for good. A device with no "last seen" is left (as the sign-in
// leaves it).
func (s *Store) DeleteIdleDevices(ctx context.Context, cutoff time.Time) (int64, error) {
	defer s.signInsChanged()
	var n int64
	at := cutoff.UTC().Format(TimeFormat)
	err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := noteEnded(ctx, tx, EndedIdle, `last_seen IS NOT NULL AND last_seen != '' AND last_seen < ?`, at); err != nil {
			return err
		}
		res, err := execSQL(ctx, tx, `DELETE FROM devices WHERE last_seen IS NOT NULL AND last_seen != '' AND last_seen < ?`, at)
		if err != nil {
			return err
		}
		n, _ = res.RowsAffected()
		return nil
	})
	return n, err
}
