import { describe, expect, it } from 'vitest'
import { oklch, tintOf } from './tint'

/** A picture of so many pixels of each colour. */
const picture = (...parts: [number, [number, number, number]][]) => parts.flatMap(([n, [r, g, b]]) => Array.from({ length: n }, () => [r, g, b, 255]).flat())
const parse = (s: string) => /^oklch\(([\d.]+) ([\d.]+) ([\d.]+)\)$/.exec(s)!.slice(1).map(Number)
const apart = (a: number, b: number) => Math.min(Math.abs(a - b), 360 - Math.abs(a - b))

describe('the colours a page takes from a cover', () => {
  it('reads a colour as OKLCH', () => {
    const [l, c, h] = oklch(255, 0, 0)
    expect([l, c, h].map((v) => Number(v.toFixed(2)))).toEqual([0.63, 0.26, 29.23])
    expect(oklch(255, 255, 255)[1]).toBeLessThan(0.001)
  })

  it('is the colour of the picture, not of its black, white or grey', () => {
    const t = tintOf(picture([700, [12, 12, 14]], [200, [240, 240, 240]], [124, [210, 30, 40]]))
    expect(apart(parse(t.live)[2], oklch(210, 30, 40)[2])).toBeLessThan(6)
  })

  it('has the second colour of a picture of two', () => {
    const t = tintOf(picture([600, [30, 60, 200]], [400, [240, 140, 20]]))
    const hues = [parse(t.one)[2], parse(t.two)[2]]
    for (const c of [[30, 60, 200], [240, 140, 20]] as [number, number, number][]) expect(Math.min(...hues.map((h) => apart(h, oklch(...c)[2])))).toBeLessThan(6)
  })

  it('is grey for a picture without colour', () => {
    for (const p of [picture([1024, [128, 128, 128]]), picture([500, [0, 0, 0]], [524, [255, 255, 255]]), []]) {
      for (const c of Object.values(tintOf(p))) expect(parse(c)[1]).toBeLessThan(0.02)
    }
  })

  it('is always dark enough at the top for white words, and bright enough where it is on for dark ones', () => {
    for (const c of [[255, 255, 0], [0, 0, 255], [255, 0, 255], [0, 255, 120], [90, 20, 20]] as [number, number, number][]) {
      const t = tintOf(picture([1024, c]))
      expect(parse(t.one)[0]).toBeLessThan(0.5)
      expect(parse(t.two)[0]).toBeLessThan(0.5)
      expect(parse(t.live)[0]).toBeGreaterThan(0.75)
    }
  })
})
