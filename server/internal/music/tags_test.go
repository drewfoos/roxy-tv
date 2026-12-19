package music

import (
	"encoding/json"
	"fmt"
	"reflect"
	"strings"
	"testing"
	"unicode/utf8"

	"github.com/roxy-media/roxy/server/internal/model"
)

// An MP3 as a ripping tool leaves it: lower-case ID3 names, a cover picture as a second
// stream, and a "track" that is the tool's own playlist position.
const probeMP3 = `{
  "format": {"format_name": "mp3", "duration": "203.064979", "bit_rate": "281457",
    "tags": {"title": "Levitating (feat. DaBaby)", "artist": "Dua Lipa, DaBaby", "album": "Levitating (feat. DaBaby)",
             "date": "2020", "genre": "Pop, Dance Pop, Disco", "track": "342", "lyrics-eng": "If you wanna run away with me"}},
  "streams": [
    {"index": 0, "codec_name": "mp3", "codec_type": "audio", "sample_rate": "48000", "channels": 2, "bit_rate": "281000", "disposition": {"attached_pic": 0}},
    {"index": 1, "codec_name": "png", "codec_type": "video", "disposition": {"attached_pic": 1}}
  ]}`

// A FLAC from a release group: upper-case Vorbis names, every unused field filled with
// the group's name, 24-bit / 96 kHz.
const probeFLAC = `{
  "format": {"format_name": "flac", "duration": "178.586667", "bit_rate": "2794666",
    "tags": {"TITLE": "I'm Only Sleeping (2022 Mix)", "ARTIST": "The Beatles", "ALBUM": "The Beatles 1962 – 1966 (2023 Edition)",
             "album_artist": "The Beatles", "track": "17", "disc": "2", "DATE": "2023-11-10", "GENRE": "Rock",
             "COMPILATION": "SOMETOOL", "LYRICS": "When I wake up early in the morning\nLift my head, I'm still yawning",
             "REPLAYGAIN_TRACK_GAIN": "-7.25 dB", "REPLAYGAIN_TRACK_PEAK": "0.988", "MUSICBRAINZ_TRACKID": "abc-123"}},
  "streams": [
    {"index": 0, "codec_name": "flac", "codec_type": "audio", "sample_rate": "96000", "channels": 2, "bits_per_raw_sample": "24"},
    {"index": 1, "codec_name": "mjpeg", "codec_type": "video", "disposition": {"attached_pic": 1}}
  ]}`

func TestParseProbe(t *testing.T) {
	mp3, err := parseProbe([]byte(probeMP3), "/music/Dua Lipa/Levitating.mp3")
	if err != nil {
		t.Fatal(err)
	}
	if mp3.Title != "Levitating (feat. DaBaby)" || mp3.Artist != "Dua Lipa, DaBaby" || mp3.Album != "Levitating (feat. DaBaby)" {
		t.Errorf("names: %+v", mp3)
	}
	if mp3.Track != 0 {
		t.Errorf("a playlist position (342) was taken for a track number: %d", mp3.Track)
	}
	if mp3.Year != 2020 || !reflect.DeepEqual(mp3.Genres, []string{"Pop", "Dance Pop", "Disco"}) {
		t.Errorf("year %d genres %q", mp3.Year, mp3.Genres)
	}
	if mp3.Codec != "mp3" || mp3.Container != "mp3" || mp3.SampleRate != 48000 || mp3.Channels != 2 || mp3.BitDepth != 0 {
		t.Errorf("encoding: %+v", mp3)
	}
	if mp3.Bitrate != 281000 || mp3.DurationMs != 203064 {
		t.Errorf("the audio's own rate and the file's length are the ones to keep: %d b/s, %d ms", mp3.Bitrate, mp3.DurationMs)
	}
	if mp3.PictureStream != 1 {
		t.Errorf("picture stream = %d, want 1", mp3.PictureStream)
	}
	if mp3.Lyrics != "If you wanna run away with me" {
		t.Errorf("ID3 lyrics (lyrics-<language>) not read: %q", mp3.Lyrics)
	}

	flac, err := parseProbe([]byte(probeFLAC), "/music/The Beatles/x/I'm Only Sleeping.flac")
	if err != nil {
		t.Fatal(err)
	}
	if flac.Title != "I'm Only Sleeping (2022 Mix)" || flac.Artist != "The Beatles" || flac.AlbumArtist != "The Beatles" {
		t.Errorf("upper-case tag names not read: %+v", flac)
	}
	if flac.Track != 17 || flac.Disc != 2 || flac.Year != 2023 {
		t.Errorf("track %d disc %d year %d", flac.Track, flac.Disc, flac.Year)
	}
	if flac.Compilation {
		t.Error("a release tool's name in the compilation field was read as yes")
	}
	if flac.BitDepth != 24 || flac.SampleRate != 96000 || flac.Codec != "flac" {
		t.Errorf("encoding: %d-bit %d Hz %s", flac.BitDepth, flac.SampleRate, flac.Codec)
	}
	if flac.GainTrack == nil || *flac.GainTrack != -7.25 || flac.PeakTrack == nil || *flac.PeakTrack != 0.988 {
		t.Errorf("ReplayGain: %v %v", flac.GainTrack, flac.PeakTrack)
	}
	if flac.GainAlbum != nil {
		t.Error("an album gain appeared from nowhere")
	}
	if flac.MBRecording != "abc-123" {
		t.Errorf("MusicBrainz id: %q", flac.MBRecording)
	}
}

