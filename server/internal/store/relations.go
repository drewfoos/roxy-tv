package store

import (
	"context"
	"database/sql"

	"github.com/roxy-media/roxy/server/internal/model"
)

// ItemRelation is a provider-linked title (movie, OVA, side story...) of an item.
type ItemRelation struct {
	Provider   string
	ProviderID string
	Relation   string
	Title      string
	Format     string
	Year       int
	PosterURL  string
	Episodes   int
	// Story: part of the main story (a prequel/sequel film; see migration 0041).
	Story bool
}

// ReplaceRelations rewrites an item's relation list.
func (s *Store) ReplaceRelations(ctx context.Context, itemID string, rels []ItemRelation) error {
	ctx, tx, err := s.begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := execSQL(ctx, tx, `DELETE FROM item_relations WHERE item_id = ?`, itemID); err != nil {
		return err
	}
	for _, r := range rels {
		if _, err := execSQL(ctx, tx, `INSERT INTO item_relations (item_id, provider, provider_id, relation, title, format, year, poster_url, episodes, story) VALUES (?,?,?,?,?,?,?,?,?,?)`,
			itemID, r.Provider, r.ProviderID, r.Relation, r.Title, nullStr(r.Format), nullInt(r.Year), nullStr(r.PosterURL), nullInt(r.Episodes), boolInt(r.Story)); err != nil {
			return err
		}
	}
	// The count rides on the item row so a list item can say whether a title page gets
	// a "Movies & OVAs" tab without a second request.
	if _, err := execSQL(ctx, tx, `UPDATE items SET related_count = ? WHERE id = ?`, len(rels), itemID); err != nil {
		return err
	}
	return tx.Commit()
}

// RelationsFor lists an item's relations.
func (s *Store) RelationsFor(ctx context.Context, itemID string) ([]ItemRelation, error) {
	var out []ItemRelation
	if err := each(ctx, s.db, func(rows row) error {
		var r ItemRelation
		var format, poster sql.NullString
		var year, eps sql.NullInt64
		var story int
		if err := rows.Scan(&r.Provider, &r.ProviderID, &r.Relation, &r.Title, &format, &year, &poster, &eps, &story); err != nil {
			return err
		}
		r.Story = story != 0
		r.Format, r.PosterURL, r.Year, r.Episodes = format.String, poster.String, int(year.Int64), int(eps.Int64)
		out = append(out, r)
		return nil
	}, `SELECT provider, provider_id, relation, title, format, year, poster_url, episodes, story FROM item_relations WHERE item_id = ? ORDER BY year, title`, itemID); err != nil {
		return nil, err
	}
	return out, nil
}

// ItemsByProviderIDs resolves (provider, id) pairs to top-level library items (series or
// movies) in one query. Key of the result: provider + ":" + id.
func (s *Store) ItemsByProviderIDs(ctx context.Context, provider string, ids []string) (map[string]model.Item, error) {
	out := map[string]model.Item{}
	if len(ids) == 0 {
		return out, nil
	}
	ph := placeholders(len(ids))
	args := []any{provider}
	for _, id := range ids {
		args = append(args, id)
	}

	var items []model.Item
	var keys []string
	if err := each(ctx, s.db, func(rows row) error {
		var val string
		it, err := scanItem(rows, &val)
		if err != nil {
			return err
		}
		items = append(items, *it)
		keys = append(keys, provider+":"+val)
		return nil
	}, `SELECT `+itemColsFor("i")+`, p.value FROM item_provider_ids p JOIN items i ON i.id = p.item_id
		WHERE p.provider = ? AND p.value IN (`+ph+`) AND i.type IN ('series', 'movie')`, args...); err != nil {
		return nil, err
	}

	if err := s.fillItemExtras(ctx, items); err != nil {
		return nil, err
	}
	for i := range items {
		out[keys[i]] = items[i]
	}
	return out, nil
}

// ParentsByRelation finds items that list (provider, id) as a relation: the reverse
// link a movie page uses to show "part of <series>".
func (s *Store) ParentsByRelation(ctx context.Context, provider, providerID string) ([]model.Item, error) {
	var items []model.Item
	if err := each(ctx, s.db, func(rows row) error {
		it, err := scanItem(rows)
		if err != nil {
			return err
		}
		items = append(items, *it)
		return nil
	}, `SELECT `+itemColsFor("i")+` FROM item_relations r JOIN items i ON i.id = r.item_id
		WHERE r.provider = ? AND r.provider_id = ? ORDER BY i.type, i.title`, provider, providerID); err != nil {
		return nil, err
	}

	return items, s.fillItemExtras(ctx, items)
}
