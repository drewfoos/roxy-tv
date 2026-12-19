// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { clampDelay, delayLabel, savedSubDelay, saveSubDelay, SUB_DELAY_MAX } from './subOffset'

describe('a subtitle delay kept in the browser', () => {
  beforeEach(() => localStorage.clear())

  it('is kept per title and for the track it was set on', () => {
    saveSubDelay('ep1', 19, 1.5)
    expect(savedSubDelay('ep1', 19)).toBe(1.5)
    // Another track of the same title starts with none: a delay belongs to one track.
    expect(savedSubDelay('ep1', 3)).toBe(0)
    expect(savedSubDelay('ep2', 19)).toBe(0)
    expect(savedSubDelay('ep1', null)).toBe(0)
    // Set on another track, it is that track's now.
    saveSubDelay('ep1', 3, -0.4)
    expect(savedSubDelay('ep1', 19)).toBe(0)
    expect(savedSubDelay('ep1', 3)).toBe(-0.4)
    // Put back to 0, the title is let go.
    saveSubDelay('ep1', 3, 0)
    expect(localStorage.getItem('roxy.subtitleDelays')).toBe('{}')
  })

  it('goes in tenths, as far as a minute either way', () => {
    expect(clampDelay(0.1 + 0.2)).toBe(0.3)
    expect(clampDelay(-75)).toBe(-SUB_DELAY_MAX)
    expect(clampDelay(-0.04)).toBe(0)
    expect(Object.is(clampDelay(-0.04), -0)).toBe(false)
    expect(clampDelay(Number.NaN)).toBe(0)
    expect(delayLabel(0.3)).toBe('+0.3 s')
    expect(delayLabel(-1.5)).toBe('−1.5 s')
    expect(delayLabel(0)).toBe('0.0 s')
  })

  it('keeps the 300 titles set last', () => {
    for (let i = 0; i < 305; i++) saveSubDelay(`ep${i}`, 1, 1, 1000 + i)
    expect(savedSubDelay('ep4', 1)).toBe(0)
    expect(savedSubDelay('ep5', 1)).toBe(1)
    expect(savedSubDelay('ep304', 1)).toBe(1)
  })

  it('reads anything else in storage as none, and goes on when storage refuses', () => {
    localStorage.setItem('roxy.subtitleDelays', '[1,2]')
    expect(savedSubDelay('ep1', 1)).toBe(0)
    localStorage.setItem('roxy.subtitleDelays', 'not json')
    expect(savedSubDelay('ep1', 1)).toBe(0)
    const get = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new DOMException('denied', 'SecurityError') })
    const set = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new DOMException('denied', 'SecurityError') })
    try {
      expect(() => saveSubDelay('ep1', 1, 2)).not.toThrow()
      expect(savedSubDelay('ep1', 1)).toBe(0)
    } finally {
      get.mockRestore()
      set.mockRestore()
    }
  })
})
