// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import type { DiscoverCard, DiscoverGet, DiscoverPage, GetState } from '../api/musicDiscover'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from '../music/fakeAudio'
import { GETS_POLL_MS, gets } from '../music/gets'
import { hides } from '../music/hidden'
import { musicPrefs } from '../music/prefs'
import { currentTrack, resetPlayerForTests } from '../music/player'
import { toast } from '../music/toast'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))

import { Music } from './Music'
import { MusicDiscoverAlbumPage, MusicDiscoverArtistPage, MusicDiscoverLikePage, NotInLibrary, ROWS_POLL_MS, SEARCH_WAIT_MS, SOURCE_SEARCH_FAILED } from './MusicDiscover'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '', musicDiscover: true }
const track = (id: string, title: string): MusicTrack => ({ id, title, artist: 'Zed', artistId: 'ar-zed', artists: [{ id: 'ar-zed', name: 'Zed' }], durationMs: 180000, container: 'opus', codec: 'opus', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '' })
const slug = (name: string) => name.toLowerCase().replace(/[^a-z0-9]+/g, '-')
const song = (title: string, over: Partial<DiscoverCard> = {}): DiscoverCard => ({
  kind: 'song',
  ref: 's-' + slug(title),
  key: 'k-' + slug(title),
  title,
  artists: [{ name: 'Zed', ref: 'a-zed' }],
  album: { title: 'Fruit', ref: 'b-fruit' },
  seconds: 180,
  art: 'p-' + slug(title),
  why: 'like Apple',
  ...over,
})
const albumCard = (title: string, over: Partial<DiscoverCard> = {}): DiscoverCard => ({ kind: 'album', ref: 'b-' + slug(title), key: 'ka-' + slug(title), title, artists: [{ name: 'Zed', ref: 'a-zed' }], year: 2026, release: 'single', art: 'p-' + slug(title), ...over })
const artistCard = (name: string, over: Partial<DiscoverCard> = {}): DiscoverCard => ({ kind: 'artist', ref: 'a-' + slug(name), key: 'kr-' + slug(name), title: name, art: 'p-' + slug(name), ...over })
const getOf = (card: DiscoverCard, state: GetState, over: Partial<DiscoverGet> = {}): DiscoverGet => ({ id: 'g-' + card.ref, ref: card.ref, key: card.key, title: card.title, artist: 'Zed', state, createdAt: '', updatedAt: state, ...over })

/** The stand-in server: what Discover answers, what it was asked, and what it refuses. */
let server: {
  page: DiscoverPage
  gets: DiscoverGet[]
  hidden: Set<string>
  found: unknown
  /** The library's own songs that fit a search, and how its words were read. */
  library: MusicTrack[]
  corrected?: string
  artist: unknown
  album: unknown
  like: unknown
  calls: { method: string; url: string; body?: unknown }[]
  refuse: (method: string, url: string) => { status: number; body: unknown } | null
  /** A change held back until let go (to look at the page while it is on its way). */
  hold: ((go: () => void) => void) | null
}
const cardsByRef = () => new Map(server.page.rows.flatMap((r) => r.items).map((c) => [c.ref, c]))
const limits = () => ({ atOnce: 3, perDay: 50, underWay: server.gets.filter((g) => ['queued', 'fetching', 'later'].includes(g.state)).length, today: server.gets.length })

