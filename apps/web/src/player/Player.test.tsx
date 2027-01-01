// @vitest-environment jsdom
import { act, useState } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { prefs } from '../api/prefs'
import { SUBTITLES_OFF, type Item, type MediaStream } from '../api/types'

// The Player against a fake <video> (jsdom has no media) and a fake API: what it asks
// the server for, what it reports, and what it tells the subtitle renderer.
;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({
  mediaToken: vi.fn(async () => ({ token: 'tok' })),
  streamUrl: (id: string, _mt?: string, playerView?: boolean) => `/v1/stream/${id}${playerView ? '?attachments=apart' : ''}`,
  remuxUrl: (id: string, audio: number | null, start: number, _mt?: string, mp4?: boolean) => `/v1/sources/${id}/remux?start=${start}&audio=${audio}${mp4 ? '&container=mp4' : ''}`,
  transcodeUrl: (id: string, to: { height: number; light: boolean }, _audio?: number | null, _start?: number, _mt?: string, mp4?: boolean) => `/v1/sources/${id}/transcode?h=${to.height}${to.light ? '&light=1' : ''}${mp4 ? '&container=mp4' : ''}`,
  remuxStart: vi.fn(async (_id: string, start: number) => start),
  progress: vi.fn(async (..._args: unknown[]) => undefined),
  playState: vi.fn(async (..._args: unknown[]) => undefined),
  trickplay: vi.fn(async () => null),
  trickplaySheetUrl: () => '',
}))
vi.mock('../api/client', () => ({ api, ApiError: class extends Error {} }))

const subs = vi.hoisted(() => ({
  setTrack: vi.fn(async (_source: string, _stream: unknown) => undefined),
  setOffset: vi.fn((_s: number) => undefined),
  setDelay: vi.fn((_s: number) => undefined),
  setVideo: vi.fn((_el: HTMLVideoElement, _s: number) => undefined),
  clear: vi.fn(),
  destroy: vi.fn(),
}))
vi.mock('./subtitles', () => ({ createSubtitleRenderer: () => subs }))

// Whether "the browser" has a decoder for the file's video (see canPlay).
const canPlay = vi.hoisted(() => ({ ok: true }))
vi.mock('./canPlay', () => ({ canPlayVideo: async () => canPlay.ok }))

import { FILE_REPLACED, HIDE_AFTER_MS, NO_ANSWER_WAIT_SEC, Player, QUIET_TRIES, REMUX_ZERO_WAIT_MS, STALL_MS, STOPPED_SENDING, TOKEN_EXPIRED, WAITING_FOR_SERVER } from './Player'
import { connection } from '../api/connection'
import { placeSaves } from './placeSaves'

// ---- a <video> the test drives ----
interface Fake {
  t: number
  paused: boolean
  ended: boolean
  seeking: boolean
  src: string
  /** The picture's width the element says: a picture unless a test says none (0). */
  w?: number
}
const fake = new WeakMap<HTMLMediaElement, Fake>()
const st = (v: HTMLMediaElement): Fake => {
  let f = fake.get(v)
  if (!f) fake.set(v, (f = { t: 0, paused: true, ended: false, seeking: false, src: '' }))
  return f
}
const play = vi.fn()
/** How far the element has buffered, on its own clock (0 = nothing: every seek in a server stream opens a new one). */
let bufferedTo = 0
/** The element's readyState: 0 until a new file's header is in (a slow link), where a test says so. */
let ready = 4
/**
 * While set, no stream can load (the server is away), and the element fails as Chrome's
 * does (the audit's event log, 2026-12-20 WP-3): a new src fails with error 4 a moment
 * later, and a play() made meanwhile fires play and waiting, then error and pause, and is
 * refused (NotSupportedError) after them. jsdom's play() never refused, and a test of the
 * way back from an outage passed while the browser sat paused under the spinner.
 */
let streamsFail = false
const refusePlay = new WeakMap<HTMLMediaElement, (e: Error) => void>()
function failSoon(v: HTMLMediaElement, src: string) {
  // The new stream's own start, as the browser says it (a task later): its clock is at 0.
  queueMicrotask(() => {
    v.dispatchEvent(new Event('emptied'))
    v.dispatchEvent(new Event('loadstart'))
  })
  setTimeout(() => {
    if (!streamsFail || st(v).src !== src) return
    Object.defineProperty(v, 'error', { value: { code: 4 }, configurable: true })
    const was = !st(v).paused
    st(v).paused = true
    v.dispatchEvent(new Event('error'))
    if (was) v.dispatchEvent(new Event('pause'))
    refusePlay.get(v)?.(new DOMException('The element has no supported sources.', 'NotSupportedError'))
    refusePlay.delete(v)
  }, 0)
}
const proto = HTMLMediaElement.prototype
Object.defineProperties(proto, {
  currentTime: { configurable: true, get() { return st(this).t }, set(x: number) { st(this).t = x } },
  paused: { configurable: true, get() { return st(this).paused } },
  ended: { configurable: true, get() { return st(this).ended } },
  seeking: { configurable: true, get() { return st(this).seeking } },
  readyState: { configurable: true, get() { return ready } },
  buffered: { configurable: true, get() { return bufferedTo > 0 ? { length: 1, start: () => 0, end: () => bufferedTo } : { length: 0, start: () => 0, end: () => 0 } } },
  // As in a browser, a new src stops what was playing.
  src: { configurable: true, get() { return st(this).src }, set(x: string) { const f = st(this); f.src = x; f.paused = true; if (streamsFail && x) { f.t = 0; failSoon(this, x) } } },
})
// The picture's width (jsdom's own is always 0, and lives on the video element's prototype).
Object.defineProperty(HTMLVideoElement.prototype, 'videoWidth', { configurable: true, get() { return st(this).w ?? 1920 } })
/** How long play()'s promise takes to settle (a slow link: playback starts later). */
let playSettlesMs = 0
proto.play = function (this: HTMLMediaElement) {
  play(st(this).src)
  st(this).paused = false
  this.dispatchEvent(new Event('play'))
  if (streamsFail) {
    this.dispatchEvent(new Event('waiting'))
    return new Promise<void>((_ok, no) => refusePlay.set(this, no))
  }
  return playSettlesMs ? new Promise<void>((r) => setTimeout(r, playSettlesMs)) : Promise.resolve()
}
proto.pause = function (this: HTMLMediaElement) {
  st(this).paused = true
}
proto.load = function (this: HTMLMediaElement) {
  st(this).paused = true
}

const DURATION = 1400
function item(id: string, audioCodec: string, userData: Item['userData'] = null): Item {
  const streams: MediaStream[] = [
    { index: 0, type: 'video', codec: 'h264', height: 1080 },
    { index: 1, type: 'audio', codec: audioCodec, language: 'jpn' },
    { index: 2, type: 'subtitle', codec: 'ass', language: 'eng', isTextFormat: true },
    { index: 3, type: 'subtitle', codec: 'hdmv_pgs_subtitle', language: 'eng', isTextFormat: false },
  ]
  return { id, type: 'episode', title: id, userData, mediaSources: [{ id: 'src-' + id, durationMs: DURATION * 1000, streams }] } as Item
}

let root: Root
let host: HTMLDivElement
let setShown: (it: Item) => void = () => undefined
let onEnded: () => void = () => undefined

function Harness({ first }: { first: Item }) {
  const [it, setIt] = useState(first)
  setShown = setIt
  return <Player item={it} onEnded={() => onEnded()} />
}

const flush = async () => {
  for (let i = 0; i < 5; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) })
}
const video = () => host.querySelector('video') as HTMLVideoElement
/** Another quality on its way behind the picture (see Player.quality.test.tsx). */
const behind = () => host.querySelector('.player__behind') as HTMLVideoElement | null
const fire = (type: string) => act(() => { video().dispatchEvent(new Event(type)) })
/** Plays the element's clock from where it is to `to`, a timeupdate every 0.25 s. */
const playTo = (to: number) => {
  const v = video()
  while (st(v).t < to - 1e-9) {
    st(v).t = Math.min(to, st(v).t + 0.25)
    fire('timeupdate')
  }
}
/** A server stream that runs out: Chrome jumps to the header's duration, pauses, ends. */
const runOut = () => {
  st(video()).t = DURATION
  fire('timeupdate')
  st(video()).paused = true
  fire('pause')
}
const reports = () => api.progress.mock.calls.map((c) => ({ item: c[0] as string, ms: c[1] as number, audio: c[2] as number | undefined, sub: c[3] as number | undefined }))
const lastReport = () => reports().at(-1)
const pagehide = () => act(() => { window.dispatchEvent(new Event('pagehide')) })

async function mount(first: Item) {
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
  await act(async () => root.render(<Harness first={first} />))
  await flush()
  fire('loadstart')
}

const CHROMIUM = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36'
beforeEach(() => {
  localStorage.clear()
  // The browser is Chromium unless a test says otherwise (jsdom names itself as WebKit, which is Safari's engine: see prefersMp4).
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(CHROMIUM)
  // The server answers (its health, and a look at a stream): what a failure means is asked of it.
  vi.stubGlobal('fetch', vi.fn(async (url: string) => (url === '/healthz' ? { ok: true, status: 200, json: async () => ({ status: 'ok' }) } : { ok: true, status: 200 })))
  prefs.set({ subMode: 'full', audioLang: 'jpn', subLang: 'eng', quality: 'original', autoplay: true, autoSkip: false })
  vi.clearAllMocks()
  canPlay.ok = true
  bufferedTo = 0
  ready = 4
  streamsFail = false
  api.remuxStart.mockImplementation(async (_id: string, start: number) => start)
  api.progress.mockImplementation(async () => undefined)
  placeSaves.reset()
  onEnded = () => undefined
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
})

