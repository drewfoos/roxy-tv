import { serverWidth } from '../api/imageWidths'

/** Under this a page comes at the width it is drawn at: at 12 Mbit/s one of 900 KB takes 0.6 s. */
export const SLOW_MBIT = 12
/** Smaller answers say more of the way there and back than of the line. */
const LEAST_BYTES = 60_000
/** How many of the last are looked at. */
const LOOKED_AT = 8

/**
 * How fast manga's pictures come: what the last ones weigh, by the time in which any of
 * them was coming (several come side by side). Null until there is something to go by.
 */
export class Line {
  private last: { from: number; to: number; bytes: number }[] = []

  add(from: number, to: number, bytes: number) {
    if (bytes < LEAST_BYTES || !(to >= from)) return
    this.last.push({ from, to, bytes })
    if (this.last.length > LOOKED_AT) this.last.shift()
  }

  mbit(): number | null {
    if (!this.last.length) return null
    let bytes = 0
    let ms = 0
    let end = -Infinity
    for (const one of [...this.last].sort((a, b) => a.from - b.from)) {
      bytes += one.bytes
      ms += Math.max(0, one.to - Math.max(one.from, end))
      end = Math.max(end, one.to)
    }
    return ms > 0 ? (bytes * 8) / ms / 1000 : Infinity
  }

  /** Slow, or a connection that asked to save data. */
  slow(): boolean {
    if ((navigator as Navigator & { connection?: { saveData?: boolean } }).connection?.saveData) return true
    const mbit = this.mbit()
    return mbit != null && mbit < SLOW_MBIT
  }
}

export const line = new Line()

/** The width to ask for a page at that is drawn at `px` device pixels and `has` in its file; 0: as it is. */
export function copyFor(px: number, has: number): number {
  const w = serverWidth(Math.max(1, Math.round(px)))
  return w <= WIDEST && w < has * 0.85 ? w : 0
}
/** The widest copy the server makes of a page. */
const WIDEST = 1920

if (typeof PerformanceObserver === 'function' && PerformanceObserver.supportedEntryTypes?.includes('resource'))
  new PerformanceObserver((list) => {
    for (const e of list.getEntries() as PerformanceResourceTiming[])
      // (0 bytes: it was kept, and never came over the line.)
      if (/\/v1\/manga\/(art|backs|volumes)\//.test(e.name) && e.transferSize > 0) line.add(e.responseStart, e.responseEnd, e.transferSize)
  }).observe({ type: 'resource', buffered: true })
