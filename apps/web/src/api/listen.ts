// Podcasts and audiobooks: /v1/listen (docs/api/listen.md). An episode and a book are one
// kind of thing here, an item: each has one place, kept by the profile in milliseconds.
import { call, errorOfAnswer, signedFetch } from './client'
import { serverWidth } from './imageWidths'

export interface ListenPlace {
  positionMs: number
  ofMs?: number
  finished?: boolean
  heardAt: string
}

export interface ListenItem {
  id: string
  kind: 'episode' | 'book'
  title: string
  showId?: string
  showTitle?: string
  author?: string
  reader?: string
  series?: string
  seriesPart?: string
  year?: number
  language?: string
  image?: string
  publishedAt?: string
  addedAt?: string
  season?: number
  number?: string
  part?: 'trailer' | 'bonus'
  /** The file's own once `measured`; what the podcast says of it before that. */
  lengthMs?: number
  measured?: boolean
  place?: ListenPlace
}

export interface ListenSpan {
  text: string
  href?: string
  /** A time written in the notes ("12:34"). */
  atMs?: number
  bold?: boolean
}

export interface ListenBlock {
  kind: 'p' | 'h' | 'li'
  spans: ListenSpan[]
}

/** How a profile hears a show or a book; what it has not chosen is left out. */
export interface ListenChoices {
  speed?: number
  skipStartMs?: number
  skipEndMs?: number
  oldestFirst?: boolean
}

export interface ListenFile {
  id: string
  startMs: number
  lengthMs?: number
  type?: string
  size?: number
}

export interface ListenChapter {
  startMs: number
  title: string
}

export interface ListenItemPage extends ListenItem {
  link?: string
  /** A book that was taken in from the free ones, and can be taken out again. */
  free?: boolean
  files: ListenFile[]
  chapters: ListenChapter[]
  notes: ListenBlock[]
  choices: ListenChoices
}

export type ListenTrouble = 'gone' | 'missing' | 'locked' | 'no_feed' | 'too_large' | 'away'

export interface ListenShow {
  id: string
  title: string
  author?: string
  link?: string
  language?: string
  image?: string
  serial?: boolean
  episodes: number
  latestAt?: string
  following: boolean
  new?: number
  trouble?: ListenTrouble
  readAt?: string
}

export interface ListenHome {
  continue: ListenItem[]
  next: ListenItem[]
  new: ListenItem[]
  shows: ListenShow[]
  books: ListenItem[]
}

export interface FoundShow {
  title: string
  author?: string
  image?: string
  genre?: string
  episodes?: number
  latestAt?: string
  feed: string
  showId?: string
}

export interface FoundBook {
  title: string
  author?: string
  image?: string
  lengthMs?: number
  language?: string
  ref: string
  bookId?: string
}

export interface ListenFound {
  shows: FoundShow[]
  books: FoundBook[]
  /** The place asked did not answer: why, in words. */
  showsError?: string
  booksError?: string
}

export interface ListenFolder {
  id: number
  name: string
  root: string
  reachable: boolean
  books: number
}

/** What the reading of the folders does, or did last. */
export interface ListenScan {
  scanning: boolean
  done: number
  total: number
  finishedAt?: string
  error?: string
  folders: { folderId: number; files: number; added: number; updated: number; moved: number; missing: number; failed: number; leftAlone?: string; problems?: string[] }[]
}

export interface EpisodesAsked {
  offset?: number
  limit?: number
  q?: string
  order?: 'oldest' | 'newest'
  unfinished?: boolean
}

const id = encodeURIComponent

export const listen = {
  home: () => call.get<ListenHome>('/v1/listen'),
  find: (q = '') => call.get<ListenFound>('/v1/listen/find' + call.q({ q })),
  addShow: (url: string, follow = true) => call.post<{ id: string }>('/v1/listen/shows', { url, follow }),
  show: (show: string) => call.get<{ show: ListenShow; about: ListenBlock[]; choices: ListenChoices }>('/v1/listen/shows/' + id(show)),
  episodes: (show: string, a: EpisodesAsked) =>
    call.get<{ episodes: ListenItem[]; total: number }>(`/v1/listen/shows/${id(show)}/episodes` + call.q({ offset: a.offset || undefined, limit: a.limit, q: a.q, order: a.order, unfinished: a.unfinished })),
  /** Its feed is read anew when that was a while ago; `now`: whenever that was. */
  refresh: (show: string, now = false) => call.post<{ show: ListenShow }>(`/v1/listen/shows/${id(show)}/refresh${now ? '?now=1' : ''}`),
  follow: (show: string, on: boolean) => (on ? call.put<void>(`/v1/listen/shows/${id(show)}/follow`) : call.del<void>(`/v1/listen/shows/${id(show)}/follow`)),
  addBook: (ref: string) => call.post<{ id: string }>('/v1/listen/books', { ref }),
  removeBook: (book: string) => call.del<void>('/v1/listen/books/' + id(book)),
  item: (item: string) => call.get<ListenItemPage>('/v1/listen/items/' + id(item)),
  /** `last`: said as the page closes, so it must outlive it. */
  place: (item: string, p: { positionMs: number; ofMs?: number; finished?: boolean; agoMs?: number; state?: 'playing' | 'paused' | 'stopped' }, last = false, profile?: string) =>
    (last ? call.putLast : call.put)<ListenPlace>(`/v1/listen/items/${id(item)}/place`, p, profile),
  forget: (item: string) => call.del<void>(`/v1/listen/items/${id(item)}/place`),
  setNext: (ids: string[]) => call.put<{ next: ListenItem[] }>('/v1/listen/next', { ids }),
  addNext: (item: string, first = false) => call.post<{ next: ListenItem[] }>('/v1/listen/next', { id: item, first }),
  removeNext: (item: string) => call.del<{ next: ListenItem[] }>('/v1/listen/next/' + id(item)),
  choose: (about: string, c: ListenChoices, last = false, profile?: string) => (last ? call.patchLast : call.patch)<ListenChoices>('/v1/listen/choices/' + id(about), c, profile),
  readList: (file: Blob) => call.post<{ shows: { title: string; url: string }[] }>('/v1/listen/import', file),
  folders: () => call.get<{ folders: ListenFolder[]; scan: ListenScan }>('/v1/listen/folders'),
  addFolder: (path: string) => call.post<ListenFolder>('/v1/listen/folders', { path }),
  removeFolder: (folder: number) => call.del<void>('/v1/listen/folders/' + folder),
  scan: () => call.post<ListenScan>('/v1/listen/scan'),

  fileUrl: (file: string) => '/v1/listen/files/' + id(file),
  downloadUrl: (file: string) => `/v1/listen/files/${id(file)}?download=1`,
  exportUrl: () => '/v1/listen/export',
  /** A cover at the server's width for the box it is drawn in; one from a search is an address of its own. */
  artUrl: (key: string | undefined, widthPx?: number): string | null => {
    if (!key) return null
    return '/v1/listen/art/' + id(key) + (widthPx ? '?w=' + serverWidth(widthPx) : '')
  },
  /**
   * Why a file would not play, in the server's words: an <audio> only says that it did not.
   * null when the server would hand it over now.
   */
  whyNot: async (file: string): Promise<Error | null> => {
    const r = await signedFetch(listen.fileUrl(file), 'HEAD')
    if (r.ok) return null
    return errorOfAnswer(r.status, r.headers, null)
  },
}
