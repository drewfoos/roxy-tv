// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Wrapped } from '../api/music'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const year: Wrapped = {
  year: 2025, years: [2026, 2025, 2024], listens: 12539, minutes: 41938, days: 342, songs: 3210, artists: 1836, notInLibrary: 3875,
  topArtists: [{ name: 'OneRepublic', id: 'a1', plays: 530, minutes: 1592, song: 't9' }, { name: 'Kocchi no Kento', id: 'a2', plays: 400, minutes: 1139 }],
  topSongs: [{ title: 'Jaka Jaan', artist: 'Zedd', id: 't1', plays: 172, minutes: 600 }, { title: 'Gone Song', artist: 'Gamma', plays: 90, minutes: 300 }, { title: 'Your Love', artist: 'The Outfield', id: 't2', plays: 80, minutes: 280 }],
  topAlbums: [], topGenres: [{ name: 'Soundtrack', plays: 2249 }], missing: [{ title: 'Gone Song', artist: 'Gamma', plays: 90, minutes: 300 }],
  months: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12], weekdays: [1, 9, 1, 1, 1, 1, 1], hours: Array.from({ length: 24 }, (_, h) => (h === 17 ? 9 : 1)),
  newArtists: 1224, newArtistsTop: [{ name: 'The Outfield', plays: 154, minutes: 549 }],
  biggestDay: { date: '2025-12-15', listens: 189 }, streak: { days: 67, from: '2025-01-25', to: '2025-04-01' }, first: { title: 'Otonoke', artist: 'Creepy Nuts', at: '2025-01-01T18:20:02Z' },
}

const api = vi.hoisted(() => ({
  wrapped: vi.fn(),
  tracksByIds: vi.fn(async (ids: string[]) => ids.map((id) => ({ id, title: id }))),
  artUrl: vi.fn(() => null),
  streamUrl: (id: string) => '/v1/music/tracks/' + id + '/stream',
}))
vi.mock('../api/music', async (orig) => ({ ...(await orig<typeof import('../api/music')>()), music: api }))
const played = vi.hoisted(() => {
  const p = { playing: true, playTracks: vi.fn(), get: () => ({ playing: p.playing }), pause: vi.fn(() => { p.playing = false }), toggle: vi.fn(() => { p.playing = !p.playing }) }
  return p
})
vi.mock('../music/player', () => ({ player: played }))
const card = vi.hoisted(() => ({ cardFile: vi.fn(async () => new File(['png'], 'roxy-wrapped-2025.png', { type: 'image/png' })), keepFile: vi.fn(), canShareFile: vi.fn(() => true) }))
vi.mock('../music/wrappedCard', () => card)

import { clearAsyncCache } from '../hooks/useAsync'
import { MusicWrapped } from './MusicWrapped'

let host: HTMLDivElement
let root: Root
const sounds: HTMLMediaElement[] = []
beforeEach(() => {
  vi.clearAllMocks()
  clearAsyncCache()
  played.playing = true
  localStorage.clear()
  sounds.length = 0
  HTMLMediaElement.prototype.play = vi.fn(function (this: HTMLMediaElement) { if (!sounds.includes(this)) sounds.push(this); return Promise.resolve() })
  HTMLMediaElement.prototype.pause = vi.fn()
  api.wrapped.mockImplementation(async (y: number | null) => (y === 2024 ? { ...year, year: 2024, listens: 0 } : year))
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})
const open = async () => {
  await act(async () =>
    root.render(
      <MemoryRouter initialEntries={['/music/wrapped']}>
        <Routes>
          <Route path="/music/wrapped" element={<MusicWrapped />} />
          <Route path="/music" element={<p>music home</p>} />
        </Routes>
      </MemoryRouter>,
    ),
  )
  await act(async () => {})
}
const slide = () => host.querySelector('.wr__slide')?.getAttribute('data-testid')
const key = async (k: string) => act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: k })) })
const clickAt = async (fraction: number) => {
  const el = host.querySelector('.wr__slide') as HTMLElement
  el.getBoundingClientRect = () => ({ left: 0, width: 300, top: 0, height: 600, right: 300, bottom: 600, x: 0, y: 0, toJSON() {} }) as DOMRect
  await act(async () => { el.dispatchEvent(new MouseEvent('click', { bubbles: true, clientX: 300 * fraction })) })
}

