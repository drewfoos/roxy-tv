// @vitest-environment jsdom
import { act, useEffect, useRef } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from '../music/fakeAudio'
import { musicPrefs } from '../music/prefs'
import { currentTrack, player, resetPlayerForTests, restorePlayer } from '../music/player'
import { toast } from '../music/toast'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))

import { Music, MusicPlaylistPage, MusicSongPage, visitSeed } from './Music'
import { onOpenNowPlaying } from '../music/links'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const song = (id: string, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id,
  title: 'Song ' + id,
  artist: 'Artist ' + id,
  artistId: 'artist-' + id,
  artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000,
  container: 'mp3',
  codec: 'mp3',
  bitrate: 320000,
  lossless: false,
  size: 1,
  favorite: false,
  playCount: 0,
  addedAt: '',
  ...over,
})
const album = (id: string) => ({ id, title: 'Album ' + id, artistId: 'ar', artist: 'Someone', trackCount: 2, durationMs: 1, addedAt: '', favorite: false })

/** The stand-in server: what it holds, what it was asked, and what it refuses. */
let server: {
  playlists: { id: string; name: string; entries: { entryId: number; track: MusicTrack }[] }[]
  albums: ReturnType<typeof album>[]
  /** The songs the profile likes (null: the two the server holds). */
  liked: MusicTrack[] | null
  /** A server with no music at all. */
  noMusic: boolean
  /** ... whose music folder is being read right now. */
  scanning: boolean
  artists: { id: string; name: string; trackCount: number; albumCount: number; favorite: boolean }[]
  /** The library's change counter, as the lists state it. */
  version: number
  calls:{ method: string; url: string; body?: unknown }[]
  refuse: (method: string, url: string) => boolean
  /** Answers held back until let go (to look at the page while a change is on its way). */
  hold: ((go: () => void) => void) | null
  /** The same for the reading of a kept queue (the songs asked for by their ids). */
  holdIds: ((go: () => void) => void) | null
}
const listed = () => server.playlists.map((p) => ({ id: p.id, name: p.name, trackCount: p.entries.length, durationMs: 0, art: [], createdAt: '', updatedAt: '' }))

function answer(method: string, url: string, body: unknown): { status: number; body: unknown } {
  const path = url.split('?')[0]
  const one = /^\/v1\/music\/playlists\/([^/]+)(\/[a-z]+)?$/.exec(path)
  if (path === '/v1/music' && server.noMusic) return { status: 200, body: { counts: { tracks: 0, albums: 0, artists: 0 }, scanning: server.scanning } }
  if (path === '/v1/music')
    return {
      status: 200,
      body: {
        counts: { tracks: 5, albums: 1, artists: 3 },
        scanning: false,
        recentlyAdded: [{ album: album('new') }, { track: song('r1') }, { track: song('r2') }],
        recentlyPlayed: [song('p1'), song('p2')],
        mostPlayed: [song('m1', { playCount: 7 })],
      },
    }
  if (path === '/v1/music/playlists' && method === 'GET') return { status: 200, body: { playlists: listed() } }
  if (path === '/v1/music/playlists' && method === 'POST') {
    const made = { id: 'made', name: (body as { name: string }).name, entries: [] }
    server.playlists.push(made)
    return { status: 201, body: listed().at(-1) }
  }
  if (one) {
    const p = server.playlists.find((x) => x.id === one[1])
    if (!p) return { status: 404, body: { error: 'not found' } }
    if (!one[2] && method === 'GET') return { status: 200, body: { playlist: listed().find((x) => x.id === p.id), tracks: p.entries.map((e) => ({ ...e.track, entryId: e.entryId })) } }
    if (!one[2] && method === 'PATCH') p.name = (body as { name: string }).name
    if (!one[2] && method === 'DELETE') server.playlists = server.playlists.filter((x) => x !== p)
    if (one[2] === '/order') p.entries = (body as { entryIds: number[] }).entryIds.map((id) => p.entries.find((e) => e.entryId === id)!)
    if (one[2] === '/remove') p.entries = p.entries.filter((e) => !(body as { entryIds: number[] }).entryIds.includes(e.entryId))
    return { status: 204, body: null }
  }
  if (path === '/v1/music/tracks' && url.includes('favorite=') && server.liked) return { status: 200, body: { tracks: server.liked, total: server.liked.length } }
  if (path === '/v1/music/search') return { status: 200, body: { artists: [], albums: [], tracks: [] } }
  if (path === '/v1/music/tracks/gone') return { status: 404, body: { error: 'track not found' } }
  if (path.startsWith('/v1/music/tracks/') && path.split('/').length === 5) return { status: 200, body: song(path.split('/')[4]) }
  if (path === '/v1/music/tracks') return { status: 200, body: { tracks: [song('a'), song('b')], total: 2 } }
  // Albums and artists as the server lists them: in the order asked for (at random: the
  // same order for the same seed), a page at a time, with the total and the library's version.
  if (path === '/v1/music/albums' || path === '/v1/music/artists') {
    const p = new URLSearchParams(url.split('?')[1] ?? '')
    const limit = Number(p.get('limit') ?? 1000)
    const offset = Number(p.get('offset') ?? 0)
    if (path === '/v1/music/albums') {
      let all = [...server.albums]
      if (p.get('sort') === 'random') {
        const turn = (Number(p.get('seed')) % Math.max(1, all.length - 1)) + 1
        all = all.map((_, i) => all[(i * 7 + turn) % all.length])
      }
      return { status: 200, body: { albums: all.slice(offset, offset + limit), total: all.length, version: server.version } }
    }
    let all = [...server.artists]
    if (p.get('sort') === 'tracks') all.sort((a, b) => b.trackCount - a.trackCount)
    return { status: 200, body: { artists: all.slice(offset, offset + limit), total: all.length, version: server.version } }
  }
  return { status: 200, body: {} }
}

