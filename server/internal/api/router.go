// Package api exposes Roxy's HTTP surface: the native /v1 API (docs/api/native.md).
// The Jellyfin-compatible API was removed on 2026-10-26: Roxy's clients, Discover and
// the Sonarr / Radarr webhooks all use /v1.
package api

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io/fs"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/go-chi/chi/v5/middleware"
	"github.com/roxy-media/roxy/server/internal/activity"
	"github.com/roxy-media/roxy/server/internal/arrhook"
	"github.com/roxy-media/roxy/server/internal/auth"
	"github.com/roxy-media/roxy/server/internal/config"
	"github.com/roxy-media/roxy/server/internal/discover"
	"github.com/roxy-media/roxy/server/internal/fault"
	"github.com/roxy-media/roxy/server/internal/ffmpeg"
	"github.com/roxy-media/roxy/server/internal/keep"
	"github.com/roxy-media/roxy/server/internal/library"
	"github.com/roxy-media/roxy/server/internal/listen"
	"github.com/roxy-media/roxy/server/internal/manga"
	"github.com/roxy-media/roxy/server/internal/metadata"
	"github.com/roxy-media/roxy/server/internal/music"
	"github.com/roxy-media/roxy/server/internal/musicdiscover"
	"github.com/roxy-media/roxy/server/internal/safe"
	"github.com/roxy-media/roxy/server/internal/segments"
	"github.com/roxy-media/roxy/server/internal/sessions"
	"github.com/roxy-media/roxy/server/internal/store"
	"github.com/roxy-media/roxy/server/internal/transcode"
	"github.com/roxy-media/roxy/server/internal/trickplay"
	"github.com/roxy-media/roxy/server/internal/web"
	"modernc.org/sqlite"
)

// startingUp is the work routers have left running in the background: finding the
// encoder when one is made, and a music scan a request began with the passes that
// follow it (both run ffmpeg). Only tests wait for it: one that ends at once would
// otherwise take its folders away while that ffmpeg, a stand-in that keeps notes there,
// still runs.
var startingUp sync.WaitGroup

type Server struct {
	base         context.Context // ends when the server stops: background work started by a request runs on it
	cfg          *config.Config
	store        *store.Store
	lib          *library.Library
	ff           *ffmpeg.FFmpeg
	authSvc      *auth.Service
	show         showcase          // the sign-in page's poster wall (showcase.go)
	meta         *metadata.Service // may be nil (scan-only runs)
	trick        *trickplay.Service
	segs         *segments.Service // may be nil (scan-only runs)
	discover     *discover.Service // nil without TMDB
	hooks        *arrhook.Service
	transcoder   *transcode.Detector
	hub          *sessions.Hub     // "Play on": connected players and their command queues
	board        *activity.Board   // "Now playing": who is watching what, and how it is sent
	conv         *conversions      // each client's share of the ffmpeg runs it may ask for (convlimit.go)
	links        *linkStore        // TV sign-in codes waiting for a phone's approval
	setup        *setupCode        // what first-time setup asks for (setupcode.go)
	voice        *voiceCasts       // anime casts per language (voicecast.go); nil without AniList
	music        *music.Service    // the music folders' scanner and cover pictures (music.go)
	manga        *manga.Service    // the manga folders' scanner, covers and pages (manga.go)
	listen       *listen.Service   // podcasts and audiobooks (listen.go)
	musicTC      *music.Transcoder // songs converted for players that ask (music.go)
	musicWaves   *music.Waves      // songs' shapes, for a seek bar drawn as the song (music.go)
	zips         *zipSlots         // albums and playlists being sent as archives (music_download.go)
	comments     *commentBoard     // what was read from Trakt, kept for a while (comments.go)
	commentsOnce sync.Once
	health       health // the deep health check's look under way and what it last said (health.go)
	start        time.Time

	// musicDiscover: songs the library lacks, from a music source the owner set up, and
	// the getting of one (music_discover.go). Always there; off until a source is set.
	musicDiscover *musicdiscover.Service

	searches searches // the library made ready to be searched (search.go)

	facts     *keep.Answers[keptExtras] // TMDB on the library's titles (keptFacts)
	factsOnce sync.Once
	asked     askedPictures // the sizes a film's page asks its pictures at (filmready.go)
}

