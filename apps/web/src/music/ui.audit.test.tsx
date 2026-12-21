// @vitest-environment jsdom
// What an audit of the music's pages and parts found (2026-12-13), each as the case that showed it.
import { act, Profiler } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { music, type MusicTrack } from '../api/music'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { forgetShapes, MusicBar } from './MusicBar'
import { HeartButton, TrackList } from './Parts'
import { player, resetPlayerForTests } from './player'
import { toast } from './toast'
import { connection } from '../api/connection'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const song = (id: string, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Artist ' + id, artistId: 'artist-' + id, artists: [{ id: 'artist-' + id, name: 'Artist ' + id }],
  durationMs: 200000, container: 'mp3', codec: 'mp3', bitrate: 320000, lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})
const withLyrics = song('ly', { lyrics: 'lrc' })
const list = [song('a'), song('b'), withLyrics]

let host: HTMLDivElement
let root: Root
const $ = (sel: string) => document.body.querySelector<HTMLElement>(sel)
const $$ = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
const item = (text: string) => $$('.menu [role="menuitem"]').find((b) => b.textContent!.trim().startsWith(text)) ?? null
const button = (label: string) => $$('button').find((b) => b.getAttribute('aria-label') === label) ?? null
const byText = (text: string) => $$('button').find((b) => b.textContent!.trim().startsWith(text)) ?? null
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
const settle = async () => { for (let i = 0; i < 6; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) }) }
const key = async (el: Element, k: string) => {
  const e = new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true })
  await act(async () => { el.dispatchEvent(e) })
  return e
}

let scrolls: { top?: number; behavior?: string }[] = []

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  forgetShapes()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string; body?: string }) => {
      const method = init?.method ?? 'GET'
      const body = url.endsWith('/lyrics')
        ? { source: 'lrc', synced: true, lines: [{ ms: 0, text: 'First line' }, { ms: 30000, text: 'Second line' }, { ms: 60000, text: 'Third line' }] }
        : url === '/v1/music'
          ? { counts: { tracks: 3, albums: 0, artists: 3 }, scanning: false }
          : url === '/v1/music/playlists'
            ? { playlists: [{ id: 'pl1', name: 'Morning', trackCount: 4, durationMs: 1, art: [] }] }
            : url.endsWith('/waveform')
              ? { levels: [0, 255, 128, 64] }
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
  scrolls = []
  Element.prototype.scrollIntoView = vi.fn()
  Element.prototype.scrollTo = function (this: Element, o: { top?: number; behavior?: string }) {
    if (this.classList.contains('mlyrics')) scrolls.push({ top: o?.top, behavior: o?.behavior })
  } as unknown as typeof Element.prototype.scrollTo
})

afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  document.body.className = ''
  document.querySelectorAll('.mtoast').forEach((t) => t.remove())
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

const renderBar = () => act(async () => root.render(<MemoryRouter><MusicBar /></MemoryRouter>))

describe('the keyboard in a menu', () => {
  it('leaves a box that is written in its own arrows, Home and End', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Playback settings'))
    await settle()
    await click(byText('Equalizer'))
    await settle()
    await click(byText('Paste a setting'))
    await settle()
    const area = $('.mequal__paste textarea') as HTMLTextAreaElement
    expect(area).not.toBeNull()
    for (const k of ['ArrowDown', 'ArrowUp', 'Home', 'End']) {
      area.focus()
      const e = await key(area, k)
      expect(e.defaultPrevented, k).toBe(false)
      expect(document.activeElement, k).toBe(area)
    }
  })

  it('stays in the menu when what is in it is changed for something else', async () => {
    await act(async () => root.render(<MemoryRouter><TrackList tracks={list} /></MemoryRouter>))
    const opener = button('More for Song b')!
    opener.focus()
    await click(opener)
    await settle()
    const add = item('Add to playlist')!
    add.focus()
    await click(add)
    await settle()
    expect($('.mmenu')?.contains(document.activeElement), 'the keyboard is in the list of playlists').toBe(true)
    const before = document.activeElement
    await key(document.activeElement!, 'ArrowDown')
    expect(document.activeElement).not.toBe(before)
    expect($('.mmenu')?.contains(document.activeElement)).toBe(true)
  })

  it('is closed by a press on another open thing\'s button (it was taken for the menu\'s own)', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await act(async () => root.render(<MemoryRouter><TrackList tracks={list} /><MusicBar /></MemoryRouter>))
    await click(button('Queue'))
    await settle()
    expect(button('Queue')!.getAttribute('aria-expanded')).toBe('true')
    const more = $$('.tlist .trow__menu button')[1]
    more.getBoundingClientRect = () => ({ left: 300, right: 330, width: 30, top: 80, bottom: 110, height: 30, x: 300, y: 80, toJSON: () => ({}) }) as DOMRect
    await click(more)
    await settle()
    expect(item('Add to queue')).not.toBeNull()
    await act(async () => { button('Queue')!.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true, cancelable: true })) })
    await settle()
    expect(item('Add to queue'), 'the row\'s menu').toBeNull()
    // Its own button still closes it by its own press (and does not open it again).
    await click(more)
    await settle()
    expect(item('Add to queue')).not.toBeNull()
    await act(async () => { more.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true, cancelable: true })) })
    await click(more)
    await settle()
    expect(item('Add to queue')).toBeNull()
  })
})

