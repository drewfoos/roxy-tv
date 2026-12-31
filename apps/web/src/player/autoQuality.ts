// "Auto": which quality plays is the line's to say. The app's rules are the same
// (player/AutoQuality.kt and SlowLink.kt), and so are the tests (autoQuality.test.ts,
// AutoQualityTest.kt): change both.
//
// What the line carries is seen on the video itself: nothing is downloaded to find out.
//  - A film begins with the best the line is known to have room for (what it carried when
//    something was last watched this way), at home with the file itself.
//  - It goes down as soon as what plays cannot be kept up with, straight to what can.
//  - It goes up after a while without trouble, by trying: the better stream is opened beside
//    the one that plays (changeOver.ts), and only one that comes in fast enough is gone over
//    to. One that does not is let go of, and nobody has seen anything.
import { CONVERSIONS, smallerThan, standIn, streamKbps, within, type Conversion } from './quality'

/** What can play: the file itself (null) or a conversion, and what it takes of the line in kb/s (0: not known). */
export interface Choice {
  conversion: Conversion | null
  kbps: number
}

/** Everything Auto can choose from, the heaviest first: the file itself (its stand-in, where this browser cannot play it), then what is lighter. */
export function choices(playable: boolean, srcHeight: number, file: number): Choice[] {
  const top = standIn(srcHeight)
  const lower = playable ? smallerThan(srcHeight, file) : CONVERSIONS.filter((c) => streamKbps(c) < streamKbps(top) && (srcHeight <= 0 || c.height * 0.94 <= srcHeight))
  return [playable ? { conversion: null, kbps: file } : { conversion: top, kbps: streamKbps(top) }, ...lower.map((c) => ({ conversion: c, kbps: streamKbps(c) }))]
}

/** How much of the line a film may take that begins on it: less than all, for its heavy scenes and the line's bad moments. */
const FIRST_SHARE = 0.75
/** The most that is begun with away from home where nothing is known of the line: 1080p light. */
const GUESS_KBPS = 2000
/** A file this much heavier than that is no worse to begin with: it is not worth a conversion. */
const GUESS_SLACK = 1.25

/** How far ahead of the viewer's place a better stream is tried, in seconds: long enough to see how fast it comes in. */
export const TRY_LEAD_SEC = 12

/** What is known of a line: what it carries ([sure]: it could not keep up with more), or at least carries. */
export interface Known {
  kbps: number
  sure: boolean
}

/** What Auto begins with; guess: the line may well carry more, nothing says it does not. */
export interface First extends Choice {
  guess: boolean
}

/**
 * What a film begins with, of [all] (see choices), by what is known of the line (null:
 * nothing); home: the server is on this network.
 */
export function firstChoice(all: Choice[], line: Known | null, home: boolean): First {
  const [top, ...lower] = all
  const unknown = home || (top.kbps > 0 && top.kbps <= GUESS_KBPS * GUESS_SLACK) ? top : (lower.find((c) => c.kbps <= GUESS_KBPS) ?? lower[lower.length - 1] ?? top)
  const guess = !(home && unknown === top)
  if (line === null) return { ...unknown, guess }
  const room = Math.max(1, Math.trunc(line.kbps * FIRST_SHARE))
  // (A file whose size is not known is the line's own at home, and too much anywhere else.)
  const fits = (top.kbps > 0 ? top.kbps <= room : home) ? top : (best(lower, room) ?? lower[lower.length - 1] ?? top)
  if (line.sure) return { ...fits, guess: false }
  // (That it carried so much at least is no reason to begin with less than if nothing were known.)
  return { ...(unknown === top || (fits !== top && fits.kbps <= unknown.kbps) ? unknown : fits), guess }
}

/** The best of [of] there is room for, a light one at a lower rate where it takes that. */
function best(of: Choice[], room: number): Choice | null {
  for (const c of of) {
    const held = c.conversion && within(c.conversion, room)
    if (held) return { conversion: held, kbps: streamKbps(held) }
  }
  return null
}