// NewRouter is NewRouterContext whose background work runs for the life of the process.
func NewRouter(cfg *config.Config, st *store.Store, lib *library.Library, ff *ffmpeg.FFmpeg, authSvc *auth.Service, meta *metadata.Service, trick *trickplay.Service, segs *segments.Service) http.Handler {
	return NewRouterContext(context.Background(), cfg, st, lib, ff, authSvc, meta, trick, segs)
}

// NewRouterContext builds the API. The work it starts in the background (Discover's
// download tracker, pack sweep and ten-minute pass, the character lookups) stops when ctx
// ends: the server passes the context it shuts down with, so none of it is still asking
// Sonarr or writing to the database while that is being closed.
func NewRouterContext(ctx context.Context, cfg *config.Config, st *store.Store, lib *library.Library, ff *ffmpeg.FFmpeg, authSvc *auth.Service, meta *metadata.Service, trick *trickplay.Service, segs *segments.Service) http.Handler {
	s := &Server{cfg: cfg, store: st, lib: lib, ff: ff, authSvc: authSvc, meta: meta, trick: trick, segs: segs, start: time.Now(), base: ctx}
	s.hooks = arrhook.New(st, lib).Under(ctx)
	s.hub = sessions.New()
	// Players that stopped polling go, and devices nobody uses (tidy.go).
	safe.Go("play on: players that stopped polling", func() { s.hub.Tidy(ctx, sessions.Stale) })
	first, every := deviceSweepFirst, deviceSweepEvery
	safe.Work("devices nobody uses", func() { s.sweepIdleDevices(ctx, first, every) })
	s.board = activity.New()
	s.conv = newConversions()
	// A server without an account makes its setup code now, so it is in the log from the start.
	s.setup = newSetupCode(cfg.DataDir, wantsSetupCode(st.CountUsers(ctx)))
	s.links = newLinkStore()
	s.links.abandoned = func(deviceID string) {
		// Approved, and the device never came for its token: nobody can be using it.
		if err := st.DeleteDevice(context.Background(), deviceID); err != nil {
			slog.Warn("link: removing a device that never collected its token", "device", deviceID, "err", err)
			return
		}
		slog.Info("link: approved code not collected, device signed out again", "device", deviceID)
	}
	s.transcoder = transcode.NewDetector(ff.FFmpeg, cfg.HWAccel, cfg.VAAPIDevice)
	startingUp.Add(1)
	safe.Go("the encoder's choice", func() { // probe the GPU now, not on the first play; a saved choice beats ROXY_HWACCEL
		defer startingUp.Done()
		s.loadTranscodingSetting()
		s.transcoder.Encoder()
	})
	// Music: read the music folders at start and look at them again every so often, as
	// the video libraries are scanned at start and watched (the same two switches).
	s.music = music.New(st, ff, filepath.Join(cfg.CacheDir(), "music", "art"))
	s.music.Lyrics = lyricsFinder(cfg)
	// Measuring loudness waits while a film is being converted for somebody.
	s.music.Busy = func() bool { return len(transcodeSlots) > 0 }
	s.musicTC = music.NewTranscoder(ff, filepath.Join(cfg.CacheDir(), "music", "converted"), musicConvertedMax)
	s.musicWaves = music.NewWaves(ff, filepath.Join(cfg.CacheDir(), "music", "wave"))
	s.zips = newZipSlots()
	watchMemory() // the process's memory against its mark, in the log (process.go)
	if cfg.ScanOnStart || cfg.Watch {
		safe.Work("music scan", func() { s.music.Run(ctx, musicScanEvery, cfg.ScanOnStart, cfg.Watch) })
	}
	var details manga.Details // (a nil *metadata.Service in it would not be nil)
	if meta != nil {
		details = meta
	}
	s.manga = manga.New(st, filepath.Join(cfg.CacheDir(), "manga", "art"), details)
	if cfg.ScanOnStart || cfg.Watch {
		safe.Work("manga scan", func() { s.manga.Run(ctx, mangaScanEvery, cfg.ScanOnStart, cfg.Watch) })
	}
	s.listen = listen.New(st, ff, cfg.CacheDir())
	listenMade(s.listen)
	if cfg.ScanOnStart || cfg.Watch {
		safe.Work("podcasts", func() { s.listen.Run(ctx) })
		safe.Work("audiobook folders", func() { s.listen.RunFolders(ctx, mangaScanEvery, cfg.ScanOnStart, cfg.Watch) })
	}
	s.startMusicDiscover(ctx)
	s.loadSavedTMDBKey(context.Background())
	// Discover is set up even before a TMDB key exists; it switches on when one is entered.
	if meta != nil {
		s.discover = discover.New(st, cfg, meta.TMDBProvider())
		meta.UseEpisodeAirDates(s.discover.EpisodeAirDates) // specials' dates in Sonarr's numbering
		s.discover.SetImportHook(s.hooks.IngestArrFiles)
		s.discover.Start(ctx)
		s.startCharacterWorker(ctx)
		s.startOtherNames(ctx)
		if a := meta.AniList(); a != nil {
			s.voice = &voiceCasts{read: a.VoiceCast, person: s.tmdbPerson}
		}
		s.startPagesReady(ctx) // (after the voice casts are set: it reads them)
	}

	r := chi.NewRouter()
	r.Use(stallGuard) // first: it must wrap the connection's own writer
	r.Use(trustedRealIP(parseNets(cfg.TrustedProxies)))
	r.Use(limitBodies)
	r.Use(requestLogger)
	r.Use(recoverer) // a handler's panic answered with a reference (recover.go)
	r.Use(cors)
	r.Use(securityHeaders)
	r.Use(withRoute(r)) // which route this is, for the rate limit and the media cookie
	r.Use(noProxyBuffering)
	limiter := newRateLimiter(20, 60)
	r.Use(limiter.middleware)
	authSvc.SignInRefused = limiter.signInFailed
	r.Use(clientCompat(MinClientLevel))

	r.Get("/healthz", s.healthz)

	// Native API: what Roxy's own clients speak (docs/api/native.md).
	r.Route("/v1", func(r chi.Router) {
		// JSON is gzipped for clients that accept it (all of Roxy's do; OkHttp and browsers ask
		// by themselves): a long show's episode list is megabytes of repetitive JSON. Only
		// application/json: media, images and streams pass through untouched (the wrapper
		// unwraps, so the streams' write deadlines still apply).
		r.Use(middleware.Compress(5, "application/json"))
		r.Get("/system/info", s.systemInfo)
		// The sign-in page's poster wall: posters by position only (showcase.go).
		r.Get("/showcase", s.showcaseCount)
		r.Get("/showcase/{n}", s.showcasePoster)
		r.Post("/auth/login", s.login)
		// Signing a TV in from a phone (link.go): the TV's side is public, the approval needs a user.
		r.Post("/link/start", s.linkStart)
		r.Get("/link/{code}/qr.png", s.linkQR)
		r.Get("/link/{code}/wait", s.linkWait)
		r.Get("/setup", s.setupStatus)
		r.Post("/setup/admin", s.setupAdmin)
		r.Get("/legal/terms", s.legalDoc)
		r.Get("/legal/privacy", s.legalDoc)

		r.Group(func(r chi.Router) {
			// Bearer token; ?mt= for a player's one file; the media cookie for what a page
			// loads by itself (cookieRoutes).
			authSvc.CookieRoute = cookieRoute
			r.Use(authSvc.Middleware(true))
			r.Use(newUnderWay().middleware)
			r.Use(s.fromTokenCookie)
			r.Get("/auth/me", s.me)
			r.Post("/diagnostics/crash", s.clientCrash)
			r.Post("/diagnostics/start", s.clientStart)
			r.Get("/link/{code}", s.linkInfo)
			r.Post("/link/{code}/approve", s.linkApprove)
			r.Get("/legal/status", s.legalStatus)
			r.Post("/legal/accept", s.legalAccept)
			r.Post("/auth/logout", s.logout)
			r.Post("/auth/cookie", s.sessionCookie)
			r.Post("/me/password", s.changePassword)
			r.Get("/users", s.listUsers)
			r.Post("/users", s.createUser)
			r.Patch("/users/{id}", s.updateUser)
			r.Delete("/users/{id}", s.deleteUser)
			r.Get("/requests", s.adminRequests)
			r.Post("/discover/requests/{id}/approve", s.discoverApprove)
			r.Post("/discover/requests/{id}/decline", s.discoverDecline)
			r.Get("/libraries", s.listLibraries)
			r.Post("/libraries/scan", s.scanAll)
			r.Get("/library/manage", s.libraryManage)
			r.Get("/library/folders", s.listFolders)
			r.Post("/library/folders", s.addFolder)
			r.Patch("/library/folders/{id}", s.updateFolder)
			r.Delete("/library/folders/{id}", s.removeFolder)
			r.Post("/library/folders/{id}/accept-empty", s.acceptEmptyFolder)
			r.Get("/library/browse", s.browseFolders)
			r.Post("/library/scan", s.libraryScan)
			r.Post("/library/refresh", s.libraryRefresh)
			r.Get("/items/{id}/identify", s.identifySearch)
			r.Post("/items/{id}/identify", s.identifyApply)
			r.Put("/items/{id}/metadata", s.editMetadata)
			r.Post("/segments/detect", s.detectSegments)
			r.Get("/discover", s.discoverRows)
			r.Get("/people/{tmdbId}", s.person)
			r.Get("/discover/search", s.discoverSearch)
			r.Get("/discover/requests", s.discoverRequests)
			r.Delete("/discover/requests/{id}", s.discoverDeleteRequest)
			r.Post("/discover/request", s.discoverRequest)
			r.Get("/discover/browse", s.discoverBrowse)
			r.Get("/discover/genres", s.discoverGenres)
			r.Post("/discover/requests/retry", s.discoverRetry)
			r.Post("/discover/requests/{id}/search", s.discoverSearchAgain)
			r.Post("/discover/requests/{id}/replace", s.discoverReplaceRelease)
			r.Get("/discover/tv/{tmdbId}/season/{n}", s.discoverEpisodes)
			r.Get("/discover/tv/{tmdbId}/films", s.discoverFilms)
			r.Get("/discover/{type}/{tmdbId}", s.discoverDetail)
			r.Get("/discover/{type}/{tmdbId}/details", s.discoverMoreDetails)
			r.Get("/discover/{type}/{tmdbId}/page", s.discoverPage)
			r.Get("/discover/{type}/{tmdbId}/images/hero", s.discoverHero)
			r.Post("/webhooks/{source}", s.webhook)
			r.Post("/ingest/{source}", s.webhook)
			r.Get("/webhooks/events", s.webhookEvents)
			r.Get("/auth/keys", s.listKeys)
			r.Post("/auth/keys", s.createKey)
			r.Delete("/auth/keys/{id}", s.deleteKey)
			r.Get("/settings/arr", s.arrSettingsGet)
			r.Put("/settings/arr", s.arrSettingsPut)
			r.Post("/settings/arr/test", s.arrSettingsTest)
			r.Get("/settings/addresses", s.addressSettingsGet)
			r.Put("/settings/addresses", s.addressSettingsPut)
			r.Get("/settings/trakt", s.traktSettingsGet)
			r.Put("/settings/trakt", s.traktSettingsPut)
			r.Get("/settings/fanart", s.fanartSettingsGet)
			r.Put("/settings/fanart", s.fanartSettingsPut)
			r.Get("/settings/transcoding", s.transcodingSettingsGet)
			r.Get("/settings/tmdb", s.tmdbSettingsGet)
			r.Put("/settings/tmdb", s.tmdbSettingsPut)
			r.Put("/settings/transcoding", s.transcodingSettingsPut)
			r.Get("/items/{id}/images/{type}/candidates", s.imageCandidates)
			r.Get("/apps/{app}/latest", s.appLatest)
			r.Get("/apps/{app}/download", s.appDownload)
			r.Get("/apps/{app}/profile", s.appProfileFile)
			r.Get("/items", s.listItems)
			r.Get("/search", s.searchAll)
			r.Get("/items/{id}", s.getItem)
			r.Get("/items/{id}/images/{type}", s.getItemImage)
			r.Put("/items/{id}/images/{type}", s.putItemImage)
			r.Post("/items/{id}/refresh", s.refreshItem)
			r.Get("/items/{id}/extras", s.itemExtras)
			r.Get("/items/{id}/sections", s.seriesSections)
			r.Get("/items/{id}/next", s.itemNext)
			r.Get("/items/{id}/comments", s.itemComments)
			r.Get("/comments/{id}/replies", s.commentReplies)
			r.Get("/items/{id}/related", s.related)
			r.Get("/items/{id}/similar", s.itemSimilar)
			r.Get("/items/{id}/details", s.itemDetails)
			r.Get("/items/{id}/page", s.itemPage)
			r.Get("/home", s.home)
			r.Get("/me/resume", s.resume)
			r.Get("/me/history", s.history)
			r.Get("/sessions/commands", s.sessionCommands)
			r.Post("/sessions/state", s.sessionState)
			r.Get("/sessions/players", s.sessionPlayers)
			r.Get("/sessions/active", s.activeSessions)
			r.Get("/devices", s.listDevices)
			r.Delete("/devices/{id}", s.deleteDevice)
			r.Post("/sessions/players/{device}/command", s.sessionCommand)
			r.Post("/me/progress", s.progress)
			r.Post("/me/playing", s.playingState)
			r.Post("/me/played/{itemId}", s.played)
			r.Delete("/me/played/{itemId}", s.played)
			r.Post("/me/favorite/{itemId}", s.favorite)
			r.Delete("/me/favorite/{itemId}", s.favorite)
			r.Delete("/me/continue/{itemId}", s.removeFromContinue)
			r.Get("/me/profiles", s.listProfiles)
			r.Post("/me/profiles", s.createProfile)
			r.Patch("/me/profiles/{id}", s.updateProfile)
			r.Delete("/me/profiles/{id}", s.deleteProfile)
			r.Get("/me/profiles/{id}/avatar", s.profileAvatar)
			r.Get("/avatars/search", s.avatarSearch)
			r.Get("/avatars/suggested", s.avatarSuggested)
			r.Get("/sources/{id}", s.getSource)
			r.Get("/sources/{id}/token", s.mediaToken)
			r.Get("/sources/{id}/attachments/{index}", s.getAttachment)
			r.Get("/sources/{id}/fonts", s.sourceFonts)
			r.Get("/sources/{id}/subtitles/{index}", s.getSubtitle)
			r.Get("/subtitles/fallback-font", s.subtitleFallbackFont)
			r.Get("/subtitles/stand-ins", s.subtitleStandIns)
			r.Get("/subtitles/stand-in-font", s.subtitleStandInFont)
			r.Get("/sources/{id}/trickplay", s.trickplayManifest)
			r.Get("/sources/{id}/trickplay/{n}", s.trickplaySheet)
			r.Get("/stream/{id}", s.stream)
			r.Head("/stream/{id}", s.stream)
			r.Get("/sources/{id}/transcode", s.transcodeStream)
			r.Get("/sources/{id}/remux", s.remuxStream)
			r.Get("/sources/{id}/remux/start", s.remuxStart)
			r.Get("/system/transcoding", s.transcodingInfo)
			r.Get("/system/database", s.databaseInfo)
			r.Post("/system/database/check", s.databaseCheck)
			r.Get("/system/process", s.processInfo)
			// Music (music.go, docs/api/music.md).
			r.Get("/music", s.musicHome)
			r.Get("/music/version", s.musicVersionOf)
			r.Get("/music/search", s.musicSearch)
			r.Get("/music/tracks", s.musicTracks)
			r.Post("/music/tracks/lookup", s.musicTracksLookup)
			r.Get("/music/tracks/{id}", s.musicTrack)
			r.Get("/music/tracks/{id}/lyrics", s.musicLyrics)
			r.Get("/music/tracks/{id}/waveform", s.musicWaveform)
			r.Get("/music/tracks/{id}/stream", s.musicStream)
			r.Head("/music/tracks/{id}/stream", s.musicStream)
			r.Get("/music/tracks/{id}/download", s.musicDownload)
			r.Head("/music/tracks/{id}/download", s.musicDownload)
			r.Post("/music/tracks/{id}/played", s.sayMarks(s.musicPlayed))
			r.Post("/music/playing", s.musicPlaying)
			r.Get("/music/plays", s.musicPlays)
			r.Get("/music/import", s.musicImport)
			r.Post("/music/import/takeout", s.musicImportTakeout)
			r.Post("/music/import/match", s.sayMarks(s.musicImportMatch))
			r.Delete("/music/import", s.sayMarks(s.musicImportForget))
			r.Get("/music/import/aliases", s.musicImportAliases)
			r.Put("/music/import/aliases", s.sayMarks(s.musicImportSetAlias))
			r.Get("/music/import/matches", s.musicImportMatches)
			r.Get("/music/wrapped", s.musicWrapped)
			r.Get("/music/artists", s.musicArtists)
			r.Get("/music/artists/{id}", s.musicArtist)
			r.Get("/music/albums", s.musicAlbums)
			r.Get("/music/albums/{id}", s.musicAlbum)
			r.Get("/music/albums/{id}/download", s.musicAlbumDownload)
			r.Get("/music/genres", s.musicGenres)
			r.Get("/music/radio", s.musicRadio)
			r.Get("/music/mixes", s.musicMixes)
			r.Get("/music/mixes/{id}", s.musicMix)
			r.Get("/music/art/{hash}", s.musicArt)
			r.Post("/music/favorites/{kind}/{id}", s.sayMarks(s.musicFavorite))
			r.Delete("/music/favorites/{kind}/{id}", s.sayMarks(s.musicFavorite))
			r.Get("/music/playlists", s.musicPlaylists)
			r.Post("/music/playlists", s.sayMarks(s.musicCreatePlaylist))
			r.Get("/music/playlists/{id}", s.musicPlaylist)
			r.Get("/music/playlists/{id}/download", s.musicPlaylistDownload)
			r.Patch("/music/playlists/{id}", s.sayMarks(s.musicRenamePlaylist))
			r.Delete("/music/playlists/{id}", s.sayMarks(s.musicDeletePlaylist))
			r.Post("/music/playlists/{id}/tracks", s.sayMarks(s.musicPlaylistAdd))
			r.Post("/music/playlists/{id}/remove", s.sayMarks(s.musicPlaylistRemove))
			r.Put("/music/playlists/{id}/order", s.sayMarks(s.musicPlaylistOrder))
			// Music Discover (music_discover.go, docs/api/music-discover.md).
			r.Get("/music/discover", s.musicDiscoverRows)
			r.Get("/music/discover/search", s.musicDiscoverSearch)
			r.Get("/music/discover/artists/{ref}", s.musicDiscoverArtist)
			r.Get("/music/discover/albums/{ref}", s.musicDiscoverAlbum)
			r.Get("/music/discover/songs/{ref}/similar", s.musicDiscoverSimilar)
			r.Get("/music/discover/gets", s.musicDiscoverGets)
			r.Post("/music/discover/gets", s.musicDiscoverGet)
			r.Delete("/music/discover/gets/{id}", s.musicDiscoverGiveUp)
			r.Post("/music/discover/hide", s.musicDiscoverHide)
			r.Get("/music/discover/art/{key}", s.musicDiscoverArt)
			r.Get("/settings/music-source", s.musicSourceGet)
			r.Put("/settings/music-source", s.musicSourcePut)
			r.Post("/settings/music-source/test", s.musicSourceTest)
			r.Get("/music/folders", s.musicFolders)
			r.Post("/music/folders", s.musicAddFolder)
			r.Delete("/music/folders/{id}", s.musicRemoveFolder)
			r.Get("/music/scan", s.musicScan)
			r.Post("/music/scan", s.musicScan)
			// Podcasts and audiobooks (listen.go, docs/api/listen.md).
			r.Get("/listen", s.listenHome)
			r.Get("/listen/find", s.listenFind)
			r.Post("/listen/shows", s.listenAddShow)
			r.Get("/listen/shows/{id}", s.listenShow)
			r.Get("/listen/shows/{id}/episodes", s.listenEpisodes)
			r.Post("/listen/shows/{id}/refresh", s.listenRefresh)
			r.Put("/listen/shows/{id}/follow", s.listenFollow)
			r.Delete("/listen/shows/{id}/follow", s.listenFollow)
			r.Post("/listen/books", s.listenAddBook)
			r.Delete("/listen/books/{id}", s.listenRemoveBook)
			r.Get("/listen/items/{id}", s.listenItem)
			r.Put("/listen/items/{id}/place", s.listenPlace)
			r.Delete("/listen/items/{id}/place", s.listenForget)
			r.Put("/listen/next", s.listenNext)
			r.Post("/listen/next", s.listenNext)
			r.Delete("/listen/next/{id}", s.listenNext)
			r.Patch("/listen/choices/{id}", s.listenChoices)
			r.Get("/listen/files/{id}", s.listenFile)
			r.Head("/listen/files/{id}", s.listenFile)
			r.Get("/listen/art/{key}", s.listenArt)
			r.Get("/listen/export", s.listenExport)
			r.Post("/listen/import", s.listenImport)
			r.Get("/listen/folders", s.listenFolders)
			r.Post("/listen/folders", s.listenAddFolder)
			r.Delete("/listen/folders/{id}", s.listenRemoveFolder)
			r.Get("/listen/scan", s.listenScan)
			r.Post("/listen/scan", s.listenScan)
			// Manga (manga.go, docs/api/manga.md).
			r.Get("/manga", s.mangaHome)
			r.Get("/manga/shelf", s.mangaShelf)
			r.Get("/manga/series/{id}", s.mangaSeries)
			r.Patch("/manga/series/{id}/choices", s.mangaChoices)
			r.Get("/manga/volumes/{id}", s.mangaVolume)
			r.Get("/manga/volumes/{id}/pages/{n}", s.mangaPage)
			r.Put("/manga/volumes/{id}/progress", s.mangaProgress)
			r.Post("/manga/read", s.mangaRead)
			r.Get("/manga/art/{hash}", s.mangaArt)
			r.Get("/manga/backs/{name}", s.mangaBacks)
			r.Get("/manga/folders", s.mangaFolders)
			r.Post("/manga/folders", s.mangaAddFolder)
			r.Delete("/manga/folders/{id}", s.mangaRemoveFolder)
			r.Get("/manga/scan", s.mangaScan)
			r.Post("/manga/scan", s.mangaScan)
		})
		// An unknown /v1 path is an API error, not the web shell.
		r.NotFound(func(w http.ResponseWriter, _ *http.Request) { writeError(w, http.StatusNotFound, "no such endpoint") })
	})

	// Everything else is Roxy Web (the built client embedded in the binary).
	r.NotFound(web.Handler().ServeHTTP)

	return r
}

