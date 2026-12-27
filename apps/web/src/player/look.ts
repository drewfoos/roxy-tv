// A look at a stream that failed in the <video> element, which cannot read the answer
// itself: the same address asked again, its status and code read. It is how the player
// tells the server away from a refusal (every conversion place taken, the file gone, the
// media token run out) and a refusal from a file the browser could not play (audit
// 2026-12-20 WP-4 to WP-6). Refusals answer before anything is started on the server, so
// a look at a refused conversion costs nothing; one that is served is ended at once.
import { readAnswer, wordsFor } from '../api/words'

export type StreamLook =
  /** It would be served (`length`: the file's size, when the answer said it). */
  | { kind: 'ok'; length: number | null }
  /** No answer: the server is away (or a proxy answered for it). */
  | { kind: 'away' }
  /** The media token was refused: a new one is asked for. `replaced`: it was for another file than the one there now. */
  | { kind: 'expired'; replaced: boolean }
  /** Refused for now: asked again after `waitSec`, quietly, a few times. */
  | { kind: 'busy'; waitSec: number; words: string; code: string }
  /** Refused, in the table's words; `final`: asking again gets the same (the file is gone). */
  | { kind: 'refused'; words: string; final: boolean; code: string }

/** Refusals that pass: asked again after their wait (docs/api/errors.md, "Quietly"). */
export const BUSY_CODES = new Set(['conversions_full', 'too_many_conversions', 'conversions_busy', 'rate_limited', 'too_many_at_once', 'busy'])
/** The wait for a busy refusal that named none. */
export const BUSY_WAIT_SEC = 5
/** How long a look may take before it counts as no answer. */
export const LOOK_LIMIT_MS = 10_000

/**
 * Asks `url` what it answers: a file played as it is with HEAD; a conversion or a remux
 * with GET (they answer GET only), ended as soon as its status is in.
 */
export async function lookAtStream(url: string, server: boolean): Promise<StreamLook> {
  const stop = new AbortController()
  const timer = setTimeout(() => stop.abort(), LOOK_LIMIT_MS)
  try {
    const res = await fetch(url, { method: server ? 'GET' : 'HEAD', signal: stop.signal, cache: 'no-store' })
    if (res.ok) {
      const n = Number(res.headers?.get?.('Content-Length') ?? NaN)
      return { kind: 'ok', length: Number.isFinite(n) && n > 0 ? n : null }
    }
    const json = (res.headers?.get?.('content-type') ?? '').includes('json')
    if (res.status >= 502 && res.status <= 504 && !json) return { kind: 'away' }
    let body: unknown = null
    if (json && server) {
      try {
        body = await res.json()
      } catch {
        /* cut short: the status and headers say enough */
      }
    }
    const a = readAnswer(res.status, res.headers, body)
    // A media token's refusal (401, or a bare 403; 403 `file_replaced` for another file): renewed. A device signed out shows
    // when the new token is asked for (the app's own sign-in is refused then, with why).
    if (res.status === 401 || (res.status === 403 && (!a.code || a.code === 'file_replaced'))) return { kind: 'expired', replaced: a.code === 'file_replaced' }
    if (BUSY_CODES.has(a.code) || (!a.code && (res.status === 429 || res.status === 503))) {
      return { kind: 'busy', waitSec: a.facts.retryAfterSec ?? BUSY_WAIT_SEC, words: a.code ? a.words : wordsFor(res.status, 'busy', a.facts), code: a.code || 'busy' }
    }
    if (res.status === 404) return { kind: 'refused', final: true, code: 'file_gone', words: wordsFor(404, 'file_gone', a.facts) }
    return { kind: 'refused', final: false, code: a.code, words: a.words }
  } catch {
    return { kind: 'away' }
  } finally {
    clearTimeout(timer)
    stop.abort()
  }
}
