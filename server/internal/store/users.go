package store

import (
	"context"
	"database/sql"
	"errors"
	"strings"
	"time"

	"github.com/roxy-media/roxy/server/internal/model"
)

func (s *Store) CountUsers(ctx context.Context) (int, error) {
	var n int
	err := queryRowSQL(ctx, s.db, `SELECT COUNT(*) FROM users`).Scan(&n)
	return n, err
}

func (s *Store) CreateUser(ctx context.Context, u *model.User) error {
	defer s.signInsChanged()
	now := Now()
	if u.Role == "" {
		u.Role = model.RoleRequester
		if u.IsAdmin {
			u.Role = model.RoleAdmin
		}
	}
	u.IsAdmin = u.Role == model.RoleAdmin
	_, err := execSQL(ctx, s.db, `INSERT INTO users (id, name, password_hash, is_admin, is_disabled, created_at, role) VALUES (?,?,?,?,?,?,?)`,
		u.ID, u.Name, nullStr(u.PasswordHash), boolInt(u.IsAdmin), boolInt(u.IsDisabled), now, u.Role)
	if err == nil {
		u.CreatedAt = ParseTime(now)
	}
	return err
}

const userCols = `id, name, password_hash, is_admin, is_disabled, created_at, role`

func scanUser(sc interface{ Scan(...any) error }) (*model.User, error) {
	var u model.User
	if err := sc.Scan(&u.ID, &u.Name, text(&u.PasswordHash), flag(&u.IsAdmin), flag(&u.IsDisabled), timeOf(&u.CreatedAt), &u.Role); err != nil {
		return nil, err
	}
	return &u, nil
}

func (s *Store) GetUser(ctx context.Context, id string) (*model.User, error) {
	u, _, err := one(ctx, s.db, userRow, `SELECT `+userCols+` FROM users WHERE id = ?`, id)
	return u, err
}

func (s *Store) GetUserByName(ctx context.Context, name string) (*model.User, error) {
	u, _, err := one(ctx, s.db, userRow, `SELECT `+userCols+` FROM users WHERE name = ? COLLATE NOCASE`, name)
	return u, err
}

func (s *Store) ListUsers(ctx context.Context) ([]model.User, error) {
	return all(ctx, s.db, func(r row) (model.User, error) {
		u, err := scanUser(r)
		if err != nil {
			return model.User{}, err
		}
		return *u, nil
	}, `SELECT `+userCols+` FROM users ORDER BY name COLLATE NOCASE`)
}

// userRow is scanUser as all and one take it.
func userRow(r row) (*model.User, error) { return scanUser(r) }

// ---- devices (sessions) ----

func (s *Store) CreateDevice(ctx context.Context, d *model.Device) error {
	defer s.signInsChanged()
	now := Now()
	_, err := execSQL(ctx, s.db, `INSERT INTO devices (id, user_id, name, client, client_version, device_id, token_hash, last_seen, created_at, last_ip) VALUES (?,?,?,?,?,?,?,?,?,?)`,
		d.ID, d.UserID, nullStr(d.Name), nullStr(d.Client), nullStr(d.ClientVersion), nullStr(d.DeviceID), d.TokenHash, now, now, nullStr(d.LastIP))
	if err == nil {
		d.CreatedAt, d.LastSeen = ParseTime(now), ParseTime(now)
	}
	return err
}

func (s *Store) GetDeviceByTokenHash(ctx context.Context, hash string) (*model.Device, error) {
	d, found, err := one(ctx, s.db, func(r row) (d model.Device, err error) {
		return d, r.Scan(&d.ID, &d.UserID, text(&d.Name), text(&d.Client), text(&d.ClientVersion), text(&d.DeviceID), &d.TokenHash,
			timeOf(&d.LastSeen), timeOf(&d.CreatedAt))
	}, `SELECT id, user_id, name, client, client_version, device_id, token_hash, last_seen, created_at FROM devices WHERE token_hash = ?`, hash)
	if err != nil || !found {
		return nil, err
	}
	return &d, nil
}

// deviceCols are a device's columns as scanDevice reads them (the token's hash left out).
const deviceCols = `id, user_id, name, client, client_version, device_id, last_seen, created_at, last_ip`

func scanDevice(r row) (d model.Device, err error) {
	return d, r.Scan(&d.ID, &d.UserID, text(&d.Name), text(&d.Client), text(&d.ClientVersion), text(&d.DeviceID),
		timeOf(&d.LastSeen), timeOf(&d.CreatedAt), text(&d.LastIP))
}

// GetDevice: one signed-in device by its id, or nil.
func (s *Store) GetDevice(ctx context.Context, id string) (*model.Device, error) {
	d, found, err := one(ctx, s.db, scanDevice, `SELECT `+deviceCols+` FROM devices WHERE id = ?`, id)
	if err != nil || !found {
		return nil, err
	}
	return &d, nil
}