describe('the lyrics', () => {
  it('stay on the line being sung when the view is drawn again for the same song', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    // 45 s in: the second line is being sung.
    await act(async () => { FakeAudio.made.forEach((a) => { (a as unknown as { currentTime: number }).currentTime = 45 }); player.seek(45) })
    await click(button('Lyrics'))
    await settle()
    expect($('.mlyrics__line.on')?.textContent).toBe('Second line')
    scrolls = []
    // To the visualizer and back: the lyrics view is made anew, its lyrics kept.
    await click($$('.mnow__switch button').find((b) => b.getAttribute('aria-label') === 'Visualizer')!)
    await settle()
    await click($$('.mnow__switch button').find((b) => b.getAttribute('aria-label') === 'Lyrics')!)
    await settle()
    expect($('.mlyrics__line.on')?.textContent).toBe('Second line')
    // (To the line: asked for with a way of moving. To the top: asked for without one.)
    expect(scrolls.length).toBeGreaterThan(0)
    expect(scrolls.filter((s) => s.behavior === undefined), 'sent to the top after going to the line').toEqual([])
  })
})

describe('the lines that are dragged', () => {
  it('answer the main button only: a right-click on the seek line does not move the song', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await act(async () => { FakeAudio.made.forEach((a) => { (a as unknown as { duration: number }).duration = 200 }) })
    await settle()
    const seek = $$('[role="slider"]').find((s) => s.getAttribute('aria-label') === 'Seek')!
    seek.getBoundingClientRect = () => ({ left: 0, right: 200, width: 200, top: 0, bottom: 20, height: 20, x: 0, y: 0, toJSON: () => ({}) }) as DOMRect
    const before = player.progress().position
    await act(async () => { seek.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 150, button: 2 })) })
    expect(seek.className).not.toContain('mslider--drag')
    await act(async () => { seek.dispatchEvent(new MouseEvent('pointerup', { bubbles: true, cancelable: true, clientX: 150, button: 2 })) })
    expect(player.progress().position).toBe(before)
    // The main button does.
    await act(async () => { seek.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 150, button: 0 })) })
    await act(async () => { seek.dispatchEvent(new MouseEvent('pointerup', { bubbles: true, cancelable: true, clientX: 150, button: 0 })) })
    expect(player.progress().position).toBe(150)
  })
})

describe('a line that is dragged, with the keyboard', () => {
  it("has a slider's keys: Home and End its ends, Page Up and Down a tenth", async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const volume = $$('[role="slider"]').find((s) => s.getAttribute('aria-label') === 'Volume')!
    await key(volume, 'Home')
    expect(player.get().volume).toBe(0)
    await key(volume, 'End')
    expect(player.get().volume).toBe(1)
    await key(volume, 'PageDown')
    expect(player.get().volume).toBeCloseTo(0.9, 5)
    const e = await key(volume, 'PageUp')
    expect(player.get().volume).toBe(1)
    expect(e.defaultPrevented).toBe(true)
  })
})

