import { useSyncExternalStore } from 'react'

/** How pages are drawn in this browser (how a series is read is the profile's: MangaChoices). */
export interface Look {
  /** A page, or a pair, whole in the window; or as wide as it. */
  fit: 'page' | 'width'
  back: 'black' | 'grey' | 'white'
  slide: boolean
  /** How wide a strip is at most, in CSS pixels. */
  strip: number
}

export const STRIP_MIN = 400
export const STRIP_MAX = 1600
const START: Look = { fit: 'page', back: 'black', slide: true, strip: 800 }
const KEY = 'roxy:manga-look'

function read(): Look {
  try {
    const l = JSON.parse(localStorage.getItem(KEY) ?? '{}') as Partial<Look>
    return {
      fit: l.fit === 'width' ? 'width' : 'page',
      back: l.back === 'grey' || l.back === 'white' ? l.back : 'black',
      slide: l.slide !== false,
      strip: typeof l.strip === 'number' && l.strip >= STRIP_MIN && l.strip <= STRIP_MAX ? l.strip : START.strip,
    }
  } catch {
    return START
  }
}

let now: Look | null = null
const listeners = new Set<() => void>()

export const look = {
  get: () => (now ??= read()),
  set(change: Partial<Look>) {
    now = { ...look.get(), ...change }
    try {
      localStorage.setItem(KEY, JSON.stringify(now))
    } catch {
      /* it holds for this visit */
    }
    listeners.forEach((l) => l())
  },
  /** For tests: read again from what is kept. */
  forget: () => {
    now = null
  },
}

export function useLook(): Look {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l)
      return () => listeners.delete(l)
    },
    look.get,
    look.get,
  )
}