function answer(method: string, url: string, body: unknown): { status: number; body: unknown } {
  const path = url.split('?')[0]
  const refused = server.refuse(method, url)
  if (refused) return refused
  if (path === '/v1/music') return { status: 200, body: { counts: { tracks: 5, albums: 1, artists: 3 }, scanning: false, recentlyAdded: [], recentlyPlayed: [], mostPlayed: [] } }
  if (path === '/v1/music/search') return { status: 200, body: { artists: [], albums: [], tracks: server.library, corrected: server.corrected } }
  if (path === '/v1/music/discover' && method === 'GET') {
    const rows = server.page.rows.map((r) => ({ ...r, items: r.items.filter((c) => !server.hidden.has(c.kind + ':' + c.title)) })).filter((r) => r.items.length)
    return { status: 200, body: { ...server.page, rows, gets: server.gets, limits: limits() } }
  }
  if (path === '/v1/music/discover/gets' && method === 'GET') return { status: 200, body: { gets: server.gets, limits: limits() } }
  if (path === '/v1/music/discover/gets' && method === 'POST') {
    const ref = (body as { ref: string }).ref
    const card = cardsByRef().get(ref) ?? song((body as { title: string }).title)
    const made = getOf(card, 'queued')
    server.gets = [made, ...server.gets.filter((g) => g.key !== made.key)]
    return { status: 202, body: made }
  }
  if (path.startsWith('/v1/music/discover/gets/') && method === 'DELETE') {
    server.gets = server.gets.filter((g) => !path.endsWith('/' + encodeURIComponent(g.id)))
    return { status: 204, body: null }
  }
  if (path === '/v1/music/discover/hide') {
    const b = body as { kind: string; title: string; undo?: boolean }
    if (b.undo) server.hidden.delete(b.kind + ':' + b.title)
    else server.hidden.add(b.kind + ':' + b.title)
    return { status: 204, body: null }
  }
  if (path === '/v1/music/discover/search') return { status: 200, body: server.found }
  if (path.startsWith('/v1/music/discover/artists/')) return { status: 200, body: server.artist }
  if (path.startsWith('/v1/music/discover/albums/')) return { status: 200, body: server.album }
  if (path.startsWith('/v1/music/discover/songs/')) return { status: 200, body: server.like }
  if (path === '/v1/music/playlists') return { status: 200, body: { playlists: [] } }
  if (path === '/v1/music/albums') return { status: 200, body: { albums: [], total: 0, version: 1 } }
  if (path === '/v1/music/artists') return { status: 200, body: { artists: [], total: 0, version: 1 } }
  return { status: 200, body: {} }
}

let host: HTMLDivElement
let root: Root
let where = ''
const $ = (sel: string) => document.body.querySelector<HTMLElement>(sel)
const $$ = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const button = (label: string) => $$('button').find((b) => b.getAttribute('aria-label') === label || b.textContent!.trim() === label) ?? null
const items = () => $$('.menu [role="menuitem"]').map((b) => b.textContent!.trim())
const item = (text: string) => $$('.menu [role="menuitem"]').find((b) => b.textContent!.trim() === text) ?? null
const click = (el: Element | null) =>
  act(async () => {
    expect(el, 'something to press').toBeTruthy()
    el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, clientX: 40, clientY: 40 }))
  })
const settle = async () => {
  for (let i = 0; i < 6; i++)
    await act(async () => {
      await new Promise((r) => setTimeout(r, 0))
    })
}
/** Waits for what is still being loaded (a page's script, an answer). */
const until = async (what: string, ok: () => boolean) => {
  for (let i = 0; i < 60 && !ok(); i++) await settle()
  expect(ok(), what).toBe(true)
}
const later = (ms: number) =>
  act(async () => {
    await vi.advanceTimersByTimeAsync(ms)
  })
const asked = (method: string, start: string) => server.calls.filter((c) => c.method === method && c.url.startsWith(start))
const tile = (title: string) => $$('.mtile').find((t) => t.querySelector('.mtile__name')?.textContent === title) ?? null
const rowTitles = () => $$('.row__title').map((t) => t.textContent)
const names = (title: string) => {
  const row = $$('.row').find((r) => r.querySelector('.row__title')!.textContent === title)
  return row ? Array.from(row.querySelectorAll('.mtile__name')).map((n) => n.textContent) : null
}

