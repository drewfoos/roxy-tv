// Manga: /v1/manga (docs/api/manga.md). A series has one or more editions, an edition its
// volumes; how far a profile is in a volume, and how it reads a series, are the profile's.
import { call } from './client'
import { serverWidth } from './imageWidths'

export interface MangaPerson {
  name: string
  role?: string
}

export interface MangaSeries {
  id: string
  title: string
  otherTitle?: string
  year?: number
  status?: string
  score?: number
  genres: string[]
  authors: MangaPerson[]
  overview?: string
  color?: string
  cover?: string
  banner?: string
  anilistId?: number
  addedAt: string
  volumes: number
  read: number
  favorite: boolean
  readAt?: string
}

export interface MangaProgress {
  page: number
  finished: boolean
  readAt: string
}

export interface MangaVolume {
  id: string
  editionId: string
  name: string
  title?: string
  unit?: 'volume' | 'chapter'
  number?: number
  numberEnd?: number
  chapterFrom?: number
  chapterTo?: number
  pages: number
  strip: boolean
  cover?: string
  addedAt: string
  progress?: MangaProgress
}

export interface MangaEdition {
  id: string
  name: string
  kind: 'main' | 'other' | 'extra'
  volumes: MangaVolume[]
  backs?: string[]
}

export type MangaMode = 'single' | 'double' | 'strip'
export type MangaDirection = 'rtl' | 'ltr'

/** How the profile reads a series; '' where it has chosen nothing. */
export interface MangaChoices {
  mode: MangaMode | ''
  direction: MangaDirection | ''
  shifted: boolean
  editionId: string
  favorite: boolean
}

export interface MangaContinue {
  series: MangaSeries
  volume: MangaVolume
  /** Not begun: the one before it was finished. */
  next: boolean
}

export interface MangaHome {
  continue: MangaContinue[]
  series: MangaSeries[]
}

export interface MangaRun {
  id: string
  title: string
  volumes: MangaVolume[]
  /** The sheets with their backs, 40 books on each. */
  backs?: string[]
}

export interface MangaSeriesPage {
  series: MangaSeries
  editions: MangaEdition[]
  choices: MangaChoices
  continue?: { volume: MangaVolume; next: boolean }
  anime: { id: string; type: 'series' | 'movie'; title: string }[]
}

export interface MangaChapter {
  page: number
  name: string
  title?: string
}

/** Width and height of a page; 0, 0 where the server could not tell. */
export type PageSize = [number, number]

export interface MangaVolumePage {
  series: MangaSeries
  volume: MangaVolume
  edition: { id: string; name: string; kind: MangaEdition['kind']; of: number }
  pages: PageSize[]
  chapters: MangaChapter[]
  choices: MangaChoices
  /** Names the file as it is: in a page's address, so what the address shows never changes. */
  version: string
  previous?: MangaVolume
  next?: MangaVolume
}

export interface MangaFolder {
  id: number
  name: string
  root: string
  reachable: boolean
  volumes: number
}

export interface MangaScan {
  scanning: boolean
  done: number
  total: number
  error?: string
  folders: { folderId: number; files: number; added: number; updated: number; moved: number; missing: number; failed: number; leftAlone?: string; problems?: string[] }[]
}

const at = (kind: 'series' | 'volumes', id: string) => `/v1/manga/${kind}/${encodeURIComponent(id)}`

export const manga = {
  home: () => call.get<MangaHome>('/v1/manga'),
  shelf: () => call.get<{ series: MangaRun[] }>('/v1/manga/shelf'),
  series: (id: string) => call.get<MangaSeriesPage>(at('series', id)),
  volume: (id: string) => call.get<MangaVolumePage>(at('volumes', id)),
  choose: (id: string, change: Partial<MangaChoices>) => call.patch<MangaChoices>(at('series', id) + '/choices', change),
  progress: (id: string, page: number, readAt: Date, profile?: string) => call.putLast<{ saved: boolean }>(at('volumes', id) + '/progress', { page, readAt: readAt.toISOString() }, profile),
  mark: (volumes: string[], read: boolean) => call.post<void>('/v1/manga/read', { volumes, read }),

  /** A page's address (n from 0). With a width, a small copy of it. */
  pageUrl: (id: string, n: number, version: string, widthPx?: number) => `${at('volumes', id)}/pages/${n}?v=${encodeURIComponent(version)}${widthPx ? '&w=' + serverWidth(widthPx) : ''}`,
  /** A cover's or a banner's address, or null when there is none. */
  artUrl: (hash: string | undefined, widthPx?: number): string | null => {
    if (!hash || !/^[0-9A-Za-z_-]{1,128}$/.test(hash)) return null
    return '/v1/manga/art/' + hash + (widthPx && widthPx > 0 ? '?w=' + serverWidth(Math.round(widthPx)) : '')
  },

  /** A sheet of books' backs, at one or two pixels for each CSS pixel. */
  backsUrl: (name: string, sharp: boolean) => `/v1/manga/backs/${encodeURIComponent(name)}?x=${sharp ? 2 : 1}`,

  // ---- folders (admin) ----
  folders: () => call.get<{ folders: MangaFolder[]; scan: MangaScan }>('/v1/manga/folders'),
  addFolder: (path: string, name: string) => call.post<MangaFolder>('/v1/manga/folders', { path, name }),
  removeFolder: (id: number) => call.del<void>('/v1/manga/folders/' + id),
  scan: () => call.post<void>('/v1/manga/scan'),
}
