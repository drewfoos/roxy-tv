// The sound: one song playing, and the next one made ready so that it follows without a
// gap. Nothing here knows about the queue; the player (player.ts) says what plays and
// what comes next, and hears back what happened.
//
// A song plays through one of two kinds of voice:
//  - an <audio> element: starts at once, streams, costs no memory. The default.
//  - a decoded buffer (Web Audio): the whole song decoded in memory and started at an
//    exact time on the audio clock. Used where a join has to be exact: between songs
//    that follow each other on an album, whose sound runs on from one into the next.
//
// How one song joins the next:
//  - buffer to buffer: the next is scheduled on the audio clock at the sample the current
//    one ends. Exact, and nothing the page does (a hidden tab's slowed timers, a busy
//    moment) can move it: the audio thread plays what is on its clock.
//  - element to buffer: the next is scheduled from the element's own clock a few seconds
//    before it ends, and the estimate is kept up to date until just before. Within a few
//    milliseconds. If the element stops to load in those seconds, or is paused by
//    something else, the next song is taken off the clock again.
//  - element to element (no Web Audio, or songs that need no exact join): the next
//    element, already loaded, is started when the current one says it ended.
//
// Pauses: the player's own pauses of an element are marked on that element, so a pause
// reported by an element that was not marked is someone else's (a headset button, the
// browser): no timing is guessed at.
//
// Memory: a decoded song is 8 bytes for every moment of stereo sound at the rate of the
// sound output (23 MB a minute at 48 kHz, 46 at 96 kHz). At most two are held, the one
// playing and the one after it; a song is let go the moment it is neither. How large a
// song may be depends on the device (exactBudget), and songs are fetched and decoded one
// at a time, so that only one file's bytes are in memory beside them.

import { biquad, type Biquad, type EqCurve } from './eq'

export interface EngineTrack {
  id: string
  url: string
  /** The length the library gives, in seconds (the file's own is used once known). */
  duration: number
  /** How much to turn this song up or down, in dB (volume levelling). */
  gainDb: number
  /** Worth decoding into memory for an exact join (it runs on into, or from, its neighbour). */
  exact: boolean
  /** How many channels the file has, when the library knows (two is taken otherwise). */
  channels?: number
  /**
   * How long the song really is, in seconds, as the server measured it by decoding it;
   * undefined when it has not. `duration` is what the file states of itself. Only a
   * measured song is decoded into memory (see canDecode).
   */
  measured?: number
}

export type EngineEvent =
  | { type: 'time' }
  /** Sound is coming out. */
  | { type: 'playing' }
  /** Play was asked for and the sound has stopped to load. */
  | { type: 'waiting' }
  /** Paused, or started again, by something other than the player. */
  | { type: 'paused' }
  | { type: 'resumed' }
  /** The song ended and nothing was set to follow. */
  | { type: 'ended' }
  /** The song set as next is now the one playing. `exact`: joined on the audio clock. */
  /** `playing` false: the next song is in place and not started (the player was paused in the moment the song before ended). */
  | { type: 'advanced'; exact: boolean; playing?: boolean }
  /** The song could not be played. */
  | { type: 'error' }
  /** The browser refused to start sound nobody asked for with a press. */
  | { type: 'blocked' }

/** Seconds of a song that were played, each part counted once. */
export class Heard {
  private ranges: [number, number][] = []
  private from: number | null = null
  /** Sound starts coming out at `position`. */
  open(position: number) {
    if (this.from == null) this.from = position
  }
  /** Sound stops (a pause, a seek away, the end) at `position`. */
  close(position: number) {
    if (this.from == null) return
    const [a, b] = [this.from, position]
    this.from = null
    if (!(b > a)) return
    // Kept merged and in order.
    const out: [number, number][] = []
    let [lo, hi] = [a, b]
    for (const [x, y] of this.ranges) {
      if (y < lo) out.push([x, y])
      else if (x > hi) {
        out.push([lo, hi])
        ;[lo, hi] = [x, y]
      } else {
        lo = Math.min(lo, x)
        hi = Math.max(hi, y)
      }
    }
    out.push([lo, hi])
    this.ranges = out.sort((p, q) => p[0] - q[0])
  }
  /** Seconds heard so far; `now` is where the sound is if it is coming out. */
  total(now?: number): number {
    let sum = 0
    let [lo, hi] = this.from != null && now != null && now > this.from ? [this.from, now] : [NaN, NaN]
    for (const [x, y] of this.ranges) {
      if (!Number.isNaN(lo) && !(y < lo || x > hi)) {
        lo = Math.min(lo, x)
        hi = Math.max(hi, y)
      } else sum += y - x
    }
    if (!Number.isNaN(lo)) sum += hi - lo
    return sum
  }
}

interface ElementVoice {
  kind: 'element'
  track: EngineTrack
  el: HTMLAudioElement
}
interface BufferVoice {
  kind: 'buffer'
  track: EngineTrack
  buffer: AudioBuffer
  gain: GainNode
  node: AudioBufferSourceNode | null
  /** The audio-clock time at which position 0 of the song is (or would have been) played. */
  zero: number
  /** Where it stands while it is not sounding. */
  at: number
}
type Voice = ElementVoice | BufferVoice

/** Songs longer than this are not decoded into memory, whatever they would take. */
export const EXACT_MAX_SECONDS = 15 * 60

const MB = 1024 * 1024

/**
 * The most memory one decoded song may take on this device (two are held at most). A
 * browser that says how much memory the device has is taken at its word: 8 GB or more
 * gives a song 256 MB, 4 GB half that, less than 4 GB none (songs are joined through
 * elements). One that does not say (Safari, Firefox) gets 192 MB on a computer and 64
 * MB on a phone or tablet, where a tab that takes too much is closed without a word.
 */
export function exactBudget(deviceMemory: number | undefined, coarsePointer: boolean): number {
  if (deviceMemory != null) return deviceMemory >= 8 ? 256 * MB : deviceMemory >= 4 ? 128 * MB : 0
  return coarsePointer ? 64 * MB : 192 * MB
}

