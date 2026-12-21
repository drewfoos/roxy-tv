// A tab left open across an update of the server keeps the old build of the web, which
// may not know the shape of a newer answer: a page then crashed with JavaScript's own
// words ("Cannot read properties of undefined (reading 'find')", audit 2026-12-20
// WG-16). The server's version string does not change from build to build; the page's
// own script does (its name carries a hash of what is in it). So the page the server
// sends now is read, now and then, and its script's name compared with this one's: a
// newer build is said, with Reload.
import { connection } from '../api/connection'

/** The least time between two looks (a look is a small page of the server's). */
export const LOOK_EVERY_MS = 5 * 60 * 1000

/** The name of a page's own module script: "/assets/index-AbC123.js". */
export function entryOf(html: string): string | null {
  const m = /<script[^>]*type="module"[^>]*src="([^"]+)"/i.exec(html) ?? /<script[^>]*src="([^"]+)"[^>]*type="module"/i.exec(html)
  return m ? m[1] : null
}

/** This page's own (null in development, where it is not a built file). */
function ownEntry(): string | null {
  if (typeof document === 'undefined') return null
  const src = document.querySelector<HTMLScriptElement>('script[type="module"][src]')?.getAttribute('src') ?? null
  return src && src.includes('/assets/') ? src : null
}

let newer = false
let lastLook = 0
const listeners = new Set<() => void>()

export const newBuild = {
  /** True once the server sends a newer build of the web than this tab runs. */
  get: () => newer,
  subscribe(fn: () => void): () => void {
    listeners.add(fn)
    return () => listeners.delete(fn)
  },
  /** Looks (at most once in LOOK_EVERY_MS unless `now`). */
  async look(now = false): Promise<boolean> {
    const mine = ownEntry()
    if (!mine || newer) return newer
    if (!now && Date.now() - lastLook < LOOK_EVERY_MS) return newer
    lastLook = Date.now()
    try {
      const res = await fetch('/', { cache: 'no-store', headers: { Accept: 'text/html' } })
      if (!res.ok) return newer
      const theirs = entryOf(await res.text())
      if (theirs && theirs !== mine) {
        newer = true
        listeners.forEach((l) => l())
      }
    } catch {
      /* not answered: looked at again later */
    }
    return newer
  },
  /** For tests. */
  reset() {
    newer = false
    lastLook = 0
  },
}

if (typeof window !== 'undefined') {
  // The server back after being away is the usual moment of an update (a restart).
  connection.onBack(() => void newBuild.look(true))
  window.addEventListener('focus', () => void newBuild.look())
}
