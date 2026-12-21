// A change made with one press, a flag on one thing: the heart, the Watchlist, watched,
// Continue Watching. Each of them used to show itself done at the press and quietly undo
// itself when the server refused, or after two minutes of no answer: someone who liked
// a song and moved on believed it was saved (audit 2026-12-20 WG-1, WP-12, EC-1; Drew's
// error rules 1 and 3). Now each place shows the change as under way until the server
// has said yes, and this says when it has not: the place puts back what it showed.
//
// The calls behind these presses are given up on after QUICK_CHANGE_LIMIT_MS (api/client),
// so a hung one ends, put back and said, in a bounded time.
import { toast } from '../music/toast'

/** How long the note saying that a change was not saved stays up. */
export const NOT_SAVED_MS = 6000

/** A bare status line the client makes when the answer had no words of its own ("500 POST /v1/…"). */
const BARE = /^\d{3} [A-Z]+ \//

/** Why a change was not saved, as a sentence of its own (the client's errors, read by their shape). */
export function whyNotSaved(e: unknown): string {
  const err = e as { name?: string; status?: number; message?: string } | null
  if (err?.name === 'TimedOut') return "Roxy didn't answer in time. Try again."
  if (err?.status === 0) return "Can't reach your Roxy server. Try again when it's back."
  const words = (err?.message ?? '').trim()
  if (typeof err?.status === 'number' && err.status > 0) {
    if (!words || BARE.test(words)) return `Roxy refused it (error ${err.status}). Try again.`
    // The server's own words (a failure of its own carries its reference).
    return /[.!?]$/.test(words) ? words[0].toUpperCase() + words.slice(1) : words[0].toUpperCase() + words.slice(1) + '.'
  }
  return 'Try again.'
}

/**
 * Runs a change and resolves true once the server has taken it. Not taken (refused, no
 * answer, no answer in time): `failed` ("Couldn't add it to your Watchlist") and the reason
 * are said in a note at the foot of the page, wherever the person has gone meanwhile, and
 * it resolves false: the caller puts back what it showed.
 */
export async function saveOrSay(failed: string, call: () => Promise<unknown>): Promise<boolean> {
  try {
    await call()
    return true
  } catch (e) {
    toast.show(`${failed}. ${whyNotSaved(e)}`, NOT_SAVED_MS)
    return false
  }
}