function deviceBudget(): number {
  const memory = (navigator as { deviceMemory?: number }).deviceMemory
  const coarse = typeof matchMedia === 'function' && matchMedia('(pointer: coarse)').matches
  return exactBudget(typeof memory === 'number' ? memory : undefined, coarse)
}

/**
 * A note of the decode in hand, for the case that the tab does not live through it.
 *
 * Decoding a whole song is the one thing here that can take a tab down: the browser
 * makes room for all of it at once, and when there is no room the page is gone ("Aw,
 * Snap"), with no error for anything to catch. The saved queue then brings the same
 * song back, and the next press of Play decodes it again. So the song's address is
 * written down before the decode and crossed out after; a start that finds one still
 * written down knows the tab died in it, and puts it on a list of songs this browser
 * does not decode into memory (they play through plain elements, as any song can).
 *
 * The note is the tab's own (sessionStorage outlives a crash and a reload of the tab,
 * and is not shared, so a second tab does not take a decode in the first for a death);
 * the list is the browser's (localStorage). A page that is left in the ordinary way
 * crosses its note out: leaving is not dying.
 */
const DECODING_KEY = 'roxy.music.decoding'
const DIED_KEY = 'roxy.music.nodecode'
const DIED_MAX = 64

export const decodeGuard = {
  begin(url: string) {
    try {
      sessionStorage.setItem(DECODING_KEY, url)
    } catch {
      /* no storage: no guard */
    }
  },
  end(url: string) {
    try {
      if (sessionStorage.getItem(DECODING_KEY) === url) sessionStorage.removeItem(DECODING_KEY)
    } catch {
      /* no storage */
    }
  },
  /** The songs not to decode: the kept list, with the one a note says the tab died in. */
  died(): string[] {
    let list: string[] = []
    try {
      const kept = JSON.parse(localStorage.getItem(DIED_KEY) ?? '[]') as unknown
      if (Array.isArray(kept)) list = kept.filter((u): u is string => typeof u === 'string' && u.length < 2048)
    } catch {
      /* unreadable: start empty */
    }
    try {
      const url = sessionStorage.getItem(DECODING_KEY)
      if (url) {
        sessionStorage.removeItem(DECODING_KEY)
        if (!list.includes(url)) list.push(url)
        list = list.slice(-DIED_MAX)
        localStorage.setItem(DIED_KEY, JSON.stringify(list))
      }
    } catch {
      /* no storage */
    }
    return list.slice(-DIED_MAX)
  },
  /** Leaving the page while a song is being decoded is not a death. */
  left() {
    try {
      sessionStorage.removeItem(DECODING_KEY)
    } catch {
      /* no storage */
    }
  },
}
if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') window.addEventListener('pagehide', decodeGuard.left)

/**
 * The longest song (seconds) that is decoded for an output of `rate` samples a second,
 * within `budget` bytes. A decoded song is four bytes a sample for every channel the
 * file has: a 5.1 recording takes three times what a stereo one does, and a third of
 * the length fits.
 */
export function exactSeconds(rate: number, budget = 256 * MB, channels = 2): number {
  return Math.min(EXACT_MAX_SECONDS, budget / decodedBytes(1, rate, channels))
}

/** What `seconds` of decoded sound take in memory. */
export function decodedBytes(seconds: number, rate: number, channels = 2): number {
  return seconds * Math.max(8000, rate) * Math.max(1, Math.round(channels) || 2) * 4
}

/**
 * The estimate above is made from what the library says of a file (its length, its
 * channels). What counts is what the decoder hands back, so that is measured too: a
 * decoded song over the budget by more than this is not kept, and is not decoded again.
 */
export const BUDGET_SLACK = 1.02
/**
 * How long before an element's end the buffer that follows it is put on the clock. Long
 * enough that a tab in the background, whose events come once a second, has a few
 * chances at it.
 */
export const HANDOVER_SECONDS = 3
/** This close to the end the start is no longer moved: a node moved now might start late. */
const HANDOVER_SETTLED = 0.4
/** A new estimate of the end moves the start when it differs by more than this (seconds). */
const HANDOVER_TOLERANCE = 0.003

const dbToGain = (db: number) => Math.pow(10, db / 20)

type AudioContextClass = typeof AudioContext
function contextClass(): AudioContextClass | null {
  const w = globalThis as { AudioContext?: AudioContextClass; webkitAudioContext?: AudioContextClass }
  return w.AudioContext ?? w.webkitAudioContext ?? null
}

/**
 * Tells the browser this page plays music, where it can be told (Safari 16.4 and later:
 * `navigator.audioSession`). Safari on an iPhone otherwise treats the page's sound as
 * "ambient": it suspends the audio graph when the screen locks or the page goes to the
 * background, and the music stops with it. Jellyfin's web player learned the same (2026-07,
 * "Enable iOS background play when screen is turned off"). Elsewhere there is no such thing
 * and nothing happens.
 */
export function askForPlaybackAudio(): void {
  const session = (globalThis.navigator as { audioSession?: { type: string } } | undefined)?.audioSession
  if (!session || session.type === 'playback') return
  try {
    session.type = 'playback'
  } catch {
    /* a browser that does not take it: the sound is as it was */
  }
}

/** How long a suspended output is given to run again when asked, before it counts as taken away. */
export const RESUME_WAIT_MS = 3000

export class Engine {
  private listeners = new Set<(e: EngineEvent) => void>()
  private ctx: AudioContext | null = null
  private master: GainNode | null = null
  private eqCurve: EqCurve | null = null
  private eqNodes: AudioNode[] = []
  private analyserNode: AnalyserNode | null = null
  private noContext = false
  private elements: HTMLAudioElement[] = []
  private elementGain = new Map<HTMLAudioElement, GainNode>()
  /** Elements the player itself is about to pause: their next 'pause' is not news. */
  private ownPause = new WeakSet<HTMLAudioElement>()
  /** Counts the times the player said what follows (setNext). */
  private nextAsk = 0
  private current: Voice | null = null
  private next: Voice | null = null
  private nextTrack: EngineTrack | null = null
  /** The next buffer is on the clock to start when the current one ends. */
  private joined = false
  /** The audio-clock time it is on the clock for, when it follows an element. */
  private joinAt = 0
  /** Fetches of songs being decoded, by address: stopped when the song is let go. */
  private fetching = new Map<string, AbortController>()
  /** Songs that turned out larger than the budget once fetched or decoded: joined through elements from then on. */
  private tooLarge = new Set<string>(decodeGuard.died())
  /** Decodes run one after another: this is the end of the line. */
  private decoding: Promise<unknown> = Promise.resolve()
  private budget = deviceBudget()
  private wanted = false
  private volume = 1
  private muted = false
  private buffers = new Map<string, Promise<AudioBuffer>>()
  private ticker: ReturnType<typeof setInterval> | undefined
  private heardNow = new Heard()
  /** Joins made, for the page that shows how the player is doing (and the browser check). */
  readonly stats = { exactJoins: 0, clockJoins: 0, plainJoins: 0 }

