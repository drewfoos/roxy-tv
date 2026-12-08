// @vitest-environment jsdom
// The library's lists as they are sorted and turned around, and its genres: what the
// page asks the server for, and what it shows of the answers.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { resetPlayerForTests } from '../music/player'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))

import { genreLink, Music, MusicAlbumPage, MusicArtistPage, ownWay, tabStripScroll } from './Music'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const song = (id: string, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Artist ' + id, artistId: 'artist-' + id, artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000, container: 'mp3', codec: 'mp3', bitrate: 320000, lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})
const album = (id: string, over = {}) => ({ id, title: 'Album ' + id, artistId: 'ar', artist: 'Someone', trackCount: 2, durationMs: 1, addedAt: '', favorite: false, ...over })

/** What the page asked for, as "path?query" in the order asked. */
let asked: string[]
let genres: { name: string; trackCount: number; albumCount: number }[]
/** How many albums and artists the stand-in server holds (0: the one of each it has otherwise). */
let many: number
/** Paths the stand-in server answers 404 for (what was there and is gone). */
let gone: string[]
/** When set, the answers to the lists are held back until let go (to look at a page while it loads). */
let held: ((release: () => void) => void) | null
let host: HTMLDivElement
let root: Root
let where = ''
const $$ = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const click = (el: Element | null | undefined) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const settle = async () => { for (let i = 0; i < 6; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }
const choose = async (select: HTMLSelectElement, value: string) => {
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(select, value)
    select.dispatchEvent(new Event('change', { bubbles: true }))
  })
  await settle()
}
const lastAsk = (path: string) => asked.filter((u) => u.split('?')[0] === path).at(-1) ?? ''
const query = (url: string) => Object.fromEntries(new URLSearchParams(url.split('?')[1] ?? ''))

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
          <Route path="/music/album/:id" element={<MusicAlbumPage />} />
          <Route path="/music/artist/:id" element={<MusicArtistPage />} />
          <Route path="*" element={<p>elsewhere</p>} />
        </Routes>
      </MemoryRouter>,
    ),
  )
  await settle()
}

