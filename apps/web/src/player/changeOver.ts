// Another quality without a break in the film: the new stream opens in a second <video>
// behind the picture, from a few seconds AHEAD of the viewer's place, while the one on the
// screen plays on. When the film gets there the two change places. Before, the picture went
// black with a spinner for one to ten seconds at every change on a slow line (measured in
// Chrome 159: 1.1 s for 480p at 3 Mbit/s, 5 s for the file itself; changed over so, at most
// 0.05 s without a new picture).
//
// This is the watching and the timing alone: which stream, and what else changes with it, is
// the player's (Player.tsx).

/** How far ahead of the viewer's place the new stream begins, in seconds of the clock: on a slow line the time one takes to have a picture (3-8 s), and a little. */
export const LEAD_SEC = 8
const LEAST_LEAD_SEC = 3
/**
 * The same on this line, by what the last stream took from being asked for to playing (in
 * ms; null: not known). At home that is a third of a second, and nobody waits eight for a
 * change that is there in one.
 */
export function leadSec(tookMs: number | null): number {
  return tookMs === null ? LEAD_SEC : Math.min(LEAD_SEC, Math.max(LEAST_LEAD_SEC, 2 + (3 * tookMs) / 1000))
}

/** The new stream held up for this long, with nothing coming of it, is given up. */
export const LATE_MS = 15_000
/** The old one standing for this long before it got there: there is nothing left of it to play on. */
export const DRY_MS = 2_000
/** Between two looks at where the film is, and how close to the place is there. */
const LOOK_MS = 250
const THERE_SEC = 0.02

/**
 * What ended it early: the new stream failed ('error'), sent nothing ('late'), or was not
 * allowed to play by itself ('refused'), or the old one had nothing left to play ('dry').
 */
export type GaveUp = 'error' | 'late' | 'refused' | 'dry'

export interface ChangeOverOptions {
  /** The video on the screen, and the one with the new stream. */
  front: HTMLVideoElement
  back: HTMLVideoElement
  /** Where in the film the new stream is shown from, and where that is on its own clock. */
  at: number
  start: number
  /** Where the viewer is in the film. */
  place: () => number
  /** The viewer means the film to play. */
  meant: () => boolean
  /** The new stream could play, this long after it was asked for. */
  onReady: (tookMs: number) => void
  /** It is about to play: its sound and speed as they are now. */
  prepare: (back: HTMLVideoElement) => void
  /** The film is there and the new stream is not: the last picture stands. */
  onHold: () => void
  /** The new stream has its picture up (or stands on it, when the film is paused): change places. */
  onShow: () => void
  onGiveUp: (why: GaveUp) => void
  /**
   * The new stream is only tried (Auto, on its way up): the film never waits for it. It is
   * given up when the film gets there before it does, when the old one has to wait for
   * data meanwhile, and where [tried] says that it does not come in fast enough.
   */
  tried?: () => boolean
}

export class ChangeOver {
  /** The film is where the new stream begins, and waits for it. */
  held = false
  private over = false
  private going = false
  private readonly asked = performance.now()
  private wasReady = false
  private look: number | null = null
  private late: number | null = null
  private dry: number | null = null
  private readonly off = new AbortController()

  constructor(private readonly o: ChangeOverOptions) {
    const { front, back } = o
    const on = (el: HTMLVideoElement, types: string[], fn: () => void) => types.forEach((t) => el.addEventListener(t, () => !this.over && fn(), { signal: this.off.signal }))
    // (A place set before the header is in may have been dropped.)
    on(back, ['loadedmetadata'], () => {
      if (o.start > 0 && Math.abs(back.currentTime - o.start) > 0.01) back.currentTime = o.start
    })
    on(back, ['loadeddata', 'canplay', 'canplaythrough', 'seeked'], () => this.tick())
    on(back, ['progress'], () => {
      if (this.late != null) this.watchLate()
      this.tick()
    })
    on(back, ['error'], () => this.giveUp('error'))
    on(front, ['waiting'], () => {
      if (o.tried) return this.giveUp('dry')
      if (!this.held && this.dry == null) this.dry = window.setTimeout(() => this.ranDry(), DRY_MS)
    })
    on(front, ['playing', 'pause'], () => this.notDry())
  }

  /** Starts watching. (Apart from making it, so that whoever is told has it in hand by then.) */
  begin(): void {
    this.tick()
  }

  /** Whoever began it has no more use for it. The new video is theirs to empty. */
  stop(): void {
    this.over = true
    this.off.abort()
    this.notDry()
    for (const t of [this.look, this.late]) if (t != null) window.clearTimeout(t)
  }

  private get isReady(): boolean {
    const { back, start, meant } = this.o
    return !back.seeking && back.readyState >= (meant() ? 3 : 2) && Math.abs(back.currentTime - start) < 0.5
  }

  private tick(): void {
    if (this.over || this.going) return
    if (!this.wasReady && this.isReady) {
      this.wasReady = true
      this.o.onReady(performance.now() - this.asked)
    }
    if (this.look != null) window.clearTimeout(this.look)
    this.look = null
    const left = this.o.at - this.o.place()
    if (!this.held && left > THERE_SEC) {
      this.look = window.setTimeout(() => this.tick(), Math.max(4, Math.min(LOOK_MS, (left * 1000) / (this.o.front.playbackRate || 1) - 10)))
      return
    }
    const { tried } = this.o
    if (this.isReady && (!tried || tried())) return this.go()
    if (tried) return this.giveUp('late')
    if (this.held) return
    this.held = true
    this.notDry()
    this.watchLate()
    this.o.front.pause()
    this.o.onHold()
  }

  /** Nothing came of it for a while. Counted from the last that did, as a stream on the screen is. */
  private watchLate(): void {
    if (this.late != null) window.clearTimeout(this.late)
    this.late = window.setTimeout(() => this.giveUp('late'), LATE_MS)
  }
  private notDry(): void {
    if (this.dry != null) window.clearTimeout(this.dry)
    this.dry = null
  }
  private ranDry(): void {
    this.dry = null
    if (!this.over && !this.going) this.giveUp('dry')
  }

  /** Its first moving picture is waited for with the old one still up: a play() takes a moment. */
  private go(): void {
    this.going = true
    const { back } = this.o
    if (!this.o.meant()) return this.show()
    this.watchLate()
    this.o.prepare(back)
    back.requestVideoFrameCallback?.(() => this.show())
    // (A tab out of sight is shown no pictures.)
    back.addEventListener('playing', () => window.setTimeout(() => this.show(), 100), { once: true, signal: this.off.signal })
    back.play().catch(() => this.giveUp('refused'))
  }

  private show(): void {
    if (this.over) return
    this.stop()
    this.o.onShow()
  }
  private giveUp(why: GaveUp): void {
    if (this.over) return
    this.stop()
    this.o.onGiveUp(why)
  }
}