  on(l: (e: EngineEvent) => void) {
    this.listeners.add(l)
    return () => {
      this.listeners.delete(l)
    }
  }
  private emit(e: EngineEvent) {
    this.listeners.forEach((l) => l(e))
  }

  // ---- the audio graph ----

  /**
   * Makes the audio graph on the first press of Play (a browser allows it then). Without
   * Web Audio everything still plays, through plain elements.
   */
  private graph(): AudioContext | null {
    if (this.ctx || this.noContext) return this.ctx
    // Before the first sound, as Safari asks: plain elements too, when there is no Web Audio.
    askForPlaybackAudio()
    const Ctx = contextClass()
    if (!Ctx) {
      this.noContext = true
      return null
    }
    try {
      const ctx = new Ctx({ latencyHint: 'playback' })
      const master = ctx.createGain()
      const analyser = ctx.createAnalyser()
      analyser.fftSize = 4096
      analyser.smoothingTimeConstant = 0.8
      analyser.connect(ctx.destination)
      this.ctx = ctx
      this.master = master
      this.analyserNode = analyser
      this.wireEq()
      ctx.onstatechange = () => this.contextState()
      for (const el of this.elements) this.wire(el)
      this.applyVolume()
    } catch {
      this.noContext = true
    }
    return this.ctx
  }

  /**
   * The sound output stopped running under a song that plays. Interrupted (a phone call,
   * Siri) it was taken away: that is a pause by something else, and is shown as one.
   * Suspended, it may only be the browser's doing (Safari suspends a page's sound when the
   * screen locks or the page goes to the background, where no audio session says
   * "playback"): it is asked to run again first, and only one that does not, refused or
   * not within RESUME_WAIT_MS, is a pause. Taken for a pause at once, the music of an
   * iPhone stopped at every screen lock. Nothing is left on the clock to start by itself
   * when the output returns after a pause.
   */
  private contextState() {
    const ctx = this.ctx
    if (!ctx || ctx.state === 'running' || ctx.state === 'closed' || !this.wanted || !this.started) return
    if (ctx.state === 'suspended' && !this.resuming) {
      this.resuming = true
      let done = false
      const settle = () => {
        if (done) return
        done = true
        clearTimeout(limit)
        this.resuming = false
        // Still not running: taken away after all.
        if (ctx.state !== 'running') this.outputTaken()
      }
      const limit = setTimeout(settle, RESUME_WAIT_MS)
      try {
        void Promise.resolve(ctx.resume()).then(settle, settle)
      } catch {
        settle()
      }
      return
    }
    if (ctx.state === 'suspended') return // asked to run again already: its answer decides
    this.outputTaken()
  }
  /** A suspended output being asked to run again (see contextState). */
  private resuming = false

  /** Asks the output to run (a press of Play). One that will not is no error of the page's: the sound is as it is. */
  private wake() {
    try {
      Promise.resolve(this.ctx?.resume?.()).catch(() => undefined)
    } catch {
      /* no output to wake */
    }
  }

  /** The output was taken away under a song that plays: a pause by something else, shown as one. */
  private outputTaken() {
    const ctx = this.ctx
    if (!ctx || ctx.state === 'running' || !this.wanted || !this.started) return
    const v = this.current
    if (!v) return
    this.unjoin()
    this.heardNow.close(this.positionOf(v))
    if (v.kind === 'buffer') this.stopBuffer(v)
    else this.quiet(v.el)
    this.wanted = false
    this.tick(false)
    this.emit({ type: 'paused' })
  }
  /** The output has run at least once: before that "not running" is only "not started yet". */
  private get started(): boolean {
    return (this.ctx?.currentTime ?? 0) > 0
  }

  private wire(el: HTMLAudioElement) {
    if (!this.ctx || !this.master || this.elementGain.has(el)) return
    try {
      const gain = this.ctx.createGain()
      this.ctx.createMediaElementSource(el).connect(gain)
      gain.connect(this.master)
      this.elementGain.set(el, gain)
    } catch {
      /* this element goes on playing by itself */
    }
  }

  /**
   * The equalizer: the curve's filters between the player and the speakers (null: none).
   * It takes effect at once, also on a song that is playing.
   */
  setEq(curve: EqCurve | null) {
    this.eqCurve = curve && curve.filters.length ? curve : null
    this.wireEq()
  }
  /** Whether the equalizer's filters are in the path of the sound now. */
  eqActive(): boolean {
    return this.eqNodes.length > 0
  }
  /**
   * Puts what lies between the player's volume and the analyser in place: nothing, or
   * the preamp and one filter after another, made for the rate the sound leaves at (a
   * filter that cannot be made at that rate is left out). The analyser comes after, so
   * the visualizer shows what is heard. Without Web Audio there is no equalizer: the
   * sound plays as it is.
   */
  private wireEq() {
    const ctx = this.ctx
    const master = this.master
    const out = this.analyserNode
    if (!ctx || !master || !out) return
    master.disconnect()
    for (const n of this.eqNodes) n.disconnect()
    this.eqNodes = []
    const curve = this.eqCurve
    const made = curve && typeof ctx.createIIRFilter === 'function' ? curve.filters.map((f) => biquad(f, ctx.sampleRate)).filter((q): q is Biquad => q != null) : []
    if (!curve || made.length === 0) {
      master.connect(out)
      return
    }
    try {
      const pre = ctx.createGain()
      pre.gain.value = Math.pow(10, curve.preamp / 20)
      const nodes: AudioNode[] = [pre, ...made.map((q) => ctx.createIIRFilter(q.b, q.a))]
      master.connect(nodes[0])
      nodes.forEach((n, i) => n.connect(nodes[i + 1] ?? out))
      this.eqNodes = nodes
    } catch {
      // A filter the browser would not make: the sound as it is rather than none.
      for (const n of this.eqNodes) n.disconnect()
      this.eqNodes = []
      master.disconnect()
      master.connect(out)
    }
  }

