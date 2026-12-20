package store

import (
	"context"
	"database/sql"
	"slices"
)

// ItemPerson is one of the people a title's .nfo names: its cast and crew.
type ItemPerson struct {
	Kind string // "actor", "director" or "writer"
	Name string
	Role string // an actor's part ("" for none, and for crew)
}

// PersonKinds are the kinds of ItemPerson, in the order they are kept.
var PersonKinds = []string{"actor", "director", "writer"}

// ItemPeople lists a title's people as its .nfo gives them: each kind in its order.
func (s *Store) ItemPeople(ctx context.Context, itemID string) ([]ItemPerson, error) {
	return all(ctx, s.db, func(r row) (p ItemPerson, err error) {
		err = r.Scan(&p.Kind, &p.Name, &p.Role)
		return p, err
	}, `SELECT kind, name, role FROM item_people WHERE item_id = ? ORDER BY kind, sort`, itemID)
}

// ReplaceItemPeople makes a title's people those given (none: no one), in their order
// within each kind. Nothing is written when they are already so: the metadata pass reads
// the .nfo at every scan's sweep.
func (s *Store) ReplaceItemPeople(ctx context.Context, itemID string, people []ItemPerson) error {
	byKind := func(ps []ItemPerson) []ItemPerson {
		out := make([]ItemPerson, 0, len(ps))
		for _, k := range PersonKinds {
			for _, p := range ps {
				if p.Kind == k {
					out = append(out, p)
				}
			}
		}
		return out
	}
	want := byKind(people)
	have, err := s.ItemPeople(ctx, itemID)
	if err != nil {
		return err
	}
	if slices.Equal(byKind(have), want) {
		return nil
	}
	return s.write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		if _, err := execSQL(ctx, tx, `DELETE FROM item_people WHERE item_id = ?`, itemID); err != nil {
			return err
		}
		for i, p := range want {
			if _, err := execSQL(ctx, tx, `INSERT INTO item_people (item_id, kind, sort, name, role) VALUES (?,?,?,?,?)`, itemID, p.Kind, i, p.Name, p.Role); err != nil {
				return err
			}
		}
		return nil
	})
}
