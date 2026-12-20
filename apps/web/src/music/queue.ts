// The play queue's arithmetic, apart from the audio element and the browser, so it can
// be tested as plain values: what plays next, what shuffle and repeat do to the order.
import type { MusicTrack } from '../api/music'

export type Repeat = 'off' | 'all' | 'one'

export interface Queue {
  /** The songs in the order they will play. */
  tracks: MusicTrack[]
  /** The one playing (or paused on); -1 when the queue is empty. */
  index: number
  /** The order before shuffle was turned on (null while it is off). */
  unshuffled: MusicTrack[] | null
}

export const emptyQueue: Queue = { tracks: [], index: -1, unshuffled: null }

/**
 * Songs as they enter a queue: each entry an object of its own (a song can be in a queue
 * twice, and a list of songs can hold one object twice), which it stays wherever it is
 * moved. See entryKey.
 */
export const entered = (tracks: MusicTrack[]): MusicTrack[] => tracks.map((t) => ({ ...t }))

const entryKeys = new WeakMap<MusicTrack, number>()
let lastEntryKey = 0

/**
 * A name for an entry of the queue that stays its own for as long as the entry is in it.
 * The queue's rows were named by song and place: every row after a song that was moved
 * or taken out got another name, and was made anew, cover and all; and the menu that had
 * asked for the change had no button left to give the keyboard back to.
 */
export function entryKey(entry: MusicTrack): number {
  let key = entryKeys.get(entry)
  if (key == null) {
    key = ++lastEntryKey
    entryKeys.set(entry, key)
  }
  return key
}

/**
 * `order` (the same songs in another order) as the entries of `entries`: the nth of a
 * song in the one is the nth of it in the other. null when the two do not hold the same
 * songs.
 */
export function asEntries(entries: MusicTrack[], order: MusicTrack[]): MusicTrack[] | null {
  if (entries.length !== order.length) return null
  const left = new Map<string, MusicTrack[]>()
  for (const e of entries) left.set(e.id, [...(left.get(e.id) ?? []), e])
  const out: MusicTrack[] = []
  for (const t of order) {
    const e = left.get(t.id)?.shift()
    if (!e) return null
    out.push(e)
  }
  return out
}

/** A stand-in for Math.random in tests. */
export type Random = () => number

/** Fisher-Yates, on a copy. */
export function shuffled<T>(list: T[], random: Random = Math.random): T[] {
  const out = list.slice()
  for (let i = out.length - 1; i > 0; i--) {
    const j = Math.floor(random() * (i + 1))
    ;[out[i], out[j]] = [out[j], out[i]]
  }
  return out
}

/**
 * A new queue: `tracks` starting at `start`. With shuffle the chosen song still plays
 * first and the rest follow in a random order.
 */
export function startQueue(songs: MusicTrack[], start: number, shuffle: boolean, random: Random = Math.random): Queue {
  if (!songs.length) return emptyQueue
  const tracks = entered(songs)
  const at = Math.min(Math.max(start, 0), tracks.length - 1)
  if (!shuffle) return { tracks, index: at, unshuffled: null }
  const rest = tracks.filter((_, i) => i !== at)
  return { tracks: [tracks[at], ...shuffled(rest, random)], index: 0, unshuffled: tracks }
}

/**
 * Shuffle turned on or off while a queue plays. On: what is still to come is shuffled,
 * what was played stays where it was. Off: the order from before, at the same song.
 */
export function setShuffle(q: Queue, on: boolean, random: Random = Math.random): Queue {
  if (q.index < 0) return q
  if (on) {
    if (q.unshuffled) return q
    const upcoming = shuffled(q.tracks.slice(q.index + 1), random)
    return { tracks: [...q.tracks.slice(0, q.index + 1), ...upcoming], index: q.index, unshuffled: q.tracks }
  }
  if (!q.unshuffled) return q
  const current = q.tracks[q.index]
  // The same copy of the song: a song can be in a queue twice, and "the first one of
  // that name" put the player back on the first copy, with what lay between to be
  // played again.
  const at = nthIndex(q.unshuffled, current.id, copyAt(q.tracks, q.index))
  // The queue was edited while shuffled (songs added or removed): the order from before
  // no longer says where everything goes, so the order as it is now stays.
  if (at < 0 || q.unshuffled.length !== q.tracks.length) return { ...q, unshuffled: null }
  return { tracks: q.unshuffled, index: at, unshuffled: null }
}

/**
 * The index to play after the current song ends by itself (`auto`) or Next is pressed.
 * null: nothing follows (the end of the queue with repeat off). Repeat-one holds only
 * for a song ending by itself: pressing Next always moves on.
 */
export function nextIndex(q: Queue, repeat: Repeat, auto: boolean): number | null {
  if (q.index < 0) return null
  if (auto && repeat === 'one') return q.index
  if (q.index + 1 < q.tracks.length) return q.index + 1
  return repeat === 'off' ? null : 0
}

/** The index Previous goes to (it wraps to the end only when the queue repeats). */
export function previousIndex(q: Queue, repeat: Repeat): number | null {
  if (q.index < 0) return null
  if (q.index > 0) return q.index - 1
  return repeat === 'all' ? q.tracks.length - 1 : null
}

/** Songs put right after the one playing ("Play next"), or as the queue when there is none. See addSongs. */
export function insertNext(q: Queue, songs: MusicTrack[]): Queue {
  return addSongs(q, songs, true)
}

