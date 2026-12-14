import { describe, expect, it } from 'vitest'
import { bytesText, countText, msText, sinceText, slowRuns, timesText } from './database'

describe('the Database page says its figures in words a person reads', () => {
  it('a size in the unit that fits', () => {
    expect(bytesText(0)).toBe('0 KB')
    expect(bytesText(300)).toBe('1 KB')
    expect(bytesText(812 * 1024)).toBe('812 KB')
    expect(bytesText(24.3 * 1024 * 1024)).toBe('24.3 MB')
    expect(bytesText(512 * 1024 * 1024)).toBe('512 MB')
    expect(bytesText(1.2 * 1024 * 1024 * 1024)).toBe('1.20 GB')
  })

  it('a time from hundredths of a millisecond to hours', () => {
    expect(msText(0)).toBe('0 ms')
    expect(msText(0.04)).toBe('0.04 ms')
    expect(msText(3.21)).toBe('3.2 ms')
    expect(msText(850)).toBe('850 ms')
    expect(msText(12400)).toBe('12.4 s')
    expect(msText(200000)).toBe('3 min 20 s')
    expect(msText(7500000)).toBe('2 h 5 min')
  })

  it('a count with its thousands apart', () => {
    expect(countText(1234567)).toBe('1,234,567')
    expect(countText(7)).toBe('7')
  })

  it('how long ago the counting started', () => {
    const now = Date.parse('2026-12-14T12:00:00Z')
    expect(sinceText('2026-12-14T11:59:50Z', now)).toBe('under a minute')
    expect(sinceText('2026-12-14T11:59:00Z', now)).toBe('1 minute')
    expect(sinceText('2026-12-14T11:20:00Z', now)).toBe('40 minutes')
    expect(sinceText('2026-12-14T09:00:00Z', now)).toBe('3 hours')
    expect(sinceText('2026-12-10T12:00:00Z', now)).toBe('4 days')
    expect(sinceText('not a time', now)).toBe('')
    expect([timesText(1), timesText(2), timesText(3), timesText(1200)]).toEqual(['once', 'twice', '3 times', '1,200 times'])
  })

  it('counts the runs that lie wholly above the slow mark', () => {
    const bucketsMs = [0.1, 1, 5, 25, 100, 500, 2000]
    const s = { text: 'x', count: 36, errors: 0, totalMs: 1, meanMs: 1, maxMs: 1, hist: [1, 2, 3, 4, 5, 6, 7, 8] }
    // Above 500 ms: the last two buckets (500 to 2000, and slower). The bucket 100 to 500
    // holds runs on both sides of a 250 ms mark and is not counted.
    expect(slowRuns(s, bucketsMs, 250)).toBe(15)
    expect(slowRuns(s, bucketsMs, 100)).toBe(21)
    expect(slowRuns(s, bucketsMs, 5000)).toBe(0)
  })
})
