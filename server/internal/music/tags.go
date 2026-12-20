package music

import (
	"context"
	"encoding/json"
	"fmt"
	"math"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/ffmpeg"
)

// audioExts are the files a music folder is read for.
var audioExts = map[string]bool{
	".mp3": true, ".flac": true, ".m4a": true, ".aac": true, ".ogg": true, ".oga": true, ".opus": true,
	".wav": true, ".aiff": true, ".aif": true, ".wma": true, ".ape": true, ".wv": true, ".dsf": true, ".mka": true,
}

// IsAudioFile reports whether name is a file a music folder is read for.
func IsAudioFile(name string) bool { return audioExts[strings.ToLower(filepath.Ext(name))] }

// FileInfo is what one audio file says about itself: its tags and how it is encoded.
type FileInfo struct {
	Title   string
	Artist  string   // the artist tag as written
	Artists []string // the "artists" tag, when the file names each artist on its own
	// ArtistValues are the artist tag's values when the file's own tag holds several
	// (Artist is them joined by ";").
	ArtistValues []string
	// ArtistsSlashed is an ID3v2.3 ARTISTS of one value with a "/" in it that its
	// MusicBrainz ids did not split (see ownTags.splitV23Lists): Picard's list, or one
	// name with a slash in it ("AC/DC"). buildRow tells them apart by the names it knows.
	ArtistsSlashed string
	AlbumArtist    string
	Album          string
	Compilation    bool
	Disc, Track    int
	Year           int
	Genres         []string
	Lyrics         string
	MBRecording    string
	MBAlbum        string
	// MBReleaseGroup is the MusicBrainz release group: one album however many releases
	// (a standard and a deluxe edition) it has.
	MBReleaseGroup string
	GainTrack      *float64
	PeakTrack      *float64
	GainAlbum      *float64
	PeakAlbum      *float64

	DurationMs int64
	Container  string
	Codec      string
	Bitrate    int
	SampleRate int
	BitDepth   int
	Channels   int
	// PictureStream is the index of the stream holding the cover picture, -1 for none.
	PictureStream int
}

// ReadFile asks ffprobe about one audio file, and reads the tags where several values
// live itself (see owntags.go).
func ReadFile(ctx context.Context, ff *ffmpeg.FFmpeg, path string) (*FileInfo, error) {
	out, err := ff.Probe(ctx, append([]string{"-v", "error", "-print_format", "json", "-show_format", "-show_streams"}, songInput(path)...)...)
	if err != nil {
		return nil, fmt.Errorf("ffprobe %s: %w", filepath.Base(path), err)
	}
	return parseProbeOwn(out, path, readOwnTags(path))
}

type probeOut struct {
	Format struct {
		FormatName string            `json:"format_name"`
		Duration   string            `json:"duration"`
		BitRate    string            `json:"bit_rate"`
		Tags       map[string]string `json:"tags"`
	} `json:"format"`
	Streams []struct {
		Index            int               `json:"index"`
		CodecName        string            `json:"codec_name"`
		CodecType        string            `json:"codec_type"`
		SampleRate       string            `json:"sample_rate"`
		Channels         int               `json:"channels"`
		BitsPerRawSample string            `json:"bits_per_raw_sample"`
		BitsPerSample    int               `json:"bits_per_sample"`
		BitRate          string            `json:"bit_rate"`
		Duration         string            `json:"duration"`
		Tags             map[string]string `json:"tags"`
		Disposition      map[string]int    `json:"disposition"`
	} `json:"streams"`
}

// parseProbe reads ffprobe's JSON for an audio file. A file with no audio stream is an
// error: it is not a song, whatever it is called.
func parseProbe(out []byte, path string) (*FileInfo, error) {
	return parseProbeOwn(out, path, ownTags{})
}