function Where() {
  const loc = useLocation()
  where = loc.pathname + loc.search
  return null
}
const open = async (at: string) => {
  await act(async () =>
    root.render(
      <MemoryRouter initialEntries={[at]}>
        <Where />
        <Routes>
          <Route path="/music" element={<Music />} />
          <Route path="/music/discover/artist" element={<MusicDiscoverArtistPage />} />
          <Route path="/music/discover/album" element={<MusicDiscoverAlbumPage />} />
          <Route path="/music/discover/like" element={<MusicDiscoverLikePage />} />
          <Route path="*" element={<p>elsewhere</p>} />
        </Routes>
      </MemoryRouter>,
    ),
  )
  await settle()
}
const openDiscover = async () => {
  await open('/music?tab=discover')
  await until('the rows are drawn', () => rowTitles().length > 0 || !!$('.mempty'))
}

beforeEach(() => {
  server = {
    library: [track('t-lib', 'Pear Tree')],
    page: {
      source: { name: 'Stand-in', canGet: true, canSearch: true },
      making: false,
      rows: [
        { key: 'because:t1', title: 'Because you listened to Apple', items: [song('Pear'), song('Plum')] },
        { key: 'more', title: 'More from artists you play', items: [albumCard('New Single', { why: 'new from Zed' })] },
        { key: 'like:ar1', title: 'Artists like Zed', items: [artistCard('Yan', { why: 'like Zed' })] },
      ],
      gets: [],
      limits: { atOnce: 3, perDay: 50, underWay: 0, today: 0 },
    },
    gets: [],
    hidden: new Set(),
    found: { songs: [], albums: [], artists: [] },
    artist: null,
    album: null,
    like: null,
    calls: [],
    refuse: () => null,
    hold: null,
  }
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: { method?: string; body?: string }) => {
      const method = init?.method ?? 'GET'
      const body = init?.body ? JSON.parse(init.body) : undefined
      server.calls.push({ method, url, body })
      // A change that is held has not reached the server: it is made when it is let go.
      const act = () => {
        const a = answer(method, url, body)
        return { ok: a.status < 400, status: a.status, headers: { get: () => 'application/json' }, json: async () => a.body, text: async () => (a.body == null ? '' : JSON.stringify(a.body)) }
      }
      const hold = method !== 'GET' || url.startsWith('/v1/music/discover/search') ? server.hold : null
      return hold ? new Promise((resolve) => hold(() => resolve(act()))) : act()
    }),
  )
  localStorage.clear()
  musicPrefs.reset()
  session.set(S)
  clearAsyncCache()
  resetPlayerForTests()
  gets.reset()
  hides.reset()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
  Element.prototype.scrollIntoView = vi.fn()
  Element.prototype.scrollTo = vi.fn() as unknown as typeof Element.prototype.scrollTo
})

afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  gets.reset()
  $('.mtoast')?.remove()
  document.body.className = ''
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('the Discover tab', () => {
  it('is there only when the server says a music source is set up', async () => {
    session.set({ ...S, musicDiscover: false })
    await open('/music?tab=discover')
    expect($$('.mtabs button').map((b) => b.textContent)).toEqual(['Home', 'Songs', 'Artists', 'Albums', 'Genres', 'Playlists', 'Liked'])
    // Its address opens Home, and nothing of Discover is asked for.
    expect($('#music-tab-home')!.getAttribute('aria-selected')).toBe('true')
    expect(asked('GET', '/v1/music/discover')).toEqual([])
  })

  it('shows the rows the server made: songs, albums and artists, each with why', async () => {
    await openDiscover()
    expect($$('.mtabs button').map((b) => b.textContent)).toEqual(['Home', 'Discover', 'Songs', 'Artists', 'Albums', 'Genres', 'Playlists', 'Liked'])
    expect(rowTitles()).toEqual(['Because you listened to Apple', 'More from artists you play', 'Artists like Zed'])
    expect(names('Because you listened to Apple')).toEqual(['Pear', 'Plum'])
    const pear = tile('Pear')!
    expect(pear.querySelector('.mtile__sub')!.textContent).toBe('Zed')
    expect(pear.querySelector('.mtile__sub a')!.getAttribute('href')).toBe('/music/discover/artist?ref=a-zed')
    expect(pear.querySelector('.mdisc__why')!.textContent).toBe('like Apple')
    // An album's and an artist's card lead to their pages at the source.
    expect(tile('New Single')!.querySelector('a.mtile__name')!.getAttribute('href')).toBe('/music/discover/album?ref=b-new-single')
    expect(tile('New Single')!.querySelector('.mdisc__why')!.textContent).toBe('new from Zed')
    expect(tile('Yan')!.querySelector('a.mtile__name')!.getAttribute('href')).toBe('/music/discover/artist?ref=a-yan')
    // A suggestion is not the library's: nothing on it plays, and it has no heart.
    expect(pear.querySelector('.mheart, .mtile__play')).toBeNull()
  })

  it('asks for each picture at the width it is drawn, from the server\'s own copy and nowhere else', async () => {
    await openDiscover()
    const srcs = $$('.mtile img').map((i) => i.getAttribute('src'))
    expect(srcs).toContain('/v1/music/discover/art/p-pear?w=320')
    expect(srcs.filter((s) => !s!.startsWith('/v1/music/discover/art/'))).toEqual([])
  })

  it('says rows are being made, and asks again until they are', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const made = server.page.rows
    server.page = { ...server.page, making: true, rows: [] }
    await open('/music?tab=discover')
    await until('it says so', () => /Looking for songs/.test(document.body.textContent ?? ''))
    const first = asked('GET', '/v1/music/discover').filter((c) => c.url === '/v1/music/discover').length
    await later(ROWS_POLL_MS + 50)
    expect(asked('GET', '/v1/music/discover').filter((c) => c.url === '/v1/music/discover').length).toBe(first + 1)
    // A row is ready, the others still being made: it is shown, and the asking goes on.
    server.page = { ...server.page, making: true, rows: made.slice(0, 1) }
    await later(ROWS_POLL_MS + 50)
    expect(rowTitles()).toEqual(['Because you listened to Apple'])
    server.page = { ...server.page, making: false, rows: made }
    await later(ROWS_POLL_MS + 50)
    expect(rowTitles().length).toBe(3)
    // Made: nothing more is asked.
    const done = server.calls.length
    await later(10 * ROWS_POLL_MS)
    expect(server.calls.length).toBe(done)
  })

  it('says why the source gave nothing, over its rows of before; and when there is nothing to suggest', async () => {
    server.page = { ...server.page, source: { ...server.page.source, problem: 'away' } }
    await openDiscover()
    expect($('.mdisc__note')!.textContent).toMatch(/not answering/)
    expect(rowTitles().length).toBe(3)
    await act(async () => root.unmount())
    root = createRoot(host)
    clearAsyncCache()
    server.page = { ...server.page, source: { name: 'Stand-in', canGet: true, canSearch: true }, rows: [] }
    await openDiscover()
    expect($('.mempty__title')!.textContent).toBe('Nothing to suggest yet')
    expect($('.mdisc__note')).toBeNull()
  })

  it('says what the server says when Discover cannot be opened', async () => {
    server.refuse = (_method, url) => (url === '/v1/music/discover' ? { status: 404, body: { error: 'No music source is set up on this server.', code: 'no_source' } } : null)
    await open('/music?tab=discover')
    await until('it says so', () => /Music Discover isn't set up on this server/.test(document.body.textContent ?? ''))
  })
})