  /** The analyser the visualizer reads (null until something has played, or without Web Audio). */
  analyser(): AnalyserNode | null {
    return this.analyserNode
  }
  /** The rate sound leaves the browser at (what the system's output is set to), once known. */
  outputRate(): number | null {
    return this.ctx?.sampleRate ?? null
  }

  private applyVolume() {
    const v = this.muted ? 0 : this.volume
    if (this.master && this.ctx) this.master.gain.setTargetAtTime(v, this.ctx.currentTime, 0.015)
    for (const el of this.elements) {
      const through = this.elementGain.has(el)
      // Through the graph the element stays at full level and the graph does the rest.
      // By itself, the element's own volume is all there is: it can turn a song down for
      // levelling but not up.
      const own = this.current?.kind === 'element' && this.current.el === el ? this.current.track.gainDb : this.next?.kind === 'element' && this.next.el === el ? this.next.track.gainDb : 0
      el.volume = through ? 1 : Math.max(0, Math.min(1, this.volume * Math.min(1, dbToGain(own))))
      el.muted = through ? false : this.muted
    }
  }

  setVolume(volume: number, muted: boolean) {
    this.volume = volume
    this.muted = muted
    this.applyVolume()
  }

  private setVoiceGain(v: Voice) {
    if (v.kind === 'buffer') v.gain.gain.value = dbToGain(v.track.gainDb)
    else {
      const g = this.elementGain.get(v.el)
      if (g) g.gain.value = dbToGain(v.track.gainDb)
    }
    this.applyVolume()
  }

  /** Levelling changed for the song playing (the setting, or what its neighbours are). */
  setGain(gainDb: number) {
    if (!this.current) return
    this.current.track = { ...this.current.track, gainDb }
    this.setVoiceGain(this.current)
  }

  // ---- elements ----

  private element(): HTMLAudioElement {
    const busy = new Set<HTMLAudioElement>()
    if (this.current?.kind === 'element') busy.add(this.current.el)
    if (this.next?.kind === 'element') busy.add(this.next.el)
    let el = this.elements.find((e) => !busy.has(e))
    if (!el) {
      el = new Audio()
      el.preload = 'auto'
      this.listen(el)
      this.elements.push(el)
      this.wire(el)
    }
    return el
  }

  private isCurrent(el: HTMLAudioElement) {
    return this.current?.kind === 'element' && this.current.el === el
  }

  private listen(el: HTMLAudioElement) {
    el.addEventListener('timeupdate', () => this.isCurrent(el) && this.onElementTime(el))
    el.addEventListener('progress', () => this.isCurrent(el) && (this.cameAt = performance.now()))
    el.addEventListener('durationchange', () => this.isCurrent(el) && this.emit({ type: 'time' }))
    el.addEventListener('playing', () => {
      if (!this.isCurrent(el)) return
      this.heardNow.open(el.currentTime)
      this.emit({ type: 'playing' })
    })
    el.addEventListener('waiting', () => {
      if (!this.isCurrent(el)) return
      // It has stopped to load: it will end later than was reckoned, so what was put on
      // the clock to follow it comes off, and goes back on when it plays again.
      this.unjoin()
      this.heardNow.close(el.currentTime)
      if (this.wanted) this.emit({ type: 'waiting' })
    })
    el.addEventListener('seeking', () => this.isCurrent(el) && this.unjoin())
    el.addEventListener('ended', () => {
      if (!this.isCurrent(el)) return
      this.heardNow.close(this.duration())
      this.finished(false)
    })
    el.addEventListener('error', () => {
      if (this.isCurrent(el)) this.emit({ type: 'error' })
      else if (this.next?.kind === 'element' && this.next.el === el) this.next = null // loaded again when its turn comes
    })
    el.addEventListener('pause', () => {
      // (An element that is playing again by the time its old pause is told has nothing to say.)
      if (this.ownPause.delete(el) || !el.paused || !this.isCurrent(el) || el.ended) return
      // Paused by something else, perhaps with the next song already on the clock: it
      // must not start by itself under a paused player.
      this.unjoin()
      this.heardNow.close(el.currentTime)
      if (this.wanted) {
        this.wanted = false
        this.emit({ type: 'paused' })
      }
    })
    el.addEventListener('play', () => {
      if (!this.isCurrent(el) || this.wanted) return
      this.wanted = true
      this.emit({ type: 'resumed' })
    })
  }

  /**
   * Has an element take up its (new) address. The pause that was the player's own doing a
   * moment before is not told any more once the element loads something else (the browser
   * drops that event), so its mark goes here: left on the element, it swallowed the next
   * pause made by something else (a call, a headset pulled), and the bar went on saying
   * "playing" over an element that was not.
   */
  private loadAnew(el: HTMLAudioElement) {
    el.load()
    this.ownPause.delete(el)
  }

  /** Pauses an element as the player's own doing. */
  private quiet(el: HTMLAudioElement) {
    if (el.paused) return
    this.ownPause.add(el)
    el.pause()
  }

  private startElement(el: HTMLAudioElement) {
    const p = el.play()
    if (p && typeof p.catch === 'function')
      p.catch((e: unknown) => {
        if (!this.isCurrent(el)) return
        if ((e as { name?: string } | null)?.name === 'NotAllowedError') {
          this.wanted = false
          this.emit({ type: 'blocked' })
        }
      })
  }

  private onElementTime(el: HTMLAudioElement) {
    this.emit({ type: 'time' })
    this.handOver(el)
  }

