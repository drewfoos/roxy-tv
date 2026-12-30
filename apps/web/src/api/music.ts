// Music: /v1/music (docs/api/music.md). Songs are read from the music folders by their
// tags; an album is listed once two of its songs are there; plays and favourites belong
// to the profile.
import { call } from './client'
import { serverWidth } from './imageWidths'

// Read from the client when a call is made, not when this file loads: a test that stands
// in for the client need not know about music to load a page that links to it.
let ticks = 0
/**
 * A count that grows with every question put to the server and every answer taken note
 * of: which of two words about the same thing is the later one.
 */
export const tick = () => ++ticks

type RowsSeen = (asked: number, kind: FavoriteKind, rows: { id: string; favorite: boolean }[]) => void
const rowsSeen = new Set<RowsSeen>()
/**
 * Told of the songs, albums and artists in every answer read from the server, and of
 * when the answer was asked for (`tick`). For what holds a word of its own about some of
 * them (a favourite just pressed) and must know when the server's word is the later.
 */
export function onRowsSeen(l: RowsSeen) {
  rowsSeen.add(l)
  return () => {
    rowsSeen.delete(l)
  }
}

/** Where an answer keeps rows of which kind. */
const ROWS: Record<string, FavoriteKind> = { tracks: 'track', track: 'track', recentlyPlayed: 'track', mostPlayed: 'track', albums: 'album', album: 'album', artists: 'artist', artist: 'artist' }

function tell(asked: number, answer: unknown, depth = 0) {
  if (!answer || typeof answer !== 'object' || depth > 2) return
  for (const [key, value] of Object.entries(answer)) {
    if (!value || typeof value !== 'object') continue
    const kind = ROWS[key]
    const list = Array.isArray(value) ? value : [value]
    if (kind) {
      const rows = list.filter((r) => r && typeof r.id === 'string' && typeof r.favorite === 'boolean')
      if (rows.length) rowsSeen.forEach((l) => l(asked, kind, rows))
    } else if (key === 'recentlyAdded') {
      list.forEach((entry) => tell(asked, entry, depth + 1)) // each an album or a song
    }
  }
}

const get = <T>(path: string) => {
  if (!rowsSeen.size) return call.get<T>(path)
  const asked = tick()
  return call.get<T>(path).then((answer) => {
    tell(asked, answer)
    return answer
  })
}
const post = <T>(path: string, body?: unknown) => call.post<T>(path, body)
const del = <T>(path: string) => call.del<T>(path)
const q = (params: Record<string, string | number | boolean | undefined>) => call.q(params)

export interface ArtistRef {
  id: string
  name: string
}

export interface MusicTrack {
  id: string
  title: string
  /** The artist as the file is tagged ("A feat. B"). */
  artist: string
  artistId: string
  /** Everyone credited, the main artist first. */
  artists?: ArtistRef[]
  albumId?: string
  album?: string
  albumArtist?: string
  disc?: number
  track?: number
  year?: number
  /** The genres the file's tag names, as it spells them. */
  genres?: string[]
  durationMs: number
  container: string
  codec: string
  /** Bits per second. */
  bitrate?: number
  sampleRate?: number
  bitDepth?: number
  channels?: number
  lossless: boolean
  size: number
  /** The picture to show (the file's own, else its album's): a hash for artUrl. */
  art?: string
  /** Where lyrics come from ("lrc", "txt", "embedded"); absent when there are none. */
  lyrics?: string
  gainTrack?: number
  gainAlbum?: number
  /** The peak (dBFS) the file is tagged with beside each gain; absent when it tags none. */
  gainTrackPeak?: number
  gainAlbumPeak?: number
  /** Measured by the server: the song's loudness (LUFS) and true peak (dBTP), and those of its album measured as one. */
  loudness?: number
  peak?: number
  albumLoudness?: number
  albumPeak?: number
  /**
   * How long the song really is, in milliseconds: what the server got out of the file
   * when it measured it. `durationMs` is what the file states of itself, and a file can
   * state anything. Absent until the file as it is has been measured.
   */
  measuredMs?: number
  favorite: boolean
  playCount: number
  lastPlayedAt?: string
  addedAt: string
}

