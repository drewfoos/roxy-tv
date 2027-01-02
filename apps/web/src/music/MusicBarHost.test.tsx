// @vitest-environment jsdom
// The bar as the app draws it (MusicBarHost): it is one bar for the whole visit. The tests
// of the bar itself draw <MusicBar /> directly and cannot see what its host does to it.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from './fakeAudio'
import { MusicBarHost } from './MusicBarHost'
import { ListenBarHost } from '../listen/ListenBarHost'
import { episode, FakeServer } from '../listen/fakeServer'
import { listenPlayer, resetListenForTests } from '../listen/player'
import { musicPrefs } from './prefs'
import { player, resetPlayerForTests } from './player'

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
const all = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const button = (label: string) => all('button').find((b) => b.getAttribute('aria-label') === label) ?? null
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const settle = async () => { for (let i = 0; i < 6; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }
/** The bar is fetched when there is something to play: wait for it to be there. */
const barThere = async () => { for (let i = 0; i < 200 && !one('.mbar'); i++) await act(async () => { await new Promise((r) => setTimeout(r, 20)) }) }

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
  window.history.replaceState(null, '', '/')
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

const app = (at = '/music') =>
  act(async () =>
    root.render(
      <MemoryRouter initialEntries={[at]}>
        <Routes>
          <Route path="*" element={<p>page</p>} />
        </Routes>
        <MusicBarHost />
      </MemoryRouter>,
    ),
  )

describe('the bar, as the app draws it', () => {
  it('keeps the queue open through a song change', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await app()
    await barThere()
    await click(button('Queue'))
    expect(one('.mqueue')).not.toBeNull()
    await act(async () => player.next())
    await settle()
    expect(one('.mbar__title')!.textContent).toBe('Song b')
    expect(one('.mqueue'), 'the queue drawer after the next song').not.toBeNull()
  })

  it('keeps "now playing" open through a song change, and the address follows the song', async () => {
    window.history.replaceState(null, '', '/music/album/al')
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await app('/music/album/al')
    await barThere()
    await click(one('.mbar__cover'))
    expect(one('.mnow')).not.toBeNull()
    expect(window.location.pathname).toBe('/music/song/a')
    await act(async () => player.next())
    await settle()
    await act(async () => { await new Promise((r) => setTimeout(r, 300)) })
    expect(one('.mnow'), '"now playing" after the next song').not.toBeNull()
    expect(window.location.pathname).toBe('/music/song/b')
  })

  it("closes an entry's menu in the queue when that place holds another song (an entry was taken out above it)", async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await app()
    await barThere()
    await click(button('Queue'))
    const more = Array.from(one('.mqueue')!.querySelectorAll<HTMLElement>('button')).find((b) => b.getAttribute('aria-label') === 'More for Song b')
    await click(more ?? null)
    await settle()
    const items = () => all('[role="menuitem"]').map((b) => b.textContent!.trim())
    expect(items()).toContain('Remove from the queue')
    // The first entry goes: the second place now holds "Song c", and the menu was "Song b"'s.
    await act(async () => player.remove(0))
    await settle()
    expect(items()).toEqual([])
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['b', 'c'])
  })

  it('gives the page its address back when the queue is cleared with "now playing" open', async () => {
    window.history.replaceState(null, '', '/music/album/al')
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await app('/music/album/al')
    await barThere()
    await click(one('.mbar__cover'))
    expect(window.location.pathname).toBe('/music/song/a')
    await act(async () => player.clear())
    await settle()
    expect(one('.mbar')).toBeNull()
    expect(window.location.pathname, 'the address after the bar went').toBe('/music/album/al')
  })

  it('closes "now playing" when a link in it is followed, also one to the page that is under it', async () => {
    window.history.replaceState(null, '', '/music/album/al')
    const onAlbum = [{ ...song('a'), albumId: 'al', album: 'The Album' }, song('b')]
    await act(async () => player.playTracks(onAlbum, 0, { shuffle: false }))
    await app('/music/album/al')
    await barThere()
    await click(one('.mbar__cover'))
    const link = one('.mnow a[href="/music/album/al"]')
    expect(link, 'the album\'s name in "now playing"').not.toBeNull()
    await click(link)
    await act(async () => { await new Promise((r) => setTimeout(r, 400)) })
    expect(one('.mnow'), '"now playing" after its link to the page under it was pressed').toBeNull()
  })

  it('is the same bar from song to song: what it holds is not made anew', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await app()
    await barThere()
    const bar = one('.mbar')
    await act(async () => player.next())
    await settle()
    expect(one('.mbar')).toBe(bar)
  })

  it('gives its place to a podcast that is started, and takes it back with the next song', async () => {
    new FakeServer(episode('x'))
    resetListenForTests()
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await act(async () =>
      root.render(
        <MemoryRouter initialEntries={['/music']}>
          <MusicBarHost />
          <ListenBarHost />
        </MemoryRouter>,
      ),
    )
    await barThere()
    const bars = () => all('.mbar').map((b) => b.querySelector('.mbar__title')?.textContent)
    expect(bars()).toEqual(['Song a'])
    await act(async () => listenPlayer.play('x'))
    await settle()
    for (let i = 0; i < 100 && !one('.lbar'); i++) await settle()
    expect(bars()).toEqual(['Episode x'])
    expect(player.get().playing).toBe(false)
    expect(document.body.classList.contains('has-mbar')).toBe(true)
    await act(async () => player.toggle())
    await settle()
    expect(bars()).toEqual(['Song a'])
    expect(listenPlayer.get().playing).toBe(false)
    expect(document.body.classList.contains('has-mbar')).toBe(true)
    // The podcast put away leaves the music's bar where it is.
    await act(async () => void listenPlayer.close())
    await settle()
    expect(bars()).toEqual(['Song a'])
    resetListenForTests()
  })
})
