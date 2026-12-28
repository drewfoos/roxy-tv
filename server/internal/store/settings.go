package store

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
)

// GetSetting decodes the JSON document stored under key into out; ok is false when none is saved.
func (s *Store) GetSetting(ctx context.Context, key string, out any) (bool, error) {
	var raw string
	err := queryRowSQL(ctx, s.db, `SELECT value FROM settings WHERE key = ?`, key).Scan(&raw)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	return true, json.Unmarshal([]byte(raw), out)
}

// SetSetting stores v as JSON under key.
func (s *Store) SetSetting(ctx context.Context, key string, v any) error {
	b, err := json.Marshal(v)
	if err != nil {
		return err
	}
	_, err = execSQL(ctx, s.db, `INSERT INTO settings (key, value, updated_at) VALUES (?,?,?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`, key, string(b), Now())
	return err
}

// ClaimSetting stores v under key only when nothing is stored there yet, in one statement:
// true for the one caller that wrote it, false for every other (however many ask at once).
func (s *Store) ClaimSetting(ctx context.Context, key string, v any) (bool, error) {
	b, err := json.Marshal(v)
	if err != nil {
		return false, err
	}
	res, err := execSQL(ctx, s.db, `INSERT INTO settings (key, value, updated_at) VALUES (?,?,?) ON CONFLICT(key) DO NOTHING`, key, string(b), Now())
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

// DeleteSetting removes key (a claim given back).
func (s *Store) DeleteSetting(ctx context.Context, key string) error {
	_, err := execSQL(ctx, s.db, `DELETE FROM settings WHERE key = ?`, key)
	return err
}

// SettingKeys are the keys that begin with prefix (letters, dots and colons).
func (s *Store) SettingKeys(ctx context.Context, prefix string) ([]string, error) {
	return all(ctx, s.db, value[string],
		`SELECT key FROM settings WHERE key >= ? AND key < ? ORDER BY key`, prefix, prefix+"\xff")
}

// ServerID is this installation's stable random id, made the first time it is asked
// for. Clients use it to tell servers apart (and, later, to pair a TV by QR code).
func (s *Store) ServerID(ctx context.Context) (string, error) {
	var id string
	ok, err := s.GetSetting(ctx, "server_id", &id)
	if err != nil {
		return "", err
	}
	if ok && id != "" {
		return id, nil
	}
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	id = hex.EncodeToString(b)
	return id, s.SetSetting(ctx, "server_id", id)
}

// ServerName is what clients show for this server: "Roxy on <host>".
func (s *Store) ServerName(_ context.Context) string {
	if h, err := os.Hostname(); err == nil && h != "" {
		return "Roxy on " + h
	}
	return "Roxy Server"
}