export interface MusicAlbum {
  id: string
  title: string
  artistId: string
  artist: string
  year?: number
  art?: string
  trackCount: number
  durationMs: number
  addedAt: string
  favorite: boolean
  /** Its songs' genres, the one most of them have first. */
  genres?: string[]
  /** The profile's listens to its songs, and the last of them. */
  playCount?: number
  lastPlayedAt?: string
}

export interface MusicArtist {
  id: string
  name: string
  art?: string
  trackCount: number
  albumCount: number
  favorite: boolean
  /** The profile's listens to the songs the artist is credited on, and the last of them. */
  playCount?: number
  lastPlayedAt?: string
}

/** A genre the library's songs name ("Hip-Hop" and "hip-hop" are one). */
export interface MusicGenre {
  name: string
  trackCount: number
  /** Listed albums with a song of it. */
  albumCount: number
  /** A few of its songs' pictures (four at most), for a tile. */
  art?: string[]
}

/** A run of songs the server made for the profile: today's (another day it holds others). */
export interface MusicMix {
  id: string
  kind: 'repeat' | 'rewind' | 'unheard' | 'artist' | 'genre' | 'decade'
  name: string
  /** What is in it, in a line. */
  note: string
  trackCount: number
  art: string[]
}

export interface MusicCounts {
  tracks: number
  albums: number
  artists: number
}

/** One tile of "recently added": an album that came in, or a song that stands alone. */
export interface MusicEntry {
  album?: MusicAlbum
  track?: MusicTrack
}

export interface MusicHome {
  counts: MusicCounts
  scanning: boolean
  recentlyAdded?: MusicEntry[]
  recentlyPlayed?: MusicTrack[]
  mostPlayed?: MusicTrack[]
}

export interface LyricLine {
  /** When the line starts, in milliseconds (0 on every line of unsynced lyrics). */
  ms: number
  text: string
}

export interface Lyrics {
  source: string
  synced: boolean
  lines: LyricLine[]
  /** Not all of it is here: it was longer than is drawn (see boundedLyrics). */
  cut?: boolean
}

export interface MusicFolder {
  id: number
  name: string
  root: string
  reachable: boolean
  tracks: number
}

export interface MusicFolderResult {
  folderId: number
  name: string
  files: number
  added: number
  updated: number
  moved: number
  missing: number
  removed: number
  failed: number
  leftAlone?: string
  problems?: string[]
}

export interface MusicPlaylist {
  id: string
  name: string
  trackCount: number
  durationMs: number
  /** The pictures of its first songs (up to four), for a cover. */
  art: string[]
  createdAt: string
  updatedAt: string
}

/** A song at a place in a playlist: the entry has its own id (a song can be in twice). */
export type PlaylistEntry = MusicTrack & { entryId: number }

export interface MusicScanStatus {
  scanning: boolean
  startedAt?: string
  finishedAt?: string
  done: number
  total: number
  folders?: MusicFolderResult[]
  error?: string
  /** How far the server is with measuring loudness. */
  loudness?: { measured: number; total: number; measuring: boolean }
}

export type TrackSort = 'title' | 'artist' | 'album' | 'added' | 'plays' | 'recent' | 'favorited' | 'duration' | 'year' | 'random'
export type AlbumSort = 'title' | 'added' | 'year' | 'artist' | 'plays' | 'recent' | 'duration' | 'tracks' | 'favorited' | 'random'
export type ArtistSort = 'name' | 'plays' | 'recent' | 'tracks' | 'albums' | 'favorited' | 'random'

/** Which way round a sort runs; left out, its own way (names from A, the newest and the most played first). */
export type SortDir = 'asc' | 'desc'

export interface TracksQuery {
  sort?: TrackSort
  dir?: SortDir
  /** For `sort: 'random'`: the same seed is the same order (the answer names the one it drew). */
  seed?: number
  q?: string
  artist?: string
  album?: string
  genre?: string
  yearFrom?: number
  yearTo?: number
  favorite?: boolean
  played?: boolean
  ids?: string
  limit?: number
  offset?: number
}

