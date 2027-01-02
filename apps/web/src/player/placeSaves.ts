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
// One report of a title is on its way at a time. The age says how old a place was when it
// was SENT: one held up on a slow line for longer than the next was arrived after it as the
// newer of the two, and put an episode that was just finished back in progress. The newest
// place made meanwhile waits for the answer and goes with the age it has by then.
//
// It stays the place of the profile that watched: sent again after another one was chosen in
// this browser, it went to that one (found 2027-01-02).
//
// The player says it while it plays (Player.tsx, placeNotSaved); one that closes with its
// place not taken says so here, since nothing else is left to.
import { api } from '../api/client'
import { connection } from '../api/connection'
import { session } from '../api/session'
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
  /** How large that file is: the track numbers are of this one, whatever has its name by now. */
  sourceSize?: number
  durationMs?: number
  state: 'playing' | 'paused' | 'stopped'
  /** When the place was reached (Date.now()): what the report's age is counted from when it is sent. */
  reachedAt: number
  /** Who watched: the profile in use as it is handed over (send). */
  profile?: string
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
}

const who = () => session.get()?.profileId ?? undefined
/** What a place is kept under: each profile has its own of a title. */
const keyOf = (itemId: string, profile = who()) => `${profile ?? ''} ${itemId}`

/** The newest place made while a report of its title was on its way. */
interface Waiting {
  place: Place
  taken: Promise<boolean>
  settle: (taken: boolean) => void
}

const kept = new Map<string, Kept>()
/** The titles with a report on its way, and what waits for its answer. */
const onItsWay = new Map<string, Waiting | null>()
/** The page is going away: nothing would send what waits. */
let leaving = false
const listeners = new Set<(itemId: string, outcome: PlaceOutcome) => void>()
let timer: ReturnType<typeof setTimeout> | null = null

function post(p: Place): Promise<void> {
  return api.progress(p.itemId, p.positionMs, p.audio, p.sub, Math.max(0, Date.now() - p.reachedAt), p.sourceId, p.durationMs, p.state, p.sourceSize, p.profile)
}

function tell(p: Place, outcome: PlaceOutcome) {
  // (A player that has the same title open for another profile hears nothing of it.)
  if (p.profile === who()) listeners.forEach((l) => l(p.itemId, outcome))
}

function taken(p: Place) {
  const key = keyOf(p.itemId, p.profile)
  const k = kept.get(key)
  // What was kept is older than what was taken now (or is it): it says nothing more.
  if (k && k.place.reachedAt <= p.reachedAt) kept.delete(key)
  tell(p, { taken: true })
}

function notTaken(p: Place, error: unknown) {
  const key = keyOf(p.itemId, p.profile)
  const k = kept.get(key)
  // The player that made it has closed (its last report, not one of the tries again of
  // it): nobody else will say that its place is not saved. Said once, also when reports
  // from while it played were kept already.
  const closed = p.state === 'stopped' && k?.place.state !== 'stopped'
  if (!k) kept.set(key, { place: p, since: Date.now() })
  else if (k.place.reachedAt <= p.reachedAt) k.place = p
  if (closed) toast.show(`Your place in "${p.title}" isn't saved yet. ${whyNotSaved(error).replace(/ Try again[^.]*\.$/, '')} Roxy keeps trying for a few minutes.`, 8000)
  tell(p, { taken: false, error })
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
  for (const [key, k] of kept) {
    if (now - k.since > KEEP_MS) {
      kept.delete(key)
      continue
    }
    if (!onItsWay.has(key)) void go(k.place)
  }
  schedule(RETRY_EVERY_MS)
}

/** Sends a place, and after its answer the one that came to wait for it. */
async function go(p: Place): Promise<boolean> {
  const key = keyOf(p.itemId, p.profile)
  if (!onItsWay.has(key)) onItsWay.set(key, null)
  let ok = true
  try {
    await post(p)
    taken(p)
  } catch (e) {
    ok = false
    notTaken(p, e)
  }
  const next = onItsWay.get(key)
  onItsWay.delete(key)
  if (next) void go(next.place).then(next.settle)
  return ok
}

if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
  // Before the player's own listener, whose last report then goes at once.
  window.addEventListener('pagehide', () => {
    leaving = true
    for (const [key, w] of onItsWay) {
      if (!w) continue
      onItsWay.set(key, null)
      void go(w.place).then(w.settle)
    }
  }, { capture: true })
  window.addEventListener('pageshow', () => {
    leaving = false
  })
}

connection.onBack(() => {
  if (!kept.size) return
  if (timer != null) clearTimeout(timer)
  timer = null
  retry()
})

export const placeSaves = {
  /** Tells the server where the viewer is. Resolves true once it is taken; not taken, it is kept and tried again. */
  send(made: Place): Promise<boolean> {
    const p = { ...made, profile: who() }
    const key = keyOf(p.itemId, p.profile)
    const w = onItsWay.get(key)
    if (w === undefined || leaving) return go(p)
    if (w) {
      w.place = p
      return w.taken
    }
    let settle!: (taken: boolean) => void
    const taken = new Promise<boolean>((resolve) => (settle = resolve))
    onItsWay.set(key, { place: p, taken, settle })
    return taken
  },
  /** What became of each report (the ones tried again too): taken, or not and why. */
  listen(fn: (itemId: string, outcome: PlaceOutcome) => void): () => void {
    listeners.add(fn)
    return () => {
      listeners.delete(fn)
    }
  },
  /** The place of a title that is kept because the server has not taken it yet. */
  kept: (itemId: string): Place | null => kept.get(keyOf(itemId))?.place ?? null,
  /** For tests: nothing kept, no timer. */
  reset() {
    kept.clear()
    onItsWay.clear()
    leaving = false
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