describe('a suggested song', () => {
  it('opens its menu at a press on its picture: get it, where it is from, more like it, not interested', async () => {
    await openDiscover()
    await click(tile('Pear')!.querySelector('.mtile__hit'))
    expect(items()).toEqual(['Get', 'Go to artist', 'Go to album', 'More like this', 'Not interested'])
    await click(item('Go to album'))
    expect(where).toBe('/music/discover/album?ref=b-fruit')
  })

  it('from the press to the song: a clock, a ring, then the library\'s own tile, and a note that offers to play it', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    await openDiscover()
    const plus = button('Get Pear')
    expect(plus).toBeTruthy()
    await click(plus)
    await until('the server was asked', () => asked('POST', '/v1/music/discover/gets').length === 1)
    expect(asked('POST', '/v1/music/discover/gets')[0].body).toEqual({ ref: 's-pear', title: 'Pear', artists: ['Zed'], album: 'Fruit', seconds: 180, art: 'p-pear' })
    // Waiting at the source: a clock where the plus was, and the plus gone.
    await until('the clock shows', () => !!tile('Pear')!.querySelector('.mdisc__state'))
    expect(tile('Pear')!.querySelector('.mdisc__state')!.getAttribute('aria-label')).toBe('Waiting to be fetched')
    expect(tile('Pear')!.className).toContain('mdisc--queued')
    expect(button('Get Pear')).toBeNull()
    expect(tile('Plum')!.querySelector('.mdisc__state')).toBeNull()
    // It is listed among what is being fetched, with how many may be.
    expect($('.mdgets')!.textContent).toMatch(/Pear/)
    expect($('.mdgets')!.textContent).toMatch(/1 of 3 at once/)
    // Being fetched: a ring.
    server.gets = [getOf(song('Pear'), 'fetching')]
    await later(GETS_POLL_MS + 50)
    expect(tile('Pear')!.querySelector('.mdisc__state--ring .spinner')).toBeTruthy()
    expect(tile('Pear')!.querySelector('.mdisc__why')!.textContent).toBe('Being fetched')
    // Arrived: the library's own tile, which plays, with the mark; and the note.
    server.gets = [getOf(song('Pear'), 'done', { trackId: 't9', track: track('t9', 'Pear (Remastered)') })]
    await later(GETS_POLL_MS + 50)
    const arrived = tile('Pear (Remastered)')!
    expect(arrived).toBeTruthy()
    expect(tile('Pear')).toBeNull()
    expect(arrived.querySelector('.mdisc__has')!.getAttribute('aria-label')).toBe('In your library')
    expect(arrived.querySelector('.mtile__sub a')!.getAttribute('href')).toBe('/music/artist/ar-zed')
    expect($('.mdgets')).toBeNull()
    expect(toast.text()).toBe('Pear is in your library')
    await click(toast.button())
    expect(currentTrack()?.id).toBe('t9')
    // Its tile plays it too.
    expect(button('Pause Pear (Remastered)') ?? button('Play Pear (Remastered)')).toBeTruthy()
  })

  it('can be stopped while it is on its way', async () => {
    const pear = song('Pear')
    server.gets = [getOf(pear, 'queued')]
    await openDiscover()
    await click(tile('Pear')!.querySelector('.mtile__hit'))
    expect(items()[0]).toBe('Stop getting it')
    await click(item('Stop getting it'))
    await until('the source was told', () => asked('DELETE', '/v1/music/discover/gets/').length === 1)
    await until('the plus is back', () => !!button('Get Pear'))
    expect(tile('Pear')!.querySelector('.mdisc__state')).toBeNull()
  })

  it('says why it failed, and offers it again', async () => {
    server.gets = [getOf(song('Pear'), 'failed', { reason: 'not_found', message: 'The source could not find this song.' })]
    await openDiscover()
    const pear = tile('Pear')!
    expect(pear.querySelector('.mdisc__why--failed')!.textContent).toBe('The source could not find this song.')
    expect(pear.querySelector('.mdisc__failed')).toBeTruthy()
    await click(pear.querySelector('.mtile__hit'))
    expect(items().slice(0, 2)).toEqual(['Try again', 'Dismiss'])
    await click(item('Dismiss'))
    await until('it is off the list', () => asked('DELETE', '/v1/music/discover/gets/').length === 1)
    await until('the mark is gone', () => !tile('Pear')!.querySelector('.mdisc__failed'))
    await click(button('Get Pear'))
    await until('asked for again', () => asked('POST', '/v1/music/discover/gets').length === 1)
  })

  it('says the server\'s words when no more songs may be asked for, and keeps its plus', async () => {
    server.refuse = (method, url) => (method === 'POST' && url === '/v1/music/discover/gets' ? { status: 429, body: { error: '3 songs are being fetched for you already. Wait for one to arrive.', code: 'too_many_gets' } } : null)
    await openDiscover()
    await click(button('Get Pear'))
    await until('it says so', () => toast.text() === '3 songs are being fetched for you already. Wait for one to arrive.')
    expect(button('Get Pear')).toBeTruthy()
    expect(tile('Pear')!.querySelector('.mdisc__state')).toBeNull()
  })

  it('has no Get where the source only suggests', async () => {
    server.page = { ...server.page, source: { name: 'Stand-in', canGet: false, canSearch: true } }
    await openDiscover()
    expect(button('Get Pear')).toBeNull()
    await click(tile('Pear')!.querySelector('.mtile__hit'))
    expect(items()).toEqual(['Go to artist', 'Go to album', 'More like this', 'Not interested'])
  })

  it('is gone at once when it is not wanted, with a way back', async () => {
    await openDiscover()
    const before = asked('GET', '/v1/music/discover').filter((c) => c.url === '/v1/music/discover').length
    await click(tile('Plum')!.querySelector('.mtile__more'))
    // Gone at the press, before the server has so much as heard of it.
    let told = () => {}
    server.hold = (go) => (told = go)
    await click(item('Not interested'))
    await settle()
    expect(asked('POST', '/v1/music/discover/hide')[0].body).toEqual({ kind: 'song', title: 'Plum', artists: ['Zed'] })
    expect(server.hidden.size).toBe(0)
    expect(tile('Plum')).toBeNull()
    expect(toast.text()).toBeNull()
    server.hold = null
    await act(async () => told())
    // The rows are read again (the row is filled up from what is left).
    await until('the rows were read again', () => asked('GET', '/v1/music/discover').filter((c) => c.url === '/v1/music/discover').length > before)
    expect(names('Because you listened to Apple')).toEqual(['Pear'])
    expect(toast.text()).toBe('“Plum” will not be suggested again')
    expect(toast.button()!.textContent).toBe('Undo')
    await click(toast.button())
    await until('it was taken back', () => asked('POST', '/v1/music/discover/hide').length === 2)
    expect(asked('POST', '/v1/music/discover/hide')[1].body).toEqual({ kind: 'song', title: 'Plum', artists: ['Zed'], undo: true })
    await until('it is shown again', () => !!tile('Plum'))
  })
})

