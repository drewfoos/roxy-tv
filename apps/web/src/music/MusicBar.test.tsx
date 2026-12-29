// @vitest-environment jsdom
import { act, useEffect } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { forgetShapes, LEAVE_MS, MusicBar, nowCoverSize, nowPlayingLine, nowScale, lyricDraws } from './MusicBar'
import { SLIDE_MS } from './Reorder'
import { waveBars, wavePath } from './wave'
import { openNowPlaying } from './links'
import { MusicBarHost } from './MusicBarHost'
import { addedDay, AlbumTile, ArtistTile, PlaylistTile, TrackList } from './Parts'
import { toast } from './toast'
import { currentTrack, player, resetPlayerForTests } from './player'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// The Milkdrop pictures are a part of their own (its own tests: Milkdrop.test.tsx): here
// a stand-in says when the panel shows it, and hands it a picture's name.
vi.mock('./Milkdrop', async () => {
  const { createElement, useEffect } = await import('react')
  return {
    Milkdrop: ({ onName }: { onName?: (name: string) => void }) => {
      useEffect(() => onName?.('A picture by somebody'), []) // eslint-disable-line react-hooks/exhaustive-deps
      return createElement('canvas', { className: 'mviz__canvas', 'data-milkdrop': '1' })
    },
  }
})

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
const flac = song('hi', { title: 'Hi-Res Song', codec: 'flac', container: 'flac', lossless: true, bitDepth: 24, sampleRate: 96000, albumId: 'al', album: 'The Album', lyrics: 'lrc' })
const list = [song('a'), song('b'), flac]

let host: HTMLDivElement
let root: Root
let calls: { method: string; url: string; body?: unknown }[]
let playlists: { id: string; name: string; trackCount: number; durationMs: number; art: string[] }[]
let failFavorite = false
// Menus and small windows are drawn into the page's body, beside the host.
const $ = (sel: string) => document.body.querySelector<HTMLElement>(sel)
const $$ = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const item = (text: string) => $$('.menu [role="menuitem"]').find((b) => b.textContent!.trim().startsWith(text)) ?? null
const button = (label: string) => $$('button').find((b) => b.getAttribute('aria-label') === label) ?? null
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const settle = () => act(async () => { await Promise.resolve(); await Promise.resolve(); await Promise.resolve() })

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  calls = []
  playlists = [{ id: 'pl1', name: 'Morning', trackCount: 4, durationMs: 1, art: [] }]
  failFavorite = false
  vi.stubGlobal('Audio', FakeAudio)
  // jsdom has no canvas to draw on.
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
  // jsdom plays nothing: here the browser plays every file as it is.
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  forgetShapes()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string; body?: string }) => {
      const method = init?.method ?? 'GET'
      calls.push({ method, url, body: init?.body ? JSON.parse(init.body) : undefined })
      if (url === '/v1/music/playlists' && method === 'POST') {
        const made = { id: 'new', name: (JSON.parse(init!.body!) as { name: string }).name, trackCount: 0, durationMs: 0, art: [] }
        return Promise.resolve({ ok: true, status: 201, headers: { get: () => 'application/json' }, json: async () => made, text: async () => JSON.stringify(made) })
      }
      if (url.includes('/favorites/') && failFavorite) return Promise.resolve({ ok: false, status: 500, headers: { get: () => 'application/json' }, json: async () => ({ error: 'no' }), text: async () => '{"error":"no"}' })
      if (url === '/v1/music/playlists/pl1/tracks' && method === 'POST' && playlistFull) return Promise.resolve({ ok: false, status: 400, headers: { get: () => 'application/json' }, json: async () => ({ error: 'a playlist holds at most 10000 songs', code: 'playlist_full' }), text: async () => '{}' })
      if (url.endsWith('/lyrics') && failLyrics) return Promise.resolve({ ok: false, status: 500, headers: { get: () => 'application/json' }, json: async () => ({ error: 'x', code: 'server_error', ref: 'ly000500' }), text: async () => '{}' })
      if (url.endsWith('/waveform') && waveLevels == null) return Promise.resolve({ ok: false, status: 404, headers: { get: () => 'application/json' }, json: async () => ({ error: 'no shape for this song' }), text: async () => '{"error":"no shape for this song"}' })
      if (url.endsWith('/waveform')) return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => ({ levels: waveLevels }), text: async () => JSON.stringify({ levels: waveLevels }) })
      const body = url.endsWith('/lyrics')
        ? { source: lyricsFrom, synced: true, lines: lyricLines ?? [{ ms: 0, text: 'First line' }, { ms: 30000, text: 'Second line' }, { ms: 60000, text: 'Third line' }] }
        : url === '/v1/music'
          ? { counts: { tracks: 3, albums: 0, artists: 3 }, scanning: false }
          : url === '/v1/music/playlists'
            ? { playlists }
            : url === '/v1/music/albums/al'
              ? { album: { id: 'al', title: 'The Album' }, tracks: [song('m'), song('n')] }
              : {}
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
  // jsdom lays nothing out: these are not there.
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

/** Where the stand-in server says a song's lyrics are from. */
let lyricsFrom = 'lrc'
/** The stand-in server fails to read a song's lyrics. */
let failLyrics = false
/** The stand-in server's playlist "Morning" is full. */
let playlistFull = false
/** The lines the stand-in server sends for a song's lyrics (null: three of them). */
let lyricLines: { ms: number; text: string }[] | null = null
/** A song's shape as the stand-in server gives it (null: it has none for the file). */
let waveLevels: number[] | null = [0, 255, 128, 64]
const renderBar = () => act(async () => root.render(<MemoryRouter><MusicBar /></MemoryRouter>))