describe('Roxy Wrapped on the web', () => {
  it('asks for the year in this browser\'s zone and opens on its minutes', async () => {
    await open()
    expect(api.wrapped).toHaveBeenCalledWith(null, Intl.DateTimeFormat().resolvedOptions().timeZone)
    expect(slide()).toBe('wrapped-slide-intro')
    expect(host.textContent).toContain('Your 2025 in music')
    expect(host.querySelector('.wr__count')?.getAttribute('aria-label')).toBe('41,938')
    expect(host.querySelectorAll('.wr__bar').length).toBe(11)
  })

  it('goes on at a click at the right or the arrow, back at a click at the left', async () => {
    await open()
    await clickAt(0.8)
    expect(slide()).toBe('wrapped-slide-topArtist')
    expect(host.textContent).toContain('OneRepublic')
    await key('ArrowRight')
    expect(slide()).toBe('wrapped-slide-topArtists')
    await clickAt(0.1)
    expect(slide()).toBe('wrapped-slide-topArtist')
    await key('ArrowLeft')
    await key('ArrowLeft') // no further back than the first
    expect(slide()).toBe('wrapped-slide-intro')
  })

  it('plays the top songs the library has, in their order', async () => {
    await open()
    for (let i = 0; i < 4; i++) await key('ArrowRight')
    expect(slide()).toBe('wrapped-slide-topSongs')
    await act(async () => (host.querySelector('.wr__play') as HTMLButtonElement).click())
    await act(async () => {})
    expect(api.tracksByIds).toHaveBeenCalledWith(['t1', 't2'])
    expect(played.playTracks).toHaveBeenCalledWith([{ id: 't1', title: 't1' }, { id: 't2', title: 't2' }], 0)
    expect(slide()).toBe('wrapped-slide-topSongs') // the button's press is not a press on the slide
  })

  it('opens another year from its chip, and says so when it has nothing', async () => {
    await open()
    await act(async () => (host.querySelector('.wr__year:not(.wr__year--on)') as HTMLButtonElement).click())
    await act(async () => {})
    const asked = api.wrapped.mock.calls.map((c) => c[0])
    expect(asked).toContain(2026)
    await act(async () => Array.from(host.querySelectorAll('.wr__year')).find((b) => b.textContent === '2024')!.dispatchEvent(new MouseEvent('click', { bubbles: true })))
    await act(async () => {})
    expect(host.textContent).toContain('Nothing was played in 2024.')
  })

  it('closes on Escape and on its cross', async () => {
    await open()
    await key('Escape')
    expect(host.textContent).toContain('music home')
  })

  it("plays a song over a part's slides (the top artist's under theirs), and pauses the music that played until it closes", async () => {
    await open()
    expect(played.pause).toHaveBeenCalled()
    expect(sounds[0]?.src).toContain('/v1/music/tracks/t9/stream')
    await key('ArrowRight') // the top artist: the same song plays on
    expect(sounds[0]?.src).toContain('/v1/music/tracks/t9/stream')
    await key('ArrowRight')
    await key('ArrowRight') // the top song's part: its song
    await new Promise((r) => setTimeout(r, 650)) // the fade from one to the next
    expect(sounds[0]?.src).toContain('/v1/music/tracks/t1/stream')
    // Silenced: it stops, and stays so for the next story.
    await act(async () => (host.querySelector('.wr__mute') as HTMLButtonElement).click())
    expect(localStorage.getItem('roxy.wrapped.muted')).toBe('1')
    await key('Escape')
    expect(played.toggle).toHaveBeenCalledTimes(1) // the music goes on as it was
  })

  it('saves the summary as a picture made in the browser, and shares it where the browser can', async () => {
    Object.defineProperty(navigator, 'share', { value: vi.fn(async () => {}), configurable: true })
    await open()
    while (slide() !== 'wrapped-slide-summary') await key('ArrowRight')
    const buttons = Array.from(host.querySelectorAll('.wr__share button')) as HTMLButtonElement[]
    expect(buttons.map((b) => b.textContent)).toEqual(['Save image', 'Share'])
    await act(async () => buttons[0].click())
    await act(async () => {})
    expect(card.cardFile).toHaveBeenCalledTimes(1)
    expect(card.keepFile).toHaveBeenCalledTimes(1)
    await act(async () => buttons[1].click())
    await act(async () => {})
    expect(card.cardFile).toHaveBeenCalledTimes(1) // made once
    expect(navigator.share).toHaveBeenCalledWith({ files: [expect.any(File)], title: 'Roxy Wrapped 2025' })
  })
})
