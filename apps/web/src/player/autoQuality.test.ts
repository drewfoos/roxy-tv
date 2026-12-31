import { describe, expect, it } from 'vitest'
import { atHome, AutoUp, carried, choices, firstChoice, Pace, SlowLink, stepDown, stillKnown, Trial, type Choice } from './autoQuality'

// Auto: what a film begins with, when it goes down and when it is worth trying to go up. The
// app's rules are the same, and so are its tests (AutoQualityTest.kt): change both.

const name = (c: Choice | null) => (!c ? 'none' : c.conversion ? `${c.conversion.id} at ${c.kbps}` : 'the file')
const HD = choices(true, 1080, 6500)
const UHD = choices(true, 2160, 60_000)
const SMALL = choices(true, 1080, 2200)
const NO_SIZE = choices(true, 1080, 0)

describe('what a film begins with', () => {
  const first = (all: Choice[], line: number | null, home = false) => name(firstChoice(all, line === null ? null : { kbps: line, sure: true }, home))

  it('is the file itself at home, whatever its size', () => {
    expect(first(HD, null, true)).toBe('the file')
    expect(first(UHD, null, true)).toBe('the file')
    expect(first(NO_SIZE, null, true)).toBe('the file')
  })
  it('is 1080p light elsewhere while nothing is known of the line', () => {
    expect(first(HD, null)).toBe('1080-light at 2000')
    expect(first(UHD, null)).toBe('1080-light at 2000')
    expect(first(NO_SIZE, null)).toBe('1080-light at 2000')
    expect(first(choices(true, 480, 3000), null)).toBe('480 at 600')
    expect(first(SMALL, null), 'a file that takes little more plays as it is').toBe('the file')
    expect(firstChoice(HD, null, false).guess).toBe(true)
    expect(firstChoice(SMALL, null, false).guess).toBe(true)
    expect(firstChoice(HD, null, true).guess).toBe(false)
    expect(firstChoice(HD, { kbps: 3000, sure: true }, false).guess).toBe(false)
  })
  it('is the best that three quarters of the line has room for', () => {
    expect(first(HD, 8700)).toBe('the file')
    expect(first(HD, 8600)).toBe('1080-light at 2000')
    expect(first(HD, 2700)).toBe('1080-light at 2000')
    expect(first(HD, 2000), 'a light one at a little less').toBe('1080-light at 1500')
    expect(first(HD, 1700)).toBe('720 at 1200')
    expect(first(HD, 700)).toBe('480 at 520')
    expect(first(HD, 100), 'the lightest where nothing fits').toBe('480 at 600')
    expect(first(UHD, 90_000)).toBe('the file')
    expect(first(UHD, 30_000)).toBe('1440 at 16256')
    expect(first(UHD, 12_000)).toBe('1080 at 8256')
  })
  it('goes by a line at home that could not keep up as well', () => {
    expect(first(UHD, 30_000, true)).toBe('1440 at 16256')
    expect(first(NO_SIZE, 30_000, true)).toBe('the file')
    expect(first(NO_SIZE, 30_000)).toBe('1080-light at 2000')
  })
  // (720p that played well says that the line carries 1.6 Mbit/s, not that it carries no more.)
  it('is no less for a line that carried so much at least than for one nothing is known of', () => {
    const least = (all: Choice[], line: number, home = false) => {
      const c = firstChoice(all, { kbps: line, sure: false }, home)
      return `${name(c)}${c.guess ? ', a guess' : ''}`
    }
    expect(least(HD, 1600)).toBe('1080-light at 2000, a guess')
    expect(least(HD, 8600)).toBe('1080-light at 2000, a guess')
    expect(least(HD, 8700)).toBe('the file, a guess')
    expect(least(UHD, 12_000)).toBe('1080 at 8256, a guess')
    expect(least(UHD, 12_000, true), 'at home').toBe('the file')
    expect(least(SMALL, 700)).toBe('the file, a guess')
    expect(least(NO_SIZE, 90_000)).toBe('1080-light at 2000, a guess')
  })
  it('counts the stand-in of a file this browser cannot play as what it takes', () => {
    const all = choices(false, 1080, 6500)
    expect(first(all, null, true)).toBe('original at 8256')
    expect(first(all, 9000)).toBe('1080-light at 2000')
    expect(all.map((c) => c.kbps)).toEqual([8256, 2000, 1200, 600])
  })
})

