import type { MangaVolume } from '../api/manga'

/** A run of books standing together: a series, or an edition of one. */
export interface Run {
  key: string
  title?: string
  to?: string
  volumes: MangaVolume[]
  /** The sheets with the volumes' backs (40 on each), in the order of `of`. */
  backs?: string[]
  /** The volumes in the sheets' order; left out: as they stand. */
  of?: MangaVolume[]
}

/** Where a book's back is: on which sheet, and which cell from its left. */
export interface Back {
  sheet: string
  cell: number
}
export const BACKS_A_SHEET = 40
export function backsOf(run: Run): Map<string, Back> {
  const out = new Map<string, Back>()
  ;(run.of ?? run.volumes).forEach((v, i) => {
    const sheet = run.backs?.[Math.floor(i / BACKS_A_SHEET)]
    if (sheet && v.cover) out.set(v.id, { sheet, cell: i % BACKS_A_SHEET })
  })
  return out
}

/** How wide a series' plate is under its books, about; the longest names are cut. */
export const plateWidth = (title: string | undefined) => (title ? Math.min(190, Math.ceil(18 + title.length * 6.7)) : 0)

/** How thick a book is, in pixels, by its pages: a thin one is still wide enough to read. */
export function thickness(v: Pick<MangaVolume, 'pages'>, height: number): number {
  const t = 14 + v.pages * 0.1
  return Math.round(Math.max(24, Math.min(58, t)) * (height / 240))
}

export interface Board {
  /** `wide`: the room it takes, its books or its name, whichever is wider. */
  runs: { run: Run; books: MangaVolume[]; wide: number }[]
}

/**
 * Which books stand on which board. Room is kept on each for one book pulled out and
 * turned to its cover (`open`): the others move aside and none falls to the next board. A
 * series has the room its name needs: beside a single thin book it ran into the next one's.
 */
export function boards(runs: Run[], room: number, height: number, open: number, gap: number, between: number): Board[] {
  const out: Board[] = []
  let board: Board | null = null
  let used = 0 // by the runs that stand on it, the last one's name included
  const most = Math.max(room - open, 60)
  for (const run of runs) {
    let part: Board['runs'][number] | null = null
    let start = 0 // where the part begins on its board
    let books = 0 // how wide its books are
    const plate = Math.min(plateWidth(run.title), most)
    for (const v of run.volumes) {
      const w = thickness(v, height) + gap
      if (!part || start + books + w > most) {
        const from: number = !part && board?.runs.length ? used + between : 0
        if (!board || part || from + Math.max(w, plate) > most) {
          out.push((board = { runs: [] }))
          start = 0
        } else start = from
        books = 0
        board.runs.push((part = { run, books: [], wide: 0 }))
      }
      part.books.push(v)
      books += w
      part.wide = Math.max(books - gap, plate)
      used = start + Math.max(books, plate)
    }
  }
  return out
}
