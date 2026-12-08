// What this player tells the server it is doing, for the owner's "Now playing" page: the
// song, whether it plays or is paused, and where in it. Nothing else hears it (a listen is
// counted by the player itself, with music.played).
//
// The rule is kept apart from the player so that it can be read and tried by itself: the
// player hands it what it is doing whenever that may have changed (and with every tick of
// its clock), and this decides when that is worth a message.

export type Said = 'playing' | 'paused' | 'stopped'

/** How often a player that goes on playing says so again. The server shows one that fell silent as paused after 35 s and drops it after 3 min. */
export const BEAT_MS = 15_000

export interface Doing {
  /** The song in the player; null when its queue is empty. */
  id: string | null
  playing: boolean
  positionMs: number
}

/**
 * `send(trackId, state, positionMs, last)` delivers a message; `last` marks the one sent
 * as the page closes (it may have to outlive the page).
 */
export function makePresence(send: (trackId: string | null, state: Said, positionMs: number, last: boolean) => void, now: () => number = () => Date.now()) {
  /** What the server was last told this player has (null: nothing, or that it stopped). */
  let told: { id: string; playing: boolean } | null = null
  let toldAt = 0
  return {
    look(d: Doing) {
      if (!d.id) {
        if (told) send(null, 'stopped', 0, false)
        told = null
        return
      }
      // A queue that was only put back when the page opened, and not played since, is
      // nobody listening: every open tab would be a paused session on the owner's page.
      if (!told && !d.playing) return
      const changed = !told || told.id !== d.id || told.playing !== d.playing
      if (!changed && !(d.playing && now() - toldAt >= BEAT_MS)) return
      send(d.id, d.playing ? 'playing' : 'paused', d.positionMs, false)
      told = { id: d.id, playing: d.playing }
      toldAt = now()
    },
    /** The page is going away: what was said to be playing here is over. */
    leave() {
      if (told) send(null, 'stopped', 0, true)
      told = null
    },
    /** Nothing has been said yet (another profile took the player over; a test starts). */
    reset() {
      told = null
      toldAt = 0
    },
  }
}
