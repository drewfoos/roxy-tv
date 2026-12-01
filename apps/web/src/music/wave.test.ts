import { describe, expect, it } from 'vitest'
import { WAVE_BARS, WAVE_FLOOR, waveBars, wavePath } from './wave'

describe('a song\'s shape as bars', () => {
  it('is the mean of the levels each bar covers, from the floor to 1', () => {
    expect(waveBars([0, 0, 255, 255, 51, 153], 3)).toEqual([WAVE_FLOOR, 1, 0.4])
    // Fewer levels than bars: each level is drawn over several bars, none left empty.
    expect(waveBars([255, 51], 4)).toEqual([1, 1, 0.2, 0.2])
    // A level out of range is brought into it.
    expect(waveBars([999, -5], 2)).toEqual([1, WAVE_FLOOR])
    expect(waveBars(new Array(400).fill(128)).length).toBe(WAVE_BARS)
  })

  it('is a row of the least bars while there are no levels', () => {
    for (const none of [null, undefined, []]) {
      const bars = waveBars(none, 5)
      expect(bars).toEqual([WAVE_FLOOR, WAVE_FLOOR, WAVE_FLOOR, WAVE_FLOOR, WAVE_FLOOR])
    }
  })

  it('is drawn around the middle line, a bar in each place', () => {
    // Full height: from the top; half: a quarter down; the floor: a thin line in the middle.
    expect(wavePath([1, 0.5, WAVE_FLOOR])).toBe('M0.2 0.0h0.6v100.0h-0.6zM1.2 25.0h0.6v50.0h-0.6zM2.2 48.0h0.6v4.0h-0.6z')
    expect(wavePath([])).toBe('')
    expect(wavePath([7])).toBe('M0.2 0.0h0.6v100.0h-0.6z') // never taller than the drawing
  })
})