describe('"Not in your library", under a search', () => {
  const render = (query: string) =>
    act(async () =>
      root.render(
        <MemoryRouter>
          <NotInLibrary query={query} />
        </MemoryRouter>,
      ),
    )
  const searches = () => asked('GET', '/v1/music/discover/search').map((c) => c.url.split('q=')[1])

  it('asks the source once the words stand, not at every letter, and shows what it found', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    server.found = { songs: [song('Pear Drops', { why: undefined })], albums: [albumCard('Pears')], artists: [artistCard('The Pears')], canGet: true }
    await render('pe')
    await later(50)
    expect(searches()).toEqual(['pe'])
    await render('pea')
    await later(SEARCH_WAIT_MS / 2)
    await render('pear')
    await later(SEARCH_WAIT_MS / 2)
    expect(searches()).toEqual(['pe'])
    // (While the words are still being waited on, what "pe" found is not shown under "pear".)
    expect($('[data-testid="not-in-library"] .mtile')).toBeNull()
    await later(SEARCH_WAIT_MS)
    expect(searches()).toEqual(['pe', 'pear'])
    expect($('.mdfound__head h2')!.textContent).toBe('Not in your library')
    expect(rowTitles()).toEqual(['Songs', 'Albums and singles', 'Artists'])
    expect(button('Get Pear Drops')).toBeTruthy()
    // One letter is not asked about.
    await render('p')
    await later(SEARCH_WAIT_MS * 2)
    expect(searches()).toEqual(['pe', 'pear'])
    expect($('[data-testid="not-in-library"]')).toBeNull()
  })

  const songsShown = () => $$('.trow__title').map((t) => t.textContent)

  // The source knows songs by more than their names: one of the library's own that it
  // found stands with the library's results, once.
  it('puts the songs of the library that the source found among its results', async () => {
    server.found = { songs: [], albums: [], artists: [], here: [track('t-lib', 'Pear Tree'), track('t-op', 'Be a Pear')], canGet: true }
    await open('/music?q=opening+of+pears')
    await until('both are there', () => songsShown().length === 2)
    expect(songsShown()).toEqual(['Pear Tree', 'Be a Pear'])
  })

  it('does not say the library has nothing before the source was asked', async () => {
    server.library = []
    server.found = { songs: [], albums: [], artists: [], here: [track('t-op', 'Be a Pear')], canGet: true }
    let answered = () => {}
    server.hold = (go) => (answered = go)
    await open('/music?q=second+opening')
    await settle()
    expect($('.mempty')).toBeNull()
    answered()
    await until('what it found is there', () => songsShown().length === 1)
    expect($('.mempty')).toBeNull()
  })

  it.each([
    ['an older server that says nothing of them', () => { server.found = { songs: [], albums: [], artists: [], canGet: true } }],
    ['a source that fails', () => { server.refuse = (_m, url) => (url.startsWith('/v1/music/discover/search') ? { status: 502, body: { error: 'x', code: 'source_away' } } : null) }],
  ])('says the library has nothing once that is known: %s', async (_what, set) => {
    server.library = []
    set()
    await open('/music?q=nothing')
    await until('it says so', () => !!$('.mempty'))
    expect($('.mempty__title')!.textContent).toBe('Nothing in your library for “nothing”')
  })

  it('says how the words were read when that is not how they were typed', async () => {
    server.corrected = 'pear tree'
    await open('/music?q=paer+tree')
    await until('the results are there', () => songsShown().length === 1)
    expect($('.readas')!.textContent).toBe('Showing results for pear tree')
  })

  // A source that failed made "Not in your library" vanish, as if it had nothing (audit
  // 2026-12-20 WG-14): a quiet line says it could not be asked; the library's results stand.
  it('says quietly that the source could not be asked when it fails: the library\'s own results stand', async () => {
    server.refuse = (_method, url) => (url.startsWith('/v1/music/discover/search') ? { status: 502, body: { error: 'The music source did not answer. Try again in a moment.', code: 'source_away' } } : null)
    await open('/music?q=pear')
    await until('the source was asked', () => searches().length === 1)
    await settle()
    expect($('[data-testid="not-in-library"] .mdfound__failed')!.textContent).toBe(SOURCE_SEARCH_FAILED)
    expect($('[data-testid="not-in-library"] .mtile')).toBeNull()
    expect($$('.trow__title').map((t) => t.textContent)).toEqual(['Pear Tree'])
  })

  it('is not asked for where no music source is set up', async () => {
    session.set({ ...S, musicDiscover: false })
    await open('/music?q=pear')
    await settle()
    expect(searches()).toEqual([])
    expect($$('.trow__title').map((t) => t.textContent)).toEqual(['Pear Tree'])
  })
})

