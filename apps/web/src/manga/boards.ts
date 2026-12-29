import type { MangaVolume } from '../api/manga'

/** A run of books standing together: a series, or an edition of one. */
export interface Run {
  key: string
  title?: string
  to?: string
  volumes: MangaVolume[]
}

/** How thick a book is, in pixels, by its pages: a thin one is still wide enough to read. */
export function thickness(v: Pick<MangaVolume, 'pages'>, height: number): number {
  const t = 14 + v.pages * 0.1
  return Math.round(Math.max(24, Math.min(58, t)) * (height / 240))
}

export interface Board {
  runs: { run: Run; books: MangaVolume[] }[]
}

/**
 * Which books stand on which board. Room is kept on each for one book pulled out and
 * turned to its cover (`open`): the others move aside and none falls to the next board.
 */
export function boards(runs: Run[], room: number, height: number, open: number, gap: number, between: number): Board[] {
  const out: Board[] = []
  let board: Board | null = null
  let used = 0
  const most = Math.max(room - open, 60)
  for (const run of runs) {
    let part: Board['runs'][number] | null = null
    for (const v of run.volumes) {
      const w = thickness(v, height) + gap
      const space = part ? 0 : board?.runs.length ? between : 0
      if (!board || used + space + w > most) {
        board = { runs: [] }
        out.push(board)
        used = 0
        part = null
      } else used += space
      if (!part) board.runs.push((part = { run, books: [] }))
      part.books.push(v)
      used += w
    }
  }
  return out
}
