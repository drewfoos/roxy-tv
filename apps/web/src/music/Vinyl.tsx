import type { ReactNode } from 'react'
import { music } from '../api/music'
import { useDrawnWidth } from '../hooks/useDrawnWidth'

/** A record: black, grooved, a cover in its middle for a label. It turns while `turning`. */
export function Vinyl({ art, turning }: { art?: string; turning: boolean }) {
  const [box, width] = useDrawnWidth<HTMLSpanElement>(130)
  const label = width == null ? null : music.artUrl(art, width)
  return (
    <span className={'mvinyl' + (turning ? ' mvinyl--turning' : '')} aria-hidden="true">
      <span className="mvinyl__disc">
        <span className="mvinyl__label" ref={box}>{label && <img src={label} alt="" decoding="async" draggable={false} />}</span>
      </span>
      {/* What the light does stays where the light is: the record turns under it. */}
      <span className="mvinyl__shine" />
    </span>
  )
}

/** A cover with its record half out of it (further while it plays). */
export function Sleeve({ art, playing, children, className = '' }: { art?: string; playing: boolean; children: ReactNode; className?: string }) {
  return (
    <span className={'msleeve' + (playing ? ' msleeve--playing' : '') + (className ? ' ' + className : '')}>
      <Vinyl art={art} turning={playing} />
      {children}
    </span>
  )
}
