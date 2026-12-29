import type { MangaDirection, PageSize } from '../api/manga'
import { isWide } from './layout'

/** A page (or the half of a wide one) where it lies on the stage. `from`, `to`: the part of the picture's width. */
export interface Piece {
  n: number
  x: number
  y: number
  w: number
  h: number
  from: number
  to: number
}

/** A page of unknown size is taken for a usual one until its picture says better. */
export const ratio = ([w, h]: PageSize) => (w > 0 && h > 0 ? w / h : 0.7)

/** Where the pages of an opening lie when it is whole in the window, left to right. */
export function lay(opening: number[], pages: PageSize[], direction: MangaDirection, size: { w: number; h: number }): Piece[] {
  const wide = opening.reduce((sum, n) => sum + ratio(pages[n]), 0)
  const h = Math.floor(Math.min(size.h, size.w / wide))
  let x = (size.w - h * wide) / 2
  return (direction === 'rtl' ? [...opening].reverse() : opening).map((n) => {
    const w = h * ratio(pages[n])
    const p = { n, x, y: (size.h - h) / 2, w, h, from: 0, to: 1 }
    x += w
    return p
  })
}

/** An opening as the book lies open: a left and a right page, or the halves of a drawing across both. */
function open(pieces: Piece[], pages: PageSize[]): [Piece, Piece] | null {
  if (pieces.length === 2) return [pieces[0], pieces[1]]
  const p = pieces[0]
  if (pieces.length !== 1 || !isWide(pages[p.n])) return null
  return [
    { ...p, w: p.w / 2, to: 0.5 },
    { ...p, x: p.x + p.w / 2, w: p.w / 2, from: 0.5 },
  ]
}

export interface Turning {
  /** Lies there all along. */
  under: Piece[]
  /** Lies on it until the page comes down there. */
  keep: Piece[]
  front: Piece
  /** What is on the other side; none: a page of a book read one at a time, that goes away. */
  back: Piece | null
  hinge: 'left' | 'right'
}

/**
 * The turn from one opening to the one after it. Of an open book one page goes over, with
 * the next on its back; a page by itself swings away at the side its book is bound.
 */
export function turning(from: number[], to: number[], pages: PageSize[], direction: MangaDirection, size: { w: number; h: number }): Turning {
  const a = lay(from, pages, direction, size)
  const b = lay(to, pages, direction, size)
  const hinge = direction === 'rtl' ? 'right' : 'left'
  const x = open(a, pages)
  const y = open(b, pages)
  // (Scans of one book differ by a few pixels: a page may be stretched by that much.)
  if (x && y && Math.abs(x[0].h / y[0].h - 1) < 0.08 && Math.abs(x[0].w / y[0].w - 1) < 0.12) {
    return direction === 'rtl' ? { under: b, keep: [x[1]], front: x[0], back: y[1], hinge } : { under: b, keep: [x[0]], front: x[1], back: y[0], hinge }
  }
  // Two pages lie open and one follows, or the other way round: the later page goes.
  const front = a.length === 1 ? a[0] : direction === 'rtl' ? a[0] : a[1]
  return { under: b, keep: a.filter((p) => p !== front), front, back: null, hinge }
}