describe('the pages at the source', () => {
  it('an artist: a song the library has plays, any other has its own Get; albums, singles and artists like them', async () => {
    server.artist = {
      artist: artistCard('Zed', { inLibrary: true }),
      songs: [song('Apple', { inLibrary: true, track: track('t-apple', 'Apple'), why: undefined }), song('Pear', { why: undefined })],
      albums: [albumCard('Orchard', { release: 'album', ref: 'b-orchard.v2' })],
      singles: [albumCard('New Single', { inLibrary: true })],
      similar: [artistCard('Yan'), artistCard('Xi', { inLibrary: true })],
      canGet: true,
    }
    await open('/music/discover/artist?ref=a-zed')
    await until('the page is drawn', () => !!$('.mhero__title'))
    expect($('.mhero__title')!.textContent).toBe('Zed')
    expect(asked('GET', '/v1/music/discover/artists/a-zed').length).toBe(1)
    const rows = $$('.mdrow')
    expect(rows.map((r) => r.querySelector('.mdrow__title')!.textContent)).toEqual(['Apple', 'Pear'])
    // The library's song: its row plays it, and says it is there.
    expect(rows[0].className).toContain('mdrow--has')
    expect(rows[0].textContent).toMatch(/In your library/)
    await click(rows[0])
    expect(currentTrack()?.id).toBe('t-apple')
    // The other: a Get of its own.
    expect(rows[1].querySelector('.mdrow__get')!.getAttribute('aria-label')).toBe('Get Pear')
    await click(rows[1].querySelector('.mdrow__get'))
    await until('asked for', () => asked('POST', '/v1/music/discover/gets').length === 1)
    await until('it waits', () => /Waiting to be fetched/.test($$('.mdrow')[1].textContent ?? ''))
    expect($$('.mdrow')[1].querySelector('.mdrow__get')).toBeNull()
    expect(rowTitles()).toEqual(['Singles and EPs', 'Albums', 'Artists like Zed'])
    // A ref goes into the address as a question: one with a dot in it too.
    expect(tile('Orchard')!.querySelector('a.mtile__name')!.getAttribute('href')).toBe('/music/discover/album?ref=b-orchard.v2')
    expect(tile('New Single')!.querySelector('.mdisc__has')).toBeTruthy()
    expect(tile('Xi')!.querySelector('.mtile__sub')!.textContent).toBe('In your library')
  })

  it('an album: its songs in their order, each got by itself, and no getting of the album', async () => {
    server.album = {
      album: albumCard('Orchard', { release: 'album', songs: 3 }),
      songs: [song('One', { why: undefined }), song('Two', { inLibrary: true, track: track('t-two', 'Two'), why: undefined }), song('Three', { why: undefined })],
      canGet: true,
    }
    await open('/music/discover/album?ref=b-orchard')
    await until('the page is drawn', () => !!$('.mhero__title'))
    expect($('.mhero__kind')!.textContent).toBe('Album')
    expect($('.mhero__facts')!.textContent).toBe('Zed · 2026 · 3 songs, 1 in your library')
    expect($$('.mdrow__title').map((t) => t.textContent)).toEqual(['One', 'Two', 'Three'])
    expect($$('.mdrow__get').map((b) => b.getAttribute('aria-label'))).toEqual(['Get One', 'Get Three'])
    // Nothing gets the album as a whole.
    expect($$('button').filter((b) => /album|all/i.test((b.getAttribute('aria-label') ?? '') + b.textContent)).map((b) => b.textContent)).toEqual([])
  })

  it('more like a song: what the library lacks of the songs like it; and what the server says when it no longer knows the song', async () => {
    server.like = { song: song('Pear'), items: [song('Quince', { why: 'like Pear' }), song('Rowan', { why: 'like Pear' })], canGet: true }
    await open('/music/discover/like?ref=s-pear')
    await until('the page is drawn', () => $$('.mtile').length === 2)
    expect($('.music__head h1')!.textContent).toBe('More like Pear')
    expect(asked('GET', '/v1/music/discover/songs/s-pear/similar').length).toBe(1)
    expect(button('Get Quince')).toBeTruthy()
    await act(async () => root.unmount())
    root = createRoot(host)
    server.refuse = (_method, url) => (url.includes('/songs/') ? { status: 404, body: { error: 'That suggestion is not known any more. Open Discover again.', code: 'unknown_song' } } : null)
    await open('/music/discover/like?ref=s-gone')
    await until('it says so', () => /That suggestion isn't there any more/.test(document.body.textContent ?? ''))
    expect($('.mdback a')!.getAttribute('href')).toBe('/music?tab=discover')
  })
})
