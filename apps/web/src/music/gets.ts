// The profile's gets (music Discover): the songs it asked the music source for, and how
// each stands. One store for every page that shows a suggestion: a card on a row, the
// same song on an artist's page and in a search are the same get, and all of them change
// together when it moves on.
//
// The server is asked how they stand only while one is under way: every few seconds
// while one is waiting or being fetched, once a minute while the source holds every one
// of them back, and not at all otherwise. It goes on being asked when the page that
// started a get is left, so the song's arrival is said wherever the listener is by then.
import { useSyncExternalStore } from 'react'
import { ApiError, NetworkError } from '../api/client'
import { tick } from '../api/music'
import { discover, underWay, type DiscoverCard, type DiscoverGet, type DiscoverLimits } from '../api/musicDiscover'
import { session } from '../api/session'
import { player } from './player'
import { toast } from './toast'

/** How often the gets are asked about while one is waiting or being fetched. */
export const GETS_POLL_MS = 4000
/** The same while the source holds every one of them back. */
export const GETS_LATER_MS = 60_000
/** And after the server did not answer. */
export const GETS_RETRY_MS = 15_000

let list: DiscoverGet[] = []
let byKey = new Map<string, DiscoverGet>()
let limits: DiscoverLimits | null = null
/** Whether the server's list has been read for this profile since the page loaded. */
let read = false
let timer: ReturnType<typeof setTimeout> | undefined
let asking: Promise<void> | null = null
/** Counts the profiles there have been: an answer asked for the one since left is dropped. */
let profiles = 0
/** When (tick) a press here last changed the list: a list asked for before it is the older word. */
let pressedAt = 0
const listeners = new Set<() => void>()
/** The gets a press here asked for, or that were seen under way: their ending is said once. */
const awaited = new Set<string>()

const changed = () => listeners.forEach((l) => l())

function subscribe(l: () => void) {
  listeners.add(l)
  return () => {
    listeners.delete(l)
  }
}

// They are a profile's: gone when the profile is another, or nobody is signed in.
let owner = session.get()?.profileId ?? null
session.subscribe(() => {
  const now = session.get()?.profileId ?? null
  if (now === owner) return
  owner = now
  reset()
})

function reset() {
  profiles++
  clearTimeout(timer)
  timer = undefined
  asking = null
  list = []
  byKey = new Map()
  limits = null
  read = false
  pressedAt = 0
  awaited.clear()
  changed()
}

/** The song's arrival (or its failing), said once for a get that was waited for here. */
function sayEnded(was: DiscoverGet | undefined, now: DiscoverGet) {
  if (!awaited.has(now.id) || underWay(now.state)) return
  awaited.delete(now.id)
  if (!was || !underWay(was.state)) return // (it had ended before this page knew of it: old news)
  const track = now.track
  if ((now.state === 'done' || now.state === 'found') && track) {
    toast.show(`${now.title} is in your library`, undefined, { label: 'Play', onSelect: () => player.playTracks([track], 0, { shuffle: false }) })
  } else if (now.state === 'failed') {
    toast.show(failedWords(now) ? `${now.title}: ${failedWords(now)}` : `${now.title} could not be fetched`, 5000)
  }
}

/** The reasons a failed get gives that the server words itself (docs/api/music-discover.md). */
const KNOWN_REASONS = new Set(['not_found', 'refused', 'too_long', 'no_room', 'lost', 'unseen', 'source_away', 'source_changed', 'unsupported', 'rejected'])
/**
 * Why a get failed, for a person: the server's words for a reason it knows; for a word of
 * the source's own, plain words ("an error in the helper (TypeError)" was shown: WG-15).
 */
export function failedWords(g: DiscoverGet): string {
  if (g.reason && !KNOWN_REASONS.has(g.reason)) return "It couldn't be fetched. The source had a problem."
  return g.message ?? ''
}

/** The same get, standing as it stood: whoever draws it need not draw it again. */
const same = (a: DiscoverGet, b: DiscoverGet) =>
  a.id === b.id && a.state === b.state && a.progress === b.progress && a.updatedAt === b.updatedAt && a.message === b.message && a.retryAt === b.retryAt && a.track?.id === b.track?.id

/** Takes the server's list as it is now. */
function take(next: DiscoverGet[], nextLimits?: DiscoverLimits) {
  const before = new Map(list.map((g) => [g.id, g]))
  list = next.map((g) => {
    const was = before.get(g.id)
    return was && same(was, g) ? was : g
  })
  byKey = new Map()
  // (The list is the newest first: a song asked for again after it failed is its newest get.)
  for (const g of list) if (!byKey.has(g.key)) byKey.set(g.key, g)
  // How many are under way is the list's own word; how many were asked for today is the server's.
  if (nextLimits) limits = nextLimits
  else if (limits) limits = { ...limits, underWay: list.filter((g) => underWay(g.state)).length }
  read = true
  for (const g of list) {
    if (underWay(g.state)) awaited.add(g.id)
    else sayEnded(before.get(g.id), g)
  }
  // One that is gone from the list was taken off it (here or on another device).
  for (const id of awaited) if (!list.some((g) => g.id === id)) awaited.delete(id)
  changed()
  schedule()
}

