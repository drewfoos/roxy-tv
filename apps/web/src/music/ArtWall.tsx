import { music } from '../api/music'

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

/** An artist's covers as a wall leaning away behind their name, moving slowly past. */
export function ArtWall({ pictures }: { pictures: string[] }) {
  return (
    <div className="mwall" aria-hidden="true">
      <div className="mwall__in">
        {Array.from({ length: COLUMNS }, (_, c) => (
          <div key={c} className="mwall__col">
            {/* Twice over, so that it goes round without an end. */}
            {Array.from({ length: ROWS * 2 }, (_, r) => {
              const src = music.artUrl(pictures[((r % ROWS) * (COLUMNS + 2) + c) % pictures.length], 320)
              return <span key={r}>{src && <img src={src} alt="" decoding="async" draggable={false} />}</span>
            })}
          </div>
        ))}
      </div>
    </div>
  )
}
