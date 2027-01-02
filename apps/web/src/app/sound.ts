// One thing sounds at a time. The music, and the podcasts and audiobooks, each have a
// player of their own, with its own queue and its own bar: when one is started the other
// stops, and the bar at the foot of the page is that of whichever was started last, across
// a reload too.

export type Sounding = 'music' | 'listen'

interface Player {
  playing(): boolean
  pause(): void
  subscribe(l: () => void): () => void
}

const KEY = 'roxy.sound'
const stored = (): Sounding | null => {
  try {
    const was = localStorage.getItem(KEY)
    return was === 'music' || was === 'listen' ? was : null
  } catch {
    return null
  }
}

const players = new Map<Sounding, Player>()
const listeners = new Set<() => void>()
let last: Sounding | null = stored()

function started(who: Sounding) {
  for (const [other, p] of players) if (other !== who && p.playing()) p.pause()
  if (last === who) return
  last = who
  try {
    localStorage.setItem(KEY, who)
  } catch {
    /* kept for this visit only */
  }
  listeners.forEach((l) => l())
}

export const sound = {
  /** A player tells of itself once. Going from silent to playing is being started. */
  join(who: Sounding, p: Player) {
    players.set(who, p)
    let was = p.playing()
    p.subscribe(() => {
      const now = p.playing()
      if (now === was) return
      was = now
      if (now) started(who)
    })
  },
  /** Which was started last, whether it sounds now or not. */
  last: () => last,
  /** Stops a player that has joined (nothing where it was never opened). */
  pause(who: Sounding) {
    const p = players.get(who)
    if (p?.playing()) p.pause()
  },
  subscribe(l: () => void): () => void {
    listeners.add(l)
    return () => listeners.delete(l)
  },
  /** For tests. */
  reset() {
    last = null
    players.clear()
  },
}