// parseProbeOwn is parseProbe with the tags read from the file itself beside ffprobe's.
func parseProbeOwn(out []byte, path string, own ownTags) (*FileInfo, error) {
	var raw probeOut
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, fmt.Errorf("parsing ffprobe output for %s: %w", filepath.Base(path), err)
	}
	// Read as a kind of audio file, or not a song (see audioDemuxers).
	if !isAudioFormat(raw.Format.FormatName) {
		return nil, fmt.Errorf("%s is not an audio file (read as %q)", filepath.Base(path), raw.Format.FormatName)
	}
	info := &FileInfo{PictureStream: -1, Container: containerOf(raw.Format.FormatName, path)}
	// Tags are on the file for most formats and on the audio stream for Ogg and Opus.
	// Names differ in case between formats (ID3 "artist", Vorbis "ARTIST").
	tags := map[string]string{}
	put := func(m map[string]string) {
		for k, v := range m {
			k = strings.ToLower(strings.TrimSpace(k))
			// A name that is no name: the image's ffprobe gave the second value of an
			// ID3v2.4 TXXX list under a key of whatever bytes were in memory.
			if !utf8.ValidString(k) || strings.IndexFunc(k, unicode.IsControl) >= 0 {
				continue
			}
			if _, dup := tags[k]; !dup && strings.TrimSpace(v) != "" {
				tags[k] = clipTag(k, strings.TrimSpace(v))
			}
		}
	}
	put(raw.Format.Tags)
	audio := false
	pictureBest := 0
	streamRate := 0
	for _, s := range raw.Streams {
		switch s.CodecType {
		case "audio":
			if audio {
				continue // the first audio stream is the song
			}
			audio = true
			put(s.Tags)
			info.Codec = strings.ToLower(s.CodecName)
			info.SampleRate, _ = strconv.Atoi(s.SampleRate)
			info.Channels = s.Channels
			if n, err := strconv.Atoi(s.BitsPerRawSample); err == nil && n > 0 {
				info.BitDepth = n
			} else if s.BitsPerSample > 0 {
				info.BitDepth = s.BitsPerSample
			}
			if n, err := strconv.Atoi(s.BitRate); err == nil && n > 0 {
				streamRate = n
			}
			if d, err := strconv.ParseFloat(s.Duration, 64); err == nil && d > 0 {
				info.DurationMs = int64(d * 1000)
			}
		case "video":
			// The front cover among the pictures a file carries: a rip may hold the back
			// cover, the disc and the booklet's pages as well, in any order. ffprobe gives
			// each picture's kind ("Cover (front)") as its comment.
			if s.Disposition["attached_pic"] == 1 {
				if rank := pictureRank(s.Tags); info.PictureStream < 0 || rank > pictureBest {
					info.PictureStream, pictureBest = s.Index, rank
				}
			}
		}
	}
	if !audio {
		return nil, fmt.Errorf("%s has no audio", filepath.Base(path))
	}
	// A FLAC's ID3v2 tag fills only what its own Vorbis comment leaves out (ffmpeg drops
	// it whole once the comment holds a field); the tag a file is read by gives its lists.
	lists := own.mergeInto(tags, strings.Contains(raw.Format.FormatName, "flac"))
	if d, err := strconv.ParseFloat(raw.Format.Duration, 64); err == nil && d > 0 {
		info.DurationMs = int64(d * 1000)
	}
	info.Bitrate = songRate(streamRate, raw.Format.BitRate)

	tag := func(names ...string) string {
		for _, n := range names {
			if v := tags[n]; v != "" {
				return v
			}
		}
		return ""
	}
	info.Title = tag("title")
	info.Artist = tag("artist")
	info.AlbumArtist = tag("album_artist", "albumartist", "album artist")
	info.Album = tag("album")
	if l := lists["artists"]; len(l) > 0 {
		info.Artists = l // read value by value: a name may hold a ";"
	} else if v := tag("artists"); v != "" {
		for _, name := range strings.Split(v, ";") {
			if name = strings.TrimSpace(name); name != "" {
				info.Artists = append(info.Artists, name)
			}
		}
	}
	if l := lists["artist"]; len(l) > 1 {
		info.ArtistValues = l
		if len(info.Artists) <= 1 {
			info.Artists = l // an artist tag of several values names each artist by itself
		}
	}
	if l := lists["artists"]; len(l) == 1 && own.slashed != "" && l[0] == own.slashed && len(info.Artists) == 1 {
		info.ArtistsSlashed = own.slashed
	}
	// A compilation flag is "1" (iTunes, Picard); release tools also put their own name
	// in every field they do not use, so anything else is not a yes.
	switch strings.ToLower(tag("compilation", "tcmp")) {
	case "1", "true", "yes":
		info.Compilation = true
	}
	info.Track = leadingNumber(tag("track", "tracknumber"))
	info.Disc = leadingNumber(tag("disc", "discnumber"))
	// The original release's date before this release's, in every format: ffprobe leaves
	// ID3's TDOR (v2.4) and TORY (v2.3) under their own names, and they came after "date",
	// so an MP3 of a reissue showed the reissue's year where a FLAC with the same tags
	// showed the original's.
	info.Year = yearOf(tag("originaldate", "originalyear", "tdor", "tory", "date", "year", "tyer"))
	info.Genres = genresOf(tag("genre"))
	info.MBRecording = tag("musicbrainz_trackid", "musicbrainz track id", "musicbrainz_recordingid")
	info.MBAlbum = tag("musicbrainz_albumid", "musicbrainz album id")
	info.MBReleaseGroup = tag("musicbrainz_releasegroupid", "musicbrainz release group id")
	// An R128 gain is Ogg Opus's alone (RFC 7845); anywhere else it is no gain. Beets
	// writes R128_TRACK_GAIN=0 into MP3s as a placeholder, which was read as +5 dB.
	var r128Track, r128Album string
	if info.Codec == "opus" {
		r128Track, r128Album = "r128_track_gain", "r128_album_gain"
	}
	info.GainTrack = gainTag(tags, "replaygain_track_gain", r128Track)
	info.GainAlbum = gainTag(tags, "replaygain_album_gain", r128Album)
	info.PeakTrack = number(tag("replaygain_track_peak"))
	info.PeakAlbum = number(tag("replaygain_album_peak"))
	// Lyrics: "lyrics" (Vorbis, MP4), "unsyncedlyrics", and ID3's "lyrics-<language>".
	info.Lyrics = tag("lyrics", "unsyncedlyrics", "unsynced lyrics")
	if info.Lyrics == "" {
		for k, v := range tags {
			if strings.HasPrefix(k, "lyrics-") && len(v) > len(info.Lyrics) {
				info.Lyrics = v
			}
		}
	}
	// An ID3 tag's synchronised lyrics (SYLT: Jellyfin reads them, ffprobe does not), as
	// LRC, before words that carry no times.
	if synced := own.synced.lrc(info.Codec, info.SampleRate); synced != "" && !ParseLyrics(info.Lyrics, "embedded").Synced {
		info.Lyrics = synced
	}
	return info, nil
}