let host: HTMLDivElement
let root: Root
let where = ''
const $ = (sel: string) => document.body.querySelector<HTMLElement>(sel)
const $$ = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const button = (label: string) => $$('button').find((b) => b.getAttribute('aria-label') === label || b.textContent!.trim() === label) ?? null
const item = (text: string) => $$('.menu [role="menuitem"]').find((b) => b.textContent!.trim().startsWith(text)) ?? null
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const key = (el: Element | null, k: string) => act(async () => { el!.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true })) })
const settle = async () => { for (let i = 0; i < 6; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }
const rows = () => $$('.trow:not(.trow--head) .trow__title').map((t) => t.textContent)
const type = async (text: string) => {
  const input = $('.mdialog input') as HTMLInputElement
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, text)
    input.dispatchEvent(new Event('input', { bubbles: true }))
  })
  await act(async () => { $('.mdialog')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })) })
  await settle()
}

/** Follows a link once (a push, as a press on a link is). */
function Go({ to }: { to: string }) {
  const nav = useNavigate()
  const went = useRef(false)
  useEffect(() => {
    if (went.current) return
    went.current = true
    nav(to)
  }, [nav, to])
  return null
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
          <Route path="/music/playlist/:id" element={<MusicPlaylistPage />} />
          <Route path="/music/song/:id" element={<MusicSongPage />} />
          <Route path="*" element={<p>elsewhere</p>} />
        </Routes>
      </MemoryRouter>,
    ),
  )
  await settle()
}

beforeEach(() => {
  server = {
    playlists: [{ id: 'pl1', name: 'Morning', entries: [{ entryId: 11, track: song('a') }, { entryId: 12, track: song('b') }, { entryId: 13, track: song('a') }, { entryId: 14, track: song('c') }] }],
    albums: [],
    liked: null,
    noMusic: false,
    scanning: false,
    artists: [],
    version: 1,
    calls: [],
    refuse: () => false,
    hold: null,
    holdIds: null,
  }
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string; body?: string }) => {
      const method = init?.method ?? 'GET'
      const body = init?.body ? JSON.parse(init.body) : undefined
      server.calls.push({ method, url, body })
      // A change that is held has not reached the server: it is made when it is let go.
      const act = () => {
        const a = server.refuse(method, url) ? { status: 500, body: { error: 'no' } } : answer(method, url, body)
        return { ok: a.status < 400, status: a.status, headers: { get: () => 'application/json' }, json: async () => a.body, text: async () => (a.body == null ? '' : JSON.stringify(a.body)) }
      }
      const hold = method !== 'GET' ? server.hold : url.includes('ids=') ? server.holdIds : null
      return hold ? new Promise((resolve) => hold(() => resolve(act()))) : Promise.resolve(act())
    }),
  )
  localStorage.clear()
  musicPrefs.reset()
  session.set(S)
  clearAsyncCache()
  resetPlayerForTests()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
  Element.prototype.scrollIntoView = vi.fn()
  Element.prototype.scrollTo = vi.fn() as unknown as typeof Element.prototype.scrollTo
})

afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  document.body.className = ''
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('the music home', () => {
  it('lists what was added as whole tiles in a row: an album as an album, a lone song as a song', async () => {
    await open('/music')
    const row = $$('.row').find((r) => r.querySelector('.row__title')!.textContent === 'Recently added')!
    // The row is the site's own slider, laid out in squares: nothing is clipped to half a tile.
    expect(row.querySelector('.row__track')!.className).toContain('row__track--squares')
    const names = Array.from(row.querySelectorAll('.mtile__name')).map((n) => n.textContent)
    expect(names).toEqual(['Album new', 'Song r1', 'Song r2'])
    expect(row.querySelector('a.mtile__name')!.getAttribute('href')).toBe('/music/album/new')
    // A press on a lone song plays the lone songs, from that one.
    await click(button('Play Song r2'))
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['r1', 'r2'])
    expect(currentTrack()!.id).toBe('r2')
  })

  it('shows the profile\'s playlists in a row of their own, and every tab', async () => {
    await open('/music')
    const titles = $$('.row__title').map((t) => t.textContent)
    expect(titles).toEqual(['Recently added', 'Your most played', 'Your playlists'])
    const mine = $$('.row').find((r) => r.querySelector('.row__title')!.textContent === 'Your playlists')!
    expect(mine.querySelector('a.mtile__name')!.getAttribute('href')).toBe('/music/playlist/pl1')
    expect(mine.querySelector('.mtile__sub')!.textContent).toBe('4 songs')
    expect($$('.mtabs button').map((b) => b.textContent)).toEqual(['Home', 'Songs', 'Artists', 'Albums', 'Genres', 'Playlists', 'Liked'])
  })

  it('offers some of the albums to explore, the same ones through a refresh, and the artists with the most songs', async () => {
    server.albums = Array.from({ length: 40 }, (_, i) => album('x' + i))
    server.artists = [3, 9, 1, 30, 7].map((n, i) => ({ id: 'ar' + i, name: 'Artist ' + i, trackCount: n, albumCount: 0, favorite: false }))
    await open('/music')
    const row = (title: string) => $$('.row').find((r) => r.querySelector('.row__title')!.textContent === title)!
    const names = (title: string) => Array.from(row(title).querySelectorAll('.mtile__name')).map((n) => n.textContent)
    const first = names('Explore your albums')
    expect(first.length).toBe(24)
    expect(new Set(first).size).toBe(24)
    expect(first).not.toEqual(server.albums.slice(0, 24).map((a) => a.title)) // a pick, not the top of the list
    expect(names('Top artists')).toEqual(['Artist 3', 'Artist 1', 'Artist 4', 'Artist 0', 'Artist 2'])
    expect(row('Top artists').querySelector('.mtile__sub')!.textContent).toBe('30 songs')
    // The server is asked for the rows as they are shown, not for every album and artist
    // there is: a row's worth of albums at random under this visit's seed, and of the
    // artists with the most songs.
    const asks = (path: string) => server.calls.filter((c) => c.url.split('?')[0] === path).map((c) => Object.fromEntries(new URLSearchParams(c.url.split('?')[1] ?? '')))
    expect(asks('/v1/music/albums')).toEqual([{ sort: 'random', seed: String(visitSeed), limit: '24' }])
    expect(asks('/v1/music/artists')).toEqual([{ sort: 'tracks', limit: '24' }])
    expect(Number.isInteger(visitSeed) && visitSeed >= 0).toBe(true)
    // The list is read again from the server, under the same seed: the tiles stay where they are.
    await act(async () => clearAsyncCache())
    await settle()
    expect(asks('/v1/music/albums').length).toBe(2)
    expect(asks('/v1/music/albums')[1].seed).toBe(String(visitSeed))
    expect(names('Explore your albums')).toEqual(first)
  })

  it('leaves the playlists row out when there are none', async () => {
    server.playlists = []
    await open('/music')
    expect($$('.row__title').map((t) => t.textContent)).toEqual(['Recently added', 'Your most played'])
    expect($('.mstage')!.getAttribute('aria-label')).toBe('Jump back in')
  })
})