export interface AlbumsQuery {
  q?: string
  artist?: string
  genre?: string
  yearFrom?: number
  yearTo?: number
  sort?: AlbumSort
  dir?: SortDir
  seed?: number
  favorite?: boolean
  singles?: boolean
  limit?: number
  offset?: number
}

export interface ArtistsQuery {
  q?: string
  guests?: boolean
  genre?: string
  sort?: ArtistSort
  dir?: SortDir
  seed?: number
  favorite?: boolean
  limit?: number
  offset?: number
}

export type FavoriteKind = 'track' | 'album' | 'artist'

/** The most lines of a song's lyrics that are drawn, and the most text (the server's own limits). */
export const MAX_LYRIC_LINES = 5000
export const MAX_LYRIC_CHARS = 256 * 1024

/**
 * Lyrics no longer than a page can draw: every line is an element, and a song's words
 * are redrawn as it plays. The server bounds what it sends; this holds whatever answers
 * (an older server did not). `cut` says something was left out.
 */
export function boundedLyrics(l: Lyrics): Lyrics {
  const all = Array.isArray(l?.lines) ? l.lines : []
  const lines: Lyrics['lines'] = []
  let chars = 0
  for (const line of all) {
    if (lines.length >= MAX_LYRIC_LINES) break
    const text = typeof line?.text === 'string' ? line.text : ''
    if (chars + text.length > MAX_LYRIC_CHARS) break
    chars += text.length
    lines.push({ ms: Number.isFinite(line?.ms) ? line.ms : 0, text })
  }
  return lines.length === all.length ? { ...l, lines } : { ...l, lines, cut: true }
}

/** What a radio is made from: one song, one artist or one album. */
export type RadioOf = { track: string } | { artist: string } | { album: string }

/** How many songs a radio is asked for. */
export const RADIO_LENGTH = 50

/** How many rows a list is read at a time: the most the server gives one request. */
export const PAGE = 1000

/** How often a list read in pages is started over because the library changed under it. */
const RESTARTS = 2

/**
 * A whole list, read in pages. Each page says which state of the library it was read from
 * (`version` here: see `pageState`); when that moves between two pages a row may have been
 * skipped or have come twice, so the read starts over. A few times at most: a library
 * being read from disk keeps moving, and then the list as it came is better than none.
 */
export async function wholeList<T>(page: (offset: number, seed?: number) => Promise<{ rows: T[]; total: number; version?: number; seed?: number }>, key?: (row: T) => string): Promise<T[]> {
  for (let attempt = 0; ; attempt++) {
    const out: T[] = []
    // A row once: the last try takes the list as it comes, moved library or not, and a
    // row that slid from one page onto the next came twice (two rows of one key in a list).
    const seen = new Set<string>()
    let asked = 0
    let version: number | undefined
    // The order a random list was drawn in, named by the first page: asked for again
    // without it, every page was a page of another order.
    let seed: number | undefined
    let moved = false
    for (;;) {
      const r = await page(asked, seed)
      if (asked > 0 && attempt < RESTARTS && r.version !== version) {
        moved = true
        break
      }
      version = r.version
      seed ??= r.seed
      asked += r.rows.length
      for (const row of r.rows) {
        const k = key?.(row)
        if (k != null && seen.has(k)) continue
        if (k != null) seen.add(k)
        out.push(row)
      }
      if (!r.rows.length || asked >= r.total) return out
    }
    if (!moved) return out
  }
}

/**
 * What a page of a list is compared by: the server's count of what can change which rows a
 * list has and their order (`shape`). Its count of every change (`version`) also moves
 * with each song a measuring pass finishes, several a second for as long as a library is
 * being measured: compared between pages, every long list was read three times over while
 * that ran. (`version` from a server that says no `shape`.)
 */
export const pageState = (r: { version?: number; shape?: number }): number | undefined => r.shape ?? r.version