beforeEach(() => {
  asked = []
  many = 0
  held = null
  gone = []
  genres = [
    { name: 'Indie', trackCount: 3, albumCount: 1 },
    { name: 'Rock', trackCount: 40, albumCount: 5 },
    { name: 'Hip-Hop', trackCount: 12, albumCount: 0 },
  ]
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      asked.push(url)
      const path = url.split('?')[0]
      let body: unknown = {}
      if (path === '/v1/music') body = { counts: { tracks: 5, albums: 1, artists: 3 }, scanning: false, recentlyAdded: [], recentlyPlayed: [], mostPlayed: [] }
      else if (path === '/v1/music/genres') body = { genres }
      else if (path === '/v1/music/tracks' && url.includes('genre=Nothing')) body = { tracks: [], total: 0 }
      else if (path === '/v1/music/albums' && url.includes('genre=Nothing')) body = { albums: [], total: 0 }
      else if (path === '/v1/music/tracks') body = { tracks: [song('a'), song('b')], total: 2 }
      else if (many && (path === '/v1/music/albums' || path === '/v1/music/artists')) {
        // A page at a time, as the server gives them: the rows from `offset`, `limit` of them at most.
        const p = new URLSearchParams(url.split('?')[1] ?? '')
        const from = Number(p.get('offset') ?? 0)
        const ids = Array.from({ length: many }, (_, i) => i).slice(from, from + Number(p.get('limit') ?? 1000))
        body =
          path === '/v1/music/albums'
            ? { albums: ids.map((i) => album('n' + i)), total: many, version: 3 }
            : { artists: ids.map((i) => ({ id: 'a' + i, name: 'Artist ' + i, trackCount: 1, albumCount: 0, favorite: false })), total: many, version: 3 }
      } else if (path === '/v1/music/albums') body = { albums: [album('x')], total: 1 }
      else if (path === '/v1/music/albums/many') body = { album: album('many', { genres: ['G1', 'G2', 'G3', 'G4', 'G5', 'G6', 'G7', 'G8'] }), tracks: [song('a')] }
      else if (path === '/v1/music/albums/al1') body = { album: album('al1', { genres: ['Rock', 'Indie Pop'] }), tracks: [song('a')] }
      else if (path === '/v1/music/artists') body = { artists: [{ id: 'ar', name: 'Someone', trackCount: 2, albumCount: 1, favorite: false }], total: 1 }
      if (path === '/v1/music/artists/ar1') body = { artist: { id: 'ar1', name: 'Someone', trackCount: 1, albumCount: 0, favorite: false }, tracks: [song('a')], albums: [] }
      const answer = () =>
        gone.includes(path)
          ? new Response('{"error":"not found"}', { status: 404, headers: { 'Content-Type': 'application/json' } })
          : new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })
      const lists = path === '/v1/music/tracks' || path === '/v1/music/albums' || path === '/v1/music/artists'
      const hold = lists ? held : null
      return hold ? new Promise<Response>((resolve) => hold(() => resolve(answer()))) : Promise.resolve(answer())
    }),
  )
  session.set(S)
  clearAsyncCache()
  resetPlayerForTests()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('sorting the lists', () => {
  it('each sort runs its own way round until it is turned', () => {
    expect(['title', 'artist', 'album', 'duration', 'name'].map(ownWay)).toEqual(['asc', 'asc', 'asc', 'asc', 'asc'])
    expect(['added', 'plays', 'recent', 'year', 'tracks'].map(ownWay)).toEqual(['desc', 'desc', 'desc', 'desc', 'desc'])
  })

  it('songs: the order chosen is asked of the server, and the arrow turns it around', async () => {
    await open('/music?tab=songs')
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ sort: 'title' })
    expect(query(lastAsk('/v1/music/tracks')).dir).toBeUndefined()
    const turn = () => $$('.music__dir')[0]
    expect(turn().getAttribute('aria-label')).toBe('Ascending: turn the order around')

    await click(turn())
    await settle()
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ sort: 'title', dir: 'desc' })
    expect(turn().className).toContain('music__dir--down')
    expect(where).toBe('/music?tab=songs&dir=desc')

    // Another sort starts its own way round again: the longest are not first because titles ran from Z.
    await choose($$('.music__sort')[0] as HTMLSelectElement, 'duration')
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ sort: 'duration' })
    expect(query(lastAsk('/v1/music/tracks')).dir).toBeUndefined()
    expect(where).toBe('/music?tab=songs&sort=duration')

    // A sort that runs from the newest by itself: its arrow points down, and turning it asks for the oldest first.
    await choose($$('.music__sort')[0] as HTMLSelectElement, 'year')
    expect(turn().className).toContain('music__dir--down')
    expect(query(lastAsk('/v1/music/tracks')).dir).toBeUndefined()
    await click(turn())
    await settle()
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ sort: 'year', dir: 'asc' })
    // Turned back, the address is as it was: nothing says "the way it runs anyway".
    await click(turn())
    await settle()
    expect(where).toBe('/music?tab=songs&sort=year')
  })

  it('albums can be sorted and turned too', async () => {
    await open('/music?tab=albums')
    expect(query(lastAsk('/v1/music/albums'))).toMatchObject({ sort: 'artist' })
    await choose($$('.music__sort')[0] as HTMLSelectElement, 'plays')
    expect(query(lastAsk('/v1/music/albums'))).toMatchObject({ sort: 'plays' })
    await click($$('.music__dir')[0])
    await settle()
    expect(query(lastAsk('/v1/music/albums'))).toMatchObject({ sort: 'plays', dir: 'asc' })
  })

  it('artists too, and an order in the address is the one shown', async () => {
    await open('/music?tab=artists&sort=tracks')
    expect(query(lastAsk('/v1/music/artists'))).toMatchObject({ sort: 'tracks' })
    expect(($$('.music__sort')[0] as HTMLSelectElement).value).toBe('tracks')
    await click($$('.music__dir')[0])
    await settle()
    expect(query(lastAsk('/v1/music/artists'))).toMatchObject({ sort: 'tracks', dir: 'asc' })
  })

  it('the way a sort runs anyway is not asked for, and the first sort is not named in the address', async () => {
    await open('/music?tab=songs&sort=year&dir=desc')
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ sort: 'year' })
    expect(query(lastAsk('/v1/music/tracks')).dir).toBeUndefined()
    await choose($$('.music__sort')[0] as HTMLSelectElement, 'title')
    expect(where).toBe('/music?tab=songs')
  })

  it('an order in the address that no list has is the list’s first one', async () => {
    await open('/music?tab=songs&sort=nonsense&dir=sideways')
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ sort: 'title' })
    expect(query(lastAsk('/v1/music/tracks')).dir).toBeUndefined()
  })
})