describe('the playlists tab', () => {
  it('makes a playlist under the name typed and opens it', async () => {
    await open('/music?tab=playlists')
    expect($$('.mtile__name').map((n) => n.textContent)).toEqual(['Morning'])
    await click(button('New playlist'))
    await type('Night drive')
    expect(server.calls.find((c) => c.method === 'POST' && c.url === '/v1/music/playlists')!.body).toEqual({ name: 'Night drive', trackIds: [] })
    expect(where).toBe('/music/playlist/made')
    expect($('.mhero__title')!.textContent).toBe('Night drive')
    expect($('.mempty')!.textContent).toContain('Nothing in this playlist yet')
  })

  it('says how to make one when there are none, with the one button that makes it', async () => {
    server.playlists = []
    await open('/music?tab=playlists')
    expect($('.mempty')!.textContent).toContain('No playlists yet')
    expect($$('button').filter((b) => b.textContent!.trim() === 'New playlist').length).toBe(1)
    await click($('.mempty button'))
    await type('First')
    expect(where).toBe('/music/playlist/made')
  })

  it('gives an empty page something to look at and a way on: liked songs lead to the songs', async () => {
    server.liked = []
    await open('/music?tab=liked')
    const empty = $('.mempty')!
    expect(empty.querySelector('.mempty__title')!.textContent).toBe('No liked songs yet')
    expect(empty.querySelector('.mempty__icon svg')).not.toBeNull()
    expect(empty.querySelectorAll('.mempty__ring').length).toBe(3)
    await click(empty.querySelector('button'))
    expect(where).toBe('/music?tab=songs')
    expect(rows()).toEqual(['Song a', 'Song b'])
  })

  it('says so, with nothing to press, when a search finds nothing', async () => {
    await open('/music?q=zzz')
    expect($('.mempty__title')!.textContent).toBe('Nothing found for “zzz”')
    expect($('.mempty button, .mempty a')).toBeNull()
    expect($('.mtabs')).toBeNull() // a search stands in for the tabs
  })

  it('says what was looked for where the tabs were, with the way back to them', async () => {
    await open('/music?q=zzz')
    // The line takes the tabs' place (and their height, music.css): what is found does not jump up under the heading.
    const line = $('.mfound')!
    expect(line.textContent).toContain('Results for “zzz”')
    expect($('.mtop')!.firstElementChild).toBe(line)
    await click(line.querySelector('button'))
    // The search follows the box a moment behind it.
    await act(async () => { await new Promise((r) => setTimeout(r, 320)) })
    await settle()
    expect(where).toBe('/music')
    expect($('.mfound')).toBeNull()
    expect($('.mtabs')).not.toBeNull()
    expect(($('.music__search input') as HTMLInputElement).value).toBe('')
  })

  it('is a page as tall as the window, its footer at the foot', async () => {
    await open('/music?tab=playlists')
    // music.css makes .page--fill a column that fills the window, with the pages growing and the footer last.
    expect($('.page')!.className).toContain('page--fill')
    expect($('.page--fill > .music')).not.toBeNull()
  })

  it('offers an admin the way to add a folder when the server has no music, and only an admin', async () => {
    server.noMusic = true
    await open('/music')
    expect($('.mempty__title')!.textContent).toBe('No music yet')
    expect($('.mempty a')).toBeNull()
    await act(async () => root.unmount())
    root = createRoot(host)
    session.set({ ...S, isAdmin: true })
    clearAsyncCache()
    await open('/music')
    expect($('.mempty a')!.getAttribute('href')).toBe('/account/library')
  })

  it('shows a playlist made from a menu elsewhere without leaving the tab', async () => {
    await open('/music?tab=playlists')
    server.playlists.push({ id: 'other', name: 'From a menu', entries: [] })
    const { playlistsChanged } = await import('../music/changes')
    await act(async () => playlistsChanged())
    await settle()
    expect($$('.mtile__name').map((n) => n.textContent)).toEqual(['Morning', 'From a menu'])
  })
})

