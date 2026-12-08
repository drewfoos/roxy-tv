// @vitest-environment jsdom
// A list of songs, its rows' menus and the window that asks for a name, while things
// change around them: the list is refreshed, the player goes on to the next song.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { playingRow, TrackList } from './Parts'
import { player, resetPlayerForTests } from './player'
import { SLIDE_MS } from './Reorder'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const song = (id: string): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Artist ' + id, artistId: 'artist-' + id, artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000, container: 'mp3', codec: 'mp3', bitrate: 320000, lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '',
})
const list = [song('a'), song('b'), song('c'), song('d')]

let host: HTMLDivElement
let root: Root
const one = (sel: string) => document.body.querySelector<HTMLElement>(sel)
const all = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const button = (label: string) => all('button').find((b) => b.getAttribute('aria-label') === label) ?? null
const item = (text: string) => all('[role="menuitem"]').find((b) => b.textContent!.trim().startsWith(text)) ?? null
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const key = (el: Element | null, k: string) => act(async () => { el!.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true })) })
const settle = async () => { for (let i = 0; i < 6; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }
const draw = (tracks: MusicTrack[], props: Partial<Parameters<typeof TrackList>[0]> = {}) =>
  act(async () =>
    root.render(
      <MemoryRouter>
        <TrackList tracks={tracks} {...props} />
      </MemoryRouter>,
    ),
  )
const rows = () => all('.trow:not(.trow--head)')
const queued = () => player.get().queue.tracks.map((t) => t.title)

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('{"playlists":[]}', { status: 200, headers: { 'Content-Type': 'application/json' } }))))
  localStorage.clear()
  session.set({ token: 't', userId: 'u', userName: 'n', isAdmin: false, profileId: 'p', profileName: 'P', profileHasAvatar: false, profileAvatarKey: '' })
  resetPlayerForTests()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  document.querySelectorAll('.mtoast').forEach((t) => t.remove())
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe("a row's menu", () => {
  it('stays its row\'s when the list changes under it', async () => {
    await draw(list)
    await click(button('More for Song b'))
    expect(one('.trow--open .trow__title')!.textContent).toBe('Song b')
    // The list is read again and one more song sorts in above.
    await draw([song('0'), ...list])
    expect(one('.trow--open .trow__title')!.textContent).toBe('Song b')
    await click(item('Add to queue'))
    await settle()
    expect(queued()).toEqual(['Song b'])
  })

  it('closes when its row is gone from the list', async () => {
    await draw(list)
    await click(button('More for Song b'))
    expect(item('Add to queue')).not.toBeNull()
    await draw([song('a'), song('c')])
    await settle()
    expect(item('Add to queue')).toBeNull()
    expect(one('.trow--open')).toBeNull()
  })

  it('hands a row\'s own entries the row it is at now, not the one it was opened at', async () => {
    const removed: string[] = []
    const rowMenu = (t: MusicTrack, i: number) => [{ label: 'Remove', onSelect: () => removed.push(`${t.id}@${i}`) }]
    await draw(list, { rowMenu })
    await click(button('More for Song c'))
    await draw([song('0'), ...list], { rowMenu })
    await click(item('Remove'))
    expect(removed).toEqual(['c@3'])
  })

  it('takes the keyboard when it opens, is walked with the arrows, and gives the keyboard back', async () => {
    await draw(list)
    const opener = button('More for Song b')!
    opener.focus()
    await click(opener)
    await settle()
    const items = all('[role="menuitem"]')
    expect(items.length).toBeGreaterThan(3)
    expect(document.activeElement).toBe(items[0])
    await key(items[0], 'ArrowDown')
    expect(document.activeElement).toBe(items[1])
    await key(items[1], 'ArrowUp')
    await key(items[0], 'ArrowUp') // round to the last
    expect(document.activeElement).toBe(items[items.length - 1])
    await key(items[items.length - 1], 'Home')
    expect(document.activeElement).toBe(items[0])
    await key(items[0], 'End')
    expect(document.activeElement).toBe(items[items.length - 1])
    await key(document.body, 'Escape')
    await settle()
    expect(item('Add to queue')).toBeNull()
    expect(document.activeElement).toBe(opener)
  })
})