describe('a library with more albums and artists than one request lists', () => {
  it('is shown whole: the tabs read page after page', async () => {
    many = 1001
    await open('/music?tab=albums')
    expect($$('.music__count')[0].textContent).toBe('1,001 albums')
    expect(asked.filter((u) => u.startsWith('/v1/music/albums?')).map((u) => query(u).offset)).toEqual(['0', '1000'])
  })

  it('the artists too', async () => {
    many = 1001
    await open('/music?tab=artists')
    expect($$('.music__count')[0].textContent).toBe('1,001 artists')
    expect(asked.filter((u) => u.startsWith('/v1/music/artists?')).map((u) => query(u).offset)).toEqual(['0', '1000'])
  })
})

describe('an album and an artist on their own pages', () => {
  it('an album that was shown and is gone since says so, instead of going on being shown', async () => {
    await open('/music/album/al1')
    expect($$('.mhero__title')[0].textContent).toBe('Album al1')
    gone = ['/v1/music/albums/al1']
    await act(async () => clearAsyncCache()) // come back to: the page reads again
    await settle()
    expect($$('.mhero__title').length).toBe(0)
    expect(host.textContent).toContain('This album is not in the library')
    expect(host.textContent).not.toContain('could not be opened')
  })

  it('an artist that is not there says so', async () => {
    gone = ['/v1/music/artists/nobody']
    await open('/music/artist/nobody')
    expect(host.textContent).toContain('This artist is not in the library')
  })

  it("an artist's own page offers the radio in its menu, as the artist's tile does", async () => {
    await open('/music/artist/ar1')
    expect($$('.mhero__title')[0].textContent).toBe('Someone')
    const more = $$('.mhero button[aria-haspopup="menu"]')[0]
    await click(more)
    await settle()
    const items = $$('[role="menuitem"]').map((b) => b.textContent!.trim())
    expect(items).toContain('Start radio')
    await click($$('[role="menuitem"]').find((b) => b.textContent!.trim() === 'Start radio'))
    await settle()
    expect(query(lastAsk('/v1/music/radio'))).toMatchObject({ artist: 'ar1' })
  })
})

describe('a tab opened from another', () => {
  const tabButton = (name: string) => $$('.mtabs button').find((b) => b.textContent === name) ?? null

  it('opens as itself: the order chosen for the songs is not the artists\' or the albums\'', async () => {
    await open('/music?tab=songs')
    await choose($$('.music__sort')[0] as HTMLSelectElement, 'plays')
    await click($$('.music__dir')[0])
    await settle()
    expect(where).toBe('/music?tab=songs&sort=plays&dir=asc')
    await click(tabButton('Artists'))
    await settle()
    expect(where).toBe('/music?tab=artists')
    expect(query(lastAsk('/v1/music/artists'))).toMatchObject({ sort: 'name' })
    expect(query(lastAsk('/v1/music/artists')).dir).toBeUndefined()
    await click(tabButton('Albums'))
    await settle()
    expect(where).toBe('/music?tab=albums')
    expect(query(lastAsk('/v1/music/albums'))).toMatchObject({ sort: 'artist' })
  })

  it('"Genres" is the list of genres, pressed on a genre\'s page or come back to from another tab', async () => {
    await open('/music?tab=genres&genre=Rock')
    expect($$('.mgenrehead h2')[0].textContent).toBe('Rock')
    await click(tabButton('Genres'))
    await settle()
    expect(where).toBe('/music?tab=genres')
    expect($$('.mgenre').length).toBe(3)
    await click($$('.mgenre')[0])
    await settle()
    await click(tabButton('Songs'))
    await settle()
    expect(where).toBe('/music?tab=songs')
    await click(tabButton('Genres'))
    await settle()
    expect(where).toBe('/music?tab=genres')
    expect($$('.mgenre').length).toBe(3)
  })
})

