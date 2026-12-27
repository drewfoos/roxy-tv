// A line too slow for the songs. A song that comes slower than it plays was played in
// pieces: a second of it, silence, a second more, to its end and through the next one. So
// how fast it comes is measured (SongPace), and once it runs dry it is asked for as light
// as the line carries (lighterFor), from where it stands; the songs after it too, for a
// while (LineLimit). The phone's rule, number for number (SlowLine.kt in apps/android,
// music audit 2026-12-27, MA-9): the two tests are the same cases, change both.
import type { Quality } from './prefs'

/** What a song is asked for as on a slow line, kbit/s: the best that fits. (Under Opus at 64 there is nothing worth hearing.) */
export const LIGHTER = [320, 192, 128, 96, 64]

/** How much of what the line was seen to carry a song may take. */
export const LINE_SHARE = 0.8

/**
 * The kbit/s to ask for when a song of `has` kbit/s comes at `part` of the speed it plays
 * at: the best of LIGHTER that fits in LINE_SHARE of what the line carries, or the lightest
 * of them when none does. Null: that is no lighter than the song is, or what the song takes
 * is not known.
 */
export function lighterFor(has: number, part: number): number | null {
  if (!(has > 0)) return null
  const fits = has * part * LINE_SHARE
  const to = LIGHTER.find((k) => k <= fits) ?? LIGHTER[LIGHTER.length - 1]
  return to < has ? to : null
}

/** The lighter of a quality as it is set and what the line carries (kbit/s; null: anything). */
export function lighterOf(quality: Quality, kbps: number | null): Quality | number {
  if (kbps == null) return quality
  return (quality === 'original' ? Infinity : quality) <= kbps ? quality : kbps
}

/**
 * How far back the speed of a song is looked at, how much of that is needed to say one, and
 * how long nothing may come for it to be one. (Half as far back as on the phone: a browser
 * has 10 to 20 s in hand and runs dry that soon after a line got slow, so further back it
 * was still the fast line; Firefox was sent twice what the line carried, and ran dry again.)
 */
export const PACE_WINDOW_MS = 10_000
export const PACE_NEEDS_MS = 4_000
export const PACE_BREAK_MS = 3_000
/** What came in this long says how it comes just now: less than half of the speed said, and that speed is not believed yet (partDry). */
export const PACE_LATELY_MS = 2_000
/** At this part of a song's speed and above, the line is not what it ran dry for. */
export const PACE_ENOUGH = 0.95

/**
 * How fast a song comes against how fast it plays: 0.6 is three fifths of what it takes.
 * By how much of it was there at each second of late, so by the song's own time, whatever
 * its bitrate does.
 */
export class SongPace {
  /** When it was looked at, and how much of the song was there then (ms of the song). */
  private seen: [at: number, come: number][] = []
  private id: string | null = null
  /** When something of it last came. */
  private grew = 0
  /** Since when it has run dry; null: it plays. */
  private dry: number | null = null
  constructor(private now: () => number = () => performance.now()) {}

  /** The last speed that could be said of this song (a song that is all there comes no more, and its line is still the line). */
  latest: number | null = null

  /** What was seen says nothing any more: the song was dragged to another place, or opened again. */
  forget() {
    this.seen = []
    this.latest = null
    this.dry = null
  }

  /** Looked at every second or so while a song is meant to play (`dry`: it ran dry and waits). */
  look(id: string, comeMs: number, dry = false) {
    const now = this.now()
    if (id !== this.id || (this.seen.at(-1)?.[1] ?? 0) > comeMs) this.forget()
    this.id = id
    this.dry = dry ? (this.dry ?? now) : null
    const last = this.seen.at(-1)
    // Nothing had come for a while (a line that was gone, a server still making the song
    // ready, a browser with enough in hand): how fast it came before says nothing of how
    // fast it comes now, and the wait itself is no speed.
    if (last && comeMs > last[1] && now - this.grew > PACE_BREAK_MS) this.seen = [last]
    if (!last || comeMs > last[1]) this.grew = now
    this.seen.push([now, comeMs])
    while (now - this.seen[0][0] > PACE_WINDOW_MS) this.seen.shift()
    this.latest = this.part() ?? this.latest
  }

  /** The song's speed of late; null: too little was seen to say, or nothing comes now (the player's stall watch looks after that). */
  part(): number | null {
    const from = this.seen[0]
    if (!from) return null
    const over = this.grew - from[0]
    if (over < PACE_NEEDS_MS || this.now() - this.grew > PACE_BREAK_MS) return null
    return (this.seen[this.seen.length - 1][1] - from[1]) / over
  }

  /**
   * The speed of a song that ran dry. Chrome keeps some seconds of a song to itself and
   * says them as they are about to be played, at the speed they play: on a line that had
   * fallen to a fifteenth of the song, what came last before it ran dry was taken for a
   * line of two thirds, and the song was asked for at twice what the line carried. So
   * where next to nothing came just now against the speed said, what comes from when it
   * ran dry on is what tells, once there is enough of it. Null: not to be said yet.
   * (The phone's player says what it has as it comes, and needs none of this.)
   */
  partDry(): number | null {
    const part = this.part()
    if (part == null || this.dry == null || this.since(this.now() - PACE_LATELY_MS) >= part / 2) return part
    return this.now() - this.dry < PACE_NEEDS_MS ? null : this.since(this.dry)
  }

  /** What came from `at` on, against that time. */
  private since(at: number): number {
    const from = this.seen.findLast((s) => s[0] <= at) ?? this.seen[0]
    return (this.seen[this.seen.length - 1][1] - from[1]) / Math.max(1, this.now() - from[0])
  }
}

/**
 * What songs may take on this way to the server, once one was seen to be too much for it.
 * It holds for LINE_LIMIT_MS and then the songs are asked for as they were again (the line
 * may be better); where one runs dry anew, it holds twice as long as the last time, a few
 * hours at most. Another network is another line, and begins with none.
 *
 * Infinity is a line that carries the songs as they are and nothing beside them: the next
 * one is then not fetched whole while this one still comes (see prepareNext in player.ts).
 */
export class LineLimit {
  private last: { kbps: number; way: string; since: number; holds: number } | null = null
  constructor(
    private now: () => number = () => performance.now(),
    private way: () => string = () => '',
  ) {}

  /** The most a song may take now, kbit/s; null: anything. */
  kbps(): number | null {
    const l = this.last
    return l && this.now() - l.since < l.holds && l.way === this.way() ? l.kbps : null
  }

  set(kbps: number) {
    const was = this.last?.way === this.way() ? this.last : null
    // (Taken lower while it holds is still the same finding.)
    const holds = !was ? LINE_LIMIT_MS : this.kbps() != null ? was.holds : Math.min(was.holds * 2, LINE_LIMIT_MOST_MS)
    this.last = { kbps, way: this.way(), since: this.now(), holds }
  }

  /** The songs are asked for as they are set again (the listener chose another quality). */
  forget() {
    this.last = null
  }
}

export const LINE_LIMIT_MS = 20 * 60_000
export const LINE_LIMIT_MOST_MS = 3 * 60 * 60_000

/** What the listener is told, once, when songs come lighter for the line's sake (the phone's words). */
export const NOTE_LIGHTER = 'Slow connection. Sound quality lowered.'

let networks = 0
if (typeof window !== 'undefined') window.addEventListener('online', () => networks++)

/** The way to the server, as far as a page can tell one network from another: what is found out about one says nothing of the next. */
export function lineWay(): string {
  const c = typeof navigator === 'undefined' ? undefined : (navigator as { connection?: { type?: string } }).connection
  return (c?.type ?? '') + '|' + networks
}
