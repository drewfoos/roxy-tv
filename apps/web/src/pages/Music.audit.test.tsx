// @vitest-environment jsdom
// What an audit of the music's pages found (2026-12-13): a song's own address.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from '../music/fakeAudio'
import { musicPrefs } from '../music/prefs'
import { player, resetPlayerForTests } from '../music/player'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))

import { Music, MusicSongPage } from './Music'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const song = (id: string, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Artist ' + id, artistId: 'artist-' + id, artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000, container: 'mp3', codec: 'mp3', bitrate: 320000, lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})

let host: HTMLDivElement
let root: Root
let idsFail = false
const settle = async () => { for (let i = 0; i < 8; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }

beforeEach(() => {
  idsFail = false
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string }) => {
      const method = init?.method ?? 'GET'
      const path = url.split('?')[0]
      let status = 200
      let body: unknown = {}
      if (path === '/v1/music') body = { counts: { tracks: 5, albums: 1, artists: 3 }, scanning: false, recentlyAdded: [], recentlyPlayed: [], mostPlayed: [] }
      else if (path === '/v1/music/search') body = { tracks: [], albums: [], artists: [] }
      else if (path === '/v1/music/tracks' && !url.includes('ids=')) body = { tracks: [], total: 0 }
      else if (path === '/v1/music/tracks' && url.includes('ids=')) {
        if (idsFail) { status = 500; body = { error: 'no' } } else body = { tracks: [song('k1'), song('k2'), song('k3')], total: 3 }
      } else if (path.startsWith('/v1/music/tracks/') && path.split('/').length === 5) body = song(path.split('/')[4])
      else if (path === '/v1/music/playlists') body = { playlists: [] }
      else if (path === '/v1/music/albums') body = { albums: [], total: 0 }
      else if (path === '/v1/music/artists') body = { artists: [], total: 0 }
      return Promise.resolve({ ok: status < 400, status, headers: { get: () => 'application/json' }, json: async () => body, text: async () => (method === 'GET' ? JSON.stringify(body) : '') })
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
  document.querySelectorAll('.mtoast').forEach((t) => t.remove())
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('a song\'s link opened while the kept queue cannot be read', () => {
  it('waits for the kept queue: the song is not written down over it', async () => {
    const kept = { ids: ['k1', 'k2', 'k3'], index: 1, position: 42, shuffle: false, repeat: 'off', volume: 1, muted: false }
    localStorage.setItem('roxy.music.p', JSON.stringify(kept))
    idsFail = true
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={['/music/song/x']}>
          <Routes>
            <Route path="/music/song/:id" element={<MusicSongPage />} />
            <Route path="*" element={<p>elsewhere</p>} />
          </Routes>
        </MemoryRouter>,
      ),
    )
    await settle()
    await act(async () => { await new Promise((r) => setTimeout(r, 600)) }) // past the save's delay
    expect(player.get().queue.tracks.map((t) => t.id), 'nothing is put into a queue that was not read').toEqual([])
    expect(JSON.parse(localStorage.getItem('roxy.music.p')!)).toEqual(kept)
    // The server answers again: the kept queue comes back, and the song is cued in it.
    idsFail = false
    await act(async () => { connection.failed(); connection.answered() })
    await settle()
    await act(async () => { await new Promise((r) => setTimeout(r, 700)) })
    await settle()
    expect(player.get().queue.tracks.map((t) => t.id).sort()).toEqual(['k1', 'k2', 'k3', 'x'])
    expect(player.get().queue.tracks[player.get().queue.index].id).toBe('x')
    expect(player.get().playing).toBe(false)
  })
})

describe('the search box', () => {
  it('puts what was typed into the address as it is then: a tab pressed within the moment it waits is kept', async () => {
    let at = ''
    function Where() {
      at = useLocation().search
      return null
    }
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={['/music']}>
          <Routes>
            <Route path="/music" element={<><Music /><Where /></>} />
          </Routes>
        </MemoryRouter>,
      ),
    )
    await settle()
    const input = document.body.querySelector('.music__search input') as HTMLInputElement
    expect(input).not.toBeNull()
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, 'x')
      input.dispatchEvent(new Event('input', { bubbles: true }))
    })
    // Within the moment the search waits behind the typing.
    const albums = Array.from(document.body.querySelectorAll<HTMLElement>('[role="tab"]')).find((b) => b.textContent!.trim() === 'Albums')!
    await act(async () => { albums.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
    expect(at).toContain('tab=albums')
    await act(async () => { await new Promise((r) => setTimeout(r, 350)) })
    expect(at).toContain('q=x')
    expect(at, 'the tab that was pressed').toContain('tab=albums')
  })
})

describe("the library's tabs, with the keyboard", () => {
  it('are one stop for Tab; the arrows, Home and End go along them, and the tab gone to opens', async () => {
    let at = ''
    function Where() {
      at = useLocation().search
      return null
    }
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={['/music?tab=songs&sort=year']}>
          <Routes>
            <Route path="/music" element={<><Music /><Where /></>} />
          </Routes>
        </MemoryRouter>,
      ),
    )
    await settle()
    const tabs = () => Array.from(document.body.querySelectorAll<HTMLElement>('.mtabs [role="tab"]'))
    const chosen = () => tabs().find((t) => t.getAttribute('aria-selected') === 'true')!
    const key = async (name: string) => {
      await act(async () => { document.activeElement!.dispatchEvent(new KeyboardEvent('keydown', { key: name, bubbles: true, cancelable: true })) })
      await settle()
    }
    expect(chosen().textContent!.trim()).toBe('Songs')
    expect(tabs().filter((t) => t.tabIndex === 0)).toEqual([chosen()])
    const panel = document.body.querySelector('[role="tabpanel"]')!
    expect(panel.getAttribute('aria-labelledby')).toBe(chosen().id)
    expect(chosen().getAttribute('aria-controls')).toBe(panel.id)
    chosen().focus()
    await key('ArrowRight')
    // The tab gone to opens as itself: the order chosen in the one before is not carried along.
    expect(chosen().textContent!.trim()).toBe('Artists')
    expect(document.activeElement).toBe(chosen())
    expect(at).toBe('?tab=artists')
    await key('Home')
    expect(chosen().textContent!.trim()).toBe('Home')
    expect(at).toBe('')
    await key('ArrowLeft')
    expect(chosen()).toBe(tabs().at(-1))
    await key('End')
    expect(chosen()).toBe(tabs().at(-1))
  })
})
