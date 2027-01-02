// Command roxy is the Roxy Server binary.
//
//	roxy serve            run the HTTP server (default)
//	roxy scan [--force]   scan all configured libraries once and exit (--force: re-read
//	                      every file, not only new and changed ones)
//	roxy probe <file>     print the normalized probe result for one file
//	roxy doctor [file]    look at a database's health and change nothing (doctor.go)
//	roxy restore <backup archive or database file> [--anyway]
//	                      put a backup in the database's place, the server stopped
//	                      (restore.go)
//	roxy migrate          apply the migrations to ROXY_DATA_DIR's database and end, 0 or
//	                      1 with the reason: the deploy's rehearsal on a copy (migrate.go)
//	roxy reset-password <account> [--stdin]
//	                      give an account a new password and sign it out of every
//	                      device, on the server's machine only (resetpassword.go)
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/roxy-media/roxy/server/internal/safefs"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/google/uuid"
	"github.com/roxy-media/roxy/server/internal/api"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/beacon"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/listen"
	"github.com/roxy-media/roxy/server/internal/manga"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/model"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/probe"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/segments"
	"github.com/roxy-media/roxy/server/internal/store"
	"github.com/roxy-media/roxy/server/internal/trickplay"
)

func main() {
	// Started as the fence's helper, this program confines itself and becomes ffmpeg
	// (see ffmpeg/fence.go): before anything else, and it does not come back.
	ffmpeg.RunFenced()
	if err := run(os.Args[1:]); err != nil {
		// (The doctor has said what is wrong itself: its ending says only that it did.)
		if !errors.Is(err, errUnwell) {
			slog.Error("fatal", "err", err)
		}
		os.Exit(1)
	}
}

func run(args []string) error {
	cfg, err := config.Load()
	if err != nil {
		return err
	}
	level := slog.LevelInfo
	if cfg.Debug {
		level = slog.LevelDebug
	}
	slog.SetDefault(newLogger(level))

	cmd := "serve"
	if len(args) > 0 {
		cmd = args[0]
	}

	// A look at a database's health (doctor.go): it needs no ffmpeg and starts no server.
	if cmd == "doctor" {
		return doctor(cfg.DBPath(), args[1:], os.Stdout)
	}
	// A backup put in the database's place (restore.go): no ffmpeg, no server.
	if cmd == "restore" {
		return restore(cfg, args[1:], os.Stdout)
	}
	// A forgotten password (resetpassword.go): no ffmpeg, no server, nothing on the network.
	if cmd == "reset-password" {
		return resetPassword(cfg.DBPath(), args[1:], os.Stdin, os.Stdout)
	}

	// One server to a data folder (store/held.go), and a server whose database went
	// missing does not start anew in its place (lostdb.go).
	// A server that cannot start for its database ends slowly (failing.go).
	if cmd == "serve" || cmd == "scan" {
		release, err := holdData(cfg, cmd)
		if err != nil {
			return startFailed(cfg, cmd, err)
		}
		defer release()
		if err := databaseNotLost(cfg.DBPath()); err != nil {
			return startFailed(cfg, cmd, err)
		}
	}
	// The migrations applied and nothing else (migrate.go): the deploy's rehearsal.
	if cmd == "migrate" {
		if len(args) > 1 {
			return errMigrateUsage
		}
		return migrate(cfg, os.Stdout)
	}

	ff, err := ffmpeg.New(cfg.FFmpegPath, cfg.FFprobePath)
	if err != nil {
		return err
	}
	slog.Info("ffmpeg", "ffmpeg", ff.FFmpeg, "ffprobe", ff.FFprobe, "version", ff.Version)

	if cmd == "probe" {
		if len(args) < 2 {
			return fmt.Errorf("usage: roxy probe <file>")
		}
		info, err := probe.File(context.Background(), ff, args[1])
		if err != nil {
			return err
		}
		enc := json.NewEncoder(os.Stdout)
		enc.SetIndent("", "  ")
		return enc.Encode(info)
	}

	if err := os.MkdirAll(cfg.DataDir, 0o755); err != nil {
		return err
	}
	db, err := store.Open(cfg.DBPath())
	if err != nil {
		return startFailed(cfg, cmd, err)
	}
	defer closeDatabase(db, cmd == "serve")

	lib := library.New(db, ff, cfg)
	if err := lib.EnsureLibraries(context.Background(), cfg.MediaRoots); err != nil {
		return err
	}
	if err := music.EnsureFolders(context.Background(), db, cfg.MusicRoots); err != nil {
		return err
	}
	if err := manga.EnsureFolders(context.Background(), db, cfg.MangaRoots); err != nil {
		return err
	}
	if err := listen.EnsureFolders(context.Background(), db, cfg.BookRoots); err != nil {
		return err
	}
	// Media is read-only to Roxy: writes and deletes are only allowed in the data folder.
	safefs.Init(cfg.DataDir)
	library.GuardMediaRoots(context.Background(), db, cfg.MediaRoots)
	// From here on ffmpeg reads the media folders and writes in the cache, and nothing
	// else of the server's. A fence that is asked for and cannot be put up stops the
	// server here, with the reason: it does not run ffmpeg unfenced unless told to.
	self, err := os.Executable()
	if err != nil {
		self = ""
	}
	if _, err := ffmpeg.SetFence(cfg.FFmpegFence, ffmpeg.Fence{Helper: self, Data: cfg.DataDir, Cache: cfg.CacheDir(), Roots: safefs.MediaRoots, Env: cfg.FFmpegEnv}, ff.FFmpeg); err != nil {
		return err
	}
	authSvc := auth.New(db)
	if err := bootstrapAdmin(context.Background(), db, cfg); err != nil {
		return err
	}

	switch cmd {
	case "scan":
		force := len(args) > 1 && args[1] == "--force"
		if err := lib.ScanAll(context.Background(), force); err != nil {
			return err
		}
		return music.New(db, ff, filepath.Join(cfg.CacheDir(), "music", "art")).Scan(context.Background(), force)
	case "serve":
		return serve(cfg, db, lib, ff, authSvc)
	default:
		return fmt.Errorf("unknown command %q", cmd)
	}
}

