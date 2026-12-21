// The browser's media pass: the cookie every picture, song and download the browser
// fetches by itself is let in with (POST /v1/auth/cookie). It was asked for once per
// sign-in and a refusal was dropped, so every poster drew broken and every song "could
// not be played", with nothing saying why (audit 2026-12-20 WG-9, WP-14). Now a refusal
// is asked again, said on the page when it lasts, and asked again when the server is
// back or a song or a download meets a refusal of it.
import { api, NetworkError } from '../api/client'
import { connection } from '../api/connection'

/** Asks again this long after a refusal, once, before it is said. */
export const PASS_AGAIN_MS = 1500

let refused: string | null = null
let asking: Promise<boolean> | null = null
const listeners = new Set<() => void>()
const set = (next: string | null) => {
  if (next === refused) return
  refused = next
  listeners.forEach((l) => l())
}

async function ask(): Promise<boolean> {
  for (let tries = 0; ; tries++) {
    try {
      await api.cookie()
      set(null)
      return true
    } catch (e) {
      // No answer: the server is away, which the app says already; asked again when it is back.
      if (e instanceof NetworkError) return false
      if (tries >= 1) {
        const words = e instanceof Error && e.message ? e.message : 'Roxy refused it.'
        set(`Pictures and music can't load: Roxy didn't give this browser its pass for them. ${words}`)
        return false
      }
      await new Promise((r) => setTimeout(r, PASS_AGAIN_MS))
    }
  }
}

export const mediaPass = {
  /** Asks for the pass (again); true once the browser has it. One asking at a time. */
  renew(): Promise<boolean> {
    if (!asking) asking = ask().finally(() => (asking = null))
    return asking
  },
  /** Why the browser has no pass, in words, or null while it has one. */
  refused: () => refused,
  subscribe(fn: () => void): () => void {
    listeners.add(fn)
    return () => listeners.delete(fn)
  },
  /** For tests. */
  reset() {
    refused = null
    asking = null
  },
}

// Back from an outage with the pass refused: asked again.
connection.onBack(() => {
  if (refused) void mediaPass.renew()
})