func (s *Server) systemInfo(w http.ResponseWriter, r *http.Request) {
	// Public: the login screen's network sweep reads this to tell a Roxy server from
	// whatever else answers on the port (Jellyfin shares 8096).
	id, _ := s.store.ServerID(r.Context())
	// Any page may read this (no credentials involved): the web sign-in's "Change server"
	// checks an address is a Roxy server before sending the browser there.
	w.Header().Set("Access-Control-Allow-Origin", "*")
	writeJSON(w, http.StatusOK, map[string]any{
		"product": "roxy",
		"id":      id,
		"name":    s.store.ServerName(r.Context()),
		"version": config.Version,
		// Which apps this server works with (compat.go). An app reads it here, signed in
		// or not, before it asks for anything else.
		"api": compatInfo(),
		// Not ffmpeg's version: nobody signed out needs it, and it tells a stranger
		// which decoder bugs to try. Signed in, /v1/system/transcoding has it.
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	enc := json.NewEncoder(w)
	enc.SetEscapeHTML(false)
	_ = enc.Encode(v)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]any{"error": cleanError(msg)})
}

// writeErrorCode is writeError with a name for the refusal: what a client goes by to tell
// one refusal from another (four different answers are 429, and the words are for people
// and may change). The code is in the X-Roxy-Code header too, for a reader that sees no
// body (a HEAD, a player). Every code is in the table of docs/api/errors.md.
func writeErrorCode(w http.ResponseWriter, status int, code, msg string) {
	fault.Write(w, status, map[string]any{"error": cleanError(msg), "code": code})
}