describe('the player bar', () => {
  it('shows the song, how it is encoded, and follows play and pause', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    expect($('.mbar__title')!.textContent).toBe('Song a')
    expect($('.mbar__artist a')!.getAttribute('href')).toBe('/music/artist/artist-a')
    expect($('.mbar__quality')!.textContent).toBe('MP3 · 320 kbps')
    expect(button('Pause')).not.toBeNull()
    await click(button('Pause'))
    expect(button('Play')).not.toBeNull()
    expect(FakeAudio.made[0].paused).toBe(true)
    await click(button('Play'))
    expect(FakeAudio.made[0].paused).toBe(false)
  })

  it('marks a hi-res file, links its album, and offers lyrics only where there are some', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    expect(button('Lyrics')).toBeNull()
    expect($('.mbar__album')).toBeNull()
    await act(async () => player.jump(2))
    expect($('.mbar__quality')!.textContent).toBe('FLAC · 24-bit / 96 kHz')
    expect($('.mbar__quality')!.className).toContain('mbar__quality--hires')
    expect($('.mbar__album a')!.getAttribute('href')).toBe('/music/album/al')
    expect(button('Lyrics')).not.toBeNull()
  })

  it('goes to the next and the previous song, shuffles and repeats', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Next'))
    expect($('.mbar__title')!.textContent).toBe('Song b')
    await click(button('Previous'))
    expect($('.mbar__title')!.textContent).toBe('Song a')
    expect(button('Shuffle')!.getAttribute('aria-pressed')).toBe('false')
    await click(button('Shuffle'))
    expect(button('Shuffle')!.getAttribute('aria-pressed')).toBe('true')
    expect(currentTrack()!.id).toBe('a') // the song playing stays
    // The repeat button says what repeat is set to (it said what a press would do next,
    // and what it was set to was a colour).
    await click(button('Repeat: off'))
    expect(player.get().repeat).toBe('all')
    await click(button('Repeat: all songs'))
    expect(player.get().repeat).toBe('one')
    await click(button('Repeat: this song'))
    expect(player.get().repeat).toBe('off')
    expect(button('Repeat: off')).not.toBeNull()
  })

  it('shows the time gone and the length, and mutes', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await act(async () => FakeAudio.made[0].playTo(65, 200))
    const times = $$('.mbar__time').map((t) => t.textContent)
    expect(times).toEqual(['1:05', '3:20'])
    expect($('.mbar__seek .mslider')!.getAttribute('aria-valuetext')).toBe('1:05 of 3:20')
    await click(button('Mute'))
    expect(FakeAudio.made[0].muted).toBe(true)
    expect(button('Unmute')).not.toBeNull()
  })

  it('moves the song with the arrow keys on the seek line', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await act(async () => FakeAudio.made[0].playTo(20, 200))
    const line = $('.mbar__seek .mslider')!
    await act(async () => { line.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true })) })
    expect(FakeAudio.made[0].currentTime).toBe(25)
    await act(async () => { line.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })) })
    expect(FakeAudio.made[0].currentTime).toBe(20)
  })

  it('opens the queue: the songs, a press to jump to one, a press to take one out', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    expect($('.mqueue')).toBeNull()
    await click(button('Queue'))
    expect($$('.qrow').map((r) => r.querySelector('.qrow__title')!.textContent)).toEqual(['Song a', 'Song b', 'Hi-Res Song'])
    expect($('.qrow--current .qrow__title')!.textContent).toBe('Song a')
    await click($$('.qrow')[2])
    expect($('.mbar__title')!.textContent).toBe('Hi-Res Song')
    await click(button('More for Song b'))
    await click(item('Remove from the queue'))
    expect($$('.qrow').length).toBe(2)
    expect($('.mbar__title')!.textContent).toBe('Hi-Res Song') // the song playing is untouched
    await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })) })
    expect($('.mqueue')).toBeNull()
  })

  const key = (el: Element, k: string) => act(async () => { el.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true })) })
  const titles = () => $$('.qrow').map((r) => r.querySelector('.qrow__title')!.textContent)

  it('puts the queue in another order: by the arrow keys on a handle, and from a row\'s menu', async () => {
    await act(async () => player.playTracks([...list, song('d')], 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    // Down on the third row's handle: it changes places with the fourth.
    await key(button('Move Hi-Res Song')!, 'ArrowDown')
    expect(titles()).toEqual(['Song a', 'Song b', 'Song d', 'Hi-Res Song'])
    await key(button('Move Hi-Res Song')!, 'ArrowUp')
    await key(button('Move Hi-Res Song')!, 'ArrowUp')
    expect(titles()).toEqual(['Song a', 'Hi-Res Song', 'Song b', 'Song d'])
    // The first row cannot go further up, and the song playing is still the one playing.
    await key(button('Move Song a')!, 'ArrowUp')
    expect(titles()).toEqual(['Song a', 'Hi-Res Song', 'Song b', 'Song d'])
    expect(currentTrack()!.id).toBe('a')
    // A press on a handle is not a press on its row.
    await click(button('Move Song d'))
    expect(currentTrack()!.id).toBe('a')
    // "Move to next" is offered for a song further down, not for the one already next.
    await click(button('More for Hi-Res Song'))
    expect(item('Move to next')).toBeNull()
    expect(item('Move to the end')).not.toBeNull()
    await click(button('More for Hi-Res Song'))
    await click(button('More for Song d'))
    expect(item('Move to the end')).toBeNull()
    await click(item('Move to next'))
    expect(titles()).toEqual(['Song a', 'Song d', 'Hi-Res Song', 'Song b'])
  })

  it('moves a queue row by dragging its handle to where the pointer is let go', async () => {
    await act(async () => player.playTracks([...list, song('d')], 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    // jsdom lays nothing out: each row is given its place, 50 px a row.
    $$('.qrow').forEach((r, i) => { r.getBoundingClientRect = () => ({ top: i * 50, bottom: i * 50 + 50, left: 0, right: 300, width: 300, height: 50, x: 0, y: i * 50, toJSON: () => ({}) }) })
    // jsdom gives the list no box, which reads as "the pointer is at its edge": the list would scroll by itself, a frame at a time.
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 0)
    const pointer = (el: Element, type: string, y: number) => act(async () => { el.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, clientY: y, button: 0 })) })
    const grip = button('Move Song a')!
    const where = () => $$('.qrow').map((r) => r.style.transform)
    await pointer(grip, 'pointerdown', 20)
    expect($$('.qrow')[0].className).toContain('is-dragged')
    // The row goes with the pointer, a little at first: nothing has to make room yet.
    await pointer(grip, 'pointermove', 40)
    expect(where()).toEqual(['translateY(20px)', '', '', ''])
    // Past the middle of the next row: that one steps up into the room left behind.
    await pointer(grip, 'pointermove', 80)
    expect(where()).toEqual(['translateY(60px)', 'translateY(-50px)', '', ''])
    await pointer(grip, 'pointermove', 130) // past the middle of the third row
    expect(where()).toEqual(['translateY(110px)', 'translateY(-50px)', 'translateY(-50px)', ''])
    // Carried back up a row, the third goes back to its place: the list is at every
    // moment what it would be were the row let go.
    await pointer(grip, 'pointermove', 80)
    expect(where()).toEqual(['translateY(60px)', 'translateY(-50px)', '', ''])
    await pointer(grip, 'pointermove', 130)
    // Carried past the end it stops at the last row's place.
    await pointer(grip, 'pointermove', 900)
    expect(where()).toEqual(['translateY(150px)', 'translateY(-50px)', 'translateY(-50px)', 'translateY(-50px)'])
    await pointer(grip, 'pointermove', 130)
    await pointer(grip, 'pointerup', 130)
    expect(titles()).toEqual(['Song b', 'Hi-Res Song', 'Song a', 'Song d'])
    expect(currentTrack()!.id).toBe('a') // it went with its row
    expect($('.is-dragged')).toBeNull()
    expect(where()).toEqual(['', '', '', '']) // nothing of the drag is left on the rows
    // Let go where it was taken up: nothing moves.
    await pointer(button('Move Song d')!, 'pointerdown', 170)
    await pointer(button('Move Song d')!, 'pointerup', 170)
    expect(titles()).toEqual(['Song b', 'Hi-Res Song', 'Song a', 'Song d'])
  })

  it('lets a carried row glide into its place when it is let go, and only then puts the list in its new order', async () => {
    vi.useFakeTimers()
    try {
      vi.stubGlobal('matchMedia', (q: string) => ({ matches: false, media: q }))
      await act(async () => player.playTracks([...list, song('d')], 0, { shuffle: false }))
      await renderBar()
      await click(button('Queue'))
      $$('.qrow').forEach((r, i) => { r.getBoundingClientRect = () => ({ top: i * 50, bottom: i * 50 + 50, left: 0, right: 300, width: 300, height: 50, x: 0, y: i * 50, toJSON: () => ({}) }) })
      // jsdom gives the list no box, which reads as "the pointer is at its edge": the list would scroll by itself, a frame at a time.
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 0)
    const pointer = (el: Element, type: string, y: number) => act(async () => { el.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, clientY: y, button: 0 })) })
      const grip = button('Move Song a')!
      await pointer(grip, 'pointerdown', 20)
      // The carried row is where the pointer is, at once; the others slide to make room.
      expect($$('.qrow')[0].style.transition).toBe('none')
      expect($$('.qrow')[1].style.transition).toContain('transform ' + SLIDE_MS + 'ms')
      await pointer(grip, 'pointermove', 130)
      await pointer(grip, 'pointerup', 130)
      // Let go 10 px short of its place: it glides the rest of the way (to 100 px down).
      expect($$('.qrow')[0].style.transform).toBe('translateY(100px)')
      expect($$('.qrow')[0].style.transition).toContain('transform')
      expect(titles()).toEqual(['Song a', 'Song b', 'Hi-Res Song', 'Song d']) // the list is not touched yet
      await act(async () => { vi.advanceTimersByTime(SLIDE_MS + 1) })
      expect(titles()).toEqual(['Song b', 'Hi-Res Song', 'Song a', 'Song d'])
      expect($$('.qrow').map((r) => r.style.transform + r.style.transition)).toEqual(['', '', '', ''])
      expect($('.is-dragged')).toBeNull()
    } finally {
      vi.useRealTimers()
    }
  })

  it('saves the queue as a playlist under the name typed', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    await click(button('Save the queue as a playlist'))
    const input = $('.mdialog input') as HTMLInputElement
    const save = $$('.mdialog button').find((b) => b.textContent === 'Save')! as HTMLButtonElement
    expect(save.disabled).toBe(true) // no name yet
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, '  Evening  ')
      input.dispatchEvent(new Event('input', { bubbles: true }))
    })
    await act(async () => { $('.mdialog')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })) })
    await settle()
    expect(calls.find((c) => c.method === 'POST' && c.url === '/v1/music/playlists')!.body).toEqual({ name: 'Evening', trackIds: ['a', 'b', 'hi'] })
    expect($('.mdialog')).toBeNull()
    expect(toast.text()).toBe('Saved as Evening')
  })

  it('opens "now playing" by a press on the song\'s names where the screen is narrow, and follows their links where it is wide', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const narrow = (yes: boolean) => vi.stubGlobal('matchMedia', (q: string) => ({ matches: yes && q === '(max-width: 860px)' }))
    narrow(false)
    await click(document.body.querySelector('.mbar__title'))
    expect(document.body.querySelector('.mnow')).toBeNull()
    narrow(true)
    await click(document.body.querySelector('.mbar__title'))
    expect(document.body.querySelector('.mnow')).not.toBeNull()
    // It has the whole transport (the narrow bar has only play and next), and its own volume, settings and queue.
    expect(Array.from(document.body.querySelectorAll('.mnow__controls button')).map((b) => b.getAttribute('aria-label'))).toEqual(['Shuffle', 'Previous', 'Pause', 'Next', 'Repeat: off', 'Mute', 'Playback settings', 'Queue'])
    expect(document.body.querySelector('.mnow__controls .mslider')!.getAttribute('aria-label')).toBe('Seek')
  })

  it('opens and closes "now playing" from the cover, whatever tab it is on, its arrow turning to say which', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    const cover = () => document.body.querySelector<HTMLElement>('.mbar__cover')!
    const bar = () => document.body.querySelector('.mbar')!.className
    expect(cover().getAttribute('aria-label')).toBe('Now playing')
    expect(bar()).not.toContain('mbar--now')
    await click(cover())
    expect(document.body.querySelector('.mnow')).not.toBeNull()
    expect(cover().getAttribute('aria-label')).toBe('Close now playing')
    expect(bar()).toContain('mbar--now') // the arrow points down: a press closes
    // On another tab than the one the cover opens: the cover still closes.
    await click(document.body.querySelector('.mnow__switch button[aria-label="Lyrics"]'))
    await click(cover())
    expect(document.body.querySelector('.mnow')).toBeNull()
    expect(bar()).not.toContain('mbar--now')
    // The queue being open is not "now playing" being open: the arrow still says "open".
    await click(button('Queue'))
    expect(bar()).not.toContain('mbar--now')
    expect(cover().getAttribute('aria-label')).toBe('Now playing')
  })

  it('lets a closed panel leave the way it came before it is taken away, and takes it away at once where motion is unwanted', async () => {
    vi.useFakeTimers()
    try {
      let reduced = false
      vi.stubGlobal('matchMedia', (q: string) => ({ matches: reduced && q.includes('prefers-reduced-motion') }))
      await act(async () => player.playTracks(list, 0, { shuffle: false }))
      await renderBar()
      const cover = () => document.body.querySelector<HTMLElement>('.mbar__cover')!
      const now = () => document.body.querySelector('.mnow')
      await click(cover())
      expect(now()!.className).not.toContain('mnow--closing')
      await click(cover())
      expect(now()!.className).toContain('mnow--closing') // still drawn, on its way out
      expect(document.body.querySelector('.mbar')!.className).not.toContain('mbar--now') // the arrow has turned already
      await act(async () => { vi.advanceTimersByTime(LEAVE_MS - 20) })
      expect(now()).not.toBeNull()
      await act(async () => { vi.advanceTimersByTime(40) })
      expect(now()).toBeNull()
      // Opened again while it leaves: it stays, and is not taken away under the pointer.
      await click(cover())
      await click(cover())
      await act(async () => { vi.advanceTimersByTime(100) })
      await click(cover())
      expect(now()!.className).not.toContain('mnow--closing')
      await act(async () => { vi.advanceTimersByTime(LEAVE_MS * 2) })
      expect(now()).not.toBeNull()
      // The queue leaves the same way; with it open, "now playing" opening sends it off.
      await click(cover())
      await act(async () => { vi.advanceTimersByTime(LEAVE_MS + 10) })
      await click(button('Queue'))
      await click(button('Close the queue'))
      expect(document.body.querySelector('.mqueue')!.className).toContain('mqueue--closing')
      await act(async () => { vi.advanceTimersByTime(LEAVE_MS + 10) })
      expect(document.body.querySelector('.mqueue')).toBeNull()
      // Less motion asked for: gone at once.
      reduced = true
      await click(cover())
      await click(cover())
      expect(now()).toBeNull()
    } finally {
      vi.useRealTimers()
    }
  })

  // Drew 2026-12-20: the big player takes the bar's place while it is open, with its own
  // controls and a Queue button; the bar's Queue and the big player's open ONE queue, the
  // big player's over the big player, and closing it goes back there. The bar stayed under
  // "now playing" with a second seek line, and "now playing" had a queue tab of its own;
  // the bar's Queue button closed the big player (`open` was one state).
  it('is put away with its music, and brought back as it was', async () => {
    await act(async () => root.render(<MemoryRouter><MusicBarHost /></MemoryRouter>))
    await act(async () => player.playTracks(list, 1))
    await act(async () => { await new Promise((r) => setTimeout(r, 20)) })
    await click(button('Stop and close the player'))
    expect($('.mbar')).toBeNull()
    expect(player.get()).toMatchObject({ playing: false, queue: { index: -1 } })
    expect(toast.text()).toBe('Music stopped')
    await click(toast.button())
    expect(currentTrack()?.id).toBe('b')
    expect(player.get()).toMatchObject({ playing: true, queue: { index: 1 } })
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'hi'])
    expect($('.mbar')).toBeTruthy()
    // Something else was started before Undo was pressed: that stays.
    await click(button('Stop and close the player'))
    const undo = toast.button()
    await act(async () => player.playTracks([flac]))
    await click(undo)
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['hi'])
  })

  describe('"now playing" in the bar\'s place', () => {
    it('has the controls of its own, and the bar under it takes nothing', async () => {
      await act(async () => player.playTracks(list, 0, { shuffle: false }))
      await renderBar()
      expect($('.mbar')!.hasAttribute('inert')).toBe(false)
      await click($('.mbar__cover'))
      // The bar is under it: inert, not read.
      expect($('.mbar')!.hasAttribute('inert')).toBe(true)
      expect($('.mbar')!.getAttribute('aria-hidden')).toBe('true')
      // One line to seek on that can be reached: the big player's, the song's shape.
      const seeks = $$('[role="slider"][aria-label="Seek"]').filter((el) => !el.closest('[inert]'))
      expect(seeks.length).toBe(1)
      expect(seeks[0].closest('.mnow')).not.toBeNull()
      expect(seeks[0].className).toContain('mslider--wave')
      // Its own transport, volume, sound settings and Queue.
      const own = $$('.mnow__controls button').map((b) => b.getAttribute('aria-label'))
      expect(own).toEqual(['Shuffle', 'Previous', 'Pause', 'Next', 'Repeat: off', 'Mute', 'Playback settings', 'Queue'])
      expect($('.mnow__controls [role="slider"][aria-label="Volume"]')).not.toBeNull()
      await click($('.mnow__controls button[aria-label="Shuffle"]'))
      expect(player.get().shuffle).toBe(true)
      await click($('.mnow__controls button[aria-label="Playback settings"]'))
      expect($('[role="dialog"][aria-label="Playback settings"]')).not.toBeNull()
      await act(async () => { document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })) })
      expect($('[role="dialog"][aria-label="Playback settings"]')).toBeNull()
      // Closed: the bar is back, to be used.
      await click(button('Close'))
      expect($('.mnow')).toBeNull()
      expect($('.mbar')!.hasAttribute('inert')).toBe(false)
    })

    it('opens the one queue over the big player from its Queue button, and closing it goes back to the player', async () => {
      await act(async () => player.playTracks(list, 0, { shuffle: false }))
      await renderBar()
      // The bar's Queue: the queue as a drawer beside the page.
      await click($('.mbar button[aria-label="Queue"]'))
      expect($('.mqueue')).not.toBeNull()
      await click(button('Close the queue'))
      expect($('.mqueue')).toBeNull()
      // The big player's Queue: the same queue, over the big player, which stays open.
      await click($('.mbar__cover'))
      const queue = () => $('.mnow__tools button[aria-label="Queue"]') as HTMLButtonElement
      expect(queue().getAttribute('aria-expanded')).toBe('false')
      await click(queue())
      expect($('.mnow')).not.toBeNull()
      expect($('.mnow__sheet')).not.toBeNull()
      expect($('.mqueue')).toBeNull() // no second queue: the drawer is the bar's
      expect(queue().getAttribute('aria-expanded')).toBe('true')
      expect($$('.mnow__sheet .qrow .qrow__title').map((t) => t.textContent)).toEqual(['Song a', 'Song b', 'Hi-Res Song'])
      // What lies under it takes nothing while it is open; the keyboard is in it.
      expect($('.mnow__body')!.hasAttribute('inert')).toBe(true)
      expect(document.activeElement).toBe($('.mnow__sheet button[aria-label="Close the queue"]'))
      // It is the queue: a press plays the song.
      await click($$('.mnow__sheet .qrow')[1])
      expect(currentTrack()!.id).toBe('b')
      // Closed: back to the big player, the keyboard on its Queue button.
      await click($('.mnow__sheet button[aria-label="Close the queue"]'))
      expect($('.mnow__sheet')).toBeNull()
      expect($('.mnow')).not.toBeNull()
      expect($('.mnow__body')!.hasAttribute('inert')).toBe(false)
      expect(document.activeElement).toBe(queue())
      // Escape over it closes the queue only, then the player.
      await click(queue())
      await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })) })
      expect($('.mnow__sheet')).toBeNull()
      expect($('.mnow')).not.toBeNull()
      await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })) })
      expect($('.mnow')).toBeNull()
      // Opened again, "now playing" starts with its queue closed.
      await click($('.mbar__cover'))
      expect($('.mnow__sheet')).toBeNull()
    })
  })

  it('opens the visualizer from the bar: it fills the panel, its style behind a button in its corner', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const q = (sel: string) => document.body.querySelector<HTMLElement>(sel)
    const all = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
    await click(q('.mbar button[aria-label="Visualizer"]'))
    expect(q('.mnow .mviz canvas')).not.toBeNull()
    // What is beside the song is chosen from icons in the panel's corner, each with its name.
    expect(all('.mnow__switch button').map((b) => [b.getAttribute('aria-label'), b.getAttribute('aria-selected')])).toEqual([['Lyrics', 'false'], ['Visualizer', 'true']])
    expect(all('.mnow__switch button').every((b) => b.querySelector('svg') && !b.textContent)).toBe(true)
    // No row of styles over the picture: they are in a menu.
    expect(q('.menu')).toBeNull()
    await click(q('.mviz__tools button[aria-label="Visualizer style"]'))
    const styles = () => all('.menu [role="menuitemradio"]')
    expect(styles().map((b) => b.textContent)).toEqual(['Bars', 'Mirror', 'Wave', 'Ring', 'Milkdrop'])
    expect(styles().find((b) => b.getAttribute('aria-checked') === 'true')!.textContent).toBe('Bars')
    await click(styles()[3])
    expect(musicPrefs.get().visualizer).toBe('ring')
    expect(styles().find((b) => b.getAttribute('aria-checked') === 'true')!.textContent).toBe('Ring') // it stays open, to try another
    await act(async () => { document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })) })
    expect(q('.menu')).toBeNull()
    expect(q('.mnow')).not.toBeNull() // Escape closed the menu, not the player under it
    // It can take the whole of "now playing", the song stepping aside, and come back.
    expect(q('.mnow')!.className).not.toContain('mnow--wide')
    await click(q('.mviz__tools button[aria-label="Fill the window"]'))
    expect(q('.mnow')!.className).toContain('mnow--wide')
    expect(q('.mviz__caption')!.textContent).toBe('Song a · Artist a')
    // Only the visualizer does: on another tab the song is back beside it.
    await click(q('.mnow__switch button[aria-label="Lyrics"]'))
    expect(q('.mnow')!.className).not.toContain('mnow--wide')
    await click(q('.mnow__switch button[aria-label="Visualizer"]'))
    await click(q('.mviz__tools button[aria-label="Back beside the song"]'))
    expect(q('.mnow')!.className).not.toContain('mnow--wide')
    expect(q('.mviz__caption')).toBeNull()
    // A second press on the bar's button closes it.
    await click(q('.mbar button[aria-label="Visualizer"]'))
    expect(q('.mnow')).toBeNull()
  })

  it('keeps the visualizer still where less motion is asked for, until it is asked for here', async () => {
    vi.stubGlobal('matchMedia', (q: string) => ({ matches: q.includes('prefers-reduced-motion') }))
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const q = (sel: string) => document.body.querySelector<HTMLElement>(sel)
    await click(q('.mbar button[aria-label="Visualizer"]'))
    expect(q('.mnow .mviz')).not.toBeNull()
    expect(q('.mnow .mviz canvas')).toBeNull()
    expect(q('.mviz__still')!.textContent).toContain('less motion')
    await click(q('.mviz__still button'))
    expect(q('.mnow .mviz canvas')).not.toBeNull()
    expect(q('.mviz__still')).toBeNull()
  })

  it('says the song to a screen reader when it changes', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    // (Beside the bar, not in it: the bar is under "now playing" while that is open.)
    const said = () => document.body.querySelector('.msr[role="status"][aria-live="polite"]')!.textContent
    expect(said()).toBe(nowPlayingLine(list[0]))
    expect(said()).toContain(list[0].title)
    await act(async () => player.next())
    expect(said()).toBe(nowPlayingLine(list[1]))
    expect(nowPlayingLine({ title: 'Song', artist: 'Somebody' })).toBe('Now playing: Song, by Somebody')
    expect(nowPlayingLine({ title: 'Song' })).toBe('Now playing: Song')
  })

  it('changes how songs are sent from the playback settings, and says what this song gets', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    expect(FakeAudio.made[0].src).not.toContain('format=')
    await click(button('Playback settings'))
    const facts = () => Object.fromEntries($$('.mset__facts dt').map((dt) => [dt.textContent, dt.nextElementSibling!.textContent]))
    expect(facts()['File']).toBe('FLAC · 24-bit / 96 kHz')
    expect(facts()['Sent as']).toBe('The file itself')
    const quality = (label: string) => $$('.mset__options button').find((b) => b.querySelector('b')!.textContent === label)!
    await click(quality('Low'))
    expect(musicPrefs.get().quality).toBe(128)
    expect(quality('Low').getAttribute('aria-checked')).toBe('true')
    expect(FakeAudio.made.at(-1)!.src).toContain('format=opus')
    expect(FakeAudio.made.at(-1)!.src).toContain('bitrate=128')
    expect(facts()['Sent as']).toBe('Opus, 128 kbit/s (converted)')
    expect($('.mbar__quality')!.textContent).toBe('Opus · 128 kbps')
    expect($('.mbar__quality')!.className).not.toContain('hires') // what is heard is not hi-res any more
    // What is held decoded in memory is said, when anything is (here nothing: no sound output to decode for).
    expect(facts()['In memory']).toBeUndefined()
    const held = vi.spyOn(player, 'memory').mockReturnValue({ songs: 2, bytes: 148 * 1024 * 1024 })
    await act(async () => musicPrefs.set({ visualizer: 'mirror' })) // anything that draws the panel again
    expect(facts()['In memory']).toContain('2 songs, 148 MB')
    held.mockReturnValue({ songs: 1, bytes: 70.4 * 1024 * 1024 })
    await act(async () => musicPrefs.set({ visualizer: 'bars' }))
    expect(facts()['In memory']).toContain('One song, 70 MB')
    held.mockRestore()
    // Volume levelling: Off, Quiet and Normal ('on'), the one in use marked.
    const levelling = $$('[aria-label="Volume levelling"] [role="radio"]') as HTMLButtonElement[]
    expect(levelling.map((b) => b.querySelector('b')!.textContent)).toEqual(['Off', 'Quiet', 'Normal'])
    expect(levelling.map((b) => b.getAttribute('aria-checked'))).toEqual(['false', 'false', 'true'])
    await click(levelling[1])
    expect(musicPrefs.get().levelling).toBe('quiet')
    await click(levelling[0])
    expect(musicPrefs.get().levelling).toBe('off')
    expect(facts()['Levelling']).toBe('Off')
    const switches = $$('.mset__switch input') as HTMLInputElement[]
    expect(switches.map((i) => i.checked)).toEqual([true, true]) // gapless, the waveform
    await click(switches[0])
    expect(musicPrefs.get().gapless).toBe(false)
  })

  // Lyrics the server failed to read said "could not be read", with no reference and no
  // way to ask again until the song changed (audit 2026-12-20 WP-18).
  it('says why lyrics could not be read, with the reference, and asks again on Try again', async () => {
    failLyrics = true
    try {
      await act(async () => player.playTracks(list, 2, { shuffle: false }))
      await renderBar()
      await click(button('Lyrics'))
      await settle()
      expect($('.mlyrics--none')!.textContent).toContain('The lyrics could not be read.')
      expect($('.mlyrics--none .said__ref')!.textContent).toBe('Reference ly000500')
      failLyrics = false
      await click($('.mlyrics--none button'))
      await settle()
      expect($$('.mlyrics__line').map((l) => l.textContent)).toEqual(['First line', 'Second line', 'Third line'])
    } finally {
      failLyrics = false
    }
  })

  it('opens "now playing" with the lyrics, the line being sung lit, and a press on a line goes there', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    await click(button('Lyrics'))
    await settle()
    expect($('.mnow')).not.toBeNull()
    expect($$('.mlyrics__line').map((l) => l.textContent)).toEqual(['First line', 'Second line', 'Third line'])
    expect($('.mlyrics__line.on')!.textContent).toBe('First line')
    await act(async () => FakeAudio.made[0].playTo(31, 200))
    expect($('.mlyrics__line.on')!.textContent).toBe('Second line')
    // The line being sung is named as the current one, not only lit.
    expect($$('.mlyrics__line[aria-current="true"]').map((l) => l.textContent)).toEqual(['Second line'])
    await click($$('.mlyrics__line')[2])
    expect(FakeAudio.made[0].currentTime).toBe(60)
    // The queue is no tab of its own beside the song: it is the big player's Queue button's.
    expect($('.mnow__switch button[aria-label="Queue"]')).toBeNull()
    await click($('.mnow__tools button[aria-label="Queue"]'))
    expect($$('.mnow .qrow').length).toBe(3)
    await click(button('Close'))
    expect($('.mnow')).toBeNull()
  })

  it('holds the song\'s own address while "now playing" is open, follows the song, and gives the page\'s back', async () => {
    // What the router keeps with the page in the browser's history (its place in it, by
    // which Back is told from a new page) stays as it is: only the address changes.
    const kept = { idx: 3, key: 'page', usr: null }
    window.history.replaceState(kept, '', '/music/album/al?from=home')
    try {
      await act(async () => player.playTracks(list, 0, { shuffle: false }))
      await renderBar()
      expect(window.location.pathname).toBe('/music/album/al') // the bar alone changes nothing
      await click($('.mbar__cover'))
      expect($('.mnow')).not.toBeNull()
      expect(window.location.pathname + window.location.search).toBe('/music/song/a')
      expect(window.history.state).toEqual(kept)
      await act(async () => player.next())
      expect(window.location.pathname).toBe('/music/song/b')
      expect(window.history.state).toEqual(kept)
      await click($('.mbar__cover'))
      expect($('.mnow')).toBeNull()
      expect(window.location.pathname + window.location.search).toBe('/music/album/al?from=home')
      expect(window.history.state).toEqual(kept)
      // The queue drawer is not "now playing": the address stays the page's.
      await click(button('Queue'))
      expect(window.location.pathname).toBe('/music/album/al')
    } finally {
      window.history.replaceState(null, '', '/')
    }
  })

  it('shows the music home when "now playing" is closed after a song\'s link was followed', async () => {
    // Arrived at by a song's address: there is no page under the player to give back.
    window.history.replaceState(null, '', '/music/song/a')
    let at = ''
    const Where = () => {
      at = useLocation().pathname
      return null
    }
    try {
      await act(async () => { player.playTracks(list, 0, { shuffle: false }); player.pause() })
      await act(async () => root.render(<MemoryRouter initialEntries={['/music/song/a']}><Where /><MusicBar /></MemoryRouter>))
      await act(async () => openNowPlaying())
      expect($('.mnow')).not.toBeNull()
      expect(at).toBe('/music/song/a')
      await click($('.mbar__cover'))
      expect($('.mnow')).toBeNull()
      expect(at).toBe('/music')
    } finally {
      window.history.replaceState(null, '', '/')
    }
  })

  it('stays open when it was asked for before the bar was there (a song\'s link, opened by somebody with no queue)', async () => {
    // The page asks for "now playing" as it cues the song; the bar only comes into being then.
    await act(async () => { player.playTracks(list, 0, { shuffle: false }); player.pause() })
    await act(async () => openNowPlaying())
    await renderBar()
    expect($('.mnow')).not.toBeNull()
    expect($('.mnow')!.className).not.toContain('mnow--closing')
    await act(async () => { await new Promise((r) => setTimeout(r, LEAVE_MS + 60)) })
    expect($('.mnow')).not.toBeNull()
    // A page change still closes it.
    const Go = () => {
      const nav = useNavigate()
      useEffect(() => { nav('/music/album/al') }, [nav])
      return null
    }
    await act(async () => root.render(<MemoryRouter><MusicBar /><Go /></MemoryRouter>))
    await act(async () => { await new Promise((r) => setTimeout(r, LEAVE_MS + 60)) })
    expect($('.mnow')).toBeNull()
  })

  it('is opened from outside the bar (a song\'s link): on the lyrics where the song has some, on the visualizer where it has none', async () => {
    const shown = () => $$('.mnow__switch button').find((b) => b.getAttribute('aria-selected') === 'true')?.getAttribute('aria-label')
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    expect($('.mnow')).toBeNull()
    await act(async () => openNowPlaying())
    expect($('.mnow')).not.toBeNull()
    expect(shown()).toBe('Visualizer')
    await click($('.mbar__cover'))
    expect($('.mnow')).toBeNull()
    await act(async () => player.jump(2))
    await act(async () => openNowPlaying())
    expect(shown()).toBe('Lyrics')
  })

  it('shows the Milkdrop pictures when that style is picked, with the name of the one on show', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click($('.mbar button[aria-label="Visualizer"]'))
    expect($('.mviz canvas')).not.toBeNull()
    expect($('.mviz canvas[data-milkdrop]')).toBeNull() // not before it is asked for
    await click($('.mviz__tools button[aria-label="Visualizer style"]'))
    await click($$('.menu [role="menuitemradio"]').find((b) => b.textContent === 'Milkdrop')!)
    expect(musicPrefs.get().visualizer).toBe('milkdrop')
    for (let i = 0; i < 5; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) // its part is fetched
    expect($('.mviz canvas[data-milkdrop]')).not.toBeNull()
    expect($$('.mviz canvas').length).toBe(1)
    expect($('.mviz__preset')!.textContent).toBe('A picture by somebody')
    // Another style: the name goes with the pictures.
    await click($$('.menu [role="menuitemradio"]').find((b) => b.textContent === 'Wave')!)
    expect($('.mviz canvas[data-milkdrop]')).toBeNull()
    expect($('.mviz__preset')).toBeNull()
  })

  it('keeps the page under "now playing" from scrolling, for as long as it is open', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const locked = () => document.documentElement.classList.contains('music-now')
    expect(locked()).toBe(false)
    await click($('.mbar__cover'))
    expect(locked()).toBe(true)
    // Its queue risen over it: it is still "now playing".
    await click($('.mnow__tools button[aria-label="Queue"]'))
    expect(locked()).toBe(true)
    await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })) }) // the queue
    expect(locked()).toBe(true)
    await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })) }) // the player
    expect(locked()).toBe(false)
    await click($('.mbar__cover'))
    expect(locked()).toBe(true)
    await click($('.mbar__cover'))
    expect(locked()).toBe(false)
  })

  it('opens what a button of the bar opens over the bar, never across it, and scrolls what has no room', async () => {
    // A window 900 tall, the bar its lowest 90, the button in the middle of the bar.
    const rect = (top: number, height: number, right = 1160) => () => ({ top, bottom: top + height, left: right - 140, right, width: 140, height, x: right - 140, y: top, toJSON: () => ({}) })
    let tall = 400
    vi.stubGlobal('innerHeight', 900)
    vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockImplementation(function (this: HTMLElement) { return this.classList.contains('mmenu') ? Math.min(tall, parseFloat(this.style.maxHeight) || tall) : 0 })
    vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockImplementation(function (this: HTMLElement) { return this.classList.contains('mmenu') ? 372 : 0 })
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    $('.mbar')!.getBoundingClientRect = rect(810, 90, 1440) as () => DOMRect
    const opener = button('Playback settings')!
    opener.getBoundingClientRect = rect(846, 28) as () => DOMRect
    await click(opener)
    const menu = $('.mmenu') as HTMLElement
    // Its foot is over the bar's edge: 4 px over the button it lay across the bar's upper half, on the buttons beside its own.
    expect(parseFloat(menu.style.top) + 400).toBeLessThanOrEqual(810)
    expect(parseFloat(menu.style.top)).toBe(810 - 400 - 8)
    await click(opener)
    // Taller than the room over the bar: it is as tall as the room, from the window's top, and scrolls inside.
    tall = 2000
    await click(opener)
    const big = $('.mmenu') as HTMLElement
    expect(big.style.maxHeight).toBe('794px')
    expect(parseFloat(big.style.top)).toBe(8)
    expect(parseFloat(big.style.top) + 794).toBeLessThanOrEqual(810)
  })

  it('gives the room of the page\'s scrollbar back while the page cannot scroll, and takes it away after', async () => {
    // A window 1024 wide whose page is 1009: a scrollbar of 15. With the scrollbar gone,
    // music.css pads the page and the bar by that much, so neither moves (kept as an
    // empty gutter instead, it was a blank band beside "now playing").
    const root = document.documentElement
    vi.spyOn(root, 'clientWidth', 'get').mockReturnValue(window.innerWidth - 15)
    const room = () => root.style.getPropertyValue('--music-sbw')
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    expect(room()).toBe('')
    await click($('.mbar__cover'))
    expect(room()).toBe('15px')
    await click($('.mbar__cover'))
    expect(room()).toBe('')
  })

  it('opens the queue on the song that is playing by scrolling the list alone', async () => {
    // Ten songs, the seventh playing; rows 50 px tall in a list 200 px tall, 300 px down the window.
    const many = Array.from({ length: 10 }, (_, i) => song('s' + i))
    const rect = (top: number, height: number) => () => ({ top, bottom: top + height, left: 0, right: 300, width: 300, height, x: 0, y: top, toJSON: () => ({}) }) as DOMRect
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      if (this.classList.contains('mqueue__list')) return rect(300, 200)()
      if (this.classList.contains('qrow')) return rect(300 + Array.from(this.parentElement!.children).indexOf(this) * 50, 50)()
      return rect(0, 0)()
    })
    vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockImplementation(function (this: HTMLElement) { return this.classList.contains('mqueue__list') ? 200 : 0 })
    await act(async () => player.playTracks(many, 6, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    // The row is 300 px down the list; in the middle of 200 px it is 75 px from the list's top: the list moves by 225.
    expect(($('.mqueue__list') as HTMLElement).scrollTop).toBe(225)
    // Not by asking the browser to bring the row into view: that also moves whatever else can scroll around the list.
    expect(Element.prototype.scrollIntoView).not.toHaveBeenCalled()
  })

  it('draws the queue beside the song as large as the rest of "now playing"', async () => {
    // The steps of --now (music.css), by the window's width and height both.
    expect(nowScale(1440, 900)).toBe(1)
    expect(nowScale(1920, 1080)).toBe(1.15)
    expect(nowScale(1920, 900)).toBe(1) // wide enough, not tall enough
    expect(nowScale(2560, 1080)).toBe(1.15) // an ultrawide screen 1080 lines tall
    expect(nowScale(3440, 1440)).toBe(1.5)
    expect(nowScale(5120, 1440)).toBe(1.5)
    expect(nowScale(3840, 2160)).toBe(2.1)
    // Its covers are asked for at that size: a 40 px picture is soft at 84.
    const pictured = [song('a', { art: 'aa' }), song('b', { art: 'bb' })]
    const width = (sel: string) => Number(new URL(($(sel) as HTMLImageElement).src, 'http://x').searchParams.get('w'))
    await act(async () => player.playTracks(pictured, 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    const drawer = width('.mqueue .qrow__art img')
    await click(button('Queue'))
    vi.stubGlobal('innerWidth', 3840)
    vi.stubGlobal('innerHeight', 2160)
    await click($('.mbar__cover'))
    await click($('.mnow__tools button[aria-label="Queue"]'))
    // Asked for at least the size it is drawn on a 4K screen (40 px rows at 2.1: 84). Both
    // are the server's copies (imageWidths.ts), and both at least as wide as drawn.
    expect(drawer).toBeGreaterThanOrEqual(40)
    expect(width('.mnow__queue .qrow__art img')).toBeGreaterThanOrEqual(Math.round(40 * nowScale(3840, 2160)))
  })

  it('redraws only the lines that change as the song goes on, not every line several times a second', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    await click(button('Lyrics'))
    await settle()
    const [first, second, third] = $$('.mlyrics__line')
    const seen: Node[] = []
    const watch = new MutationObserver((changes) => changes.forEach((c) => seen.push(c.target)))
    watch.observe(document.body.querySelector('.mlyrics')!, { attributes: true, childList: true, subtree: true, characterData: true })
    // Time passes within one line: nothing about the lines changes, and none is drawn again.
    const drawn = lyricDraws.count
    await act(async () => FakeAudio.made[0].playTo(5, 200))
    await act(async () => FakeAudio.made[0].playTo(12, 200))
    watch.takeRecords().forEach((c) => seen.push(c.target))
    expect(seen).toEqual([])
    expect(lyricDraws.count - drawn).toBe(0)
    // The next line is sung: the two lines concerned change, the third is not touched, and
    // every line is still the element it was.
    await act(async () => FakeAudio.made[0].playTo(31, 200))
    watch.takeRecords().forEach((c) => seen.push(c.target))
    watch.disconnect()
    expect(new Set(seen)).toEqual(new Set([first, second]))
    expect(lyricDraws.count - drawn).toBe(2) // the line that was being sung, and the one that is
    expect($$('.mlyrics__line')).toEqual([first, second, third])
    expect(second.className).toContain('on')
    expect(first.className).toBe('mlyrics__line') // (a line that was sung is a line like those to come)
  })

  it('draws lyrics that go on without end only so far, and says so', async () => {
    lyricLines = Array.from({ length: 5200 }, (_, i) => ({ ms: i * 100, text: 'la ' + i }))
    try {
      await act(async () => player.playTracks(list, 2, { shuffle: false }))
      await renderBar()
      await click(button('Lyrics'))
      await settle()
      expect($$('.mlyrics__line')).toHaveLength(5000)
      expect($$('.mlyrics__from').map((p) => p.textContent)).toEqual(['The lyrics go on: only the start is shown.'])
    } finally {
      lyricLines = null
    }
  })

  it('says where lyrics are from when they are not the song\'s own', async () => {
    lyricsFrom = 'online'
    try {
      await act(async () => player.playTracks(list, 2, { shuffle: false }))
      await renderBar()
      await click(button('Lyrics'))
      await settle()
      expect($('.mlyrics__from')!.textContent).toBe('Lyrics from lrclib.net')
    } finally {
      lyricsFrom = 'lrc'
    }
  })

  it('and says nothing of the kind over a song\'s own lyrics', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    await click(button('Lyrics'))
    await settle()
    expect($('.mlyrics')!.textContent).toContain('First line')
    expect($('.mlyrics__from')).toBeNull()
  })

  it('has an equalizer on a page of its own: off, a headphone picked from a list, or a setting pasted in', async () => {
    const write = (text: string) =>
      act(async () => {
        const el = $('.mequal__paste textarea') as HTMLTextAreaElement
        Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(el, text)
        el.dispatchEvent(new Event('input', { bubbles: true }))
      })
    const by = (text: string) => $$('.mset button').find((b) => b.textContent!.trim() === text)!
    const options = () => $$('.mequal [role="radio"]')
    const option = (name: string) => options().find((b) => b.querySelector('b')!.textContent === name)!
    const chosen = () => options().filter((b) => b.getAttribute('aria-checked') === 'true').map((b) => b.querySelector('b')!.textContent)
    const facts = () => Object.fromEntries($$('.mset__facts dt').map((dt) => [dt.textContent, dt.nextElementSibling!.textContent]))
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Playback settings'))
    // In the settings: one row, which says it is off, and what the song gets.
    expect($('.mset__go small')!.textContent).toContain('Off')
    expect(facts()['Equalizer']).toBe('Off')
    expect($('.mequal')).toBeNull()
    await click($('.mset__go'))
    expect($('.mset')!.getAttribute('aria-label')).toBe('Equalizer')
    expect(options().map((b) => b.querySelector('b')!.textContent)).toEqual(['Off', 'AKG K702', 'Sennheiser HD 560S', 'Sennheiser HD 600', 'Sennheiser HD 650', 'Audio-Technica ATH-M50x', 'Sony WH-1000XM4'])
    expect(chosen()).toEqual(['Off'])
    expect($('.mequal__curve')).toBeNull()

    await click(option('AKG K702'))
    expect(musicPrefs.get().eq).toMatchObject({ on: true, preset: 'akg-k702', preamp: -6.1 })
    expect(musicPrefs.get().eq.filters.length).toBe(10)
    expect(chosen()).toEqual(['AKG K702'])
    expect($('.mequal__note')!.textContent).toContain('AKG K702: 10 filters, preamp -6.1 dB')
    // Its curve is drawn: from the left edge, more than a flat line.
    const d = $('.mequal__curve path')!.getAttribute('d')!
    expect(d.startsWith('M0.0 ')).toBe(true)
    expect(new Set(d.split(' ').filter((_, i) => i % 2 === 1)).size).toBeGreaterThan(20)

    // Back in the settings the row names it. No sound output in this test: the song's
    // facts say the setting is not in use; with one, what it is.
    await click(by('‹ Playback settings'))
    expect($('.mset')!.getAttribute('aria-label')).toBe('Playback settings')
    expect($('.mset__go small')!.textContent).toBe('AKG K702')
    expect(facts()['Equalizer']).toContain('not in use')
    const active = vi.spyOn(player, 'eqActive').mockReturnValue(true)
    await act(async () => musicPrefs.set({ visualizer: 'mirror' }))
    expect(facts()['Equalizer']).toBe('AKG K702, 10 filters, preamp -6.1 dB')
    active.mockRestore()

    // Off: no curve; the headphone is a press away again.
    await click($('.mset__go'))
    await click(option('Off'))
    expect(musicPrefs.get().eq.on).toBe(false)
    expect(chosen()).toEqual(['Off'])
    expect($('.mequal__curve')).toBeNull()
    await click(option('Sennheiser HD 600'))
    expect(musicPrefs.get().eq).toMatchObject({ on: true, preset: 'sennheiser-hd-600', preamp: -6.3 })

    // Text that holds no filter is refused, and says what a line looks like.
    await click(by('Paste a setting for other headphones'))
    expect((by('Use it') as HTMLButtonElement).disabled).toBe(true)
    await write('my headphones are great')
    await click(by('Use it'))
    expect($('.mequal__problem')!.textContent).toContain('No filters were found')
    expect(musicPrefs.get().eq.preset).toBe('sennheiser-hd-600')
    // A setting without a preamp gets the room its filters need, and a line of its own in the list.
    await write('Filter 1: ON PK Fc 1000 Hz Gain 4 dB Q 1\nFilter 2: ON HSC Fc 9000 Hz Gain -2 dB Q 0.7')
    expect($('.mequal__problem')).toBeNull()
    await click(by('Use it'))
    expect(musicPrefs.get().eq).toEqual({ on: true, preset: 'custom', name: 'Pasted setting', preamp: -4, filters: [{ type: 'peak', hz: 1000, gain: 4, q: 1 }, { type: 'highshelf', hz: 9000, gain: -2, q: 0.7 }] })
    expect($('.mequal__paste')).toBeNull()
    expect(chosen()).toEqual(['Pasted setting'])
    // A setting that names its own preamp is taken at its word only as far as its filters leave room:
    // "Preamp: 30 dB" would be thirty decibels over the volume control the moment it was used.
    await click(by('Paste a setting for other headphones'))
    await write('Preamp: 30 dB\nFilter 1: ON PK Fc 1000 Hz Gain 4 dB Q 1')
    await click(by('Use it'))
    expect(musicPrefs.get().eq.preamp).toBe(-4)
    await click(by('Paste a setting for other headphones'))
    await write('Preamp: -9.5 dB\nFilter 1: ON PK Fc 1000 Hz Gain 4 dB Q 1\nFilter 2: ON HSC Fc 9000 Hz Gain -2 dB Q 0.7')
    await click(by('Use it'))
    expect(musicPrefs.get().eq.preamp).toBe(-9.5) // lower than it need be: the listener's choice
    await click(by('Paste a setting for other headphones'))
    await write('Filter 1: ON PK Fc 1000 Hz Gain 4 dB Q 1\nFilter 2: ON HSC Fc 9000 Hz Gain -2 dB Q 0.7')
    await click(by('Use it'))
    // Switched off it is kept, to be switched on again.
    await click(option('Off'))
    expect(chosen()).toEqual(['Off'])
    await click(option('Pasted setting'))
    expect(musicPrefs.get().eq).toMatchObject({ on: true, preset: 'custom', preamp: -4 })
    // A headphone picked over it: the pasted setting is gone from the list.
    await click(option('AKG K702'))
    expect(options().some((b) => b.querySelector('b')!.textContent === 'Pasted setting')).toBe(false)
    // The setting is this browser's to keep: it is there on the next visit.
    musicPrefs.reset()
    expect(musicPrefs.get().eq).toMatchObject({ on: true, preset: 'akg-k702', preamp: -6.1 })
    expect(musicPrefs.get().eq.filters.length).toBe(10)
    await act(async () => musicPrefs.set({ eq: { on: false, preset: 'none', preamp: 0, filters: [] } }))
  })

  it('draws the line to seek on in "now playing" as the song\'s own shape', async () => {
    const paths = () => $$('.mnow .mslider--wave svg:not(.mwave__done) path').map((p) => p.getAttribute('d'))
    const asked = () => calls.filter((c) => c.url.endsWith('/waveform')).map((c) => c.url)
    waveLevels = [0, 255, 128, 64]
    try {
      await act(async () => { player.playTracks(list, 0, { shuffle: false }) })
      await renderBar()
      // The bar's own line is the plain one, and nothing is asked before "now playing" is open.
      expect($$('.mslider--wave').length).toBe(0)
      expect(asked()).toEqual([])
      await click($('.mbar__cover'))
      // Its place is held at its size from the start, by a row of low bars...
      expect($('.mnow__song')!.className).toContain('mnow__song--wave')
      expect($('.mnow__controls .mslider--wave')).not.toBeNull()
      await settle()
      // ...and then it is the song: asked of the server once, for the one that plays.
      expect(asked()).toEqual(['/v1/music/tracks/a/waveform'])
      expect(paths()).toEqual([wavePath(waveBars([0, 255, 128, 64]))]) // one line to seek on
      expect(paths()[0]).not.toBe(wavePath(waveBars(null)))
      // What has played is the bright part: none of it yet.
      expect(($('.mnow__controls .mwave__done') as HTMLElement).style.clipPath).toMatch(/^inset\(0(px)? 100(\.00)?% 0(px)? 0(px)?\)$/)
      // It is still the thing to seek on.
      expect($('.mnow__controls .mslider')!.getAttribute('role')).toBe('slider')
      expect($('.mnow__controls .mslider')!.getAttribute('aria-label')).toBe('Seek')
      // The bar's line stays the plain one (under "now playing", out of reach).
      expect($('.mbar .mslider--wave')).toBeNull()
      // The next song has its own.
      waveLevels = [255, 255, 0, 0]
      await act(async () => player.next())
      await settle()
      expect(asked()).toEqual(['/v1/music/tracks/a/waveform', '/v1/music/tracks/b/waveform'])
      expect(paths()[0]).toBe(wavePath(waveBars([255, 255, 0, 0])))
      // Closed and opened again on a song already read: not asked again.
      await click($('.mbar__cover'))
      await click($('.mbar__cover'))
      await settle()
      expect(asked().length).toBe(2)
      expect(paths()[0]).toBe(wavePath(waveBars([255, 255, 0, 0])))
      // A file that gives none: the low bars stay, and nothing is said about it.
      waveLevels = null
      await act(async () => player.next())
      await settle()
      expect(paths()).toEqual([wavePath(waveBars(null))])
      expect(toast.text() ?? '').not.toContain('shape') // none said at all, or nothing about it
    } finally {
      waveLevels = [0, 255, 128, 64]
    }
  })

  it('leaves the line plain where the waveform is switched off, and asks for no shape', async () => {
    await act(async () => { musicPrefs.set({ waveform: false }); player.playTracks(list, 0, { shuffle: false }) })
    await renderBar()
    await click($('.mbar__cover'))
    await settle()
    expect($('.mnow__song')!.className).not.toContain('--wave')
    expect($$('.mslider--wave').length).toBe(0)
    expect($('.mnow__controls .mslider__line')).not.toBeNull()
    expect(calls.some((c) => c.url.endsWith('/waveform'))).toBe(false)
    // Switched on from the settings: it is there.
    await act(async () => musicPrefs.set({ waveform: true }))
    await settle()
    expect($('.mnow__controls .mslider--wave')).not.toBeNull()
    expect(calls.filter((c) => c.url.endsWith('/waveform')).length).toBe(1)
    musicPrefs.reset()
    expect(musicPrefs.get().waveform).toBe(true) // kept for the next visit
    await act(async () => musicPrefs.set({ waveform: false }))
    musicPrefs.reset()
    expect(musicPrefs.get().waveform).toBe(false)
  })

  it('asks for a larger cover where "now playing" is drawn larger', () => {
    // The steps "now playing" grows by (music.css, --now): by the window's width and height both.
    expect(nowCoverSize(1440, 900)).toBe(520)
    expect(nowCoverSize(1920, 1080)).toBe(640)
    expect(nowCoverSize(1920, 900)).toBe(520) // wide enough, not tall enough
    expect(nowCoverSize(2560, 1440)).toBe(840)
    expect(nowCoverSize(3440, 1440)).toBe(840) // an ultrawide screen is no taller
    expect(nowCoverSize(3840, 2160)).toBe(1200)
    expect(nowCoverSize(390, 844)).toBe(520)
  })

  it('says when a song would not play', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await act(async () => FakeAudio.made[0].fail())
    expect($('.mbar__error')!.textContent).toContain('"Song a" could not be played.')
    expect($('.mbar__title')!.textContent).toBe('Song b') // and went on
    await click(button('Dismiss'))
    expect($('.mbar__error')).toBeNull()
  })
})

