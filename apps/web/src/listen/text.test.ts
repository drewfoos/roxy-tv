import { describe, expect, it } from 'vitest'
import type { ListenItem } from '../api/listen'
import { byOf, clock, dayOf, howLong, lasts, numberOf, shareOf, speedText, troubleOf } from './text'

const item = (over: Partial<ListenItem> = {}): ListenItem => ({ id: 'a', kind: 'episode', title: 'T', lengthMs: 3_600_000, ...over })
const at = (positionMs: number, finished = false) => ({ positionMs, finished, heardAt: '2027-01-01T00:00:00Z' })

describe('words of podcasts and audiobooks', () => {
  it('times and lengths', () => {
    expect([clock(0), clock(61_000), clock(4_530_000), clock(36_000_000)]).toEqual(['0:00', '1:01', '1:15:30', '10:00:00'])
    expect([lasts(20_000), lasts(34 * 60_000), lasts(3_600_000), lasts(72 * 60_000)]).toEqual(['under a minute', '34 min', '1 hr', '1 hr 12 min'])
    expect([speedText(1), speedText(1.25), speedText(0.9)]).toEqual(['1×', '1.25×', '0.9×'])
  })

  it('a day: by its name within the week, and with its year only where it could be taken for another', () => {
    const now = new Date(2027, 0, 2, 9)
    const day = (y: number, m: number, d: number) => dayOf(new Date(y, m - 1, d, 23, 30).toISOString(), now)
    expect(day(2027, 1, 2)).toBe('Today')
    expect(day(2027, 1, 1)).toBe('Yesterday')
    expect(day(2026, 12, 29)).toBe('Tuesday')
    expect(day(2026, 12, 17)).toBe('Dec 17')
    expect(day(2026, 1, 20)).toBe('Jan 20, 2026')
    expect(day(2024, 12, 14)).toBe('Dec 14, 2024')
    expect(dayOf(undefined)).toBe('')
    expect(dayOf('soon')).toBe('')
  })

  it('which one it is', () => {
    expect(numberOf(item({ season: 2, number: '14' }))).toBe('S2 E14')
    expect(numberOf(item({ number: '186' }))).toBe('E186')
    expect(numberOf(item({ part: 'trailer', number: '1' }))).toBe('Trailer')
    expect(numberOf(item())).toBe('')
    expect(byOf(item({ showTitle: 'Show', author: 'Host' }))).toBe('Show')
    expect(byOf(item({ kind: 'book', author: 'Writer' }))).toBe('Writer')
  })

  it('how long it is, or what is left of it', () => {
    expect(howLong(item())).toBe('1 hr')
    expect(howLong(item({ place: at(600_000) }))).toBe('50 min left')
    expect(howLong(item({ place: at(3_590_000) }))).toBe('Under a minute left')
    expect(howLong(item({ place: at(3_600_000, true) }))).toBe('Played')
    expect(howLong(item({ place: at(3_600_000, true) }), 1_800_000)).toBe('30 min left') // it plays again
    expect(howLong(item({ lengthMs: undefined }))).toBe('')
    expect(shareOf(item({ place: at(900_000) }))).toBe(0.25)
    expect(shareOf(item({ lengthMs: undefined, place: at(900_000) }))).toBe(0)
  })

  it('says each trouble of a feed, and one it does not know', () => {
    const all = ['gone', 'missing', 'locked', 'no_feed', 'too_large', 'away', 'something new'].map(troubleOf)
    expect(new Set(all.slice(0, 6)).size).toBe(6)
    expect(all.every((w) => w.endsWith('.'))).toBe(true)
    expect(troubleOf(undefined)).toBe('')
  })
})
