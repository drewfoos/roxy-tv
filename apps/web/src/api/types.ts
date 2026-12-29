// The slice of the /v1 wire types Roxy Web reads (docs/api/native.md). Unknown fields
// are ignored, so the server can grow without breaking the client.

export interface User {
  id: string
  name: string
  isAdmin?: boolean
}

/** `/v1/auth/me`: the login, and what the server offers it. */
export interface Me extends User {
  /** The server shows episode comments (it has a Trakt key). */
  comments?: boolean
  /** A music source is set up and has answered: music Discover is there. */
  musicDiscover?: boolean
}

export interface LoginResponse {
  token: string
  user: User
  deviceId?: string
}


export interface Profile {
  id: string
  name: string
  isDefault?: boolean
  avatarName?: string
  hasAvatar?: boolean
  avatarKey?: string
}

export interface ProfilesResponse {
  profiles: Profile[]
  current?: string | null
}

export interface UserData {
  positionMs: number
  played: boolean
  playCount?: number
  isFavorite: boolean
  lastPlayedAt?: string | null
  audioIndex?: number | null
  /** The saved subtitle track; SUBTITLES_OFF means the viewer turned subtitles off. */
  subtitleIndex?: number | null
}

/** subtitleIndex value meaning "subtitles off", in progress reports and in userData. */
export const SUBTITLES_OFF = -1

export type StreamType = 'video' | 'audio' | 'subtitle'

export interface MediaStream {
  index: number
  type: StreamType
  codec: string
  profile?: string
  bitDepth?: number
  pixFmt?: string
  width?: number
  height?: number
  /** The picture's size as shown (non-square pixels, rotation); absent from an older probe. */
  displayWidth?: number
  displayHeight?: number
  fps?: number
  /** ffprobe's: tt, bb, tb, bt (interlaced) or progressive; absent when not known. */
  fieldOrder?: string
  rangeType?: string
  /** The Dolby Vision profile; absent when the picture is not Dolby Vision. */
  dvProfile?: number
  /** Dolby Vision alone, with no picture underneath that a browser shows in the right colours. */
  dvOnly?: boolean
  channels?: number
  channelLayout?: string
  bitrate?: number
  language?: string
  detectedLanguage?: string
  title?: string
  isDefault?: boolean
  isForced?: boolean
  isHearingImpaired?: boolean
  isExternal?: boolean
  isTextFormat?: boolean
}

export interface Attachment {
  index: number
  filename: string
  mime?: string
}

/** A face of a stand-in font (GET /v1/subtitles/stand-in-font?face=). */
export type StandInFace = 'regular' | 'bold' | 'italic' | 'boldItalic'

/** GET /v1/subtitles/stand-ins: the fonts the server stands in for families a styled subtitle names and its file does not carry. */
export interface StandInTable {
  /** The one for every family the table does not name (none when the server lacks it). */
  generic?: string
  standIns: { family: string; for: string[]; faces: StandInFace[] }[]
}

/** A font of a file as /v1/sources/{id}/fonts names it: by its content. */
export interface SourceFont {
  index: number
  filename: string
  size: number
  sha256: string
}

export interface MediaSegment {
  type: 'intro' | 'outro' | 'recap' | 'preview'
  startMs: number
  endMs: number
  origin?: string
}

export interface MediaSource {
  id: string
  itemId?: string
  container?: string
  size?: number
  durationMs?: number
  isPrimary?: boolean
  streams?: MediaStream[]
  attachments?: Attachment[]
  segments?: MediaSegment[]
  /**
   * The file's own chapters, in order: two or more, or none. Sent with one item or one
   * source only, never in a list. A title is the file's text ('' when it gives none).
   */
  chapters?: { startMs: number; title: string }[]
}

export type ItemType = 'series' | 'season' | 'episode' | 'movie'

export interface Item {
  id: string
  type: ItemType
  title: string
  sortTitle?: string
  parentId?: string | null
  seriesId?: string | null
  seriesTitle?: string | null
  year?: number | null
  overview?: string | null
  tagline?: string | null
  genres?: string[]
  advisories?: string[]
  communityRating?: number | null
  /** How many ratings communityRating comes from; absent when unknown. */
  ratingCount?: number | null
  officialRating?: string | null
  premiered?: string | null
  airDate?: string | null
  status?: string | null
  studio?: string | null
  seasonCount?: number | null
  /** A series' episodes that are in the library (cards and the title's own answer). */
  episodeCount?: number | null
  relatedCount?: number
  indexAired?: number | null
  /** An extra (type "extra"): trailer, featurette, behindthescenes, deleted, interview, scene, short, clip, theme or extra. */
  extraType?: string
  seasonAired?: number | null
  indexAbsolute?: number | null
  /**
   * An episode's place in the order its series is watched in: the season list read from
   * the top, so the OVAs that came out between two seasons sit between them. Given by the
   * server; sortEpisodes orders a show's episodes by it.
   */
  watchOrder?: number | null
  runtimeMs?: number | null
  dateCreated?: string | null
  isVirtual?: boolean
  hasMedia?: boolean
  availability?: 'available' | 'missing' | 'unaired' | string | null
  /** poster | backdrop | logo | thumb | hero -> relative URL; absent key = no image. */
  images?: Record<string, string>
  providerIds?: Record<string, string>
  audioLanguages?: string[]
  isAnime?: boolean
  userData?: UserData | null
  mediaSources?: MediaSource[]
}