describe('a playlist', () => {
  it('lists its songs in its order, a song twice where it was added twice, and plays from a row', async () => {
    await open('/music/playlist/pl1')
    expect($('.mhero__title')!.textContent).toBe('Morning')
    expect($('.mhero__facts')!.textContent).toBe('4 songs, 13:20')
    expect(rows()).toEqual(['Song a', 'Song b', 'Song a', 'Song c'])
    await click($$('.trow:not(.trow--head)')[3])
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'a', 'c'])
    expect(player.get().queue.index).toBe(3)
  })

  it('moves a row at once and tells the server the new order by entry', async () => {
    let go: (() => void) | null = null
    server.hold = (g) => (go = g)
    await open('/music/playlist/pl1')
    await key($$('[data-reorder-handle]')[3], 'ArrowUp')
    // Shown before the server has answered.
    expect(rows()).toEqual(['Song a', 'Song b', 'Song c', 'Song a'])
    expect(server.calls.find((c) => c.method === 'PUT')).toEqual({ method: 'PUT', url: '/v1/music/playlists/pl1/order', body: { entryIds: [11, 12, 14, 13] } })
    await act(async () => go!())
    await settle()
    expect(rows()).toEqual(['Song a', 'Song b', 'Song c', 'Song a'])
    expect(server.playlists[0].entries.map((e) => e.entryId)).toEqual([11, 12, 14, 13])
  })

  it('sends two quick changes one after the other, and shows the second through the first\'s answer', async () => {
    const held: (() => void)[] = []
    server.hold = (g) => held.push(g)
    await open('/music/playlist/pl1')
    await key($$('[data-reorder-handle]')[0], 'ArrowDown') // b a a c
    await key($$('[data-reorder-handle]')[3], 'ArrowUp') //   b a c a
    expect(rows()).toEqual(['Song b', 'Song a', 'Song c', 'Song a'])
    // The second waits for the first: sent together they could arrive the other way round.
    expect(server.calls.filter((c) => c.method === 'PUT').length).toBe(1)
    await act(async () => held[0]())
    await settle()
    expect(rows()).toEqual(['Song b', 'Song a', 'Song c', 'Song a']) // not back to the first change alone
    expect(server.calls.filter((c) => c.method === 'PUT').map((c) => (c.body as { entryIds: number[] }).entryIds)).toEqual([[12, 11, 13, 14], [12, 11, 14, 13]])
    await act(async () => held[1]())
    await settle()
    expect(rows()).toEqual(['Song b', 'Song a', 'Song c', 'Song a'])
  })

  it('takes one entry out from its row\'s menu, not the song\'s other entry', async () => {
    await open('/music/playlist/pl1')
    await click($$('.trow__menu button')[2]) // the second "Song a"
    await click(item('Remove from this playlist'))
    await settle()
    expect(server.calls.find((c) => c.url.endsWith('/remove'))!.body).toEqual({ entryIds: [13] })
    expect(rows()).toEqual(['Song a', 'Song b', 'Song c'])
    expect($('.mhero__facts')!.textContent).toBe('3 songs, 10:00')
  })

  it('keeps the order just made while its change is on the way, whatever else makes the page read the list again', async () => {
    let go: (() => void) | null = null
    server.hold = (g) => (go = g)
    await open('/music/playlist/pl1')
    await key($$('[data-reorder-handle]')[0], 'ArrowDown')
    expect(rows()).toEqual(['Song b', 'Song a', 'Song a', 'Song c'])
    // Something else changes the playlists (a song added from a menu): the page reads
    // its list again, and the server, which has not had the new order yet, sends the old.
    const gets = () => server.calls.filter((c) => c.method === 'GET' && c.url === '/v1/music/playlists/pl1').length
    const before = gets()
    const { playlistsChanged } = await import('../music/changes')
    await act(async () => playlistsChanged())
    await settle()
    expect(gets()).toBeGreaterThan(before)
    expect(rows()).toEqual(['Song b', 'Song a', 'Song a', 'Song c']) // not back to the old order under the pointer
    await act(async () => go!())
    await settle()
    expect(rows()).toEqual(['Song b', 'Song a', 'Song a', 'Song c'])
    expect(server.playlists[0].entries.map((e) => e.entryId)).toEqual([12, 11, 13, 14])
  })

  // A change the server did not take snapped the list back to its order, with a 2.6 s
  // "That change was not saved" (audit 2026-12-20 WG-10): the arrangement is kept, said
  // with why, and sent again by Try again or let go by Undo.
  it('keeps the arrangement when a change is refused and the server cannot be read either, and says why', async () => {
    await open('/music/playlist/pl1')
    server.refuse = () => true
    await key($$('[data-reorder-handle]')[0], 'ArrowDown')
    await settle()
    expect(rows()).toEqual(['Song b', 'Song a', 'Song a', 'Song c'])
    expect($('.mnotsaved')!.textContent).toContain("Your last change to this playlist wasn't saved.")
  })

  it('keeps the arrangement when the server refuses a change; Try again sends it, and it is saved', async () => {
    server.refuse = (method) => method === 'PUT'
    await open('/music/playlist/pl1')
    await key($$('[data-reorder-handle]')[0], 'ArrowDown')
    await settle()
    expect(rows()).toEqual(['Song b', 'Song a', 'Song a', 'Song c'])
    expect($('.mnotsaved')).not.toBeNull()
    server.refuse = () => false
    await click([...$$('.mnotsaved button')].find((b) => b.textContent === 'Try again')!)
    await settle()
    expect($('.mnotsaved')).toBeNull()
    expect(server.playlists[0].entries.map((e) => e.entryId)).toEqual([12, 11, 13, 14])
    expect(rows()).toEqual(['Song b', 'Song a', 'Song a', 'Song c'])
  })

  it('Undo of a change the server refused goes back to its list', async () => {
    server.refuse = (method) => method === 'PUT'
    await open('/music/playlist/pl1')
    await key($$('[data-reorder-handle]')[0], 'ArrowDown')
    await settle()
    server.refuse = () => false
    await click([...$$('.mnotsaved button')].find((b) => b.textContent === 'Undo')!)
    await settle()
    expect($('.mnotsaved')).toBeNull()
    expect(rows()).toEqual(['Song a', 'Song b', 'Song a', 'Song c'])
  })

  it('takes a new name', async () => {
    await open('/music/playlist/pl1')
    await click(button('Rename'))
    expect(($('.mdialog input') as HTMLInputElement).value).toBe('Morning')
    await type('Early')
    expect(server.calls.find((c) => c.method === 'PATCH')).toEqual({ method: 'PATCH', url: '/v1/music/playlists/pl1', body: { name: 'Early' } })
    expect($('.mhero__title')!.textContent).toBe('Early')
    expect($('.mdialog')).toBeNull()
  })

  it('is deleted only by a second press, and goes back to the playlists', async () => {
    const clock = vi.spyOn(Date, 'now').mockReturnValue(1_000_000)
    await open('/music/playlist/pl1')
    await click(button('Delete'))
    expect(server.calls.some((c) => c.method === 'DELETE')).toBe(false)
    clock.mockReturnValue(1_000_000 + 700)
    await click(button('Delete it for good'))
    await settle()
    expect(server.calls.some((c) => c.method === 'DELETE' && c.url === '/v1/music/playlists/pl1')).toBe(true)
    expect(where).toBe('/music?tab=playlists')
    expect(toast.text()).toBe('Deleted Morning')
  })

  it('is not deleted by a double-click: the second press of it lands on the question, too soon to be an answer', async () => {
    const clock = vi.spyOn(Date, 'now').mockReturnValue(1_000_000)
    await open('/music/playlist/pl1')
    await click(button('Delete'))
    clock.mockReturnValue(1_000_000 + 150) // the second press of a double-click
    await click(button('Delete it for good'))
    await settle()
    expect(server.calls.some((c) => c.method === 'DELETE')).toBe(false)
    expect(where).toBe('/music/playlist/pl1')
    expect(button('Delete it for good')).not.toBeNull() // still asked: a press in earnest answers it
  })

  it('is not asked about any more once something else is pressed', async () => {
    await open('/music/playlist/pl1')
    await click(button('Delete'))
    expect(button('Delete it for good')).not.toBeNull()
    await act(async () => { document.querySelector('.mhero__title')!.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true })) })
    expect(button('Delete it for good')).toBeNull()
    expect(button('Delete')).not.toBeNull()
    expect(server.calls.some((c) => c.method === 'DELETE')).toBe(false)
  })

  it('is deleted once, however often the answer is pressed before the server has answered', async () => {
    const clock = vi.spyOn(Date, 'now').mockReturnValue(1_000_000)
    await open('/music/playlist/pl1')
    await click(button('Delete'))
    clock.mockReturnValue(1_000_000 + 700)
    let go = () => {}
    server.hold = (release) => { go = release }
    await click(button('Delete it for good'))
    await click(button('Delete it for good'))
    await click(button('Delete it for good'))
    expect((button('Delete it for good') as HTMLButtonElement).disabled).toBe(true)
    server.hold = null
    await act(async () => go())
    await settle()
    expect(server.calls.filter((c) => c.method === 'DELETE').length).toBe(1)
    expect(toast.text()).toBe('Deleted Morning')
  })

  it('has Play as Pause while it is what plays, and goes on with it: it is not started again from the top', async () => {
    await open('/music/playlist/pl1')
    const play = () => $$('.music__bar .btn--brand')[0]
    expect(play().textContent!.trim()).toBe('Play')
    // A row of it pressed: the playlist is what plays, from that row.
    await click($$('.trow:not(.trow--head)')[2])
    expect(player.get().from).toEqual({ kind: 'playlist', id: 'pl1' })
    expect(play().textContent!.trim()).toBe('Pause')
    await click(play())
    expect(player.get().playing).toBe(false)
    expect(play().textContent!.trim()).toBe('Play')
    await click(play())
    expect(player.get().playing).toBe(true)
    expect(player.get().queue.index).toBe(2) // where it was, not the first song again
    // Something else started: Play here plays the playlist from its top.
    await act(async () => player.playTracks([song('x')], 0, { shuffle: false }))
    expect(play().textContent!.trim()).toBe('Play')
    await click(play())
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'a', 'c'])
    expect(player.get().queue.index).toBe(0)
    expect(player.get().from).toEqual({ kind: 'playlist', id: 'pl1' })
    // Shuffle is the playlist too.
    await act(async () => player.clear())
    await click($$('.music__bar .btn--grey')[0])
    expect(player.get().from).toEqual({ kind: 'playlist', id: 'pl1' })
  })

  it('offers the whole of it for the queue from the menu beside Play', async () => {
    await act(async () => player.playTracks([song('x')], 0, { shuffle: false }))
    await open('/music/playlist/pl1')
    await click(button('More for Morning'))
    await click(item('Add to queue'))
    await settle()
    // The playlist holds a twice: the queue takes each song once, and says so.
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['x', 'a', 'b', 'c'])
    expect(toast.text()).toBe('3 songs added to the queue')
  })

  it('says so when it is not there (another profile\'s, or deleted)', async () => {
    await open('/music/playlist/nope')
    expect(host.textContent).toContain('This playlist is not in the library')
    expect($('.mempty a')!.getAttribute('href')).toBe('/music')
  })

  it('says it could not be opened, with a way to try again, when the server could not be asked', async () => {
    server.refuse = (method, url) => method === 'GET' && url.startsWith('/v1/music/playlists/pl1')
    await open('/music/playlist/pl1')
    expect(host.textContent).toContain('This playlist could not be opened')
    expect(host.textContent).not.toContain('is not in the library')
  })

  it('is gone from its page when it was deleted elsewhere since the page was last shown', async () => {
    await open('/music/playlist/pl1')
    expect($('.mhero__title')!.textContent).toBe('Morning')
    // Deleted on another device; the page is come back to and reads again.
    server.playlists = []
    await act(async () => clearAsyncCache())
    await settle()
    expect($('.mhero__title')).toBeNull()
    expect(host.textContent).toContain('This playlist is not in the library')
  })
})

