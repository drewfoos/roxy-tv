package listen

import "github.com/roxy-media/roxy/server/internal/store"

func init() { store.NewDatabasesStartAsCopies() }