// ListDevices: every device signed in with the user's login, most recently seen first.
func (s *Store) ListDevices(ctx context.Context, userID string) ([]model.Device, error) {
	out, err := all(ctx, s.db, scanDevice, `SELECT `+deviceCols+` FROM devices WHERE user_id = ? ORDER BY last_seen DESC`, userID)
	if out == nil && err == nil {
		out = []model.Device{} // (an empty list, not none: the API answers [] )
	}
	return out, err
}

// DeleteUserDevice signs one of the user's devices out (from Devices on another one);
// false when it isn't theirs.
func (s *Store) DeleteUserDevice(ctx context.Context, userID, id string) (bool, error) {
	defer s.signInsChanged()
	var n int64
	err := s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if err := noteEnded(ctx, tx, EndedRemoved, `id = ? AND user_id = ?`, id, userID); err != nil {
			return err
		}
		res, err := execSQL(ctx, tx, `DELETE FROM devices WHERE id = ? AND user_id = ?`, id, userID)
		if err != nil {
			return err
		}
		n, _ = res.RowsAffected()
		return nil
	})
	return n > 0, err
}

// TouchDevice marks a device seen now, from ip when known (empty keeps the last one).
// TouchDevice notes that a device was just seen, and from where.
func (s *Store) TouchDevice(ctx context.Context, id, ip string) error {
	_, err := execSQL(ctx, s.db, `UPDATE devices SET last_seen = ?, last_ip = COALESCE(NULLIF(?, ''), last_ip) WHERE id = ?`, Now(), ip, id)
	return err
}

// DeleteDevice signs a device out as removed (EndedRemoved); EndDevice names another reason.
func (s *Store) DeleteDevice(ctx context.Context, id string) error {
	return s.EndDevice(ctx, id, EndedRemoved)
}

// DeviceSignedIn: deviceID is a device of userID that is still signed in.
func (s *Store) DeviceSignedIn(ctx context.Context, userID, deviceID string) (bool, error) {
	var n int
	// Not one unused for DeviceIdleExpiry either: its token stops at its next use (auth),
	// and what is opened in its name (the media cookie, a media token, "play on") with it.
	// The cookie and media tokens never move last_seen, and outlived it: a cookie taken
	// from a device nobody had used for a year still opened its songs and pictures.
	cutoff := time.Now().Add(-DeviceIdleExpiry).UTC().Format(TimeFormat)
	err := queryRowSQL(ctx, s.db, `SELECT COUNT(*) FROM devices WHERE id = ? AND user_id = ?
		AND (last_seen IS NULL OR last_seen = '' OR last_seen >= ?)`, deviceID, userID, cutoff).Scan(&n)
	return n > 0, err
}

// DeviceIdleExpiry: a device whose sign-in nobody has used this long is signed out.
const DeviceIdleExpiry = 180 * 24 * time.Hour

// ---- API keys ----

func (s *Store) CreateAPIKey(ctx context.Context, k *model.APIKey) error {
	defer s.signInsChanged()
	now := Now()
	_, err := execSQL(ctx, s.db, `INSERT INTO api_keys (id, name, token_hash, created_at) VALUES (?,?,?,?)`, k.ID, k.Name, k.TokenHash, now)
	if err == nil {
		k.CreatedAt = ParseTime(now)
	}
	return err
}

func (s *Store) GetAPIKeyByHash(ctx context.Context, hash string) (*model.APIKey, error) {
	var k model.APIKey
	var created string
	err := queryRowSQL(ctx, s.db, `SELECT id, name, token_hash, created_at FROM api_keys WHERE token_hash = ?`, hash).Scan(&k.ID, &k.Name, &k.TokenHash, &created)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	k.CreatedAt = ParseTime(created)
	return &k, nil
}

func (s *Store) ListAPIKeys(ctx context.Context) ([]model.APIKey, error) {
	return all(ctx, s.db, func(r row) (k model.APIKey, err error) {
		return k, r.Scan(&k.ID, &k.Name, &k.TokenHash, timeOf(&k.CreatedAt))
	}, `SELECT id, name, token_hash, created_at FROM api_keys ORDER BY created_at`)
}

// AcceptedTerms is the terms version this user accepted ("" = never).
func (s *Store) AcceptedTerms(ctx context.Context, userID string) (string, error) {
	var v sql.NullString
	err := queryRowSQL(ctx, s.db, `SELECT accepted_terms FROM users WHERE id = ?`, userID).Scan(&v)
	return v.String, err
}

func (s *Store) SetAcceptedTerms(ctx context.Context, userID, version string) error {
	defer s.signInsChanged()
	_, err := execSQL(ctx, s.db, `UPDATE users SET accepted_terms = ? WHERE id = ?`, version, userID)
	return err
}

// SetPasswordHash replaces a user's password hash (a cost upgrade, or a new password).
func (s *Store) SetPasswordHash(ctx context.Context, userID, hash string) error {
	defer s.signInsChanged()
	_, err := execSQL(ctx, s.db, `UPDATE users SET password_hash = ? WHERE id = ?`, hash, userID)
	return err
}

var (
	// ErrLastAdmin: the change would leave no active admin.
	ErrLastAdmin = errors.New("this is the only admin; make someone else admin first")
	// ErrNameTaken: another account already has that name (names are unique, any case).
	ErrNameTaken = errors.New("another account already has that name")
)