describe('the queue, with the keyboard', () => {
  it('says which song plays, and has a button to play each song by', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    await settle()
    const rows = $$('.qrow')
    expect(rows.map((r) => r.getAttribute('aria-current'))).toEqual(['true', null, null])
    expect(rows[0].querySelector('button.qrow__art')?.getAttribute('aria-label')).toBe('Pause Song a')
    const play = rows[1].querySelector('button.qrow__art')!
    expect(play.getAttribute('aria-label')).toBe('Play Song b')
    await click(play)
    await settle()
    expect(player.get().queue.index).toBe(1)
    expect($$('.qrow').map((r) => r.getAttribute('aria-current'))).toEqual([null, 'true', null])
  })

  it('keeps the rows it has when a song before them is moved or taken out (each was made anew, cover and all)', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    await settle()
    const [a, b, c] = $$('.qrow')
    await act(async () => player.move(0, 2))
    await settle()
    const moved = $$('.qrow')
    expect(moved.length).toBe(3)
    expect([moved[0] === b, moved[1] === c, moved[2] === a]).toEqual([true, true, true])
    await act(async () => player.remove(0))
    await settle()
    const left = $$('.qrow')
    expect([left.length, left[0] === c, left[1] === a]).toEqual([2, true, true])
  })
})

describe('a strip of tabs, with the keyboard', () => {
  const key = async (name: string) => {
    await act(async () => {
      document.activeElement!.dispatchEvent(new KeyboardEvent('keydown', { key: name, bubbles: true, cancelable: true }))
    })
    await settle()
  }
  it('is one stop for Tab, with the arrows, Home and End to go along it; the tab gone to is the tab chosen', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    await click(button('Lyrics'))
    await settle()
    const tabs = () => $$('.mnow__switch [role="tab"]')
    const chosen = () => tabs().find((t) => t.getAttribute('aria-selected') === 'true')!.getAttribute('aria-label')
    // (The queue is no tab: it is the big player's Queue button's, over the player.)
    expect(tabs().map((t) => t.getAttribute('aria-label'))).toEqual(['Lyrics', 'Visualizer'])
    expect(chosen()).toBe('Lyrics')
    // Only the chosen tab is a stop for the Tab key.
    expect(tabs().map((t) => t.tabIndex)).toEqual([0, -1])
    // What it shows says which tab it belongs to.
    const panel = $('.mnow__panel')!
    expect(panel.getAttribute('role')).toBe('tabpanel')
    expect(panel.getAttribute('aria-labelledby')).toBe(tabs()[0].id)
    expect(tabs()[0].getAttribute('aria-controls')).toBe(panel.id)
    tabs()[0].focus()
    await key('ArrowRight')
    expect(chosen()).toBe('Visualizer')
    expect(document.activeElement).toBe(tabs()[1])
    expect(tabs().map((t) => t.tabIndex)).toEqual([-1, 0])
    await key('Home')
    await key('End')
    expect(chosen()).toBe('Visualizer')
    await key('ArrowRight') // round to the first
    expect(chosen()).toBe('Lyrics')
    await key('ArrowLeft') // and back round to the last
    expect(chosen()).toBe('Visualizer')
    await key('Home')
    expect(chosen()).toBe('Lyrics')
    expect(document.activeElement).toBe(tabs()[0])
    // Any other key is the page's own.
    await key('a')
    expect(chosen()).toBe('Lyrics')
  })

  it('says of the two buttons that open "now playing" which of them is on', async () => {
    await act(async () => player.playTracks(list, 2, { shuffle: false }))
    await renderBar()
    const pressed = () => [button('Lyrics'), button('Visualizer')].map((b) => b!.getAttribute('aria-pressed'))
    expect(pressed()).toEqual(['false', 'false'])
    await click(button('Visualizer'))
    await settle()
    // (Inside "now playing" the same names are its tabs; the bar's own buttons are the ones outside it.)
    const bar = (label: string) => $$('.mbar button').find((b) => b.getAttribute('aria-label') === label && !b.closest('.mnow'))!
    expect([bar('Lyrics'), bar('Visualizer')].map((b) => b.getAttribute('aria-pressed'))).toEqual(['false', 'true'])
  })
})

describe('what is drawn again when the volume is dragged', () => {
  it('is not a list of songs, nor the queue: they go by the song that plays, not by the whole player', async () => {
    const many = Array.from({ length: 300 }, (_, i) => song('s' + i))
    let draws = 0
    await act(async () => player.playTracks(many, 0, { shuffle: false }))
    await act(async () =>
      root.render(
        <MemoryRouter>
          <Profiler id="list" onRender={() => { draws++ }}>
            <TrackList tracks={many} header />
          </Profiler>
        </MemoryRouter>,
      ),
    )
    draws = 0
    for (let v = 0; v < 20; v++) await act(async () => player.setVolume(0.2 + v / 100))
    expect(draws, 'times the list was drawn for twenty steps of the volume').toBe(0)
    // What it does go by still draws it: another song, and playing or not.
    await act(async () => player.next())
    expect(draws).toBeGreaterThan(0)
    expect($$('.trow--current .trow__title')[0]?.textContent).toBe('Song s1')
    draws = 0
    await act(async () => player.pause())
    expect(draws).toBeGreaterThan(0)
  })
})

