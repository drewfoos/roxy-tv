import { describe, expect, it } from 'vitest'
import type { MusicTrack } from '../api/music'
import { append, asEntries, emptyQueue, entryKey, heardEnough, insertNext, lyricIndexAt, moveItem, nextIndex, previousIndex, removeAt, setShuffle, shuffled, startQueue, type Queue } from './queue'

const song = (id: string): MusicTrack => ({ id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: 180000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '' })
const songs = (...ids: string[]) => ids.map(song)
const ids = (q: Queue) => q.tracks.map((t) => t.id).join('')
/** A "random" that always picks the first of what is left: the shuffle reverses nothing and rotates predictably. */
const first = () => 0

describe('the queue', () => {
  it('starts at the chosen song, in order', () => {
    const q = startQueue(songs('a', 'b', 'c', 'd'), 2, false)
    expect(ids(q)).toBe('abcd')
    expect(q.index).toBe(2)
    expect(q.unshuffled).toBeNull()
    expect(startQueue([], 0, false)).toBe(emptyQueue)
    expect(startQueue(songs('a', 'b'), 9, false).index).toBe(1) // past the end: the last
  })

  it('shuffled, still plays the chosen song first and every song once', () => {
    const q = startQueue(songs('a', 'b', 'c', 'd', 'e'), 2, true)
    expect(q.tracks[0].id).toBe('c')
    expect(q.index).toBe(0)
    expect(ids(q).split('').sort().join('')).toBe('abcde')
    expect(q.unshuffled?.map((t) => t.id).join('')).toBe('abcde')
  })

  it('shuffle on mid-queue leaves what was played and mixes what is to come; off puts the order back at the same song', () => {
    const q = startQueue(songs('a', 'b', 'c', 'd', 'e'), 1, false)
    const on = setShuffle(q, true, first)
    expect(ids(on).slice(0, 2)).toBe('ab')
    expect(ids(on).slice(2).split('').sort().join('')).toBe('cde')
    expect(on.index).toBe(1)
    // Moved on by two songs, then shuffle off: the old order, on the song that is playing.
    const later = { ...on, index: 3 }
    const off = setShuffle(later, false)
    expect(ids(off)).toBe('abcde')
    expect(off.tracks[off.index].id).toBe(later.tracks[3].id)
    expect(off.unshuffled).toBeNull()
    // Turning it on twice, or off when it is off, changes nothing.
    expect(setShuffle(on, true)).toBe(on)
    expect(setShuffle(q, false)).toBe(q)
  })

  it('shuffle off after the queue was edited keeps the order as it is', () => {
    const on = setShuffle(startQueue(songs('a', 'b', 'c'), 0, false), true, first)
    const edited = removeAt(append(on, songs('x')), 1).queue
    // One was added and one removed while shuffled: the two lists still fit, so the order goes back.
    expect(setShuffle(edited, false).unshuffled).toBeNull()
    const longer = { ...on, unshuffled: [...on.unshuffled!, song('zz')] }
    const off = setShuffle(longer, false)
    expect(ids(off)).toBe(ids(on)) // the lists disagree: nothing is reordered
  })

  it('knows what follows', () => {
    const q = startQueue(songs('a', 'b', 'c'), 0, false)
    expect(nextIndex(q, 'off', true)).toBe(1)
    const last = { ...q, index: 2 }
    expect(nextIndex(last, 'off', true)).toBeNull() // the end
    expect(nextIndex(last, 'all', true)).toBe(0)
    expect(nextIndex(last, 'one', true)).toBe(2) // the same again, by itself
    expect(nextIndex(last, 'one', false)).toBe(0) // Next pressed: on, around the end
    expect(nextIndex(q, 'one', false)).toBe(1)
    expect(nextIndex(emptyQueue, 'all', true)).toBeNull()
  })

  it('knows what came before', () => {
    const q = startQueue(songs('a', 'b', 'c'), 1, false)
    expect(previousIndex(q, 'off')).toBe(0)
    const firstSong = { ...q, index: 0 }
    expect(previousIndex(firstSong, 'off')).toBeNull()
    expect(previousIndex(firstSong, 'all')).toBe(2)
    expect(previousIndex(emptyQueue, 'all')).toBeNull()
  })

  it('"play next" goes right after the song playing; "add to queue" at the end', () => {
    const q = startQueue(songs('a', 'b', 'c'), 1, false)
    expect(ids(insertNext(q, songs('x', 'y')))).toBe('abxyc')
    expect(insertNext(q, songs('x')).index).toBe(1)
    expect(ids(append(q, songs('x')))).toBe('abcx')
    // Into an empty queue: they are the queue.
    expect(ids(insertNext(emptyQueue, songs('x')))).toBe('x')
    expect(append(emptyQueue, songs('x', 'y')).index).toBe(0)
    expect(insertNext(q, [])).toBe(q)
  })

  // The owner, 2026-12-20: "Play next" on a song that was in the queue already put it in
  // twice. A song the queue holds is moved, and stays the same entry (its row is not made anew).
  it('"play next" and "add to queue" move a song the queue holds instead of adding it twice', () => {
    const q = startQueue(songs('a', 'b', 'c', 'd', 'e'), 1, false)
    const d = q.tracks[3]
    const next = insertNext(q, songs('d'))
    expect(ids(next)).toBe('abdce')
    expect(next.tracks[2]).toBe(d)
    expect(next.index).toBe(1)
    expect(ids(append(q, songs('c')))).toBe('abdec')
    // A song played already: it leaves its place behind, and the one playing is still the one playing.
    const played = insertNext(q, songs('a'))
    expect(ids(played)).toBe('bacde')
    expect(played.tracks[played.index].id).toBe('b')
    // The song playing stays where it is: nothing to do.
    expect(insertNext(q, songs('b'))).toBe(q)
    expect(append(q, songs('b'))).toBe(q)
    // Some held, some new, the one playing among them: in the order handed, each once.
    expect(ids(insertNext(q, songs('e', 'x', 'b', 'x')))).toBe('abexcd')
    expect(ids(append(q, songs('x', 'x', 'a')))).toBe('bcdexa')
    // In a queue that holds a song twice (a playlist can) the one still to come moves.
    const twice = startQueue(songs('a', 'b', 'c', 'a'), 1, false)
    expect(ids(insertNext(twice, songs('a')))).toBe('abac')
    expect(insertNext(twice, songs('a')).tracks[2]).toBe(twice.tracks[3])
    // Into an empty queue each once too.
    expect(ids(insertNext(emptyQueue, songs('x', 'y', 'x')))).toBe('xy')
  })

  it('a song moved while shuffled keeps its place in the order from before', () => {
    let q = setShuffle(startQueue(songs('a', 'b', 'c', 'd'), 0, false), true, () => 0)
    const before = q.unshuffled!.map((t) => t.id).join('')
    q = insertNext(q, [q.tracks[3]])
    expect(q.unshuffled!.map((t) => t.id).join('')).toBe(before)
    expect(q.tracks.length).toBe(4)
    q = insertNext(q, songs('x'))
    expect(q.unshuffled!.map((t) => t.id).join('')).toBe(before + 'x')
    expect(ids(setShuffle(q, false))).toBe('abcdx')
  })

  it('removes a song without losing its place', () => {
    const q = startQueue(songs('a', 'b', 'c', 'd'), 2, false)
    const before = removeAt(q, 0)
    expect(ids(before.queue)).toBe('bcd')
    expect(before.queue.index).toBe(1) // still on c
    expect(before.changed).toBe(false)
    const after = removeAt(q, 3)
    expect(after.queue.index).toBe(2)
    expect(after.changed).toBe(false)
    // The one playing: the song after it takes its place.
    const current = removeAt(q, 2)
    expect(current.queue.tracks[current.queue.index].id).toBe('d')
    expect(current.changed).toBe(true)
    // The last one playing: the one before it.
    const end = removeAt({ ...q, index: 3 }, 3)
    expect(end.queue.tracks[end.queue.index].id).toBe('c')
    // The only one: nothing is left.
    expect(removeAt(startQueue(songs('a'), 0, false), 0).queue).toBe(emptyQueue)
    expect(removeAt(q, 9).queue).toBe(q)
  })

  // Each entry of a queue has a name of its own that stays with it. The queue's rows were
  // named by song and place: every row after a song that was moved or taken out was
  // made anew, cover and all, and the menu that had asked for it had no button left to
  // give the keyboard back to.
  it('names every entry, and the name stays with the entry wherever it goes', () => {
    const same = song('a')
    let q = startQueue([same, song('b'), same, song('c')], 1, false)
    const names = () => q.tracks.map((t) => t.id + entryKey(t))
    const before = names()
    expect(new Set(before.map((n) => n.slice(1))).size).toBe(4) // also the song that is in it twice
    const [a1, b, a2, c] = before
    q = moveItem(q, 3, 0)
    expect(names()).toEqual([c, a1, b, a2])
    q = removeAt(q, 1).queue
    expect(names()).toEqual([c, b, a2])
    q = insertNext(q, [song('x')])
    q = append(q, [song('y'), song('z')])
    expect(names().filter((n) => !n.startsWith('x') && !n.startsWith('y') && !n.startsWith('z'))).toEqual([c, b, a2])
    expect(new Set(names()).size).toBe(6)
    // Shuffled and put back: the same entries.
    const shuffledAndBack = setShuffle(setShuffle(q, true, () => 0.3), false)
    expect(shuffledAndBack.tracks.map((t) => t.id + entryKey(t)).sort()).toEqual(names().sort())
    q = setShuffle(q, true, () => 0.3)
    expect(q.unshuffled!.map((t) => t.id + entryKey(t)).sort()).toEqual(names().sort())
    // The songs handed in are not the entries: a list keeps its own objects.
    expect(q.tracks.includes(same)).toBe(false)
  })

  it('says an order in the entries of another list of the same songs', () => {
    const q = startQueue(songs('a', 'b', 'a'), 0, false)
    const order = asEntries(q.tracks, songs('b', 'a', 'a'))!
    expect(order.map((t) => entryKey(t))).toEqual([q.tracks[1], q.tracks[0], q.tracks[2]].map((t) => entryKey(t)))
    expect(asEntries(q.tracks, songs('a', 'b'))).toBeNull()
    expect(asEntries(q.tracks, songs('a', 'b', 'c'))).toBeNull()
  })

  it('shuffles without losing or repeating anything', () => {
    const list = ['a', 'b', 'c', 'd', 'e', 'f']
    const out = shuffled(list)
    expect(out.slice().sort()).toEqual(list)
    expect(list).toEqual(['a', 'b', 'c', 'd', 'e', 'f']) // the list given is left alone
  })
})