describe("a song's own address", () => {
  let opened = 0
  let stop = () => {}
  beforeEach(() => {
    opened = 0
    stop = onOpenNowPlaying(() => { opened++ })
  })
  afterEach(() => stop())

  it('shows the song in "now playing", ready to be played and not playing', async () => {
    await open('/music/song/x')
    await settle()
    expect(currentTrack()!.id).toBe('x')
    expect(player.get().playing).toBe(false) // a page does not start sound by itself
    expect(opened).toBe(1)
    expect($('.music')).not.toBeNull() // over the music home
  })

  it('goes to the song where the queue holds it, and leaves the rest of the queue as it was', async () => {
    await act(async () => { player.playTracks([song('a'), song('x'), song('c')], 0, { shuffle: false }); player.pause() })
    await open('/music/song/x')
    await settle()
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'x', 'c'])
    expect(currentTrack()!.id).toBe('x')
    expect(player.get().playing).toBe(false)
    expect(opened).toBe(1)
  })

  it('waits for the queue kept from the last visit: a link that answers first does not cost it', async () => {
    // The last visit left a queue of two (the stand-in server holds a and b), paused on b.
    localStorage.setItem('roxy.music.p', JSON.stringify({ ids: ['a', 'b'], index: 1, position: 0, shuffle: false, repeat: 'off', volume: 1, muted: false }))
    let letGo: (() => void) | null = null
    server.holdIds = (go) => { letGo = go }
    const coming = restorePlayer() // as the page's first drawing asks for it
    await open('/music/song/x')
    await settle()
    // The song has answered, the kept queue has not: nothing is touched yet (a queue of the one song was saved over the kept one).
    expect(player.get().queue.index).toBe(-1)
    expect(JSON.parse(localStorage.getItem('roxy.music.p')!).ids).toEqual(['a', 'b'])
    await act(async () => { letGo!(); await coming })
    await settle()
    // The kept queue is back, and the song of the link is in it after the one that was current.
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'x'])
    expect(currentTrack()!.id).toBe('x')
    expect(player.get().playing).toBe(false)
  })

  it('puts a song the queue does not hold after the one that was current', async () => {
    await act(async () => { player.playTracks([song('a'), song('b')], 0, { shuffle: false }); player.pause() })
    await open('/music/song/x')
    await settle()
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'x', 'b'])
    expect(currentTrack()!.id).toBe('x')
  })

  it('does not take the player over from a song that is playing: the song is put next', async () => {
    await act(async () => player.playTracks([song('a'), song('b')], 0, { shuffle: false }))
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={['/music', '/music/song/x']} initialIndex={0}>
          <Where />
          <Routes>
            <Route path="/music" element={<Music />} />
            <Route path="/music/song/:id" element={<MusicSongPage />} />
          </Routes>
          <Go to="/music/song/x" />
        </MemoryRouter>,
      ),
    )
    await settle()
    expect(currentTrack()!.id).toBe('a')
    expect(player.get().playing).toBe(true)
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'x', 'b'])
    expect(toast.text()).toBe('"Song x" plays next')
    expect(where).toBe('/music')
    expect(opened).toBe(0)
  })

  it('adds nothing when the address is come back to by Back with another song playing', async () => {
    await act(async () => player.playTracks([song('a'), song('b')], 0, { shuffle: false }))
    const Back = () => {
      const nav = useNavigate()
      const went = useRef(false)
      useEffect(() => {
        if (went.current) return
        went.current = true
        nav(-1)
      }, [nav])
      return null
    }
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={['/music/song/x', '/music']} initialIndex={1}>
          <Where />
          <Routes>
            <Route path="/music" element={<Music />} />
            <Route path="/music/song/:id" element={<MusicSongPage />} />
          </Routes>
          <Back />
        </MemoryRouter>,
      ),
    )
    await settle()
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b'])
    expect(currentTrack()!.id).toBe('a')
    expect(player.get().playing).toBe(true)
    expect(where).toBe('/music')
    expect(opened).toBe(0)
  })

  it('opens "now playing" for the song that is playing already', async () => {
    await act(async () => player.playTracks([song('a'), song('x')], 1, { shuffle: false }))
    await open('/music/song/x')
    await settle()
    expect(player.get().playing).toBe(true)
    expect(opened).toBe(1)
    expect(where).toBe('/music/song/x')
  })

  it('says so when the song is not in the library, and shows the music home', async () => {
    await open('/music/song/gone')
    await settle()
    expect(toast.text()).toBe('That song is not in the library')
    expect(where).toBe('/music')
    expect(opened).toBe(0)
  })

  it('keeps the address when the server could not be asked: that is not "not in the library"', async () => {
    // The tab is reloaded with "now playing" open while the server restarts.
    server.refuse = (method, url) => method === 'GET' && url === '/v1/music/tracks/x'
    toast.show('nothing said yet')
    await open('/music/song/x')
    await settle()
    expect(toast.text()).toBe('nothing said yet')
    expect(where).toBe('/music/song/x')
    expect(opened).toBe(0)
  })
})