// maxTagLen is how long a name taken from a file's tags may be, in bytes: a title, an
// artist, an album. A tag can be megabytes long, and a title is sent with every list the
// song is in (one file with a 5 MB title made every page of songs 5 MB).
const maxTagLen = 1000

// clipTag is a tag's value as it is kept. A name is cut at maxTagLen (on a whole
// character); lyrics may be as long as a lyrics file may (maxLyricsFile), and longer
// ones are not lyrics, as a larger file is not.
func clipTag(key, v string) string {
	if key == "lyrics" || key == "unsyncedlyrics" || key == "unsynced lyrics" || strings.HasPrefix(key, "lyrics-") {
		if len(v) > maxLyricsFile {
			return ""
		}
		return v
	}
	if len(v) <= maxTagLen {
		return v
	}
	cut := maxTagLen
	for cut > 0 && !utf8.RuneStart(v[cut]) {
		cut--
	}
	return strings.TrimSpace(v[:cut])
}

// gainTag reads a ReplayGain tag (name), or else the R128 tag r128 ("" where the file
// may carry none: see decibels).
func gainTag(tags map[string]string, name, r128 string) *float64 {
	if v := tags[name]; v != "" {
		return decibels(v, false)
	}
	if r128 != "" && tags[r128] != "" {
		return decibels(tags[r128], true)
	}
	return nil
}

// leadingNumber reads "3", "03" and "3/12" as 3. A number no album has (a download tool
// writing its own playlist position, say 342) is not a track number.
func leadingNumber(s string) int {
	if i := strings.IndexAny(s, "/ "); i >= 0 {
		s = s[:i]
	}
	n, err := strconv.Atoi(strings.TrimSpace(s))
	if err != nil || n < 0 || n > 200 {
		return 0
	}
	return n
}

var reYear = regexp.MustCompile(`\b(1[5-9]\d\d|20\d\d)\b`)

// reCompactDate is a date written without separators: YYYYMM, YYYYMMDD (yt-dlp's), and
// those followed by a time (YYYYMMDDThhmmss).
var reCompactDate = regexp.MustCompile(`^(1[5-9]\d\d|20\d\d)(0[1-9]|1[0-2])(?:(0[1-9]|[12]\d|3[01])(?:T?\d{4,6})?)?$`)

