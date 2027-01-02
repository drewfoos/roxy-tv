// For tests only.
// A stand-in for the server's podcasts and audiobooks: it has the items a test puts in it,
// takes places down and says what it was asked.
import { vi } from 'vitest'
import type { ListenChoices, ListenFound, ListenHome, ListenItem, ListenItemPage, ListenShow } from '../api/listen'
import { session } from '../api/session'

export const SESSION = { token: 't', userId: 'u', userName: 'alice', isAdmin: true, profileId: 'p', profileName: 'Alice', profileHasAvatar: false, profileAvatarKey: '' }

export const MIN = 60_000

/** An episode of ten minutes with three chapters, in one file. */
export const episode = (id: string, over: Partial<ListenItemPage> = {}): ListenItemPage => ({
  id,
  kind: 'episode',
  title: 'Episode ' + id,
  showId: 's1',
  showTitle: 'A Show',
  publishedAt: '2026-12-20T08:00:00Z',
  lengthMs: 10 * MIN,
  measured: true,
  notes: [],
  files: [{ id: 'f-' + id, startMs: 0, lengthMs: 10 * MIN, size: 1 }],
  chapters: [
    { title: 'One', startMs: 0 },
    { title: 'Two', startMs: 3 * MIN },
    { title: 'Three', startMs: 6 * MIN },
  ],
  choices: {},
  ...over,
})

/** A book of three files of five minutes, a chapter each. */
export const book = (id: string, over: Partial<ListenItemPage> = {}): ListenItemPage =>
  episode(id, {
    kind: 'book',
    title: 'Book ' + id,
    showId: undefined,
    showTitle: undefined,
    author: 'A Writer',
    lengthMs: 15 * MIN,
    files: [0, 1, 2].map((n) => ({ id: `f-${id}-${n}`, startMs: n * 5 * MIN, lengthMs: 5 * MIN, size: 1 })),
    chapters: [0, 1, 2].map((n) => ({ title: 'Chapter ' + (n + 1), startMs: n * 5 * MIN })),
    ...over,
  })

export interface Asked {
  method: string
  url: string
  body?: Record<string, unknown>
}

export class FakeServer {
  items = new Map<string, ListenItemPage>()
  home: ListenHome = { continue: [], next: [], new: [], shows: [], books: [] }
  shows = new Map<string, ListenShow>()
  episodes: ListenItem[] = []
  choices: ListenChoices = {}
  /** What was chosen for a show or a book since, by its id. */
  chosen = new Map<string, ListenChoices>()
  found: ListenFound = { shows: [], books: [] }
  /** What the file that is brought in lists. */
  list: { title: string; url: string }[] = []
  asked: Asked[] = []
  /** Which profile each of them named, in the same order. */
  askedAs: (string | undefined)[] = []
  /** No answer to anything. */
  away = false
  /** What a path answers instead: a status with the server's words. */
  refuse = new Map<string, { status: number; message: string }>()
  /** Held: an answer waits until it is let go. */
  hold = new Map<string, Promise<void>>()

  constructor(...items: ListenItemPage[]) {
    for (const i of items) this.items.set(i.id, i)
    vi.stubGlobal('fetch', vi.fn((url: string, init?: RequestInit) => this.answer(String(url), init)))
    session.set(SESSION)
  }

  /** The places it was told, the oldest first. */
  places = () => this.asked.filter((a) => a.method === 'PUT' && a.url.endsWith('/place')).map((a) => a.body as { positionMs: number; state: string; finished?: boolean; ofMs?: number; agoMs?: number })
  /** What it was told by this method, each with the profile it was told for. */
  told = (method: string) => this.asked.flatMap((a, i) => (a.method === method ? [{ url: a.url, body: a.body, profile: this.askedAs[i] }] : []))
  count = (method: string, part: string) => this.asked.filter((a) => a.method === method && a.url.includes(part)).length

