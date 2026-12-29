import { useState } from 'react'
import type { ItemDetails } from '../api/types'
import { tmdbSized, tmdbWidth } from '../api/tmdbSizes'
import { shownCast } from '../pages/castChoice'
import { Art, Row } from './Cards'
import { IconExpand } from './Icons'

/** A title's cast; an anime's in the language picked here (until then the server's choice). Nothing when it has none. */
export function CastRow({ details }: { details: ItemDetails | null }) {
  const [picked, setPicked] = useState<string | null>(null)
  const shown = shownCast(details, picked)
  if (shown.members.length === 0) return null
  return (
    <div className="castrow">
      <Row
        title="Cast"
        more={
          shown.groups.length > 0 && (
            <label className="castlang">
              <select aria-label="Cast language" value={shown.language} onChange={(e) => setPicked(e.target.value)}>
                {shown.groups.map((g) => (
                  <option key={g.language} value={g.language}>
                    {g.name + (g.original ? ' (original)' : '')}
                  </option>
                ))}
              </select>
              <IconExpand size={18} />
            </label>
          )
        }
      >
        {shown.members.slice(0, 20).map((c, i) => (
          <div key={`${shown.language}:${c.name}:${i}`} className="card dcast">
            <div className="card__art">
              <Art pick={(w) => tmdbSized(c.photo, w)} snap={tmdbWidth} hint={150} title={c.name} />
            </div>
            <div className="card__name">{c.name}</div>
            {c.character && (
              <div className="card__sub">
                <span>{c.character}</span>
              </div>
            )}
          </div>
        ))}
      </Row>
    </div>
  )
}