/** How much of the line a stream may take that is gone down to in the middle of a film. */
const LINE_SHARE = 0.9

/**
 * What is gone down to from what plays ([now] kb/s) on a line that carries [line] kb/s (null:
 * not measured): the best there is room for, the lightest where none fits; of a line that was
 * not measured, the next one down. Null: nothing is lighter than what plays.
 */
export function stepDown(all: Choice[], now: number, line: number | null): Choice | null {
  const lighter = all.slice(1).filter((c) => now <= 0 || c.kbps < now * 0.95)
  if (line === null) return lighter[0] ?? null
  return best(lighter, Math.max(1, Math.trunc(line * LINE_SHARE))) ?? lighter[lighter.length - 1] ?? null
}

/** The line carries this many times what the better stream takes: half as much again. */
const UP_ROOM = 1.5
/**
 * Or what plays comes in this many times faster than it plays. How fast the line is beyond
 * that is not known (the server makes a conversion only so fast), and trying tells.
 */
const UP_PACE = 2.5
/** This long without trouble before anything better is tried; and where nothing says that the line carries no more. */
const EASY_MS = 60_000
const EASY_GUESS_MS = 15_000
/**
 * After this long the next one up is tried whatever was seen: with enough read ahead a stream
 * comes in only as fast as it plays, and of a line that got better since nothing is seen.
 */
const EASY_LONG_MS = 180_000
/** A better stream that is tried has to come in this many times faster than it plays. */
const TRIED_PACE = 1.3
/** And this much of it has to be here to say so. */
const TRIED_LEAST_SEC = 3
/** Less will do where the browser reads no further. */
const FULL_LEAST_SEC = 2

/** When something better is tried, and what. One stream after another, and none once one was tried in vain. */
export class AutoUp {
  private easyMs = 0
  private lookedMs: number | null = null
  private done = false

  /** [guess]: nothing says that the line carries no more than this (see First). */
  constructor(private guess: boolean) {}

  /**
   * A look (twice a second). [easy]: the film plays, and enough of it is read ahead;
   * [trouble]: it stood for want of data. [now]: what plays takes, in kb/s; [line]: what the
   * line was seen to carry since it began (null: not measured). What is to be tried, or null.
   */
  look(nowMs: number, easy: boolean, trouble: boolean, all: Choice[], now: number, line: number | null): Choice | null {
    // (A computer that slept in between was not without trouble for so long.)
    const since = this.lookedMs === null ? 0 : Math.min(2_000, nowMs - this.lookedMs)
    this.lookedMs = nowMs
    if (trouble) this.easyMs = 0
    // (Paused, or in the seconds after a seek: that time counts neither way.)
    if (!easy || trouble || this.done) return null
    this.easyMs += since
    if (this.easyMs < (this.guess ? EASY_GUESS_MS : EASY_MS) || now <= 0) return null
    // (Whatever the size of a file is that is not known: it is tried last, a step at a time.)
    const better = all.filter((c) => c.kbps <= 0 || c.kbps > now * 1.05)
    const roomy = line === null ? undefined : better.find((c) => c.kbps > 0 && c.kbps * UP_ROOM <= line)
    const next = this.easyMs >= EASY_LONG_MS || this.guess || (line !== null && line >= now * UP_PACE) ? better[better.length - 1] : undefined
    return roomy ?? next ?? null
  }

  /** Something is tried: the time without trouble begins again. */
  began(): void {
    this.easyMs = 0
  }

  /** It was had. How much more the line carries nothing says. */
  had(): void {
    this.easyMs = 0
    this.guess = true
  }

  /** It was gone down: now it is known what the line carries. */
  slowed(): void {
    this.easyMs = 0
    this.guess = false
  }

