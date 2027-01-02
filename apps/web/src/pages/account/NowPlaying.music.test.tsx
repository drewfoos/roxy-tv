// @vitest-environment jsdom
// "Now playing" with someone listening: a song's card beside a film's.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ActiveSession, ActiveSessions } from '../../api/admin'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const answer = vi.hoisted(() => ({ now: { sessions: [], converting: 0, convertingMax: 2, encoder: 'Software (CPU)' } as unknown }))
vi.mock('../../api/client', async (real) => {
  const actual = await real<typeof import('../../api/client')>()
  return { ...actual, api: { ...actual.api, activeSessions: vi.fn(async () => answer.now) } }
})

import { clearAsyncCache } from '../../hooks/useAsync'
import { cardOf, NowPlayingPage } from './NowPlaying'

const cover = '0123456789abcdef0123456789abcdef01234567'
const song = (over: Partial<ActiveSession> = {}): ActiveSession =>
  ({
    id: 'dev1:music',
    kind: 'music',
    state: 'playing',
    positionMs: 61_000,
    durationMs: 200_000,
    ageMs: 0,
    startedAt: '2026-12-08T10:00:00Z',
    track: { id: 't1', title: 'Apple', artist: 'Ann', artistId: 'ar1', albumId: 'al1', album: 'Red', art: cover, durationMs: 200_000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '' },
    user: { id: 'u', name: 'alice' },
    profile: { id: 'p', name: 'Alice' },
    device: { name: 'Desk', client: 'roxy-web', network: 'home' },
    play: { method: 'direct', sending: true, container: 'mp3', audio: { codec: 'mp3', channels: 2 } },
    ...over,
  }) as ActiveSession
const film: ActiveSession = {
  id: 'dev1',
  kind: 'video',
  state: 'paused',
  positionMs: 600_000,
  durationMs: 6_000_000,
  ageMs: 0,
  startedAt: '2026-12-08T09:00:00Z',
  item: { id: 'm1', type: 'movie', title: 'A Film', images: {} } as never,
  user: { id: 'u', name: 'alice' },
  profile: { id: 'p', name: 'Alice' },
  device: { name: 'Desk', client: 'roxy-web', network: 'home' },
  play: { method: 'direct', sending: false },
}

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  clearAsyncCache()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})
const open = async (sessions: ActiveSession[]) => {
  answer.now = { sessions, converting: 0, convertingMax: 2, encoder: 'Software (CPU)' } satisfies ActiveSessions
  await act(async () =>
    root.render(
      <MemoryRouter>
        <NowPlayingPage />
      </MemoryRouter>,
    ),
  )
  await act(async () => {})
}
const cards = () => Array.from(host.querySelectorAll<HTMLElement>('.np-card'))
const text = (el: Element | null | undefined) => el?.textContent?.replace(/\s+/g, ' ').trim() ?? ''

