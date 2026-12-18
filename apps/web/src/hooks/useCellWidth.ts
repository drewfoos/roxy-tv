import { useLayoutEffect, useState, type RefObject } from 'react'

/**
 * The width a grid draws each of its cells at, in CSS pixels, so its pictures are asked for
 * at that width (`px()` makes it device pixels and the server's step at or above it is
 * sent). Read from the grid's first cell before the page is painted, and again when the
 * grid changes size; `fallback` while no cell has a width (nothing in the grid yet).
 * `contents` is what the grid shows: a new list is measured again.
 *
 * A grid of `minmax(..., 1fr)` columns draws its cells wider than their least width: My
 * Lists asked for 320 px pictures for cards drawn 390-420 px wide on a desktop window (a
 * smaller picture stretched), and for 960 px ones on a phone's two columns of ~175 px.
 */
export function useCellWidth(grid: RefObject<HTMLElement | null>, fallback: number, contents: unknown): number {
  const [width, setWidth] = useState<number | null>(null)
  useLayoutEffect(() => {
    const el = grid.current
    if (!el) return
    const measure = () => {
      const w = el.firstElementChild?.getBoundingClientRect().width ?? 0
      setWidth(w > 0 ? Math.round(w) : null)
    }
    measure()
    const watch = new ResizeObserver(measure)
    watch.observe(el)
    return () => watch.disconnect()
  }, [grid, contents])
  return width ?? fallback
}
