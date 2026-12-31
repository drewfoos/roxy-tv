// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

// Auto (autoQuality.ts) in the player: a line that carries so much, and a film on it. What is
// opened, what is seen of it, and what the next film begins with. The browser and the server
// are stand-ins (playerWorld.tsx); the line is `over`, below.
const where = vi.hoisted(() => ({ home: true, plays: true }))
vi.mock('../api/client', async () => (await import('./fakeServer')).client)
vi.mock('./subtitles', async () => (await import('./fakeServer')).subtitles)
vi.mock('./canPlay', () => ({ canPlayVideo: async () => where.plays }))
vi.mock('./autoQuality', async (real) => ({ ...(await real<typeof import('./autoQuality')>()), atHome: () => where.home }))

import { act } from 'react'
import { CHROME_TELLS_SEC, FakeVideo } from './fakeVideo'
import { prefs } from '../api/prefs'
import { Player } from './Player'
import { DURATION, server } from './fakeServer'
import { begin, behind, end, episode, film, host, key, open, pick, press, really, say, seen, settle, turnTo, wait } from './playerWorld'

beforeEach(() => {
  begin()
  where.home = where.plays = true
  prefs.set({ quality: 'auto' })
})
afterEach(end)

const FILE = 6500
/** What a stream takes of the line, by what the server was asked for. */
const takes = (src: string) => (/transcode/.test(src) ? (src.includes('light=true') ? { 1080: 2000, 720: 1200, 480: 600 }[Number(/height=(\d+)/.exec(src)![1])]! : 8256) : FILE)
/** The server makes a conversion so many times faster than it plays. */
const MADE_AT = 4
/**
 * How far ahead a browser reads (measured in Chrome 159 and Firefox 157, 2026-12-26). Chrome:
 * fifteen seconds of a file; of a conversion some megabytes while it plays, and 2.4 s of one
 * that does not play yet. Then it stops, until a good part of that has played.
 */
const wants = (v: FakeVideo) => (FakeVideo.browser === 'firefox' ? 40 : v.kind === 'file' ? 15 : v.paused ? CHROME_TELLS_SEC : CHROME_TELLS_SEC + 16_000 / takes(v.src))

const seenAll = { spinner: 0, notes: new Set<string>(), jumps: 0 }
/** The film goes on for [sec] on a line that carries [kbps]; each half second everything that opens gets its share. */
const over = async (kbps: number, sec: number) => {
  for (let s = 0; s < sec; s += 0.5) {
    const open = [film(), behind()].filter((v): v is FakeVideo => !!v && v.src !== '')
    for (const v of open) v.reads = v.readyState < 1 || v.loaded - v.t < wants(v) * (v.reads ? 1 : 0.7) - 1e-6
    const reads = open.filter((v) => v.reads)
    const at = seen().time
    for (const v of reads) {
      if (kbps <= 0) break
      if (v.readyState === 0) {
        act(() => v.header(DURATION))
        continue
      }
      const pace = Math.min(/transcode/.test(v.src) ? MADE_AT : 1000, kbps / reads.length / takes(v.src))
      act(() => v.data(Math.min(wants(v), Math.max(0, v.loaded - v.t) + pace * 0.5)))
      if (v.loaded - v.t >= wants(v) - 1e-6) v.reads = false
    }
    await say()
    act(() => {
      film().pass(0.5)
      behind()?.pass(0.5)
    })
    await wait(500)
    const now = seen()
    if (now.spinner) seenAll.spinner++
    if (now.notes) seenAll.notes.add(now.notes)
    if (Math.abs(now.time - at) > 1) seenAll.jumps++ // (whole seconds, as the viewer sees them)
  }
}
/** Nothing comes any more, until the film stands, and for [sec] after that. */
const dead = async (sec: number) => {
  for (let s = 0; s < 120 && film().readyState > 2; s++) await over(0, 0.5)
  await over(0, sec)
}
/** An episode that has begun on such a line. */
const watch = async (kbps: number, sec: number, o: Parameters<typeof episode>[1] = {}) => {
  await open(Player, episode('a', { at: 200, kbps: FILE, ...o }))
  await over(kbps, 3)
  Object.assign(seenAll, { spinner: 0, notes: new Set<string>(), jumps: 0 })
  await over(kbps, sec - 3)
}
const plays = () => (/transcode/.test(film().src) ? `${/height=(\d+)/.exec(film().src)![1]}${film().src.includes('light=true') ? ' light' : ''}` : 'the file')
const slowSaid = () => [...seenAll.notes].filter((n) => /slow/i.test(n)).join()
const menu = async () => {
  await press(host.querySelector('[aria-label="Settings"]'))
  const on = host.querySelector('.panel__list .panel__row--on')?.textContent
  await press(host.querySelector('[aria-label="Settings"]'))
  return on
}

