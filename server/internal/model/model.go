// Package model holds Roxy's domain types. They mirror the schema in
// server/migrations and the data model in docs/ARCHITECTURE.md section 4.2.
package model

import "time"

type ItemType string

const (
	TypeMovie   ItemType = "movie"
	TypeSeries  ItemType = "series"
	TypeSeason  ItemType = "season"
	TypeEpisode ItemType = "episode"
	// TypeExtra is a trailer, featurette, deleted scene and the like, under the film or
	// show it belongs to (ExtraType says which). Never listed with the library's titles.
	TypeExtra ItemType = "extra"
)

type LibraryKind string

const (
	KindMovies LibraryKind = "movies"
	KindSeries LibraryKind = "series"
)

type Library struct {
	ID        int64       `json:"id"`
	Name      string      `json:"name"`
	Kind      LibraryKind `json:"kind"`
	Root      string      `json:"root"`
	AnimeMode bool        `json:"animeMode"`
}

type Item struct {
	ID            string   `json:"id"`
	GUID          string   `json:"guid"`
	LibraryID     int64    `json:"libraryId"`
	Type          ItemType `json:"type"`
	ParentID      *string  `json:"parentId,omitempty"`
	Title         string   `json:"title"`
	SortTitle     string   `json:"sortTitle,omitempty"`
	Year          *int     `json:"year,omitempty"`
	Overview      string   `json:"overview,omitempty"`
	IndexAired    *int     `json:"indexAired,omitempty"`
	SeasonAired   *int     `json:"seasonAired,omitempty"`
	IndexAbsolute *int     `json:"indexAbsolute,omitempty"`
	IndexAiredEnd *int     `json:"indexAiredEnd,omitempty"` // last episode a multi-episode file covers (S01E01-E03: 3)
	// A special's place in story order: before episode AirsBeforeEpisode of season
	// AirsBeforeSeason (episode missing: before the season), or after season
	// AirsAfterSeason. From its .nfo; next-up follows it.
	AirsBeforeSeason  *int `json:"airsBeforeSeason,omitempty"`
	AirsBeforeEpisode *int `json:"airsBeforeEpisode,omitempty"`
	AirsAfterSeason   *int `json:"airsAfterSeason,omitempty"`
	// WatchOrder: an episode's place in the order its series is watched in (the season
	// list read from the top: seasonlist.Keys), to sort a show's episodes by. Filled by
	// the API on episodes it lists or returns; a player's "next episode" follows it.
	WatchOrder *int64 `json:"watchOrder,omitempty"`
	// ExtraType, for an extra: trailer, featurette, behindthescenes, deleted, interview,
	// scene, short, clip, theme or extra.
	ExtraType    string            `json:"extraType,omitempty"`
	RuntimeMs    *int64            `json:"runtimeMs,omitempty"`
	ProviderIDs  map[string]string `json:"providerIds,omitempty"`
	DateCreated  time.Time         `json:"dateCreated"`
	DateModified time.Time         `json:"dateModified"`

	// Provider metadata (docs/api/native.md "Metadata and images"). Empty until the
	// metadata service matched the item.
	Tagline         string   `json:"tagline,omitempty"`
	Genres          []string `json:"genres,omitempty"`
	Advisories      []string `json:"advisories,omitempty"`      // "Sexual Content", "Violence", ... (series / movies)
	CommunityRating *float64 `json:"communityRating,omitempty"` // 0..10
	RatingCount     *int     `json:"ratingCount,omitempty"`     // how many ratings CommunityRating comes from; nil = unknown
	OfficialRating  string   `json:"officialRating,omitempty"`
	Premiered       string   `json:"premiered,omitempty"` // YYYY-MM-DD
	AirDate         string   `json:"airDate,omitempty"`   // episodes: same value as Premiered
	Status          string   `json:"status,omitempty"`    // series: Continuing | Ended
	Studio          string   `json:"studio,omitempty"`
	SeasonCount     *int     `json:"seasonCount,omitempty"` // series: seasons the provider knows, specials excluded
	// EpisodeCount: a series' episodes that are in the library (specials too, placeholders
	// for missing ones not); set where cards are filled (fillAudioLanguages), else nil.
	EpisodeCount        *int       `json:"episodeCount,omitempty"`
	RelatedCount        int        `json:"relatedCount,omitempty"` // series: linked movies / OVAs / side stories
	MetadataRefreshedAt *time.Time `json:"metadataRefreshedAt,omitempty"`
	// Images maps an image type (poster, backdrop, logo, thumb) to its relative URL
	// (/v1/items/{id}/images/{type}). Absent keys mean "no image".
	Images map[string]string `json:"images,omitempty"`

	// IsVirtual marks a placeholder created from provider metadata (a missing or unaired
	// episode, or a season the library has no files for). HasMedia says whether any media
	// source exists; Availability is derived by the API: "available" | "missing" | "unaired".
	IsVirtual    bool   `json:"isVirtual,omitempty"`
	HasMedia     bool   `json:"hasMedia"`
	Availability string `json:"availability,omitempty"`

	// Denormalized for list views (episodes only); resolved by the API layer, not stored.
	SeriesID    string `json:"seriesId,omitempty"`
	SeriesTitle string `json:"seriesTitle,omitempty"`

	// Per-user watch state, attached by the API layer when a user is authenticated.
	UserData *UserData `json:"userData,omitempty"`

	// Populated on detail responses.
	Sources []MediaSource `json:"mediaSources,omitempty"`

	// AudioLanguages are the distinct audio-track languages across a series' episodes or
	// a movie's sources (ISO 639-2), so cards can say "Dub | Sub" without the streams.
	AudioLanguages []string `json:"audioLanguages,omitempty"`
	// IsAnime: the title (or an episode's series) was matched on AniList, so clients use
	// the Dub / Sub vocabulary instead of language names.
	IsAnime bool `json:"isAnime,omitempty"`
}