// yearOf is the year a date tag gives: "2019", "2019-05-03", "May 3, 2019", "20190503".
func yearOf(s string) int {
	s = strings.TrimSpace(s)
	if m := reCompactDate.FindStringSubmatch(s); m != nil {
		n, _ := strconv.Atoi(m[1])
		return n
	}
	n, _ := strconv.Atoi(reYear.FindString(s))
	return n
}

// genresOf splits a genre tag ("Pop, Dance Pop; Disco") into its genres, one of each.
func genresOf(s string) []string {
	var out []string
	seen := map[string]bool{}
	for _, g := range strings.FieldsFunc(s, func(r rune) bool { return r == ';' || r == ',' || r == '/' || r == '\x00' }) {
		g = strings.TrimSpace(g)
		if k := strings.ToLower(g); g != "" && !seen[k] {
			seen[k] = true
			out = append(out, g)
		}
	}
	return out
}

// songRate is a song's bitrate in bits a second: its audio stream's own, or the file's
// (its size over its length) where the stream says none (FLAC, ALAC). The file's counts
// everything else it holds as well: a cover picture of a few hundred kilobytes put a
// 320 kbit/s MP3 at 367, above what an MP3 can be, and one in five MP3s of the library
// more than a tenth above its own rate (the web then converted songs that needed no
// converting). Where both are known the lower is taken: what else the file holds only
// ever adds to the file's, and an MP3 with no header of its own length (its rate read
// from its first frame) has its length worked out from that same rate, so the file's is
// no truer there.
func songRate(stream int, file string) int {
	whole, err := strconv.Atoi(file)
	if err != nil || whole <= 0 {
		return stream
	}
	if stream > 0 && stream < whole {
		return stream
	}
	return whole
}

// pictureRank is how good a cover a picture in a file is, by its kind as ffprobe gives it
// (the ID3 or FLAC picture type, "Cover (front)", as the stream's comment): the front
// cover, then any other kind named a cover, then the rest.
func pictureRank(tags map[string]string) int {
	var comment string
	for k, v := range tags {
		if strings.EqualFold(k, "comment") {
			comment = strings.ToLower(v)
		}
	}
	switch {
	case strings.Contains(comment, "front"):
		return 2
	case strings.Contains(comment, "cover"):
		return 1
	}
	return 0
}

// maxGain is the largest ReplayGain value kept, either way: real ones are within ±20 dB.
const maxGain = 60

// decibels reads a ReplayGain value ("-7.25 dB"). An R128 tag holds the gain in 1/256 dB
// against a reference 5 dB lower, which is brought to the ReplayGain scale. A value that
// is no number ("inf", "nan": ParseFloat takes both) or none a song could have is not
// kept: an infinite gain was stored as it was and then could not be written as JSON, so
// every list, album and search holding the song answered with an error.
func decibels(s string, r128 bool) *float64 {
	s = strings.TrimSpace(strings.TrimSuffix(strings.ToLower(strings.TrimSpace(s)), "db"))
	if s == "" {
		return nil
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil || math.IsNaN(v) || math.IsInf(v, 0) {
		return nil
	}
	if r128 {
		v = v/256 + 5
	}
	if math.Abs(v) > maxGain {
		return nil
	}
	return &v
}

// number reads a ReplayGain peak: a finite amount, not below nothing (see decibels).
func number(s string) *float64 {
	v, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
	if err != nil || math.IsNaN(v) || math.IsInf(v, 0) || v < 0 {
		return nil
	}
	return &v
}

// containerOf names the file's container by its extension (what a player is told it is),
// falling back to ffprobe's name for one without.
func containerOf(formatName, path string) string {
	if ext := strings.TrimPrefix(strings.ToLower(filepath.Ext(path)), "."); ext != "" {
		switch ext {
		case "aif":
			return "aiff"
		case "oga":
			return "ogg"
		}
		return ext
	}
	return strings.SplitN(formatName, ",", 2)[0]
}

var reTrackPrefix = regexp.MustCompile(`^\s*(?:\d{1,3}\s*[-._)]\s*|\d{1,2}\s+)`)

// TitleFromName is the title of a file whose tags give none: its name without the
// extension and without a leading track number ("07 - Song.mp3" is "Song").
func TitleFromName(path string) string {
	stem := strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
	if t := strings.TrimSpace(reTrackPrefix.ReplaceAllString(stem, "")); t != "" {
		return t
	}
	return stem
}
