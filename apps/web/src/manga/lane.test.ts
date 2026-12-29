// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PageLane } from './lane'
import { copyFor, Line } from './line'

/** Pictures that come when they are told to. */
class Picture {
  static all: Picture[] = []
  onload: (() => void) | null = null
  onerror: (() => void) | null = null
  complete = false
  src = ''
  constructor() {
    Picture.all.push(this)
  }
  removeAttribute() {
    this.src = ''
  }
  land(ok = true) {
    this.complete = true
    ;(ok ? this.onload : this.onerror)?.()
  }
}
const coming = () => Picture.all.filter((p) => p.src && !p.complete).map((p) => p.src)
const land = (url: string, ok = true) => Picture.all.find((p) => p.src === url && !p.complete)!.land(ok)

describe('the order pages are fetched in', () => {
  beforeEach(() => {
    Picture.all = []
    vi.stubGlobal('Image', Picture)
  })
  afterEach(() => vi.unstubAllGlobals())

  it('what is on screen has the line to itself; the rest follows two at a time', () => {
    const begun = vi.fn()
    const lane = new PageLane(begun)
    lane.want(['1', '2'], ['1', '2', '3', '4', '5', '6'])
    expect(coming()).toEqual(['1', '2'])
    land('1')
    expect(coming()).toEqual(['2'])
    expect(lane.has('3')).toBe(false)
    land('2')
    expect(coming()).toEqual(['3', '4'])
    expect(begun).toHaveBeenCalledTimes(1)
    land('3')
    expect(coming()).toEqual(['4', '5'])
    land('4', false) // a damaged page holds up none of the others
    expect(coming()).toEqual(['5', '6'])
  })

  it('a jump stops what is no longer wanted, and keeps what is', () => {
    const lane = new PageLane(() => {})
    lane.want(['1'], ['2', '3'])
    land('1')
    expect(coming()).toEqual(['2', '3'])
    lane.want(['3'], ['4'])
    expect(coming()).toEqual(['3'])
    lane.want(['50'], ['51'])
    expect(coming()).toEqual(['50'])
    lane.close()
    expect(coming()).toEqual([])
  })
})

describe('how fast the line is', () => {
  it('goes by the time in which anything came, side by side or not', () => {
    const line = new Line()
    expect(line.mbit()).toBeNull()
    expect(line.slow()).toBe(false) // nothing known: pages as they are
    line.add(0, 1000, 500_000)
    line.add(0, 1000, 500_000)
    expect(line.mbit()).toBeCloseTo(8)
    expect(line.slow()).toBe(true)
    for (let i = 0; i < 8; i++) line.add(5000 + i * 100, 5020 + i * 100, 900_000)
    expect(line.slow()).toBe(false)
    line.add(9000, 9900, 900) // too small to say anything
    expect(line.slow()).toBe(false)
  })
  it('a copy is asked for only where it is a good deal smaller', () => {
    expect(copyFor(700, 2130)).toBe(960)
    expect(copyFor(1170, 2130)).toBe(1280)
    expect(copyFor(700, 784)).toBe(0)
    expect(copyFor(2400, 4000)).toBe(0) // wider than the server makes them
    expect(copyFor(700, 0)).toBe(0)
  })
})