describe('a list of songs', () => {
  const renderList = () => act(async () => root.render(<MemoryRouter><TrackList tracks={list} /></MemoryRouter>))

  it('plays the list from the song that is pressed, and marks it', async () => {
    await renderList()
    expect($$('.trow').length).toBe(3)
    await click($$('.trow')[1])
    expect(currentTrack()!.id).toBe('b')
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'hi'])
    expect($$('.trow')[1].className).toContain('trow--current')
    // A press on the song that is playing pauses it; it does not start it again.
    await click($$('.trow')[1])
    expect(player.get().playing).toBe(false)
    expect(currentTrack()!.id).toBe('b')
  })

  it('is a table: a cell in every row for each name over it, whatever the list leaves out', async () => {
    const cells = (el: Element) => Array.from(el.children)
    const full = [song('a', { year: 2019, playCount: 12, addedAt: '2026-11-24T10:00:00Z', albumId: 'al', album: 'The Album' }), song('b')]
    await act(async () => root.render(<MemoryRouter><TrackList tracks={full} header /></MemoryRouter>))
    expect(cells($('.trow--head')!).map((c) => c.textContent)).toEqual(['#', '', 'Title', 'Album', 'Year', 'Added', 'Plays', '', '', 'Time', ''])
    const [a, b] = $$('.trow:not(.trow--head)')
    // A row with a cell too few would put every later cell under the wrong name.
    expect(cells(a).length).toBe(11)
    expect(a.querySelector('.trow__year')!.textContent).toBe('2019')
    expect(a.querySelector('.trow__plays')!.textContent).toBe('12')
    expect(a.querySelector('.trow__added')!.textContent).toBe(addedDay('2026-11-24T10:00:00Z'))
    expect(addedDay('2026-11-24T10:00:00Z')).toMatch(/2026/)
    // Nothing known: the cell is there, and empty (not "0", not "Invalid Date").
    expect([b.querySelector('.trow__year'), b.querySelector('.trow__plays'), b.querySelector('.trow__added')].map((c) => c!.textContent)).toEqual(['', '', ''])
    expect(addedDay('not a day')).toBe('')
    expect(addedDay(undefined)).toBe('')

    // An album's own page: no cover, no album, and with the album go its year and the day (every row would say the same).
    await act(async () => root.render(<MemoryRouter><TrackList tracks={full} header hideAlbum hideCover /></MemoryRouter>))
    expect(cells($('.trow--head')!).map((c) => c.textContent)).toEqual(['#', 'Title', 'Plays', '', '', 'Time', ''])
    expect(cells($$('.trow:not(.trow--head)')[0]).length).toBe(7)
    expect($('.trow__year, .trow__added, .trow__album')).toBeNull()
    expect($('.tlist')!.className).toContain('tlist--noalbum')

    // A playlist: the handle is a column too.
    await act(async () => root.render(<MemoryRouter><TrackList tracks={full} header onMove={() => undefined} /></MemoryRouter>))
    expect(cells($('.trow--head')!).length).toBe(12)
    expect(cells($$('.trow:not(.trow--head)')[0]).length).toBe(12)
  })

  it('says the plays in the mark\'s place for a window with no column for them, and keeps the mark for one that has', async () => {
    const played = [song('hi', { codec: 'flac', container: 'flac', lossless: true, bitDepth: 24, sampleRate: 96000, playCount: 3 }), song('one', { playCount: 1 }), song('none')]
    await act(async () => root.render(<MemoryRouter><TrackList tracks={played} plays /></MemoryRouter>))
    const marks = $$('.trow__mark')
    // Both are in the cell; music.css shows the one the window has no other place for.
    expect(marks[0].querySelector('.trow__markplays')!.textContent).toBe('3 plays')
    expect(marks[0].querySelector('.trow__markq')!.textContent).toBe('Hi-Res')
    expect(marks[1].querySelector('.trow__markplays')!.textContent).toBe('1 play')
    expect(marks[2].querySelector('.trow__markplays')).toBeNull()
  })

  it('can be played from the keyboard: each row has a button that is the row\'s own press', async () => {
    await renderList()
    const buttons = () => $$('.trow:not(.trow--head) button.trow__n')
    expect(buttons().map((b) => b.getAttribute('aria-label'))).toEqual(list.map((t) => 'Play ' + t.title))
    expect($$('.trow[aria-current]').length).toBe(0)
    await click(buttons()[1]) // Enter or Space on a button is a press on it
    expect(currentTrack()!.id).toBe('b')
    expect(player.get().playing).toBe(true)
    expect(buttons()[1].getAttribute('aria-label')).toBe('Pause ' + list[1].title)
    expect($$('.trow[aria-current="true"]').length).toBe(1)
    expect($$('.trow')[1].getAttribute('aria-current')).toBe('true')
    await click(buttons()[1])
    expect(player.get().playing).toBe(false)
    expect(buttons()[1].getAttribute('aria-label')).toBe('Play ' + list[1].title)
  })

  it('plays in the order shown even when shuffle is on', async () => {
    await act(async () => player.setShuffle(true))
    await renderList()
    // Shuffled, the song pressed would be moved to the front of the queue.
    await click($$('.trow')[2])
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'hi'])
    expect(player.get().queue.index).toBe(2)
  })

  it('follows a link in a row without playing the row', async () => {
    await renderList()
    await click($$('.trow')[0].querySelector('.trow__artist a'))
    expect(currentTrack()).toBeNull()
  })

  it('likes a song at once, tells the server, and takes it back when the server refuses', async () => {
    await renderList()
    const heart = () => $$('.trow')[0].querySelector<HTMLElement>('.mheart')!
    expect(heart().getAttribute('aria-pressed')).toBe('false')
    await click(heart())
    expect(heart().getAttribute('aria-pressed')).toBe('true')
    expect(calls.some((c) => c.method === 'POST' && c.url === '/v1/music/favorites/track/a')).toBe(true)
    expect(currentTrack()).toBeNull() // the heart is not the row
    await click(heart())
    expect(calls.some((c) => c.method === 'DELETE' && c.url === '/v1/music/favorites/track/a')).toBe(true)
    expect(heart().getAttribute('aria-pressed')).toBe('false')
    failFavorite = true
    await click(heart())
    await settle()
    expect(heart().getAttribute('aria-pressed')).toBe('false')
  })

  it('copies a song\'s own address from its menu', async () => {
    const copied: string[] = []
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: async (t: string) => { copied.push(t) } } })
    await renderList()
    await click(button('More for Song b'))
    await click(item('Copy link'))
    await settle()
    expect(copied).toEqual([window.location.origin + '/music/song/b'])
    expect(toast.text()).toBe('Link copied')
  })

  it('puts a song next, or at the end, from its menu', async () => {
    await act(async () => player.playTracks([song('x'), song('y')], 0, { shuffle: false }))
    await renderList()
    await click(button('More for Song b'))
    await click(item('Play next'))
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['x', 'b', 'y'])
    expect($('.menu')).toBeNull()
    expect(toast.text()).toBe('Playing next')
    await click(button('More for Hi-Res Song'))
    await click(item('Add to queue'))
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['x', 'b', 'y', 'hi'])
    expect(toast.text()).toBe('Added to the queue')
    expect(currentTrack()!.id).toBe('x') // neither started anything
  })

  it('opens the same menu with the right mouse button, and closes it with Escape or a press elsewhere', async () => {
    await renderList()
    await act(async () => { $$('.trow')[1].dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: 40, clientY: 60 })) })
    expect(item('Play next')).not.toBeNull()
    expect(item('Go to artist')).not.toBeNull()
    expect(item('Go to album')).toBeNull() // Song b has no album
    await act(async () => { document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })) })
    expect($('.menu')).toBeNull()
    await act(async () => { $$('.trow')[2].dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true })) })
    expect(item('Go to album')).not.toBeNull()
    await act(async () => { document.body.dispatchEvent(new Event('pointerdown', { bubbles: true })) })
    expect($('.menu')).toBeNull()
    expect(currentTrack()).toBeNull()
  })

  it('closes a menu by a second press on its own ⋮, and moves it by a press on another row\'s', async () => {
    await renderList()
    // A real press is a pointer going down, then a click.
    const press = async (el: Element) => {
      await act(async () => { el.dispatchEvent(new Event('pointerdown', { bubbles: true })) })
      await click(el)
    }
    const open = (title: string) => button('More for ' + title)!.getAttribute('aria-expanded')
    await press(button('More for Song b')!)
    expect(open('Song b')).toBe('true')
    expect(item('Play next')).not.toBeNull()
    await press(button('More for Song b')!)
    expect(document.body.querySelector('.menu')).toBeNull() // closed, not closed and opened again
    expect(open('Song b')).toBe('false')
    await press(button('More for Song b')!)
    await press(button('More for Song a')!)
    expect([open('Song a'), open('Song b')]).toEqual(['true', 'false'])
    expect(document.body.querySelectorAll('.menu').length).toBe(1)
    // A press inside the menu does not close it before the entry is chosen.
    await press(item('Add to queue')!)
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a'])
  })

  it('adds a song to one of the profile\'s playlists from its menu', async () => {
    await renderList()
    await click(button('More for Song b'))
    await click(item('Add to playlist'))
    await settle()
    expect(item('New playlist')).not.toBeNull()
    expect(item('Morning')!.textContent).toContain('4')
    await click(item('Morning'))
    await settle()
    expect(calls.find((c) => c.method === 'POST' && c.url === '/v1/music/playlists/pl1/tracks')!.body).toEqual({ trackIds: ['b'] })
    expect(toast.text()).toBe('Added 1 song to Morning')
    expect($('.menu')).toBeNull()
  })

  // "Could not add to Morning" said nothing of why (audit 2026-12-20 WG-10).
  it('says why a song could not be added to a playlist', async () => {
    playlistFull = true
    try {
      await renderList()
      await click(button('More for Song b'))
      await click(item('Add to playlist'))
      await settle()
      await click(item('Morning'))
      await settle()
      expect(toast.text()).toBe('Could not add to Morning. That playlist is full.')
    } finally {
      playlistFull = false
    }
  })

  it('makes a new playlist with the song in it, and a press inside the name window does not close it', async () => {
    await renderList()
    await click(button('More for Hi-Res Song'))
    await click(item('Add to playlist'))
    await settle()
    await click(item('New playlist'))
    expect($('.menu')).toBeNull() // the window stands in for the menu
    const input = $('.mdialog input') as HTMLInputElement
    await act(async () => { input.dispatchEvent(new Event('pointerdown', { bubbles: true })) })
    expect($('.mdialog')).not.toBeNull()
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, 'Late')
      input.dispatchEvent(new Event('input', { bubbles: true }))
    })
    await act(async () => { $('.mdialog')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })) })
    await settle()
    expect(calls.find((c) => c.method === 'POST' && c.url === '/v1/music/playlists')!.body).toEqual({ name: 'Late', trackIds: ['hi'] })
    expect(toast.text()).toBe('Added 1 song to Late')
    expect($('.mdialog')).toBeNull()
  })

  it('drags a row to another place under a line of column names, which is not one of the rows', async () => {
    const moved: [number, number][] = []
    await act(async () => root.render(<MemoryRouter><TrackList tracks={[...list, song('d')]} header onMove={(a, b) => moved.push([a, b])} /></MemoryRouter>))
    // jsdom lays nothing out: the names take the first 36 px, each song 50 px under them.
    const place = (el: HTMLElement, top: number, height: number) => { el.getBoundingClientRect = () => ({ top, bottom: top + height, left: 0, right: 300, width: 300, height, x: 0, y: top, toJSON: () => ({}) }) }
    place(document.body.querySelector<HTMLElement>('.trow--head')!, 0, 36)
    const songRows = () => Array.from(document.body.querySelectorAll<HTMLElement>('.trow:not(.trow--head)'))
    songRows().forEach((r, i) => place(r, 36 + i * 50, 50))
    // jsdom gives the list no box, which reads as "the pointer is at its edge": the list would scroll by itself, a frame at a time.
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 0)
    const pointer = (el: Element, type: string, y: number) => act(async () => { el.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, clientY: y, button: 0 })) })
    const grip = button('Move Song a')!
    await pointer(grip, 'pointerdown', 60)
    await pointer(grip, 'pointermove', 170) // past the middle of the third song (136 to 186)
    expect(songRows().map((r) => r.style.transform)).toEqual(['translateY(110px)', 'translateY(-50px)', 'translateY(-50px)', ''])
    // The line of names is not a row: it neither moves nor counts as a place.
    expect(document.body.querySelector<HTMLElement>('.trow--head')!.style.transform).toBe('')
    expect(document.body.querySelector('.trow--head')!.className).not.toMatch(/is-dragged|is-aside/)
    await pointer(grip, 'pointerup', 170)
    expect(moved).toEqual([[0, 2]])
    // Taken up and let go in its own place: nothing is asked for.
    await pointer(button('Move Song b')!, 'pointerdown', 110)
    await pointer(button('Move Song b')!, 'pointermove', 118)
    await pointer(button('Move Song b')!, 'pointerup', 118)
    expect(moved).toEqual([[0, 2]])
    // The first row has nowhere to go up to, the last nowhere to go down to.
    await act(async () => { button('Move Song a')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true, cancelable: true })) })
    await act(async () => { button('Move Song d')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true })) })
    expect(moved).toEqual([[0, 2]])
    // The arrow keys keep the keyboard on the handle of the place the row went to.
    const raf = vi.spyOn(window, 'requestAnimationFrame').mockImplementation((f) => { f(0); return 0 })
    await act(async () => { button('Move Song b')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true })) })
    expect(moved).toEqual([[0, 2], [1, 2]])
    expect(document.activeElement).toBe(button('Move Hi-Res Song')) // the handle at the third place
    raf.mockRestore()
    expect(currentTrack()).toBeNull()
  })

  it('shows the names of the columns, and a handle on each row only where rows can be moved', async () => {
    const moved: [number, number][] = []
    await act(async () => root.render(<MemoryRouter><TrackList tracks={list} header onMove={(a, b) => moved.push([a, b])} rowMenu={(t) => [{ label: 'Remove ' + t.id, onSelect: () => moved.push([-1, -1]) }]} /></MemoryRouter>))
    expect($('.trow--head')!.textContent).toContain('Title')
    expect($$('.trow:not(.trow--head)').length).toBe(3)
    await act(async () => { button('Move Song a')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true })) })
    expect(moved).toEqual([[0, 1]])
    expect(currentTrack()).toBeNull()
    // The row's own entry is in its menu.
    await click(button('More for Song b'))
    await click(item('Remove b'))
    expect(moved).toEqual([[0, 1], [-1, -1]])
    await renderList()
    expect(button('Move Song a')).toBeNull()
    expect($('.trow--head')).toBeNull()
  })
})

