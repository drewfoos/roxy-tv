// Package config loads Roxy Server settings from environment variables.
//
// Every setting has a ROXY_ prefix. A roxy.yaml file is planned; env is enough for now
// and is what the Docker image uses.
package config

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
)

type Config struct {
	Listen  string // ROXY_LISTEN, default :8096
	HWAccel string // ROXY_HWACCEL: auto | nvenc | qsv | vaapi | amf | none (auto: the first that works, else software x264)
	// FFmpegFence (ROXY_FFMPEG_FENCE) is whether ffmpeg is kept to the media folders and
	// the cache by the kernel (ffmpeg/fence.go): "require" (the default on Linux: the
	// server does not start without the fence), "auto" (the fence where the system can do
	// it, a loud word where it cannot; the default elsewhere, where there is none), "off".
	FFmpegFence string
	// FFmpegEnv (ROXY_FFMPEG_ENV) names more environment variables to hand to ffmpeg,
	// comma separated. It is given a few by name and none of the rest of the server's.
	FFmpegEnv   []string
	VAAPIDevice string // ROXY_VAAPI_DEVICE, default /dev/dri/renderD128
	// LAN discovery: the UDP port the beacon answers "who is roxy?" on (same number as
	// the HTTP default so there is one port to remember and publish); 0 turns it off.
	DiscoveryPort int    // ROXY_DISCOVERY_PORT, default 8096
	AdvertiseURL  string // ROXY_ADVERTISE_URL: the URL clients should use when the LAN address is wrong (Docker bridge, proxy)
	// OtherURLs: more addresses this same server answers at (ROXY_OTHER_URLS, comma
	// separated), e.g. its Tailscale address. Signed-in apps learn them and use whichever
	// answers: the home address at home, the other one away.
	OtherURLs   []string
	DataDir     string   // ROXY_DATA_DIR, default ./data (db, caches)
	MediaRoots  []string // ROXY_MEDIA_ROOTS, comma separated; each becomes a library
	MusicRoots  []string // ROXY_MUSIC_ROOTS, comma separated; each becomes a music folder
	MangaRoots  []string // ROXY_MANGA_ROOTS, the same for manga
	BookRoots   []string // ROXY_AUDIOBOOK_ROOTS, the same for audiobooks
	LyricsFetch bool     // ROXY_LYRICS_ONLINE, default off: songs with no lyrics of their own are looked up at lrclib.net (which is told their name, artist, album and length)
	FFmpegPath  string   // ROXY_FFMPEG_PATH, default: search PATH then ~/tools/jellyfin-ffmpeg
	FFprobePath string   // ROXY_FFPROBE_PATH
	ScanOnStart bool     // ROXY_SCAN_ON_START, default true
	Watch       bool     // ROXY_WATCH, default true: rescan when files change in a library folder
	Debug       bool     // ROXY_DEBUG
	TMDBAPIKey  string   // ROXY_TMDB_API_KEY; empty disables the TMDB provider (AniList still runs)
	// Discover requests are forwarded to Sonarr / Radarr when these are set; without
	// them requests are recorded and shown as pending.
	SonarrURL            string // ROXY_SONARR_URL, e.g. http://sonarr:8989
	SonarrAPIKey         string // ROXY_SONARR_API_KEY
	SonarrRootFolder     string // ROXY_SONARR_ROOT_FOLDER (default: the first one Sonarr reports)
	SonarrQualityProfile string // ROXY_SONARR_QUALITY_PROFILE: id or name (default: the first)
	RadarrURL            string // ROXY_RADARR_URL
	RadarrAPIKey         string // ROXY_RADARR_API_KEY
	RadarrRootFolder     string // ROXY_RADARR_ROOT_FOLDER
	RadarrQualityProfile string // ROXY_RADARR_QUALITY_PROFILE
	// Prowlarr, optional: lets Roxy find season packs Sonarr cannot parse ("(Season 1)").
	ProwlarrURL    string // ROXY_PROWLARR_URL
	ProwlarrAPIKey string // ROXY_PROWLARR_API_KEY
	// A music source, optional: a service on the owner's own network that suggests songs
	// the library lacks and fetches one into a music folder (docs/api/music-source.md).
	// These seed the setting when none is saved (Account, Music source).
	MusicSourceURL string // ROXY_MUSIC_SOURCE_URL, e.g. http://192.168.1.10:8686
	MusicSourceKey string // ROXY_MUSIC_SOURCE_KEY
	// TrustedProxies: addresses / CIDRs of reverse proxies whose X-Forwarded-For is
	// believed (ROXY_TRUSTED_PROXIES, comma separated). Empty: the headers are ignored.
	TrustedProxies []string
	// First-run admin account (only used when the users table is empty).
	AdminUser     string // ROXY_ADMIN_USER, default roxy
	AdminPassword string // ROXY_ADMIN_PASSWORD; unset = the setup wizard makes the admin
}