  /**
   * Puts the buffer that follows an element on the audio clock for the moment the element
   * will end: the element's own "ended" comes too late to join cleanly. The moment is
   * reckoned from the element's clock a few seconds ahead, and reckoned again with every
   * reading until just before, so the last one counts; it does not depend on a reading
   * arriving in the last fraction of a second (a hidden tab gets one a second).
   */
  private handOver(el: HTMLAudioElement) {
    const next = this.next
    if (!this.wanted || !this.ctx || next?.kind !== 'buffer' || !this.isCurrent(el)) return
    if (el.paused || el.seeking || el.readyState < 3 || !Number.isFinite(el.duration)) return
    const left = el.duration - el.currentTime
    if (!(left > 0) || left > HANDOVER_SECONDS) return
    const when = this.ctx.currentTime + left
    if (this.joined && (left < HANDOVER_SETTLED || Math.abs(when - this.joinAt) < HANDOVER_TOLERANCE)) return
    this.startBuffer(next, 0, when)
    this.joined = true
    this.joinAt = when
  }

  // ---- buffers ----

  /** Whether a song can be decoded into memory here. */
  canDecode(track: EngineTrack): boolean {
    if (!track.exact || this.noContext || !contextClass() || typeof fetch !== 'function') return false
    if (this.tooLarge.has(track.url)) return false
    // By the length the server MEASURED, and not at all without one. A whole song is
    // handed to the browser to decode in one piece, and the browser makes room for all of
    // it before anything here can look at the size: a file whose header says three
    // minutes and which holds hours of silence (which packs to nothing) had it ask for
    // gigabytes, and the tab died. The length a file states is not a length to trust
    // memory to; what the server counted while decoding it is.
    const length = track.measured
    if (!(length !== undefined && length > 0)) return false
    // Before the sound output is open its rate is not known: 48 kHz is the usual one. A
    // device given no memory for this has no length of song that fits.
    return Math.max(length, track.duration) <= exactSeconds(this.ctx?.sampleRate ?? 48000, this.budget, track.channels)
  }

  /** A song found to take more than the budget, or that cannot be decoded: let go, and not tried again. */
  private refuse(url: string, why: string): Error {
    this.tooLarge.add(url)
    // Remembered for as long as it is likely to come up again, not for ever.
    if (this.tooLarge.size > 64) this.tooLarge.delete(this.tooLarge.values().next().value as string)
    return new Error('not held decoded: ' + why)
  }

  /** Whether this browser is not to decode the song at `url` into memory (for tests). */
  refused(url: string): boolean {
    return this.tooLarge.has(url)
  }

  /** The decoded songs held now, and what they take (for the page that says how the player is doing). */
  memory(): { songs: number; bytes: number } {
    let bytes = 0
    for (const b of this.readyBuffers.values()) bytes += b.length * b.numberOfChannels * 4
    return { songs: this.readyBuffers.size, bytes }
  }

  /** Whether a decoded copy of the song at `url` is still of use: it plays, or it is next. */
  private keeps(url: string): boolean {
    return url === this.current?.track.url || url === this.nextTrack?.url
  }

  /**
   * Lets go of every decoded song that is neither playing nor next, and stops fetching
   * the ones on their way. Called whenever what plays or what follows changes, so a song
   * is held no longer than it is of use (an album that has ended leaves nothing behind).
   */
  private trim() {
    for (const url of [...this.buffers.keys()]) {
      if (this.keeps(url)) continue
      this.buffers.delete(url)
      this.readyBuffers.delete(url)
      this.fetching.get(url)?.abort()
      this.fetching.delete(url)
    }
  }

  /** How many fetches the engine could still stop (for tests: none may be left behind). */
  pendingFetches(): number {
    return this.fetching.size
  }

  private decode(track: EngineTrack): Promise<AudioBuffer> {
    const had = this.buffers.get(track.url)
    if (had) return had
    const ctx = this.graph()
    if (!ctx) return Promise.reject(new Error('no audio context'))
    const { url } = track
    const stop = typeof AbortController === 'function' ? new AbortController() : null
    // One at a time: a file's bytes and its decoded sound are both in memory while it is
    // decoded, and two hi-res files at once is a lot of both.
    const made: Promise<AudioBuffer> = this.decoding.then(() => {
      if (this.buffers.get(url) !== made) throw new Error('no longer wanted')
      return fetch(url, { credentials: 'same-origin', signal: stop?.signal })
        .then((r) => {
          if (!r.ok) throw new Error('HTTP ' + r.status)
          // The file itself is in memory while it is decoded, beside what it decodes to.
          // One larger than the whole budget is not downloaded at all (decoded it is
          // larger still): the answer is let go before its body is read.
          const size = Number(r.headers?.get?.('Content-Length') ?? NaN)
          if (Number.isFinite(size) && size > this.budget) {
            stop?.abort()
            throw this.refuse(url, `the file is ${Math.round(size / MB)} MB`)
          }
          return r.arrayBuffer()
        })
        .then((bytes) => {
          if (this.buffers.get(url) !== made) throw new Error('no longer wanted')
          if (bytes.byteLength > this.budget) throw this.refuse(url, `the file is ${Math.round(bytes.byteLength / MB)} MB`)
          // Written down before, crossed out after: a decode the tab does not come back
          // from is found at the next start, and that song is not decoded again.
          decodeGuard.begin(url)
          return ctx
            .decodeAudioData(bytes)
            .catch((e: unknown) => {
              // The browser cannot decode it: that is the file's doing and the same the
              // next time, so it is not asked for whole again at every asking (it was,
              // beside the copy the element fetches to play it).
              throw this.refuse(url, 'it cannot be decoded here (' + (e instanceof Error ? e.message : String(e)) + ')')
            })
            .finally(() => decodeGuard.end(url))
        })
        .then((buffer) => {
          // What it really takes: the library's length or channel count may be off, and
          // a file can hold more channels than its tags say.
          const takes = buffer.length * buffer.numberOfChannels * 4
          if (takes > this.budget * BUDGET_SLACK) throw this.refuse(url, `decoded it takes ${Math.round(takes / MB)} MB`)
          return buffer
        })
    })
    // The line that keeps decodes one at a time waits for this one and holds nothing of
    // it: resolved with the song itself, the last decoded song stayed in memory after it
    // was let go, until another was decoded.
    this.decoding = made.then(
      () => undefined,
      () => undefined,
    )
    this.buffers.set(url, made)
    if (stop) this.fetching.set(url, stop)
    // This decode's own entry, and no other's: a song let go and asked for again while
    // its first fetch was still ending has a new entry under the same address, and the
    // old fetch, settling late, must not take that one away (it could then no longer be
    // stopped) nor leave its own behind.
    const forget = () => {
      if (stop && this.fetching.get(url) === stop) this.fetching.delete(url)
    }
    made.then(
      (buffer) => {
        forget()
        // Decoded for a song that was let go meanwhile: not kept.
        if (this.buffers.get(url) === made) this.readyBuffers.set(url, buffer)
      },
      () => {
        forget()
        if (this.buffers.get(url) === made) this.buffers.delete(url)
      },
    )
    return made
  }