describe('what is gone down to', () => {
  const down = (all: Choice[], now: number, line: number | null) => name(stepDown(all, now, line))
  it('is the best the line carries', () => {
    expect(down(HD, 6500, 3000)).toBe('1080-light at 2000')
    expect(down(HD, 6500, 1700)).toBe('1080-light at 1530')
    expect(down(HD, 6500, 1400)).toBe('720 at 1200')
    expect(down(UHD, 60_000, 20_000)).toBe('1440 at 16256')
  })
  it('is the next one where the line was not measured, and the lightest where none fits', () => {
    expect(down(HD, 6500, null)).toBe('1080-light at 2000')
    expect(down(HD, 2000, null)).toBe('720 at 1200')
    expect(down(HD, 6500, 200)).toBe('480 at 600')
  })
  it('is nothing where nothing is lighter', () => {
    expect(down(HD, 600, 200)).toBe('none')
    expect(down(HD, 600, null)).toBe('none')
  })
})

describe('when something better is tried', () => {
  /** What is tried after how many seconds of a film that plays well. */
  const watch = (up: AutoUp, all: Choice[], now: number, line: number | null, seconds: number, well: (s: number) => boolean = () => true, from = 0) => {
    for (let s = 0; s <= seconds; s += 0.5) {
      const to = up.look((from + s) * 1000, well(s), false, all, now, line)
      if (to) return `${name(to)} after ${s} s`
    }
    return 'nothing'
  }

  it('a minute without trouble, on a line with half as much again as it takes', () => {
    expect(watch(new AutoUp(false), HD, 2000, 9750, 90)).toBe('the file after 60 s')
    expect(watch(new AutoUp(false), HD, 600, 3100, 90)).toBe('1080-light at 2000 after 60 s')
    expect(watch(new AutoUp(false), HD, 2000, 4900, 90), 'neither enough nor so fast that it cannot be told').toBe('nothing')
  })
  it('sooner where the film began with a guess', () => {
    expect(watch(new AutoUp(true), HD, 2000, 20_000, 90)).toBe('the file after 15 s')
  })
  it('one step up where the stream comes in so fast that the line is not what holds it', () => {
    expect(watch(new AutoUp(false), HD, 2000, 5000, 90)).toBe('the file after 60 s')
    expect(watch(new AutoUp(false), UHD, 600, 1700, 90)).toBe('720 at 1200 after 60 s')
  })
  it('nothing so soon of a line that was not measured, and nothing with nothing better', () => {
    expect(watch(new AutoUp(false), HD, 2000, null, 90)).toBe('nothing')
    expect(watch(new AutoUp(false), HD, 6500, 90_000, 500)).toBe('nothing')
  })
  // With enough read ahead a stream comes in as fast as it plays: a line that got better is not seen.
  it('one step up after three minutes, whatever was seen of the line', () => {
    expect(watch(new AutoUp(false), HD, 1200, 1500, 500)).toBe('1080-light at 2000 after 180 s')
    expect(watch(new AutoUp(false), HD, 2000, null, 500)).toBe('the file after 180 s')
    expect(watch(new AutoUp(false), UHD, 600, 700, 500)).toBe('720 at 1200 after 180 s')
  })
  it('one step up after a guess whatever is seen of the line, and the next as soon', () => {
    expect(watch(new AutoUp(true), HD, 2000, 3500, 90)).toBe('the file after 15 s')
    const up = new AutoUp(true)
    expect(watch(up, UHD, 2000, null, 90)).toBe('1080 at 8256 after 15 s')
    up.began()
    expect(watch(up, UHD, 8256, null, 90, () => true, 15)).toBe('1440 at 16256 after 15 s')
    up.slowed()
    expect(watch(up, UHD, 8256, null, 500, () => true, 30), 'not so soon where it had to go down').toBe('1440 at 16256 after 180 s')
    up.had()
    expect(watch(up, UHD, 16_256, null, 90, () => true, 210)).toBe('the file after 15 s')
    up.had()
    expect(watch(up, UHD, 16_256, null, 90, () => true, 9_000), 'the computer slept').toBe('the file after 13 s')
  })
  it('a file whose size is not known is the last to be tried', () => {
    expect(watch(new AutoUp(false), NO_SIZE, 600, 90_000, 90)).toBe('1080-light at 2000 after 60 s')
    expect(watch(new AutoUp(false), NO_SIZE, 2000, 90_000, 90)).toBe('the file after 60 s')
  })
  it('the time paused does not count, and trouble starts it again', () => {
    expect(watch(new AutoUp(false), HD, 2000, 9750, 170, (s) => s < 30 || s > 100)).toBe('the file after 130.5 s')
    const up = new AutoUp(false)
    expect(watch(up, HD, 2000, 9750, 50)).toBe('nothing')
    up.look(50_500, true, true, HD, 2000, 9750)
    expect(watch(up, HD, 2000, 9750, 90, () => true, 51)).toBe('the file after 59.5 s')
  })
  it('not again once one was tried in vain, and a minute after it went down', () => {
    const up = new AutoUp(true)
    expect(watch(up, UHD, 2000, 13_000, 20)).toBe('1080 at 8256 after 15 s')
    up.slowed()
    expect(watch(up, UHD, 8256, 90_000, 90, () => true, 15)).toBe('the file after 60 s')
    up.failed()
    expect(watch(up, UHD, 8256, 90_000, 500, () => true, 80)).toBe('nothing')
  })
  it('it is gone over to only where it came in a third faster than it plays', () => {
    const comes = (pace: number, sec: number) => {
      const t = new Trial()
      // (A little of it at the first look, and nothing more once 20 s are here.)
      for (let ms = 0; ms <= sec * 1000; ms += 100) t.look(5000 + ms, Math.min(20, 0.1 + (ms / 1000) * pace))
      return t
    }
    expect(comes(1.4, 8).fastEnough).toBe(true)
    expect(comes(1.2, 8).fastEnough).toBe(false)
    expect(comes(3, 60).fastEnough, 'and then waited').toBe(true)
    expect(comes(3, 60).pace).toBeCloseTo(3, 1)
    expect(comes(1.4, 1).fastEnough, 'too little of it to say').toBe(false)
    expect(comes(1.4, 1).tells).toBe(false)
    expect(new Trial().fastEnough).toBe(false)
    expect(new Trial().pace).toBeNull()
  })
  it('is measured from the look before the first of it, and by little where the browser wants no more', () => {
    const t = new Trial()
    for (const ms of [0, 500, 1000]) t.look(ms, 0)
    t.look(1500, 1)
    t.look(2000, 2.4)
    expect(t.pace).toBeCloseTo(2.4)
    expect(t.fastEnough, 'more may be on its way').toBe(false)
    t.look(2500, 2.4, true)
    expect(t.pace).toBeCloseTo(2.4)
    expect(t.fastEnough).toBe(true)
    const none = new Trial()
    none.look(0, 0, true)
    none.look(500, 1, true)
    expect(none.fastEnough, 'the header alone').toBe(false)
  })
})