describe('the controls of a list\'s order', () => {
  it('stay where they are while the order asked for loads: the one just used is still under the keyboard', async () => {
    for (const tab of ['songs', 'albums', 'artists']) {
      await act(async () => root.unmount())
      root = createRoot(host)
      await open('/music?tab=' + tab)
      const sort = $$('.music__sort')[0] as HTMLSelectElement
      const turn = $$('.music__dir')[0]
      turn.focus()
      // The answer to the next order is held back: the list is loading.
      let go = () => {}
      held = (release) => { go = release }
      await click(turn)
      expect($$('.music__dir')[0], tab + ': the button while its list loads').toBe(turn)
      expect($$('.music__sort')[0]).toBe(sort)
      expect(document.activeElement).toBe(turn)
      held = null
      await act(async () => go())
      await settle()
      expect($$('.music__dir')[0], tab + ': the button once its list is there').toBe(turn)
      expect(document.activeElement).toBe(turn)
    }
  })
})

describe('the strip of tabs on a narrow screen', () => {
  it('stands so that the open tab is whole in it', () => {
    // A strip 300 wide; tabs 80 wide from 0, 80, 160 ...
    expect(tabStripScroll(0, 300, 80, 80)).toBe(0) // in view: left where it is
    expect(tabStripScroll(0, 300, 320, 80)).toBe(124) // past the right edge: brought in, with a little after it
    expect(tabStripScroll(200, 300, 80, 80)).toBe(56) // before the left edge: brought in, with a little before it
    expect(tabStripScroll(200, 300, 0, 80)).toBe(0) // never past the strip's start
    expect(tabStripScroll(124, 300, 320, 80)).toBe(124) // and then it stays
  })
})

describe('genres', () => {
  it('lists them, the one with the most songs first', async () => {
    await open('/music?tab=genres')
    expect($$('.mgenre__name').map((e) => e.textContent)).toEqual(['Rock', 'Hip-Hop', 'Indie'])
    expect($$('.mgenre__count').map((e) => e.textContent)).toEqual(['40 songs', '12 songs', '3 songs'])
    expect($$('.music__count')[0].textContent).toBe('3 genres')
  })

  it('one opened shows its albums and its songs, asked for by its name', async () => {
    await open('/music?tab=genres')
    await click($$('.mgenre').find((b) => b.textContent!.startsWith('Hip-Hop')))
    await settle()
    expect(where).toBe('/music?tab=genres&genre=Hip-Hop')
    expect(query(lastAsk('/v1/music/tracks'))).toMatchObject({ genre: 'Hip-Hop', sort: 'artist' })
    expect(query(lastAsk('/v1/music/albums'))).toMatchObject({ genre: 'Hip-Hop' })
    expect($$('.mgenrehead h2')[0].textContent).toBe('Hip-Hop')
    expect($$('.trow:not(.trow--head) .trow__title').map((t) => t.textContent)).toEqual(['Song a', 'Song b'])
    // Back to all of them.
    await click($$('.mgenrehead button')[0])
    await settle()
    expect(where).toBe('/music?tab=genres')
    expect($$('.mgenre').length).toBe(3)
  })

  it('a name with signs in it is one name in the address', () => {
    expect(genreLink('R&B / Soul')).toBe('/music?tab=genres&genre=R%26B%20%2F%20Soul')
  })

  it('a library whose songs name no genre says so', async () => {
    genres = []
    await open('/music?tab=genres')
    expect(document.body.textContent).toContain('No genres yet')
    expect($$('.mgenre').length).toBe(0)
  })

  it('a genre no song is of any more says so, with nothing to play', async () => {
    await open('/music?tab=genres&genre=Nothing')
    expect($$('.mgenrehead h2')[0].textContent).toBe('Nothing')
    expect(document.body.textContent).toContain('No song in the library is of this genre any more.')
    expect($$('.trow').length).toBe(0)
    expect($$('button').some((b) => b.textContent!.trim() === 'Play')).toBe(false)
  })

  it('an album of many genres names the first six', async () => {
    await open('/music/album/many')
    expect($$('.mtag').map((t) => t.textContent)).toEqual(['G1', 'G2', 'G3', 'G4', 'G5', 'G6'])
  })

  it("an album's page names its genres, each a way into that genre's list", async () => {
    await open('/music/album/al1')
    const tags = $$('.mtag')
    expect(tags.map((t) => t.textContent)).toEqual(['Rock', 'Indie Pop'])
    expect(tags.map((t) => t.getAttribute('href'))).toEqual(['/music?tab=genres&genre=Rock', '/music?tab=genres&genre=Indie%20Pop'])
  })
})