// UserData is the per-user watch state as the native API renders it.
// SubtitleIndex -1 means the viewer turned subtitles off; it is never a stream index.
type UserData struct {
	PositionMs    int64      `json:"positionMs"`
	Played        bool       `json:"played"`
	PlayCount     int        `json:"playCount"`
	IsFavorite    bool       `json:"isFavorite"`
	LastPlayedAt  *time.Time `json:"lastPlayedAt,omitempty"`
	AudioIndex    *int       `json:"audioIndex,omitempty"`
	SubtitleIndex *int       `json:"subtitleIndex,omitempty"`
}

// ImageTypes are the image kinds an item can carry. "hero" is the vertical banner: a
// textless poster (no title baked in; Kodi's "keyart" beside the media, else TMDB's or
// fanart.tv's) for the phone's banners (Home and the title pages), where the logo is
// drawn over it. The TV and the web keep the backdrop.
var ImageTypes = []string{"poster", "backdrop", "logo", "thumb", "hero"}

func IsImageType(t string) bool {
	for _, x := range ImageTypes {
		if x == t {
			return true
		}
	}
	return false
}

type MediaSource struct {
	ID           string        `json:"id"`
	ItemID       string        `json:"itemId"`
	Name         string        `json:"name,omitempty"`
	Container    string        `json:"container,omitempty"`
	Size         int64         `json:"size"`
	DurationMs   int64         `json:"durationMs"`
	Bitrate      int64         `json:"bitrate,omitempty"`
	VersionLabel string        `json:"versionLabel,omitempty"`
	IsPrimary    bool          `json:"isPrimary"`
	Parts        []MediaPart   `json:"parts,omitempty"`
	Streams      []MediaStream `json:"streams,omitempty"`
	Attachments  []Attachment  `json:"attachments,omitempty"`
	// Segments are skippable ranges (intro, outro, recap, preview) in milliseconds.
	Segments []MediaSegment `json:"segments,omitempty"`
	// Incomplete: the file ends before its own header says (a copy cut short, an
	// unfinished download), and plays to PlayableMs (0 not known); DurationMs stays the
	// header's. A player takes the end of its bytes for its end, not for a dropped
	// connection.
	Incomplete bool  `json:"incomplete,omitempty"`
	PlayableMs int64 `json:"playableMs,omitempty"`
	// Chapters are the file's chapters as a viewer is offered them (a list and marks on
	// the seek bar), in order, two or more or none. Sent only with one item or one source
	// (GET /v1/items/{id}, GET /v1/sources/{id}), never in lists.
	Chapters []Chapter `json:"chapters,omitempty"`
}