describe('what is kept of the line', () => {
  const DAY = 24 * 3600_000
  it('for a day', () => {
    const was = { kbps: 3000, at: 1000, short: true }
    expect(stillKnown(was, 1000 + DAY - 1)).toEqual({ kbps: 3000, sure: true })
    expect(stillKnown(was, 1000 + DAY)).toBeNull()
    expect(stillKnown(was, 500), 'a clock put back').toBeNull()
    expect(stillKnown(null, 500)).toBeNull()
  })
  it('the most it was seen to carry, until it could not keep up', () => {
    const a = carried(null, 6000, false, 0)
    expect(carried(a, 4000, false, 10)).toEqual({ kbps: 6000, at: 10, short: false })
    expect(carried(a, 9000, false, 10)).toEqual({ kbps: 9000, at: 10, short: false })
    const low = carried(a, 2500, true, 10)
    expect(low).toEqual({ kbps: 2500, at: 10, short: true })
    expect(carried(low, 1500, false, 20), 'less was asked of it since').toEqual({ kbps: 2500, at: 20, short: true })
    expect(carried(low, 4000, false, 20), 'it got better').toEqual({ kbps: 4000, at: 20, short: false })
    expect(carried(a, 4000, false, DAY)).toEqual({ kbps: 4000, at: DAY, short: false })
  })
})