// bootstrapAdmin creates the first admin user when the users table is empty.
func bootstrapAdmin(ctx context.Context, db *store.Store, cfg *config.Config) error {
	n, err := db.CountUsers(ctx)
	if err != nil || n > 0 {
		return err
	}
	// No ROXY_ADMIN_PASSWORD: the first person to open the app on the home network creates
	// the admin in the setup wizard (Jellyfin's way). Never a known default.
	pw := cfg.AdminPassword
	if os.Getenv("ROXY_ADMIN_PASSWORD") == "" {
		slog.Warn("no accounts yet: open the Roxy app on a phone on the same network to set up this server")
		return nil
	}
	if err := auth.ValidateNewPassword(pw); err != nil {
		slog.Warn("ROXY_ADMIN_PASSWORD is weak; change it after signing in", "why", err)
	}
	hash, err := auth.HashPassword(pw)
	if err != nil {
		return err
	}
	u := &model.User{ID: uuid.NewString(), Name: cfg.AdminUser, PasswordHash: hash, IsAdmin: true}
	if err := db.CreateUser(ctx, u); err != nil {
		return err
	}
	slog.Warn("created initial admin user", "name", u.Name, "password_from_env", true)
	return nil
}

func serve(cfg *config.Config, db *store.Store, lib *library.Library, ff *ffmpeg.FFmpeg, authSvc *auth.Service) error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	// Metadata lookups run off a queue fed by ingest (library must not import metadata).
	meta := metadata.New(db, cfg)
	meta.UseFFmpeg(ff)
	lib.OnItemIngested = meta.Enqueue

	// Seek-preview thumbnails, generated after ingest (and swept for anything missing,
	// at start and after every full scan).
	trick := trickplay.New(db, ff, cfg)
	trick.Start(ctx)
	safe.Work("previews: the sweep after a scan", func() { trick.SweepAfterScans(ctx, lastScanEnded(lib)) })
	// Intro/outro detection by audio fingerprint for files without chapter markers; runs
	// per season once its episodes have settled.
	segs := segments.New(db, ff, cfg)
	segs.Start(ctx)
	lib.OnSourceIngested = func(id string) { trick.Enqueue(id); segs.EnqueueSource(id) }
	// A season that just got its MAL id can ask AniSkip. Set before the metadata worker starts.
	meta.OnSeasonMal = segs.EnqueueSeason
	meta.Start(ctx)

	// After the first scan (or, with none, at once): each step by itself, so that one
	// that panics does not take the others with it.
	afterStart := func() {
		_ = safe.Do("start: chapter segments", nil, func() { recheckChapterSegments(ctx, lib) })
		_ = safe.Do("start: missing previews", nil, func() { trick.SweepMissing(ctx) })
		_ = safe.Do("start: intro detection", nil, func() { segs.SweepAll(ctx) })
		safe.Work("start: files probed by an older build", func() { reprobeOlder(ctx, db, readAgain(lib)) }) // (reprobe.go)
		safe.Work("start: chapters of files read before they were kept", func() { readOlderChapters(ctx, lib) })
		sweepCaches(ctx, lib)
	}
	if cfg.ScanOnStart {
		safe.Work("the first scan", func() {
			if err := lib.ScanAll(ctx, false); err != nil {
				slog.Error("initial scan failed", "err", err)
			}
			afterStart()
		})
	} else {
		// No scan: still sweep for missing/stale metadata and thumbnails.
		safe.Work("the start's sweeps", func() {
			if ids, err := db.TopLevelItemIDs(ctx); err == nil {
				for _, id := range ids { // safe: only queues (each lookup is the worker's)
					meta.Enqueue(id)
				}
			}
			afterStart()
		})
	}

	// Rescan when files change in a library folder (copied in by hand, renamed, removed),
	// and in full when none has been for 12 hours: what the watcher cannot see.
	if cfg.Watch {
		safe.Work("library watch", func() { lib.Watch(ctx) })
		safe.Work("library periodic scan", func() { lib.ScanPeriodically(ctx) })
	}

	// LAN discovery: answer the clients' "who is roxy?" broadcast with our name and port.
	if cfg.DiscoveryPort > 0 {
		httpPort := beacon.HTTPPort(cfg.Listen)
		safe.Work("discovery beacon", func() {
			beacon.Run(ctx, cfg.DiscoveryPort, func(ctx context.Context) beacon.Info {
				id, _ := db.ServerID(ctx)
				return beacon.Info{ID: id, Name: db.ServerName(ctx), Version: config.Version, Port: httpPort, Address: cfg.AdvertiseURL, Advertised: cfg.AdvertiseURL != ""}
			})
		})
	}

	ln, err := net.Listen("tcp", cfg.Listen)
	if err != nil {
		return err
	}
	slog.Info("roxy server listening", "addr", cfg.Listen, "data", cfg.DataDir)
	return serveAndEnd(ctx, ln, api.NewRouterContext(ctx, cfg, db, lib, ff, authSvc, meta, trick, segs))
}

