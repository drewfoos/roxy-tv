import { useImperativeHandle, useLayoutEffect, useMemo, useRef, type ReactNode, type Ref } from 'react'
import type { Piece, Turning } from './turning'

/** Strips the paper bends in. */
const STRIPS = 12
const TURN_MS = 620

export interface LeafHandle {
  /** The page is this far over, from 0 to 1. */
  put: (t: number) => void
  /** It goes on to 0 or 1 by itself. */
  run: (to: 0 | 1, done: () => void) => void
}

const ease = (t: number) => (t < 0.5 ? 2 * t * t : 1 - (-2 * t + 2) ** 2 / 2)

/**
 * A page's picture, or the part of it from `from` to `to`, filling its box. A background and
 * not an <img> cut off at the sides: each strip is a layer as large as all of its picture
 * then, two dozen of them filled the browser's memory for layers and the page lost its foot.
 */
function pictured(piece: Pick<Piece, 'n' | 'from' | 'to'>, urlOf: (n: number) => string): React.CSSProperties {
  const part = piece.to - piece.from
  return { backgroundImage: `url("${urlOf(piece.n)}")`, backgroundSize: `${100 / part}% 100%`, backgroundPosition: part < 1 ? `${(100 * piece.from) / (1 - part)}% 0` : '0 0' }
}

const Lying = ({ pieces, urlOf }: { pieces: Piece[]; urlOf: (n: number) => string }) =>
  pieces.map((p) => (
    <span key={`${p.n}-${p.from}`} className="mrpiece" style={{ left: p.x, top: p.y, width: p.w, height: p.h, ...pictured(p, urlOf) }} />
  ))

/**
 * A page of paper going over. It is cut into strips, each hung on the one before it and
 * bent a little further, so the free edge trails behind the hand; what lies under it is
 * drawn here too, and the reader's own pages wait hidden until it is down.
 */
export function Leaf({ turning: t, start, urlOf, ref }: { turning: Turning; start: 0 | 1; urlOf: (n: number) => string; ref: Ref<LeafHandle> }) {
  const leaf = useRef<HTMLSpanElement>(null)
  const shade = useRef<HTMLSpanElement>(null)
  const now = useRef<number>(start)
  const frame = useRef(0)
  const put = (at: number) => {
    now.current = at
    const el = leaf.current
    if (!el) return
    const up = Math.sin(Math.PI * at)
    const sign = t.hinge === 'right' ? 1 : -1
    // The hinge leads, the edge trails: a bend of up to 80 degrees over the whole page.
    el.style.setProperty('--turn', `${sign * Math.min(180, 180 * at + 38 * up)}deg`)
    el.style.setProperty('--bend', `${(-sign * 80 * up) / STRIPS}deg`)
    el.style.setProperty('--dim', String(0.42 * up))
    // A page that goes away has nowhere to lie down.
    el.style.opacity = t.back ? '1' : String(Math.min(1, Math.max(0, (1 - at) * 2.6)))
    if (shade.current) shade.current.style.opacity = String(0.55 * (1 - at) * Math.min(1, up * 3))
  }
  useLayoutEffect(() => put(now.current), [t]) // eslint-disable-line react-hooks/exhaustive-deps
  // (Only when it goes: the reader is drawn again in the middle of a turn, and the page goes on.)
  useLayoutEffect(() => () => cancelAnimationFrame(frame.current), [])
  useImperativeHandle(ref, () => ({
    put: (at) => {
      cancelAnimationFrame(frame.current)
      put(at)
    },
    run: (to, done) => {
      cancelAnimationFrame(frame.current)
      const from = now.current
      const ms = Math.max(120, TURN_MS * Math.abs(to - from))
      const began = performance.now()
      const step = () => {
        const k = Math.min(1, (performance.now() - began) / ms)
        put(from + (to - from) * (from === 0 || from === 1 ? ease(k) : 1 - (1 - k) ** 2))
        if (k < 1) frame.current = requestAnimationFrame(step)
        else done()
      }
      frame.current = requestAnimationFrame(step)
    },
  }))
  const { front, back, hinge } = t
  const strips = useMemo(() => {
    const w = front.w / STRIPS
    let inner: ReactNode = null
    for (let i = STRIPS - 1; i >= 0; i--) {
      // From the hinge outwards. The front's strip counts from its side, the back's from the other.
      const a = hinge === 'left' ? i : STRIPS - 1 - i
      const b = STRIPS - 1 - a
      const cut = (p: Pick<Piece, 'n' | 'from' | 'to'>, k: number) => ({ n: p.n, from: p.from + ((p.to - p.from) * k) / STRIPS, to: p.from + ((p.to - p.from) * (k + 1)) / STRIPS })
      inner = (
        <span className={'mrstripe' + (i ? '' : ' mrstripe--first')} style={{ width: w + 0.6, [hinge]: i ? w : 0 }}>
          <span className="mrface" style={pictured(cut(front, a), urlOf)} />
          <span className="mrface mrface--back" style={back ? pictured(cut(back, b), urlOf) : undefined} />
          {inner}
        </span>
      )
    }
    return inner
  }, [front, back, hinge, urlOf])
  return (
    <div className={'mrleaf mrleaf--' + hinge} aria-hidden="true">
      <Lying pieces={t.under} urlOf={urlOf} />
      <span ref={shade} className="mrleaf__shade" style={{ left: front.x, top: front.y, width: front.w, height: front.h }} />
      <Lying pieces={t.keep} urlOf={urlOf} />
      <span className="mrleaf__room" style={{ perspectiveOrigin: `${hinge === 'right' ? front.x + front.w : front.x}px 50%` }}>
        <span ref={leaf} className="mrleaf__page" style={{ left: front.x, top: front.y, width: front.w, height: front.h }}>
          {strips}
        </span>
      </span>
    </div>
  )
}