describe('the first screen, kept up', () => {
  const homeAsks = () => server.calls.filter((c) => c.url === '/v1/music').length
  const tabButton = (name: string) => $$('.mtabs button').find((b) => b.textContent === name) ?? null

  it('reads its rows again when the Home tab is come back to', async () => {
    await open('/music')
    const first = homeAsks()
    await click(tabButton('Songs'))
    await settle()
    expect(homeAsks()).toBe(first) // not for another tab
    await click(tabButton('Home'))
    await settle()
    expect(homeAsks()).toBe(first + 1)
  })

  it('asks again by itself while an empty library is being read, and stops when songs are there', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    try {
      server.noMusic = true
      server.scanning = true
      await open('/music')
      expect($('.mempty__title')!.textContent).toBe('Reading the music folder…')
      const first = homeAsks()
      await act(async () => { vi.advanceTimersByTime(3100) })
      await settle()
      expect(homeAsks()).toBe(first + 1)
      // The songs have been read: the library is shown, and nothing more is asked by the clock.
      server.noMusic = false
      await act(async () => { vi.advanceTimersByTime(3100) })
      await settle()
      expect($('.mempty__title')?.textContent).not.toBe('Reading the music folder…')
      const then = homeAsks()
      await act(async () => { vi.advanceTimersByTime(20_000) })
      await settle()
      expect(homeAsks()).toBe(then)
    } finally {
      vi.useRealTimers()
    }
  })

  it('does not ask by the clock for an empty library nobody is reading', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    try {
      server.noMusic = true
      await open('/music')
      const first = homeAsks()
      await act(async () => { vi.advanceTimersByTime(20_000) })
      await settle()
      expect(homeAsks()).toBe(first)
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('the search box', () => {
  it('keeps a letter typed just as its search goes into the address', async () => {
    await open('/music')
    const input = $('.music__search input') as HTMLInputElement
    const typeIn = (text: string) => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, text)
      input.dispatchEvent(new Event('input', { bubbles: true }))
    }
    await act(async () => { typeIn('be') })
    // A quarter of a second on the address is told "be"; before the page has drawn that, the next key lands.
    await act(async () => {
      await new Promise((r) => setTimeout(r, 260))
      typeIn('bea')
    })
    await settle()
    await act(async () => { await new Promise((r) => setTimeout(r, 400)) })
    await settle()
    expect(($('.music__search input') as HTMLInputElement).value).toBe('bea')
    expect(where).toBe('/music?q=bea')
  })

  it('takes the address\'s search when the address was changed by other means', async () => {
    await open('/music?q=first')
    expect(($('.music__search input') as HTMLInputElement).value).toBe('first')
    await act(async () => root.render(<MemoryRouter initialEntries={['/music?q=first']}><Where /><Go to="/music?q=second" /><Routes><Route path="/music" element={<Music />} /></Routes></MemoryRouter>))
    await settle()
    expect(where).toBe('/music?q=second')
    expect(($('.music__search input') as HTMLInputElement).value).toBe('second')
  })
})

describe('the way to Roxy Wrapped', () => {
  // As on the phone (WrappedSeason, wrappedClosedKey): in its season only, December to
  // January 15, and an X puts it away for that year and that profile (Drew 2026-12-20:
  // "there's no option to x out of it").
  const at = async (when: string) => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    vi.setSystemTime(new Date(when))
    await open('/music')
  }
  const card = () => document.querySelector('[data-testid="wrapped-card"]')
  afterEach(() => { vi.useRealTimers(); localStorage.clear() })

  it('is there in its season, and its X puts it away for the year and the profile', async () => {
    await at('2026-12-20T12:00:00')
    expect(card()).not.toBeNull()
    await click(button('Hide Roxy Wrapped for 2026'))
    expect(card()).toBeNull()
    await act(async () => root.render(<></>))
    await open('/music')
    expect(card()).toBeNull()
    // Another profile has its own card.
    session.set({ ...S, profileId: 'q', profileName: 'Coffee' })
    await act(async () => root.render(<></>))
    await open('/music')
    expect(card()).not.toBeNull()
    session.set(S)
  })

  it('is not there out of season, and comes back the next season', async () => {
    await at('2026-06-10T12:00:00')
    expect(card()).toBeNull()
    localStorage.setItem('roxy.wrappedClosed.p', '2025')
    await act(async () => root.render(<></>))
    vi.setSystemTime(new Date('2026-12-02T12:00:00'))
    await open('/music')
    expect(card()).not.toBeNull()
    // January 15 is the last day of the season, and it is about the year that ended.
    await act(async () => root.render(<></>))
    vi.setSystemTime(new Date('2027-01-15T12:00:00'))
    await open('/music')
    expect(card()?.textContent).toContain('Your 2026 in music')
    await act(async () => root.render(<></>))
    vi.setSystemTime(new Date('2027-01-16T12:00:00'))
    await open('/music')
    expect(card()).toBeNull()
  })
})