func Load() (*Config, error) {
	// A number or a switch that cannot be read stops the start: taking the default in
	// silence left ROXY_WATCH=flase watching and ROXY_SCAN_ON_START=off scanning.
	var bad []string
	envInt := func(key string, def int) int {
		n, err := envInt(key, def)
		if err != nil {
			bad = append(bad, err.Error())
		}
		return n
	}
	envBool := func(key string, def bool) bool {
		b, err := envBool(key, def)
		if err != nil {
			bad = append(bad, err.Error())
		}
		return b
	}
	c := &Config{
		Listen:               env("ROXY_LISTEN", ":8096"),
		HWAccel:              env("ROXY_HWACCEL", "auto"),
		FFmpegFence:          fencePolicy(env("ROXY_FFMPEG_FENCE", "")),
		FFmpegEnv:            splitList(env("ROXY_FFMPEG_ENV", "")),
		VAAPIDevice:          env("ROXY_VAAPI_DEVICE", ""),
		DiscoveryPort:        envInt("ROXY_DISCOVERY_PORT", 8096),
		AdvertiseURL:         strings.TrimRight(env("ROXY_ADVERTISE_URL", ""), "/"),
		OtherURLs:            trimURLs(splitList(env("ROXY_OTHER_URLS", ""))),
		DataDir:              env("ROXY_DATA_DIR", "data"),
		FFmpegPath:           env("ROXY_FFMPEG_PATH", ""),
		FFprobePath:          env("ROXY_FFPROBE_PATH", ""),
		ScanOnStart:          envBool("ROXY_SCAN_ON_START", true),
		LyricsFetch:          envBool("ROXY_LYRICS_ONLINE", false),
		Watch:                envBool("ROXY_WATCH", true),
		Debug:                envBool("ROXY_DEBUG", false),
		TMDBAPIKey:           env("ROXY_TMDB_API_KEY", ""),
		SonarrURL:            strings.TrimRight(env("ROXY_SONARR_URL", ""), "/"),
		SonarrAPIKey:         env("ROXY_SONARR_API_KEY", ""),
		SonarrRootFolder:     env("ROXY_SONARR_ROOT_FOLDER", ""),
		SonarrQualityProfile: env("ROXY_SONARR_QUALITY_PROFILE", ""),
		RadarrURL:            strings.TrimRight(env("ROXY_RADARR_URL", ""), "/"),
		RadarrAPIKey:         env("ROXY_RADARR_API_KEY", ""),
		RadarrRootFolder:     env("ROXY_RADARR_ROOT_FOLDER", ""),
		RadarrQualityProfile: env("ROXY_RADARR_QUALITY_PROFILE", ""),
		ProwlarrURL:          strings.TrimRight(env("ROXY_PROWLARR_URL", ""), "/"),
		ProwlarrAPIKey:       env("ROXY_PROWLARR_API_KEY", ""),
		MusicSourceURL:       strings.TrimRight(env("ROXY_MUSIC_SOURCE_URL", ""), "/"),
		MusicSourceKey:       env("ROXY_MUSIC_SOURCE_KEY", ""),
		TrustedProxies:       splitList(env("ROXY_TRUSTED_PROXIES", "")),
		AdminUser:            env("ROXY_ADMIN_USER", "roxy"),
		AdminPassword:        env("ROXY_ADMIN_PASSWORD", ""),
	}
	if len(bad) > 0 {
		return nil, errors.New(strings.Join(bad, "; "))
	}
	for _, r := range strings.Split(env("ROXY_MEDIA_ROOTS", ""), ",") {
		r = strings.TrimSpace(r)
		if r == "" {
			continue
		}
		abs, err := filepath.Abs(r)
		if err != nil {
			return nil, err
		}
		c.MediaRoots = append(c.MediaRoots, abs)
	}
	for _, r := range splitList(env("ROXY_MUSIC_ROOTS", "")) {
		abs, err := filepath.Abs(r)
		if err != nil {
			return nil, err
		}
		c.MusicRoots = append(c.MusicRoots, abs)
	}
	for _, r := range splitList(env("ROXY_MANGA_ROOTS", "")) {
		abs, err := filepath.Abs(r)
		if err != nil {
			return nil, err
		}
		c.MangaRoots = append(c.MangaRoots, abs)
	}
	for _, r := range splitList(env("ROXY_AUDIOBOOK_ROOTS", "")) {
		abs, err := filepath.Abs(r)
		if err != nil {
			return nil, err
		}
		c.BookRoots = append(c.BookRoots, abs)
	}
	abs, err := filepath.Abs(c.DataDir)
	if err != nil {
		return nil, err
	}
	c.DataDir = abs
	// TMDB key resolution, in order: env, then <DataDir>/tmdb.key (git-ignored, lives in
	// the Docker volume). Keys never live in the source tree.
	if c.TMDBAPIKey == "" {
		if b, err := os.ReadFile(filepath.Join(c.DataDir, "tmdb.key")); err == nil {
			c.TMDBAPIKey = strings.TrimSpace(string(b))
		}
	}
	return c, nil
}