// serverError answers a failure that is the server's own: the database, the disk, a
// program it runs. What went wrong is for whoever runs the server, not for whoever
// asked: the error's text (a query the database refused, a path on the disk) is written
// to the log under a reference, and the answer carries the reference alone (in its body
// and its X-Roxy-Ref header), with a code that says a full disk or a busy database from
// any other failure (fault.Answer). The text itself used to be the answer.
func serverError(w http.ResponseWriter, r *http.Request, err error) {
	fault.Answer(w, r, "request failed", err, "route", routeOf(r))
}

// refuse answers a request its caller got wrong, in the error's own words: "someone
// already has that name", "at most 5 profiles per account". The same error value can
// also be the database's or the disk's (the code that checks the name also asks the
// database), and that text is not the caller's to read: then it is serverError.
//
// An error that another service let the request down with (Sonarr refusing, a
// connection that found nobody) is neither: it is answered 502 by upstreamFailed, in
// words with no address or path in them.
func refuse(w http.ResponseWriter, r *http.Request, status int, err error) {
	if _, _, ok := upstreamOf(err); ok {
		upstreamFailed(w, r, err)
		return
	}
	if ownFailure(err) {
		serverError(w, r, err)
		return
	}
	writeError(w, status, err.Error())
}

// ownFailure: the error is, or wraps, one from the database or the filesystem. Not one
// from a connection to another service: a refused one wraps a system call's error too,
// and Sonarr not answering read as "Something went wrong on the server" (EC-6).
func ownFailure(err error) bool {
	if _, _, ok := upstreamOf(err); ok {
		return false
	}
	var db *sqlite.Error
	var path *fs.PathError
	var link *os.LinkError
	var sys *os.SyscallError
	return errors.As(err, &db) || errors.As(err, &path) || errors.As(err, &link) || errors.As(err, &sys) ||
		errors.Is(err, sql.ErrNoRows) || errors.Is(err, sql.ErrConnDone) || errors.Is(err, sql.ErrTxDone)
}

