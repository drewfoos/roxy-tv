import type { ListenItem } from './listen'
import type { MusicTrack } from './music'
import type { Item } from './types'

// Types for the account and server-settings pages (what the phone's settings screens read).

/** What the server sends in place of a saved API key, and takes back as "keep the saved one" (its `maskedKey`). */
export const SAVED_KEY = '••••••••'

export interface AccountUser {
  id: string
  name: string
  role: 'admin' | 'requester' | 'basic' | string
  isDisabled?: boolean
  isYou?: boolean
  createdAt?: string
}

/** A device signed in with this login (GET /v1/devices). */
export interface SignedInDevice {
  id: string
  name: string
  client?: string
  lastSeen?: string
  createdAt?: string
  current: boolean
  online: boolean
  /** The address it last came from; shown only on request. */
  ip?: string
  network?: 'home' | 'tailscale' | 'server' | 'internet' | ''
  nowPlaying?: { title?: string } | null
}

export interface RequestDownload {
  state?: string
  progress?: number
  timeLeftSec?: number
  message?: string
  have?: number
  wanted?: number
  upcoming?: number
  nextAir?: string
  isProblem?: boolean
}

export interface MediaRequest {
  id: string
  type: 'tv' | 'movie' | string
  tmdbId: number
  title: string
  year?: number
  userId?: string
  userName?: string
  status: 'pending' | 'sent' | 'failed' | 'approval' | 'declined' | string
  /** Seasons asked for; empty is the whole series, [-1] means episodes only. */
  seasons?: number[]
  /** Single episodes asked for, as "S0E5" codes. */
  episodes?: string[]
  /** Why it failed to send, or the decline reason. */
  error?: string
  /** The reference the server's log has a failed request's cause under. */
  errorRef?: string
  createdAt?: string
  updatedAt?: string
  poster?: string
  download?: RequestDownload | null
}

export interface ManageTitle {
  id: string
  type: string
  title: string
  year?: number
  matched: boolean
  locked?: boolean
  providerIds?: Record<string, string>
  poster?: string
}

export interface ManageStatus {
  scanning: boolean
  lastScanAt?: string | null
  /** One line per library the last full scan failed on: `library "Name": reason`. */
  lastScanError?: string | null
  queue: number
  titles: ManageTitle[]
  /**
   * Libraries the last scan found with no media files while it has records of some, and
   * left alone (an unmounted drive looks the same). The admin can confirm one is empty.
   */
  emptyLibraries?: EmptyLibrary[]
}

export interface EmptyLibrary {
  id: string
  name: string
  root: string
  /** Files on record. */
  files: number
}

export interface LibraryFolder {
  id: string
  name: string
  kind: 'series' | 'movies' | string
  root: string
  animeMode?: boolean
  series?: number
  movies?: number
  files?: number
  reachable?: boolean
}

export interface BrowseDir {
  name: string
  path: string
  videos?: number
  /** Audio files in it, counted the same way (absent on older servers). */
  audio?: number
  /** Manga volumes in it, counted the same way. */
  comics?: number
  /** Why a scan leaves this folder alone (download folder, extras...); empty when it doesn't. */
  skip?: string
}

export interface BrowseResponse {
  path: string
  parent?: string | null
  dirs: BrowseDir[]
  roots?: BrowseDir[]
}

export interface IdentifyCandidate {
  id: string | number
  title: string
  year?: number
  overview?: string
  poster?: string
  type?: string
}

export interface ArrConfig {
  url: string
  apiKey: string
  rootFolder?: string
  qualityProfileId?: number | null
  animeRootFolder?: string
  animeQualityProfileId?: number | null
  /** Sonarr only: older anime (first aired before 2010, ended). Empty means the anime profile. */
  oldAnimeQualityProfileId?: number | null
  /** Sonarr only: the series type anime is added with. Empty means standard. */
  animeSeriesType?: '' | 'standard' | 'anime'
  tags?: number[]
  animeTags?: number[]
  seasonFolders?: boolean
  minimumAvailability?: string
  searchOnAdd?: boolean
  externalUrl?: string
}

export interface ArrSettings {
  sonarr: ArrConfig
  radarr: ArrConfig
  requestsEnabled?: { tv: boolean; movie: boolean }
}

export interface ArrTest {
  version?: string
  appName?: string
  supported?: boolean
  note?: string
  error?: string
  rootFolders?: { path: string; freeSpace?: number; roxy?: string; roxyMatch?: 'yes' | 'maybe' | '' }[]
  qualityProfiles?: { id: number; name: string }[]
  tags?: { id: number; label: string }[]
}

/** What a converted track is sent as (GET /v1/sessions/active). */
export interface ActiveOutput {
  codec: string
  height?: number
  bitrateK?: number
  channels?: number
  /** What converts the video ("VAAPI (AMD / Intel on Linux)", "Software (CPU)"). */
  encoder?: string
  hardware?: boolean
}

/** One of the file's tracks as it plays; `to` is set when the server converts it. */
export interface ActiveTrack {
  codec: string
  width?: number
  height?: number
  bitDepth?: number
  range?: string
  channels?: number
  language?: string
  title?: string
  external?: boolean
  sdh?: boolean
  to?: ActiveOutput
}

/** `convert` is a song sent in another format than its file's (music only). */
export type PlayMethod = 'direct' | 'remux' | 'transcode' | 'convert' | ''

