// A song drawn as its own shape, to seek on: the levels the server works out for a file
// (how loud it is from its start to its end) brought to a row of bars.

/** How many bars a shape is drawn with. */
export const WAVE_BARS = 120

/** The least a bar is tall (of 1): silence is a thin line, not a hole. */
export const WAVE_FLOOR = 0.04

/**
 * The server's levels (0 to 255) as `count` bars from the floor to 1, each the mean of
 * the levels it covers. Without levels (not read yet, or the file gives none): a row of
 * the least bars, which is the plain line the shape takes the place of.
 */
export function waveBars(levels: number[] | null | undefined, count = WAVE_BARS): number[] {
  if (!levels || levels.length === 0) return Array.from({ length: count }, () => WAVE_FLOOR)
  return Array.from({ length: count }, (_, i) => {
    const from = Math.floor((i * levels.length) / count)
    const to = Math.max(from + 1, Math.floor(((i + 1) * levels.length) / count))
    let sum = 0
    let n = 0
    for (let k = from; k < to && k < levels.length; k++) {
      sum += Math.max(0, Math.min(255, levels[k]))
      n++
    }
    return Math.max(WAVE_FLOOR, n ? sum / n / 255 : 0)
  })
}

/**
 * The bars as one SVG path, for a drawing `bars.length` wide and 100 high: each bar
 * around the middle line, a little narrower than its place.
 */
export function wavePath(bars: number[]): string {
  return bars
    .map((v, i) => {
      const h = Math.max(1, Math.min(1, v) * 100)
      const y = (100 - h) / 2
      return `M${(i + 0.2).toFixed(1)} ${y.toFixed(1)}h0.6v${h.toFixed(1)}h-0.6z`
    })
    .join('')
}
