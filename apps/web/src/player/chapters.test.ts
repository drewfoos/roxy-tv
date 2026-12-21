import { describe, expect, it } from 'vitest'
import type { MediaSource } from '../api/types'
import { chapterAt, chaptersOf, chapterStep } from './chapters'

const source = (...chapters: { startMs: number; title: string }[]) => ({ id: 's', chapters }) as MediaSource
const four = chaptersOf(source({ startMs: 0, title: 'Prologue' }, { startMs: 90_000, title: '' }, { startMs: 180_000, title: 'Part A' }, { startMs: 700_000, title: 'Part B' }), 1400)

describe('chapters', () => {
  it('names a chapter the file does not, by its place in the list', () => {
    expect(four.map((c) => c.name)).toEqual(['Prologue', 'Chapter 2', 'Part A', 'Part B'])
    expect(four.map((c) => c.start)).toEqual([0, 90, 180, 700])
  })

  it('offers none for a file without them, with one, or with one left inside the file', () => {
    expect(chaptersOf(source(), 1400)).toEqual([])
    expect(chaptersOf({ id: 's' }, 1400)).toEqual([])
    expect(chaptersOf(null, 1400)).toEqual([])
    expect(chaptersOf(source({ startMs: 0, title: 'All' }), 1400)).toEqual([])
    expect(chaptersOf(source({ startMs: 0, title: 'a' }, { startMs: 1_500_000, title: 'b' }), 1400)).toEqual([])
  })

  it('says which chapter a time is in, a frame before its start included', () => {
    expect(chapterAt(four, 0)).toBe(0)
    expect(chapterAt(four, 89)).toBe(0)
    expect(chapterAt(four, 89.96)).toBe(1) // a seek to 90 that landed a frame early
    expect(chapterAt(four, 90)).toBe(1)
    expect(chapterAt(four, 1399)).toBe(3)
    const late = chaptersOf(source({ startMs: 10_000, title: 'a' }, { startMs: 20_000, title: 'b' }), 60)
    expect(chapterAt(late, 3)).toBe(-1)
  })

  it('steps to the next chapter, and from the last one nowhere', () => {
    expect(chapterStep(four, 30, 1)?.start).toBe(90)
    expect(chapterStep(four, 89.96, 1)?.start).toBe(180) // not to where it already is
    expect(chapterStep(four, 800, 1)).toBeNull()
  })

  it("steps back to this chapter's start, and within its first 5 s to the one before (mpv's rule)", () => {
    expect(chapterStep(four, 200, -1)?.start).toBe(180)
    expect(chapterStep(four, 185.1, -1)?.start).toBe(180)
    expect(chapterStep(four, 184, -1)?.start).toBe(90)
    expect(chapterStep(four, 2, -1)?.start).toBe(0)
    const late = chaptersOf(source({ startMs: 10_000, title: 'a' }, { startMs: 20_000, title: 'b' }), 60)
    expect(chapterStep(late, 3, -1)).toBeNull()
    expect(chapterStep(late, 3, 1)?.start).toBe(10)
  })
})
