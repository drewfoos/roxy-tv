import { describe, expect, it } from 'vitest'
import type { PageSize } from '../api/manga'
import { chapterAt, modeOf, openingOf, openings, pageWords, startPage, volumeFacts, volumeFraction, wanted } from './layout'

const P: PageSize = [700, 1000]
const W: PageSize = [1400, 1000]
const pages = (s: string) => [...s].map((c) => (c === 'W' ? W : P))
const say = (o: number[][]) => o.map((x) => x.join('+')).join(' ')

describe('openings', () => {
  it('shows one page at a time', () => expect(say(openings(pages('PPP'), false))).toBe('0 1 2'))
  it('leaves the cover alone and pairs the rest', () => expect(say(openings(pages('PPPPP'), true))).toBe('0 1+2 3+4'))
  it('leaves the last page alone when it has no partner', () => expect(say(openings(pages('PPPP'), true))).toBe('0 1+2 3'))
  it('gives a wide page an opening of its own', () => expect(say(openings(pages('PPPWPP'), true))).toBe('0 1+2 3 4+5'))
  it('reads from the first wide page where the pairs begin', () => expect(say(openings(pages('PPPPWPP'), true))).toBe('0 1 2+3 4 5+6'))
  it('goes by the reader when it is told so', () => {
    expect(say(openings(pages('PPPPP'), true, true))).toBe('0 1 2+3 4')
    expect(say(openings(pages('PPPPWPP'), true, true))).toBe('0 1+2 3 4 5+6')
  })
  it('takes a wide cover and wide pages in a row', () => expect(say(openings(pages('WPPWW'), true))).toBe('0 1+2 3 4'))
  it('holds every page once, whatever the pages are', () => {
    for (let n = 0; n < 2 ** 9; n++)
      for (const shifted of [false, true]) {
        const list = Array.from({ length: 9 }, (_, i) => (n & (1 << i) ? W : P))
        const all = openings(list, true, shifted)
        expect(all.flat()).toEqual(list.map((_, i) => i))
        for (const o of all) if (o.length > 1) expect(o.some((i) => list[i] === W)).toBe(false)
      }
  })
  it('takes no pages, and pages of unknown size', () => {
    expect(openings([], true)).toEqual([])
    expect(say(openings([[0, 0], [0, 0], [0, 0]], true))).toBe('0 1+2')
  })
  it('finds a page again', () => {
    const all = openings(pages('PPPWPP'), true)
    expect(openingOf(all, 2)).toBe(1)
    expect(openingOf(all, 5)).toBe(3)
    expect(openingOf(all, 99)).toBe(3)
  })
})

describe('how a volume is shown', () => {
  const book = { strip: false }
  it('goes by the window until something is chosen', () => {
    expect(modeOf({ mode: '' }, book, 1920, 1080)).toBe('double')
    expect(modeOf({ mode: '' }, book, 390, 844)).toBe('single')
    expect(modeOf({ mode: '' }, { strip: true }, 1920, 1080)).toBe('strip')
  })
  it('keeps to what was chosen, two pages only where they fit', () => {
    expect(modeOf({ mode: 'single' }, book, 1920, 1080)).toBe('single')
    expect(modeOf({ mode: 'strip' }, book, 1920, 1080)).toBe('strip')
    expect(modeOf({ mode: 'double' }, { strip: true }, 1920, 1080)).toBe('double')
    expect(modeOf({ mode: 'double' }, book, 820, 1180)).toBe('single')
  })
})

describe('places', () => {
  const v = (page: number | null, finished = false) => ({ id: 'v', editionId: 'e', name: 'Volume 1', pages: 10, strip: false, addedAt: '', progress: page == null ? undefined : { page, finished, readAt: '' } })
  it('opens where it was left, or at the start', () => {
    expect(startPage(v(null))).toBe(0)
    expect(startPage(v(4))).toBe(4)
    expect(startPage(v(9, true))).toBe(0)
    expect(startPage(v(4, true))).toBe(4) // being read again
  })
  it('says how far one is', () => {
    expect(volumeFacts(v(null))).toBe('10 pages')
    expect(volumeFacts(v(4))).toBe('Page 5 of 10')
    expect(volumeFacts({ ...v(9, true), chapterFrom: 97, chapterTo: 98 })).toBe('Ch. 97–98')
    expect(volumeFraction(v(4))).toBe(0.5)
    expect(volumeFraction(v(9, true))).toBeNull()
    expect(pageWords([3, 4], 10)).toBe('4–5 / 10')
    expect(pageWords([3], 10)).toBe('4 / 10')
  })
  it('knows the chapter', () => {
    const chapters = [{ page: 0, name: 'Chapter 1' }, { page: 5, name: 'Chapter 2' }]
    expect(chapterAt(chapters, 4)?.name).toBe('Chapter 1')
    expect(chapterAt(chapters, 5)?.name).toBe('Chapter 2')
    expect(chapterAt([], 5)).toBeUndefined()
  })
  it('wants what is on screen first, then the next', () => expect(wanted([[0], [1, 2], [3], [4, 5], [6, 7]], 1, 3)).toEqual([1, 2, 3, 0, 4, 5, 6, 7]))
})