describe('Player', () => {
  it('reports the last real position after a server stream jumped to the end, not the jump', async () => {
    await mount(item('a', 'ac3')) // AC3: remuxed
    playTo(20)
    runOut()
    pagehide()
    expect(lastReport()?.ms).toBe(20000)
  })

  it('leaves no timer of its own running when it closes', async () => {
    const running = new Map<unknown, number>()
    const set = window.setTimeout
    const clear = window.clearTimeout
    vi.spyOn(window, 'setTimeout').mockImplementation(((f: () => void, ms?: number) => {
      const id = set(() => { running.delete(id); f() }, ms)
      running.set(id, ms ?? 0)
      return id
    }) as typeof window.setTimeout)
    vi.spyOn(window, 'clearTimeout').mockImplementation(((id?: number) => { running.delete(id); clear(id) }) as typeof window.clearTimeout)
    try {
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      playTo(20)
      fire('seeking')
      expect([...running.values()]).toContain(HIDE_AFTER_MS) // the controls, about to go
      act(() => root.unmount())
      expect([...running.values()].filter((ms) => ms > 0)).toEqual([])
    } finally {
      vi.mocked(window.setTimeout).mockRestore()
      vi.mocked(window.clearTimeout).mockRestore()
    }
  })

  it('says playing at once after a pause, without a second report of the position', async () => {
    await mount(item('a', 'aac'))
    await act(async () => { await video().play() })
    playTo(20)
    st(video()).paused = true
    fire('pause')
    const saved = reports().length
    api.playState.mockClear()
    await act(async () => { await video().play() })
    expect(api.playState.mock.calls).toEqual([['a', 'playing']])
    expect(reports().length).toBe(saved)
  })

  it('a stream lost for good is saved where it got to, also on leaving the page', async () => {
    await mount(item('a', 'ac3'))
    for (let i = 0; i < 4; i++) {
      playTo(st(video()).t + 5)
      runOut()
      fire('ended')
      await flush()
      if (i === 3) break // the fourth cut in a row: given up, no new stream
      st(video()).t = 0
      fire('loadstart')
    }
    expect(host.textContent).toContain('keeps dropping')
    const at = lastReport()!.ms
    expect(at).toBe(20000)
    // Chrome left the element at the header's duration; leaving now must not save that.
    st(video()).t = DURATION
    api.progress.mockClear()
    pagehide()
    for (const r of reports()) expect(r.ms).toBe(20000)
  })

  it('a seek starts the count of cuts in a row again', async () => {
    await mount(item('a', 'ac3'))
    const cut = async () => {
      playTo(st(video()).t + 5)
      runOut()
      fire('ended')
      await flush()
      st(video()).t = 0
      fire('loadstart')
    }
    await cut()
    await cut()
    act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true })) }) // +10 s, out of the buffer: a new stream
    await flush()
    fire('loadstart')
    await cut()
    await cut()
    expect(host.textContent).not.toContain('keeps dropping')
  })

  it('a quality change starts the count of cuts in a row again', async () => {
    await mount(item('a', 'ac3'))
    const cut = async () => {
      playTo(st(video()).t + 5)
      runOut()
      fire('ended')
      await flush()
      st(video()).t = 0
      fire('loadstart')
    }
    await cut()
    await cut()
    const click = (el: Element | null | undefined) => act(() => { (el as HTMLElement).click() })
    click(host.querySelector('[aria-label="Settings"]'))
    click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.startsWith('720p')))
    await flush()
    expect(behind()?.src).toContain('/transcode')
    await cut()
    expect(video().src).toContain('/transcode')
    await cut()
    expect(host.textContent).not.toContain('keeps dropping')
  })

  it('plays the next episode when the last one ended paused (the Player stays mounted)', async () => {
    await mount(item('a', 'aac'))
    expect(play).toHaveBeenCalledTimes(1)
    st(video()).t = DURATION - 2
    fire('seeked')
    playTo(DURATION)
    st(video()).paused = true
    st(video()).ended = true
    await act(async () => setShown(item('b', 'aac')))
    await flush()
    expect(play).toHaveBeenCalledTimes(2)
    expect(play.mock.calls[1][0]).toBe('/v1/stream/src-b')
  })

  it('reports the end once when autoplay moves on', async () => {
    onEnded = () => setShown(item('b', 'aac'))
    await mount(item('a', 'aac'))
    st(video()).t = DURATION - 2
    fire('seeked')
    playTo(DURATION)
    st(video()).paused = true
    st(video()).ended = true
    fire('ended')
    await flush()
    expect(reports().filter((r) => r.item === 'a' && r.ms === DURATION * 1000)).toHaveLength(1)
  })

  it('fetches the subtitles once on open and once for the next episode', async () => {
    await mount(item('a', 'aac'))
    const tracks = () => subs.setTrack.mock.calls.filter((c) => c[1] != null)
    expect(tracks()).toHaveLength(1)
    await act(async () => setShown(item('b', 'aac')))
    await flush()
    expect(tracks()).toHaveLength(2)
    expect(tracks()[1][0]).toBe('src-b')
  })

  it('leaves a saved track it cannot show alone (PGS) and follows the profile', async () => {
    prefs.set({ subMode: 'none' })
    await mount(item('a', 'aac', { positionMs: 0, played: false, isFavorite: false, audioIndex: 1, subtitleIndex: 3 }))
    expect(subs.setTrack.mock.calls.filter((c) => c[1] != null)).toHaveLength(0) // the profile says none
    playTo(12)
    st(video()).paused = true
    fire('pause')
    expect(lastReport()).toMatchObject({ ms: 12000, audio: 1, sub: undefined })
    // Picked here (C turns them on): now it is this player's choice to save.
    act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'c', bubbles: true })) })
    await flush()
    pagehide()
    expect(lastReport()).toMatchObject({ ms: 12000, sub: 2 })
    act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'c', bubbles: true })) })
    await flush()
    pagehide()
    expect(lastReport()).toMatchObject({ sub: SUBTITLES_OFF })
  })

  it('does not save tracks nobody chose (nothing saved, nothing picked)', async () => {
    await mount(item('a', 'aac'))
    playTo(12)
    st(video()).paused = true
    fire('pause')
    expect(lastReport()).toMatchObject({ ms: 12000, audio: undefined, sub: undefined })
  })

  // A Matroska file carries its subtitles' fonts ahead of its first frame (megabytes: 12 on
  // the stand-in, 79 at most in the library) and, in 86% of them, Tags after its clusters
  // that the head points at. Played as it is, the browser read all the fonts at every open
  // (the page fetches them itself, for its subtitle renderer) and went to the end of the
  // file and back: the first picture came after 3.2 s on a link of 40 Mbit/s, 0.6 s with
  // the file asked for as a player reads it in one pass. Any other file is asked for as it is.
  it('asks for a Matroska file as a player reads it, its fonts apart', async () => {
    const mkv = item('a', 'aac')
    mkv.mediaSources![0].container = 'mkv'
    await mount(mkv)
    expect(video().src).toBe('/v1/stream/src-a?attachments=apart')
    const mp4 = item('b', 'aac')
    mp4.mediaSources![0].container = 'mp4'
    await act(async () => setShown(mp4))
    await flush()
    expect(video().src).toBe('/v1/stream/src-b')
    // A remux (the server reads the file itself) is a stream of its own.
    const remuxed = item('c', 'ac3')
    remuxed.mediaSources![0].container = 'mkv'
    await act(async () => setShown(remuxed))
    await flush()
    expect(video().src).toBe('/v1/sources/src-c/remux?start=0&audio=1')
  })

  // The web resumed any saved position past 5 s: one in the credits (a rewatch left there)
  // ended the file at once, and one past the end of a replaced, shorter file opened at its
  // end. The app starts those over (within 15 s of the end, END_STRETCH_MS).
  it('starts over from a saved position in the last 15 s, or past the file\'s end', async () => {
    const at = (id: string, sec: number) => item(id, 'aac', { positionMs: sec * 1000, played: false, isFavorite: false })
    await mount(at('a', DURATION - 10))
    expect(video().src).toBe('/v1/stream/src-a')
    expect(video().currentTime).toBe(0)
    await act(async () => setShown(at('b', DURATION + 300)))
    await flush()
    expect(video().src).toBe('/v1/stream/src-b')
    expect(video().currentTime).toBe(0)
    // Just before that stretch: resumed.
    await act(async () => setShown(at('c', DURATION - 16)))
    await flush()
    expect(video().currentTime).toBe(DURATION - 16)
    // A conversion starts at 0 too (not at the end).
    act(() => root.unmount())
    host.remove()
    await mount(item('d', 'ac3', { positionMs: (DURATION - 3) * 1000, played: false, isFavorite: false }))
    expect(video().src).toBe('/v1/sources/src-d/remux?start=0&audio=1')
  })

  it('a remux clock starts at the keyframe the server reports, not the start point', async () => {
    api.remuxStart.mockImplementation(async () => 600)
    await mount(item('a', 'ac3', { positionMs: 605_000, played: false, isFavorite: false }))
    expect(api.remuxStart).toHaveBeenCalledWith('src-a', 605)
    expect(subs.setOffset.mock.calls.at(-1)?.[0]).toBe(600)
    playTo(5.5) // the element's clock: 5.5 s past the keyframe at 600
    pagehide()
    expect(lastReport()?.ms).toBe(605500)
  })

  // Found in review: playing on startSec as the zero and correcting it when the answer came
  // moved the clock and subtitles back mid-play. A prompt answer is in place before play().
  it('a prompt keyframe answer is the zero before playback starts', async () => {
    const order: string[] = []
    api.remuxStart.mockImplementation(async () => { await new Promise((r) => setTimeout(r, 20)); return 600 })
    play.mockImplementation(() => { order.push('play@' + subs.setOffset.mock.calls.at(-1)?.[0]) })
    await mount(item('a', 'ac3', { positionMs: 605_000, played: false, isFavorite: false }))
    await act(async () => { await new Promise((r) => setTimeout(r, 60)) })
    expect(order).toEqual(['play@600'])
    expect(subs.setOffset.mock.calls.map((c) => c[0])).not.toContain(undefined)
    play.mockReset()
  })

  // Found by the CI e2e: quick seeks while a remux's zero was slow. Each new src pauses the
  // element, so every seek after the first saw it paused, and the last stream sat at 0.
  // And on CI: play() settles only when playback starts, so the load before a seek cleared
  // the intent after the seek's load had begun waiting, and the next seek saw nothing.
  it('quick seeks while play() is slow to settle leave it playing', async () => {
    playSettlesMs = 250
    try {
      api.remuxStart.mockImplementation(() => new Promise<number>(() => undefined))
      await mount(item('a', 'ac3', { positionMs: 300_000, played: false, isFavorite: false }))
      await act(async () => { await new Promise((r) => setTimeout(r, REMUX_ZERO_WAIT_MS + 400)) })
      // Seek 1; seek 2 while load 1's play() settles (load 1 is stale when it settles); seek 3
      // after that, while load 2 still waits: it must still know load 2 means to play.
      const seek = () => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true })) })
      const wait = (ms: number) => act(async () => { await new Promise((r) => setTimeout(r, ms)) })
      seek()
      await wait(REMUX_ZERO_WAIT_MS + 100)
      seek()
      await wait(300)
      seek()
      await act(async () => { await new Promise((r) => setTimeout(r, REMUX_ZERO_WAIT_MS + 400)) })
      expect(st(video()).src).toContain('start=330')
      expect(st(video()).paused).toBe(false)
    } finally {
      playSettlesMs = 0
    }
  }, 20_000)

  it('quick seeks while a remux opens leave it playing', async () => {
    api.remuxStart.mockImplementation(() => new Promise<number>(() => undefined)) // never answers
    await mount(item('a', 'ac3', { positionMs: 300_000, played: false, isFavorite: false }))
    await act(async () => { await new Promise((r) => setTimeout(r, REMUX_ZERO_WAIT_MS + 100)) })
    expect(st(video()).paused).toBe(false)
    for (let i = 0; i < 3; i++) {
      act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true })) })
      await act(async () => { await new Promise((r) => setTimeout(r, 100)) })
    }
    await act(async () => { await new Promise((r) => setTimeout(r, REMUX_ZERO_WAIT_MS + 100)) })
    expect(st(video()).src).toContain('start=330')
    expect(st(video()).paused).toBe(false)
  })

  // Found on CI: play() waited for remuxStart without a limit, so on a throttled link every
  // resume and reopening of a remux waited behind it. A slow answer holds play() for at most
  // REMUX_ZERO_WAIT_MS, and is applied when it comes.
  it('a slow keyframe answer holds playback only briefly', async () => {
    let answer: (s: number) => void = () => undefined
    api.remuxStart.mockImplementation(() => new Promise<number>((r) => { answer = r }))
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined)
    await mount(item('a', 'ac3', { positionMs: 605_000, played: false, isFavorite: false }))
    await act(async () => { await new Promise((r) => setTimeout(r, REMUX_ZERO_WAIT_MS + 100)) })
    expect(play).toHaveBeenCalled()
    expect(subs.setOffset.mock.calls.at(-1)?.[0]).toBe(605) // still the start point
    await act(async () => { answer(600) })
    expect(subs.setOffset.mock.calls.at(-1)?.[0]).toBe(600)
    expect(warn).toHaveBeenCalled()
    warn.mockRestore()
  })

  // Auto-skip jumped whenever the playhead was inside an intro or outro. A remux starts at
  // the keyframe before the point asked for, so the stream opened by the skip began inside
  // the segment again and was skipped again: a new stream each time, until one happened to
  // have buffered up to the segment's end before its first time update.
  describe('auto-skip', () => {
    const withIntro = (id: string, audioCodec: string): Item => {
      const it = item(id, audioCodec)
      it.mediaSources![0].segments = [{ type: 'intro', startMs: 60_000, endMs: 150_000 }]
      return it
    }
    const back10 = () => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })) })
    const skipButton = () => host.querySelector('.player__skip')

    it('skips a segment once when the remux it opens starts before the segment\'s end', async () => {
      prefs.set({ autoSkip: true })
      api.remuxStart.mockImplementation(async (_id: string, start: number) => (start === 150 ? 142 : start)) // the keyframe before 150 s
      await mount(withIntro('a', 'ac3'))
      bufferedTo = 70
      playTo(60.5) // into the intro: skipped, to a point far past the buffer
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/remux?start=150&audio=1')
      expect(api.remuxStart).toHaveBeenCalledTimes(1)
      // The new stream: its zero is 142 s, 8 s short of the intro's end, with 3 s buffered.
      bufferedTo = 3
      st(video()).t = 0
      fire('loadstart')
      playTo(2)
      await flush()
      expect(api.remuxStart).toHaveBeenCalledTimes(1) // no second stream
      playTo(9) // plays on, out of the intro
      await flush()
      expect(api.remuxStart).toHaveBeenCalledTimes(1)
      pagehide()
      expect(lastReport()?.ms).toBe(151_000)
    })

    // It was checked at each time update (every quarter second or so in Chrome): up to that
    // much of the opening showed before the jump. A timer set from where the playhead is and
    // how fast it goes jumps at the segment's start.
    it('jumps at the segment\'s start, not at the next time update', async () => {
      prefs.set({ autoSkip: true })
      await mount(withIntro('a', 'aac'))
      playTo(59.75)
      st(video()).t = 60.01 // the clock moves on; the next time update is a quarter second away
      await act(async () => { await new Promise((r) => setTimeout(r, 300)) })
      expect(st(video()).t).toBe(150)
    })
    it('sets no such timer while paused, and none for a segment already skipped', async () => {
      prefs.set({ autoSkip: true })
      await mount(withIntro('a', 'aac'))
      playTo(59.75)
      st(video()).paused = true
      fire('pause')
      st(video()).t = 60.01
      await act(async () => { await new Promise((r) => setTimeout(r, 300)) })
      expect(st(video()).t).toBe(60.01)
    })
    it('lets the viewer watch a skipped segment they seek back into, with the Skip button', async () => {
      prefs.set({ autoSkip: true, skipWindowSec: 0 })
      await mount(withIntro('a', 'aac')) // direct play
      playTo(60.5)
      expect(st(video()).t).toBe(150)
      back10() // to 140 s: inside the intro, on purpose
      playTo(142)
      expect(st(video()).t).toBe(142)
      expect(skipButton()?.textContent).toBe('Skip intro')
      act(() => { (skipButton() as HTMLElement).click() })
      expect(st(video()).t).toBe(150)
    })

    it('skips it again after a seek back to before it', async () => {
      prefs.set({ autoSkip: true })
      await mount(withIntro('a', 'aac'))
      playTo(60.5)
      expect(st(video()).t).toBe(150)
      for (let i = 0; i < 10; i++) back10() // to 50 s, before the intro
      expect(st(video()).t).toBe(50)
      playTo(60.5)
      expect(st(video()).t).toBe(150)
    })

    it('skips the next episode\'s intro too (the Player stays mounted)', async () => {
      prefs.set({ autoSkip: true })
      await mount(withIntro('a', 'aac'))
      playTo(60.5)
      expect(st(video()).t).toBe(150)
      await act(async () => setShown(withIntro('b', 'aac')))
      await flush()
      st(video()).t = 0
      fire('loadstart')
      playTo(60.5)
      expect(st(video()).t).toBe(150)
    })
  })

  // The volume is kept in localStorage, which can refuse (site data blocked: the read
  // itself throws) or hold anything. Either took the whole player down: the read is in the
  // first render, and a volume outside 0..1 makes the element throw.
  describe('the saved volume', () => {
    const slider = () => (host.querySelector('input[type=range]') as HTMLInputElement | null)?.value
    it('plays at full volume when storage is blocked, and goes on when it cannot save', async () => {
      const get = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new DOMException('denied', 'SecurityError') })
      const set = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new DOMException('denied', 'SecurityError') })
      try {
        await mount(item('a', 'aac'))
        expect(video()).not.toBeNull()
        expect(slider()).toBe('1')
        act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true })) })
        expect(slider()).toBe('0.9')
        expect(video().volume).toBeCloseTo(0.9)
      } finally {
        get.mockRestore()
        set.mockRestore()
      }
    })
    it.each([
      ['5', '1'],
      ['-2', '0'],
      ['loud', '1'],
      ['', '1'],
      ['0.35', '0.35'],
    ])('reads a stored %j as %s', async (stored, want) => {
      localStorage.setItem('roxy.volume', stored)
      await mount(item('a', 'aac'))
      expect(slider()).toBe(want)
      expect(video().volume).toBeCloseTo(Number(want))
    })
    it('saves a change', async () => {
      await mount(item('a', 'aac'))
      act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true })) })
      expect(Number(localStorage.getItem('roxy.volume'))).toBeCloseTo(0.9)
    })
  })

  // The quality saved in Preferences was used whatever the file: "1080p" re-encoded every
  // 1080p file (and upscaled nothing but still transcoded a 720p one), and the gear menu,
  // which lists only sizes below the file's, then had no row ticked.
  describe('the quality from Preferences', () => {
    /** [kbps]: what the file takes; not known when left out. */
    const tall = (id: string, height: number, kbps = 0): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].streams![0].height = height
      if (kbps) it.mediaSources![0].size = (kbps * DURATION * 1000) / 8
      return it
    }
    const click = (el: Element | null | undefined) => act(() => { (el as HTMLElement).click() })
    const ticked = () => {
      click(host.querySelector('[aria-label="Settings"]'))
      const rows = [...host.querySelectorAll('.panel__list .panel__row--on')].map((b) => b.querySelector('b')?.textContent)
      click(host.querySelector('[aria-label="Settings"]'))
      return rows
    }

    it('plays a file of that size as it is', async () => {
      prefs.set({ quality: 1080 })
      await mount(tall('a', 1080))
      expect(video().src).toBe('/v1/stream/src-a')
      expect(ticked()).toEqual(['1080p (Original)'])
    })
    it('plays a smaller file as it is', async () => {
      prefs.set({ quality: 1080 })
      await mount(tall('a', 720))
      expect(video().src).toBe('/v1/stream/src-a')
      expect(ticked()).toEqual(['720p (Original)'])
    })
    it('lowers a larger file', async () => {
      prefs.set({ quality: 720 })
      await mount(tall('a', 1080))
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=720&light=1')
      expect(ticked()).toEqual(['720p'])
    })
    it('is decided again for each episode (the Player stays mounted)', async () => {
      prefs.set({ quality: 720 })
      await mount(tall('a', 1080, 6500))
      expect(video().src).toContain('/transcode?h=720')
      await act(async () => setShown(tall('b', 1080, 1000)))
      await flush()
      expect(video().src).toBe('/v1/stream/src-b')
      expect(ticked()).toEqual(['1080p (Original)'])
      await act(async () => setShown(tall('c', 1080, 6500)))
      await flush()
      expect(video().src).toBe('/v1/sources/src-c/transcode?h=720&light=1')
    })
    // 720p by its size alone took 4.3 Mb/s: more than the file itself for four in five of a
    // library's 1080p files, and nothing said so.
    it('offers only what is lighter than the file, and says what each takes', async () => {
      await mount(tall('a', 1080, 1500))
      click(host.querySelector('[aria-label="Settings"]'))
      expect([...host.querySelectorAll('.panel__list .panel__row')].map((b) => b.textContent)).toEqual([
        'AutoThe best your connection has room for',
        '1080p (Original)1.5 Mbit/s, the file as it is',
        '720pUp to 1.2 Mbit/s',
        '480pUp to 0.6 Mbit/s',
      ])
    })
    it('asks for a light conversion as one, held under the file', async () => {
      const asked = vi.spyOn(api, 'transcodeUrl')
      await mount(tall('a', 1080, 1900))
      click(host.querySelector('[aria-label="Settings"]'))
      click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.startsWith('1080p light')))
      await flush()
      expect(asked.mock.calls.at(-1)?.[1]).toMatchObject({ height: 1080, kbps: 1520, light: true })
      expect(ticked()).toEqual(['1080p light'])
      asked.mockRestore()
    })
    // The only choice between a 4K film and 1080p. A film wider than 16:9 (3840 x 1604)
    // counts by its width: it is 4K, though it has fewer lines than 1440p's name says.
    const wide = (id: string, width: number, height: number): Item => {
      const it = tall(id, height)
      it.mediaSources![0].streams![0].width = width
      return it
    }
    const listed = () => {
      click(host.querySelector('[aria-label="Settings"]'))
      const rows = [...host.querySelectorAll('.panel__list .panel__row')].map((b) => b.querySelector('b')?.textContent).slice(1) // (Auto)
      click(host.querySelector('[aria-label="Settings"]'))
      return rows
    }
    it('offers a 4K film 1440p, and names the film 4K', async () => {
      await mount(wide('a', 3840, 1604))
      expect(video().src).toBe('/v1/stream/src-a')
      expect(listed()).toEqual(['4K (Original)', '1440p', '1080p', '1080p light', '720p', '480p'])
      click(host.querySelector('[aria-label="Settings"]'))
      click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.startsWith('1440p')))
      await flush()
      expect(behind()?.src).toBe('/v1/sources/src-a/transcode?h=1440')
      expect(ticked()).toEqual(['1440p'])
    })
    it('lowers a 4K film to a saved 1440p, and leaves a 1080p file alone', async () => {
      prefs.set({ quality: 1440 })
      await mount(wide('a', 3840, 1604))
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1440')
      expect(ticked()).toEqual(['1440p'])
      await act(async () => setShown(tall('b', 1080)))
      await flush()
      expect(video().src).toBe('/v1/stream/src-b')
      expect(ticked()).toEqual(['1080p (Original)'])
    })
    it('plays a 4K film as it is for a saved 4K', async () => {
      prefs.set({ quality: 2160 })
      await mount(wide('a', 3840, 1604))
      expect(video().src).toBe('/v1/stream/src-a')
      expect(ticked()).toEqual(['4K (Original)'])
    })
    it('names a wide 1080p film 1080p and offers it what a 1080p file gets', async () => {
      prefs.set({ quality: 1080 })
      await mount(wide('a', 1920, 802))
      expect(video().src).toBe('/v1/stream/src-a')
      expect(listed()).toEqual(['1080p (Original)', '1080p light', '720p', '480p'])
    })
    // A browser with no decoder for the file (HEVC without a hardware decoder, 10-bit
    // H.264) was given the file anyway: "This file cannot be played in this browser".
    describe('a file this browser cannot play', () => {
      const hints = () => {
        click(host.querySelector('[aria-label="Settings"]'))
        const out = [...host.querySelectorAll('.panel__list .panel__row')].map((b) => b.querySelector('small')?.textContent).slice(1) // (Auto)
        click(host.querySelector('[aria-label="Settings"]'))
        return out
      }
      it('starts as a conversion of its own size, 1440p for a 4K film', async () => {
        canPlay.ok = false
        await mount(wide('a', 3840, 1604))
        expect(video().src).toBe('/v1/sources/src-a/transcode?h=1440')
        expect(listed()).toEqual(['1440p', '1080p', '1080p light', '720p', '480p'])
        expect(ticked()).toEqual(['1440p'])
        expect(hints()[0]).toBe('Converted by the server: this browser cannot play the file itself.')
        expect(host.textContent).not.toContain('cannot be played')
      })
      it('converts a 1080p file at 1080p and offers no "original"', async () => {
        canPlay.ok = false
        await mount(tall('a', 1080))
        expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
        expect(listed()).toEqual(['1080p', '1080p light', '720p', '480p'])
        expect(ticked()).toEqual(['1080p'])
      })
      it('keeps a smaller saved quality, and a pick in the menu', async () => {
        canPlay.ok = false
        prefs.set({ quality: 720 })
        await mount(tall('a', 1080))
        expect(video().src).toBe('/v1/sources/src-a/transcode?h=720&light=1')
        click(host.querySelector('[aria-label="Settings"]'))
        click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.startsWith('1080p')))
        await flush()
        expect(behind()?.src).toBe('/v1/sources/src-a/transcode?h=1080')
      })
      it('is decided for each file: the next one may be playable', async () => {
        canPlay.ok = false
        await mount(tall('a', 1080))
        expect(video().src).toContain('/transcode?h=1080')
        canPlay.ok = true
        await act(async () => setShown(tall('b', 1080)))
        await flush()
        expect(video().src).toBe('/v1/stream/src-b')
        expect(listed()).toEqual(['1080p (Original)', '1080p light', '720p', '480p'])
      })
      // The browser said it could, and then could not (or said nothing useful): the
      // failure itself switches to the conversion, once, instead of ending in a message.
      it('goes on as a conversion when the file itself fails in the browser', async () => {
        const fetchWas = globalThis.fetch
        globalThis.fetch = (async () => ({ ok: true, status: 200 })) as unknown as typeof fetch
        try {
          await mount(tall('a', 1080))
          expect(video().src).toBe('/v1/stream/src-a')
          Object.defineProperty(video(), 'error', { value: { code: 4 }, configurable: true })
          fire('error')
          await flush()
          expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
          expect(host.textContent).not.toContain('cannot be played')
          expect(listed()).toEqual(['1080p', '1080p light', '720p', '480p'])
          // The conversion failing too is said, not retried for ever.
          fire('error')
          await flush()
          expect(host.textContent).toContain('The server could not prepare a stream this browser can play.')
        } finally {
          globalThis.fetch = fetchWas
        }
      })
    })
    it('does the same for a file the decoder gives up on, once', async () => {
      await mount(tall('a', 1080))
      expect(video().src).toBe('/v1/stream/src-a')
      Object.defineProperty(video(), 'error', { value: { code: 3 }, configurable: true })
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(host.textContent).not.toContain('could not be decoded')
      // The conversion failing the same way is said: there is nothing left to fall back to.
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(host.textContent).toContain('The video could not be decoded.')
    })
    // A file whose sound is remuxed (AC-3, DTS) and whose picture the browser then gives up
    // on stopped with "The video could not be decoded": only the file played as it is
    // went on as a conversion. The server's conversion carries on past what Chrome refuses.
    // A decode error in a stream the server makes may also be the stream cut (see
    // decodeErrorIsCut): it is reopened there first, and failing again at the same place,
    // it is the file's.
    it('a remux the browser cannot decode goes on as a conversion from where it was, once', async () => {
      await mount(item('a', 'ac3'))
      expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=1')
      playTo(30)
      Object.defineProperty(video(), 'error', { value: { code: 3 }, configurable: true })
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/remux?start=30&audio=1')
      st(video()).t = 0
      fire('loadstart')
      playTo(0.5)
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(subs.setOffset.mock.calls.at(-1)?.[0]).toBe(30.5)
      expect(host.textContent).not.toContain('could not be decoded')
      st(video()).t = 0
      fire('loadstart')
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(host.textContent).toContain('The video could not be decoded.')
    })
    it('a remux the browser says it cannot play (the file is there) goes on as a conversion', async () => {
      await mount(item('a', 'ac3'))
      Object.defineProperty(video(), 'error', { value: { code: 4 }, configurable: true })
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(host.textContent).not.toContain('could not prepare')
    })
    it('a quality picked in the gear menu is kept for the next episode, but for one that takes less', async () => {
      prefs.set({ quality: 1080 })
      await mount(tall('a', 1080, 1600))
      click(host.querySelector('[aria-label="Settings"]'))
      click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.startsWith('720p')))
      await flush()
      expect(behind()?.src).toBe('/v1/sources/src-a/transcode?h=720&light=1')
      // Still the viewer's pick, not the preference.
      await act(async () => setShown(tall('b', 1080, 6500)))
      await flush()
      expect(video().src).toBe('/v1/sources/src-b/transcode?h=720&light=1')
      // (It was converted to that whatever it took.)
      await act(async () => setShown(tall('c', 1080, 1000)))
      await flush()
      expect(video().src).toBe('/v1/stream/src-c')
      expect(ticked()).toEqual(['1080p (Original)'])
      await act(async () => setShown(tall('d', 1080, 6500)))
      await flush()
      expect(video().src).toBe('/v1/sources/src-d/transcode?h=720&light=1')
    })

    // The file itself begins at 0:00 and is moved to the place once its header is in: seconds
    // on a slow link. The element's own time was shown and used meanwhile: the bar went to
    // the start, "Skip intro" came up, and a press in that moment went on from the start.
    describe('back to the file itself, before its header is in', () => {
      const time = () => (host.querySelector('.controls__time')?.textContent ?? '').split('/')[0].trim()
      const pick = async (name: string) => {
        click(host.querySelector('[aria-label="Settings"]'))
        click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.startsWith(name)))
        await flush()
      }
      const key = (k: string) => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true })) })
      /** The new file as a browser opens it: its clock at 0, and said so. */
      const opening = () => {
        st(video()).t = 0
        for (const e of ['timeupdate', 'emptied', 'loadstart']) fire(e)
      }
      const headerIn = async () => {
        ready = 1
        fire('loadedmetadata')
        await flush()
      }
      beforeEach(async () => {
        prefs.set({ quality: 720, skipWindowSec: 0 })
        const it = tall('a', 1080)
        it.mediaSources![0].segments = [{ type: 'intro', startMs: 0, endMs: 90_000 }]
        await mount(it)
        playTo(200)
        expect(time()).toBe('3:20')
        ready = 0
        await pick('1080p')
        expect(video().src).toBe('/v1/stream/src-a')
        opening()
      })

      it('the bar stays where the viewer is, with no Skip button', async () => {
        expect(time()).toBe('3:20')
        expect(host.querySelector('.player__skip')).toBeNull()
        await headerIn()
        expect(st(video()).t).toBe(200)
        playTo(201)
        expect(time()).toBe('3:21')
      })
      it('another quality picked then goes on from there', async () => {
        const asked = vi.spyOn(api, 'transcodeUrl')
        await pick('480p')
        expect(asked.mock.calls.at(-1)?.[3]).toBe(200)
        expect(time()).toBe('3:20')
        asked.mockRestore()
      })
      it('a skip forward then is from there, and kept', async () => {
        key('ArrowRight')
        expect(time()).toBe('3:30')
        await headerIn()
        expect(st(video()).t).toBe(210)
      })
      it('leaving the page then saves the place', async () => {
        api.progress.mockClear()
        pagehide()
        expect(lastReport()?.ms).toBe(200_000)
      })
    })
  })

  // Firefox waits for the whole of a Matroska file and never starts a piped one: it is sent
  // fragmented MP4, and a Matroska file is remuxed for it instead of played as it is.
  describe('in Firefox', () => {
    const firefox = 'Mozilla/5.0 (X11; Linux x86_64; rv:157.0) Gecko/20100101 Firefox/157.0'
    beforeEach(() => vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(firefox))
    const mkv = (id: string, codec: string): Item => {
      const it = item(id, codec)
      it.mediaSources![0].container = 'mkv'
      return it
    }
    it('remuxes a Matroska file as MP4 instead of playing it whole', async () => {
      await mount(mkv('a', 'aac'))
      expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=1&container=mp4')
    })
    it('plays an MP4 file as it is', async () => {
      await mount(item('a', 'aac'))
      expect(video().src).toBe('/v1/stream/src-a')
    })
    it('asks for MP4 conversions', async () => {
      prefs.set({ quality: 720 })
      await mount(mkv('a', 'aac'))
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=720&light=1&container=mp4')
    })
    // A fragmented-MP4 stream cut part-way (its ffmpeg killed, the link dropped) ends in the
    // middle of a fragment, and the browser does not take that for the end: a decode error
    // (code 3) instead. Chrome hands the cut last packet to a decoder, which fails on it with
    // the playhead just short of the end of what came; Firefox's demuxer says the sample runs
    // "beyond end of resource" when it reaches it. It was taken for the browser failing on
    // the file's picture and went on as a conversion, which the cuts never reached (in CI it
    // played to the end and the film was marked watched); a conversion cut so stopped with
    // "The video could not be decoded". Found by CI's Chrome, sent MP4 by mistake.
    describe('a stream cut in the middle of a fragment', () => {
      const decodeError = () => {
        Object.defineProperty(video(), 'error', { value: { code: 3 }, configurable: true })
        fire('error')
      }
      /** The stream plays [secs] more, everything that came, and fails on its cut last picture. */
      const cutMidFragment = async (secs: number) => {
        playTo(st(video()).t + secs)
        bufferedTo = st(video()).t + 0.2
        decodeError()
        await flush()
      }
      const newStream = () => {
        st(video()).t = 0
        bufferedTo = 0
        fire('loadstart')
      }
      it('is reopened where it got to, not converted', async () => {
        await mount(mkv('a', 'ac3'))
        expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=1&container=mp4')
        await cutMidFragment(20)
        expect(video().src).toBe('/v1/sources/src-a/remux?start=20&audio=1&container=mp4')
        expect(host.textContent).not.toContain('could not be decoded')
      })
      it('cut so again and again, says the connection keeps dropping, saved where it got to, never watched', async () => {
        let ends = 0
        onEnded = () => ends++
        await mount(mkv('a', 'ac3'))
        for (let i = 0; i < 4; i++) {
          await cutMidFragment(5)
          if (i === 3) break // the fourth cut in a row: given up, no new stream
          expect(video().src).toBe(`/v1/sources/src-a/remux?start=${5 * (i + 1)}&audio=1&container=mp4`)
          newStream()
        }
        expect(host.textContent).toContain('keeps dropping')
        expect(video().src).toContain('/remux?')
        expect(lastReport()?.ms).toBe(20000)
        expect(reports().every((r) => r.ms < DURATION * 1000)).toBe(true)
        expect(ends).toBe(0)
      })
      it('a conversion cut so is reopened too, not "could not be decoded"', async () => {
        prefs.set({ quality: 720 })
        await mount(mkv('a', 'ac3'))
        expect(video().src).toBe('/v1/sources/src-a/transcode?h=720&light=1&container=mp4')
        await cutMidFragment(20)
        expect(play.mock.calls.length).toBe(2) // a new stream, playing
        expect(host.textContent).not.toContain('could not be decoded')
      })
      it('the decoder failing again where it failed is the picture: a conversion from there', async () => {
        await mount(mkv('a', 'ac3'))
        await cutMidFragment(30)
        expect(video().src).toBe('/v1/sources/src-a/remux?start=30&audio=1&container=mp4')
        newStream()
        await cutMidFragment(0.25) // the same picture, reached again
        expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080&container=mp4')
        expect(subs.setOffset.mock.calls.at(-1)?.[0]).toBeCloseTo(30.25)
        expect(host.textContent).not.toContain('keeps dropping')
      })
      // Firefox's demuxer says so as soon as it reaches the cut, with the rest of what came
      // still to play (measured: 0.09 s played, 7 s buffered).
      it('is reopened however far ahead of the playhead the cut came', async () => {
        await mount(mkv('a', 'ac3'))
        playTo(10)
        bufferedTo = 40
        decodeError()
        await flush()
        expect(video().src).toBe('/v1/sources/src-a/remux?start=10&audio=1&container=mp4')
      })
      it('one that stopped before it played anything is the picture', async () => {
        await mount(mkv('a', 'ac3'))
        bufferedTo = 0.5
        decodeError()
        await flush()
        expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080&container=mp4')
      })
      // Cut at the end of a fragment instead, the stream is whole as far as it goes: the
      // element ends there, with no jump (a fragmented MP4 names no length, so the element's
      // duration is what came). A cut like the ones Matroska's jump to the header shows.
      it('one that ends cleanly short of the end (no jump) is reopened, not the end', async () => {
        let ends = 0
        onEnded = () => ends++
        await mount(mkv('a', 'ac3'))
        playTo(20)
        st(video()).paused = true
        fire('pause')
        st(video()).ended = true
        fire('ended')
        await flush()
        expect(video().src).toBe('/v1/sources/src-a/remux?start=20&audio=1&container=mp4')
        expect(ends).toBe(0)
        expect(reports().every((r) => r.ms < DURATION * 1000)).toBe(true)
      })
    })
    it('in Chromium a Matroska file plays as it is, and remuxes stay Matroska', async () => {
      vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(CHROMIUM)
      await mount(mkv('a', 'aac'))
      expect(video().src).toBe('/v1/stream/src-a?attachments=apart') // the file, as a player reads it
      act(() => root.unmount())
      host.remove()
      await mount(mkv('b', 'ac3'))
      expect(video().src).toBe('/v1/sources/src-b/remux?start=0&audio=1')
    })
  })

  // The server away (restarted, the laptop off the Wi-Fi) or the media token past its day:
  // the player gave up at once ("Couldn't reach the server", "Reload the page"), with
  // nothing to try again by itself. The apps wait for the server and renew their token.
  describe('a server that goes away, and a token that runs out', () => {
    let up = true
    let head = 200
    beforeEach(() => {
      up = true
      head = 200
      connection.reset()
      vi.stubGlobal('fetch', vi.fn(async (url: string) => {
        if (!up) throw new TypeError('Failed to fetch')
        if (url === '/healthz') return { ok: true, status: 200, json: async () => ({ status: 'ok' }) }
        return { ok: head < 300, status: head }
      }))
    })
    afterEach(() => {
      vi.unstubAllGlobals()
      connection.reset()
    })
    const failWith = (code: number) => {
      Object.defineProperty(video(), 'error', { value: { code }, configurable: true })
      fire('error')
    }
    const back = async () => {
      up = true
      await act(async () => { await connection.check() })
      await flush()
    }

    it('waits for the server where the stream stopped, and goes on there when it answers', async () => {
      await mount(item('a', 'ac3')) // remuxed
      playTo(20)
      up = false
      runOut()
      fire('ended') // cut: reopened at once, at 20 s
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/remux?start=20&audio=1')
      st(video()).t = 0 // a new stream: its clock starts again
      fire('loadstart')
      failWith(4) // the reopened stream does not open: nobody answers
      await flush()
      expect(host.textContent).toContain(WAITING_FOR_SERVER)
      expect(host.textContent).not.toContain("Couldn't reach")
      play.mockClear()
      await back()
      expect(host.textContent).not.toContain(WAITING_FOR_SERVER)
      expect(play.mock.calls.map((c) => c[0])).toEqual(['/v1/sources/src-a/remux?start=20&audio=1'])
      expect(host.querySelector('.player__error')).toBeNull()
    })

    // The audit's case (2026-12-20 WP-3): a remux playing, the server gone, the viewer
    // seeks ahead twice. Back, the film opened paused under a spinner that never ended,
    // though the player had said it would go on by itself.
    it('seeks made while it is away play on from the last of them when it is back, the spinner gone', async () => {
      await mount(item('a', 'ac3')) // remuxed
      await act(async () => { await video().play() })
      playTo(20)
      up = false
      streamsFail = true
      const key = (k: string) => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true })) })
      key('l') // past what is buffered: a new stream, which cannot load
      await flush()
      key('l') // and again
      await flush()
      expect(host.textContent).toContain(WAITING_FOR_SERVER)
      play.mockClear()
      streamsFail = false
      await back()
      expect(play.mock.calls.map((c) => c[0]), 'it plays again, where the last seek went').toEqual(['/v1/sources/src-a/remux?start=40&audio=1'])
      expect(video().paused).toBe(false)
      fire('playing')
      expect(host.querySelector('.player__wait')).toBeNull()
      expect(host.textContent).not.toContain(WAITING_FOR_SERVER)
    })

    it('opened while the server is away, starts when it answers', async () => {
      up = false
      api.mediaToken.mockRejectedValueOnce(new TypeError('Failed to fetch'))
      await mount(item('a', 'aac'))
      expect(host.textContent).toContain(WAITING_FOR_SERVER)
      await back()
      expect(video().src).toBe('/v1/stream/src-a')
      expect(host.textContent).not.toContain(WAITING_FOR_SERVER)
    })

    it('a cut file waits for the server too, and comes back where it was', async () => {
      await mount(item('a', 'aac')) // the file itself
      playTo(30)
      up = false
      failWith(2)
      await flush()
      expect(host.textContent).toContain(WAITING_FOR_SERVER)
      await back()
      expect(video().src).toBe('/v1/stream/src-a')
      expect(video().currentTime).toBe(30)
    })

    it('a refused token is renewed once, and a second refusal in a row is said', async () => {
      await mount(item('a', 'aac'))
      expect(api.mediaToken).toHaveBeenCalledTimes(1)
      playTo(30)
      head = 401 // a day later: the token in the link is refused at a seek
      failWith(2)
      await flush()
      expect(api.mediaToken).toHaveBeenCalledTimes(2)
      expect(video().currentTime).toBe(30)
      expect(host.textContent).not.toContain(TOKEN_EXPIRED)
      failWith(4) // the new one refused as well: that is not a token that ran out
      await flush()
      expect(host.textContent).toContain(TOKEN_EXPIRED)
      expect(api.mediaToken).toHaveBeenCalledTimes(2)
    })

    it('says what it said before when the server answers', async () => {
      await mount(item('a', 'aac'))
      head = 404
      failWith(4)
      await flush()
      expect(host.textContent).toContain('no longer on the server')
      expect(host.textContent).not.toContain(WAITING_FOR_SERVER)
    })
  })

  describe('the spinner', () => {
    it('goes with a pause, a new stream or a failure: it said "loading" over a film that had stopped', async () => {
      await mount(item('a', 'aac'))
      const spinner = () => host.querySelector('.player__wait') != null
      for (const ends of ['pause', 'emptied', 'error']) {
        fire('waiting')
        expect(spinner()).toBe(true)
        st(video()).paused = ends === 'pause'
        fire(ends)
        expect(spinner(), ends).toBe(false)
      }
    })
  })

  // A stream that stops sending while the connection stays open (a hung server or disk, a
  // link that drops packets): the spinner turned over a frozen picture for as long as one
  // looked, and nothing was said (audit 2026-12-20 WP-2).
  describe('a stream that stops sending', () => {
    const stall = async () => {
      fire('waiting')
      await act(async () => { await vi.advanceTimersByTimeAsync(STALL_MS) })
      await act(async () => { await vi.advanceTimersByTimeAsync(0) })
    }
    beforeEach(() => {
      connection.reset()
    })
    afterEach(() => {
      vi.useRealTimers()
      connection.reset()
    })

    it('is opened again where it was, after a while, and said after a few in a row', async () => {
      await mount(item('a', 'ac3')) // remuxed
      await act(async () => { await video().play() })
      playTo(20)
      vi.useFakeTimers()
      play.mockClear()
      await stall()
      expect(play.mock.calls.map((c) => c[0])).toEqual(['/v1/sources/src-a/remux?start=20&audio=1'])
      for (let i = 0; i < 2; i++) {
        st(video()).t = 0
        fire('loadstart')
        await stall()
      }
      expect(play).toHaveBeenCalledTimes(3)
      expect(host.querySelector('.player__error')).toBeNull()
      st(video()).t = 0
      fire('loadstart')
      await stall() // the fourth in a row: said, and saved where it got to
      expect(play).toHaveBeenCalledTimes(3)
      expect(host.querySelector('.player__error')?.textContent).toContain(STOPPED_SENDING)
      expect(lastReport()?.ms).toBe(20000)
    })

    it('a paused film is left alone, and one that plays on in time is too', async () => {
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      playTo(20)
      vi.useFakeTimers()
      play.mockClear()
      fire('waiting')
      await act(async () => { await vi.advanceTimersByTimeAsync(STALL_MS - 1000) })
      fire('playing')
      await act(async () => { await vi.advanceTimersByTimeAsync(5000) })
      expect(play).not.toHaveBeenCalled()
      st(video()).paused = true
      fire('waiting')
      await act(async () => { await vi.advanceTimersByTimeAsync(STALL_MS * 2) })
      expect(play).not.toHaveBeenCalled()
    })

    it('waits for a server that is away instead', async () => {
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      playTo(20)
      vi.stubGlobal('fetch', vi.fn(async () => { throw new TypeError('Failed to fetch') }))
      vi.useFakeTimers()
      await stall()
      expect(host.textContent).toContain(WAITING_FOR_SERVER)
    })
  })

  describe("the player's error", () => {
    it('has a Try again that opens the stream again where the viewer was', async () => {
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      playTo(30)
      Object.defineProperty(video(), 'error', { value: { code: 3 }, configurable: true })
      canPlay.ok = true
      fire('error') // the decoder gave up: a conversion is tried
      await flush()
      Object.defineProperty(video(), 'error', { value: { code: 99 }, configurable: true })
      fire('error')
      await flush()
      const button = host.querySelector<HTMLButtonElement>('.player__error button')
      expect(button?.textContent).toBe('Try again')
      play.mockClear()
      await act(async () => { button!.click() })
      await flush()
      expect(host.querySelector('.player__error')).toBeNull()
      expect(play).toHaveBeenCalledTimes(1)
    })
  })

  // The element cannot read why a stream failed: the player asked only the file itself,
  // so a conversion refused because every place was taken read "the server could not
  // prepare a stream this browser can play" and was never asked again; a busy remux was
  // converted instead; a token refused with "too many requests" said the server's raw
  // words, and a "can't reach" stayed beside "Back online" (audit 2026-12-20 WP-4 to WP-7).
  describe('a stream the server refuses', () => {
    const json = (status: number, body: unknown, headers: Record<string, string> = {}) => ({
      ok: status < 400,
      status,
      headers: new Headers({ 'content-type': 'application/json', ...headers }),
      json: async () => body,
    })
    /** The server, answering a look at a stream with `answer` (by method and address), its health and the rest with OK. */
    const server = (answer: (method: string, url: string) => unknown) =>
      vi.stubGlobal(
        'fetch',
        vi.fn(async (url: string, init?: RequestInit) => {
          if (url === '/healthz') return { ok: true, status: 200, json: async () => ({ status: 'ok' }) }
          return answer(init?.method ?? 'GET', url) ?? { ok: true, status: 200, headers: new Headers() }
        }),
      )
    const fail = async (code: number) => {
      Object.defineProperty(video(), 'error', { value: { code }, configurable: true })
      fire('error')
      await flush()
    }
    const wait = (ms: number) => act(async () => { await new Promise((r) => setTimeout(r, ms)) })
    const said = () => host.querySelector('.player__error p')
    const tryButton = () => host.querySelector<HTMLButtonElement>('.player__error button')

    it('every conversion place taken: asked again quietly after the wait named, then said with the reference', async () => {
      prefs.set({ quality: 480 })
      server((method, url) => (method === 'GET' && url.includes('/transcode') ? json(503, { error: 'Every conversion place is taken.', code: 'conversions_full', ref: 'cf010203' }, { 'Retry-After': '0' }) : null))
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      const conversion = st(video()).src
      expect(conversion).toContain('/transcode')
      for (let i = 0; i < QUIET_TRIES; i++) {
        play.mockClear()
        await fail(4)
        expect(said()).toBeNull() // quietly
        await wait(300)
        await flush()
        expect(play).toHaveBeenCalledWith(conversion) // the same conversion, asked again
      }
      await fail(4)
      expect(said()?.textContent).toContain('The server is converting as many videos as it can.')
      expect(said()?.textContent).not.toContain('this browser')
      expect(said()?.querySelector('.said__ref')?.textContent).toBe('Reference cf010203')
      expect(tryButton()?.textContent).toBe('Try again')
    })

    it('a busy remux is asked again, not made a conversion (a dearer job for a busy server)', async () => {
      server((method, url) => (method === 'GET' && url.includes('/remux') ? json(503, { error: 'busy', code: 'conversions_full' }, { 'Retry-After': '0' }) : null))
      await mount(item('a', 'ac3'))
      await act(async () => { await video().play() })
      expect(st(video()).src).toContain('/remux')
      play.mockClear()
      await fail(4)
      await wait(300)
      await flush()
      expect(play.mock.calls.map((c) => String(c[0]))).toEqual([expect.stringContaining('/remux')])
      expect(play.mock.calls.some((c) => String(c[0]).includes('/transcode'))).toBe(false)
    })

    it('a token refused for too many requests is asked for again by itself, and plays', async () => {
      api.mediaToken.mockRejectedValueOnce(Object.assign(new Error('Roxy is getting too many requests from this device. Try again in a moment.'), { status: 429, code: 'rate_limited', retryAfterSec: 0 }))
      await mount(item('a', 'aac'))
      expect(said()).toBeNull()
      await wait(300)
      await flush()
      expect(api.mediaToken).toHaveBeenCalledTimes(2)
      expect(play).toHaveBeenCalled()
      expect(said()).toBeNull()
    })

    it('no answer from a server that answers is asked again, and said with a Try again only after that', async () => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
      try {
        const noAnswer = () => Object.assign(new Error("Roxy didn't answer in time. Try again."), { status: 0, name: 'TimedOut' })
        api.mediaToken.mockRejectedValue(noAnswer())
        host = document.createElement('div')
        document.body.appendChild(host)
        root = createRoot(host)
        await act(async () => root.render(<Harness first={item('a', 'aac')} />))
        for (let i = 0; i < 10; i++) await act(async () => { await vi.advanceTimersByTimeAsync(NO_ANSWER_WAIT_SEC * 1000) })
        expect(api.mediaToken).toHaveBeenCalledTimes(QUIET_TRIES + 1)
        expect(said()?.textContent).toBe("Roxy didn't answer in time. Try again.")
        // The server is back after being away: the error is over, and it plays by itself.
        api.mediaToken.mockReset()
        api.mediaToken.mockResolvedValue({ token: 'tok' })
        act(() => connection.failed())
        await act(async () => { connection.answered() })
        for (let i = 0; i < 5; i++) await act(async () => { await vi.advanceTimersByTimeAsync(10) })
        expect(said()).toBeNull()
        expect(play).toHaveBeenCalled()
      } finally {
        vi.useRealTimers()
      }
    })

    it('a file that is gone says so, with no Try again (asking again gets the same)', async () => {
      server((method, url) => (method === 'HEAD' && url.includes('/v1/stream/') ? { ok: false, status: 404, headers: new Headers({ 'X-Roxy-Code': 'file_gone', 'X-Roxy-Ref': 'ab12cd34' }) } : null))
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      await fail(4)
      expect(said()?.textContent).toContain('This video is no longer on the server.')
      expect(tryButton()).toBeNull()
    })

    it('another file in its place is said as such, not as a dropped connection', async () => {
      const it1 = item('a', 'aac')
      it1.mediaSources![0].size = 1000
      server((method, url) => (method === 'HEAD' && url.includes('/v1/stream/') ? { ok: true, status: 200, headers: new Headers({ 'Content-Length': '2000' }) } : null))
      await mount(it1)
      await act(async () => { await video().play() })
      playTo(10)
      await fail(2)
      expect(said()?.textContent).toBe(FILE_REPLACED)
      expect(tryButton()).not.toBeNull()
    })

    it('never says a bare "Playback error" number', async () => {
      await mount(item('a', 'aac'))
      await act(async () => { await video().play() })
      await fail(99)
      expect(said()?.textContent).not.toMatch(/Playback error|99/)
    })
  })

  // Subtitles switched during a blip stayed off after "Back online", the switch saying on
  // (audit 2026-12-20 WP-15); a server failure's note had no reference.
  describe('subtitles that could not be loaded', () => {
    it('are loaded again when the server is back, and the note has the reference', async () => {
      subs.setTrack.mockRejectedValueOnce(Object.assign(new Error('x'), { status: 500, ref: 'subs0001' }))
      await mount(item('a', 'aac'))
      expect(host.querySelector('.player__notice')?.textContent).toContain("Subtitles couldn't be loaded.")
      expect(host.querySelector('.player__notice .said__ref')?.textContent).toBe('Reference subs0001')
      const asked = subs.setTrack.mock.calls.length
      act(() => connection.failed())
      await act(async () => { connection.answered() })
      await flush()
      expect(subs.setTrack.mock.calls.length).toBe(asked + 1)
      expect((subs.setTrack.mock.calls.at(-1)![1] as { index: number } | null)?.index).toBe(2)
    })
  })

  // The server's disk filled while a film played: every report was refused, nothing said
  // so, and the film opened again at 0:00 (audit 2026-12-20 WP-1). The place not being saved
  // is said while it lasts, with the server's reference, and the report is kept to be sent
  // again; the first report taken ends it.
  describe('a place the server does not take', () => {
    const refused = (ref: string) => Object.assign(new Error(`Something went wrong on the server (reference ${ref}). The server's log says what.`), { status: 500 })
    const pause = async () => {
      st(video()).paused = true
      fire('pause')
      await flush()
    }
    const resume = async () => {
      await act(async () => { await video().play() })
    }
    const note = () => host.querySelector('.player__notice--lasting')?.textContent ?? null

    it('is said while it lasts, with the reference, kept to be sent again, and gone at the first one taken', async () => {
      await mount(item('a', 'aac'))
      await resume()
      playTo(20)
      api.progress.mockRejectedValue(refused('r1'))
      await pause() // refused once: tried again first, not said yet
      expect(note()).toBeNull()
      await resume()
      playTo(25)
      await pause() // refused again: said
      expect(note()).toBe("Roxy can't save your place right now (reference r1). Playback goes on, and Roxy keeps trying.")
      expect(host.querySelector('.player__notice--lasting')?.getAttribute('role')).toBe('alert')
      expect(placeSaves.kept('a')?.positionMs, 'the newest place is kept to be sent again').toBe(25000)
      api.progress.mockImplementation(async () => undefined)
      await resume()
      playTo(30)
      await pause()
      expect(note()).toBeNull()
      expect(placeSaves.kept('a')).toBeNull()
    })

    it('the same place refused at a pause is sent again on leaving, not taken as sent', async () => {
      await mount(item('a', 'aac'))
      await resume()
      playTo(20)
      api.progress.mockRejectedValueOnce(refused('r2'))
      await pause()
      api.progress.mockClear()
      pagehide()
      await flush()
      expect(reports().map((r) => r.ms)).toEqual([20000])
    })
  })

  // A sidecar made for another cut runs a constant second or two off, and the player had no
  // way to move it. The delay is kept in this browser for the title and the track.
  describe('the subtitles\' timing', () => {
    const twoTracks = (id: string): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].streams = [
        { index: 0, type: 'video', codec: 'h264', height: 1080 },
        { index: 1, type: 'audio', codec: 'aac', language: 'jpn' },
        { index: 2, type: 'subtitle', codec: 'ass', language: 'eng', isTextFormat: true },
        { index: 19, type: 'subtitle', codec: 'subrip', language: 'eng', title: 'Sidecar', isExternal: true, isTextFormat: true },
      ] as MediaStream[]
      return it
    }
    const key = (k: string) => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true })) })
    const click = (el: Element | null | undefined) => act(() => { (el as HTMLElement).click() })
    const delay = () => subs.setDelay.mock.calls.at(-1)?.[0]
    it('moves the renderer\'s clock, is kept for the title, and starts at none on another track', async () => {
      await mount(twoTracks('a'))
      expect(delay()).toBe(0)
      key('x')
      key('x')
      key('x')
      expect(delay()).toBe(0.3)
      expect(host.textContent).toContain('Subtitle timing +0.3 s')
      click(host.querySelector('[aria-label="Audio and subtitles"]'))
      click(host.querySelector('[aria-label="Subtitles earlier"]'))
      expect(delay()).toBe(0.2)
      expect(host.querySelector('.panel__delay-value')?.textContent).toBe('+0.2 s')
      // Opened again: the same delay on the same track.
      act(() => root.unmount())
      host.remove()
      subs.setDelay.mockClear()
      await mount(twoTracks('a'))
      expect(delay()).toBe(0.2)
      // Another title starts at none.
      await act(async () => setShown(twoTracks('b')))
      await flush()
      expect(delay()).toBe(0)
      await act(async () => setShown(twoTracks('a')))
      await flush()
      expect(delay()).toBe(0.2)
      // Another track: none; the delay belonged to the track it was set on.
      click(host.querySelector('[aria-label="Audio and subtitles"]'))
      click([...host.querySelectorAll('.panel__row')].find((b) => b.textContent?.includes('Sidecar')))
      await flush()
      expect((subs.setTrack.mock.calls.at(-1)?.[1] as MediaStream).index).toBe(19)
      expect(delay()).toBe(0)
      // Back to none by the figure.
      key('z')
      expect(delay()).toBe(-0.1)
      click(host.querySelector('[aria-label="Audio and subtitles"]'))
      click(host.querySelector('.panel__delay-value'))
      expect(delay()).toBe(0)
    })
    it('does nothing with the subtitles off', async () => {
      prefs.set({ subMode: 'none' })
      await mount(twoTracks('a'))
      subs.setDelay.mockClear()
      key('x')
      expect(subs.setDelay).not.toHaveBeenCalled()
      expect(localStorage.getItem('roxy.subtitleDelays')).toBeNull()
    })
  })

  // A browser with no decoder for a file's video but one for its sound raises no error: it
  // played the sound over a black picture (a camcorder's DV, MJPEG, ProRes, a phone's
  // H.263). A stream that has data and no picture goes on as a conversion, once.
  describe('a picture that never comes', () => {
    it('goes on as a conversion from where it was', async () => {
      await mount(item('a', 'aac'))
      expect(video().src).toBe('/v1/stream/src-a')
      st(video()).w = 0
      fire('loadeddata')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(host.textContent).not.toContain('cannot be played')
      // The conversion is not second-guessed: still no picture said, it stays as it is.
      fire('loadstart')
      fire('loadeddata')
      playTo(2)
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
    })
    it('a remux with no picture too, found at the first time update when no data event came', async () => {
      await mount(item('a', 'ac3'))
      expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=1')
      st(video()).w = 0
      playTo(1)
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
    })
    it('a file with its picture plays on as it is', async () => {
      await mount(item('a', 'aac'))
      fire('loadeddata')
      playTo(3)
      await flush()
      expect(video().src).toBe('/v1/stream/src-a')
    })
  })

  // H.264 and AAC in a recording's container no browser opens (MPEG-TS, FLV) failed as the
  // file and went on as a full conversion; the picture needs no re-encoding, only a remux.
  describe('a container browsers do not open', () => {
    const inside = (id: string, container: string): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].container = container
      return it
    }
    it('is remuxed, not played as the file or converted', async () => {
      for (const container of ['ts', 'flv']) {
        await mount(inside('a', container))
        expect(video().src, container).toBe('/v1/sources/src-a/remux?start=0&audio=1')
        act(() => root.unmount())
        host.remove()
      }
      // AVI (no presentation times, which a remux cannot copy) is tried as it is, as MP4 is.
      for (const container of ['avi', 'mp4']) {
        await mount(inside('a', container))
        expect(video().src, container).toBe('/v1/stream/src-a')
        act(() => root.unmount())
        host.remove()
      }
      await mount(inside('a', 'mp4'))
    })
    it('a remux of one the browser still cannot play goes on as a conversion', async () => {
      await mount(inside('a', 'ts'))
      Object.defineProperty(video(), 'error', { value: { code: 4 }, configurable: true })
      fire('error')
      await flush()
      expect(video().src).toBe('/v1/sources/src-a/transcode?h=1080')
      expect(host.textContent).not.toContain('could not prepare')
    })
  })

  // The audio a title starts on with nothing chosen is the app's (mpv's): the viewer's
  // language, then the file's default track, then its order. An audio description listed
  // first (not the default) played, and with nothing in the viewer's language the first
  // track played rather than the default.
  describe('the audio a title starts on', () => {
    const withAudio = (id: string, audio: Partial<MediaStream>[]): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].streams = [
        { index: 0, type: 'video', codec: 'h264', height: 1080 },
        ...audio.map((a, i) => ({ index: i + 1, type: 'audio', codec: 'aac', ...a })),
      ] as MediaStream[]
      return it
    }
    it('starts on the main mix, not the audio description listed first', async () => {
      prefs.set({ audioLang: 'eng' })
      await mount(withAudio('a', [
        { language: 'eng', title: 'Audio Description' },
        { language: 'eng', isDefault: true },
        { language: 'eng', title: 'Commentary' },
        { language: 'jpn' },
      ]))
      expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=2')
    })
    it('with no track in the viewer\'s language, the default one', async () => {
      prefs.set({ audioLang: 'eng' })
      await mount(withAudio('a', [{ language: 'ger' }, { language: 'fre', isDefault: true }]))
      expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=2')
    })
    it('the viewer\'s language before the default, and the first of it when none is the default', async () => {
      prefs.set({ audioLang: 'jpn' })
      await mount(withAudio('a', [{ language: 'eng', isDefault: true }, { language: 'jpn' }, { language: 'jpn' }]))
      expect(video().src).toBe('/v1/sources/src-a/remux?start=0&audio=2')
    })
  })

  // With no track in the viewer's language, the best track there was went on, French
  // included. Only an untagged one stands in now; another language is the viewer's to ask
  // for (C, or the menu).
  describe('subtitles in other languages only', () => {
    const foreign = (id: string, untagged = false): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].streams = [
        { index: 0, type: 'video', codec: 'h264', height: 1080 },
        { index: 1, type: 'audio', codec: 'aac', language: 'jpn' },
        { index: 3, type: 'subtitle', codec: 'ass', language: 'fre', isDefault: true, isTextFormat: true },
        { index: 4, type: 'subtitle', codec: 'subrip', language: 'spa', isTextFormat: true },
        ...(untagged ? [{ index: 5, type: 'subtitle', codec: 'subrip', isTextFormat: true }] : []),
      ] as MediaStream[]
      return it
    }
    const shown = () => (subs.setTrack.mock.calls.at(-1)?.[1] as MediaStream | null | undefined)?.index ?? null
    it('opens with them off, and C turns the best of them on', async () => {
      await mount(foreign('a'))
      expect(subs.setTrack.mock.calls.filter((c) => c[1] != null)).toHaveLength(0)
      act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'c', bubbles: true })) })
      await flush()
      expect(shown()).toBe(3)
    })
    it('turns an untagged track on', async () => {
      await mount(foreign('a', true))
      expect(shown()).toBe(5)
    })
  })

  // "Signs & songs with a dub" was offered in Preferences and did nothing here: it played
  // like "Always full dialogue", every line of a dub subtitled.
  describe('subtitle mode "signs & songs with a dub"', () => {
    /** An English dub and the Japanese original, a signs & songs track and full dialogue. */
    const dubbed = (id: string, signsTrack = true): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].streams = [
        { index: 0, type: 'video', codec: 'h264', height: 1080 },
        { index: 1, type: 'audio', codec: 'aac', language: 'eng' },
        { index: 2, type: 'audio', codec: 'aac', language: 'jpn' },
        ...(signsTrack ? [{ index: 3, type: 'subtitle', codec: 'ass', language: 'eng', title: 'Signs & Songs', isForced: true, isTextFormat: true }] : []),
        { index: 4, type: 'subtitle', codec: 'ass', language: 'eng', title: 'Full Subtitles', isTextFormat: true },
      ] as MediaStream[]
      return it
    }
    const shown = () => (subs.setTrack.mock.calls.at(-1)?.[1] as MediaStream | null | undefined)?.index ?? null

    it('shows the signs & songs track over a dub in the viewer\'s language', async () => {
      prefs.set({ subMode: 'signs', audioLang: 'eng', subLang: 'eng' })
      await mount(dubbed('a'))
      expect(shown()).toBe(3)
    })
    it('shows the full dialogue with the original audio', async () => {
      prefs.set({ subMode: 'signs', audioLang: 'jpn', subLang: 'eng' })
      await mount(dubbed('a'))
      expect(shown()).toBe(4)
    })
    it('counts a dub picked on this title, whatever the audio preference', async () => {
      prefs.set({ subMode: 'signs', audioLang: 'jpn', subLang: 'eng' })
      await mount({ ...dubbed('a'), userData: { positionMs: 0, played: false, isFavorite: false, audioIndex: 1 } } as Item)
      expect(shown()).toBe(3)
    })
    it('shows nothing over a dub with no signs track, and C still turns the dialogue on', async () => {
      prefs.set({ subMode: 'signs', audioLang: 'eng', subLang: 'eng' })
      await mount(dubbed('a', false))
      expect(subs.setTrack.mock.calls.filter((c) => c[1] != null)).toHaveLength(0)
      act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'c', bubbles: true })) })
      await flush()
      expect(shown()).toBe(4)
    })
    it('leaves a choice saved on the title alone', async () => {
      prefs.set({ subMode: 'signs', audioLang: 'eng', subLang: 'eng' })
      await mount({ ...dubbed('a'), userData: { positionMs: 0, played: false, isFavorite: false, subtitleIndex: 4 } } as Item)
      expect(shown()).toBe(4)
    })
    it('"always full dialogue" still shows the dialogue over a dub', async () => {
      prefs.set({ subMode: 'full', audioLang: 'eng', subLang: 'eng' })
      await mount(dubbed('a'))
      expect(shown()).toBe(4)
    })
    it('is worked out again for the next episode (the Player stays mounted)', async () => {
      prefs.set({ subMode: 'signs', audioLang: 'eng', subLang: 'eng' })
      await mount(dubbed('a', false))
      await act(async () => setShown(dubbed('b')))
      await flush()
      expect(subs.setTrack.mock.calls.at(-1)?.[0]).toBe('src-b')
      expect(shown()).toBe(3)
    })
  })

  // "Only with foreign audio" turned subtitles off whenever the audio was the viewer's
  // language, forced track or not (the Android app shows it): 135 sources have English
  // audio and a forced English track (an alien language's lines, a dub's signs).
  describe('subtitle mode "only with foreign audio"', () => {
    const film = (id: string, forced = true): Item => {
      const it = item(id, 'aac')
      it.mediaSources![0].streams = [
        { index: 0, type: 'video', codec: 'h264', height: 1080 },
        { index: 1, type: 'audio', codec: 'aac', language: 'eng' },
        { index: 2, type: 'audio', codec: 'aac', language: 'jpn' },
        ...(forced ? [{ index: 3, type: 'subtitle', codec: 'subrip', language: 'eng', isForced: true, isTextFormat: true }] : []),
        { index: 4, type: 'subtitle', codec: 'ass', language: 'eng', isTextFormat: true },
        { index: 5, type: 'subtitle', codec: 'subrip', language: 'fre', isForced: true, isTextFormat: true },
      ] as MediaStream[]
      return it
    }
    const shown = () => (subs.setTrack.mock.calls.at(-1)?.[1] as MediaStream | null | undefined)?.index ?? null
    const turnedOn = () => subs.setTrack.mock.calls.filter((c) => c[1] != null)
    it('shows a forced track over audio in the viewer\'s language', async () => {
      prefs.set({ subMode: 'foreign', audioLang: 'eng', subLang: 'eng' })
      await mount(film('a'))
      expect(shown()).toBe(3)
    })
    it('shows nothing there when there is no forced track in that language, and C turns the dialogue on', async () => {
      prefs.set({ subMode: 'foreign', audioLang: 'eng', subLang: 'eng' })
      await mount(film('a', false))
      expect(turnedOn()).toHaveLength(0)
      act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'c', bubbles: true })) })
      await flush()
      expect(shown()).toBe(4)
    })
    it('shows the dialogue over audio in another language than the one the viewer reads', async () => {
      prefs.set({ subMode: 'foreign', audioLang: 'eng', subLang: 'eng' })
      await mount({ ...film('a'), userData: { positionMs: 0, played: false, isFavorite: false, audioIndex: 2 } } as Item)
      expect(shown()).toBe(4)
      // "Your language" is the one read, as in the app and the signs mode: Japanese audio
      // preferred by an English reader is foreign audio, and gets subtitles.
      act(() => root.unmount())
      host.remove()
      vi.clearAllMocks()
      prefs.set({ subMode: 'foreign', audioLang: 'jpn', subLang: 'eng' })
      await mount(film('b'))
      expect(shown()).toBe(4)
    })
  })

  describe('the bar, dragged', () => {
    const bar = () => host.querySelector('.seek') as HTMLElement
    /** The bar is drawn a pixel a second, from 100 px in; the film is 1400 s. */
    const at = (what: string, seconds: number, more: MouseEventInit = {}) => act(() => { bar().dispatchEvent(new MouseEvent(what, { bubbles: true, cancelable: true, clientX: 100 + seconds, ...more })) })
    const lay = () => { bar().getBoundingClientRect = () => ({ left: 100, width: 1400 }) as DOMRect }
    const place = () => [parseFloat((bar().querySelector('.seek__thumb') as HTMLElement).style.left), parseFloat((bar().querySelector('.seek__played') as HTMLElement).style.width)].map((x) => Math.round(x * 14))

    it('the thumb goes with the pointer, and the film goes there when it is let go', async () => {
      await mount(item('a', 'aac'))
      lay()
      st(video()).t = 10
      fire('timeupdate')
      expect(place()).toEqual([10, 10])
      at('pointerdown', 300)
      expect(place()).toEqual([300, 300])
      at('pointermove', 420)
      expect(place()).toEqual([420, 420])
      expect(bar().querySelector('.seek__time')!.textContent).toBe('7:00')
      expect(bar().getAttribute('aria-valuenow')).toBe('420')
      expect(st(video()).t).toBe(10) // (nothing is asked for along the way)
      // The film plays on meanwhile, and does not take the thumb back.
      st(video()).t = 11
      fire('timeupdate')
      expect(place()).toEqual([420, 420])
      // Past the bar's end is its end; what is said over it stays on it.
      at('pointermove', 9000)
      expect(place()).toEqual([1400, 1400])
      expect((bar().querySelector('.seek__hover') as HTMLElement).style.left).toBe('1400px')
      at('pointermove', 700)
      at('pointerup', 705)
      expect(st(video()).t).toBe(705)
      expect(place()).toEqual([705, 705])
      expect(bar().className).toBe('seek')
      // Let go, it goes with the film again, and the pointer only looks.
      at('pointermove', 900)
      expect(place()).toEqual([705, 705])
      expect(bar().querySelector('.seek__time')!.textContent).toBe('15:00')
      expect(st(video()).t).toBe(705)
    })

    it('by the main button only, and not when the browser takes the pointer away', async () => {
      await mount(item('a', 'aac'))
      lay()
      st(video()).t = 10
      fire('timeupdate')
      at('pointerdown', 300, { button: 2 })
      at('pointerup', 300, { button: 2 })
      expect(st(video()).t).toBe(10)
      at('pointerdown', 300)
      at('pointercancel', 0)
      expect(place()).toEqual([10, 10])
      at('pointerup', 500)
      expect(st(video()).t).toBe(10)
    })

    it('keeps the controls up while it is held still, and they go once it is let go', async () => {
      await mount(item('a', 'aac'))
      lay()
      vi.useFakeTimers()
      try {
        act(() => { video().dispatchEvent(new MouseEvent('mousemove', { bubbles: true })) })
        const hidden = () => host.querySelector('.player')!.className.includes('player--hidden')
        act(() => { vi.advanceTimersByTime(4000) })
        expect(hidden()).toBe(true)
        at('pointerdown', 300)
        act(() => { vi.advanceTimersByTime(20_000) })
        expect(hidden()).toBe(false)
        at('pointerup', 300)
        expect(hidden()).toBe(false)
        act(() => { vi.advanceTimersByTime(4000) })
        expect(hidden()).toBe(true)
      } finally {
        vi.useRealTimers()
      }
    })

    it('the next episode is not sent to where the last one was dragged', async () => {
      await mount(item('a', 'aac'))
      lay()
      at('pointerdown', 300)
      act(() => setShown(item('b', 'aac')))
      await flush()
      lay()
      const was = st(video()).t
      at('pointerup', 900)
      expect(st(video()).t).toBe(was)
      expect(bar().className).toBe('seek')
    })
  })

  describe('chapters', () => {
    const withChapters = (id: string, chapters: { startMs: number; title: string }[] = [
      { startMs: 0, title: 'Prologue' },
      { startMs: 90_000, title: '' },
      { startMs: 300_000, title: '<b>Part A</b>' },
      { startMs: 700_000, title: 'Part B' },
    ]) => {
      const it = item(id, 'aac')
      it.mediaSources![0].chapters = chapters
      return it
    }
    const click = (el: Element | null) => act(() => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true })) })
    const button = () => host.querySelector('.controls__chapter')
    const rows = () => [...host.querySelectorAll('.panel--chapters .panel__row')]
    const key = (k: string, init: KeyboardEventInit = {}) => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, ...init })) })

    it('names the chapter that plays, and lists them all with their times', async () => {
      await mount(withChapters('a'))
      expect(button()!.textContent).toBe('Prologue')
      st(video()).t = 310
      fire('timeupdate')
      expect(button()!.getAttribute('aria-label')).toBe('Chapters: <b>Part A</b>')
      click(button())
      expect(rows().map((r) => [...r.children].map((c) => c.textContent))).toEqual([['Prologue', '0:00'], ['Chapter 2', '1:30'], ['<b>Part A</b>', '5:00'], ['Part B', '11:40']])
      // A title is the file's text: shown, never made into markup.
      expect(host.querySelector('.panel--chapters b, .controls__chapter b')).toBeNull()
      expect(rows().map((r) => r.getAttribute('aria-current'))).toEqual([null, null, 'true', null])
    })

    it('goes to the chapter pressed and closes the list', async () => {
      await mount(withChapters('a'))
      click(button())
      click(rows()[3])
      expect(st(video()).t).toBe(700)
      expect(rows()).toHaveLength(0)
      expect(button()!.textContent).toBe('Part B')
    })

    it('Shift+N and Shift+P go to the next chapter and back', async () => {
      await mount(withChapters('a'))
      key('N', { shiftKey: true })
      expect(st(video()).t).toBe(90)
      key('N', { shiftKey: true })
      expect(st(video()).t).toBe(300)
      key('P', { shiftKey: true }) // at its very start: the one before
      expect(st(video()).t).toBe(90)
      st(video()).t = 120
      key('P', { shiftKey: true }) // well into it: back to its start
      expect(st(video()).t).toBe(90)
    })

    it('marks where each begins on the bar, but not at the bar\'s own beginning', async () => {
      await mount(withChapters('a'))
      expect([...host.querySelectorAll<HTMLElement>('.seek__chapter')].map((e) => Math.round(parseFloat(e.style.left) * 10) / 10)).toEqual([6.4, 21.4, 50])
      expect(host.querySelector('.seek')!.getAttribute('aria-valuetext')).toBe('0:00 of 23:20, Prologue')
    })

    it('offers nothing for a file without chapters, and the next episode gets its own', async () => {
      await mount(withChapters('a'))
      act(() => setShown(item('b', 'aac')))
      await flush()
      expect(button()).toBeNull()
      expect(host.querySelectorAll('.seek__chapter')).toHaveLength(0)
      const was = st(video()).t
      key('N', { shiftKey: true })
      expect(st(video()).t).toBe(was)
      act(() => setShown(withChapters('c', [{ startMs: 0, title: 'One' }, { startMs: 60_000, title: 'Two' }])))
      await flush()
      expect(button()!.textContent).toBe('One')
    })
  })
})