describe('the window that asks for a name', () => {
  it('leaves what is being typed alone when the player goes on to the next song', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await draw(list)
    await click(button('More for Song b'))
    await click(item('Add to playlist'))
    await settle()
    await click(item('New playlist'))
    const input = one('.mdialog input') as HTMLInputElement
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, 'Road tr')
      input.dispatchEvent(new Event('input', { bubbles: true }))
    })
    input.setSelectionRange(7, 7)
    await act(async () => player.next()) // the list is drawn anew: the row that plays is another
    expect(one('.mdialog input')).toBe(input)
    expect([input.selectionStart, input.selectionEnd]).toEqual([7, 7]) // not 0..7: the next key would replace all of it
    // Escape still closes it, with the window's owner drawn many times since it opened.
    await key(input, 'Escape')
    expect(one('.mdialog')).toBeNull()
  })
})

describe('the row that plays', () => {
  const twice = [song('a'), song('b'), song('a')]
  const from = { kind: 'playlist' as const, id: 'pl' }
  const rowKey = (_: MusicTrack, i: number) => 'entry-' + i

  it('is one row, the one the queue is at, in a list that holds a song twice', async () => {
    await draw(twice, { from, rowKey })
    await click(rows()[0])
    expect(rows().map((r) => r.className.includes('trow--current'))).toEqual([true, false, false])
    // A press on the song's other row goes there: it is not "the one playing" to be paused.
    await click(rows()[2])
    expect(player.get().queue.index).toBe(2)
    expect(player.get().playing).toBe(true)
    expect(rows().map((r) => r.className.includes('trow--current'))).toEqual([false, false, true])
    // ... and a press on the row that does play pauses it.
    await click(rows()[2])
    expect(player.get().playing).toBe(false)
    expect(player.get().queue.index).toBe(2)
  })

  it('is found by the song where the list is not what plays (a search, another order)', () => {
    const state = (index: number, over = {}) => ({ ...player.get(), queue: { tracks: [song('x'), song('a'), song('y')], index, unshuffled: null }, shuffle: false, from: null, ...over })
    expect(playingRow(twice, state(1))).toBe(0) // the first of its rows
    expect(playingRow(twice, state(0))).toBe(-1) // a song the list does not hold
    expect(playingRow(twice, { ...player.get(), queue: { tracks: [], index: -1, unshuffled: null } })).toBe(-1)
    // The list itself is what plays, in its order: the queue's own place.
    const own = { ...player.get(), queue: { tracks: twice, index: 2, unshuffled: null }, shuffle: false, from }
    expect(playingRow(twice, own, from)).toBe(2)
    // Shuffled, or started from something else: places do not line up, so by the song.
    expect(playingRow(twice, { ...own, shuffle: true }, from)).toBe(0)
    expect(playingRow(twice, { ...own, from: { kind: 'album', id: 'x' } }, from)).toBe(0)
    expect(playingRow(twice, own)).toBe(0)
  })
})

describe('a row dragged to another place', () => {
  it('keeps its move when another row is taken up while it still glides into place', async () => {
    vi.useFakeTimers()
    vi.stubGlobal('matchMedia', (q: string) => ({ matches: false, media: q }))
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 0)
    const moved: [number, number][] = []
    await draw(list, { onMove: (f, t) => moved.push([f, t]) })
    all('.trow').forEach((r, i) => {
      r.getBoundingClientRect = () => ({ top: i * 50, bottom: i * 50 + 50, left: 0, right: 300, width: 300, height: 50, x: 0, y: i * 50, toJSON: () => ({}) }) as DOMRect
    })
    const pointer = (el: Element, type: string, y: number) => act(async () => { el.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, clientY: y, button: 0 })) })
    const grip = button('Move Song a')!
    await pointer(grip, 'pointerdown', 20)
    await pointer(grip, 'pointermove', 130)
    await pointer(grip, 'pointerup', 130) // dropped two rows down: it glides for a moment before the list is told
    await act(async () => { vi.advanceTimersByTime(SLIDE_MS / 3) })
    const other = button('Move Song d')!
    await pointer(other, 'pointerdown', 170)
    await pointer(other, 'pointerup', 170)
    await act(async () => { vi.advanceTimersByTime(SLIDE_MS * 3) })
    expect(moved).toEqual([[0, 2]])
  })
})