describe('a tile', () => {
  it('plays an album from the button on its picture, or puts it in the queue from its menu', async () => {
    const album = { id: 'al', title: 'The Album', artistId: 'ar', artist: 'Someone', trackCount: 2, durationMs: 1, addedAt: '', favorite: false }
    await act(async () => root.render(<MemoryRouter><AlbumTile album={album} /></MemoryRouter>))
    expect($('.mtile__name')!.getAttribute('href')).toBe('/music/album/al')
    await click(button('Play The Album'))
    await settle()
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['m', 'n'])
    expect(player.get().playing).toBe(true)
    await click(button('More for The Album'))
    expect(item('Shuffle')).not.toBeNull()
    await click(item('Add to queue'))
    await settle()
    // The album is the queue already: its songs are not put in twice (the one playing stays, the other is moved to the end).
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['m', 'n'])
    expect(toast.text()).toBe('2 songs added to the queue')
  })

  it('says it is the one playing, as a song\'s tile does: its button stays, pauses and goes on', async () => {
    const album = { id: 'al', title: 'The Album', artistId: 'ar', artist: 'Someone', trackCount: 2, durationMs: 1, addedAt: '', favorite: false }
    const other = { ...album, id: 'other', title: 'Another Album' }
    await act(async () => root.render(<MemoryRouter><AlbumTile album={album} /><AlbumTile album={other} /></MemoryRouter>))
    const tiles = () => $$('.mtile')
    expect(tiles().map((t) => t.className.includes('mtile--current'))).toEqual([false, false])
    await click(button('Play The Album'))
    await settle()
    // Its tile, and only its tile: the button is "Pause" now, and music.css keeps it in view and the name in the brand colour.
    expect(tiles().map((t) => t.className.includes('mtile--current'))).toEqual([true, false])
    expect(button('Pause The Album')).not.toBeNull()
    expect(button('Play The Album')).toBeNull()
    expect(button('Play Another Album')).not.toBeNull()
    // On to its second song, then the button: it pauses there. It does not start the album again.
    await act(async () => player.next())
    await click(button('Pause The Album'))
    expect(player.get().playing).toBe(false)
    expect(currentTrack()!.id).toBe('n')
    expect(tiles()[0].className).toContain('mtile--current') // paused on it: still the one
    await click(button('Play The Album'))
    expect(player.get().playing).toBe(true)
    expect(currentTrack()!.id).toBe('n')
    // Songs played from a list of songs are not "the album playing", though they are on it.
    await act(async () => player.playTracks([song('m', { albumId: 'al' })], 0, { shuffle: false }))
    expect(tiles().map((t) => t.className.includes('mtile--current'))).toEqual([false, false])
    expect(button('Play The Album')).not.toBeNull()
  })

  it('knows an artist from an album from a playlist of the same id, and a queue that was cleared', async () => {
    const album = { id: 'x', title: 'The Album', artistId: 'x', artist: 'Someone', trackCount: 2, durationMs: 1, addedAt: '', favorite: false }
    const artist = { id: 'x', name: 'Someone', trackCount: 2, albumCount: 1, favorite: false }
    const list = { id: 'x', name: 'A list', trackCount: 2, durationMs: 1, art: [], createdAt: '', updatedAt: '' }
    await act(async () => root.render(<MemoryRouter><AlbumTile album={album} /><ArtistTile artist={artist} /><PlaylistTile playlist={list} /></MemoryRouter>))
    const lit = () => $$('.mtile').map((t) => t.className.includes('mtile--current'))
    await act(async () => player.playTracks([song('a')], 0, { shuffle: false, from: { kind: 'artist', id: 'x' } }))
    expect(lit()).toEqual([false, true, false])
    await act(async () => player.playTracks([song('a')], 0, { shuffle: false, from: { kind: 'playlist', id: 'x' } }))
    expect(lit()).toEqual([false, false, true])
    await act(async () => player.clear())
    expect(lit()).toEqual([false, false, false])
  })

  it('is what plays when a row of its own list is pressed, or Play in its menu', async () => {
    const album = { id: 'al', title: 'The Album', artistId: 'ar', artist: 'Someone', trackCount: 2, durationMs: 1, addedAt: '', favorite: false }
    await act(async () => root.render(<MemoryRouter><AlbumTile album={album} /><TrackList tracks={[song('m'), song('n')]} from={{ kind: 'album', id: 'al' }} /></MemoryRouter>))
    await click($$('.trow')[1])
    expect(player.get().from).toEqual({ kind: 'album', id: 'al' })
    expect($('.mtile')!.className).toContain('mtile--current')
    await act(async () => player.clear())
    await click(button('More for The Album'))
    await click(item('Play'))
    await settle()
    expect(player.get().from).toEqual({ kind: 'album', id: 'al' })
    expect($('.mtile')!.className).toContain('mtile--current')
  })
})