/**
 * This page's player, by a name of its own, and how many reports it has made. The server
 * takes a player's reports in the order they were made, and a stop as that player's
 * alone: the last report of a closing page can arrive after its "stopped" (the song was
 * back on the page of what is playing, for minutes), and with two tabs open one tab's
 * stop took the other's song off that page.
 */
const thisPlayer = Math.random().toString(36).slice(2, 12) + Date.now().toString(36)
let reports = 0

/** How many ids one request names (see tracksByIds). */
export const IDS_AT_ONCE = 150

/** What a profile's imported history came to (GET /v1/music/import). */
export interface ImportSummary {
  entries: number
  listens: number
  /** Songs of the library played too briefly to be listens. */
  short: number
  /** Songs of the library played on the main site, not counted (video off). */
  other: number
  /** Entries of the music service that are no song of the library. */
  missing: number
  /** Those songs, played most first. */
  misses: { title: string; artist: string; plays: number }[]
  /** Songs played on the main site count too. */
  video: boolean
  /** Entries came in after the last matching (an import stopped before it was counted). */
  pending: boolean
}

/** A profile's year in music (GET /v1/music/wrapped; the server's music.Wrapped). */
export interface Wrapped {
  year: number
  years: number[]
  listens: number
  minutes: number
  days: number
  songs: number
  artists: number
  notInLibrary: number
  topArtists: WrappedArtist[]
  topSongs: WrappedSong[]
  topAlbums: { title: string; artist: string; id: string; art?: string; plays: number }[]
  topGenres: { name: string; plays: number }[]
  missing: WrappedSong[]
  months: number[]
  weekdays: number[]
  hours: number[]
  newArtists: number
  newArtistsTop: WrappedArtist[]
  biggestDay?: { date: string; listens: number }
  streak?: { days: number; from: string; to: string }
  first?: { title: string; artist: string; at: string }
}
export interface WrappedArtist { name: string; id?: string; art?: string; plays: number; minutes: number; /** Their song of the library played most that year. */ song?: string }
export interface WrappedSong { title: string; artist: string; id?: string; art?: string; plays: number; minutes: number }

/** The most entries one request sends (the server's importPiece). */
export const IMPORT_PIECE = 5000