/** How a session's file reaches its device. */
export interface ActivePlay {
  /** '' = no stream request seen for the session (the server restarted mid-play). */
  method: PlayMethod
  reason?: string
  /** The server is answering a stream request for it right now. */
  sending: boolean
  container?: string
  bitrate?: number
  version?: string
  video?: ActiveTrack
  audio?: ActiveTrack
  /** The viewer's subtitle choice when the player has said: a track, or off. */
  subtitle?: ActiveTrack
  subtitlesOff?: boolean
}

/** One device playing one item, any login's (admin's "Now playing"). */
export interface ActiveSession {
  id: string
  /** What is playing: a film or an episode (`item`), a song (`track`), or an episode of a podcast or an audiobook (`listen`). A server from before songs were listed says nothing: video. */
  kind?: 'video' | 'music' | 'listen'
  state: 'playing' | 'paused'
  positionMs: number
  durationMs: number
  /** How long ago the position was reported; a playing session is that much further on. */
  ageMs: number
  startedAt: string
  item?: Item
  track?: MusicTrack
  listen?: ListenItem
  user: { id: string; name: string }
  /** `hasAvatar`: the profile has a picture to ask for (`avatarKey` changes with it). */
  profile: { id: string; name: string; hasAvatar?: boolean; avatarKey?: string }
  device: { name: string; client?: string; version?: string; network?: string }
  play: ActivePlay
}

export interface ActiveSessions {
  sessions: ActiveSession[]
  /** Transcodes being sent right now, and how many the server allows at once. */
  converting: number
  convertingMax: number
  encoder: string
}

/** One statement of the server's database, as the Database page shows it. */
export interface DatabaseStatement {
  /** Its text on one line, with ? where a value was bound. */
  text: string
  count: number
  errors: number
  totalMs: number
  meanMs: number
  maxMs: number
  /** Its runs by DatabaseInfo.bucketsMs, a last entry for everything slower. */
  hist: number[]
}

/** One thing a check of the database looked at (POST /v1/system/database/check). */
export interface DatabaseCheck {
  name: string
  ok: boolean
  /** It could not be asked of this database; `detail` says why. */
  skipped?: boolean
  /** What was found, or what is wrong. */
  detail: string
  ms: number
}

/** What a check of the database found. `deep`: every index was read against its table too. */
export interface DatabaseExamination {
  ok: boolean
  deep: boolean
  tookMs: number
  /** Whose database it is by its migrations: "" this build's, "newer" a later build's (or "older"). */
  build?: string
  checks: DatabaseCheck[]
}

/** What the server's database is doing (GET /v1/system/database, admins). */
export interface DatabaseInfo {
  /** Since when the figures count (ISO): the server's start. */
  since: string
  /** bytes: the database's size; freeBytes: of it unused; the two files on disk. */
  file: { bytes: number; freeBytes: number; fileBytes: number; logBytes: number }
  connections: { max: number; open: number; busy: number; waits: number; waitedMs: number }
  /**
   * The connections that only read, beside the one above (count 0: there are none).
   * logEmptied: times the write-ahead log was emptied on purpose, new reads held back
   * for lastPausedMs the last time.
   */
  readers?: {
    count: number
    open: number
    busy: number
    waits: number
    waitedMs: number
    logEmptied: number
    logEmptiedAt: string
    gaveUp: number
    lastLogBytes: number
    lastPausedMs: number
  }
  statements: number
  errors: number
  texts: number
  transactions: { count: number; totalMs: number; maxMs: number }
  /** When the query planner's statistics were last gathered in full (ISO); "" for never. */
  statistics: { gatheredAt: string }
  /** Statements run again are prepared once and kept: how many, and how often one was reused. */
  prepared?: { on: boolean; kept: number; prepared: number; reused: number; evicted: number; failed?: number }
  /** From how long a statement counts as slow. */
  slowFromMs: number
  bucketsMs: number[]
  /** By the time they took in all. */
  top: DatabaseStatement[]
  /** By their slowest run. */
  slowest: DatabaseStatement[]
}

export interface TranscodingSettings {
  hwAccel: string
  encoder?: string
  options: { id: string; label: string; available: boolean }[]
  /** How the fence around ffmpeg stands (absent from a server that has none to report). */
  fence?: FenceState
}

/** The fence that keeps ffmpeg to the media folders and the server's cache. */
export interface FenceState {
  /** require | auto | off (ROXY_FFMPEG_FENCE). */
  policy: string
  up: boolean
  /** The kernel's Landlock version, when it is up. */
  landlock?: number
  /** The system-call layer is on as well (network and other processes, on any kernel). */
  syscalls: boolean
  /** Why it is not up. */
  why?: string
  /** GPU encoders of this machine that work outside the fence and not inside it. */
  blocksHardware: string[]
}

/** The server's other addresses (GET/PUT /v1/settings/addresses). */
export interface AddressSettings {
  /** ROXY_ADVERTISE_URL: the home address the apps are told first; '' when not set. */
  advertised: string
  addresses: string[]
  /** ROXY_OTHER_URLS sets them: shown, not editable here. */
  fromEnvironment: boolean
  /** After a save: what asking each address "are you this server?" came to. */
  checks?: { address: string; state: 'ok' | 'other' | 'notRoxy' | 'unreachable' }[]
}

export interface ApiKeyRow {
  id: string
  name: string
  createdAt?: string
}

export interface WebhookEvent {
  id?: string
  source: string
  eventType: string
  title?: string
  result?: string
  at?: string
  receivedAt?: string
}

export interface AvatarCharacter {
  name: string
  series?: string
  image: string
}