/** Songs put at the end ("Add to queue"). See addSongs. */
export function append(q: Queue, songs: MusicTrack[]): Queue {
  return addSongs(q, songs, false)
}

/**
 * Songs put in the queue, each once: right after the one playing (`next`) or at the end.
 * A song the queue holds already is MOVED there and not added again: its entry leaves its
 * place (the first one still to come, or else the last one played) and stays the same
 * entry. The song playing stays where it is. (The owner, 2026-12-20: "Play next" on a
 * song already in the queue put it in twice.) In the order from before the shuffle the
 * new ones go to the end (where else is not said) and the moved ones stay where they were.
 */
function addSongs(q: Queue, songs: MusicTrack[], next: boolean): Queue {
  const once = songs.filter((t, i) => songs.findIndex((u) => u.id === t.id) === i)
  if (!once.length) return q
  if (q.index < 0) return { tracks: entered(once), index: 0, unshuffled: null }
  const playing = q.tracks[q.index]
  const moved = new Set<MusicTrack>()
  const fresh: MusicTrack[] = []
  const block: MusicTrack[] = []
  for (const t of once) {
    if (t.id === playing.id) continue
    const at = heldAt(q, t.id)
    if (at >= 0) {
      moved.add(q.tracks[at])
      block.push(q.tracks[at])
    } else {
      const [entry] = entered([t])
      fresh.push(entry)
      block.push(entry)
    }
  }
  if (!block.length) return q
  const rest = q.tracks.filter((e) => !moved.has(e))
  const index = rest.indexOf(playing)
  const at = next ? index + 1 : rest.length
  return { tracks: [...rest.slice(0, at), ...block, ...rest.slice(at)], index, unshuffled: q.unshuffled ? [...q.unshuffled, ...fresh] : null }
}

/** Where the queue holds song `id` for addSongs: its first entry still to come, else its last one played; -1 for none. */
function heldAt(q: Queue, id: string): number {
  for (let i = q.index + 1; i < q.tracks.length; i++) if (q.tracks[i].id === id) return i
  for (let i = q.index - 1; i >= 0; i--) if (q.tracks[i].id === id) return i
  return -1
}

/**
 * One song taken out. Taking out the one playing moves on to the song that followed it
 * (`changed`: the player must load another song); the last one leaves an empty queue.
 */
export function removeAt(q: Queue, at: number): { queue: Queue; changed: boolean } {
  if (at < 0 || at >= q.tracks.length) return { queue: q, changed: false }
  const gone = q.tracks[at]
  const tracks = q.tracks.filter((_, i) => i !== at)
  const unshuffled = q.unshuffled ? withoutOne(q.unshuffled, gone.id, copyAt(q.tracks, at)) : null
  if (!tracks.length) return { queue: emptyQueue, changed: true }
  if (at < q.index) return { queue: { tracks, index: q.index - 1, unshuffled }, changed: false }
  if (at > q.index) return { queue: { tracks, index: q.index, unshuffled }, changed: false }
  return { queue: { tracks, index: Math.min(q.index, tracks.length - 1), unshuffled }, changed: true }
}

/** Which copy of its song the entry at `index` is: 1 for the first in the list, 2 for the second. */
function copyAt(list: MusicTrack[], index: number): number {
  let n = 0
  for (let i = 0; i <= index; i++) if (list[i].id === list[index].id) n++
  return n
}

/** Where the `copy`-th entry of a song is (the last one there is, when there are fewer); -1 for none. */
function nthIndex(list: MusicTrack[], id: string, copy: number): number {
  let at = -1
  for (let i = 0, n = 0; i < list.length && n < copy; i++) {
    if (list[i].id === id) {
      at = i
      n++
    }
  }
  return at
}

function withoutOne(list: MusicTrack[], id: string, copy = 1): MusicTrack[] {
  const at = nthIndex(list, id, copy)
  return at < 0 ? list : list.filter((_, i) => i !== at)
}

/**
 * A song moved from one place of the queue to another (`to` is where it ends up). The
 * song playing stays the song playing, wherever it or the others go.
 */
export function moveItem(q: Queue, from: number, to: number): Queue {
  const n = q.tracks.length
  if (from < 0 || from >= n || to < 0 || to >= n || from === to) return q
  const tracks = q.tracks.slice()
  const [moved] = tracks.splice(from, 1)
  tracks.splice(to, 0, moved)
  let index = q.index
  if (from === q.index) index = to
  else if (from < q.index && to >= q.index) index = q.index - 1
  else if (from > q.index && to <= q.index) index = q.index + 1
  // An order made by hand is the order: there is no "before shuffle" to go back to.
  return { tracks, index, unshuffled: null }
}

/**
 * How much of a song must be heard for the listen to count: half of it, or four minutes
 * of a long one. (Seconds; a song of unknown length never counts.)
 */
export function heardEnough(durationSeconds: number): number {
  if (!(durationSeconds > 0)) return Infinity
  return Math.min(durationSeconds / 2, 240)
}

/** The line of synced lyrics being sung at `ms` (-1 before the first). */
export function lyricIndexAt(lines: { ms: number }[], ms: number): number {
  let lo = 0
  let hi = lines.length - 1
  let at = -1
  while (lo <= hi) {
    const mid = (lo + hi) >> 1
    if (lines[mid].ms <= ms) {
      at = mid
      lo = mid + 1
    } else hi = mid - 1
  }
  return at
}
