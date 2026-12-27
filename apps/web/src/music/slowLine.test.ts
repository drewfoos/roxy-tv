import { beforeEach, describe, expect, it } from 'vitest'
import { LINE_LIMIT_MOST_MS, LINE_LIMIT_MS, LineLimit, SongPace, lighterFor, lighterOf } from './slowLine'

// A line too slow for the songs (music audit 2026-12-27, MA-9): the phone's SlowLineTest.kt
// case for case (but for how far back is looked, PACE_WINDOW_MS). Change both.
describe('how fast a song comes', () => {
  let clock: number
  let at: number
  let pace: SongPace
  beforeEach(() => {
    clock = 5_000
    at = 0
    pace = new SongPace(() => clock)
  })
  /** `seconds` go by in which `each` ms of the song come every second. */
  const comes = (each: number, seconds: number, id = 'a', dry = false) => {
    for (let i = 0; i < seconds; i++) {
      clock += 1_000
      at += each
      pace.look(id, at, dry)
    }
  }

  it('is what came of it in the time', () => {
    pace.look('a', 0)
    comes(660, 12)
    expect(pace.part()).toBeCloseTo(0.66, 3)
  })

  it('is told of late, not since the beginning', () => {
    comes(4_000, 30)
    comes(500, 11)
    expect(pace.part()).toBeCloseTo(0.5, 3)
  })

  it('is not told from little', () => {
    expect(pace.part()).toBeNull()
    pace.look('a', 0)
    comes(500, 3)
    expect(pace.part()).toBeNull()
    comes(500, 1)
    expect(pace.part()).toBeCloseTo(0.5, 3)
  })

  it('is none when nothing comes', () => {
    pace.look('a', 0)
    comes(0, 10)
    expect(pace.part()).toBeNull()
  })

  // A line that was gone for ten seconds and is well again.
  it('does not count a wait in which nothing came', () => {
    comes(1_100, 10)
    comes(0, 3)
    expect(pace.part(), 'nothing for a moment').toBeCloseTo(1.1, 3)
    comes(0, 7)
    expect(pace.part(), 'nothing comes now').toBeNull()
    comes(1_500, 5)
    expect(pace.part()).toBeCloseTo(1.5, 3)
    // Two seconds without anything are only a line that brings it in lumps.
    pace.forget()
    at = 0
    pace.look('a', 0)
    for (let i = 0; i < 6; i++) {
      comes(0, 2)
      comes(1_500, 1)
    }
    expect(pace.part()).toBeCloseTo(0.5, 0)
  })

  // The web's own (Chrome 2026-12-27, a line that fell from 20 to 0.2 Mbit/s): the last seconds
  // it had to itself came at the speed they play, and were taken for the line's.
  it('is what comes once it ran dry, where that is far less than before', () => {
    pace.look('a', 0)
    comes(1_000, 4)
    comes(100, 1)
    comes(60, 1, 'a', true)
    expect(pace.part(), 'what the browser had is in it').toBeGreaterThan(0.6)
    expect(pace.partDry(), 'too early to say').toBeNull()
    comes(60, 3, 'a', true)
    expect(pace.partDry()).toBeNull()
    comes(60, 1, 'a', true)
    expect(pace.partDry()).toBeCloseTo(0.06, 3)
    // One that comes as it did all along is told at once.
    pace.forget()
    at = 0
    pace.look('a', 0)
    comes(500, 5)
    comes(500, 1, 'a', true)
    expect(pace.partDry()).toBeCloseTo(0.5, 3)
    // Nothing at all since: no speed, and not the lightest there is for it.
    pace.forget()
    at = 0
    pace.look('a', 0)
    comes(1_000, 6)
    comes(0, 3, 'a', true)
    clock += 400
    expect(pace.partDry()).toBeNull()
  })

  it('begins anew with another song, a place gone back to and an opening', () => {
    comes(500, 10)
    comes(3_000, 5, 'b')
    expect(pace.part()).toBeCloseTo(3, 3)
    at = 0
    comes(500, 5, 'b')
    expect(pace.part()).toBeCloseTo(0.5, 3)
    pace.forget()
    expect(pace.part()).toBeNull()
  })
})

describe('how light a song is asked for', () => {
  it('is the best that fits with something left over', () => {
    expect(lighterFor(2_825, 0.67), "a 24-bit FLAC on a hotel's Wi-Fi").toBe(320)
    expect(lighterFor(276, 0.725), 'an MP3 of 276 at 200 kbit/s').toBe(128)
    expect(lighterFor(320, 0.8)).toBe(192)
    expect(lighterFor(320, 0.05), 'less than anything fits in: the lightest').toBe(64)
    expect(lighterFor(64, 0.5), 'it is the lightest already').toBeNull()
    expect(lighterFor(0, 0.5), 'what it takes is not known').toBeNull()
  })

  it('is the lighter of the setting and the line', () => {
    expect(lighterOf('original', null)).toBe('original')
    expect(lighterOf('original', 192)).toBe(192)
    expect(lighterOf(96, 192)).toBe(96)
    expect(lighterOf(320, 128)).toBe(128)
    // A line that carries the songs, and nothing beside them.
    expect(lighterOf('original', Infinity)).toBe('original')
    expect(lighterOf(320, Infinity)).toBe(320)
  })

  it('holds for a while, on the line it was found on', () => {
    let clock = 5_000
    let way = 'wifi'
    const limit = new LineLimit(
      () => clock,
      () => way,
    )
    expect(limit.kbps()).toBeNull()
    limit.set(192)
    expect(limit.kbps()).toBe(192)
    way = 'cellular'
    expect(limit.kbps(), 'another line').toBeNull()
    way = 'wifi'
    clock += LINE_LIMIT_MS - 1
    expect(limit.kbps()).toBe(192)
    // (Lower while it holds: the time begins again, and is no longer than it was.)
    limit.set(128)
    clock += LINE_LIMIT_MS - 1
    expect(limit.kbps()).toBe(128)
    clock += 1
    expect(limit.kbps(), 'the songs are tried as they are again').toBeNull()
    // Found too slow again: twice as long, and so on, three hours at most.
    limit.set(128)
    clock += 2 * LINE_LIMIT_MS - 1
    expect(limit.kbps()).toBe(128)
    for (let i = 0; i < 5; i++) {
      clock += LINE_LIMIT_MOST_MS
      expect(limit.kbps()).toBeNull()
      limit.set(128)
    }
    clock += LINE_LIMIT_MOST_MS - 1
    expect(limit.kbps()).toBe(128)
    clock += 1
    expect(limit.kbps()).toBeNull()
    way = 'other'
    limit.set(96)
    clock += LINE_LIMIT_MS
    expect(limit.kbps(), 'another line begins with the short time').toBeNull()
    limit.set(96)
    limit.forget()
    expect(limit.kbps()).toBeNull()
  })
})
