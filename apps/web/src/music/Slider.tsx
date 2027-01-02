import { useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type PointerEvent as ReactPointerEvent, type ReactNode } from 'react'
import { holdPointer } from './pointer'
import { WAVE_BARS } from './wave'

/** How wide the shape's drawing is, in its own units: a unit a bar. */
const WAVE_VIEW = WAVE_BARS

/** A slider drawn as a line: dragged or pressed with the pointer, moved with the arrow keys. */
export function Slider({ value, max, onChange, onCommit, label, text, step, className = '', wave, children }: { wave?: string; /** Drawn over the line (marks on it). */ children?: ReactNode; value: number; max: number; onChange?: (v: number | null) => void; onCommit: (v: number) => void; label: string; text: string; step: number; className?: string }) {
  const ref = useRef<HTMLDivElement>(null)
  const [drag, setDrag] = useState<number | null>(null)
  const shown = drag ?? value
  const at = (e: ReactPointerEvent) => {
    const box = ref.current!.getBoundingClientRect()
    return Math.max(0, Math.min(1, (e.clientX - box.left) / Math.max(1, box.width))) * max
  }
  const down = (e: ReactPointerEvent) => {
    // The main button only: a right-click on the line moved the song there, and where the
    // menu it opens takes the release, the line went on following the pointer.
    if (!(max > 0) || e.button > 0) return
    holdPointer(ref.current!, e.pointerId)
    const v = at(e)
    setDrag(v)
    onChange?.(v)
  }
  const move = (e: ReactPointerEvent) => {
    if (drag == null) return
    const v = at(e)
    setDrag(v)
    onChange?.(v)
  }
  const up = (e: ReactPointerEvent) => {
    if (drag == null) return
    const v = at(e)
    setDrag(null)
    onCommit(v)
  }
  const key = (e: ReactKeyboardEvent) => {
    // The keys of a slider: the arrows a step, Page Up and Down a tenth of the line,
    // Home and End its ends.
    const by = e.key === 'ArrowRight' || e.key === 'ArrowUp' ? step : e.key === 'ArrowLeft' || e.key === 'ArrowDown' ? -step : e.key === 'PageUp' ? max / 10 : e.key === 'PageDown' ? -max / 10 : 0
    const to = e.key === 'Home' ? 0 : e.key === 'End' ? max : by ? value + by : null
    if (to == null) return
    e.preventDefault()
    onCommit(Math.max(0, Math.min(max, to)))
  }
  const pct = max > 0 ? Math.max(0, Math.min(100, (shown / max) * 100)) : 0
  return (
    <div
      ref={ref}
      className={'mslider' + (wave != null ? ' mslider--wave' : '') + (drag != null ? ' mslider--drag' : '') + (className ? ' ' + className : '')}
      role="slider"
      tabIndex={0}
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={Math.round(max)}
      aria-valuenow={Math.round(shown)}
      aria-valuetext={text}
      onPointerDown={down}
      onPointerMove={move}
      onPointerUp={up}
      onPointerCancel={() => {
        setDrag(null)
        onChange?.(null)
      }}
      onKeyDown={key}
    >
      {wave != null ? (
        // The song's own shape in place of the line: all of it dim, and over that the
        // part that has played, cut off where the song is.
        <div className="mwave" aria-hidden="true">
          <svg viewBox={`0 0 ${WAVE_VIEW} 100`} preserveAspectRatio="none">
            <path d={wave} />
          </svg>
          <svg className="mwave__done" viewBox={`0 0 ${WAVE_VIEW} 100`} preserveAspectRatio="none" style={{ clipPath: `inset(0 ${(100 - pct).toFixed(2)}% 0 0)` }}>
            <path d={wave} />
          </svg>
        </div>
      ) : (
        <>
          <div className="mslider__line">
            <div className="mslider__fill" style={{ width: pct + '%' }} />
          </div>
          {children}
          <div className="mslider__thumb" style={{ left: pct + '%' }} />
        </>
      )}
    </div>
  )
}