// Ogg and Opus keep their tags on the audio stream, not on the file.
func TestParseProbeReadsStreamTags(t *testing.T) {
	info, err := parseProbe([]byte(`{"format": {"format_name": "ogg", "duration": "10.5"},
		"streams": [{"index": 0, "codec_name": "opus", "codec_type": "audio", "sample_rate": "48000", "channels": 2,
			"tags": {"TITLE": "Song", "ARTIST": "Someone", "ARTISTS": "Someone;Someone Else", "TRACKNUMBER": "3/12", "R128_TRACK_GAIN": "-512"}}]}`), "/m/song.opus")
	if err != nil {
		t.Fatal(err)
	}
	if info.Title != "Song" || info.Artist != "Someone" || info.Track != 3 {
		t.Errorf("%+v", info)
	}
	if !reflect.DeepEqual(info.Artists, []string{"Someone", "Someone Else"}) {
		t.Errorf("artists: %q", info.Artists)
	}
	// -512 / 256 = -2 dB against a reference 5 dB lower: +3 dB on the ReplayGain scale.
	if info.GainTrack == nil || *info.GainTrack != 3 {
		t.Errorf("R128 gain: %v", info.GainTrack)
	}
}

func TestParseProbeRefusesAFileWithNoAudio(t *testing.T) {
	if _, err := parseProbe([]byte(`{"format": {"format_name": "png_pipe"}, "streams": [{"index": 0, "codec_type": "video", "codec_name": "png"}]}`), "/m/cover.mp3"); err == nil {
		t.Error("a file with no audio was taken for a song")
	}
	if _, err := parseProbe([]byte(`not json`), "/m/x.mp3"); err == nil {
		t.Error("unreadable ffprobe output was accepted")
	}
}

