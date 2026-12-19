// A subtitle's timing put right by the viewer: a sidecar made for another cut of the
// video (Bazarr's providers match by release name, often loosely) can run a constant
// second or two off, and the player had no way to move it. The delay is kept in this
// browser per title and per the track it was set on (an offset belongs to one subtitle
// track, not to the next one chosen: Kodi resets it when another file is picked), and is
// never sent to the server: another device has its own.

/** One press: a tenth of a second, as mpv's z / x and Kodi's steps. */
export const SUB_DELAY_STEP = 0.1
/** As far as it goes either way (Kodi's range since 2014). */
export const SUB_DELAY_MAX = 60
/** The titles kept: the oldest set goes first. */
const KEPT = 300
const KEY = 'roxy.subtitleDelays'

interface Kept {
  /** The subtitle track (its index in the file's list) the delay was set on. */
  track: number
  seconds: number
  /** When it was set (ms since 1970): the oldest are let go past KEPT. */
  at: number
}

function readAll(): Record<string, Kept> {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? '{}') as unknown
    return raw && typeof raw === 'object' && !Array.isArray(raw) ? (raw as Record<string, Kept>) : {}
  } catch {
    return {} // storage blocked, or something else in it
  }
}

/** A delay as kept and shown: whole tenths, within the range, never -0. */
export function clampDelay(seconds: number): number {
  if (!Number.isFinite(seconds)) return 0
  const s = Math.round(Math.min(SUB_DELAY_MAX, Math.max(-SUB_DELAY_MAX, seconds)) * 10) / 10
  return s === 0 ? 0 : s
}

/** The delay set on [track] of the title [itemId] in this browser; 0 when none (or it was set on another track). */
export function savedSubDelay(itemId: string, track: number | null): number {
  if (track == null) return 0
  const k = readAll()[itemId]
  return k && k.track === track && typeof k.seconds === 'number' ? clampDelay(k.seconds) : 0
}

/** Keeps [seconds] as the delay of [track] on [itemId] (0 lets the title go). Storage that refuses leaves it for this page only. */
export function saveSubDelay(itemId: string, track: number, seconds: number, now = Date.now()) {
  const all = readAll()
  const s = clampDelay(seconds)
  if (s === 0) delete all[itemId]
  else all[itemId] = { track, seconds: s, at: now }
  const ids = Object.keys(all)
  if (ids.length > KEPT) {
    ids.sort((a, b) => (all[a].at ?? 0) - (all[b].at ?? 0))
    for (const id of ids.slice(0, ids.length - KEPT)) delete all[id]
  }
  try {
    localStorage.setItem(KEY, JSON.stringify(all))
  } catch {
    /* blocked or full: the delay lasts for this page */
  }
}

/** "+0.3 s" / "−1.5 s" / "0.0 s": how the panel and the notice say a delay. */
export function delayLabel(seconds: number): string {
  const s = clampDelay(seconds)
  return `${s > 0 ? '+' : s < 0 ? '−' : ''}${Math.abs(s).toFixed(1)} s`
}
