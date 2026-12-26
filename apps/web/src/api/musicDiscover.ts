// Music Discover: /v1/music/discover (docs/api/music-discover.md). Songs, albums and
// artists the library does not have, suggested by a music source the server's owner set
// up, and the getting of one song at a time.
//
// A card is not a row of the library: it has no id of the library's and no heart, so
// these answers are read past the hearts' watch (api/music.ts, ROWS). A song that
// arrived carries the library's own song (`track`), which is a row like any other.
import { call } from './client'
import { serverWidth } from './imageWidths'
import type { MusicTrack } from './music'

export interface DiscoverNamed {
  name: string
  /** The source's name for the artist: absent when it has no page for them. */
  ref?: string
}

export type GetState = 'queued' | 'fetching' | 'later' | 'done' | 'failed' | 'found'

/** A profile's get of one song. */
export interface DiscoverGet {
  id: string
  ref: string
  /** Which song it is, whoever names it: a card's `key`. */
  key: string
  title: string
  artist: string
  album?: string
  seconds?: number
  art?: string
  state: GetState
  /** Fetching: how far, 0 to 1, where the source says. */
  progress?: number
  reason?: string
  /** Why it failed or waits, for a person. */
  message?: string
  /** Later: when the source tries again. */
  retryAt?: string
  trackId?: string
  /** Done or found: the library's song. */
  track?: MusicTrack
  createdAt: string
  updatedAt: string
}

export interface DiscoverCard {
  kind: 'song' | 'album' | 'artist'
  /** The source's name for it: what a get or a page is asked by. Opaque. */
  ref: string
  key: string
  /** An artist's name, on an artist's card. */
  title: string
  artists?: DiscoverNamed[]
  album?: { title: string; ref?: string }
  seconds?: number
  year?: number
  release?: 'album' | 'single' | 'ep'
  songs?: number
  /** The key of its picture, for artUrl. */
  art?: string
  /** A few words on why it is suggested. */
  why?: string
  /** On a page: the library has this album or artist. */
  inLibrary?: boolean
  get?: DiscoverGet
  /** The library's own song, when the song is in the library. */
  track?: MusicTrack
}

export interface DiscoverLimits {
  atOnce: number
  perDay: number
  underWay: number
  today: number
}

export interface DiscoverSource {
  name?: string
  /** Why the source gave nothing when it was last asked. */
  problem?: 'away' | 'key' | 'later'
  canGet: boolean
  canSearch: boolean
}

export interface DiscoverRow {
  key: string
  title: string
  items: DiscoverCard[]
}

export interface DiscoverPage {
  source: DiscoverSource
  /** Rows are being made now: asked again shortly. */
  making: boolean
  rows: DiscoverRow[]
  gets: DiscoverGet[]
  limits: DiscoverLimits
}

export interface DiscoverFound {
  songs: DiscoverCard[]
  albums: DiscoverCard[]
  artists: DiscoverCard[]
  /** The library's own songs among what the source found (an older server does not say). */
  here?: MusicTrack[]
  /** The source fetches songs: a song's card has a Get (on every page's answer). */
  canGet?: boolean
}

export interface DiscoverArtistPage {
  artist: DiscoverCard
  songs: DiscoverCard[]
  albums: DiscoverCard[]
  singles: DiscoverCard[]
  similar: DiscoverCard[]
  canGet?: boolean
}

export interface DiscoverAlbumPage {
  album: DiscoverCard
  songs: DiscoverCard[]
  canGet?: boolean
}

export interface DiscoverLikePage {
  song: DiscoverCard
  items: DiscoverCard[]
  canGet?: boolean
}

/** The source's settings as the admin reads them: the key masked. */
export interface MusicSourceSettings {
  url: string
  apiKey: string
  configured: boolean
  /** It has answered since it was set. */
  on: boolean
}

export interface MusicSourceAbout {
  name: string
  version: string
  protocol: number
  can: string[]
}

/** Still to end: the source has it waiting, is fetching it, or is holding back. */
export const underWay = (state: GetState | undefined): boolean => state === 'queued' || state === 'fetching' || state === 'later'

/** A name of the source's (a ref, a picture key): a few plain characters, or it is none. */
const REF = /^[0-9A-Za-z_~:=@+,-][0-9A-Za-z_.~:=@+,-]{0,199}$/
const part = (ref: string) => encodeURIComponent(ref)

const base = '/v1/music/discover'

export const discover = {
  rows: () => call.get<DiscoverPage>(base),
  search: (query: string) => call.get<DiscoverFound>(base + '/search' + call.q({ q: query })),
  artist: (ref: string) => call.get<DiscoverArtistPage>(base + '/artists/' + part(ref)),
  album: (ref: string) => call.get<DiscoverAlbumPage>(base + '/albums/' + part(ref)),
  /** "More like this" of a song that was shown. */
  similar: (ref: string) => call.get<DiscoverLikePage>(base + '/songs/' + part(ref) + '/similar'),
  gets: () => call.get<{ gets: DiscoverGet[]; limits: DiscoverLimits }>(base + '/gets'),
  /**
   * Asks for a song. What the card shows goes with its ref: the server uses it only when
   * it no longer remembers the card (it was started since the card was read).
   */
  get: (card: DiscoverCard) =>
    call.post<DiscoverGet>(base + '/gets', {
      ref: card.ref,
      title: card.title,
      artists: (card.artists ?? []).map((a) => a.name),
      album: card.album?.title,
      seconds: card.seconds,
      art: card.art,
    }),
  /** Takes a get off the list (one under way is given up). A song that arrived stays. */
  giveUp: (id: string) => call.del<void>(base + '/gets/' + part(id)),
  /** "Not interested" (undo: shown again). */
  hide: (card: Pick<DiscoverCard, 'kind' | 'title' | 'artists'>, undo = false) =>
    call.post<void>(base + '/hide', { kind: card.kind, title: card.title, artists: (card.artists ?? []).map((a) => a.name), undo: undo || undefined }),
  /**
   * A card's picture: the server's own copy, at the server's width at or above the one
   * asked for. Null when there is no picture, or its key is not a key.
   */
  artUrl: (key: string | undefined, widthPx?: number): string | null => {
    if (!key || !REF.test(key)) return null
    return base + '/art/' + part(key) + (widthPx && widthPx > 0 ? '?w=' + serverWidth(Math.round(widthPx)) : '')
  },

  // ---- the source's settings (admin) ----
  source: () => call.get<MusicSourceSettings>('/v1/settings/music-source'),
  saveSource: (url: string, apiKey: string) => call.put<MusicSourceSettings>('/v1/settings/music-source', { url, apiKey }),
  testSource: (url: string, apiKey: string) => call.post<MusicSourceAbout>('/v1/settings/music-source/test', { url, apiKey }),
}

/** The address of an artist's, an album's or a song's "more like this" page: the ref is a question, never a part of the path (it may hold a dot). */
export const discoverLink = (kind: 'artist' | 'album' | 'like', ref: string) => `/music/discover/${kind}?ref=${encodeURIComponent(ref)}`
