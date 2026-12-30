// @vitest-environment jsdom
// Home's crate of records, the mixes and their page, the wall of covers, and an artist's page.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { player, resetPlayerForTests } from '../music/player'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
import { Music, MusicArtistPage, MusicMixPage } from './Music'

const song = (id: string, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Artist ' + id, artistId: 'artist-' + id, artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000, container: 'mp3', codec: 'mp3', bitrate: 320000, lossless: false, size: 1, favorite: false, playCount: 3, addedAt: '', art: 'art-' + id, ...over,
})
const songs = (n: number, from = '') => Array.from({ length: n }, (_, i) => song(from + (i + 1)))
const mix = { id: 'repeat', kind: 'repeat', name: 'On repeat', note: 'What you play most right now', trackCount: 9, art: ['x', 'y', 'z'] }

let answers: Record<string, unknown>
let asked: string[]
let host: HTMLDivElement
let root: Root
const $$ = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const $ = (sel: string) => $$(sel)[0]
const click = (el: Element | null | undefined) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const settle = async () => { for (let i = 0; i < 6; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }
const open = async (at: string) => {
  await act(async () =>
    root.render(
      <MemoryRouter initialEntries={[at]}>
        <Routes>
          <Route path="/music" element={<Music />} />
          <Route path="/music/mix/:id" element={<MusicMixPage />} />
          <Route path="/music/artist/:id" element={<MusicArtistPage />} />
        </Routes>
      </MemoryRouter>,
    ),
  )
  await settle()
}
const home = (over = {}) => ({ counts: { tracks: 5, albums: 1, artists: 3 }, scanning: false, recentlyAdded: [], recentlyPlayed: songs(14), mostPlayed: [], ...over })

beforeEach(() => {
  asked = []
  answers = { '/v1/music': home(), '/v1/music/mixes': { mixes: [mix] }, '/v1/music/mixes/repeat': { mix, tracks: songs(9) } }
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.stubGlobal('fetch', vi.fn((url: string) => {
    asked.push(url)
    const body = answers[url.split('?')[0]]
    return Promise.resolve(new Response(JSON.stringify(body ?? (/mixes\/|artists\//.test(url) ? { error: 'mix not found' } : {})), { status: body || !/mixes\/|artists\//.test(url) ? 200 : 404, headers: { 'Content-Type': 'application/json' } }))
  }))
  localStorage.clear()
  session.set({ token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' })
  clearAsyncCache()
  resetPlayerForTests()
  host = document.body.appendChild(document.createElement('div'))
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

const looked = () => $('.mrec--at .mrec__hit').getAttribute('aria-label')

describe("Home's crate of records", () => {
  it('starts at the song played last, named beside it, and a press on another looks at that one', async () => {
    await open('/music')
    expect($('.mstage').getAttribute('aria-label')).toBe('Jump back in')
    expect($('.mstage__title').textContent).toBe('Song 1')
    expect($('.mstage__facts').textContent).toContain('played 3 times')
    // What the library holds stands with the buttons (a line of its own further down was far from everything).
    expect($('.mstage__words .mcounts').textContent).toBe('5 songs3 artists1 album')
    const play = vi.spyOn(player, 'playTracks').mockImplementation(() => {})
    await click($$('.mrec__hit')[2])
    expect($('.mstage__title').textContent).toBe('Song 3')
    expect(play).not.toHaveBeenCalled()
    // The one looked at plays when it is pressed, the crate after it.
    await click($('.mrec--at .mrec__hit'))
    expect(play.mock.calls[0][0].map((t) => t.id)).toEqual(songs(14).map((t) => t.id))
    expect(play.mock.calls[0][1]).toBe(2)
  })

  it('goes round: before the first is the last', async () => {
    await open('/music')
    await click($('[aria-label="The record before"]'))
    expect(looked()).toBe('Play Song 14')
    await click($('[aria-label="The next record"]'))
    expect(looked()).toBe('Play Song 1')
  })

  it('stops at its ends when it holds a few', async () => {
    answers['/v1/music'] = home({ recentlyPlayed: songs(3) })
    await open('/music')
    expect(($('[aria-label="The record before"]') as HTMLButtonElement).disabled).toBe(true)
  })

  it('is stepped through with the arrow keys, the keys staying with the record looked at', async () => {
    await open('/music')
    ;($('.mrec--at .mrec__hit') as HTMLElement).focus()
    await act(async () => { document.activeElement!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true })) })
    expect(looked()).toBe('Play Song 2')
    expect(document.activeElement).toBe($('.mrec--at .mrec__hit'))
    // One stop for the Tab key, not fourteen.
    expect($$('.mrec__hit').filter((b) => b.tabIndex === 0).length).toBe(1)
  })

  it('asks for no picture of a record out of sight', async () => {
    answers['/v1/music'] = home({ recentlyPlayed: songs(20) })
    await open('/music')
    expect($$('.mrec').length).toBe(20)
    expect($$('.mrec__hit img').length).toBe(13)
  })

  it('holds what came in last where nothing was played yet, and nothing at all in a library with neither', async () => {
    answers['/v1/music'] = home({ recentlyPlayed: [], recentlyAdded: [{ kind: 'track', track: song('new') }] })
    await open('/music')
    expect($('.mstage').getAttribute('aria-label')).toBe('New in your library')
    expect($('.mstage__title').textContent).toBe('Song new')
  })
})

describe('the mixes', () => {
  it('are a row on Home, each a way to its page', async () => {
    await open('/music')
    expect($$('.row__title').map((t) => t.textContent)).toContain('Made for you')
    expect($('.mtile__hit[href="/music/mix/repeat"]').getAttribute('aria-label')).toBe('On repeat')
  })

  it('leave no row behind when there are none', async () => {
    answers['/v1/music/mixes'] = { mixes: [] }
    await open('/music')
    expect($$('.row__title').map((t) => t.textContent)).not.toContain('Made for you')
  })

  it('a mix opened is its songs, and Play says what is played', async () => {
    await open('/music/mix/repeat')
    expect($('.mhero__title').textContent).toBe('On repeat')
    expect($$('.trow:not(.trow--head)').length).toBe(9)
    const play = vi.spyOn(player, 'playTracks').mockImplementation(() => {})
    await click($$('button').find((b) => b.textContent!.trim() === 'Play'))
    expect(play.mock.calls[0][2]).toMatchObject({ from: { kind: 'mix', id: 'repeat' } })
  })

  it("one that is not made today says so, with the way to today's", async () => {
    await open('/music/mix/gone')
    expect($('.mempty__title').textContent).toBe('This mix is not made today')
    expect($('.mempty a').getAttribute('href')).toBe('/music')
  })
})

describe('the songs as a wall of covers', () => {
  it('is chosen by its button, kept, and plays from the cover pressed', async () => {
    answers['/v1/music/tracks'] = { tracks: songs(4), total: 4 }
    await open('/music?tab=songs')
    expect($$('.mbrick').length).toBe(0)
    await click($('[aria-label="A wall of covers"]'))
    expect($$('.mbrick').map((b) => b.getAttribute('aria-label'))[1]).toBe('Play Song 2 by Artist 2')
    expect($$('.trow').length).toBe(0)
    expect(localStorage.getItem('roxy.songs')).toBe('wall')
    const play = vi.spyOn(player, 'playTracks').mockImplementation(() => {})
    await click($$('.mbrick')[2])
    expect(play.mock.calls[0][1]).toBe(2)
  })
})

describe("an artist's page", () => {
  const artist = { id: 'ar', name: 'Someone', trackCount: 30, albumCount: 0, favorite: false }
  it('shows their top songs, all of them when asked, and a press plays all either way', async () => {
    answers['/v1/music/artists/ar'] = { artist, albums: [], tracks: songs(30) }
    await open('/music/artist/ar')
    expect($$('.trow:not(.trow--head)').length).toBe(10)
    expect($('.mhero__facts').textContent).toContain('90 plays')
    const play = vi.spyOn(player, 'playTracks').mockImplementation(() => {})
    await click($$('.trow:not(.trow--head) .trow__n')[1])
    expect(play.mock.calls[0][0].length).toBe(30)
    await click($('.mshowall'))
    expect($$('.trow:not(.trow--head)').length).toBe(30)
    expect($$('.mshowall').length).toBe(0)
  })

  it('has a wall of their covers when there are enough of them', async () => {
    answers['/v1/music/artists/ar'] = { artist, albums: [], tracks: songs(3) }
    await open('/music/artist/ar')
    expect($$('.mwall').length).toBe(0)
    clearAsyncCache()
    await act(async () => root.render(null))
    answers['/v1/music/artists/ar'] = { artist, albums: [], tracks: songs(4) }
    await open('/music/artist/ar')
    expect($$('.mwall').length).toBe(1)
  })
})

// Drew 2026-12-30: "I'd like to see the version with tabs below the hero".
describe("the library's tabs", () => {
  const before = (a: Element, b: Element) => !!(a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING)
  it("stand under Home's stage and over its rows, and come first on every other tab", async () => {
    await open('/music')
    const tabs = document.querySelector('.mtop')!
    expect(before(document.querySelector('.mstage')!, tabs)).toBe(true)
    expect(before(tabs, document.querySelector('.row')!)).toBe(true)
    const songs = Array.from(document.querySelectorAll<HTMLElement>('.mtabs button')).find((b) => b.textContent === 'Songs')!
    songs.focus()
    await act(async () => songs.click())
    expect(document.querySelector('.mstage')).toBeNull()
    // The same tabs, moved: the keyboard is still on the one pressed.
    expect(document.querySelector('.mtop')).toBe(tabs)
    expect(document.activeElement).toBe(songs)
  })

  it('keep the search box, and what is typed in it, when the stage makes way for what is found', async () => {
    await open('/music')
    answers['/v1/music/search'] = { artists: [], albums: [], tracks: songs(2) }
    const input = document.querySelector<HTMLInputElement>('.music__search input')!
    input.focus()
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, 'spark')
      input.dispatchEvent(new Event('input', { bubbles: true }))
      await new Promise((r) => setTimeout(r, 300))
    })
    expect(document.querySelector('.mstage')).toBeNull()
    expect(document.querySelector('.mfound')!.textContent).toContain('spark')
    expect(document.activeElement).toBe(input)
  })
})