describe('"now playing" on a narrow screen', () => {
  it('has the playback settings (the bar has no room for their button there)', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click($('.mbar__cover'))
    await settle()
    // (Among its own controls, on every screen: it is in the bar's place.)
    const settings = $('.mnow .mnow__tools button[aria-label="Playback settings"]')
    expect(settings?.getAttribute('aria-label')).toBe('Playback settings')
    await click(settings)
    await settle()
    expect($('.mset')).not.toBeNull()
    expect(settings!.getAttribute('aria-expanded')).toBe('true')
  })
})

describe('a row carried in a list that does not scroll itself (a playlist on its page)', () => {
  const laidOut = (many: MusicTrack[]) => {
    // The list starts 300 px down the window and is 60 rows of 56 px: it ends far below it.
    const rows = $$('.trow')
    expect(rows.length).toBe(many.length)
    rows.forEach((r, i) => {
      r.getBoundingClientRect = () => ({ top: 300 + i * 56, bottom: 300 + i * 56 + 56, left: 0, right: 900, width: 900, height: 56, x: 0, y: 300 + i * 56, toJSON: () => ({}) }) as DOMRect
    })
    return rows
  }
  const pointer = (el: Element, type: string, y: number) => act(async () => { el.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, clientY: y, button: 0 })) })

  it('is carried over the other rows without the list being drawn again at each of them', async () => {
    const many = Array.from({ length: 60 }, (_, i) => song('s' + i))
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 1)
    let draws = 0
    const moved: [number, number][] = []
    await act(async () =>
      root.render(
        <MemoryRouter>
          <Profiler id="list" onRender={() => { draws++ }}>
            <TrackList tracks={many} onMove={(from, to) => void moved.push([from, to])} />
          </Profiler>
        </MemoryRouter>,
      ),
    )
    const rows = laidOut(many)
    const grip = button('Move Song s0')!
    await pointer(grip, 'pointerdown', 320)
    draws = 0
    // Down over five rows, a row at a time.
    for (let y = 376; y <= 320 + 5 * 56; y += 56) await pointer(grip, 'pointermove', y)
    expect(rows[1].style.transform, 'the rows it passed have moved out of its way').toBe('translateY(-56px)')
    expect(draws, 'times the whole list was drawn while a row was carried over five others').toBe(0)
    await pointer(grip, 'pointerup', 320 + 5 * 56)
    await settle()
    expect(moved).toEqual([[0, 5]])
  })

  it('scrolls the page when it comes to the window\'s edge', async () => {
    const many = Array.from({ length: 60 }, (_, i) => song('s' + i))
    let frame: FrameRequestCallback | null = null
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((cb) => { frame = cb; return 1 })
    const scrolledBy: number[] = []
    vi.stubGlobal('scrollBy', (_x: number, y: number) => void scrolledBy.push(y))
    await act(async () => root.render(<MemoryRouter><TrackList tracks={many} onMove={() => undefined} /></MemoryRouter>))
    laidOut(many)
    const grip = button('Move Song s0')!
    await pointer(grip, 'pointerdown', 320)
    await pointer(grip, 'pointermove', window.innerHeight - 2)
    expect(frame, 'a frame was asked for: the page is to scroll').not.toBeNull()
    await act(async () => frame!(0))
    expect(scrolledBy.length).toBeGreaterThan(0)
    expect(scrolledBy[0]).toBeGreaterThan(0)
    await pointer(grip, 'pointerup', window.innerHeight - 2)
  })

  it('stays with the pointer when the page is scrolled under it', async () => {
    const many = Array.from({ length: 60 }, (_, i) => song('s' + i))
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 1)
    await act(async () => root.render(<MemoryRouter><TrackList tracks={many} onMove={() => undefined} /></MemoryRouter>))
    const rows = laidOut(many)
    const grip = button('Move Song s0')!
    await pointer(grip, 'pointerdown', 320)
    await pointer(grip, 'pointermove', 330)
    expect(rows[0].style.transform).toBe('translateY(10px)')
    // The wheel turns the page 100 px on; the pointer has not moved.
    Object.defineProperty(window, 'scrollY', { value: 100, configurable: true })
    await act(async () => { window.dispatchEvent(new Event('scroll')) })
    expect(rows[0].style.transform, 'the row is where the pointer is: 100 px further down the list').toBe('translateY(110px)')
    Object.defineProperty(window, 'scrollY', { value: 0, configurable: true })
    await pointer(grip, 'pointerup', 330)
  })
})