/** Why a search found a title whose name does not say it. */
export interface FoundBy {
  by: 'otherName' | 'character' | 'person'
  text: string
}

/** GET /v1/search: the titles that fit the words, best first, and the episodes. */
export interface SearchResponse {
  titles: Item[]
  episodes: Item[]
  /** By a title's id. */
  why?: Record<string, FoundBy>
  /** The search as it was read, when that is not how it was typed. */
  corrected?: string
}

export interface ItemsResponse {
  items: Item[]
  total?: number
  /**
   * The server's items change counter when this page was read: it moves when items are
   * added, removed or changed (membership and order), not when their files, user data or
   * availability change, so it is no snapshot of everything a page carries.
   */
  version?: number
  /**
   * Set by collectPages: false when the list could not be read whole (the server sent an
   * empty page short of its total, or it kept changing through every try). total is then
   * the server's, items fewer.
   */
  complete?: boolean
}

export interface HomeRow {
  key: string
  title?: string
  items: Item[]
}

export interface HomeResponse {
  rows: HomeRow[]
}

export interface TrickplayManifest {
  intervalMs: number
  width: number
  height: number
  columns: number
  rows: number
  count: number
  sheets: number
}

export interface MediaTokenResponse {
  token: string
  expiresAt?: string
}

export interface RelatedEntry {
  relation: string
  provider?: string
  providerId?: string
  title: string
  format?: string | null
  year?: number | null
  episodes?: number | null
  inLibrary?: boolean
  item?: Item | null
  posterUrl?: string | null
}

export interface RelatedResponse {
  related: RelatedEntry[]
  partOf?: Item[]
}

/**
 * GET /v1/items/{id}/page: all a film's or a series' page shows, in one answer that waits
 * for nobody. `similar` and `details` are null when TMDB or AniList was not asked yet: the
 * page asks for that one by its own address, which waits.
 */
export interface TitlePageAnswer {
  item: Item
  partOf?: Item[]
  related?: RelatedEntry[]
  similar?: DiscoverItem[] | null
  extras?: Item[]
  details?: ItemDetails | null
  /** A series': its seasons, its season list, and the rows of the entry the page opens on. */
  seasons?: Item[]
  sections?: Section[]
  /** Episodes by season. */
  counts?: Record<string, number>
  next?: Item | null
  episodes?: { parent: string; recursive?: boolean; items: Item[]; total: number }
}

/** One entry of a series' season list, in release order (GET /v1/items/{id}/sections). */
export interface Section {
  kind: 'season' | 'specials' | 'movie'
  title: string
  /** The season whose episodes it shows (specials: the Specials season, narrowed to episodeIds). */
  seasonId?: string
  episodeIds?: string[]
  /** A film: the entry's one row. */
  item?: Item
  episodes: number
  year?: number
}

export interface DiscoverItem {
  type: 'tv' | 'movie' | string
  tmdbId: number
  title: string
  year?: number | null
  poster?: string | null
  backdrop?: string | null
  overview?: string | null
  rating?: number | null
  genres?: string[]
  isAnime?: boolean
  libraryItemId?: string | null
  /** pending | sent | failed | approval | declined when someone asked for it. */
  requestStatus?: string | null
  /** What Sonarr / Radarr are doing with the request (absent before it reached them). */
  download?: DownloadStatus | null
}

/**
 * A request's download status from the server's tracker. state: searching | notFound |
 * waiting | queued | downloading | stalled | importing | attention | failed | complete.
 */
export interface DownloadStatus {
  state: string
  progress?: number
  timeLeftSec?: number
  message?: string | null
  have?: number
  wanted?: number
  upcoming?: number
  nextAir?: string | null
  lastSearch?: string | null
  groups?: DownloadGroup[]
  canSearch?: boolean
  canRetry?: boolean
  updatedAt?: string | null
  episodes?: EpisodeDownload[]
  /** waiting: "airing", "release" or "digital" (in cinemas). */
  waitingFor?: string | null
}

export interface DownloadGroup {
  state: string
  label?: string
  count?: number
  progress?: number
  timeLeftSec?: number
  message?: string | null
}

