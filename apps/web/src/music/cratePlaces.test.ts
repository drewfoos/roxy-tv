import { describe, expect, it } from 'vitest'
import { CRATE_SIDE, goesRound, indexAt, placeOf, placesFrom, restOf } from './cratePlaces'

describe('the crate of records', () => {
  it('has the one looked at in the middle, facing the room, and the others behind it at its sides', () => {
    expect(placeOf(0)).toMatchObject({ x: 0, turn: 0, opacity: 1, dim: 0 })
    for (const d of [1, 2, 3]) {
      const [l, r] = [placeOf(-d), placeOf(d)]
      expect(l.x).toBeLessThan(placeOf(-d + 1).x)
      expect(r.x).toBeGreaterThan(placeOf(d - 1).x)
      expect(l.turn).toBe(-r.turn)
      expect(l.layer).toBeLessThan(placeOf(-d + 1).layer)
    }
    expect(placeOf(CRATE_SIDE + 1).opacity).toBe(0)
  })

  it('moves without a jump as it is dragged', () => {
    for (let d = -3; d < 3; d += 0.01) expect(Math.abs(placeOf(d + 0.01).x - placeOf(d).x)).toBeLessThan(0.02)
  })

  it('goes round when it has enough records, and stops at its ends when it has not', () => {
    expect([goesRound(11), goesRound(12)]).toEqual([false, true])
    expect([indexAt(-1, 20), indexAt(20, 20), indexAt(-1, 5), indexAt(9, 5)]).toEqual([19, 0, 0, 4])
    expect([placesFrom(19, 0, 20), placesFrom(0, 19, 20), placesFrom(4, 0, 5)]).toEqual([-1, 1, 4])
    // The one that crosses from one end to the other does it unseen.
    for (let n = 12; n < 30; n++) for (let i = 0; i < n; i++) for (let at = 0; at < n; at++) {
      const [a, b] = [placesFrom(i, at, n), placesFrom(i, at + 1, n)]
      if (Math.abs(a - b) > 1.01) expect(Math.max(placeOf(a).opacity, placeOf(b).opacity)).toBeLessThanOrEqual(0.5)
    }
  })

  it('comes to rest on a record it has, further on when it was thrown', () => {
    expect(restOf(3.4, 0, 10)).toBe(3)
    expect(restOf(3.4, 8, 10)).toBe(5)
    expect(restOf(3.4, -900, 10)).toBe(1)
    expect(restOf(-1, -5, 10)).toBe(0)
    expect(restOf(9.8, 5, 10)).toBe(9)
  })
})
