package store

import (
	"context"
	"time"
)

// DeleteIdleDevices signs out every device whose sign-in nobody has used since before
// cutoff (DeviceIdleExpiry ago, as a rule), and says how many. Such a device was signed
// out only when its token was used again (auth), so one never used again stayed in
// Device Management for good. A device with no "last seen" is left (as the sign-in
// leaves it).
func (s *Store) DeleteIdleDevices(ctx context.Context, cutoff time.Time) (int64, error) {
	defer s.signInsChanged()
	res, err := execSQL(ctx, s.db, `DELETE FROM devices WHERE last_seen IS NOT NULL AND last_seen != '' AND last_seen < ?`,
		cutoff.UTC().Format(TimeFormat))
	if err != nil {
		return 0, err
	}
	return res.RowsAffected()
}
