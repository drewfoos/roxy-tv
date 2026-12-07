import { describe, expect, it } from 'vitest'
import { ago, avatarOf, compactCount, joined, type Comment } from './comments'

const c = (id: number): Comment => ({ id, parts: [], spoiler: false, likes: 0, replies: 0, createdAt: '', user: '' })

describe('the words of a comment section', () => {
  it('says when a comment was written the way people say it', () => {
    const now = Date.parse('2026-12-07T12:00:00Z')
    const at = (iso: string) => ago(iso, now)
    expect(at('2026-12-07T11:59:40Z')).toBe('just now')
    expect(at('2026-12-07T11:59:00Z')).toBe('1 minute ago')
    expect(at('2026-12-07T11:01:00Z')).toBe('59 minutes ago')
    expect(at('2026-12-07T04:00:00Z')).toBe('8 hours ago')
    expect(at('2026-12-06T11:00:00Z')).toBe('1 day ago')
    expect(at('2026-12-01T12:00:00Z')).toBe('6 days ago')
    expect(at('2026-11-20T12:00:00Z')).toBe('2 weeks ago')
    expect(at('2026-09-01T12:00:00Z')).toBe('3 months ago')
    expect(at('2025-12-01T12:00:00Z')).toBe('1 year ago')
    expect(at('2019-01-25T08:30:00Z')).toBe('7 years ago')
    expect(at('2027-01-01T00:00:00Z')).toBe('just now') // a clock that is ahead is not "in -3 weeks"
    expect(at('not a time')).toBe('')
  })

  it('shortens a count', () => {
    expect([0, 7, 999, 1000, 1250, 9999, 10_000, 320_400, 999_999, 1_000_000, 4_850_000, 20_000_000].map(compactCount)).toEqual(['0', '7', '999', '1K', '1.2K', '9.9K', '10K', '320K', '999K', '1M', '4.8M', '20M'])
  })

  // The circle that stands for a writer: their first letter, on a colour that is theirs.
  it('gives a writer a letter and a colour that stay the same', () => {
    expect(avatarOf('Sean R').letter).toBe('S')
    expect(avatarOf('@lee').letter).toBe('L')
    expect(avatarOf('_42_').letter).toBe('4')
    expect(avatarOf('élodie').letter).toBe('É')
    expect(avatarOf('***').letter).toBe('?')
    expect(avatarOf('Sean R')).toEqual(avatarOf('Sean R'))
    expect(avatarOf('Sean R').hue).not.toBe(avatarOf('Kim').hue)
    for (const name of ['Sean R', 'Kim', '', '日本語']) {
      const { hue } = avatarOf(name)
      expect(hue).toBeGreaterThanOrEqual(0)
      expect(hue).toBeLessThan(360)
    }
  })

  it('lists a comment that moved onto the next page once', () => {
    expect(joined([c(1), c(2)], [c(2), c(3)]).map((x) => x.id)).toEqual([1, 2, 3])
  })
})
