import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react'
import type { MusicTrack } from '../api/music'
import { IconPause, IconPlay } from '../components/Icons'
import { CRATE_SIDE, goesRound, indexAt, placeOf, placesFrom, restOf } from './cratePlaces'
import { Cover } from './Parts'
import { holdPointer } from './pointer'
import { Vinyl } from './Vinyl'

/** How far a pointer moves before it is dragging the crate and not pressing a record. */
const DRAG_FROM = 6

/**
 * Songs as records in a crate: dragged, thrown, scrolled sideways, stepped through with the
 * arrow keys. A press on one at the side brings it to the middle, a press on the one in the
 * middle plays it (`onPlay`). `at` is the owner's: which one is looked at.
 */
export function Crate({ tracks, at, onAt, onPlay, playingId, label }: { tracks: MusicTrack[]; at: number; onAt: (i: number) => void; onPlay: () => void; playingId: string | null; label: string }) {
  const box = useRef<HTMLDivElement>(null)
  const drag = useRef<{ id: number; x: number; from: number; now: number; t: number; speed: number; moving: boolean } | null>(null)
  const [held, setHeld] = useState(false)
  /** The press that ends a drag is no press on the record it ends over. */
  const dragged = useRef(false)

  const put = (to: number) => {
    const el = box.current
    if (!el) return
    for (const r of Array.from(el.children) as HTMLElement[]) {
      const p = placeOf(placesFrom(Number(r.dataset.i), to, tracks.length))
      r.style.transform = `translate3d(calc(var(--crate) * ${p.x.toFixed(4)}), 0, calc(var(--crate) * ${p.z.toFixed(4)})) rotateY(${p.turn.toFixed(2)}deg)`
      r.style.opacity = p.opacity.toFixed(3)
      r.style.zIndex = String(p.layer)
      r.style.setProperty('--dim', p.dim.toFixed(3))
      r.style.visibility = p.opacity <= 0 ? 'hidden' : ''
    }
  }
  // (Before it is painted, and again when what is in it changes.)
  useLayoutEffect(() => {
    if (!drag.current?.moving) put(at)
  }, [at, tracks]) // eslint-disable-line react-hooks/exhaustive-deps

  const now = useRef({ at, onAt, count: tracks.length })
  now.current = { at, onAt, count: tracks.length }

  // A wheel or a trackpad moved sideways goes through it; up and down stays the page's.
  useEffect(() => {
    const el = box.current
    if (!el) return
    let sum = 0
    let last = 0
    const wheel = (e: WheelEvent) => {
      const by = e.shiftKey && !e.deltaX ? e.deltaY : e.deltaX
      if (Math.abs(by) <= Math.abs(e.shiftKey ? 0 : e.deltaY)) return
      e.preventDefault()
      if (e.timeStamp - last > 250) sum = 0
      last = e.timeStamp
      sum += by
      if (Math.abs(sum) < 60) return
      const { at, onAt, count } = now.current
      onAt(indexAt(at + Math.sign(sum), count))
      sum = 0
    }
    el.addEventListener('wheel', wheel, { passive: false })
    return () => el.removeEventListener('wheel', wheel)
  }, [])

  const down = (e: PointerEvent) => {
    dragged.current = false
    if (e.button !== 0) return
    drag.current = { id: e.pointerId, x: e.clientX, from: at, now: at, t: e.timeStamp, speed: 0, moving: false }
  }
  const move = (e: PointerEvent) => {
    const d = drag.current
    if (!d || e.pointerId !== d.id) return
    const dx = e.clientX - d.x
    if (!d.moving) {
      if (Math.abs(dx) < DRAG_FROM) return
      d.moving = true
      dragged.current = true
      setHeld(true)
      holdPointer(e.currentTarget, e.pointerId)
    }
    const size = (box.current?.firstElementChild as HTMLElement | null)?.offsetWidth || 300
    const free = d.from - dx / (size * 0.5)
    const to = goesRound(tracks.length) ? free : Math.max(-0.4, Math.min(tracks.length - 0.6, free))
    const dt = Math.max(1, e.timeStamp - d.t)
    d.speed = d.speed * 0.6 + (((to - d.now) / dt) * 1000) * 0.4
    d.now = to
    d.t = e.timeStamp
    put(to)
  }
  const up = (e: PointerEvent) => {
    const d = drag.current
    if (!d || e.pointerId !== d.id) return
    drag.current = null
    if (!d.moving) return
    setHeld(false)
    const rest = restOf(d.now, e.type === 'pointercancel' || e.timeStamp - d.t > 90 ? 0 : d.speed, tracks.length)
    if (rest === at) requestAnimationFrame(() => put(rest))
    else onAt(rest)
  }
  const step = (e: KeyboardEvent) => {
    const to = e.key === 'ArrowLeft' ? at - 1 : e.key === 'ArrowRight' ? at + 1 : e.key === 'Home' ? 0 : e.key === 'End' ? tracks.length - 1 : null
    if (to == null) return
    e.preventDefault()
    const i = indexAt(to, tracks.length)
    onAt(i)
    box.current?.querySelector<HTMLElement>(`[data-i="${i}"] .mrec__hit`)?.focus({ preventScroll: true })
  }

  return (
    <div className={'mcrate' + (held ? ' mcrate--held' : '')} role="group" aria-label={label} onPointerDown={down} onPointerMove={move} onPointerUp={up} onPointerCancel={up} onKeyDown={step}>
      <div className="mcrate__in" ref={box}>
        {tracks.map((t, i) => {
          const middle = i === at
          const playing = playingId === t.id
          return (
            <div key={t.id} data-i={i} className={'mrec' + (middle ? ' mrec--at' : '') + (playing ? ' mrec--playing' : '')}>
              {middle && <Vinyl art={t.art} turning={playing} />}
              <button
                type="button"
                className="mrec__hit"
                tabIndex={middle ? 0 : -1}
                aria-label={(middle ? (playing ? 'Pause ' : 'Play ') : 'Look at ') + t.title}
                onClick={() => {
                  if (dragged.current) return
                  if (middle) onPlay()
                  else onAt(i)
                }}
              >
                {/* (The ones that are not in sight ask for no picture.) */}
                <Cover art={Math.abs(placesFrom(i, at, tracks.length)) <= CRATE_SIDE + 1 ? t.art : undefined} size={360} />
                <span className="mrec__dim" />
                {middle && <span className="mrec__play">{playing ? <IconPause size={34} /> : <IconPlay size={34} />}</span>}
              </button>
            </div>
          )
        })}
      </div>
    </div>
  )
}
