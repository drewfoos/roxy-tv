// Where a viewer got to in a video, as the server is told it (POST /v1/me/progress).
//
// A report the server did not take used to be dropped without a word: with its disk full,
// a film watched from 0:54 to 1:27 opened again at 0:00, and nothing had said so (audit
// 2026-12-20 WP-1). Now a report that is not taken (refused, or no answer) is kept, the
// newest for each title, and sent again until it is taken: soon, then every
// RETRY_EVERY_MS, and at once when the server is back, for up to KEEP_MS. It goes with the
// time the place was reached (ageMs), so the server still tells it from a later one made
// on another device and never winds a title back with it (api/userdata.go, reportTime).
//
// The player says it while it plays (Player.tsx, placeNotSaved); one that closes with its
// place not taken says so here, since nothing else is left to.
import { api } from '../api/client'
import { connection } from '../api/connection'
import { whyNotSaved } from '../app/saving'
import { toast } from '../music/toast'

export interface Place {
  itemId: string
  /** For the words only. */
  title: string
  positionMs: number
  audio?: number
  sub?: number
  sourceId?: string
  durationMs?: number
  state: 'playing' | 'paused' | 'stopped'
  /** When the place was reached (Date.now()): what the report's age is counted from when it is sent. */
  reachedAt: number
}

export type PlaceOutcome = { taken: true } | { taken: false; error: unknown }

/** The first try again after a report was not taken, and the later ones. */
export const RETRY_FIRST_MS = 3000
export const RETRY_EVERY_MS = 10_000
/** How long a place that is not taken is tried again before it is let go. */
export const KEEP_MS = 15 * 60_000

interface Kept {
  place: Place
  since: number
  /** A try of it is out now. */
  out: boolean
}

const kept = new Map<string, Kept>()
const listeners = new Set<(itemId: string, outcome: PlaceOutcome) => void>()
let timer: ReturnType<typeof setTimeout> | null = null

function post(p: Place): Promise<void> {
  return api.progress(p.itemId, p.positionMs, p.audio, p.sub, Math.max(0, Date.now() - p.reachedAt), p.sourceId, p.durationMs, p.state)
}

function tell(itemId: string, outcome: PlaceOutcome) {
  listeners.forEach((l) => l(itemId, outcome))
}

function taken(p: Place) {
  const k = kept.get(p.itemId)
  // What was kept is older than what was taken now (or is it): it says nothing more.
  if (k && k.place.reachedAt <= p.reachedAt) kept.delete(p.itemId)
  tell(p.itemId, { taken: true })
}

function notTaken(p: Place, error: unknown) {
  const k = kept.get(p.itemId)
  // The player that made it has closed (its last report, not one of the tries again of
  // it): nobody else will say that its place is not saved. Said once, also when reports
  // from while it played were kept already.
  const closed = p.state === 'stopped' && k?.place.state !== 'stopped'
  if (!k) kept.set(p.itemId, { place: p, since: Date.now(), out: false })
  else if (k.place.reachedAt <= p.reachedAt) k.place = p
  if (closed) toast.show(`Your place in "${p.title}" isn't saved yet. ${whyNotSaved(error).replace(/ Try again[^.]*\.$/, '')} Roxy keeps trying for a few minutes.`, 8000)
  tell(p.itemId, { taken: false, error })
  schedule(k ? RETRY_EVERY_MS : RETRY_FIRST_MS)
}

function schedule(ms: number) {
  if (timer != null || !kept.size) return
  timer = setTimeout(() => {
    timer = null
    retry()
  }, ms)
}

function retry() {
  const now = Date.now()
  for (const [id, k] of kept) {
    if (now - k.since > KEEP_MS) {
      kept.delete(id)
      continue
    }
    if (k.out) continue
    k.out = true
    const p = k.place
    post(p).then(
      () => {
        k.out = false
        taken(p)
      },
      (e: unknown) => {
        k.out = false
        notTaken(p, e)
      },
    )
  }
  schedule(RETRY_EVERY_MS)
}

connection.onBack(() => {
  if (!kept.size) return
  if (timer != null) clearTimeout(timer)
  timer = null
  retry()
})

export const placeSaves = {
  /** Tells the server where the viewer is. Resolves true once it is taken; not taken, it is kept and tried again. */
  send(p: Place): Promise<boolean> {
    return post(p).then(
      () => {
        taken(p)
        return true
      },
      (e: unknown) => {
        notTaken(p, e)
        return false
      },
    )
  },
  /** What became of each report (the ones tried again too): taken, or not and why. */
  listen(fn: (itemId: string, outcome: PlaceOutcome) => void): () => void {
    listeners.add(fn)
    return () => {
      listeners.delete(fn)
    }
  },
  /** The place of a title that is kept because the server has not taken it yet. */
  kept: (itemId: string): Place | null => kept.get(itemId)?.place ?? null,
  /** For tests: nothing kept, no timer. */
  reset() {
    kept.clear()
    if (timer != null) clearTimeout(timer)
    timer = null
  },
}

/**
 * What the player says, for as long as it lasts, when its reports are not being taken:
 * plainly, with the server's reference where it gave one, and that playback goes on.
 */
export function placeNotSaved(e: unknown): string {
  const err = e as { name?: string; message?: string } | null
  if (err?.name === 'TimedOut') return "Roxy isn't answering when asked to save your place. Playback goes on, and Roxy keeps trying."
  const ref = /reference ([0-9a-z-]+)/i.exec(err?.message ?? '')?.[1]
  if (ref) return `Roxy can't save your place right now (reference ${ref}). Playback goes on, and Roxy keeps trying.`
  return `Roxy can't save your place right now. ${whyNotSaved(e).replace(/ Try again[^.]*\.$/, '')} Playback goes on, and Roxy keeps trying.`
}
