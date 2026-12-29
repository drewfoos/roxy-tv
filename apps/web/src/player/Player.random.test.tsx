// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from 'vitest'

// The player under a viewer and a link that do anything in any order: seeks, another
// quality, sound, speed or episode, pauses, a header or data that comes late or not at all,
// a stream refused or cut, a server that goes away and comes back, the browser's events let
// out a few at a time. The element keeps a browser's order of things (fakeVideo.ts), so what
// is read of it between two streams is what a browser says then.
//
// After every step what the player says is held to what the viewer asked and what played:
//  - the place shown moves only by a seek or by playing (a remux begins at the keyframe
//    before, so it may step back to that one), and says 0:00 only where that is so;
//  - every stream is asked for at the place shown, with the quality and sound picked (one
//    that opens behind the picture, for another quality: a little ahead of it);
//  - what is saved is the place shown, and no lower;
//  - the button says what the viewer means, and the video plays at the speed picked;
//  - the Skip button is there only in an opening;
//  - and once the link is good, it plays (or stands paused) at that place, with no spinner,
//    no note and no error, its subtitles timed by where the stream really begins.
//
// Short in the suite. Longer: ROXY_PLAYER_RUNS=20000 npx vitest run src/player/Player.random.test.tsx
// A failure names its seed and its steps: ROXY_PLAYER_SEED=<it> plays that one again.
vi.mock('../api/client', async () => (await import('./fakeServer')).client)
vi.mock('./subtitles', async () => (await import('./fakeServer')).subtitles)
vi.mock('./canPlay', () => ({ canPlayVideo: async () => true }))

import { act } from 'react'
import { connection } from '../api/connection'
import { Player } from './Player'
import { FakeVideo } from './fakeVideo'
import { DURATION, keyframe, server, subs } from './fakeServer'
import { LEAD_SEC } from './changeOver'
import { answer, begin, behind, end, episode, film, gives, host, key, leave, open, page, pick, press, really, say, seen, settle, turnTo, wait } from './playerWorld'

const RUNS = Number(process.env.ROXY_PLAYER_RUNS ?? 60)
const SEED = process.env.ROXY_PLAYER_SEED
const STEPS = 30
/** The opening of every episode here. */
const INTRO = { type: 'intro' as const, startMs: 60_000, endMs: 150_000 }