describe('Now Playing with music', () => {
  it('shows a song as a card of its own: its cover, name and artist, who listens and how it is sent', async () => {
    await open([song()])
    const [card] = cards()
    expect(card.className).toContain('np-card--song')
    expect(text(card.querySelector('.np-card__title'))).toBe('Apple')
    expect(text(card.querySelector('.np-card__over'))).toBe('Ann')
    expect(card.querySelector('.np-card__title a')!.getAttribute('href')).toBe('/music/album/al1')
    const img = card.querySelector<HTMLImageElement>('.np-card__art--cover img')!
    expect(img.getAttribute('src')).toMatch(new RegExp('^/v1/music/art/' + cover + '\\?w=\\d+$'))
    expect(text(card.querySelector('.np-state'))).toBe('Playing')
    expect(text(card.querySelector('.np-card__clock'))).toBe('1:01 / 3:20')
    expect(text(card.querySelector('.np-who__text b'))).toContain('Alice')
    expect(text(card.querySelector('.np-method'))).toBe('Direct play')
    expect(text(card.querySelector('.np-track'))).toBe('AudioMP3 stereo')
    expect(card.querySelector('.np-track__to')).toBeNull()
  })

  it('says what a converted song is sent as, and why', async () => {
    await open([song({ play: { method: 'convert', sending: false, reason: 'The player asked for Opus instead of the file as it is.', audio: { codec: 'flac', channels: 2, to: { codec: 'opus', bitrateK: 96 } } } })])
    const [card] = cards()
    expect(text(card.querySelector('.np-method'))).toBe('Converted')
    expect(text(card.querySelector('.np-play__head p'))).toBe('The player asked for Opus instead of the file as it is.')
    expect(text(card.querySelector('.np-track'))).toBe('AudioFLAC stereo→Opus · 96 kbps')
    expect(card.className).toContain('np-card--by-convert')
  })

  it('lists a song beside a film on the same device, and counts both', async () => {
    await open([song(), film])
    expect(cards().map((c) => text(c.querySelector('.np-card__title')))).toEqual(['Apple', 'A Film'])
    expect(cards()[1].className).not.toContain('np-card--song')
    expect(cards()[1].querySelector('.np-card__art--cover')).toBeNull()
    expect(text(host.querySelector('.np-stat__value'))).toBe('2')
    expect(text(host.querySelector('.np-stat__sub'))).toBe('1 playing, 1 paused')
  })

  it('a song with no album leads to its artist; one with no cover shows its name', async () => {
    const t = { ...song().track!, albumId: undefined, art: undefined }
    await open([song({ track: t })])
    const [card] = cards()
    expect(card.querySelector('.np-card__title a')!.getAttribute('href')).toBe('/music/artist/ar1')
    expect(card.querySelector('.np-card__art img')).toBeNull()
    expect(text(card.querySelector('.np-card__noart'))).toBe('Apple')
  })

  it('draws nothing for an answer it cannot show, and the rest all the same', async () => {
    await open([song({ track: undefined }), { ...film, item: undefined }, film])
    expect(cards().map((c) => text(c.querySelector('.np-card__title')))).toEqual(['A Film'])
  })

  it('reads a server that names no kind as video', () => {
    expect(cardOf({ ...film, kind: undefined })?.title).toBe('A Film')
    expect(cardOf({ ...song(), kind: undefined })).toBeNull() // no item: nothing to show
    expect(cardOf(song())?.square).toBe(true)
    expect(cardOf(film)?.square).toBe(false)
  })

  it("asks for a profile's picture only when the profile has one", async () => {
    await open([song(), { ...film, profile: { id: 'p2', name: 'Bea', hasAvatar: true, avatarKey: 'k1' } }])
    const [mine, hers] = cards().map((c) => c.querySelector('.np-who .avatar')!)
    // No picture: the initial alone, and nothing asked of the server (it would answer 404).
    expect(mine.querySelector('img')).toBeNull()
    expect(mine.textContent).toBe('A')
    expect(hers.querySelector('img')!.getAttribute('src')).toMatch(/^\/v1\/me\/profiles\/p2\/avatar\?w=\d+&v=k1$/)
  })

  it('says what the page is for with nobody watching or listening', async () => {
    await open([])
    expect(text(host.querySelector('.np-empty'))).toContain('When someone starts watching or listening')
  })

  it('shows a podcast and an audiobook the same way: its cover, its show or writer, and its page', async () => {
    const item = { id: 'e1', kind: 'episode', title: 'Time Flies', showId: 's1', showTitle: '99% Invisible', image: 'k1' }
    const of = (listen: unknown) => song({ id: 'dev1:listen', kind: 'listen', track: undefined, listen } as never)
    await open([of(item), of({ id: 'b1', kind: 'book', title: 'Alice', author: 'Lewis Carroll' })])
    const [ep, bk] = cards()
    expect(text(ep.querySelector('.np-card__title'))).toBe('Time Flies')
    expect(text(ep.querySelector('.np-card__over'))).toBe('99% Invisible')
    expect(ep.querySelector('.np-card__title a')!.getAttribute('href')).toBe('/podcasts/item/e1')
    expect(ep.querySelector('.np-card__art--cover img')!.getAttribute('src')).toMatch(/^\/v1\/listen\/art\/k1\?w=\d+$/)
    expect(text(bk.querySelector('.np-card__over'))).toBe('Lewis Carroll')
    expect(text(bk.querySelector('.np-card__noart'))).toBe('Alice')
  })
})
