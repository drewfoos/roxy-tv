// For tests only.
// The Player on a page of its own with a server and a browser that take their time: the
// element is FakeVideo (a browser's order of events), and the server (fakeServer.ts) answers
// when the test says so. A test file mocks what the Player asks (vi.mock is per file; the
// server is a file of its own, which imports nothing that is mocked):
//
//   vi.mock('../api/client', async () => (await import('./fakeServer')).client)
//   vi.mock('./subtitles', async () => (await import('./fakeServer')).subtitles)
//   vi.mock('./canPlay', () => ({ canPlayVideo: async () => true }))
import { act, useLayoutEffect, useState } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { vi } from 'vitest'
import { prefs } from '../api/prefs'
import { connection } from '../api/connection'
import type { Item, MediaSegment, MediaStream } from '../api/types'
import { DURATION, keyframe, server } from './fakeServer'
import { FakeVideo } from './fakeVideo'
import { placeSaves } from './placeSaves'

export function episode(id: string, o: { at?: number; codec?: string; segments?: MediaSegment[]; /** What the file takes, in kb/s (not said without it). */ kbps?: number } = {}): Item {
  const streams: MediaStream[] = [
    { index: 0, type: 'video', codec: 'h264', width: 1920, height: 1080 },
    { index: 1, type: 'audio', codec: o.codec ?? 'aac', language: 'jpn' },
    { index: 2, type: 'audio', codec: 'ac3', language: 'eng' },
  ]
  return {
    id,
    type: 'episode',
    title: id,
    userData: { positionMs: (o.at ?? 0) * 1000, played: false, isFavorite: false },
    mediaSources: [{ id: 'src-' + id, durationMs: DURATION * 1000, size: o.kbps && (o.kbps * 1000 * DURATION) / 8, streams, segments: o.segments ?? [{ type: 'intro', startMs: 0, endMs: 90_000 }] }],
  } as Item
}

export let host: HTMLDivElement
let root: Root | null = null
let show: (it: Item) => void = () => undefined
/** [first]: what a title's first picture on the screen says, before any effect of the player's has run. */
export const page = { first: null as ReturnType<typeof seen> | null, ended: 0, onEnded: () => undefined as void, onNext: undefined as undefined | (() => void), /** The item is asked for again: its file is gone, or another. */ onOtherFile: undefined as undefined | (() => Promise<boolean>) }

type PlayerType = typeof import('./Player').Player
function Page({ Player, first }: { Player: PlayerType; first: Item }) {
  const [it, setIt] = useState(first)
  show = setIt
  useLayoutEffect(() => { page.first = seen() }, [it])
  return <Player item={it} next={page.onNext ? it : null} onNext={() => page.onNext?.()} onEnded={() => { page.ended++; page.onEnded() }} onOtherFile={page.onOtherFile} />
}

/** The page's own work done: promises settled, React's updates in. */
export const settle = async () => {
  for (let i = 0; i < 4; i++) await act(async () => { await vi.advanceTimersByTimeAsync(0) })
}
export const wait = async (ms: number) => {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms) })
}
let takeOut: () => void = () => undefined
/** Before each test: a fresh browser, server and page (with a clock of the test's own). */
export function begin() {
  ;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
  vi.useFakeTimers()
  localStorage.clear()
  FakeVideo.browser = 'chrome'
  FakeVideo.blocked = false
  takeOut = FakeVideo.install()
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue('Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36')
  server.reset()
  vi.stubGlobal('fetch', async (url: string) => {
    await Promise.resolve()
    if (!server.up) throw new TypeError('Failed to fetch')
    if (url === '/healthz') return { ok: true, status: 200, json: async () => ({ status: 'ok' }) }
    return { ok: server.status < 300, status: server.status, headers: new Headers(server.code ? { 'X-Roxy-Code': server.code } : {}) }
  })
  prefs.set({ subMode: 'none', audioLang: 'jpn', subLang: 'eng', quality: 'original', autoplay: true, autoSkip: false, skipWindowSec: 0 })
  connection.reset()
  placeSaves.reset()
  page.ended = 0
  page.onEnded = () => undefined
  page.onNext = undefined
  page.onOtherFile = undefined
}
export async function end() {
  if (root) act(() => root!.unmount())
  root = null
  host?.remove()
  await settle()
  connection.reset()
  placeSaves.reset()
  takeOut()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
}
export async function open(Player: PlayerType, first: Item) {
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
  await act(async () => root!.render(<Page Player={Player} first={first} />))
  await settle()
}
/** The page has another item for the player by itself, while the test waits for something else. */
export const gives = (it: Item) => show(it)
export const turnTo = async (it: Item) => {
  await act(async () => show(it))
  await settle()
}