  /** What was tried did not come in fast enough, or at all: nothing is tried again in this episode. */
  failed(): void {
    this.done = true
  }
}

/**
 * How fast a stream that is opened behind the picture comes in, from how much of it is here
 * at each look. Chrome reads no more than 2.4 s of a conversion that does not play yet, and
 * then stops: [full] says that it wants no more for now.
 */
export class Trial {
  private before: number | null = null
  private first = 0
  private last = 0
  private held = 0
  private full = false

  look(nowMs: number, held: number, full = false): void {
    if (held > this.held) {
      // (From the look before the first of it: that is when it began to come.)
      if (this.held === 0) this.first = this.before ?? nowMs
      this.last = nowMs
      this.held = held
    } // (else enough of it is here, or nothing comes: more says how long that took)
    this.before = nowMs
    this.full = full
  }

  /** How many times faster than it plays; null while nothing of it is here. */
  get pace(): number | null {
    return this.held === 0 ? null : (this.held * 1000) / Math.max(1, this.last - this.first)
  }

  /** Whether enough of it is here for its pace to say something. */
  get tells(): boolean {
    return this.held >= TRIED_LEAST_SEC || (this.full && this.held >= FULL_LEAST_SEC)
  }

  /** Whether it may be gone over to. */
  get fastEnough(): boolean {
    return this.tells && (this.pace ?? 0) >= TRIED_PACE
  }
}

/** What the line carried, kept for the next film on the same way to the server ([short]: it did not keep up with more). */
export interface Carried {
  kbps: number
  at: number
  short: boolean
}
/** After this it says nothing any more: another network, another evening. */
const KEPT_MS = 24 * 3600_000

export const stillKnown = (c: Carried | null | undefined, nowMs: number): Known | null => (c && c.kbps > 0 && nowMs - c.at < KEPT_MS && nowMs >= c.at ? { kbps: c.kbps, sure: !!c.short } : null)

/**
 * What is kept after [kbps] were seen. [short]: the line could not keep up, so this is what it
 * carries; otherwise it carries at least that (the server may not have sent any faster), and
 * a higher figure from before stays.
 */
export function carried(before: Carried | null | undefined, kbps: number, short: boolean, nowMs: number): Carried {
  const known = stillKnown(before, nowMs)
  return !short && known !== null && known.kbps > kbps ? { kbps: known.kbps, short: known.sure, at: nowMs } : { kbps, short, at: nowMs }
}

/**
 * Whether the line is too slow for what plays: the second stall within five minutes, or it
 * brings less than the film needs for 20 s on end with little of it read ahead (5 s where it
 * brings not even half), or until what is read ahead will be gone in three seconds.
 */
export class SlowLink {
  private stalls: number[] = []
  private starving = false
  private slowSince: number | null = null

  reset(): void {
    this.stalls = []
    this.notLooking(false)
  }

  /**
   * Not a moment that says anything of the line (paused, just sought or opened): what was being
   * timed starts again. [stands]: the film waits for data. A wait that began now is that moment's
   * doing however long it takes, and is not counted when looking goes on.
   */
  notLooking(stands: boolean): void {
    this.starving = stands
    this.slowSince = null
  }

  /**
   * A look (twice a second). [pace]: how many times faster than it plays the film came in
   * lately, [late]: in the last moments (null: not measured); [ahead]: seconds read ahead.
   */
  look(nowMs: number, starved: boolean, pace: number | null, ahead: number, late: number | null = pace): boolean {
    this.stalls = this.stalls.filter((t) => nowMs - t <= 5 * 60_000)
    if (starved && !this.starving) this.stalls.push(nowMs)
    this.starving = starved
    if (this.stalls.length >= 2) return true
    // (Nothing coming at all is no slow line but an outage, and that has no pace.)
    if (late !== null && late < 0.9 && ahead < 5 && ahead / (1 - late) < 3) return true
    if (pace !== null && pace < 0.9 && ahead < 10) {
      this.slowSince ??= nowMs
      if (nowMs - this.slowSince >= (pace < 0.5 ? 5_000 : 20_000)) return true
    } else this.slowSince = null
    return false
  }
}