export const music = {
  home: () => get<MusicHome>('/v1/music'),
  tracks: (p: TracksQuery = {}) => get<{ total: number; tracks: MusicTrack[]; seed?: number; version?: number; shape?: number }>('/v1/music/tracks' + q({ ...p })),
  /**
   * The songs of these ids that are there (in no order of its own). Asked for a part at a
   * time: an id is 35 characters of an address, and five hundred of them were one address
   * of 17 KB, more than a proxy in front of the server may take (8 KB is a common limit).
   */
  tracksByIds: async (ids: string[]): Promise<MusicTrack[]> => {
    const parts: string[][] = []
    for (let i = 0; i < ids.length; i += IDS_AT_ONCE) parts.push(ids.slice(i, i + IDS_AT_ONCE))
    const found = await Promise.all(parts.map((part) => music.tracks({ ids: part.join(','), limit: IDS_AT_ONCE })))
    return found.flatMap((r) => r.tracks)
  },
  /** Every song a query finds, read in pages (see wholeList). */
  allTracks: (p: TracksQuery = {}) => wholeList(async (offset, seed) => { const r = await music.tracks({ ...p, ...(seed != null ? { seed } : {}), limit: PAGE, offset }); return { rows: r.tracks, total: r.total, version: pageState(r), seed: r.seed } }, (t) => t.id),
  track: (id: string) => {
    const asked = tick()
    return call.get<MusicTrack>('/v1/music/tracks/' + encodeURIComponent(id)).then((track) => {
      tell(asked, { track })
      return track
    })
  },
  artists: (p: ArtistsQuery = {}) => get<{ total: number; artists: MusicArtist[]; seed?: number; version?: number; shape?: number }>('/v1/music/artists' + q({ ...p })),
  allArtists: (p: ArtistsQuery = {}) => wholeList(async (offset, seed) => { const r = await music.artists({ ...p, ...(seed != null ? { seed } : {}), limit: PAGE, offset }); return { rows: r.artists, total: r.total, version: pageState(r), seed: r.seed } }, (a) => a.id),
  /** An artist's page. It comes with a page of songs at most: when it came full, the rest is read too. */
  artist: async (id: string) => {
    const r = await get<{ artist: MusicArtist; tracks: MusicTrack[]; albums: MusicAlbum[] }>('/v1/music/artists/' + encodeURIComponent(id))
    return r.tracks.length < PAGE ? r : { ...r, tracks: await music.allTracks({ artist: id, sort: 'plays' }) }
  },
  albums: (p: AlbumsQuery = {}) => get<{ total: number; albums: MusicAlbum[]; seed?: number; version?: number; shape?: number }>('/v1/music/albums' + q({ ...p })),
  allAlbums: (p: AlbumsQuery = {}) => wholeList(async (offset, seed) => { const r = await music.albums({ ...p, ...(seed != null ? { seed } : {}), limit: PAGE, offset }); return { rows: r.albums, total: r.total, version: pageState(r), seed: r.seed } }, (a) => a.id),
  /**
   * A run of songs that go with a song, an artist or an album, made by the server from the
   * library's own tags (a song's radio starts with that song). Another one each time it
   * is asked for.
   */
  radio: (of: RadioOf, limit = RADIO_LENGTH) => get<{ tracks: MusicTrack[]; seed: number }>('/v1/music/radio' + q({ ...of, limit })),
  /** Runs of songs made for the profile, the same ones all day. */
  mixes: () => get<{ mixes: MusicMix[] }>('/v1/music/mixes').then((r) => r.mixes ?? []),
  mix: (id: string) => get<{ mix: MusicMix; tracks: MusicTrack[] }>('/v1/music/mixes/' + encodeURIComponent(id)),
  /** Every genre the songs name, by name. */
  genres: () => get<{ genres: MusicGenre[] }>('/v1/music/genres').then((r) => r.genres),
  /** An album's page (with a page of songs at most; one that came full is read on). */
  album: async (id: string) => {
    const r = await get<{ album: MusicAlbum; tracks: MusicTrack[] }>('/v1/music/albums/' + encodeURIComponent(id))
    return r.tracks.length < PAGE ? r : { ...r, tracks: await music.allTracks({ album: id, sort: 'album' }) }
  },
  search: (query: string) => get<{ artists: MusicArtist[]; albums: MusicAlbum[]; tracks: MusicTrack[]; /** as it was read, when not as typed */ corrected?: string }>('/v1/music/search' + q({ q: query })),
  lyrics: async (id: string) => boundedLyrics(await get<Lyrics>('/v1/music/tracks/' + encodeURIComponent(id) + '/lyrics')),
  /** A song's shape: how loud it is from its start to its end, in a few hundred levels from 0 to 255. */
  waveform: (id: string) => get<{ levels: number[] }>('/v1/music/tracks/' + encodeURIComponent(id) + '/waveform').then((r) => r.levels),
  favorite: (kind: FavoriteKind, id: string, on: boolean) => (on ? post<void> : del<void>)(`/v1/music/favorites/${kind}/${encodeURIComponent(id)}`),
  /**
   * Counts one listen, counted by the player at `at` (Unix ms). Sent again after a lost
   * answer it is the same listen: the time names it.
   */
  /**
   * What this player is doing, for the owner's "Now playing" page (music/presence.ts).
   * `last`: sent as the page closes, so it may have to outlive the page.
   */
  playing: (trackId: string | null, state: 'playing' | 'paused' | 'stopped', positionMs = 0, last = false) =>
    (last && call.postLast ? call.postLast : call.post)<void>('/v1/music/playing', { ...(trackId ? { trackId, state, positionMs } : { state }), player: thisPlayer, seq: ++reports }),
  played: (id: string, at: number) => post<{ playCount: number; counted: boolean }>('/v1/music/tracks/' + encodeURIComponent(id) + '/played', { at }),
  /** The audio file itself, or (with a format) converted: the browser asks for it with its cookie. */
  streamUrl: (id: string, convert?: { format: string; bitrate?: number }) =>
    '/v1/music/tracks/' + encodeURIComponent(id) + '/stream' + (convert ? q({ format: convert.format, bitrate: convert.bitrate || undefined }) : ''),

  /**
   * Addresses that save instead of playing: a song as a file named for the song, an album
   * or a playlist as one ZIP of its songs as they are on the server. The browser goes
   * there itself (music/save.ts), with its cookie.
   */
  trackDownloadUrl: (id: string) => '/v1/music/tracks/' + encodeURIComponent(id) + '/download',
  albumDownloadUrl: (id: string) => '/v1/music/albums/' + encodeURIComponent(id) + '/download',
  playlistDownloadUrl: (id: string) => '/v1/music/playlists/' + encodeURIComponent(id) + '/download',

  // ---- playlists (the profile's own) ----
  playlists: () => get<{ playlists: MusicPlaylist[] }>('/v1/music/playlists'),
  playlist: (id: string) => get<{ playlist: MusicPlaylist; tracks: PlaylistEntry[] }>('/v1/music/playlists/' + encodeURIComponent(id)),
  createPlaylist: (name: string, trackIds: string[] = []) => post<MusicPlaylist>('/v1/music/playlists', { name, trackIds }),
  renamePlaylist: (id: string, name: string) => call.patch<MusicPlaylist>('/v1/music/playlists/' + encodeURIComponent(id), { name }),
  deletePlaylist: (id: string) => del<void>('/v1/music/playlists/' + encodeURIComponent(id)),
  addToPlaylist: (id: string, trackIds: string[]) => post<MusicPlaylist>('/v1/music/playlists/' + encodeURIComponent(id) + '/tracks', { trackIds }),
  removeFromPlaylist: (id: string, entryIds: number[]) => post<MusicPlaylist>('/v1/music/playlists/' + encodeURIComponent(id) + '/remove', { entryIds }),
  orderPlaylist: (id: string, entryIds: number[]) => call.put<MusicPlaylist>('/v1/music/playlists/' + encodeURIComponent(id) + '/order', { entryIds }),
  /** A cover's address, or null when there is no picture. Its content never changes. */
  artUrl: (hash: string | undefined, widthPx?: number): string | null => {
    // A picture's name is letters and digits (the server's is 40 of them). It goes into
    // addresses and into a style as it is, so anything else is no picture: a name with
    // a bracket and a comma in it would be two pictures in a style, one of them anywhere.
    if (!hash || !/^[0-9A-Za-z_-]{1,128}$/.test(hash)) return null
    return '/v1/music/art/' + hash + (widthPx && widthPx > 0 ? '?w=' + serverWidth(Math.round(widthPx)) : '')
  },

  // ---- a history brought in from elsewhere (the profile's own; music/takeout.ts) ----
  importState: () => get<ImportSummary>('/v1/music/import'),
  /** Entries of a Takeout's history file, as the file has them: at most IMPORT_PIECE. */
  importTakeout: (entries: unknown[]) => post<{ read: number; added: number; skipped: number }>('/v1/music/import/takeout', { entries }),
  /** Matches what was sent to the library; `video` (when given) is kept as the profile's choice. */
  importMatch: (video?: boolean) => post<ImportSummary & { added: number }>('/v1/music/import/match', video == null ? {} : { video }),
  importForget: () => del<{ listens: number }>('/v1/music/import'),
  /** The names the profile said its history gives artists of the library ("Lilas" for 幾田りら). */
  importAliases: () => get<{ aliases: { name: string; artist: string; gone?: boolean }[] }>('/v1/music/import/aliases').then((r) => r.aliases),
  /** What was taken for a song under another title or artist's name, played most first. */
  importMatches: () => get<{ matches: { title: string; artist: string; plays: number; track: { id: string; title: string; artist: string } }[] }>('/v1/music/import/matches').then((r) => r.matches),
  /** Says the history's name is that artist of the library ("" takes it back), and matches again. */
  setImportAlias: (name: string, artistId: string) => call.put<ImportSummary & { added: number }>('/v1/music/import/aliases', { name, artistId }),

  /** The profile's year in music (null: the current one), counted in the time zone tz ("America/Chicago"). */
  wrapped: (year: number | null, tz: string) => get<Wrapped>('/v1/music/wrapped' + q({ year: year ?? undefined, tz })),

  // ---- admin ----
  folders: () => get<{ folders: MusicFolder[]; scan: MusicScanStatus }>('/v1/music/folders'),
  addFolder: (path: string, name: string) => post<MusicFolder>('/v1/music/folders', { path, name }),
  removeFolder: (id: number) => del<void>('/v1/music/folders/' + id),
  scan: (force = false) => post<void>('/v1/music/scan', { force }),
}

