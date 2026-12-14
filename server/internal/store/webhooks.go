package store

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"strings"
)

// WebhookEvent is one received arr notification and its outcome.
type WebhookEvent struct {
	ID        int64  `json:"id"`
	At        string `json:"at"`
	Source    string `json:"source"`
	EventType string `json:"eventType"`
	Title     string `json:"title"`
	Path      string `json:"path,omitempty"`
	Result    string `json:"result"`
}

func (s *Store) AddWebhookEvent(ctx context.Context, e WebhookEvent) error {
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		_, err := execSQL(ctx, tx, `INSERT INTO webhook_events (at, source, event_type, title, path, result) VALUES (?,?,?,?,?,?)`,
			Now(), e.Source, e.EventType, e.Title, e.Path, e.Result)
		if err != nil {
			return err
		}
		// Keep the table small: the last 500 are plenty for debugging a deploy.
		if _, err := execSQL(ctx, tx, `DELETE FROM webhook_events WHERE id NOT IN (SELECT id FROM webhook_events ORDER BY id DESC LIMIT 500)`); err != nil {
			return fmt.Errorf("the event is written down, the older ones could not be cleared: %w", err)
		}
		return nil
	})
}

func (s *Store) ListWebhookEvents(ctx context.Context, limit int) ([]WebhookEvent, error) {
	if limit <= 0 || limit > 200 {
		limit = 50
	}
	rows, err := querySQL(ctx, s.db, `SELECT id, at, source, event_type, title, path, result FROM webhook_events ORDER BY id DESC LIMIT ?`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []WebhookEvent{}
	for rows.Next() {
		var e WebhookEvent
		if err := rows.Scan(&e.ID, &e.At, &e.Source, &e.EventType, &e.Title, &e.Path, &e.Result); err != nil {
			return nil, err
		}
		out = append(out, e)
	}
	return out, rows.Err()
}

// DeleteSourcesUnder removes every media source whose first part lives under dir
// (a series or movie folder the arr app deleted). Returns how many went.
func (s *Store) DeleteSourcesUnder(ctx context.Context, dir string) (int, error) {
	dir = strings.TrimRight(dir, `\/`)
	if dir == "" {
		return 0, errors.New("refusing to delete everything under the filesystem root")
	}
	rows, err := querySQL(ctx, s.db, `SELECT DISTINCT source_id FROM media_parts WHERE `+underDir, underDirArgs(dir)...)
	if err != nil {
		return 0, err
	}
	var ids []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			rows.Close()
			return 0, err
		}
		ids = append(ids, id)
	}
	if err := endRows(rows); err != nil {
		return 0, err
	}
	for _, id := range ids {
		if err := s.DeleteSource(ctx, id); err != nil {
			return 0, err
		}
	}
	return len(ids), nil
}

// CountSourcesUnder says whether any media part lives under dir (for resolving the
// arr apps' folder paths against what the library knows, since a deleted folder is
// gone from disk by the time the notification arrives).
func (s *Store) CountSourcesUnder(ctx context.Context, dir string) (int, error) {
	dir = strings.TrimRight(dir, `\/`)
	var n int
	err := queryRowSQL(ctx, s.db, `SELECT COUNT(DISTINCT source_id) FROM media_parts WHERE `+underDir, underDirArgs(dir)...).Scan(&n)
	return n, err
}

// underDir matches a part at dir or anywhere below it, case-sensitively and on whole
// path components: the prefix compared is dir plus a separator. LIKE was used before,
// which ignores ASCII case, so deleting /TV/Avatar also dropped /TV/avatar/.
var underDir = underDirOf("path")

// underDirOf is underDir for a path column of another name (a join's "mp.path").
func underDirOf(col SQL) SQL {
	return `(` + col + ` = ? OR substr(` + col + `, 1, length(?)) = ? OR substr(` + col + `, 1, length(?)) = ?)`
}

func underDirArgs(dir string) []any {
	slash, back := dir+"/", dir+`\`
	return []any{dir, slash, slash, back, back}
}

// DeleteAPIKeyByID removes an API key (the admin's Webhooks page).
func (s *Store) DeleteAPIKeyByID(ctx context.Context, id string) error {
	defer s.signInsChanged()
	_, err := execSQL(ctx, s.db, `DELETE FROM api_keys WHERE id = ?`, id)
	return err
}
