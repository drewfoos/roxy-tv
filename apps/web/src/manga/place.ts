// How far one is in a volume, as the server is told it (PUT /v1/manga/volumes/{id}/progress).
//
// Told a moment after the page stops turning, and at once when the reader closes. A place
// the server has not taken is kept in this browser with the time it was reached and told
// again: while the reader is open, when the server is back, and when manga is next opened
// here. The server goes by that time, so an old place never undoes a newer one.
import { manga } from '../api/manga'
import { connection } from '../api/connection'
import { session } from '../api/session'

export interface Place {
  page: number
  /** When it was reached (Date.now()). */
  at: number
}

export const SETTLE_MS = 1200
export const AGAIN_FIRST_MS = 4000
export const AGAIN_MOST_MS = 30_000

const whose = () => session.get()?.profileId ?? undefined
const drawer = (profile = whose()) => 'roxy:manga-unsent:' + (profile ?? '')

function kept(in_ = drawer()): Record<string, Place> {
  try {
    const all = JSON.parse(localStorage.getItem(in_) ?? '{}') as Record<string, Place>
    return all && typeof all === 'object' && !Array.isArray(all) ? all : {}
  } catch {
    return {}
  }
}

function keep(id: string, place: Place | null, in_ = drawer()) {
  try {
    const all = kept(in_)
    if (place) all[id] = place
    else delete all[id]
    if (Object.keys(all).length) localStorage.setItem(in_, JSON.stringify(all))
    else localStorage.removeItem(in_)
  } catch {
    /* nowhere to keep it: it is still told from memory */
  }
}

/** The place of a volume the server has not been told of, if there is one. */
export function unsentPlace(id: string, in_ = drawer()): Place | null {
  const p = kept(in_)[id]
  return p && Number.isInteger(p.page) && p.page >= 0 && Number.isFinite(p.at) ? p : null
}

/** An answer that will be the same however often it is asked: the volume is gone, or has no such page. */
const isFinal = (e: unknown) => {
  const status = (e as { status?: number } | null)?.status ?? 0
  return status >= 400 && status < 500 && status !== 401 && status !== 408 && status !== 429
}

/** Tells the server the places kept from before. Quiet: what is not taken stays for the next time. */
export async function tellUnsent(): Promise<void> {
  // (Whoever is there by the time the last of them goes: they are the places of this profile.)
  const profile = whose()
  const in_ = drawer(profile)
  for (const id of Object.keys(kept(in_))) {
    const p = unsentPlace(id, in_)
    if (!p) {
      keep(id, null, in_)
      continue
    }
    try {
      await manga.progress(id, p.page, new Date(p.at), profile)
    } catch (e) {
      if (!isFinal(e)) return
    }
    if (unsentPlace(id, in_)?.at === p.at) keep(id, null, in_)
  }
}

/**
 * Reads a page that shows how far one is, once the server knows it: coming out of the
 * reader, the last page turned is still on its way.
 */
export async function afterPlaces<T>(read: () => Promise<T>): Promise<T> {
  await tellUnsent()
  return read()
}

/** Keeps one volume's place while it is read. `trouble`: told whether the server has it, when that changes. */
export class PlaceKeeper {
  private waiting: Place | null = null
  private sending = false
  private timer: ReturnType<typeof setTimeout> | null = null
  private again = AGAIN_FIRST_MS
  private closed = false
  private failing = false
  private readonly off: () => void
  /** Who reads: the place is this profile's, whoever is there when it is told. */
  private readonly profile = whose()
  private readonly where = drawer(this.profile)

  constructor(
    private readonly id: string,
    private readonly pages: number,
    private readonly trouble: (notSaved: boolean) => void = () => {},
  ) {
    this.off = connection.onBack(() => this.waiting && void this.send())
  }

  /** The reader is at this page. The last page is told at once: the volume is read. */
  reached(page: number) {
    this.waiting = { page, at: Date.now() }
    keep(this.id, this.waiting, this.where)
    this.later(page >= this.pages - 1 ? 0 : SETTLE_MS)
  }

  /** Tells what has not been told, now: the page is going away. */
  flush() {
    if (this.waiting) void this.send()
  }

  close() {
    this.closed = true
    this.flush()
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.off()
  }

  private later(ms: number) {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (this.closed) return
    if (ms === 0) void this.send()
    else this.timer = setTimeout(() => void this.send(), ms)
  }

  private async send() {
    const p = this.waiting
    if (!p || this.sending) return
    this.sending = true
    let ok = true
    try {
      await manga.progress(this.id, p.page, new Date(p.at), this.profile)
    } catch (e) {
      ok = isFinal(e)
    }
    this.sending = false
    if (ok) {
      this.again = AGAIN_FIRST_MS
      if (unsentPlace(this.id, this.where)?.at === p.at) keep(this.id, null, this.where)
      if (this.waiting === p) this.waiting = null
      else if (this.waiting) this.closed ? void this.send() : this.later(this.waiting.page >= this.pages - 1 ? 0 : SETTLE_MS)
    } else if (!this.closed) {
      this.later(this.again)
      this.again = Math.min(AGAIN_MOST_MS, this.again * 2)
    }
    if (this.failing === ok) {
      this.failing = !ok
      if (!this.closed) this.trouble(!ok)
    }
  }
}