  private bufferVoice(track: EngineTrack, buffer: AudioBuffer): BufferVoice {
    const gain = this.ctx!.createGain()
    gain.connect(this.master!)
    return { kind: 'buffer', track, buffer, gain, node: null, zero: 0, at: 0 }
  }

  /** Puts a buffer on the audio clock: position `offset` of it sounds at time `when`. */
  private startBuffer(v: BufferVoice, offset: number, when: number) {
    const ctx = this.ctx!
    this.stopBuffer(v)
    const node = ctx.createBufferSource()
    node.buffer = v.buffer
    node.connect(v.gain)
    v.gain.gain.value = dbToGain(v.track.gainDb)
    node.onended = () => {
      if (v.node !== node) return // stopped, or started again elsewhere
      v.node = null
      v.at = v.buffer.duration
      if (this.current === v) {
        this.heardNow.close(v.buffer.duration)
        this.finished(true)
      }
    }
    v.node = node
    // Two things make a start exactly what it is said to be, which the join after it
    // depends on (both measured in a browser: see docs/api/music.md, "Joins").
    //  - It is asked for a little ahead. A start asked for "now" happens some blocks of
    //    sound later than the clock read here says (the audio thread is that far on), and
    //    the song would end later than reckoned: the next one came in early, over its end.
    //  - It is on a sample. A start between two samples makes the browser play the whole
    //    song between samples (each one worked out from its two neighbours), which is
    //    not the file's own sound and dulls the top of it.
    const rate = ctx.sampleRate
    const onSample = (t: number) => Math.round(t * rate) / rate
    const at = onSample(Math.max(when, ctx.currentTime + this.lead()))
    const from = onSample(Math.max(0, Math.min(offset, v.buffer.duration)))
    v.zero = at - from
    v.at = from
    node.start(at, from)
  }

  /**
   * How far ahead a start is asked for: as much sound as the browser hands the system at
   * a time (its base latency), which is how far the audio thread can be ahead of the
   * clock read on the page, and a little more.
   */
  private lead(): number {
    const base = this.ctx?.baseLatency
    return Math.min(0.3, (typeof base === 'number' && base > 0 ? base : 0.04) + 0.02)
  }

  private stopBuffer(v: BufferVoice) {
    const node = v.node
    if (!node) return
    v.at = this.positionOf(v)
    v.node = null
    node.onended = null
    try {
      node.stop()
    } catch {
      /* never started */
    }
    node.disconnect()
  }

  private positionOf(v: Voice): number {
    if (v.kind === 'element') return v.el.currentTime
    if (!v.node || !this.ctx) return v.at
    // Not before where it was started from: in the moment before a start asked for a
    // little ahead comes, the clock is still short of it.
    return Math.max(v.at, Math.min(v.buffer.duration, this.ctx.currentTime - v.zero))
  }

  // ---- what plays ----

  position(): number {
    return this.current ? this.positionOf(this.current) : 0
  }

  duration(): number {
    const v = this.current
    if (!v) return 0
    if (v.kind === 'buffer') return v.buffer.duration
    return Number.isFinite(v.el.duration) && v.el.duration > 0 ? v.el.duration : v.track.duration
  }

  private cameAt = -Infinity
  /**
   * Whether anything of the song playing came from the server in the last `ms`, as the
   * browser says it. (By what is there it does not show: Firefox, opening a song in its
   * middle, reads through to the place and says nothing of what it has until it is there.)
   */
  cameWithin(ms: number): boolean {
    return performance.now() - this.cameAt < ms
  }

  /** Up to where the song playing is there from its place on, in seconds of it; null: not known, or nothing of it is still to come (it is held in memory). */
  come(): number | null {
    const r = this.ranges()
    return r && (this.holding(r)?.[1] ?? this.position())
  }

  /** How far past the place the song playing is there, in seconds (Infinity: to its end); null: not known. */
  ahead(): number | null {
    const r = this.ranges()
    if (!r) return this.current?.kind === 'buffer' ? Infinity : null
    const end = this.holding(r)?.[1]
    return end == null ? 0 : end >= this.duration() - 1 ? Infinity : Math.max(0, end - this.position())
  }

  /**
   * The range the place is in. A browser reckons them from bytes, and in a song of varying
   * bitrate the place can be seconds past the end of the very range it plays from (Firefox:
   * its own moving on was taken for the song coming, at full speed): the range it was in
   * last is still the one, until it is moved.
   */
  private holding(ranges: [number, number][]): [number, number] | undefined {
    const at = this.position()
    const range = ranges.find(([from, to]) => from <= at + 0.5 && to >= at - 0.5) ?? ranges.find(([from]) => from === this.heldFrom)
    this.heldFrom = range?.[0] ?? null
    return range
  }
  private heldFrom: number | null = null

  private ranges(): [number, number][] | null {
    const b = this.current?.kind === 'element' ? this.current.el.buffered : null
    return b ? Array.from({ length: b.length }, (_, i) => [b.start(i), b.end(i)]) : null
  }

  /** Whether the song at `url` is held decoded: nothing of it has to come any more. */
  holds(url: string): boolean {
    return this.readyBuffers.has(url)
  }

  /** Whether a song is being fetched whole now, beside the one that plays. */
  fetchingAside(): boolean {
    return this.fetching.size > 0
  }

