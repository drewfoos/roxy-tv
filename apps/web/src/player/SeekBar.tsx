import { useEffect, useMemo, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type PointerEvent as ReactPointerEvent } from 'react'
import { api } from '../api/client'
import type { MediaSegment, TrickplayManifest } from '../api/types'
import { holdPointer } from '../music/pointer'
import { chapterAt, type ChapterMark } from './chapters'
import { fmt } from './format'

export interface SeekBarProps {
  sourceId: string
  duration: number
  current: number
  buffered: number
  segments: MediaSegment[]
  /** The file's chapters: a gap in the bar where each begins, its name over the time on hover. */
  chapters?: ChapterMark[]
  trick: TrickplayManifest | null
  onSeek: (t: number) => void
  /** The bar is being dragged, or was let go: the controls stay up while it is. */
  onDrag?: (on: boolean) => void
}

const NO_CHAPTERS: ChapterMark[] = []

/**
 * The bar across the top of the controls: buffered and played, a round thumb, the intro /
 * outro segments, a gap where each chapter begins, and on hover the time (and the
 * chapter's name) with a trickplay still from the sprite sheets. Dragged, the thumb goes
 * with the pointer, wherever it is moved to, and the film goes there when it is let go
 * (asked for all along the way, a film the server converts would be opened again and again).
 */
export function SeekBar({ sourceId, duration, current, buffered, segments, chapters = NO_CHAPTERS, trick, onSeek, onDrag }: SeekBarProps) {
  const ref = useRef<HTMLDivElement>(null)
  // Where the pointer is on the bar, and whether it holds the thumb.
  const [hover, setHover] = useState<{ x: number; t: number } | null>(null)
  const [held, setHeld] = useState(false)
  const barTime = (e: ReactPointerEvent) => {
    const bar = ref.current
    if (!bar || !duration) return null
    const r = bar.getBoundingClientRect()
    const f = Math.max(0, Math.min(1, (e.clientX - r.left) / Math.max(1, r.width)))
    return { x: f * r.width, t: f * duration }
  }
  const holding = useRef(false) // (as it is this moment: a press and its release may come before the bar is drawn again)
  const hold = (on: boolean) => {
    holding.current = on
    setHeld(on)
    onDrag?.(on)
  }
  const giveUp = () => {
    if (!holding.current) return
    hold(false)
    setHover(null)
  }
  const down = (e: ReactPointerEvent) => {
    const h = barTime(e)
    if (!h || e.button > 0) return // (the main button only)
    holdPointer(ref.current!, e.pointerId)
    setHover(h)
    hold(true)
  }
  const up = (e: ReactPointerEvent) => {
    const h = barTime(e)
    if (!holding.current || !h) return
    hold(false)
    // A finger is gone from the bar with its release; a mouse may be beside it by now.
    if (e.pointerType === 'touch' || !ref.current!.matches(':hover')) setHover(null)
    onSeek(h.t)
  }
  // The next episode began under a held thumb: the place it was dragged to was the last one's.
  const giveUpNow = useRef(giveUp)
  giveUpNow.current = giveUp
  useEffect(() => () => giveUpNow.current(), [sourceId])
  const preview = useMemo(() => {
    if (!hover || !trick || trick.count === 0) return null
    const tile = Math.min(trick.count - 1, Math.max(0, Math.floor((hover.t * 1000) / trick.intervalMs)))
    const per = trick.columns * trick.rows
    const sheet = Math.floor(tile / per)
    const col = (tile % per) % trick.columns
    const row = Math.floor((tile % per) / trick.columns)
    return { sheet, x: col * trick.width, y: row * trick.height }
  }, [hover, trick])
  // The bar is a slider for screen readers and the keyboard: arrows move 10 s (as the
  // player's own arrow keys do), Page Up / Down a minute, Home / End to either end. The key
  // stops here, or the player's window-wide shortcuts would seek a second time.
  const onKey = (e: ReactKeyboardEvent) => {
    if (e.ctrlKey || e.metaKey || e.altKey || !duration) return
    const to: Record<string, number> = { ArrowLeft: current - 10, ArrowDown: current - 10, ArrowRight: current + 10, ArrowUp: current + 10, PageDown: current - 60, PageUp: current + 60, Home: 0, End: duration }
    const t = to[e.key]
    if (t === undefined) return
    e.preventDefault()
    e.stopPropagation()
    onSeek(Math.max(0, Math.min(duration, t)))
  }
  const at = held && hover ? hover.t : current
  const played = duration ? Math.min(1, at / duration) : 0
  const buff = duration ? Math.min(1, buffered / duration) : 0
  const here = chapters[chapterAt(chapters, at)]?.name
  const under = hover ? chapters[chapterAt(chapters, hover.t)]?.name : undefined
  return (
    <div
      ref={ref}
      className={'seek' + (held ? ' seek--held' : '')}
      role="slider"
      tabIndex={0}
      aria-label="Seek"
      aria-valuemin={0}
      aria-valuemax={Math.round(duration)}
      aria-valuenow={Math.round(Math.min(at, duration || at))}
      aria-valuetext={`${fmt(at)} of ${fmt(duration)}${here ? `, ${here}` : ''}`}
      onKeyDown={onKey}
      onPointerDown={down}
      onPointerMove={(e) => (holding.current || e.pointerType !== 'touch') && setHover(barTime(e))}
      onPointerUp={up}
      onPointerCancel={giveUp}
      onPointerLeave={() => !holding.current && setHover(null)}
    >
      <div className="seek__track">
        <div className="seek__buffered" style={{ width: `${buff * 100}%` }} />
        <div className="seek__played" style={{ width: `${played * 100}%` }} />
        {/* The first one, at 0, is the bar's own beginning. */}
        {chapters.map((c, i) => (duration && c.start > 0 ? <div key={i} className="seek__chapter" style={{ left: `${(c.start / duration) * 100}%` }} /> : null))}
      </div>
      <div className="seek__thumb" style={{ left: `${played * 100}%` }} />
      {segments.map((s, i) =>
        duration ? <div key={i} className="seek__segment" style={{ left: `${(s.startMs / 1000 / duration) * 100}%`, width: `${((s.endMs - s.startMs) / 1000 / duration) * 100}%` }} /> : null,
      )}
      {hover && (
        <div className="seek__hover" style={{ left: hover.x }}>
          {preview && trick && (
            <div className="seek__thumbnail" style={{ width: trick.width, height: trick.height, backgroundImage: `url(${api.trickplaySheetUrl(sourceId, preview.sheet)})`, backgroundPosition: `-${preview.x}px -${preview.y}px` }} />
          )}
          {under && <div className="seek__chapter-name">{under}</div>}
          <div className="seek__time">{fmt(hover.t)}</div>
        </div>
      )}
    </div>
  )
}
