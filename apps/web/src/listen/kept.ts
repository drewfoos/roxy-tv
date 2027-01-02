// What was being listened to, remembered by this browser for each profile: the bar is
// there again after a reload. In the first script (the player itself is not): it says
// whether there is anything to have a bar for.

/** Where it was, as this browser knows it. */
export interface Kept {
  id: string
  positionMs: number
  /** When that was (this browser's clock). */
  at: number
  /** The server has it. */
  told: boolean
}

const keyOf = (profile: string) => 'roxy.listen.last.' + profile

export function readKept(profile: string): Kept | null {
  try {
    const k = JSON.parse(localStorage.getItem(keyOf(profile)) ?? 'null') as Partial<Kept> | null
    if (!k || typeof k.id !== 'string' || typeof k.positionMs !== 'number' || typeof k.at !== 'number') return null
    return { id: k.id, positionMs: k.positionMs, at: k.at, told: k.told === true }
  } catch {
    return null
  }
}

export function writeKept(profile: string, k: Kept | null) {
  try {
    if (k) localStorage.setItem(keyOf(profile), JSON.stringify(k))
    else localStorage.removeItem(keyOf(profile))
  } catch {
    /* kept for this visit only */
  }
}

let here = false
const listeners = new Set<() => void>()

/** Whether something is in the player now (and so has a bar). */
export const presence = {
  get: () => here,
  set(on: boolean) {
    if (on === here) return
    here = on
    listeners.forEach((l) => l())
  },
  subscribe(l: () => void): () => void {
    listeners.add(l)
    return () => listeners.delete(l)
  },
}