  /**
   * The line has no room for it: what is being fetched whole is let go. True: what follows
   * was among it, and is to be said again; one that is ready already stays.
   */
  stopAside(): boolean {
    for (const [url, stop] of [...this.fetching]) {
      this.buffers.delete(url)
      this.fetching.delete(url)
      stop.abort()
    }
    if (this.next) return false
    this.setNext(null)
    return true
  }

  /** The song playing goes on from memory, where it is held decoded by now (its element ran dry). False: it is not. */
  takeOver(): boolean {
    const v = this.current
    if (v?.kind !== 'element' || !this.holds(v.track.url) || !this.canDecode(v.track)) return false
    this.seek(this.positionOf(v))
    return true
  }

  /** Seconds of the song playing that were actually heard, each part once. */
  heard(): number {
    return this.heardNow.total(this.wanted && this.sounding() ? this.position() : undefined)
  }

  private sounding(): boolean {
    const v = this.current
    if (!v) return false
    return v.kind === 'buffer' ? v.node != null : !v.el.paused && !v.el.ended
  }

  /** The kind of voice the song playing has (for the page that shows how it is played). */
  voice(): 'element' | 'buffer' | null {
    return this.current?.kind ?? null
  }

  private tick(on: boolean) {
    if (on === (this.ticker != null)) return
    if (on) this.ticker = setInterval(() => this.current?.kind === 'buffer' && this.current.node && this.emit({ type: 'time' }), 250)
    else {
      clearInterval(this.ticker)
      this.ticker = undefined
    }
  }

  private release(v: Voice | null) {
    if (!v) return
    if (v.kind === 'buffer') {
      this.stopBuffer(v)
      v.gain.disconnect()
    } else this.quiet(v.el)
  }

  /**
   * Plays `track` from `startAt` (or holds it there, paused). When it is the song that was
   * made ready as next, that voice is used. `fresh`: its file is asked for anew even when
   * the element has it already (a stream that stopped coming: the element would go on
   * waiting on the same request). `same`: the same play goes on (another stream of the
   * song): what was heard of it stays heard, and what follows it still does.
   */
  load(track: EngineTrack, play: boolean, startAt = 0, fresh = false, same = false) {
    if (play) this.graph()
    this.wake()
    this.unjoin()
    const old = this.current
    if (old) this.heardNow.close(this.positionOf(old))
    if (!same) this.heardNow = new Heard()
    this.cameAt = -Infinity
    this.heldFrom = null
    this.wanted = play
    let voice: Voice | null = null
    if (this.next && this.nextTrack?.url === track.url && !fresh) {
      voice = this.next
      voice.track = track
      this.next = null
      this.nextTrack = null
    }
    // The song that was playing, started again (Previous past its first seconds): what
    // follows it still follows it, and both stay decoded. Treated as any other song, both
    // were let go here, and fetched and decoded again.
    const again = old != null && old.track.url === track.url
    this.current = null
    this.release(old)
    if (!voice) {
      if (!again && !same) this.setNext(null)
      const ready = this.readyBuffers.get(track.url)
      if (again && ready && this.ctx && this.canDecode(track)) voice = this.bufferVoice(track, ready)
    }
    if (!voice) {
      const el = this.element()
      this.quiet(el)
      if (!el.src.endsWith(track.url) || el.error || fresh) {
        el.src = track.url
        this.loadAnew(el)
      }
      voice = { kind: 'element', track, el }
    }
    this.current = voice
    this.trim()
    this.setVoiceGain(voice)
    if (voice.kind === 'element') {
      try {
        if (startAt > 0 || voice.el.currentTime > 0) voice.el.currentTime = startAt
      } catch {
        /* not seekable yet: it starts from the beginning */
      }
      if (play) this.startElement(voice.el)
    } else {
      voice.at = startAt
      if (play) {
        this.startBuffer(voice, startAt, this.ctx!.currentTime)
        this.heardNow.open(startAt)
        this.emit({ type: 'playing' })
      }
    }
    this.tick(play)
    this.emit({ type: 'time' })
  }

  /**
   * Says what follows the song playing (null: nothing). It is made ready: decoded when an
   * exact join is wanted and possible, else loaded in a second element.
   */
  setNext(track: EngineTrack | null) {
    if (track && this.nextTrack && track.url === this.nextTrack.url && track.exact === this.nextTrack.exact) {
      this.nextTrack = track
      if (this.next) {
        this.next.track = track
        // (A decoded song has a level control of its own and does not sound before its
        // turn: set also when it is on the clock already. Left as it was scheduled, a
        // song whose level changed with its neighbours played its whole length at the old one.)
        if (!this.joined || this.next.kind === 'buffer') this.setVoiceGain(this.next)
      }
      return
    }
    this.unjoin()
    this.release(this.next)
    this.next = null
    this.nextTrack = track
    this.trim()
    if (!track) return
    // The player says what follows again and again while a song plays (each time with a
    // new object for the same song): what is still wanted is told by the song's address,
    // and the newest telling of it is the one used (its level may have changed).
    const { url } = track
    // By the asking, not only by the address: the same song let go and asked for again
    // (a setting changed, shuffle went on and off) is a new asking, and the first one's
    // late answer, or its failure, is not this one's.
    const ask = ++this.nextAsk
    const wanted = () => (ask === this.nextAsk && this.nextTrack?.url === url && !this.next ? this.nextTrack : null)
    const asElement = () => {
      const now = wanted()
      if (!now) return
      const el = this.element()
      this.quiet(el)
      el.src = url
      this.loadAnew(el)
      this.next = { kind: 'element', track: now, el }
    }
    // (The graph first: without it the output's rate is a guess, and a song that fits at
    // the guess can be twice the size at the rate it is really decoded to.)
    if (this.graph() && this.canDecode(track)) {
      this.decode(track).then((buffer) => {
        const now = wanted()
        if (!now) return
        this.next = this.bufferVoice(now, buffer)
        this.join()
        const cur = this.current
        if (cur?.kind !== 'element') return
        // It may have arrived with the element playing already near its end.
        this.handOver(cur.el)
        // The song playing is decoded as well when it plays from an element, and only
        // now, after the one that follows (which the join cannot do without): it takes
        // over from the element at the next seek or pause (never in the middle of the
        // sound), and its end can then be joined to the sample.
        if (this.canDecode(cur.track)) void this.decode(cur.track).catch(() => undefined)
      }, asElement)
    } else asElement()
  }

