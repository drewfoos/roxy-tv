import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import type { MangaDirection, PageSize } from '../api/manga'
import { lessMotionAsked } from '../music/motion'
import { Leaf, type LeafHandle } from './Leaf'
import { ratio, turning } from './turning'
import type { Look } from './look'
import { PageImage } from './PageImage'

/** What the reader's keys do to the pages on screen. */
export interface PagesHandle {
  /** Scrolls on by most of a screen; false when there is nothing further that way. */
  scroll: (dir: 1 | -1) => boolean
  zoom: (step: 1 | -1 | 0) => void
}

const ZOOM_MOST = 5
/** How far a finger goes before it is a swipe and no longer a tap. */
const SLOP = 8

/**
 * Pages turned one opening at a time. The openings stand beside each other on a track,
 * the next at the left for a book read from right to left; the ones on either side are
 * there already, so a turn slides over to a page that is drawn; or the page goes over like
 * paper (Leaf), in the hand of the finger that turns it. A finger drags the track;
 * two fingers, the wheel with Ctrl, or a double press in the middle zoom.
 */
export function Paged({
  openings,
  pages,
  at,
  direction,
  fit,
  turn,
  size,
  urlOf,
  may,
  onZoom,
  onTurn,
  onMiddle,
  onShape,
  handle,
  end,
}: {
  openings: number[][]
  pages: PageSize[]
  /** The opening on screen; openings.length is the card after the last. */
  at: number
  direction: MangaDirection
  fit: 'page' | 'width'
  turn: Look['turn']
  size: { w: number; h: number }
  urlOf: (n: number) => string
  /** Whether a page may be fetched yet: those on screen go first (lane.ts). */
  may: (n: number) => boolean
  /** Looked at closely. */
  onZoom: () => void
  /** 1 onwards, -1 back; false when there is nowhere to go. */
  onTurn: (dir: 1 | -1) => boolean
  onMiddle: () => void
  onShape: (n: number, w: number, h: number) => void
  handle: { current: PagesHandle | null }
  end: ReactNode
}) {
  const stage = useRef<HTMLDivElement>(null)
  const track = useRef<HTMLDivElement>(null)
  const view = useRef({ s: 1, x: 0, y: 0 })
  const [zoomed, setZoomed] = useState(false)
  // The way the next opening lies: +1 to the right, -1 to the left.
  const side = direction === 'rtl' ? -1 : 1
  const base = -at * side * 100
  const last = useRef({ at, side, w: size.w })
  // A page going over: from the opening `low` to the one after it, starting there (0) or here (1).
  const paper = turn === 'paper' && fit === 'page' && !lessMotionAsked()
  const [going, setGoing] = useState<{ low: number; start: 0 | 1; key: number } | null>(null)
  const leaf = useRef<LeafHandle>(null)
  const held = useRef(false) // by a finger
  // Down: the reader's own page shows below it, and it goes a moment later, when that one is painted.
  const [settled, setSettled] = useState(false)
  const lying = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  useEffect(() => () => clearTimeout(lying.current), [])
  const raise = (next: { low: number; start: 0 | 1 }) => {
    clearTimeout(lying.current)
    setSettled(false)
    setGoing({ ...next, key: performance.now() })
  }
  const layDown = () => {
    held.current = false
    setSettled(true)
    clearTimeout(lying.current)
    lying.current = setTimeout(() => setGoing(null), 70)
  }
  const turns = (low: number) => paper && low >= 0 && low + 1 < openings.length
  const over = going && going.low + 1 < openings.length ? going : null
  const turningNow = useMemo(() => (over ? turning(openings[over.low], openings[over.low + 1], pages, direction, size) : null), [over, openings, pages, direction, size])

  const put = useCallback((percent: number, px: number, moving: boolean) => {
    const el = track.current
    if (!el) return
    el.style.transition = moving ? '' : 'none'
    el.style.transform = `translate3d(calc(${percent}% + ${px}px), 0, 0)`
  }, [])
  const current = () => track.current?.querySelector<HTMLElement>('.mrslide--on') ?? null

  // Its place, set by hand: a finger moves it between two drawings of React's.
  useLayoutEffect(() => {
    const was = last.current
    const one = Math.abs(at - was.at) === 1 && was.side === side && was.w === size.w
    const low = Math.min(at, was.at)
    const leafs = one && turns(low)
    put(base, 0, one && !leafs && turn !== 'none' && !lessMotionAsked())
    // Turned by a finger it is down already; else it goes over now, to be let go of at the other side.
    if (held.current && leafs) layDown()
    else if (leafs) raise({ low, start: at > was.at ? 0 : 1 })
    else setGoing(null)
    held.current = false
    last.current = { at, side, w: size.w }
    current()?.scrollTo?.(0, 0)
  }, [at, base, side, turn, size.w, put]) // eslint-disable-line react-hooks/exhaustive-deps
  useLayoutEffect(() => {
    if (!going || held.current) return
    leaf.current?.run(going.start ? 0 : 1, layDown)
  }, [going]) // eslint-disable-line react-hooks/exhaustive-deps

  // ---- zoom ----
  const apply = useCallback(
    (v: { s: number; x: number; y: number }) => {
      const inner = current()?.querySelector<HTMLElement>('.mrslide__in')
      if (!inner) return
      const s = Math.min(ZOOM_MOST, Math.max(1, v.s))
      // Never past the edges: what is larger than the window covers it, what is not stays centred.
      const hold = (off: number, box: number, inside: number) => {
        const slack = (inside * s - box) / 2
        return slack <= 0 ? 0 : Math.max(-slack, Math.min(slack, off))
      }
      view.current = s === 1 ? { s: 1, x: 0, y: 0 } : { s, x: hold(v.x, size.w, inner.offsetWidth), y: hold(v.y, size.h, inner.offsetHeight) }
      const n = view.current
      inner.style.transform = n.s === 1 ? '' : `translate(${n.x}px, ${n.y}px) scale(${n.s})`
      setZoomed(n.s > 1)
    },
    [size.w, size.h],
  )
  /** Zooms to `s`, the point (from the window's middle) staying where it is. */
  const zoomAt = useCallback(
    (s: number, px: number, py: number) => {
      const v = view.current
      const to = Math.min(ZOOM_MOST, Math.max(1, s))
      const k = to / v.s
      apply({ s: to, x: px - (px - v.x) * k, y: py - (py - v.y) * k })
    },
    [apply],
  )
  useEffect(() => {
    if (zoomed) onZoom()
  }, [zoomed, onZoom])
  // Turned, or the window changed: whole again.
  useLayoutEffect(() => {
    track.current?.querySelectorAll<HTMLElement>('.mrslide__in').forEach((el) => (el.style.transform = ''))
    view.current = { s: 1, x: 0, y: 0 }
    setZoomed(false)
  }, [at, size.w, size.h, fit, openings])

  const canScroll = (dir: 1 | -1) => {
    const el = current()
    if (!el || view.current.s > 1) return false
    return dir > 0 ? el.scrollTop + el.clientHeight < el.scrollHeight - 2 : el.scrollTop > 2
  }
  useEffect(() => {
    handle.current = {
      scroll: (dir) => {
        if (!canScroll(dir)) return false
        current()?.scrollBy({ top: dir * size.h * 0.85, behavior: lessMotionAsked() ? 'auto' : 'smooth' })
        return true
      },
      zoom: (step) => zoomAt(step === 0 ? 1 : view.current.s * (step > 0 ? 1.4 : 1 / 1.4), 0, 0),
    }
    return () => {
      handle.current = null
    }
  })

  // ---- the wheel ----
  const live = useRef({ onTurn, canScroll, zoomAt, apply })
  live.current = { onTurn, canScroll, zoomAt, apply }
  useEffect(() => {
    const el = stage.current
    if (!el) return
    let gone = 0
    let turned = 0
    let lastAt = 0
    const wheel = (e: WheelEvent) => {
      const now = performance.now()
      if (e.ctrlKey) {
        e.preventDefault()
        const box = el.getBoundingClientRect()
        live.current.zoomAt(view.current.s * Math.exp(-e.deltaY * (e.deltaMode ? 0.05 : 0.0025)), e.clientX - box.left - box.width / 2, e.clientY - box.top - box.height / 2)
        return
      }
      if (view.current.s > 1) {
        e.preventDefault()
        const v = view.current
        live.current.apply({ s: v.s, x: v.x - e.deltaX, y: v.y - e.deltaY })
        return
      }
      const by = Math.abs(e.deltaY) >= Math.abs(e.deltaX) ? e.deltaY : 0
      if (!by) return
      const dir = by > 0 ? 1 : -1
      if (live.current.canScroll(dir)) {
        gone = 0
        turned = now // the scroll's own run-out does not turn the page at its end
        return
      }
      e.preventDefault()
      // One turn a push: a touchpad goes on sending for most of a second.
      if (now - lastAt > 180) gone = 0
      lastAt = now
      if (now - turned < 320) return
      gone += e.deltaMode ? by * 40 : by
      if (Math.abs(gone) < 60) return
      gone = 0
      turned = now
      live.current.onTurn(dir)
    }
    el.addEventListener('wheel', wheel, { passive: false })
    return () => el.removeEventListener('wheel', wheel)
  }, [])

  // ---- fingers and the mouse ----
  const down = useRef<{ points: Map<number, { x: number; y: number }>; x: number; y: number; t: number; mode: 'none' | 'swipe' | 'pan' | 'pinch' | 'over'; from: { s: number; x: number; y: number }; gap: number; mx: number; my: number } | null>(null)
  const middle = useRef<{ timer: ReturnType<typeof setTimeout>; x: number; y: number } | null>(null)
  useEffect(() => () => void (middle.current && clearTimeout(middle.current.timer)), [])
  const fromMiddle = (x: number, y: number) => {
    const b = stage.current?.getBoundingClientRect()
    return b ? [x - b.left - b.width / 2, y - b.top - b.height / 2] : [0, 0]
  }
  const press = (e: React.PointerEvent) => {
    if ((e.target as Element).closest('button, a, input')) return
    if (e.pointerType === 'mouse' && e.button !== 0) return
    const d = down.current
    if (d) {
      d.points.set(e.pointerId, { x: e.clientX, y: e.clientY })
      if (d.points.size === 2) {
        const [a, b] = [...d.points.values()]
        d.mode = 'pinch'
        d.gap = Math.hypot(a.x - b.x, a.y - b.y) || 1
        d.from = { ...view.current }
        ;[d.mx, d.my] = fromMiddle((a.x + b.x) / 2, (a.y + b.y) / 2)
        put(base, 0, true)
      }
      return
    }
    down.current = { points: new Map([[e.pointerId, { x: e.clientX, y: e.clientY }]]), x: e.clientX, y: e.clientY, t: performance.now(), mode: 'none', from: { ...view.current }, gap: 1, mx: 0, my: 0 }
  }
  const move = (e: React.PointerEvent) => {
    const d = down.current
    if (!d?.points.has(e.pointerId)) return
    d.points.set(e.pointerId, { x: e.clientX, y: e.clientY })
    if (d.mode === 'pinch') {
      const [a, b] = [...d.points.values()]
      if (!b) return
      const s = Math.min(ZOOM_MOST, Math.max(1, d.from.s * (Math.hypot(a.x - b.x, a.y - b.y) / d.gap)))
      const [mx, my] = fromMiddle((a.x + b.x) / 2, (a.y + b.y) / 2)
      const k = s / d.from.s
      apply({ s, x: mx - (d.mx - d.from.x) * k, y: my - (d.my - d.from.y) * k })
      return
    }
    const dx = e.clientX - d.x
    const dy = e.clientY - d.y
    if (d.mode === 'none' && Math.hypot(dx, dy) > SLOP) {
      d.mode = view.current.s > 1 ? 'pan' : e.pointerType !== 'mouse' && Math.abs(dx) > Math.abs(dy) ? 'swipe' : 'over'
      if (d.mode !== 'over') stage.current?.setPointerCapture?.(e.pointerId)
    }
    if (d.mode === 'pan') apply({ s: view.current.s, x: d.from.x + dx, y: d.from.y + dy })
    if (d.mode === 'swipe') {
      // Nothing further that way: it gives a little and no more.
      const dir = dx * side < 0 ? 1 : -1
      const wall = dir < 0 ? at === 0 : at >= openings.length
      const low = dir > 0 ? at : at - 1
      if (turns(low)) {
        put(base, 0, false)
        const start = dir > 0 ? 0 : 1
        const far = Math.min(0.98, Math.abs(dx) / (size.w * 0.8))
        held.current = true
        if (going?.low !== low || going.start !== start || settled) raise({ low, start })
        else leaf.current?.put(start ? 1 - far : far)
        return
      }
      if (going) setGoing(null)
      held.current = false
      put(base, wall ? dx / 4 : dx, false)
    }
  }
  const lift = (e: React.PointerEvent) => {
    const d = down.current
    if (!d?.points.has(e.pointerId)) return
    d.points.delete(e.pointerId)
    if (d.mode === 'pinch') {
      if (d.points.size === 0) down.current = null
      return
    }
    down.current = null
    const dx = e.clientX - d.x
    const quick = performance.now() - d.t
    if (d.mode === 'swipe') {
      const dir = dx * side < 0 ? 1 : -1
      const far = Math.abs(dx) > size.w * 0.22 || (Math.abs(dx) > 30 && Math.abs(dx) / quick > 0.35)
      const off = e.type === 'pointercancel' || !far
      if (held.current && going) {
        // It goes on from where the finger left it, over or back.
        const to = (going.start ? !off : off) ? 0 : 1
        leaf.current?.run(to, () => {
          if (off || !onTurn(dir)) layDown()
        })
        return
      }
      if (off) held.current = false
      if (off || !onTurn(dir)) put(base, 0, true)
      return
    }
    if (d.mode !== 'none' || e.type === 'pointercancel' || quick > 600) return
    const [mx, my] = fromMiddle(e.clientX, e.clientY)
    const third = size.w * (size.w < 700 ? 0.18 : 0.2)
    if (view.current.s === 1 && Math.abs(mx) > third) {
      onTurn(mx * side > 0 ? 1 : -1)
      return
    }
    // In the middle: twice zooms in or out, once shows the controls (a moment later, since
    // the first of two presses is a press too).
    const m = middle.current
    if (m) {
      clearTimeout(m.timer)
      middle.current = null
      if (Math.hypot(m.x - mx, m.y - my) < 40) {
        if (view.current.s > 1) apply({ s: 1, x: 0, y: 0 })
        else zoomAt(2.2, mx, my)
        return
      }
    }
    middle.current = {
      x: mx,
      y: my,
      timer: setTimeout(() => {
        middle.current = null
        onMiddle()
      }, 230),
    }
  }

  const shown = [at - 1, at, at + 1].filter((i) => i >= 0 && i <= openings.length)
  return (
    <div ref={stage} className={'mrstage mrstage--' + fit + (zoomed ? ' mrstage--zoomed' : '')} data-direction={direction} onPointerDown={press} onPointerMove={move} onPointerUp={lift} onPointerCancel={lift}>
      <div className={'mrtrack' + (over && !settled ? ' mrtrack--under' : '')} ref={track}>
        {shown.map((i) => (
          <div key={i === openings.length ? 'end' : i} className={'mrslide' + (i === at ? ' mrslide--on' : '')} style={{ transform: `translateX(${i * side * 100}%)` }} inert={i !== at}>
            {i === openings.length ? end : <Opening opening={openings[i]} pages={pages} direction={direction} fit={fit} size={size} urlOf={urlOf} may={may} onShape={onShape} />}
          </div>
        ))}
      </div>
      {over && turningNow && <Leaf key={over.key} ref={leaf} turning={turningNow} start={over.start} urlOf={urlOf} />}
    </div>
  )
}

/** How high the pages of an opening are drawn; `wide`: their widths together, at a height of one. */
export function heightOf(wide: number, size: { w: number; h: number }, fit: 'page' | 'width'): number {
  const byWidth = size.w / wide
  return Math.floor(fit === 'page' ? Math.min(size.h, byWidth) : byWidth)
}

/** The pages of one opening, at one height, side by side without a seam. */
function Opening({ opening, pages, direction, fit, size, urlOf, may, onShape }: { opening: number[]; pages: PageSize[]; direction: MangaDirection; fit: 'page' | 'width'; size: { w: number; h: number }; urlOf: (n: number) => string; may: (n: number) => boolean; onShape: (n: number, w: number, h: number) => void }) {
  const wide = opening.reduce((sum, n) => sum + ratio(pages[n]), 0)
  const height = heightOf(wide, size, fit)
  return (
    <div className="mrslide__in" style={{ flexDirection: direction === 'rtl' ? 'row-reverse' : 'row' }}>
      {opening.map((n) => (
        <PageImage key={n} number={n + 1} src={urlOf(n)} now={may(n)} onShape={onShape} style={{ height, width: height * ratio(pages[n]) }} />
      ))}
    </div>
  )
}
