// What is next in line, as the pages and the player's bar show it: one list for all of
// them, read once and kept as every change is answered.
import { useEffect, useSyncExternalStore } from 'react'
import { listen, type ListenItem } from '../api/listen'
import { session } from '../api/session'
import { saveOrSay } from '../app/saving'
import { toast } from '../music/toast'
import { listenChanges } from './player'

let items: ListenItem[] | null = null
let asked = false
const listeners = new Set<() => void>()
const set = (next: ListenItem[] | null) => {
  items = next
  listeners.forEach((l) => l())
}
let whose = session.get()?.profileId ?? null
session.subscribe(() => {
  const now = session.get()?.profileId ?? null
  if (now === whose) return
  whose = now
  asked = false
  set(null)
})

/** Kept from an answer that had it (the page's own). */
export function knowNext(next: ListenItem[]) {
  asked = true
  set(next)
}

function read() {
  asked = true
  listen.home().then(
    (h) => set(h.next),
    () => (asked = false), // (the next one who wants it asks again)
  )
}
listenChanges.subscribe(() => {
  if (listeners.size) read()
})

/** The line; null while it is not known. */
export function useNext(): ListenItem[] | null {
  useEffect(() => {
    if (!asked) read()
  }, [])
  return useSyncExternalStore(
    (l) => {
      listeners.add(l)
      return () => void listeners.delete(l)
    },
    () => items,
    () => null,
  )
}

const quoted = (item: Pick<ListenItem, 'title'>) => `"${item.title}"`

/** One more in line, at its end or at its front. */
export async function addNext(item: ListenItem, first = false) {
  const ok = await saveOrSay({ what: quoted(item), done: 'added to Up next' }, async () => set((await listen.addNext(item.id, first)).next))
  if (ok) toast.show(first ? 'Plays next' : 'Added to Up next')
}

export async function removeNext(item: ListenItem) {
  const was = items
  if (was) set(was.filter((x) => x.id !== item.id))
  const ok = await saveOrSay({ what: quoted(item), done: 'taken out of Up next' }, async () => set((await listen.removeNext(item.id)).next))
  if (!ok && was) set(was)
}

/** The line as the person has put it. */
export async function moveNext(from: number, to: number) {
  const was = items
  if (!was || from === to) return
  const now = [...was]
  now.splice(to, 0, ...now.splice(from, 1))
  set(now)
  const ok = await saveOrSay({ what: 'Up next', done: 'put in that order' }, async () => set((await listen.setNext(now.map((x) => x.id))).next))
  if (!ok) set(was)
}

/** For tests. */
export function resetNextForTests() {
  asked = false
  items = null
}
