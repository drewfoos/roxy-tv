// @vitest-environment jsdom
// The browser's own history under "now playing" (a real BrowserRouter: the bar's other
// tests draw it in a router that keeps its history to itself). While the panel is open
// the address bar holds the song's address in place of the page's; found by an audit
// (2026-12-13): an entry of the history that was left while it held that address kept it.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { BrowserRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from './fakeAudio'
import { MusicBarHost } from './MusicBarHost'
import { musicPrefs } from './prefs'
import { forgetLentAddresses } from './links'
import { player, resetPlayerForTests } from './player'
import { MusicSongPage } from '../pages/Music'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const song = (id: string): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Artist ' + id, artistId: 'artist-' + id, artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000, container: 'mp3', codec: 'mp3', bitrate: 320000, lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '',
})
const list = [song('a'), song('b'), song('c')]

let host: HTMLDivElement
let root: Root
const one = (sel: string) => document.body.querySelector<HTMLElement>(sel)
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 })) })
const wait = (ms: number) => act(async () => { await new Promise((r) => setTimeout(r, ms)) })
const barThere = async () => { for (let i = 0; i < 200 && !one('.mbar'); i++) await wait(20) }

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string }) => {
      const method = init?.method ?? 'GET'
      const body = url === '/v1/music' ? { counts: { tracks: 3, albums: 0, artists: 3 }, scanning: false } : url === '/v1/music/playlists' ? { playlists: [] } : {}
      return Promise.resolve({ ok: true, status: method === 'GET' ? 200 : 204, headers: { get: () => 'application/json' }, json: async () => body, text: async () => (method === 'GET' ? JSON.stringify(body) : '') })
    }),
  )
  localStorage.clear()
  session.set(S)
  clearAsyncCache()
  resetPlayerForTests()
  forgetLentAddresses()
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
  document.documentElement.className = ''
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

let routerAt = ''
function Where() {
  routerAt = useLocation().pathname
  return <p>page {routerAt}</p>
}

describe('the history under "now playing"', () => {
  it('leads back to the page that was left when a link in "now playing" was followed', async () => {
    window.history.replaceState(null, '', '/music/album/al')
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await act(async () =>
      root.render(
        <BrowserRouter>
          <Routes>
            <Route path="/music/song/:id" element={<MusicSongPage />} />
            <Route path="*" element={<Where />} />
          </Routes>
          <MusicBarHost />
        </BrowserRouter>,
      ),
    )
    await barThere()
    expect(routerAt).toBe('/music/album/al')
    await click(one('.mbar__cover'))
    expect(window.location.pathname).toBe('/music/song/a')
    const link = one('.mnow__artist a')
    expect(link?.getAttribute('href')).toBe('/music/artist/artist-a')
    await click(link)
    await wait(400)
    expect(one('.mnow')).toBeNull()
    expect(window.location.pathname).toBe('/music/artist/artist-a')
    expect(routerAt).toBe('/music/artist/artist-a')
    // Back: where does the browser (and the router) land?
    await act(async () => { window.history.back(); await new Promise((r) => setTimeout(r, 200)) })
    expect(window.location.pathname, 'the page the person was on before the link').toBe('/music/album/al')
    expect(routerAt).toBe('/music/album/al')
  })

  it('shows the page again, not the song, after Back with "now playing" open and then Forward', async () => {
    window.history.replaceState(null, '', '/first')
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await act(async () =>
      root.render(
        <BrowserRouter>
          <Routes>
            <Route path="/music/song/:id" element={<MusicSongPage />} />
            <Route path="*" element={<Where />} />
          </Routes>
          <MusicBarHost />
        </BrowserRouter>,
      ),
    )
    await barThere()
    // An ordinary in-app step to an album's page.
    await act(async () => { window.history.pushState({ idx: 1, key: 'k1', usr: null }, '', '/music/album/al'); window.dispatchEvent(new PopStateEvent('popstate', { state: window.history.state })) })
    await wait(50)
    expect(routerAt).toBe('/music/album/al')
    await click(one('.mbar__cover'))
    expect(window.location.pathname).toBe('/music/song/a')
    await act(async () => { window.history.back(); await new Promise((r) => setTimeout(r, 200)) })
    expect(window.location.pathname).toBe('/first')
    await act(async () => { window.history.forward(); await new Promise((r) => setTimeout(r, 200)) })
    await wait(50)
    expect(window.location.pathname, 'the album page the person was on').toBe('/music/album/al')
    expect(routerAt).toBe('/music/album/al')
    expect(one('.mnow'), '"now playing" is not opened by coming back').toBeNull()
  })
})
