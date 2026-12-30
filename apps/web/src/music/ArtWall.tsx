import { serverWidth } from '../api/imageWidths'
import { music } from '../api/music'
import { useDrawnWidth } from '../hooks/useDrawnWidth'

/** The fewest covers a wall is made of: with fewer it is one picture over and over. */
export const WALL_LEAST = 4
const COLUMNS = 6
const ROWS = 3

/** The pictures of songs and albums, each once, in their order. */
export function picturesOf(list: { art?: string }[], most = COLUMNS * ROWS): string[] {
  const out: string[] = []
  const seen = new Set<string>()
  for (const { art } of list) {
    if (!art || seen.has(art)) continue
    seen.add(art)
    out.push(art)
    if (out.length === most) break
  }
  return out
}

/** The near end of the wall is drawn larger than it is laid out (it leans away). */
const nearer = (px: number) => serverWidth(px * 1.2)

function Brick({ art }: { art: string }) {
  const [box, width] = useDrawnWidth<HTMLSpanElement>(300, { snap: nearer })
  const src = width == null ? null : music.artUrl(art, width)
  return <span ref={box}>{src && <img src={src} alt="" decoding="async" draggable={false} />}</span>
}

/** An artist's covers as a wall leaning away behind their name, moving slowly past. */
export function ArtWall({ pictures }: { pictures: string[] }) {
  return (
    <div className="mwall" aria-hidden="true">
      <div className="mwall__in">
        {Array.from({ length: COLUMNS }, (_, c) => (
          <div key={c} className="mwall__col">
            {/* Twice over, so that it goes round without an end. */}
            {Array.from({ length: ROWS * 2 }, (_, r) => (
              <Brick key={r} art={pictures[((r % ROWS) * (COLUMNS + 2) + c) % pictures.length]} />
            ))}
          </div>
        ))}
      </div>
    </div>
  )
}