describe('the bar across pages', () => {
  let go: (to: string) => void = () => undefined
  function Nav() {
    go = useNavigate()
    return null
  }
  const renderApp = (at = '/') =>
    act(async () =>
      root.render(
        <MemoryRouter initialEntries={[at]}>
          <Nav />
          <Routes>
            <Route path="*" element={<p>page</p>} />
          </Routes>
          <MusicBarHost />
        </MemoryRouter>,
      ),
    )

  it('is not there until something is played', async () => {
    await renderApp()
    await settle()
    expect($('.mbar')).toBeNull()
    expect(document.body.classList.contains('has-mbar')).toBe(false)
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await settle()
    await settle()
    expect($('.mbar__title')!.textContent).toBe('Song a')
    expect(document.body.classList.contains('has-mbar')).toBe(true)
  })

  it('stays on another page, and steps aside for a video, pausing the music', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderApp('/music')
    await settle()
    await settle()
    await act(async () => go('/series/x'))
    expect($('.mbar__title')!.textContent).toBe('Song a')
    expect(player.get().playing).toBe(true)
    await act(async () => go('/watch/episode-1'))
    expect($('.mbar')).toBeNull()
    expect(player.get().playing).toBe(false)
    expect(FakeAudio.made[0].paused).toBe(true)
    expect(document.body.classList.contains('has-mbar')).toBe(false)
    // Back from the video: the bar returns, still paused.
    await act(async () => go('/'))
    await settle()
    expect($('.mbar__title')!.textContent).toBe('Song a')
    expect(player.get().playing).toBe(false)
  })
})
