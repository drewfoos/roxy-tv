import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import type { PageSize } from '../api/manga'
import { lessMotionAsked } from '../music/motion'
import { PageImage } from './PageImage'
import type { PagesHandle } from './Paged'

/** The pages in the window, and those near enough to be got ready: the first and the last of each. */
export interface Near {
  seen: [number, number]
  near: [number, number]
}

/** The line across the window that says which page one is at, from its top. */
const LINE = 0.4

/**
 * The pages under each other, scrolled: a webtoon's pieces without a seam, a book's pages
 * with a little room between. Every box has its size from the start, so the place does
 * not jump as pictures land; only those near the window hold a picture.
 */
export function Strip({
  pages,
  width,
  seams,
  goTo,
  urlOf,
  may,
  onNear,
  onPage,
  onPress,
  onShape,
  handle,
  end,
}: {
  pages: PageSize[]
  width: number
  /** Room between the pages. */
  seams: boolean
  /** A page to go to; a new object each time it is asked. `resume`: where one was, not the start of something. */
  goTo: { page: number; resume?: boolean }
  urlOf: (n: number) => string
  /** Whether a page may be fetched yet: those in the window go first (lane.ts). */
  may: (n: number) => boolean
  /** The pages in the window, and those near it, first and last. */
  onNear: (near: Near) => void
  /** The page one is at; `moved`: by scrolling there, not by being put there. */
  onPage: (n: number, moved: boolean) => void
  onPress: () => void
  onShape: (n: number, w: number, h: number) => void
  handle: { current: PagesHandle | null }
  end: ReactNode
}) {
  const box = useRef<HTMLDivElement>(null)
  const list = useRef<HTMLDivElement>(null)
  const [near, setNear] = useState<[number, number]>([goTo.page - 1, goTo.page + 2])
  const place = useRef({ page: goTo.page, part: 0 })
  const said = useRef(goTo.page)

  const child = (n: number) => list.current?.children[n] as HTMLElement | undefined
  /** The page a height of the list is in (their tops only grow: looked up by halves). */
  const pageAt = useCallback(
    (y: number) => {
      let lo = 0
      let hi = pages.length - 1
      while (lo < hi) {
        const mid = (lo + hi + 1) >> 1
        if ((child(mid)?.offsetTop ?? 0) <= y) lo = mid
        else hi = mid - 1
      }
      return lo
    },
    [pages.length],
  )
  const tell = useRef(onPage)
  tell.current = onPage
  const tellNear = useRef(onNear)
  tellNear.current = onNear
  const nearSaid = useRef('')
  const look = useCallback((moved = true) => {
    const el = box.current
    if (!el) return
    const top = el.scrollTop
    const view = el.clientHeight || 1
    const line = top + view * LINE
    const n = pageAt(line)
    const c = child(n)
    place.current = { page: n, part: c ? (line - c.offsetTop) / (c.offsetHeight || 1) : 0 }
    const from = pageAt(top - view * 1.5)
    const to = pageAt(top + view * 4)
    setNear((was) => (was[0] === from && was[1] === to ? was : [from, to]))
    const seen: [number, number] = [pageAt(top), pageAt(top + view - 1)]
    const say = [...seen, from, to].join()
    if (say !== nearSaid.current) {
      nearSaid.current = say
      tellNear.current({ seen, near: [from, to] })
    }
    if (n !== said.current) {
      said.current = n
      tell.current(n, moved)
    }
  }, [pageAt])

  // Asked to go to a page: its top at the top of the window.
  useLayoutEffect(() => {
    const el = box.current
    const c = child(goTo.page)
    if (!el || !c) return
    said.current = goTo.page
    // Come back to, a page is put where it counts as the one being read: put at the top, a
    // strip of short pieces was some pages further on each time it was opened.
    el.scrollTop = goTo.page === 0 ? 0 : c.offsetTop - (goTo.resume ? el.clientHeight * LINE - 1 : 0)
    look(false)
  }, [goTo, look])

  // Another width, another shape of a page: the place in the page stays where it was.
  useLayoutEffect(() => {
    const el = box.current
    const c = child(place.current.page)
    if (!el || !c) return
    const y = c.offsetTop + place.current.part * c.offsetHeight - el.clientHeight * LINE
    if (Math.abs(y - el.scrollTop) > 1) el.scrollTop = Math.max(0, y)
  }, [width, pages])

  useEffect(() => {
    const el = box.current
    if (!el) return
    let asked = 0
    const scrolled = () => {
      asked ||= requestAnimationFrame(() => {
        asked = 0
        look()
      })
    }
    el.addEventListener('scroll', scrolled, { passive: true })
    window.addEventListener('resize', scrolled)
    return () => {
      cancelAnimationFrame(asked)
      el.removeEventListener('scroll', scrolled)
      window.removeEventListener('resize', scrolled)
    }
  }, [look])

  useEffect(() => {
    handle.current = {
      scroll: (dir) => {
        const el = box.current
        if (!el) return false
        const room = dir > 0 ? el.scrollTop + el.clientHeight < el.scrollHeight - 2 : el.scrollTop > 2
        if (room) el.scrollBy({ top: dir * el.clientHeight * 0.85, behavior: lessMotionAsked() ? 'auto' : 'smooth' })
        return room
      },
      zoom: () => {},
    }
    return () => {
      handle.current = null
    }
  })

  // A press that did not scroll shows or hides the controls.
  const down = useRef<{ x: number; y: number; top: number } | null>(null)
  return (
    <div
      ref={box}
      className="mrstrip"
      tabIndex={-1}
      onPointerDown={(e) => {
        down.current = e.button === 0 && !(e.target as Element).closest('button, a, input') ? { x: e.clientX, y: e.clientY, top: box.current?.scrollTop ?? 0 } : null
      }}
      onPointerUp={(e) => {
        const d = down.current
        down.current = null
        if (d && Math.hypot(e.clientX - d.x, e.clientY - d.y) < 8 && Math.abs((box.current?.scrollTop ?? 0) - d.top) < 4) onPress()
      }}
      onPointerCancel={() => (down.current = null)}
    >
      <div ref={list} className={'mrstrip__pages' + (seams ? ' mrstrip__pages--seams' : '')} style={{ maxWidth: width }}>
        {pages.map(([w, h], n) => {
          const now = n >= near[0] && n <= near[1] && may(n)
          return <PageImage key={n} number={n + 1} src={now ? urlOf(n) : ''} now={now} onShape={onShape} style={{ aspectRatio: w > 0 && h > 0 ? `${w} / ${h}` : '7 / 10' }} />
        })}
      </div>
      {end}
    </div>
  )
}