// serveAndEnd answers HTTP until ctx ends, then waits (up to workersGrace) for the
// background work started under ctx, which was told the server is stopping when ctx
// ended: the database is closed next. Scans, lookups and sweeps went on writing into a
// database being closed ("sql: database is closed" at every stop).
func serveAndEnd(ctx context.Context, ln net.Listener, h http.Handler) error {
	err := serveHTTP(ctx, ln, h)
	if !safe.WaitForWork(workersGrace) {
		slog.Warn("stopping: background work did not end in time; the database is closed under it", "running", safe.Working(), "waited", workersGrace)
	}
	return err
}

// workersGrace is how long background work gets to end once the server stops (each
// item is a transaction of its own: one cut short is not half written).
var workersGrace = 3 * time.Second

// closeDatabase closes the database at the end of a command. A server says, then, that
// it stopped: a clean stop and a crash looked the same in the log.
func closeDatabase(db io.Closer, server bool) {
	if err := db.Close(); err != nil {
		slog.Warn("closing the database", "err", err)
	}
	if server {
		slog.Info("stopped")
	}
}

// lastScanEnded says when the library's last full scan ended (zero: none yet).
func lastScanEnded(lib *library.Library) func() time.Time {
	return func() time.Time {
		_, last, _ := lib.ScanStatus()
		return last
	}
}