  private async answer(url: string, init?: RequestInit) {
    const method = init?.method ?? 'GET'
    const path = url.replace(/\?.*$/, '')
    if (url !== '/healthz') {
      this.asked.push({ method, url, body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined })
      this.askedAs.push((init?.headers as Record<string, string> | undefined)?.['X-Roxy-Profile'])
    }
    if (this.away) throw new TypeError('Failed to fetch')
    const wait = this.hold.get(method + ' ' + path)
    if (wait) await wait
    const no = this.refuse.get(method + ' ' + path)
    if (no) return reply(no.status, { error: { code: 'no', message: no.message } })
    if (path === '/v1/music') return reply(200, { counts: { tracks: 0, albums: 0, artists: 0 }, scanning: false })
    if (path === '/v1/manga') return reply(200, { continue: [], series: [] })
    if (path === '/healthz') return reply(200, { status: 'ok' })
    if (path === '/v1/listen') return reply(200, this.home)
    if (path === '/v1/listen/next') {
      const ids = (init?.body ? JSON.parse(String(init.body)) : {}) as { ids?: string[]; id?: string; first?: boolean }
      const of = (id: string) => this.home.next.find((x) => x.id === id) ?? (this.items.get(id) as ListenItem)
      if (ids.ids) this.home.next = ids.ids.map(of)
      else if (ids.id) this.home.next = ids.first ? [of(ids.id), ...this.home.next.filter((x) => x.id !== ids.id)] : [...this.home.next, of(ids.id)]
      return reply(200, { next: this.home.next })
    }
    const out = /^\/v1\/listen\/next\/(.+)$/.exec(path)
    if (out) {
      this.home.next = this.home.next.filter((x) => x.id !== out[1])
      return reply(200, { next: this.home.next })
    }
    const at = /^\/v1\/listen\/items\/([^/]+)(\/place)?$/.exec(path)
    if (at) {
      const item = this.items.get(at[1])
      if (!item) return reply(404, { error: { code: 'not_found', message: "It isn't here any more." } })
      if (!at[2]) return reply(200, { ...item, choices: { ...item.choices, ...this.chosen.get(item.showId ?? item.id) } })
      if (method === 'DELETE') {
        this.items.set(item.id, { ...item, place: undefined })
        return reply(204, null)
      }
      const b = JSON.parse(String(init?.body)) as { positionMs: number; finished?: boolean; ofMs?: number; agoMs?: number }
      const place = { positionMs: b.positionMs, ofMs: b.ofMs, finished: b.finished, heardAt: new Date(Date.now() - (b.agoMs ?? 0)).toISOString() }
      this.items.set(item.id, { ...item, place })
      return reply(200, place)
    }
    if (path === '/v1/listen/find') return reply(200, this.found)
    if (path === '/v1/listen/import') return reply(200, { shows: this.list })
    if (path === '/v1/listen/shows') return reply(200, { id: 'new' })
    if (path === '/v1/listen/books' && method === 'POST') return reply(200, { id: 'k' })
    if (path.startsWith('/v1/listen/choices/')) {
      const about = path.slice('/v1/listen/choices/'.length)
      this.chosen.set(about, { ...this.chosen.get(about), ...(JSON.parse(String(init?.body)) as ListenChoices) })
      return reply(200, (this.choices = { ...this.choices, ...(JSON.parse(String(init?.body)) as ListenChoices) }))
    }
    const s = /^\/v1\/listen\/shows\/([^/]+)(\/\w+)?$/.exec(path)
    const show = s && this.shows.get(s[1])
    if (s && !show) return reply(404, { error: { code: 'not_found', message: "This podcast isn't here." } })
    if (s && show) {
      if (s[2] === '/follow') {
        this.shows.set(show.id, { ...show, following: method === 'PUT' })
        return reply(204, null)
      }
      if (s[2] === '/refresh') return reply(200, { show })
      if (s[2] === '/episodes') {
        const q = new URLSearchParams(url.split('?')[1])
        const at = Number(q.get('offset') ?? 0)
        const all = this.episodes.filter((e) => (!q.get('unfinished') || !e.place?.finished) && e.title.toLowerCase().includes((q.get('q') ?? '').toLowerCase()))
        if (q.get('order') === 'oldest') all.reverse()
        return reply(200, { episodes: all.slice(at, at + Number(q.get('limit') ?? 50)), total: all.length })
      }
      return reply(200, { show, about: [], choices: this.choices })
    }
    return reply(200, {})
  }
}

function reply(status: number, body: unknown) {
  const text = body == null ? '' : JSON.stringify(body)
  return { ok: status < 400, status, headers: new Headers({ 'content-type': 'application/json' }), json: async () => JSON.parse(text) as unknown, text: async () => text }
}