describe('counting a listen', () => {
  it('needs half the song, or four minutes of a long one', () => {
    expect(heardEnough(200)).toBe(100)
    expect(heardEnough(600)).toBe(240)
    expect(heardEnough(0)).toBe(Infinity)
    expect(heardEnough(NaN)).toBe(Infinity)
  })
})

describe('the lyrics line being sung', () => {
  const lines = [{ ms: 1000 }, { ms: 5000 }, { ms: 5000 }, { ms: 9000 }]
  it('is the last line that has started', () => {
    expect(lyricIndexAt(lines, 0)).toBe(-1)
    expect(lyricIndexAt(lines, 1000)).toBe(0)
    expect(lyricIndexAt(lines, 4999)).toBe(0)
    expect(lyricIndexAt(lines, 5000)).toBe(2) // two lines at one time: the later of them
    expect(lyricIndexAt(lines, 99999)).toBe(3)
    expect(lyricIndexAt([], 5)).toBe(-1)
  })
})

describe('moving a song in the queue', () => {
  const q = () => startQueue(songs('a', 'b', 'c', 'd', 'e'), 2, false) // a b [c] d e
  const order = (x: Queue) => ids(x) + ':' + x.tracks[x.index].id
  it('keeps the song playing the song playing', () => {
    expect(order(moveItem(q(), 0, 4))).toBe('bcdea:c') // from before it to after it
    expect(order(moveItem(q(), 4, 0))).toBe('eabcd:c') // from after it to before it
    expect(order(moveItem(q(), 3, 4))).toBe('abced:c') // among what follows
    expect(order(moveItem(q(), 0, 1))).toBe('bacde:c') // among what was played
    expect(order(moveItem(q(), 2, 0))).toBe('cabde:c') // the song playing itself
    expect(order(moveItem(q(), 2, 4))).toBe('abdec:c')
    expect(order(moveItem(q(), 1, 2))).toBe('acbde:c') // onto its place from before
    expect(order(moveItem(q(), 3, 2))).toBe('abdce:c') // onto its place from after
  })
  it('does nothing for a place that is not there, and forgets the order from before shuffle', () => {
    const queue = q()
    expect(moveItem(queue, 0, 0)).toBe(queue)
    expect(moveItem(queue, -1, 2)).toBe(queue)
    expect(moveItem(queue, 1, 9)).toBe(queue)
    const shuffledQueue = setShuffle(queue, true, first)
    expect(moveItem(shuffledQueue, 3, 4).unshuffled).toBeNull()
  })
})
