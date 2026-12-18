package main

import (
	"os"

	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/store"
)

// holdData takes the data folder's lock for the command (store/held.go): refused, with
// who holds it, while another server, scan, migration or restore runs on the same
// database.
func holdData(cfg *config.Config, cmd string) (release func(), err error) {
	if err := os.MkdirAll(cfg.DataDir, 0o755); err != nil {
		return nil, err
	}
	return store.HoldDatabase(cfg.DBPath(), "roxy "+cmd)
}