  /** Puts the next buffer on the clock at the exact end of the buffer playing. */
  private join() {
    const cur = this.current
    const next = this.next
    if (this.joined || !this.wanted || !this.ctx || cur?.kind !== 'buffer' || next?.kind !== 'buffer' || !cur.node) return
    this.startBuffer(next, 0, cur.zero + cur.buffer.duration)
    this.joined = true
  }

  /** Takes the next buffer off the clock (the song playing was paused, moved or replaced). */
  private unjoin() {
    if (!this.joined) return
    this.joined = false
    if (this.next?.kind === 'buffer') this.stopBuffer(this.next)
  }

  /** The song playing came to its end. */
  private finished(onClock: boolean) {
    const done = this.current
    const next = this.next
    if (!next) {
      if (this.nextTrack) {
        // Something follows and is not ready (still being fetched): it plays as soon as
        // it can, through an element.
        const track = this.nextTrack
        const go = this.wanted
        this.nextTrack = null
        if (go) this.stats.plainJoins++
        this.load(track, go)
        this.emit({ type: 'advanced', exact: false, playing: go })
        return
      }
      this.wanted = false
      this.tick(false)
      this.emit({ type: 'ended' })
      return
    }
    const wasJoined = this.joined
    this.joined = false
    this.next = null
    this.nextTrack = null
    this.current = next
    this.heldFrom = null
    this.heardNow = new Heard()
    if (done && done !== next) {
      if (done.kind === 'buffer') done.gain.disconnect()
      else this.quiet(done.el)
    }
    // Paused in the moment the song ended (the pause found an element already at its end
    // and had nothing to stop): what follows takes its place and is not started. Started
    // all the same, it played on under a paused player, and a second Pause did nothing.
    if (!this.wanted) {
      if (next.kind === 'buffer') {
        if (wasJoined) this.stopBuffer(next)
        next.at = 0
      } else {
        this.setVoiceGain(next)
        if (next.el.currentTime > 0) next.el.currentTime = 0
      }
      this.trim()
      this.tick(false)
      this.emit({ type: 'advanced', exact: false, playing: false })
      return
    }
    if (next.kind === 'buffer') {
      if (!wasJoined) this.startBuffer(next, 0, this.ctx!.currentTime)
      this.heardNow.open(wasJoined ? Math.max(0, this.positionOf(next)) : 0)
      if (wasJoined && onClock) this.stats.exactJoins++
      else if (wasJoined) this.stats.clockJoins++
      else this.stats.plainJoins++
      this.emit({ type: 'playing' })
    } else {
      this.stats.plainJoins++
      this.setVoiceGain(next)
      if (next.el.currentTime > 0) next.el.currentTime = 0
      this.startElement(next.el)
    }
    this.trim()
    this.tick(true)
    this.emit({ type: 'advanced', exact: wasJoined && onClock })
  }

  play() {
    const v = this.current
    if (!v || this.wanted) return
    this.graph()
    this.wake()
    this.wanted = true
    // A pause is a break in the sound anyway: a song that was decoded meanwhile is played
    // from memory from here on, so that its end can be joined exactly.
    const up = this.upgraded(v)
    if (up.kind === 'buffer') {
      this.startBuffer(up, up.at, this.ctx!.currentTime)
      this.heardNow.open(up.at)
      this.emit({ type: 'playing' })
      this.join()
    } else this.startElement(up.el)
    this.tick(true)
  }

  pause() {
    const v = this.current
    if (!v || !this.wanted) return
    this.wanted = false
    this.unjoin()
    this.heardNow.close(this.positionOf(v))
    if (v.kind === 'buffer') this.stopBuffer(v)
    else this.quiet(v.el)
    this.tick(false)
  }

  seek(seconds: number) {
    const v = this.current
    if (!v) return
    const to = Math.max(0, Math.min(seconds, this.duration() || seconds))
    this.unjoin()
    this.heldFrom = null
    this.heardNow.close(this.positionOf(v))
    const up = this.upgraded(v, to)
    if (up.kind === 'buffer') {
      up.at = to
      if (this.wanted) {
        this.startBuffer(up, to, this.ctx!.currentTime)
        this.heardNow.open(to)
        this.join()
        // Said, as a load and a play say it: the element the song came from may have
        // been waiting for its file, and nothing it says is heard any more. The spinner
        // stayed on over a song that was sounding.
        this.emit({ type: 'playing' })
      }
    } else {
      try {
        up.el.currentTime = to
      } catch {
        /* nothing loaded to seek in */
      }
      if (this.wanted && !up.el.paused) this.heardNow.open(to)
    }
    this.emit({ type: 'time' })
  }

  /**
   * The voice to go on with at a break in the sound: the decoded buffer when the song has
   * one by now (ready at once: a decode still running is not waited for), else the voice
   * it has.
   */
  private upgraded(v: Voice, at = this.positionOf(v)): Voice {
    const ready = this.readyBuffers.get(v.track.url)
    if (v.kind !== 'element' || !ready || !this.ctx || !this.canDecode(v.track)) return v
    this.quiet(v.el)
    const voice = this.bufferVoice(v.track, ready)
    voice.at = at
    this.current = voice
    return voice
  }

  /** Decoded buffers that have arrived, by address (`buffers` holds the promises). */
  private readyBuffers = new Map<string, AudioBuffer>()

  /** Stops everything and forgets what was loaded. */
  clear() {
    this.unjoin()
    if (this.current) this.heardNow.close(this.positionOf(this.current))
    this.release(this.current)
    this.release(this.next)
    this.current = this.next = null
    this.nextTrack = null
    this.wanted = false
    this.heardNow = new Heard()
    for (const el of this.elements) {
      this.quiet(el)
      el.removeAttribute('src')
      this.loadAnew(el)
    }
    for (const stop of this.fetching.values()) stop.abort()
    this.fetching.clear()
    this.buffers.clear()
    this.readyBuffers.clear()
    this.tick(false)
  }
}
