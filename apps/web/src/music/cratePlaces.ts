// Where each record of a crate stands: the one looked at faces the room, the others stand
// turned at its sides, one behind the other. (Crate.tsx draws it.)

/** How many are drawn at each side; the ones past them are not there. */
export const CRATE_SIDE = 5

export interface Place {
  /** Sideways, forwards, in covers. */
  x: number
  z: number
  /** Degrees it is turned. */
  turn: number
  opacity: number
  /** How dark it stands (0: lit). */
  dim: number
  layer: number
}

/** The place of a record `d` places from the one looked at (parts of a place while it is dragged). */
export function placeOf(d: number): Place {
  const a = Math.abs(d)
  const s = Math.sign(d)
  const near = Math.min(a, 1)
  const far = Math.max(0, a - 1)
  return {
    // The one looked at has its record out at its right: what stands there leaves it the room.
    x: s * (near * 0.72 + far * 0.36) + (d > 0 ? near * 0.24 : 0),
    z: -near * 0.34 - far * 0.07,
    turn: s === 0 ? 0 : -s * near * 52,
    opacity: Math.max(0, Math.min(1, CRATE_SIDE + 0.5 - a)),
    dim: Math.min(0.72, near * 0.3 + far * 0.12),
    layer: 100 - Math.round(a * 10),
  }
}

/** Whether a crate goes round: with enough records that the one crossing over is out of sight. */
export const goesRound = (count: number) => count >= CRATE_SIDE * 2 + 2

/** The index of a record any number of places along, in a crate that goes round (or stops at its ends). */
export function indexAt(i: number, count: number): number {
  return goesRound(count) ? ((i % count) + count) % count : Math.max(0, Math.min(count - 1, i))
}

/** How many places record `i` is from `at` (the shorter way, in a crate that goes round). */
export function placesFrom(i: number, at: number, count: number): number {
  const d = i - at
  return goesRound(count) ? d - Math.round(d / count) * count : d
}

/** Which record a crate let go at `at` (moving at `speed`, places a second) comes to rest on. */
export function restOf(at: number, speed: number, count: number): number {
  return indexAt(Math.round(at + Math.max(-2.5, Math.min(2.5, speed * 0.18))), count)
}