describe('a line too slow for what plays', () => {
  it('is one the film stands on twice in five minutes', () => {
    const l = new SlowLink()
    expect(l.look(0, true, null, 0)).toBe(false)
    expect(l.look(500, true, null, 0), 'the same stall').toBe(false)
    expect(l.look(1000, false, null, 5)).toBe(false)
    expect(l.look(200_000, true, null, 0)).toBe(true)
    l.reset()
    l.look(0, true, null, 0)
    l.look(1000, false, null, 5)
    expect(l.look(301_001, true, null, 0)).toBe(false)
  })
  // After a seek or another sound the film waits for what is read anew: longer than the quiet after it on some lines.
  it('is not one it waits on since a moment that says nothing of the line', () => {
    const l = new SlowLink()
    const looks = (from: number, sec: number, stands: boolean) => {
      let slow = false
      for (let s = 0; s < sec; s += 0.5) slow = l.look(from + s * 1000, stands, null, stands ? 0 : 12) || slow
      return slow
    }
    for (let n = 0; n < 5; n++) {
      for (let s = 0; s < 5; s += 0.5) l.notLooking(s >= 0.5)
      expect(looks(n * 20_000 + 5_000, 2, true), `the ${n}. time`).toBe(false)
      expect(looks(n * 20_000 + 7_000, 8, false)).toBe(false)
    }
    // One that begins while the film plays is.
    expect(looks(100_000, 2, true)).toBe(false)
    expect(looks(102_000, 8, false)).toBe(false)
    expect(looks(110_000, 0.5, true)).toBe(true)
  })
  it('is one that brings less than the film needs, for twenty seconds, five where it is not even half', () => {
    const after = (pace: number, ahead: number) => {
      const l = new SlowLink()
      for (let s = 0; s <= 60; s += 0.5) if (l.look(s * 1000, false, pace, ahead)) return s
      return null
    }
    expect(after(0.8, 6)).toBe(20)
    expect(after(0.4, 6)).toBe(5)
    expect(after(0.95, 6)).toBeNull()
    expect(after(0.4, 15), 'with plenty here').toBeNull()
  })
  // (Chrome tells the last 2.4 s of a conversion alone: it is late to see that they go.)
  it('is one where what is here is gone in three seconds', () => {
    const l = new SlowLink()
    expect(l.look(0, false, 1, 2.4, 1)).toBe(false)
    expect(l.look(500, false, 0.95, 2.1, 0.7), 'seven seconds').toBe(false)
    expect(l.look(1000, false, 0.9, 1.4, 0.95), 'nearly enough comes').toBe(false)
    expect(l.look(1500, false, 0.9, 0.4, null), 'an outage').toBe(false)
    expect(l.look(2000, false, 0.8, 1.4, 0.5)).toBe(true)
  })
})

describe('how fast the film comes in', () => {
  it('is seen while it is read, an outage left out', () => {
    const p = new Pace()
    let t = 0
    let end = 100
    const go = (sec: number, pace: number) => {
      for (let i = 0; i < sec * 2; i++) {
        t += 500
        end += pace / 2
        p.look(t, end)
      }
    }
    p.look(t, end)
    go(1, 3)
    expect(p.now()).toBeNull()
    go(4, 3)
    expect(p.now()).toBeCloseTo(3)
    go(10, 0)
    go(4, 3)
    expect(p.now()).toBeCloseTo(3)
    // Enough of it is here: it is read as fast as it plays, which says nothing of the line.
    go(60, 1)
    expect(p.now()).toBeCloseTo(1)
    expect(p.best).toBeCloseTo(3)
    p.begin()
    expect(p.best).toBeNull()
    // The best is that of its best moments: a slow spell just before says nothing of them.
    p.look(t, end)
    go(20, 0.2)
    go(3, 4)
    expect(p.best).toBeCloseTo(4)
    expect(p.now()).toBeLessThan(2)
    expect(p.lately(3_000)).toBeCloseTo(4)
    go(1, 0)
    expect(p.lately(3_000)).toBeCloseTo(4)
    go(1, 0)
    expect(p.lately(3_000), 'an outage has no pace').toBeNull()
    expect(p.now()).not.toBeNull()
  })
})

it('home is a private address or a name of the house', () => {
  for (const h of ['192.168.1.20', '10.0.0.4', '172.20.1.1', 'localhost', '127.0.0.1', 'roxytv', 'media.local', 'nas.lan', '[fd12::4]', '[fe80::1]']) expect(atHome(h), h).toBe(true)
  for (const h of ['100.70.1.2', 'box.tail0000.ts.net', 'media.example.com', '172.40.1.1', '8.8.8.8', '[2001:db8::1]', '10.example.com', '[fd7a:115c:a1e0::5]']) expect(atHome(h), h).toBe(false)
})
