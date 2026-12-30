import { useLayoutEffect, useRef, useState, type ReactNode } from 'react'

/** How far under the window things are made ready before they are scrolled to. */
const AHEAD = 1200

const canSee = () => typeof IntersectionObserver !== 'undefined'

/**
 * How many of a long list's `count` items are drawn: the `first` ones, and more as the end of
 * them comes near. What is not drawn yet is a blank about as tall as it will be (`rest`, put
 * after the last item, in the same parent), so the scroll bar is right and a page come back
 * to stands where it was. (Eight hundred songs drawn at once kept a slow computer busy for
 * many seconds at every press of the tab, for the dozen in sight.) Where nothing can be
 * observed, all are drawn.
 *
 * `of` is what is listed, by identity: another list (another order) looked at from its top
 * starts over with its first ones.
 */
export function useGrowing(of: unknown, count: number, first: number): { shown: number; rest: ReactNode } {
  const [drawn, setDrawn] = useState(first)
  const last = useRef(of)
  let shown = drawn
  if (last.current !== of) {
    last.current = of
    if (shown > first && window.scrollY < 600) {
      shown = first
      setDrawn(first)
    }
  }
  const all = !canSee() || shown >= count
  const blank = useRef<HTMLDivElement>(null)
  // Before it is painted: a page come back to is put where it was at once.
  useLayoutEffect(() => {
    const el = blank.current
    const items = el?.parentElement ? (Array.from(el.parentElement.children) as HTMLElement[]).filter((c) => c !== el) : []
    if (all || !el || !items.length) return
    // One item's share of the height (in a grid, a row's height over those that stand in it).
    const each = Math.max(1, (items[items.length - 1].getBoundingClientRect().bottom - items[0].getBoundingClientRect().top) / shown)
    el.style.height = Math.round(each * (count - shown)) + 'px'
    const grow = () => {
      const missing = window.innerHeight + AHEAD - el.getBoundingClientRect().top
      if (missing > 0) setDrawn((n) => Math.max(n, shown + Math.max(24, Math.ceil(missing / each))))
    }
    // The blank is in the window already (a tall window, small tiles): never painted.
    if (el.getBoundingClientRect().top < window.innerHeight) return grow()
    const seen = new IntersectionObserver((es) => es.some((e) => e.isIntersecting) && grow(), { rootMargin: `${AHEAD}px 0px` })
    seen.observe(el)
    return () => seen.disconnect()
  }, [all, count, shown, of])
  return all ? { shown: count, rest: null } : { shown, rest: <div ref={blank} className="mrest" aria-hidden="true" /> }
}

/** What stands well under the window: drawn when it comes near, until then a blank about as tall (`height`, CSS). */
export function Later({ height, children }: { height: string; children: ReactNode }) {
  const [near, setNear] = useState(() => !canSee())
  const blank = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const el = blank.current
    if (near || !el) return
    if (el.getBoundingClientRect().top < window.innerHeight) return setNear(true)
    const seen = new IntersectionObserver((es) => es.some((e) => e.isIntersecting) && setNear(true), { rootMargin: '600px 0px' })
    seen.observe(el)
    return () => seen.disconnect()
  }, [near])
  return near ? children : <div ref={blank} style={{ height }} aria-hidden="true" />
}