// Chapter is one chapter of a file: where it starts and its title as the file names it
// ("" when it names none; a client numbers it). A title is the file's text, so it is
// kept as plain text of a bounded length (library.ViewerChapters).
type Chapter struct {
	StartMs int64  `json:"startMs"`
	Title   string `json:"title"`
}

// PlayableDurationMs is how far the source plays: its length, or for a file cut short
// how far it plays where that is known.
func (s MediaSource) PlayableDurationMs() int64 {
	if s.Incomplete && s.PlayableMs > 0 && (s.DurationMs <= 0 || s.PlayableMs < s.DurationMs) {
		return s.PlayableMs
	}
	return s.DurationMs
}

type MediaSegment struct {
	Type    string `json:"type"` // intro | outro | recap | preview
	StartMs int64  `json:"startMs"`
	EndMs   int64  `json:"endMs"`
	Origin  string `json:"origin,omitempty"` // chapters | fingerprint | aniskip | manual
}

type MediaPart struct {
	ID         string    `json:"id"`
	SourceID   string    `json:"sourceId"`
	Index      int       `json:"index"`
	Path       string    `json:"path"`
	Size       int64     `json:"size"`
	ModTime    time.Time `json:"modTime"`
	DurationMs int64     `json:"durationMs,omitempty"`
}

type StreamType string

const (
	StreamVideo    StreamType = "video"
	StreamAudio    StreamType = "audio"
	StreamSubtitle StreamType = "subtitle"
)

type RangeType string

const (
	RangeSDR       RangeType = "SDR"
	RangeHDR10     RangeType = "HDR10"
	RangeHDR10Plus RangeType = "HDR10+"
	RangeHLG       RangeType = "HLG"
	RangeDV        RangeType = "DV"
)