/**
 * How many times faster than it plays the film comes in, from how far it is read (the app
 * counts bytes: SlowLink.kt, LineRate). An outage is no rate: a stretch in which nothing came
 * for three seconds is left out.
 */
const PACE_MS = 10_000
/** The shortest while a rate is told from. */
const PACE_LEAST_MS = 1_500
export class Pace {
  private stretches: { end: number; ms: number; sec: number }[] = []
  private since: { ms: number; end: number } | null = null
  private lookedMs = 0
  /** The most since the stream began: once enough of it is here, a browser reads only as fast as it plays. */
  best: number | null = null

  /** Another stream, or another place in it. */
  begin(): void {
    this.stretches = []
    this.since = null
    this.best = null
  }

  /** A look: [end], how far the film is read. */
  look(nowMs: number, end: number): void {
    this.lookedMs = nowMs
    this.stretches = this.stretches.filter((s) => nowMs - s.end <= PACE_MS)
    const { since } = this
    if (since && end === since.end) return
    if (since && end > since.end && nowMs - since.ms < 3_000 && nowMs > since.ms) this.stretches.push({ end: nowMs, ms: nowMs - since.ms, sec: end - since.end })
    this.since = { ms: nowMs, end }
    // (Of the last moments alone: a slow spell just before says nothing of what the line can do.)
    const now = this.lately()
    if (now !== null && now > (this.best ?? 0)) this.best = now
  }

  /** Nothing is read for a reason of the viewer's. */
  rest(): void {
    this.since = null
  }

  /** In the last ten seconds; null until a second and a half of it were seen. */
  now(): number | null {
    return this.over(PACE_MS)
  }

  /** In the last [forMs], or what was seen of them; null as above, and once nothing comes any more. */
  lately(forMs = PACE_LEAST_MS): number | null {
    const last = this.stretches[this.stretches.length - 1]
    return last && this.lookedMs - last.end <= PACE_LEAST_MS ? this.over(forMs) : null
  }

  private over(forMs: number): number | null {
    let ms = 0
    let sec = 0
    for (let i = this.stretches.length - 1; i >= 0 && ms < forMs; i--) {
      ms += this.stretches[i].ms
      sec += this.stretches[i].sec
    }
    return ms < PACE_LEAST_MS ? null : (sec * 1000) / ms
  }
}

/** The server is on this network, by the address it is reached at: a private one, or a name that only means something at home. Tailscale's are not. */
export function atHome(host: string): boolean {
  const h = host.toLowerCase().replace(/^\[|\]$/g, '')
  if (h === 'localhost' || h === '::1' || /^127\./.test(h)) return true
  if (/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.)/.test(h) && /^[\d.]+$/.test(h)) return true
  if (h.includes(':')) return /^(fe[89ab]|f[cd])/.test(h) && !h.startsWith('fd7a:115c:a1e0')
  return !h.includes('.') || /\.(local|lan|home\.arpa|internal|attlocal\.net)$/.test(h)
}

// (A browser keeps this for each address the page is opened at, so it is of that way alone.)
const KEY = 'roxy.line'
const kept = (): Carried | null => {
  try {
    return JSON.parse(localStorage.getItem(KEY) ?? 'null') as Carried | null
  } catch {
    return null
  }
}

/** What the line to this server carried when something was last watched; null: not known. */
export const lineKnown = (nowMs = Date.now()): Known | null => stillKnown(kept(), nowMs)

export function noteLine(kbps: number, short: boolean, nowMs = Date.now()): void {
  try {
    localStorage.setItem(KEY, JSON.stringify(carried(kept(), Math.round(kbps), short, nowMs)))
  } catch {
    /* private mode: it is measured anew */
  }
}