/** Numbers from a seed (mulberry32). */
function dice(seed: number) {
  const next = () => {
    seed = (seed + 0x6d2b79f5) | 0
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
  return { next, upTo: (n: number) => Math.floor(next() * n), of: <T,>(xs: readonly T[]) => xs[Math.floor(next() * xs.length)] }
}

async function run(seed: number) {
  const d = dice(seed)
  const said: string[] = []
  FakeVideo.browser = d.next() < 0.7 ? 'chrome' : 'firefox'
  server.quick = d.next() < 0.5

  // What the viewer means, and has: kept beside the player, from what was pressed.
  const has = { id: 'a', at: d.of([0, 200, 205, 480, 803]), codec: d.of(['aac', 'ac3']), playing: true, quality: 'original', audio: 1, speed: 1 }
  let item = 0
  let opened = 0
  let files = 0
  let saved = 0
  /** Where the stream may say it is: a remux begins at the keyframe before the place. */
  let from = has.at
  /** A stream of this episode failed before it was open. */
  let unopened = false
  const fails = () => {
    unopened ||= film().readyState === 0
  }
  const nextEpisode = () => episode(has.id, { at: has.at, codec: has.codec, segments: [INTRO] })
  await open(Player, nextEpisode())

  let screen = film()
  let another: FakeVideo | null = null
  const wanted = (f = film()) => {
    // (A file the browser could not open though the server sends it goes on as a conversion.)
    const asIs = has.quality === 'original' && !(unopened && f.src.includes('/transcode?height=1080&light=false&'))
    const remux = asIs && (has.audio === 2 || has.codec !== 'aac')
    const kind = !asIs ? `/transcode?height=${has.quality === 'original' ? '1080&light=false' : parseInt(has.quality) + '&light=true'}&` : remux ? '/remux?' : '/v1/stream/'
    expect(f.src, 'the stream that is asked for').toContain(kind)
    expect(f.src, 'whose stream').toContain('src-' + has.id)
    if (kind !== '/v1/stream/') expect(f.src, 'its sound').toContain(`audio=${has.audio}`)
  }
  /** Holds everything to `has.at`; the player may have played `played` seconds since. */
  const check = (played = 0) => {
    const s = seen()
    const was = has.at
    const f = film()
    const lowest = () => (f.src.includes('/remux?') ? Math.min(has.at, keyframe(f.base)) : has.at)
    const back = Math.min(from, lowest())
    expect(s.time, 'the place shown').toBeGreaterThanOrEqual(Math.floor(back))
    expect(s.time, 'the place shown').toBeLessThanOrEqual(Math.ceil(has.at + played))
    // Another video has the film: it was looked at when it opened behind the picture.
    if (f !== screen) {
      expect(f === another, 'the video on the screen is the one that was behind').toBe(true)
      expect(screen.src, 'the stream of the video that went').toBe('')
      expect(f.opened.length, 'streams opened by the video that came').toBe(1)
      screen = f
      opened = 1
    }
    const b = behind()
    if (b && b !== another) {
      wanted(b)
      const start = b.kind === 'piped' ? b.base : b.currentTime
      expect(start, `a stream opened behind the picture, the place being ${has.at}`).toBeGreaterThanOrEqual(Math.floor(back))
      expect(start, `a stream opened behind the picture, the place being ${has.at}`).toBeLessThanOrEqual(has.at + played + LEAD_SEC * has.speed + 13)
    }
    if (b) another = b
    expect(host.querySelectorAll('video').length, 'videos on the page').toBeLessThanOrEqual(2)
    if (f.opened.length > opened) {
      wanted()
      const start = f.kind === 'piped' ? f.base : f.currentTime
      expect(start, `a stream opened, the place being ${has.at}`).toBeGreaterThanOrEqual(Math.floor(back))
      expect(start, `a stream opened, the place being ${has.at}`).toBeLessThanOrEqual(has.at + played + 1)
      opened = f.opened.length
    }
    has.at = s.time
    from = lowest()
    for (const r of server.saved.slice(saved)) {
      if (r.item !== has.id || r.again) continue // the last one's, as it was left; one kept while the server was away
      expect(r.ms, 'a place saved').toBeGreaterThan(0)
      expect(r.ms / 1000, 'a place saved').toBeLessThanOrEqual(Math.max(was, s.time) + 1)
      expect(r.ms / 1000, 'a place saved').toBeGreaterThanOrEqual(Math.floor(back) - 1)
    }
    saved = server.saved.length
    expect(s.button, 'the button').toBe(has.playing && !s.error ? 'Pause' : 'Play')
    if (s.skip) expect(s.time * 1000, 'the Skip button').toBeLessThan(INTRO.endMs)
    if (s.skip) expect((s.time + 1) * 1000, 'the Skip button').toBeGreaterThan(INTRO.startMs)
    if (!f.paused && f.readyState >= 3) expect(f.rate, 'the speed').toBe(has.speed)
    if (s.error) expect(s.spinner, 'the spinner under an error').toBe(false)
  }
  const go = async (what: string, does: () => unknown, played = 0) => {
    said.push(what)
    await act(async () => { await does() })
    await settle()
    check(played)
  }

  /** Time passes for the film (and for the stream behind it: they change places in between). */
  const passes = async (sec: number) => {
    for (; sec > 1e-9 && behind(); sec -= 0.25) {
      act(() => {
        const b = behind()
        film().pass(0.25)
        b?.pass(0.25)
      })
      await wait(250)
    }
    if (sec <= 1e-9) return
    act(() => film().pass(sec))
    await wait(sec * 1000)
  }
  const pressKey = (k: string, by: number) =>
    go(k, () => {
      key(k)
      from = has.at = Math.max(0, Math.min(DURATION, has.at + by))
    })
  const isOffered = async (quality: string) => {
    await press(host.querySelector('[aria-label="Settings"]'))
    const is = [...host.querySelectorAll('.panel__row')].some((b) => b.textContent?.includes(quality))
    await press(host.querySelector('[aria-label="Settings"]'))
    return is
  }
  const steps: [number, () => Promise<unknown>][] = [
    [5, () => pressKey('ArrowRight', 10)],
    [3, () => pressKey('ArrowLeft', -10)],
    [2, () => {
      const to = d.upTo(1000) + 0.5 // (a place between two seconds: a fraction of the bar is not exact)
      return go(`bar ${to}`, () => {
        const bar = host.querySelector('.seek') as HTMLElement
        bar.getBoundingClientRect = () => ({ left: 0, width: DURATION }) as DOMRect
        from = has.at = to
        for (const what of ['pointerdown', 'pointerup']) act(() => { bar.dispatchEvent(new MouseEvent(what, { bubbles: true, clientX: to })) })
      })
    }],
    [4, () => {
      const q = d.of(['Original', '1080p light', '720p', '480p'])
      return go(`quality ${q}`, async () => {
        // (A file that turned out not to open is offered as a conversion at full size instead.)
        const whole = unopened && q === 'Original' ? '1080p' : q
        const offered = whole === '1080p' && !(await isOffered('Original')) ? whole : q
        has.quality = q === 'Original' ? 'original' : offered
        await pick('Settings', offered)
      })
    }],
    [2, () => {
      const [name, index] = d.of([['Japanese', 1], ['English', 2]] as const)
      return go(`sound ${name}`, () => {
        has.audio = index
        return pick('Audio and subtitles', name)
      })
    }],
    [1, () => {
      const speed = d.of([1, 1.5, 2])
      return go(`speed ${speed}`, () => {
        has.speed = speed
        return pick('Playback speed', `${speed}x`)
      })
    }],
    // (Nobody presses it twice in a millisecond: what the browser says of the last press comes first.)
    [3, async () => {
      await go('all events', () => say())
      await go('space', () => {
        // (A file that is gone is not tried again: Play has nothing to do.)
        if (!seen().error) has.playing = !has.playing
        else if (host.querySelector('.player__error button')) has.playing = true
        key(' ')
      })
    }],
    [1, () => {
      Object.assign(has, { id: 'abcdefgh'[++item % 8], at: d.of([0, 0, 120, 205, 640]), codec: d.of(['aac', 'ac3']), playing: true, audio: 1 })
      unopened = false
      from = has.at
      return go(`next ${has.id} at ${has.at} (${has.codec})`, () => turnTo(nextEpisode()))
    }],
    [6, () => {
      const n = 1 + d.upTo(4)
      return go(`${n} events`, () => say(n))
    }],
    [6, () => go('all events', () => say())],
    [5, () => go('answers', () => answer())],
    [6, () => go('header', () => (server.up ? film().header(DURATION) : undefined))],
    [6, () => {
      const sec = d.of([1, 5, 30, 60])
      return go(`data ${sec}`, () => (server.up ? film().data(sec) : undefined))
    }],
    [2, () => go('trickle', () => (server.up ? film().trickle() : undefined))],
    [6, () => {
      const sec = 1 + d.upTo(8)
      return go(`play ${sec}`, () => passes(sec), sec * has.speed)
    }],
    [3, () => go('behind: header', () => (server.up ? behind()?.header(DURATION) : undefined))],
    [3, () => {
      const sec = d.of([1, 5, 30, 60])
      return go(`behind: data ${sec}`, () => (server.up ? behind()?.data(sec) : undefined))
    }],
    [1, () => go('behind: cut', () => {
      const b = behind()
      unopened ||= !!b && b.readyState === 0 && !b.src.includes('/transcode?')
      act(() => b?.cut())
    })],
    [3, () => {
      const sec = 1 + d.upTo(20)
      return go(`wait ${sec}`, async () => {
        await say()
        await wait(sec * 1000)
      })
    }],
    [1, () => go('cut', () => {
      fails()
      act(() => film().cut())
    })],
    [1, () => go('drops', () => {
      fails()
      act(() => film().fail(film().readyState ? 2 : 4))
    })],
    [1, () => {
      const status = d.of([401, 503])
      return go(`refused ${status}`, async () => {
        fails()
        server.status = status
        act(() => film().fail(4))
        await say()
        server.status = 200
      })
    }],
    [1, () => {
      // Its file is gone, and the library has another one now or some looks later.
      let looks = d.upTo(3)
      return go(`another file after ${looks} looks`, async () => {
        fails()
        const { id } = has
        page.onOtherFile = async () => {
          if (looks-- > 0 || has.id !== id) return false
          const it = nextEpisode()
          it.mediaSources![0].id += `-${++files}`
          it.userData!.audioIndex = has.audio
          unopened = false
          gives(it)
          return true
        }
        server.status = 404
        server.code = 'file_gone'
        act(() => film().fail(4))
        await say()
        server.status = 200
        server.code = ''
      })
    }],
    [1, () => go('server away', () => { server.up = false })],
    [2, () => go('server back', async () => {
      server.up = true
      await act(async () => { await connection.check() })
    })],
    [1, () => go('server slow', () => { server.quick = false })],
    [1, () => go('server quick', () => { server.quick = true })],
  ]
  const weight = steps.reduce((a, [w]) => a + w, 0)

  try {
    check()
    for (let i = 0; i < STEPS && has.at < DURATION - 100; i++) {
      let at = d.next() * weight
      await steps.find(([w]) => (at -= w) < 0)![1]()
    }
    said.push('the link is good from here on')
    server.up = true
    server.quick = true
    server.status = 200
    for (let i = 0; i < 12; i++) {
      await answer()
      await act(async () => { await connection.check() })
      await say()
      film().header(DURATION)
      await say()
      film().data(30)
      behind()?.header(DURATION)
      await say()
      behind()?.data(30)
      await say()
      check(3)
      if (behind()) {
        await passes(3)
        check(3 * has.speed + 1)
      }
      if (seen().error) {
        const again = host.querySelector('.player__error button')
        if (again) {
          said.push('Try again')
          has.playing = true
          await press(again)
        } else await pressKey('ArrowLeft', -10) // (its file is there again)
      }
      await wait(3000)
      check(3)
    }
    const s = seen()
    expect(s, 'in the end').toMatchObject({ spinner: false, error: null, notes: '', button: has.playing ? 'Pause' : 'Play' })
    // (Paused before the film was where the new quality begins, it changes once it plays on.)
    if (has.playing) expect(behind(), 'in the end, a stream behind the picture').toBeNull()
    expect(film().paused, 'in the end, paused').toBe(!has.playing)
    expect(film().readyState, 'in the end, a picture').toBeGreaterThanOrEqual(2)
    expect(Math.abs(really() - s.time), `in the end, at ${really()} where ${s.time} is shown`).toBeLessThanOrEqual(film().src.includes('/remux?') ? 10 : 1)
    expect(subs.offset, 'in the end, where the subtitles take the stream to begin').toBeCloseTo(really() - film().t)
    wanted(behind() ?? film())
    leave()
    const last = server.saved.filter((r) => r.item === has.id).at(-1)
    // (Where a remux begins may be told late: said at the next time update, and saved.)
    if (last && s.time > 0) expect(Math.abs(last.ms / 1000 - s.time), `in the end, saved at ${last.ms / 1000} where ${s.time} is shown`).toBeLessThanOrEqual(film().src.includes('/remux?') ? 10 : 1)
  } catch (e) {
    const why = (e as Error).message.split('\n')[0]
    throw new Error(`seed ${seed} (${FakeVideo.browser}): ${why}\n  ${JSON.stringify(seen())}\n  ${film().src} at ${film().t}, ready ${film().readyState}\n  ${said.join(' | ')}`)
  }
}

beforeEach(begin)
afterEach(end)

it(`holds the viewer's place, wish and picture through ${SEED ? 'the steps of seed ' + SEED : RUNS + ' random evenings'}`, async () => {
  const seeds = SEED ? [Number(SEED)] : Array.from({ length: RUNS }, (_, i) => i + 1)
  const failed: string[] = []
  for (const seed of seeds) {
    await run(seed).catch((e: Error) => failed.push(e.message))
    await end()
    begin()
  }
  // The shortest first: the easiest to follow.
  failed.sort((x, y) => x.length - y.length)
  if (failed.length) throw new Error(`${failed.length} of ${seeds.length} failed\n${failed.slice(0, 5).join('\n')}`)
}, 30_000 + RUNS * 500)