/** "3:07", "1:02:45". */
export function clock(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000))
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  const ss = String(s).padStart(2, '0')
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`
}

/** "42 min", "1 hr 12 min": the length of an album or a queue. */
export function longDuration(ms: number): string {
  const min = Math.max(1, Math.round(ms / 60000))
  if (min < 60) return `${min} min`
  const h = Math.floor(min / 60)
  const rest = min % 60
  return rest ? `${h} hr ${rest} min` : `${h} hr`
}

const CODEC_NAMES: Record<string, string> = {
  mp3: 'MP3',
  flac: 'FLAC',
  alac: 'ALAC',
  aac: 'AAC',
  opus: 'Opus',
  vorbis: 'Vorbis',
  wavpack: 'WavPack',
  ape: 'APE',
  wmav2: 'WMA',
  wmalossless: 'WMA Lossless',
}

/** The codec as people write it ("FLAC", "MP3"; plain PCM is named by its container: "WAV"). */
export function codecName(t: Pick<MusicTrack, 'codec' | 'container'>): string {
  if (t.codec.startsWith('pcm_')) return t.container.toUpperCase()
  if (t.codec.startsWith('dsd_')) return 'DSD'
  // Its own entry only: "constructor" or "__proto__" as a codec's name finds what every object has.
  return Object.prototype.hasOwnProperty.call(CODEC_NAMES, t.codec) ? CODEC_NAMES[t.codec] : String(t.codec).toUpperCase()
}

/** kHz without a needless decimal: 44100 -> "44.1", 96000 -> "96". */
function kHz(rate: number): string {
  const k = rate / 1000
  return Number.isInteger(k) ? String(k) : k.toFixed(1)
}

/**
 * How a song is encoded, in the words on the player bar: "FLAC · 24-bit / 96 kHz" for
 * lossless (its resolution is what matters), "MP3 · 320 kbps" for the rest.
 */
export function qualityLabel(t: Pick<MusicTrack, 'codec' | 'container' | 'lossless' | 'bitDepth' | 'sampleRate' | 'bitrate'>): string {
  const name = codecName(t)
  if (t.lossless) {
    const parts: string[] = []
    if (t.bitDepth) parts.push(`${t.bitDepth}-bit`)
    if (t.sampleRate) parts.push(`${kHz(t.sampleRate)} kHz`)
    return parts.length ? `${name} · ${parts.join(' / ')}` : name
  }
  return t.bitrate ? `${name} · ${Math.round(t.bitrate / 1000)} kbps` : name
}

/** Higher than CD quality: more than 16 bits or more than 48 kHz, lossless. */
export function isHiRes(t: Pick<MusicTrack, 'lossless' | 'bitDepth' | 'sampleRate'>): boolean {
  return t.lossless && ((t.bitDepth ?? 0) > 16 || (t.sampleRate ?? 0) > 48000)
}

/** The short mark on a song's row: "Hi-Res", "Lossless", or nothing for ordinary files. */
export function qualityMark(t: Pick<MusicTrack, 'lossless' | 'bitDepth' | 'sampleRate'>): string {
  if (isHiRes(t)) return 'Hi-Res'
  return t.lossless ? 'Lossless' : ''
}
