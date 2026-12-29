import type { MangaChapter, MangaChoices, MangaDirection, MangaMode, MangaVolume, PageSize } from '../api/manga'

/** Wider than tall: two pages of the book scanned as one, or a drawing across both. */
export const isWide = ([w, h]: PageSize) => w > h

/**
 * The pages shown together, in reading order. One by one, or as the book lies open: the
 * cover alone, a wide page alone (it is a whole opening), and the rest in twos.
 *
 * Which page of a pair comes first is not said anywhere, but a wide page gives it away:
 * the pages before it must come out even, since it starts on a fresh opening. So the page
 * after the cover stands alone when the count up to the first wide page is odd. `shifted`
 * is the reader's own word that this came out wrong.
 */
export function openings(pages: PageSize[], double: boolean, shifted = false): number[][] {
  if (!double) return pages.map((_, i) => [i])
  const out: number[][] = []
  let i = 0
  if (pages.length && !isWide(pages[0])) {
    out.push([0])
    i = 1
    const wide = pages.findIndex((p, n) => n > 0 && isWide(p))
    const odd = wide > 0 && (wide - 1) % 2 === 1
    if (odd !== shifted && i < pages.length && !isWide(pages[i])) out.push([i++])
  }
  while (i < pages.length) {
    if (isWide(pages[i]) || i + 1 >= pages.length || isWide(pages[i + 1])) out.push([i++])
    else out.push([i++, i++])
  }
  return out
}

/** Which opening a page is in. */
export function openingOf(all: number[][], page: number): number {
  const at = all.findIndex((o) => o.includes(page))
  return at < 0 ? Math.max(0, Math.min(all.length - 1, page)) : at
}

/** The page that says how far one is with an opening on screen: its last. */
export const lastOf = (opening: number[] | undefined) => (opening?.length ? opening[opening.length - 1] : 0)

/** Two pages side by side want a window wider than it is tall. */
export const holdsTwo = (width: number, height: number) => width >= 700 && width > height * 1.1

/**
 * How a volume is shown: as the profile chose for the series, else a strip as a strip and
 * a book as two pages where the window holds them. Two pages chosen on a window that is
 * taller than wide are shown one at a time until it is turned.
 */
export function modeOf(choices: Pick<MangaChoices, 'mode'>, volume: Pick<MangaVolume, 'strip'>, width: number, height: number): MangaMode {
  const mode = choices.mode || (volume.strip ? 'strip' : 'double')
  return mode === 'double' && !holdsTwo(width, height) ? 'single' : mode
}

export const directionOf = (choices: Pick<MangaChoices, 'direction'>): MangaDirection => choices.direction || 'rtl'

/** Where a volume is opened: where it was left, or its start when it was read to the end. */
export function startPage(volume: Pick<MangaVolume, 'progress' | 'pages'>): number {
  const p = volume.progress
  if (!p || p.page >= volume.pages - 1) return 0
  return Math.max(0, p.page)
}

/** The chapter a page is in. */
export function chapterAt(chapters: MangaChapter[], page: number): MangaChapter | undefined {
  let found: MangaChapter | undefined
  for (const c of chapters) if (c.page <= page) found = c
  return found
}

/**
 * The pages to have ready, most wanted first: what is on screen, the next opening, the
 * one before, then some way ahead.
 */
export function wanted(all: number[][], at: number, ahead: number): number[] {
  const order = [at, at + 1, at - 1]
  for (let i = 2; i <= ahead; i++) order.push(at + i)
  return order.flatMap((i) => all[i] ?? [])
}

/** "Page 12", "Pages 12–13", of how many. */
export function pageWords(opening: number[] | undefined, of: number): string {
  if (!opening?.length) return ''
  const first = opening[0] + 1
  const last = lastOf(opening) + 1
  return `${first === last ? first : `${first}–${last}`} / ${of}`
}

/** A volume's second line: which chapters it holds, or how many pages. */
export function volumeFacts(v: MangaVolume): string {
  if (v.progress && !v.progress.finished && v.progress.page > 0) return `Page ${v.progress.page + 1} of ${v.pages}`
  if (v.chapterFrom != null && v.chapterTo != null) return `Ch. ${v.chapterFrom}–${v.chapterTo}`
  return v.pages === 1 ? '1 page' : `${v.pages} pages`
}

/** How far into it one is, from 0 to 1; null when there is no bar to draw. */
export function volumeFraction(v: MangaVolume): number | null {
  if (!v.progress || v.progress.finished || v.progress.page <= 0) return null
  return Math.min(1, (v.progress.page + 1) / v.pages)
}