func TestTitleFromName(t *testing.T) {
	for in, want := range map[string]string{
		"/m/Joost/12 - Milf.mp3":               "Milf",
		"/m/02. MANTRA.mp3":                    "MANTRA",
		"/m/Escape (The Pina Colada Song).mp3": "Escape (The Pina Colada Song)",
		"/m/07 Song.flac":                      "Song",
		"/m/1999.mp3":                          "1999", // a title that is a number
		"/m/24kGoldn - Mood.mp3":               "24kGoldn - Mood",
		"/m/100 gecs.mp3":                      "100 gecs",
	} {
		if got := TitleFromName(in); got != want {
			t.Errorf("TitleFromName(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestIsAudioFile(t *testing.T) {
	for name, want := range map[string]bool{"a.mp3": true, "a.FLAC": true, "a.m4a": true, "a.opus": true, "a.lrc": false, "cover.jpg": false, "a.mkv": false, "mp3": false} {
		if IsAudioFile(name) != want {
			t.Errorf("IsAudioFile(%q) = %v", name, !want)
		}
	}
}

// A tag can be megabytes long. A name (title, artist, album) is cut at maxTagLen, on a
// whole character: it is sent with every list the song is in, and one file with a 5 MB
// title made every page of songs 5 MB. Lyrics in a tag may be as long as a lyrics file
// may; longer ones are not kept, as a larger file is not read.
func TestParseProbeClipsLongTags(t *testing.T) {
	long := "x" + strings.Repeat("é", 3_000_000) // two bytes each after an odd start: the limit falls inside one, and the cut must not split it
	okLyrics := strings.Repeat("la la la\\n", 1000)
	hugeLyrics := strings.Repeat("L", maxLyricsFile+1)
	probe := func(lyrics string) *FileInfo {
		t.Helper()
		info, err := parseProbe([]byte(`{"format": {"format_name": "mp3", "duration": "10", "tags": {"title": "`+long+`", "artist": "`+long+`", "album": "  `+long+`  ", "album_artist": "Short", "genre": "`+long+`", "lyrics": "`+lyrics+`"}},
			"streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio", "sample_rate": "44100", "channels": 2}]}`), "/m/long.mp3")
		if err != nil {
			t.Fatal(err)
		}
		return info
	}
	info := probe(okLyrics)
	for name, v := range map[string]string{"title": info.Title, "artist": info.Artist, "album": info.Album} {
		if len(v) > maxTagLen || len(v) < maxTagLen-4 || !utf8.ValidString(v) || strings.Trim(v, "xé") != "" {
			t.Errorf("%s kept as %d bytes (valid text: %v), want about %d of the same letters", name, len(v), utf8.ValidString(v), maxTagLen)
		}
	}
	if info.AlbumArtist != "Short" {
		t.Errorf("a short tag was changed: %q", info.AlbumArtist)
	}
	for _, g := range info.Genres {
		if len(g) > maxTagLen {
			t.Errorf("a genre kept as %d bytes", len(g))
		}
	}
	if want := strings.Repeat("la la la\n", 1000); strings.TrimSpace(info.Lyrics) != strings.TrimSpace(want) {
		t.Errorf("lyrics of an ordinary length were not kept whole: %d bytes of %d", len(info.Lyrics), len(want))
	}
	if got := probe(hugeLyrics).Lyrics; got != "" {
		t.Errorf("lyrics larger than a lyrics file may be were kept: %d bytes", len(got))
	}
	// The language-named kind ID3 writes, too.
	other, err := parseProbe([]byte(`{"format": {"format_name": "mp3", "duration": "10", "tags": {"title": "T", "lyrics-eng": "`+hugeLyrics+`"}}, "streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio"}]}`), "/m/l.mp3")
	if err != nil || other.Lyrics != "" {
		t.Errorf("oversized lyrics-eng kept: %d bytes, err %v", len(other.Lyrics), err)
	}
}

// A song's rate is its audio's own: the file's (its size over its length) counts the cover
// picture it carries as well, and put a 320 kbit/s MP3 at 367. Where the audio says none
// (FLAC), the file's is all there is.
func TestASongsRateIsItsAudiosNotItsPictures(t *testing.T) {
	for _, c := range []struct {
		name         string
		stream, file string
		want         int
	}{
		{"an MP3 with a large cover", `"bit_rate": "320000"`, `"bit_rate": "367104"`, 320000},
		{"a FLAC (no rate of its own)", ``, `"bit_rate": "2794666"`, 2794666},
		{"a stream that says more than the whole file", `"bit_rate": "320000"`, `"bit_rate": "256000"`, 256000},
		{"no rate for the file", `"bit_rate": "192000"`, ``, 192000},
	} {
		stream := `{"index": 0, "codec_name": "mp3", "codec_type": "audio", "sample_rate": "44100", "channels": 2`
		if c.stream != "" {
			stream += ", " + c.stream
		}
		format := `"format_name": "mp3", "duration": "200"`
		if c.file != "" {
			format += ", " + c.file
		}
		info, err := parseProbe([]byte(`{"format": {`+format+`}, "streams": [`+stream+`}, {"index": 1, "codec_name": "mjpeg", "codec_type": "video", "disposition": {"attached_pic": 1}}]}`), "/m/s.mp3")
		if err != nil {
			t.Fatal(err)
		}
		if info.Bitrate != c.want {
			t.Errorf("%s: %d b/s, want %d", c.name, info.Bitrate, c.want)
		}
	}
}

// Of the pictures a file carries (a rip's back cover, disc and booklet as well, in any
// order) the front cover is the song's cover; then any other cover; then the first.
func TestParseProbeTakesTheFrontCover(t *testing.T) {
	pic := func(i int, comment string) string {
		tags := ""
		if comment != "" {
			tags = `, "tags": {"comment": "` + comment + `"}`
		}
		return fmt.Sprintf(`{"index": %d, "codec_name": "mjpeg", "codec_type": "video", "disposition": {"attached_pic": 1}%s}`, i, tags)
	}
	for _, c := range []struct {
		name string
		pics []string
		want int
	}{
		{"the front after the back and a disc", []string{pic(1, "Cover (back)"), pic(2, "Media"), pic(3, "Cover (front)")}, 3},
		{"a cover after a leaflet", []string{pic(1, "Leaflet page"), pic(2, "Cover (back)")}, 2},
		{"none named", []string{pic(1, ""), pic(2, "")}, 1},
		{"the front first", []string{pic(1, "Cover (front)"), pic(2, "Cover (back)")}, 1},
	} {
		probe := `{"format": {"format_name": "mp3", "duration": "10"}, "streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio"}, ` + strings.Join(c.pics, ", ") + `]}`
		info, err := parseProbe([]byte(probe), "/m/s.mp3")
		if err != nil {
			t.Fatal(err)
		}
		if info.PictureStream != c.want {
			t.Errorf("%s: picture stream %d, want %d", c.name, info.PictureStream, c.want)
		}
	}
}

// A gain or peak that is no number ("inf", "nan": ParseFloat takes both) is not kept: an
// infinite gain was kept as it was and then could not be written as JSON, so every page
// that listed the song answered with an error.
func TestAGainThatIsNoNumberIsNotKept(t *testing.T) {
	for _, c := range []struct{ gain, peak string }{
		{"inf dB", "nan"}, {"-Inf dB", "inf"}, {"+Infinity", "-1"}, {"NaN dB", "Infinity"}, {"9999 dB", "+inf"},
	} {
		probe := `{"format": {"format_name": "flac", "duration": "10", "tags": {"REPLAYGAIN_TRACK_GAIN": "` + c.gain + `", "REPLAYGAIN_TRACK_PEAK": "` + c.peak + `",
			"REPLAYGAIN_ALBUM_GAIN": "` + c.gain + `", "REPLAYGAIN_ALBUM_PEAK": "` + c.peak + `"}},
			"streams": [{"index": 0, "codec_name": "flac", "codec_type": "audio"}]}`
		info, err := parseProbe([]byte(probe), "/m/s.flac")
		if err != nil {
			t.Fatal(err)
		}
		if info.GainTrack != nil || info.GainAlbum != nil || info.PeakTrack != nil || info.PeakAlbum != nil {
			t.Errorf("gain %q, peak %q: kept as %v %v %v %v", c.gain, c.peak, info.GainTrack, info.GainAlbum, info.PeakTrack, info.PeakAlbum)
		}
		if _, err := json.Marshal(info); err != nil {
			t.Errorf("gain %q, peak %q: %v", c.gain, c.peak, err)
		}
	}
	// R128's "inf" too, and an ordinary gain is still kept.
	info, err := parseProbe([]byte(`{"format": {"format_name": "ogg", "duration": "10"}, "streams": [{"index": 0, "codec_name": "opus", "codec_type": "audio",
		"tags": {"R128_TRACK_GAIN": "inf", "R128_ALBUM_GAIN": "-1280", "REPLAYGAIN_TRACK_PEAK": "0.5"}}]}`), "/m/s.opus")
	if err != nil {
		t.Fatal(err)
	}
	if info.GainTrack != nil || info.GainAlbum == nil || *info.GainAlbum != 0 || info.PeakTrack == nil || *info.PeakTrack != 0.5 {
		t.Errorf("R128: track %v album %v peak %v; want none, 0 dB and 0.5", info.GainTrack, info.GainAlbum, info.PeakTrack)
	}
}

// A song whose tag says its gain is "inf dB" is scanned, listed, and its list can be sent.
func TestASongWithAnInfiniteGainStillLists(t *testing.T) {
	l := newTestLib(t)
	l.put("Artist/Album/01 Song.flac", song{codec: "flac", tags: tags("title", "Song", "artist", "Artist", "album", "Album",
		"REPLAYGAIN_TRACK_GAIN", "inf dB", "REPLAYGAIN_ALBUM_GAIN", "-inf dB", "REPLAYGAIN_TRACK_PEAK", "nan")})
	l.scan(false)
	ts := l.tracks()
	if len(ts) != 1 {
		t.Fatalf("%d songs listed, want 1", len(ts))
	}
	if _, err := json.Marshal(ts); err != nil {
		t.Errorf("the list of songs cannot be sent: %v", err)
	}
}

// An R128 gain tag is Ogg Opus's alone (RFC 7845: Q7.8 dB against the Opus header's
// output gain). Beets writes R128_TRACK_GAIN=0 into MP3s as a placeholder: read as a gain
// it was +5 dB, and a song not yet measured was turned up by it, clipping.
func TestAnR128TagOutsideOpusIsNoGain(t *testing.T) {
	mp3, err := parseProbe([]byte(`{"format": {"format_name": "mp3", "duration": "10",
		"tags": {"R128_TRACK_GAIN": "0", "R128_ALBUM_GAIN": "0"}},
		"streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio"}]}`), "/m/s.mp3")
	if err != nil {
		t.Fatal(err)
	}
	if mp3.GainTrack != nil || mp3.GainAlbum != nil {
		t.Errorf("an MP3's R128 tags were read as gains: track %v album %v", mp3.GainTrack, mp3.GainAlbum)
	}
	opus, err := parseProbe([]byte(`{"format": {"format_name": "ogg", "duration": "10"},
		"streams": [{"index": 0, "codec_name": "opus", "codec_type": "audio", "tags": {"R128_TRACK_GAIN": "-2560"}}]}`), "/m/s.opus")
	if err != nil {
		t.Fatal(err)
	}
	if opus.GainTrack == nil || *opus.GainTrack != -5 {
		t.Errorf("an Opus R128 gain of -2560 is -5 dB on the ReplayGain scale, got %v", opus.GainTrack)
	}
	// A ReplayGain tag in an MP3 is still read.
	rg, err := parseProbe([]byte(`{"format": {"format_name": "mp3", "duration": "10",
		"tags": {"REPLAYGAIN_TRACK_GAIN": "-3.1 dB", "R128_TRACK_GAIN": "0"}},
		"streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio"}]}`), "/m/s.mp3")
	if err != nil {
		t.Fatal(err)
	}
	if rg.GainTrack == nil || *rg.GainTrack != -3.1 {
		t.Errorf("an MP3's ReplayGain: %v, want -3.1", rg.GainTrack)
	}
}

// A date is read for its year however it is written: yt-dlp writes YYYYMMDD.
func TestYearOf(t *testing.T) {
	for in, want := range map[string]int{
		"20190503": 2019, "2019-05-03": 2019, "1969": 1969, "2019-05-03T10:00:00Z": 2019, "201905": 2019,
		"20190503T101500": 2019, "12345678": 0, "20191503": 0, "": 0, "May 3, 2019": 2019, "0000": 0,
	} {
		if got := yearOf(in); got != want {
			t.Errorf("yearOf(%q) = %d, want %d", in, got, want)
		}
	}
}

// ID3's original release date (TDOR in v2.4, TORY in v2.3) is the year, as Vorbis's
// ORIGINALDATE is: the same tags gave a reissue's year in an MP3 and the original's in a
// FLAC.
func TestTheOriginalDateIsTheYearInID3(t *testing.T) {
	for name, tagsJSON := range map[string]string{
		"v2.4": `{"date": "2011-05-02", "TDOR": "1969-09-26"}`,
		"v2.3": `{"date": "2011", "TORY": "1969"}`,
	} {
		info, err := parseProbe([]byte(`{"format": {"format_name": "mp3", "duration": "10", "tags": `+tagsJSON+`},
			"streams": [{"index": 0, "codec_name": "mp3", "codec_type": "audio"}]}`), "/m/s.mp3")
		if err != nil {
			t.Fatal(err)
		}
		if info.Year != 1969 {
			t.Errorf("%s: year %d, want the original's 1969", name, info.Year)
		}
	}
}

// The peak a file is tagged with goes out beside its tag gain, in dBFS: a player that
// levels a song not yet measured by its tag alone holds it under full scale by it.
func TestATagsPeakIsSentWithItsGain(t *testing.T) {
	l := newTestLib(t)
	l.put("A/B/01 Peaked.flac", song{codec: "flac", tags: tags("title", "Peaked", "artist", "A", "album", "B",
		"REPLAYGAIN_TRACK_GAIN", "+6 dB", "REPLAYGAIN_TRACK_PEAK", "0.5", "REPLAYGAIN_ALBUM_GAIN", "+4 dB", "REPLAYGAIN_ALBUM_PEAK", "1.0")})
	l.put("A/B/02 Bare.flac", song{codec: "flac", tags: tags("title", "Bare", "artist", "A", "album", "B", "REPLAYGAIN_TRACK_GAIN", "+6 dB")})
	l.scan(false)
	by := map[string]model.MusicTrack{}
	for _, tr := range l.tracks() {
		by[tr.Title] = tr
	}
	p := by["Peaked"]
	if p.GainTrackPeak == nil || fmt.Sprintf("%.2f", *p.GainTrackPeak) != "-6.02" {
		t.Errorf("the track peak 0.5 goes out as -6.02 dBFS, got %v", p.GainTrackPeak)
	}
	if p.GainAlbumPeak == nil || *p.GainAlbumPeak != 0 {
		t.Errorf("the album peak 1.0 goes out as 0 dBFS, got %v", p.GainAlbumPeak)
	}
	if b := by["Bare"]; b.GainTrackPeak != nil || b.GainAlbumPeak != nil {
		t.Errorf("a file that tags no peak sends none: %v %v", b.GainTrackPeak, b.GainAlbumPeak)
	}
}