describe.each(['chrome', 'firefox'] as const)('Auto in %s', (browser) => {
  beforeEach(() => {
    FakeVideo.browser = browser
  })

  it('at home plays the file as it is, and leaves it so', async () => {
    await watch(90_000, 200)
    expect(plays()).toBe('the file')
    expect(film().opened).toHaveLength(1)
    expect(seenAll).toMatchObject({ spinner: 0, jumps: 0 })
    expect(seenAll.notes.size).toBe(0)
    expect(await menu()).toBe('AutoNow 1080p (Original)')
  })

  it('away from home begins with 1080p light, and goes up unseen once the line has room', async () => {
    where.home = false
    await watch(30_000, 12)
    expect(plays()).toBe('1080 light')
    expect(await menu()).toBe('AutoNow 1080p light')
    await over(30_000, 30)
    expect(plays()).toBe('the file')
    expect(await menu()).toBe('AutoNow 1080p (Original)')
    expect(seenAll).toMatchObject({ spinner: 0, jumps: 0 })
    expect([...seenAll.notes]).toEqual([])
    // The next one begins with it.
    await turnTo(episode('b', { kbps: FILE }))
    expect(plays()).toBe('the file')
  })

  it('on a line without room for the file stays where it is', async () => {
    where.home = false
    await watch(3_500, 300)
    expect(plays()).toBe('1080 light')
    expect(film().opened).toHaveLength(1)
    expect(seenAll).toMatchObject({ spinner: 0, jumps: 0 })
  })

  // The server makes a conversion only so fast: that the line carries four times what it takes
  // does not say that it carries the file. Trying says it.
  it('lets go of what does not come in fast enough, and nobody has seen anything', async () => {
    where.home = false
    let tried = 0
    await watch(7_000, 19)
    for (let s = 0; s < 30 && !behind(); s++) await over(7_000, 1)
    expect(behind()?.src).toContain('/v1/stream/')
    for (let s = 0; s < 400; s += 5) {
      const was = !!behind()
      await over(7_000, 5)
      if (!was && behind()) tried++
    }
    expect(tried, 'once an episode').toBe(0)
    expect(behind()).toBeNull()
    expect(plays()).toBe('1080 light')
    expect(film().opened).toHaveLength(1)
    expect(seenAll).toMatchObject({ spinner: 0, jumps: 0 })
    expect([...seenAll.notes]).toEqual([])
    // And the next episode knows.
    await turnTo(episode('b', { kbps: FILE }))
    expect(plays()).toBe('1080 light')
  })

  it('goes down to what the line carries when it slows, says so, and comes back', async () => {
    await watch(30_000, 20)
    expect(plays()).toBe('the file')
    await over(1_500, 60)
    expect(plays()).toBe('720 light')
    expect([...seenAll.notes].join()).toBe('Slow connection: playing at 720p')
    expect(await menu()).toBe('AutoNow 720p')
    Object.assign(seenAll, { spinner: 0, notes: new Set<string>(), jumps: 0 })
    await over(30_000, 40)
    expect(plays(), 'not at once').toBe('720 light')
    await over(30_000, 280)
    expect(plays()).toBe('the file')
    expect(seenAll).toMatchObject({ spinner: 0, jumps: 0 })
  })

  // Real Chrome, 30 then 1.5 Mbit/s: opened three seconds ahead, as on the fast line of before,
  // the lighter stream was not there in time, and the film stood for two (2026-12-26).
  it('gives the lighter stream as long as the film lasts', async () => {
    await watch(30_000, 20)
    for (let s = 0; s < 120 && !behind(); s++) await over(1_500, 0.5)
    const lead = Number(/start=([\d.]+)/.exec(behind()!.src)![1]) - really()
    // (The Chrome of these tests has no more than four seconds left by then.)
    if (browser === 'firefox') expect(lead).toBeGreaterThan(4)
    // With what comes in of the old one meanwhile (half a second short of it, real Chrome stood for one to two seconds).
    const { t, loaded } = film()
    expect(lead).toBeGreaterThan(Math.min(8, loaded - t) - 0.5)
    expect(lead).toBeLessThan((loaded - t) * 1.2)
    await over(1_500, 20)
    expect(plays()).toBe('720 light')
    expect(seenAll).toMatchObject({ spinner: 0, jumps: 0 })
  })

  it('goes down where nothing comes at all often enough', async () => {
    await watch(30_000, 20)
    await dead(4)
    await over(30_000, 40)
    expect(plays(), 'once is no slow line').toBe('the file')
    await dead(4)
    await over(30_000, 6)
    expect(plays()).toBe('1080 light')
    expect([...seenAll.notes].join()).toBe('Slow connection: playing at 1080p light')
  })

  it('sees that the film stands though the browser says it has enough (Firefox)', async () => {
    await watch(30_000, 20)
    for (const quality of ['the file', '1080 light']) {
      film().gathers = true
      await over(30_000, 3)
      film().gathers = false
      await over(30_000, 15)
      expect(plays()).toBe(quality)
    }
  })

  it('does not take the moment after a pause for one', async () => {
    await watch(30_000, 20)
    for (let i = 0; i < 4; i++) {
      key(' ')
      await over(30_000, 6)
      key(' ')
      await say()
      await wait(500)
      await over(30_000, 6)
    }
    expect(plays()).toBe('the file')
    expect(film().opened).toHaveLength(1)
  })

  // (Another sound is another stream: the server makes it first, and that can take longer than the quiet after it.)
  it('does not take another sound for a slow line', async () => {
    await watch(90_000, 20)
    for (let i = 0; i < 6; i++) {
      await pick('Audio and subtitles', i % 2 ? 'Japanese' : 'English')
      await over(90_000, 0.5)
      await over(0, 7)
      await over(90_000, 12)
      expect(plays(), `the sound, ${i + 1} times`).toBe('the file')
    }
    expect(film().opened.length, 'each was opened').toBeGreaterThan(5)
    expect(slowSaid()).toBe('')
    // Where the film played and then stood, it is.
    for (let i = 0; i < 2; i++) {
      await dead(2)
      await over(90_000, 12)
    }
    expect(slowSaid()).toContain('Slow connection')
  })

  // (A stream that brings nothing for long is opened again: that is the line's doing as well.)
  it('counts the times it was opened anew for want of data', async () => {
    where.home = false
    await watch(3_500, 20)
    expect(plays()).toBe('1080 light')
    await dead(20)
    await over(3_500, 30)
    expect(film().opened.length, 'opened again, from where it was').toBeGreaterThan(1)
    expect(plays()).toBe('1080 light')
    await dead(4)
    await over(3_500, 14)
    expect(plays()).toBe('720 light')
    expect([...seenAll.notes].join()).toBe('Slow connection: playing at 720p')
  })

  it('is over with a pick by hand, and had again from the menu', async () => {
    where.home = false
    await watch(30_000, 8)
    await pick('Settings', '720p')
    await over(30_000, 200)
    expect(plays()).toBe('720 light')
    expect(await menu()).toMatch(/^720p/)
    await over(300, 60)
    expect(plays(), 'and nothing steps down after it').toBe('720 light')
    await over(30_000, 20)
    await pick('Settings', 'Auto')
    await over(30_000, 260)
    expect(plays()).toBe('the file')
    expect(await menu()).toBe('AutoNow 1080p (Original)')
  })

  it('picked where nothing is known of the line, leaves what plays', async () => {
    where.home = false
    prefs.set({ quality: 'original' })
    await open(Player, episode('a', { at: 200, kbps: FILE }))
    await say()
    act(() => film().header(DURATION))
    await say()
    act(() => film().data(8))
    await say()
    localStorage.removeItem('roxy.line')
    await pick('Settings', 'Auto')
    expect(plays()).toBe('the file')
    expect(film().opened).toHaveLength(1)
    expect(behind()).toBeNull()
  })

  it('a seek while something is tried goes on with what plays', async () => {
    where.home = false
    await watch(30_000, 5)
    for (let s = 0; s < 60 && !behind(); s++) await over(30_000, 0.5)
    expect(behind()?.src).toContain('/v1/stream/')
    key('ArrowRight')
    await settle()
    expect(behind()).toBeNull()
    expect(plays()).toBe('1080 light')
    await over(30_000, 100)
    expect(plays(), 'and it is tried again').toBe('the file')
  })

  it('gives up what it tries when the film itself runs short', async () => {
    where.home = false
    await watch(30_000, 5)
    for (let s = 0; s < 60 && !behind(); s++) await over(30_000, 0.5)
    for (let s = 0; s < 60 && behind(); s++) await over(300, 0.5)
    expect(behind()).toBeNull()
    expect(film().loaded - film().t, 'while there is still some of it').toBeGreaterThan(1)
    expect(film().readyState).toBe(4)
    expect(film().opened).toHaveLength(1)
    expect(film().src).toContain('light=true')
  })

  // What plays was read from a line that was fast then. What was tried since shows what it
  // carries now: that, and what the film took beside it.
  it('begins the next one with what was seen of the line when it was tried', async () => {
    where.home = false
    await open(Player, episode('a', { at: 200, kbps: 5_500 }))
    await over(8_000, 13)
    for (let s = 0; s < 60 && !behind(); s++) await over(4_000, 0.5)
    expect(behind()?.src).toContain('/v1/stream/')
    for (let s = 0; s < 60 && behind(); s++) await over(4_000, 0.5)
    expect(plays()).toBe('1080 light')
    const kept = (JSON.parse(localStorage.getItem('roxy.line')!) as { kbps: number }).kbps
    expect(kept).toBeGreaterThan(3_000)
    expect(kept).toBeLessThan(4_600)
    await turnTo(episode('b', { kbps: 5_500 }))
    expect(plays()).toBe('1080 light')
  })

  // What the stream on the screen came in with before that says nothing of the line now. (Seen
  // in Firefox: a minute after the try the fast start was written down again, as the newest.)
  it('does not go back to what the line carried before it was seen to be slow', async () => {
    where.home = false
    await open(Player, episode('a', { at: 200, kbps: FILE }))
    await over(30_000, 8)
    for (let s = 0; s < 60 && !behind(); s++) await over(2_500, 0.5)
    expect(behind()?.src).toContain('/v1/stream/')
    for (let s = 0; s < 60 && behind(); s++) await over(2_500, 0.5)
    const kept = () => (JSON.parse(localStorage.getItem('roxy.line')!) as { kbps: number }).kbps
    expect(kept()).toBeLessThan(3_500)
    await over(2_500, 150)
    expect(plays()).toBe('1080 light')
    expect(kept()).toBeLessThan(3_500)
    // And a line that gets better is seen to, though it is not what it was at first. (Chrome
    // fetches a conversion in bits too short to tell.)
    await over(6_000, 60)
    if (browser === 'firefox') expect(kept()).toBeGreaterThan(5_000)
  })

  it('sees a line get better that was too slow for what was picked', async () => {
    where.home = false
    prefs.set({ quality: 'original' })
    await watch(30_000, 20)
    const kept = () => (JSON.parse(localStorage.getItem('roxy.line')!) as { kbps: number; short: boolean })
    await over(3_000, 60)
    expect(kept()).toMatchObject({ short: true })
    expect(kept().kbps).toBeLessThan(4_000)
    await over(12_000, 60)
    expect(kept()).toMatchObject({ short: false })
    expect(kept().kbps).toBeGreaterThan(9_000)
    expect(kept().kbps).toBeLessThan(20_000)
  })

  it('says the same of its way down when the film runs dry before it is there', async () => {
    await watch(30_000, 20)
    for (let s = 0; s < 60 && !behind(); s++) await over(300, 0.5)
    expect(behind()?.src).toContain('light=true')
    await dead(8)
    await over(2_000, 20)
    expect(plays()).toMatch(/light/)
    expect([...seenAll.notes].join()).toMatch(/^Slow connection: playing at [^,]*$/)
  })

  // Read ahead behind the picture, the other stream comes in as fast as it plays from then on.
  it('knows the line from how the last quality came in, whoever picked it', async () => {
    where.home = false
    await watch(30_000, 8)
    await pick('Settings', '720p')
    await over(30_000, 30)
    await pick('Settings', 'Auto')
    await over(30_000, 110)
    expect(plays()).toBe('the file')
  })

  it('counts the stand-in of a file this browser cannot play as what is best', async () => {
    where.plays = false
    await watch(90_000, 10)
    expect(plays()).toBe('1080')
    expect(await menu()).toBe('AutoNow 1080p')
    await over(3_000, 90)
    expect(plays()).toBe('1080 light')
  })

  it('goes on as a conversion where the file fails in the browser', async () => {
    await watch(90_000, 10)
    act(() => film().fail(3))
    await say()
    await over(90_000, 5)
    expect(plays()).toBe('1080')
    expect(await menu()).toBe('AutoNow 1080p')
  })

  it('what was seen of the line is kept whatever was chosen', async () => {
    where.home = false
    prefs.set({ quality: 'original' })
    await watch(30_000, 20)
    prefs.set({ quality: 'auto' })
    await end()
    const kept = JSON.parse(localStorage.getItem('roxy.line')!) as { kbps: number }
    expect(kept.kbps).toBeGreaterThan(20_000)
    begin()
  })

  it('the server busy with others: what is tried is let go, the film plays on', async () => {
    where.home = false
    await watch(30_000, 5)
    for (let s = 0; s < 60 && !behind(); s++) await over(30_000, 0.5)
    server.status = 503
    act(() => behind()!.fail(4))
    await say()
    server.status = 200
    await over(30_000, 100)
    expect(plays()).toBe('1080 light')
    expect(film().opened).toHaveLength(1)
    expect(seen()).toMatchObject({ error: null, spinner: false, notes: '' })
  })

  // Lines and viewers by chance: whatever the line did, the film is where the viewer left it,
  // nothing is said but that it went down, and a line that is good again is made use of.
  const WALKS = Number(process.env.ROXY_AUTO_WALKS ?? 12)
  for (let seed = 1; seed <= WALKS; seed++) {
    it(`any line, any viewer (${seed})`, async () => {
      let x = seed * 2654435761
      const by = (n: number) => {
        x = (Math.imul(x ^ (x >>> 15), 2246822519) + 0x9e3779b9) >>> 0
        return Math.floor((x / 2 ** 32) * n)
      }
      where.home = by(2) === 0
      where.plays = by(4) !== 0
      const lines = [0, 300, 900, 1_500, 2_500, 4_000, 8_000, 12_000, 30_000, 90_000]
      await watch(lines[2 + by(8)], 12)
      const told: string[] = []
      for (let step = 0; step < 14 && really() < DURATION - 260; step++) {
        const kbps = lines[by(lines.length)]
        const what = by(6)
        // (After "Could not play": the same key tries again.)
        const paused = what === 0 && !seen().error && !host.querySelector('.player__error')
        told.push(`${kbps} ${paused ? 'paused ' : what === 1 ? 'back ' : ''}(${plays()})`)
        if (paused) key(' ')
        if (what === 1) key('ArrowLeft')
        await settle()
        seenAll.jumps = 0
        await over(kbps, 5 + by(40))
        expect(seenAll.jumps, told.join(', ')).toBe(0)
        if (paused) {
          expect(seen().button, told.join(', ')).toBe('Play')
          key(' ')
          await settle()
        }
      }
      if (seen().error) key(' ')
      await settle()
      expect([...seenAll.notes].filter((n) => !n.startsWith('Slow connection: playing at ')), told.join(', ')).toEqual([])
      await over(90_000, 20)
      expect(seen(), told.join(', ')).toMatchObject({ spinner: false, error: null })
      const from = really()
      await over(90_000, 20)
      expect(really() - from, told.join(', ')).toBeGreaterThan(18)
      expect(film().paused).toBe(false)
    })
  }
})