// errorRef is a short name for one failure, to find it in the log by.
func errorRef() string { return fault.Ref() }

// cleanError keeps an error readable and short: an upstream service (TMDB, AniList,
// Sonarr) can answer with a whole HTML page, which is noise to the app and shows more
// of the other side than it should.
func cleanError(msg string) string {
	if i := strings.Index(msg, "<"); i >= 0 && strings.Contains(strings.ToLower(msg[i:]), "html") {
		msg = strings.TrimSpace(strings.TrimRight(msg[:i], ": "))
		if msg == "" {
			msg = "the other service refused the request"
		}
	}
	if len(msg) > 300 {
		msg = msg[:300] + "…"
	}
	return msg
}

// cors lets other origins read only the public probe endpoints (corsPublic), with no
// credentials. Every other path sends no CORS headers, so a web page elsewhere cannot
// read Roxy's API with a token it has stolen or a cookie the browser holds.
func cors(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !corsPublic(r.URL.Path) {
			next.ServeHTTP(w, r)
			return
		}
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func requestLogger(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		ww := middleware.NewWrapResponseWriter(w, r.ProtoMajor)
		next.ServeHTTP(ww, r)
		slog.Debug("http", "method", r.Method, "path", r.URL.Path, "status", ww.Status(), "bytes", ww.BytesWritten(), "took", time.Since(start).Round(time.Microsecond), "range", r.Header.Get("Range"))
	})
}