// recheckChapterSegments corrects skip markers an older build took from chapters, once
// (see library.RecheckChapterSegments). It runs after the scan, which has by then dropped
// the files that are gone, and before the detector looks for what the chapters left open.
func recheckChapterSegments(ctx context.Context, lib *library.Library) {
	if _, err := lib.RecheckChapterSegments(ctx); err != nil && ctx.Err() == nil {
		slog.Warn("chapter segment recheck failed", "err", err)
	}
}

// readOlderChapters reads, in the background, the chapter lists of the files read before
// chapters were kept, or read again since by an older build (see
// library.ReadOlderChapters): a list in the player and marks on its seek bar for every
// file that has chapters, without probing the library again.
func readOlderChapters(ctx context.Context, lib *library.Library) {
	if _, _, err := lib.ReadOlderChapters(ctx); err != nil && ctx.Err() == nil {
		slog.Warn("chapters: the chapter lists of older files could not all be read; the rest are read at the next start", "err", err)
	}
}

// sweepCaches clears the caches of what removed titles and files left there: once now
// (after the first scan, when the library is known) and then daily.
func sweepCaches(ctx context.Context, lib *library.Library) {
	for {
		if err := safe.DoErr("cache sweep", nil, func() error { _, err := lib.SweepCaches(ctx); return err }); err != nil && ctx.Err() == nil {
			slog.Warn("cache sweep failed", "err", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(24 * time.Hour):
		}
	}
}

// serveHTTP answers HTTP on ln until ctx ends. Requests end with the server: their contexts
// are cancelled with ctx (on SIGTERM), which stops the ffmpeg each stream runs; Shutdown
// alone waits for them (a stream is never idle) and gave up after 5 s, leaving them
// running as the process exited.
func serveHTTP(ctx context.Context, ln net.Listener, h http.Handler) error {
	srv := &http.Server{
		Handler:           h,
		ReadHeaderTimeout: 10 * time.Second,
		// A slow client cannot hold a request open forever (bodies are capped at 32 MB; one
		// that goes on arriving is given more time: api/bodytime.go). No WriteTimeout:
		// streams legitimately run for hours.
		ReadTimeout: api.RequestReadTime,
		IdleTimeout: 2 * time.Minute,
		// A request's line and headers (Go's own default is 1 MB): every client of Roxy's
		// sends a few hundred bytes, a browser its cookies for the whole host. A header
		// past this is answered 431 before anything reads it.
		MaxHeaderBytes: maxHeaderBytes,
		BaseContext:    func(net.Listener) context.Context { return ctx },
	}
	// Serve returns the moment Shutdown is called, not when it is done: without waiting
	// here the caller closed the database under requests that were still finishing.
	stopped := make(chan struct{})
	safe.Go("stopping", func() {
		defer close(stopped)
		<-ctx.Done()
		slog.Info("stopping", "why", context.Cause(ctx))
		shutdownCtx, cancel := context.WithTimeout(context.Background(), shutdownGrace)
		defer cancel()
		_ = srv.Shutdown(shutdownCtx)
	})
	if err := srv.Serve(ln); err != nil && err != http.ErrServerClosed {
		return err
	}
	<-stopped
	return nil
}

// maxHeaderBytes is the most a request's line and headers may hold.
const maxHeaderBytes = 64 << 10

// shutdownGrace is how long requests in flight get to finish once the server is told to stop.
var shutdownGrace = 5 * time.Second

// newLogger writes the server's log to standard output. Docker's journald driver files a
// container's standard error at priority 3 (err): written there, every line, INFO
// included, read as an error of the box's (`journalctl -p err`). A line's own level stays
// in the line ("level=WARN").
func newLogger(level slog.Level) *slog.Logger {
	return slog.New(slog.NewTextHandler(os.Stdout, &slog.HandlerOptions{Level: level}))
}