describe('a heart that was just pressed', () => {
  it('stays pressed when the session says something new about the same person, and goes with the profile', async () => {
    await act(async () => root.render(<MemoryRouter><HeartButton kind="track" id="heart-song" loaded={false} /></MemoryRouter>))
    const heart = () => $('.mheart')!
    expect(heart().getAttribute('aria-pressed')).toBe('false')
    await click(heart())
    expect(heart().getAttribute('aria-pressed')).toBe('true')
    // The server says the person is an owner now (it is asked who is signed in from time to time).
    await act(async () => session.set({ ...S, isAdmin: true }))
    expect(heart().getAttribute('aria-pressed'), 'what was pressed is still shown').toBe('true')
    // Another profile: its hearts are its own.
    await act(async () => session.set({ ...S, profileId: 'q', profileName: 'Other' }))
    expect(heart().getAttribute('aria-pressed')).toBe('false')
  })

  it("gives way to the server's later word: a like taken back on another device is no like here", async () => {
    // The server's list of songs says of the song what `says` holds, when `gate` lets it answer.
    let says = false
    let gate: Promise<void> | null = null
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: { method?: string }) => {
        const method = init?.method ?? 'GET'
        const answer = () => {
          const body = method === 'GET' && url.startsWith('/v1/music/tracks') ? { total: 1, tracks: [song('liked-there', { favorite: says })] } : {}
          return { ok: true, status: method === 'GET' ? 200 : 204, headers: { get: () => 'application/json' }, json: async () => body, text: async () => (method === 'GET' ? JSON.stringify(body) : '') }
        }
        return method === 'GET' && gate ? gate.then(answer) : Promise.resolve(answer())
      }),
    )
    // The same song's heart in two places, both drawn from lists read a while ago.
    await act(async () =>
      root.render(
        <MemoryRouter>
          <HeartButton kind="track" id="liked-there" loaded={false} />
          <HeartButton kind="track" id="liked-there" loaded={false} />
        </MemoryRouter>,
      ),
    )
    const hearts = () => $$('.mheart').map((h) => h.getAttribute('aria-pressed'))
    // A list is asked for, and is on its way while the heart is pressed and saved.
    let open = () => {}
    gate = new Promise<void>((r) => (open = r))
    const early = music.tracks()
    gate = null
    await click($$('.mheart')[0])
    await settle()
    expect(hearts()).toEqual(['true', 'true'])
    // It answers as the server was before the press: the older word.
    await act(async () => {
      open()
      await early
    })
    expect(hearts(), 'an answer asked for before the press was saved').toEqual(['true', 'true'])
    // A list asked for after it says the same as the press: nothing changes.
    says = true
    await act(async () => { await music.tracks() })
    expect(hearts()).toEqual(['true', 'true'])
    // The like is taken back on another device; a list read here afterwards says so.
    says = false
    await act(async () => { await music.tracks() })
    expect(hearts(), 'the server said otherwise, later').toEqual(['false', 'false'])
    // Pressed again here, it is a like again, in both places.
    await click($$('.mheart')[1])
    await settle()
    expect(hearts()).toEqual(['true', 'true'])
  })
})