export interface EpisodeDownload {
  season: number
  episode: number
  state: string
  progress?: number
  timeLeftSec?: number
  message?: string | null
  airDate?: string | null
  canSearch?: boolean
  canRetry?: boolean
}

export interface RequestRow {
  id: string
  type: string
  tmdbId: number
  title: string
  year?: number
  userId?: string
  userName?: string
  /** pending | sent | failed | approval | declined */
  status: string
  error?: string
  /** The reference the server's log has a failed request's cause under. */
  errorRef?: string
  seasons?: number[]
  episodes?: string[]
  createdAt?: string
}

/**
 * A film of an anime series, for the series' season list. Where it sits, whether it may
 * come along with a request and what the main button brings are the server's decisions
 * (GET /v1/discover/tv/{id}/films): the page shows them and decides nothing itself.
 */
export interface DiscoverFilm {
  anilistId: number
  /** Missing: TMDB's film could not be told for certain, so it cannot be requested. */
  tmdbId?: number
  title: string
  year?: number
  date?: string
  poster?: string
  /** The season number the film is shown after; 0 before the first; -1 under "More films". */
  afterSeason: number
  eligible: boolean
  /** Why the film is only listed ("Side story", "After the latest season"). */
  note?: string
  libraryItemId?: string
  requestStatus?: string
  inRadarr?: boolean
  /** The page's main Request button brings this film. */
  withRequest: boolean
}

export interface DiscoverFilms {
  films: DiscoverFilm[]
  /** The series' request brings films between its seasons as they are announced. */
  auto: boolean
  requestsEnabled: boolean
}

/** One season on a Discover title page, with what the library holds and whether it is requested. */
export interface DiscoverSeason {
  number: number
  name?: string
  episodes: number
  airDate?: string | null
  poster?: string | null
  have: number
  known?: number
  requested: boolean
  /** TMDB season 0: requested one episode at a time. */
  special?: boolean
}

export interface DiscoverEpisode {
  number: number
  title?: string
  overview?: string | null
  airDate?: string | null
  still?: string | null
  have: boolean
  requested?: boolean
  download?: EpisodeDownload | null
}

/** GET /v1/discover/{type}/{tmdbId}: the title page. */
export interface DiscoverDetail extends DiscoverItem {
  tagline?: string | null
  status?: string | null
  logo?: string | null
  officialRating?: string | null
  seasonCount?: number
  episodes?: number
  runtimeMinutes?: number
  networks?: string[]
  tvdbId?: number
  imdbId?: string | null
  request?: RequestRow | null
  requestsEnabled: boolean
  seasons?: DiscoverSeason[]
}

export interface CastMember {
  name: string
  character?: string
  photo?: string | null
  tmdbId?: number
}

/** An anime's cast in one language (AniList lists the dubs; TMDB only the original). */
export interface CastGroup {
  /** ISO 639-2/T: "jpn", "eng". */
  language: string
  /** "English" */
  name: string
  original?: boolean
  members: CastMember[]
}

export interface TmdbExtras {
  originalTitle?: string
  firstAired?: string
  lastAired?: string
  status?: string
  episodes?: number
  seasons?: number
  runtimeMinutes?: number
  networks?: string[]
  companies?: string[]
  countries?: string[]
  languages?: string[]
  keywords?: string[]
  cast?: CastMember[]
  homepage?: string
  tagline?: string
}

/** GET /v1/discover/{type}/{tmdbId}/details: "More details" for a title not (necessarily) in the library. */
export interface ItemDetails {
  item: Item
  /** What its files hold, over all of them. */
  facts?: { files?: number; video?: string[]; audio?: string[]; subtitles?: string[] } | null
  tmdb?: TmdbExtras | null
  links?: Record<string, string>
  backdrop?: string | null
  /** Sent when the title has more than one cast worth showing; `castLanguage` is the one to show first. */
  casts?: CastGroup[]
  castLanguage?: string
  /** The actors the title's .nfo names, sent when `tmdb.cast` is empty: shown in its place. */
  cast?: CastMember[]
  /** The .nfo's directors and writers, else a film's from TMDB. */
  directors?: string[]
  writers?: string[]
}

export interface DiscoverRow {
  key: string
  title: string
  items: DiscoverItem[]
}

export interface DiscoverResponse {
  rows: DiscoverRow[]
  requestsEnabled?: Record<string, boolean>
}

export interface LegalDoc {
  doc: string
  title: string
  version: string
  body: string
}

export interface SystemInfo {
  product: string
  id?: string
  name?: string
  version?: string
}

/** GET /v1/setup: `required` while no account exists; `allowed` only from the home network. */
export interface SetupStatus {
  required?: boolean
  allowed?: boolean
  /** Setup asks for the server's setup code (in its log and its data folder). */
  code?: boolean
  tmdb?: boolean
  serverName?: string
}
