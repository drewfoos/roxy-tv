package model

import (
	"strconv"
	"time"
)

// MusicFolder is a folder the server reads music from.
type MusicFolder struct {
	ID        int64     `json:"id"`
	Name      string    `json:"name"`
	Root      string    `json:"root"`
	CreatedAt time.Time `json:"createdAt"`
}

// PlaylistPlace is an entry of a playlist by its ids alone: which entry, of which song.
type PlaylistPlace struct {
	EntryID int64  `json:"entryId"`
	TrackID string `json:"trackId"`
}

// ArtistRef names an artist a track credits.
type ArtistRef struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// MusicArtist is an artist as the lists show one. The counts are of files that are there.
type MusicArtist struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	Art        string `json:"art,omitempty"` // content hash for /v1/music/art/{hash}
	TrackCount int    `json:"trackCount"`
	AlbumCount int    `json:"albumCount"`
	Favorite   bool   `json:"favorite"`
	// The profile's listens to the songs the artist is credited on, and the last of them.
	PlayCount    int        `json:"playCount"`
	LastPlayedAt *time.Time `json:"lastPlayedAt,omitempty"`
}

// MusicGenre is a genre the library's songs name.
type MusicGenre struct {
	Name       string `json:"name"`
	TrackCount int    `json:"trackCount"`
	AlbumCount int    `json:"albumCount"` // listed albums with a song of it
	// Art is a few of its songs' pictures (four at most, those of most songs first), for a tile.
	Art []string `json:"art,omitempty"`
}

// MusicAlbum is an album: what the tracks that name it add up to.
type MusicAlbum struct {
	ID         string    `json:"id"`
	Title      string    `json:"title"`
	ArtistID   string    `json:"artistId"`
	Artist     string    `json:"artist"`
	Year       int       `json:"year,omitempty"`
	Art        string    `json:"art,omitempty"`
	TrackCount int       `json:"trackCount"`
	DurationMs int64     `json:"durationMs"`
	AddedAt    time.Time `json:"addedAt"`
	Favorite   bool      `json:"favorite"`
	// Genres are its songs' genres, the one most of them have first.
	Genres []string `json:"genres,omitempty"`
	// The profile's listens to its songs, and the last of them.
	PlayCount    int        `json:"playCount"`
	LastPlayedAt *time.Time `json:"lastPlayedAt,omitempty"`
}

// MusicTrack is one song: one audio file.
type MusicTrack struct {
	ID          string      `json:"id"`
	Title       string      `json:"title"`
	Artist      string      `json:"artist"` // as tagged
	ArtistID    string      `json:"artistId"`
	Artists     []ArtistRef `json:"artists,omitempty"` // everyone credited, the main artist first
	AlbumID     string      `json:"albumId,omitempty"`
	Album       string      `json:"album,omitempty"`
	AlbumArtist string      `json:"albumArtist,omitempty"`
	Disc        int         `json:"disc,omitempty"`
	Track       int         `json:"track,omitempty"`
	Year        int         `json:"year,omitempty"`
	Genres      []string    `json:"genres,omitempty"` // as tagged
	DurationMs  int64       `json:"durationMs"`
	Container   string      `json:"container"`
	Codec       string      `json:"codec"`
	Bitrate     int         `json:"bitrate,omitempty"`
	SampleRate  int         `json:"sampleRate,omitempty"`
	BitDepth    int         `json:"bitDepth,omitempty"`
	Channels    int         `json:"channels,omitempty"`
	Lossless    bool        `json:"lossless"`
	Size        int64       `json:"size"`
	// Rev says which file the song is: it changes when the file behind the song is
	// another one or was written anew, and at no other time (a song measured, a lyric
	// found, a tag read again from a file that did not change leave it as it is). A
	// client that keeps a copy of the file compares it and nothing else to know whether
	// its copy is still a copy of this file. See FileRev.
	Rev string `json:"rev,omitempty"`
	// Art is the picture to show: the file's own, or else its album's.
	Art string `json:"art,omitempty"`
	// Lyrics says where lyrics come from ("lrc", "txt", "embedded"); empty when there are none.
	Lyrics string `json:"lyrics,omitempty"`
	// ReplayGain as the file is tagged, in dB (nil when it has none).
	GainTrack *float64 `json:"gainTrack,omitempty"`
	GainAlbum *float64 `json:"gainAlbum,omitempty"`
	// The peak the file is tagged with beside each gain, in dBFS (20 log10 of ReplayGain's
	// linear peak; nil when it tags none). A song levelled by its tag gain alone (not yet
	// measured) is turned up no further than its peak allows, and not at all without one:
	// a tag gain with nothing to hold it turned loud masters up 9 dB, clipping.
	GainTrackPeak *float64 `json:"gainTrackPeak,omitempty"`
	GainAlbumPeak *float64 `json:"gainAlbumPeak,omitempty"`
	// Loudness measured by the server: the song's integrated loudness (LUFS) and true
	// peak (dBTP), and its album's, measured over all the album's songs as one. Nil until
	// measured (an album's: until every song of it is).
	Loudness      *float64 `json:"loudness,omitempty"`
	Peak          *float64 `json:"peak,omitempty"`
	AlbumLoudness *float64 `json:"albumLoudness,omitempty"`
	AlbumPeak     *float64 `json:"albumPeak,omitempty"`
	// MeasuredMs is how long the song really is: the sound the server got out of the
	// file when it measured it, where DurationMs is what the file's header states (a
	// header can state anything). Absent until the file as it is now has been measured.
	// A player that decodes a whole song into memory goes by this, and decodes none
	// without it.
	MeasuredMs   *int64     `json:"measuredMs,omitempty"`
	Favorite     bool       `json:"favorite"`
	PlayCount    int        `json:"playCount"`
	LastPlayedAt *time.Time `json:"lastPlayedAt,omitempty"`
	AddedAt      time.Time  `json:"addedAt"`

	Path       string `json:"-"`
	Mtime      int64  `json:"-"`
	LyricsText string `json:"-"`
	// LyricsOnline: lyrics found online, for a song with none of its own.
	LyricsOnline string `json:"-"`
}

// LosslessCodec reports whether an audio codec keeps every sample of what was recorded.
func LosslessCodec(codec string) bool {
	switch codec {
	case "flac", "alac", "ape", "wavpack", "tta", "truehd", "mlp", "wmalossless", "tak", "shorten":
		return true
	}
	// Plain PCM (wav, aiff) and DSD.
	return len(codec) > 4 && (codec[:4] == "pcm_" || codec[:4] == "dsd_")
}

// MusicPlaylist is a profile's list of songs.
type MusicPlaylist struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	TrackCount int    `json:"trackCount"` // songs whose files are there
	DurationMs int64  `json:"durationMs"`
	// Art is the pictures of its first songs (up to four, one of each), for a cover.
	Art       []string  `json:"art"`
	CreatedAt time.Time `json:"createdAt"`
	UpdatedAt time.Time `json:"updatedAt"`
}

// PlaylistEntry is one place in a playlist: a song, and the entry's own id (a song can
// be in a list twice).
type PlaylistEntry struct {
	EntryID int64 `json:"entryId"`
	MusicTrack
}

// FileRev names a file as the scan knows it: by its size and the time it was last
// written. The scan reads a file again exactly when one of the two is another, so two
// answers with the same name speak of the same file as far as the server can tell, and
// a file replaced by one of the same size has another name all the same. It is a name
// to compare, not to take apart.
func FileRev(size, mtime int64) string {
	return strconv.FormatInt(mtime, 36) + "." + strconv.FormatInt(size, 36)
}