/** When the server is asked next, by what is under way (0: not at all). */
export function pollAfter(gets: DiscoverGet[]): number {
  let wait = 0
  for (const g of gets) {
    if (g.state === 'queued' || g.state === 'fetching') return GETS_POLL_MS
    if (g.state === 'later') wait = GETS_LATER_MS
  }
  return wait
}

function schedule(after = pollAfter(list)) {
  clearTimeout(timer)
  timer = undefined
  if (!after) return
  timer = setTimeout(() => {
    timer = undefined
    // A tab nobody looks at asks nothing; it looks again when its turn comes round.
    if (typeof document !== 'undefined' && document.hidden) return schedule(after)
    void refresh()
  }, after)
}

/** Asks the server how the gets stand. One question at a time: a second asker waits for the first's answer. */
function refresh(): Promise<void> {
  if (asking) return asking
  const of = profiles
  const asked = tick()
  const me: Promise<void> = discover.gets().then(
    (r) => {
      if (of !== profiles) return
      if (asking === me) asking = null
      // Asked before a press here changed the list: the older word. Asked again in its turn.
      if (asked < pressedAt) return schedule()
      take(r.gets ?? [], r.limits)
    },
    (e) => {
      if (of !== profiles) return
      if (asking === me) asking = null
      // No source any more (or signed out): nothing to ask about. Else it is asked again in a while, as long as something is under way.
      if (e instanceof ApiError && !(e instanceof NetworkError) && (e.status === 404 || e.status === 401)) return
      if (pollAfter(list)) schedule(GETS_RETRY_MS)
    },
  )
  asking = me
  return me
}

export const gets = {
  subscribe,
  /** The profile's get of the song a card is of (by the card's key), as far as is known here. */
  of: (key: string): DiscoverGet | undefined => byKey.get(key),
  list: () => list,
  limits: () => limits,
  /**
   * A page's answer came with the profile's gets. `asked`: when (tick) the answer was
   * asked for; one asked for before the last press here is the older word, and left.
   */
  seen(next: DiscoverGet[] | undefined, nextLimits: DiscoverLimits | undefined, asked: number) {
    if (next && asked >= pressedAt) take(next, nextLimits)
  },
  /** A page that shows cards without the list (an artist's, an album's, a search) has it read, once. */
  want() {
    if (!read) void refresh()
  },
  refresh,
  /**
   * Asks for a card's song. Says what came of it when it is refused; the arrival is said
   * later, by whoever is asking then. True when the song is being got.
   */
  async ask(card: DiscoverCard): Promise<boolean> {
    const of = profiles
    try {
      const got = await discover.get(card)
      if (of !== profiles) return false
      pressedAt = tick()
      awaited.add(got.id)
      take([got, ...list.filter((g) => g.id !== got.id && !(g.key === got.key && g.state === 'failed'))])
      return true
    } catch (e) {
      toast.show(e instanceof ApiError && e.message ? e.message : 'That song could not be asked for', 4200)
      // "It is in the library already", "too many": the list as the server has it says the rest.
      if (of === profiles && e instanceof ApiError && !(e instanceof NetworkError)) void refresh()
      return false
    }
  },
  /** Takes a get off the list (one under way is given up). */
  async giveUp(get: DiscoverGet): Promise<boolean> {
    const of = profiles
    try {
      await discover.giveUp(get.id)
    } catch (e) {
      // (Not there any more is as good as taken off.)
      if (!(e instanceof ApiError) || e.status !== 404) {
        toast.show('That could not be taken off the list')
        return false
      }
    }
    if (of !== profiles) return false
    pressedAt = tick()
    awaited.delete(get.id)
    take(list.filter((g) => g.id !== get.id))
    return true
  },
  /** For tests: as a page just loaded. */
  reset,
}

/**
 * The get of the song a card is of: the store's word once it has the profile's list, the
 * card's own until then. Whoever reads it is drawn again when that get moves on, and not
 * when another does.
 */
export function useGet(card: Pick<DiscoverCard, 'key' | 'get'>): DiscoverGet | undefined {
  const mine = useSyncExternalStore(
    subscribe,
    () => (read ? (byKey.get(card.key) ?? null) : undefined),
    () => undefined,
  )
  return mine === undefined ? card.get : (mine ?? undefined)
}

/** How many gets the profile may have, and has (null until the list was read). */
export function useGetLimits(): DiscoverLimits | null {
  return useSyncExternalStore(
    subscribe,
    () => limits,
    () => null,
  )
}