/** The video on the screen, and the one behind it with another quality (null: none is on its way). */
export const film = () => FakeVideo.get(host.querySelector('video:not(.player__behind)') as HTMLVideoElement)
export const behind = () => {
  const el = host.querySelector<HTMLVideoElement>('video.player__behind')
  return el && FakeVideo.get(el)
}
/** The browser says what it has to say (`n` events of it), of the video on the screen and then of the one behind. */
export const say = async (n?: number) => {
  act(() => {
    const back = behind()
    film().say(n)
    back?.say(n)
  })
  await settle()
}
/** Lets the server answer everything it was asked so far. */
export const answer = async () => {
  for (const w of server.waiting.splice(0)) w.go()
  await settle()
}
/** The header is in, and `sec` seconds of the film after the place it opens at. */
export const comes = async (sec = 60) => {
  film().header(DURATION)
  await say()
  film().data(sec)
  await say()
}
/** The one behind has its header and `sec` seconds of the film. */
export const comesBehind = async (sec = 60) => {
  behind()?.header(DURATION)
  await say()
  behind()?.data(sec)
  await say()
}
/** The film plays on. With another stream behind it, a quarter of a second at a time: they change places in between. */
export const plays = async (sec: number) => {
  for (; sec > 1e-9 && behind(); sec -= 0.25) {
    act(() => {
      const back = behind()
      film().pass(0.25)
      back?.pass(0.25)
    })
    await wait(250)
  }
  for (let left = sec; left > 0; left -= 5) {
    act(() => film().pass(Math.min(5, left)))
    await wait(Math.min(5, left) * 1000)
  }
}
export const key = (k: string) => act(() => { window.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true })) })
export const press = async (el: Element | null | undefined) => {
  act(() => { (el as HTMLElement).click() })
  await settle()
}
// (By its own words first: "Auto" is a quality, and the beginning of "Autoplay Next".)
const row = (name: string) => {
  const rows = [...host.querySelectorAll('.panel__row')]
  return rows.find((b) => [...b.querySelectorAll('span, b')].some((s) => s.textContent === name)) ?? rows.find((b) => b.textContent?.includes(name))
}
export const pick = async (menu: 'Settings' | 'Playback speed' | 'Audio and subtitles', name: string) => {
  await press(host.querySelector(`[aria-label="${menu}"]`))
  await press(row(name))
}
export const leave = () => act(() => { window.dispatchEvent(new Event('pagehide')) })

const secs = (s: string) => s.split(':').reverse().reduce((a, x, i) => a + Number(x) * 60 ** i, 0)
/** What the viewer sees. */
export const seen = () => ({
  time: secs((host.querySelector('.controls__time')?.textContent ?? '0').split('/')[0].trim()),
  spinner: !!host.querySelector('.player__wait'),
  skip: host.querySelector('.player__skip')?.textContent ?? null,
  error: host.querySelector('.player__error')?.textContent ?? null,
  notes: [...host.querySelectorAll('.player__notice')].map((n) => n.textContent).join(' '),
  button: host.querySelector('[aria-label="Pause"]') ? 'Pause' : 'Play',
  speed: host.querySelector('[aria-label="Playback speed"]')?.textContent ?? '',
})
/** Where the element really is in the film, by the stream it was given. */
export const really = () => {
  const f = film()
  return (f.kind === 'piped' ? (f.src.includes('/remux?') ? keyframe(f.base) : f.base) : 0) + f.t
}