// ChangePassword sets a new password hash and signs the account out of every device but
// keepDevice, in one transaction: a password change used to commit the hash first, so a
// failed sign-out reported an error while the password had already changed and the other
// devices stayed signed in.
func (s *Store) ChangePassword(ctx context.Context, userID, hash, keepDevice string) error {
	defer s.signInsChanged()
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := execSQL(ctx, tx, `UPDATE users SET password_hash = ? WHERE id = ?`, hash, userID); err != nil {
		return err
	}
	if err := noteEnded(ctx, tx, EndedPassword, `user_id = ? AND id <> ?`, userID, keepDevice); err != nil {
		return err
	}
	if _, err := execSQL(ctx, tx, `DELETE FROM devices WHERE user_id = ? AND id <> ?`, userID, keepDevice); err != nil {
		return err
	}
	return tx.Commit()
}

// SaveUserChanges applies an admin's changes to an account in one transaction: name,
// level and disabled flag, a new password hash (when not empty), and signing the account
// out of every device (signOut). Either all of it happens or none does. It used to be
// separate statements, so a reset whose rename then failed (names are unique) changed the
// password but kept the old sessions, while the admin saw an error; and a failed sign-out
// was ignored, so a reset meant to lock someone out could leave them signed in.
//
// The last-admin rule is checked inside the same transaction (a check before it could
// pass for two admins demoting each other at once).
func (s *Store) SaveUserChanges(ctx context.Context, u *model.User, passwordHash string, signOut bool) error {
	defer s.signInsChanged()
	u.IsAdmin = u.Role == model.RoleAdmin
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if !u.IsAdmin || u.IsDisabled {
		var wasActiveAdmin, others int
		if err := queryRowSQL(ctx, tx, `SELECT COUNT(*) FROM users WHERE id = ? AND role = 'admin' AND is_disabled = 0`, u.ID).Scan(&wasActiveAdmin); err != nil {
			return err
		}
		if err := queryRowSQL(ctx, tx, `SELECT COUNT(*) FROM users WHERE id <> ? AND role = 'admin' AND is_disabled = 0`, u.ID).Scan(&others); err != nil {
			return err
		}
		if wasActiveAdmin == 1 && others == 0 {
			return ErrLastAdmin
		}
	}
	if _, err := execSQL(ctx, tx, `UPDATE users SET name = ?, role = ?, is_admin = ?, is_disabled = ? WHERE id = ?`,
		u.Name, u.Role, boolInt(u.IsAdmin), boolInt(u.IsDisabled), u.ID); err != nil {
		if strings.Contains(err.Error(), "UNIQUE constraint failed: users.name") {
			return ErrNameTaken
		}
		return err
	}
	if passwordHash != "" {
		if _, err := execSQL(ctx, tx, `UPDATE users SET password_hash = ? WHERE id = ?`, passwordHash, u.ID); err != nil {
			return err
		}
	}
	if signOut {
		why := EndedRemoved
		switch {
		case passwordHash != "":
			why = EndedPassword
		case u.IsDisabled:
			why = EndedDisabled
		}
		if err := noteEnded(ctx, tx, why, `user_id = ?`, u.ID); err != nil {
			return err
		}
		if _, err := execSQL(ctx, tx, `DELETE FROM devices WHERE user_id = ?`, u.ID); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// UpdateUser saves a user's name, level and disabled flag (is_admin follows the level).
func (s *Store) UpdateUser(ctx context.Context, u *model.User) error {
	defer s.signInsChanged()
	u.IsAdmin = u.Role == model.RoleAdmin
	_, err := execSQL(ctx, s.db, `UPDATE users SET name = ?, role = ?, is_admin = ?, is_disabled = ? WHERE id = ?`,
		u.Name, u.Role, boolInt(u.IsAdmin), boolInt(u.IsDisabled), u.ID)
	return err
}

// DeleteUser removes an account; its devices, profiles and watch history go with it
// (cascade). Its requests would too, so they move to heir (the admin deleting it) first,
// still showing the name of whoever asked.
func (s *Store) DeleteUser(ctx context.Context, id, heir string) error {
	defer s.signInsChanged()
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := execSQL(ctx, tx, `UPDATE requests SET requested_by = COALESCE(NULLIF(requested_by, ''), (SELECT name FROM users WHERE id = ?)), user_id = ? WHERE user_id = ?`, id, heir, id); err != nil {
		return err
	}
	if err := noteEnded(ctx, tx, EndedDeleted, `user_id = ?`, id); err != nil { // its devices go with it
		return err
	}
	if _, err := execSQL(ctx, tx, `DELETE FROM users WHERE id = ?`, id); err != nil {
		return err
	}
	return tx.Commit()
}

// CountActiveAdmins counts admins who can sign in (the server must always keep one).
func (s *Store) CountActiveAdmins(ctx context.Context) (int, error) {
	var n int
	err := queryRowSQL(ctx, s.db, `SELECT COUNT(*) FROM users WHERE role = 'admin' AND is_disabled = 0`).Scan(&n)
	return n, err
}
