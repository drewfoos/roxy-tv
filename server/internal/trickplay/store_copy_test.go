package trickplay

import "github.com/roxy-media/roxy/server/internal/store"

// A test's database starts as a copy of one made once, not through every migration
// again (store.NewDatabasesStartAsCopies says what that saves).
func init() { store.NewDatabasesStartAsCopies() }