func (c *Config) DBPath() string         { return filepath.Join(c.DataDir, "roxy.db") }
func (c *Config) CacheDir() string       { return filepath.Join(c.DataDir, "cache") }
func (c *Config) AttachmentsDir() string { return filepath.Join(c.CacheDir(), "attachments") }
func (c *Config) SubtitlesDir() string   { return filepath.Join(c.CacheDir(), "subtitles") }
func (c *Config) ImagesDir() string      { return filepath.Join(c.CacheDir(), "images") }
func (c *Config) TrickplayDir() string   { return filepath.Join(c.CacheDir(), "trickplay") }

func env(key, def string) string {
	if v, ok := os.LookupEnv(key); ok && v != "" {
		return v
	}
	return def
}

// Version is reported by system/info and the discovery beacon.
const Version = "0.1.0-dev"

func envInt(key string, def int) (int, error) {
	v, ok := os.LookupEnv(key)
	if v = strings.TrimSpace(v); !ok || v == "" {
		return def, nil
	}
	n, err := strconv.Atoi(v)
	if err != nil {
		return def, fmt.Errorf("%s is %q: it must be a whole number", key, v)
	}
	return n, nil
}

// envBool reads a switch: true/false, 1/0, yes/no, on/off, in any case.
func envBool(key string, def bool) (bool, error) {
	v, ok := os.LookupEnv(key)
	if v = strings.TrimSpace(v); !ok || v == "" {
		return def, nil
	}
	switch strings.ToLower(v) {
	case "yes", "on":
		return true, nil
	case "no", "off":
		return false, nil
	}
	b, err := strconv.ParseBool(v)
	if err != nil {
		return def, fmt.Errorf("%s is %q: it must be true or false", key, v)
	}
	return b, nil
}

// splitList splits a comma-separated setting, dropping blanks.
func trimURLs(in []string) []string {
	for i := range in {
		in[i] = strings.TrimRight(in[i], "/")
	}
	return in
}

func splitList(v string) []string {
	var out []string
	for _, p := range strings.Split(v, ",") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// fencePolicy reads ROXY_FFMPEG_FENCE. Not set: required on Linux, where there is one;
// "auto" elsewhere. "on" is what "require" was first called.
func fencePolicy(v string) string {
	switch v = strings.ToLower(strings.TrimSpace(v)); v {
	case "":
		if runtime.GOOS == "linux" {
			return "require"
		}
		return "auto"
	case "on", "yes", "true", "1":
		return "require"
	case "no", "false", "0":
		return "off"
	}
	return v
}