type MediaStream struct {
	SourceID       string     `json:"sourceId"`
	Index          int        `json:"index"`
	Type           StreamType `json:"type"`
	Codec          string     `json:"codec"`
	Profile        string     `json:"profile,omitempty"`
	Level          int        `json:"level,omitempty"`
	BitDepth       int        `json:"bitDepth,omitempty"`
	PixFmt         string     `json:"pixFmt,omitempty"`
	Width          int        `json:"width,omitempty"`
	Height         int        `json:"height,omitempty"`
	FPS            float64    `json:"fps,omitempty"`
	FieldOrder     string     `json:"fieldOrder,omitempty"` // ffprobe's: tt, bb, tb, bt (see Interlaced) or progressive; "" = not known
	ColorPrimaries string     `json:"colorPrimaries,omitempty"`
	ColorTransfer  string     `json:"colorTransfer,omitempty"`
	ColorSpace     string     `json:"colorSpace,omitempty"`
	RangeType      RangeType  `json:"rangeType,omitempty"`
	DVProfile      int        `json:"dvProfile,omitempty"`
	Channels       int        `json:"channels,omitempty"`
	ChannelLayout  string     `json:"channelLayout,omitempty"`
	SampleRate     int        `json:"sampleRate,omitempty"`
	Bitrate        int64      `json:"bitrate,omitempty"`
	Language       string     `json:"language,omitempty"`
	// DetectedLanguage is sniffed from the text of subtitle tracks at ingest. Clients
	// should prefer it over Language when both exist: tags lie, text does not.
	DetectedLanguage  string `json:"detectedLanguage,omitempty"`
	Title             string `json:"title,omitempty"`
	IsDefault         bool   `json:"isDefault"`
	IsForced          bool   `json:"isForced"`
	IsHearingImpaired bool   `json:"isHearingImpaired"`
	IsExternal        bool   `json:"isExternal"`
	ExternalPath      string `json:"externalPath,omitempty"`
	// A sidecar's size and modification time when it was ingested (zero when unknown):
	// a scan compares them to notice a sidecar replaced under the same name.
	ExternalSize    int64     `json:"-"`
	ExternalModTime time.Time `json:"-"`
	// ExternalIndex: for a track inside a sidecar container (a .mks with several), its
	// stream number in that file; nil when the sidecar is the track itself.
	ExternalIndex *int `json:"-"`
	IsTextFormat  bool `json:"isTextFormat"`
	// DisplayWidth and DisplayHeight are a video's size as it is shown: Width stretched by
	// the shape of its pixels (a DVD's 720x480 at 10:11 is 655x480) and turned by the
	// file's rotation. 0 when not known (a stream probed before they were recorded): the
	// stored size stands for it then.
	DisplayWidth  int `json:"displayWidth,omitempty"`
	DisplayHeight int `json:"displayHeight,omitempty"`
	// DVOnly: the picture is Dolby Vision and nothing else, with no picture underneath that
	// a player without Dolby Vision shows in the right colours (profile 5, or a record that
	// names no compatible base layer). Played as it is by such a player, it is green and
	// purple.
	DVOnly bool `json:"dvOnly,omitempty"`
	// DisplayFPS is the rate a display is set to for the video (frames a second): a
	// standard rate (23.976 is 24000/1001) when the file's statistics, its declared rate or
	// its first frames' times say so, else the rate its frames come at. 0 when not known
	// (probed before it was worked out) or when VariableRate. FPS stays the file's
	// declared average (a whole-millisecond Matroska says 23.81 for 23.976).
	DisplayFPS float64 `json:"displayRate,omitempty"`
	// VariableRate: the frames come at no one rate (a file of 23.976 and 29.97 parts cut
	// together): no display mode fits it, and none is asked for.
	VariableRate bool `json:"variableRate,omitempty"`
}

type Attachment struct {
	SourceID      string     `json:"sourceId"`
	Index         int        `json:"index"`
	Filename      string     `json:"filename"`
	Mime          string     `json:"mime,omitempty"`
	ExtractedPath string     `json:"-"`
	ExtractedAt   *time.Time `json:"extractedAt,omitempty"`
}

// IsDVOnly: the picture is Dolby Vision alone (see DVOnly). Profile 5 never has a picture
// underneath, which says so of a stream probed before DVOnly was recorded.
func (s MediaStream) IsDVOnly() bool {
	return s.DVOnly || (s.RangeType == RangeDV && s.DVProfile == 5)
}

// NeedsToneMapping reports a video whose picture is made SDR wherever the server makes
// one of it (a conversion, seek previews, a still): one in HDR10's or HLG's light, or
// Dolby Vision alone, whose light is its own (the transfer says nothing of it).
func (s MediaStream) NeedsToneMapping() bool {
	return s.ColorTransfer == "smpte2084" || s.ColorTransfer == "arib-std-b67" || s.IsDVOnly()
}

// Interlaced reports whether the video is interlaced by the only word worth trusting, its
// field order (a guess from the frame rate or time base marked progressive files
// interlaced elsewhere).
func (s MediaStream) Interlaced() bool {
	switch s.FieldOrder {
	case "tt", "bb", "tb", "bt":
		return true
	}
	return false
}

// IsTextSubtitleCodec is the single classifier used everywhere (Jellyfin's IsTextFormat).
func IsTextSubtitleCodec(codec string) bool {
	switch codec {
	case "ass", "ssa", "subrip", "srt", "webvtt", "vtt", "mov_text", "text", "microdvd", "sami":
		return true
	}
	return false
}
