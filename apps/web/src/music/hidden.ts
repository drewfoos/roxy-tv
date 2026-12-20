// "Not interested" (music Discover): what the profile just said it does not want
// suggested is gone from every page at once, before any of them is read again; the
// server leaves it out from then on. The note that says so offers to take it back.
import { useSyncExternalStore } from 'react'
import { discover, type DiscoverCard } from '../api/musicDiscover'
import { session } from '../api/session'
import { toast } from './toast'

const hidden = new Set<string>()
let version = 0
const listeners = new Set<() => void>()
const name = (card: Pick<DiscoverCard, 'kind' | 'key'>) => card.kind + ':' + card.key

const changed = () => {
  version++
  listeners.forEach((l) => l())
}

// A profile's: forgotten when the profile is another.
let owner = session.get()?.profileId ?? null
session.subscribe(() => {
  const now = session.get()?.profileId ?? null
  if (now === owner) return
  owner = now
  if (!hidden.size) return
  hidden.clear()
  changed()
})

export const hides = {
  has: (card: Pick<DiscoverCard, 'kind' | 'key'>) => hidden.has(name(card)),
  /** Hides a card from the profile's suggestions, and says so with a way back. */
  async hide(card: DiscoverCard): Promise<void> {
    hidden.add(name(card))
    changed()
    try {
      await discover.hide(card)
    } catch {
      hidden.delete(name(card))
      changed()
      toast.show('That could not be saved')
      return
    }
    toast.show(card.kind === 'artist' ? `${card.title} will not be suggested again` : `“${card.title}” will not be suggested again`, undefined, { label: 'Undo', onSelect: () => void hides.show(card) })
  },
  /** Takes a hiding back. */
  async show(card: DiscoverCard): Promise<void> {
    try {
      await discover.hide(card, true)
    } catch {
      toast.show('That could not be taken back')
      return
    }
    hidden.delete(name(card))
    changed()
  },
  /** For tests: as a page just loaded. */
  reset() {
    hidden.clear()
    changed()
  },
}

/** Counts the changes: whoever shows suggestions is drawn again, and may read its rows again. */
export function useHiddenVersion(): number {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l)
      return () => {
        listeners.delete(l)
      }
    },
    () => version,
    () => version,
  )
}