// A heart the server does not take (audit 2026-12-20 WG-1, WP-12): it was filled at the
// press and emptied without a word when the server refused (or after two minutes of no
// answer). It shows the press as under way, never as done, until the server has said yes;
// refused or unanswered, it is put back and said, with the server's reference.
describe('a heart the server does not take', () => {
  /** The favourite call: held until `answer` is called with a status (and its body). */
  let answer: (status: number, body?: unknown) => void = () => undefined
  const holdFavorites = () =>
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: { method?: string }) => {
        if (url.startsWith('/v1/music/favorites/') && init?.method !== 'GET')
          return new Promise((done) => {
            answer = (status, body = {}) => done({ ok: status < 300, status, headers: { get: () => 'application/json' }, json: async () => body, text: async () => JSON.stringify(body) })
          })
        return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => ({}), text: async () => '{}' })
      }),
    )
  const heart = () => $('.mheart')!

  it('is under way, not done, until the server says yes', async () => {
    holdFavorites()
    await act(async () => root.render(<MemoryRouter><HeartButton kind="track" id="held" loaded={false} /></MemoryRouter>))
    await click(heart())
    await settle()
    expect(heart().getAttribute('aria-pressed'), 'not liked until the server has it').toBe('false')
    expect(heart().getAttribute('aria-busy')).toBe('true')
    expect(heart().className).toContain('mheart--saving')
    await click(heart()) // a second press while the first is out changes nothing
    await act(async () => answer(204))
    await settle()
    expect(heart().getAttribute('aria-pressed')).toBe('true')
    expect(heart().getAttribute('aria-busy')).toBeNull()
    expect(heart().className).not.toContain('mheart--saving')
  })

  it('refused, is put back and says why, with the reference', async () => {
    holdFavorites()
    await act(async () => root.render(<MemoryRouter><HeartButton kind="track" id="refused" loaded={false} /></MemoryRouter>))
    await click(heart())
    await act(async () => answer(500, { error: "Something went wrong on the server (reference fav500). The server's log says what.", ref: 'fav500' }))
    await settle()
    expect(heart().getAttribute('aria-pressed')).toBe('false')
    expect(heart().className).not.toContain('mheart--saving')
    expect(toast.text()).toContain("The song wasn't added to your likes")
    expect(toast.text()).toContain('Reference fav500')
  })

  it('taken back while the server is away, is put back and says so', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.reject(new TypeError('Failed to fetch'))))
    await act(async () => root.render(<MemoryRouter><HeartButton kind="album" id="away" loaded={true} /></MemoryRouter>))
    await click(heart())
    await settle()
    expect(heart().getAttribute('aria-pressed')).toBe('true')
    expect(toast.text()).toBe("The album wasn't taken out of your likes. Can't reach your Roxy server. Try again when it's back.")
    connection.reset()
  })
})

describe('the keyboard and what lies over the page', () => {
  const tab = async (shift = false) => {
    const e = new KeyboardEvent('keydown', { key: 'Tab', shiftKey: shift, bubbles: true, cancelable: true })
    await act(async () => { (document.activeElement ?? document.body).dispatchEvent(e) })
    return e
  }

  it('goes into "now playing" when it opens, stays in it, and is back on its button when it closes', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const cover = $('.mbar__cover')!
    cover.focus()
    await click(cover)
    await settle()
    const now = $('.mnow')!
    expect(now.contains(document.activeElement), 'the keyboard is in "now playing"').toBe(true)
    // Tab from the last thing in it goes to the first, not on into the page behind.
    const inside = Array.from(now.querySelectorAll<HTMLElement>('button:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])'))
    inside[inside.length - 1].focus()
    const e = await tab()
    expect(e.defaultPrevented).toBe(true)
    expect(document.activeElement).toBe(inside[0])
    await tab(true)
    expect(document.activeElement).toBe(inside[inside.length - 1])
    await click(button('Close'))
    await settle()
    expect(document.activeElement, 'back on the button that opened it').toBe(cover)
  })

  it('goes into the queue when it opens and back to its button when it closes, without being held there', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    const queue = button('Queue')!
    queue.focus()
    await click(queue)
    await settle()
    const drawer = $('.mqueue')!
    expect(drawer.contains(document.activeElement)).toBe(true)
    // Not held: Tab from its last thing is left to the browser.
    const inside = Array.from(drawer.querySelectorAll<HTMLElement>('button:not([disabled])'))
    inside[inside.length - 1].focus()
    expect((await tab()).defaultPrevented).toBe(false)
    await click(queue)
    await settle()
    expect(document.activeElement).toBe(queue)
  })

  it('stays in a dialog that asks for a name, and is back where it was after it', async () => {
    await act(async () => player.playTracks(list, 0, { shuffle: false }))
    await renderBar()
    await click(button('Queue'))
    await settle()
    const save = button('Save the queue as a playlist')!
    save.focus()
    await click(save)
    await settle()
    const dialog = $('.mdialog')!
    expect(dialog.contains(document.activeElement)).toBe(true)
    const inside = Array.from(dialog.querySelectorAll<HTMLElement>('button:not([disabled]), input:not([disabled])'))
    inside[inside.length - 1].focus()
    expect((await tab()).defaultPrevented).toBe(true)
    expect(document.activeElement).toBe(inside[0])
    // Escape closes it: the keyboard is back on the button that asked.
    await act(async () => { document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })) })
    await settle()
    expect($('.mdialog')).toBeNull()
    expect(document.activeElement).toBe(save)
  })
})
