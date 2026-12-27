// For tests only.
// A stand-in for the browser's <video> that keeps a browser's order of things, over jsdom's
// element (which plays nothing). It was written from what Chrome 159 and Firefox 157 did in
// the player over a slow link (recorded event by event, 2026-12-26):
//
//  - a new src stops the element at once (paused, its clock at 0, nothing known of the
//    file), drops every event not said yet, and says abort, emptied and timeupdate, then
//    loadstart, each in a task of its own: a key pressed meanwhile is handled before them;
//  - currentTime set before the header is in is where the file will start (it reads back at
//    once), and the seek there begins when the header comes. It outlives its stream: a new
//    src opened before that header starts there too (Chrome cannot in a pipe, and starts at
//    0; Firefox starts at the end of what it has of it by then);
//  - play() before there is a picture says play and waiting, and its promise is settled only
//    when playing starts; a new src or a pause refuses it (AbortError);
//  - a stream from the server is a pipe: Chrome can seek nowhere in it but to its start,
//    Firefox anywhere in what it has;
//  - a piped stream that breaks off plays what there is of it; Chrome jumps to the length in
//    its header then, and both pause and end;
//  - Chrome says of a pipe that 2.4 s of it are here (what its decoder holds), whatever it
//    has read; that it has all it wants for now it says by networkState (idle);
//  - Firefox stands with a second or five of the film there, to gather more, and its
//    readyState stays at 4 meanwhile.
//
// Nothing comes from the "network" by itself: a test says when the header is in, when there
// is a picture, when time passes, and lets the events out (`say`).

type Kind = 'file' | 'piped' | 'none'
export const CHROME_TELLS_SEC = 2.4

export class FakeVideo {
  static browser: 'chrome' | 'firefox' = 'chrome'
  /** play() is refused (no user gesture yet). */
  static blocked = false
  private static of = new WeakMap<HTMLMediaElement, FakeVideo>()
  static get(el: HTMLMediaElement): FakeVideo {
    let f = FakeVideo.of.get(el)
    if (!f) FakeVideo.of.set(el, (f = new FakeVideo(el)))
    return f
  }

  src = ''
  t = 0
  /** Where the stream is to start: a currentTime set before the header was in, of whichever stream. */
  private startAt = 0
  paused = true
  ended = false
  seeking = false
  readyState = 0
  rate = 1
  error: { code: number } | null = null
  /** How far there is data, on the stream's own clock. */
  loaded = 0
  /** Firefox: it stands to gather more, and says that it has enough to play on. */
  gathers = false
  /** The browser is reading (networkState); a test says when it has its fill. */
  reads = true
  /** The length the stream's header says. */
  duration = 0
  /** Nothing more comes of it (see cut). */
  private over = false
  /** Every src the element was given. */
  opened: string[] = []
  private queue: { type: string; before?: () => void }[] = []
  private plays: { ok: () => void; no: (e: Error) => void }[] = []

  constructor(readonly el: HTMLMediaElement) {}

  /** How far the browser says it has data. */
  get told(): number {
    return this.kind === 'piped' && FakeVideo.browser === 'chrome' ? Math.min(this.loaded, this.t + CHROME_TELLS_SEC) : this.loaded
  }
  get kind(): Kind {
    if (!this.src) return 'none'
    return /\/(remux|transcode)\?/.test(this.src) ? 'piped' : 'file'
  }
  /** The start the stream was asked for, in seconds into the film (0 for the file). */
  get base(): number {
    return this.kind === 'piped' ? Number(new URL(this.src, 'http://x').searchParams.get('start') ?? 0) : 0
  }
  get currentTime(): number {
    return this.startAt || this.t
  }
  set currentTime(x: number) {
    if (this.readyState === 0) {
      this.startAt = x
      return
    }
    this.seek(x)
  }
  private seek(x: number) {
    // A browser goes to the nearest place it can.
    this.t = this.kind === 'piped' ? (FakeVideo.browser === 'chrome' ? 0 : Math.min(Math.max(0, x), this.loaded)) : Math.min(Math.max(0, x), this.duration)
    this.seeking = true
    this.ended = false
    this.add('seeking')
    if (this.kind === 'piped') this.seekDone()
    else {
      this.readyState = 1
      this.loaded = 0
      if (!this.paused) this.add('waiting')
    }
  }
  private seekDone() {
    this.readyState = 4
    this.add('timeupdate')
    this.add('seeked', () => (this.seeking = false))
    this.add('canplay')
    if (!this.paused) this.startsPlaying()
  }

  // ---- what the page does to it ----
  open(src: string) {
    this.queue = []
    const had = this.src !== '' || this.t !== 0
    const refused = this.plays.splice(0)
    if (refused.length) queueMicrotask(() => refused.forEach((p) => p.no(new DOMException('The play() request was interrupted by a new load request.', 'AbortError'))))
    this.src = src
    this.t = 0
    this.paused = true
    this.ended = false
    this.seeking = false
    this.readyState = 0
    this.rate = 1
    this.error = null
    this.loaded = 0
    this.reads = true
    this.duration = 0
    this.over = false
    if (had) for (const e of ['abort', 'emptied', 'timeupdate']) this.add(e)
    if (src) {
      this.opened.push(src)
      this.add('loadstart')
    }
  }
  play(): Promise<void> {
    if (FakeVideo.blocked) return Promise.reject(new DOMException('play() failed because the user did not interact with the document first.', 'NotAllowedError'))
    if (this.error) return Promise.reject(new DOMException('The element has no supported sources.', 'NotSupportedError'))
    if (this.paused) {
      this.paused = false
      this.ended = false
      this.add('play')
      if (this.readyState < 3) this.add('waiting')
      else this.startsPlaying()
      if (this.over && this.t >= this.loaded - 1e-9) this.runsOut()
    } else if (this.readyState >= 3) return Promise.resolve()
    return new Promise((ok, no) => this.plays.push({ ok, no }))
  }
  pause() {
    if (this.paused) return
    this.paused = true
    this.add('timeupdate')
    this.add('pause')
    const refused = this.plays.splice(0)
    queueMicrotask(() => refused.forEach((p) => p.no(new DOMException('The play() request was interrupted by a call to pause().', 'AbortError'))))
  }
  private startsPlaying() {
    this.add('playing')
    const ok = this.plays.splice(0)
    queueMicrotask(() => ok.forEach((p) => p.ok()))
  }

  // ---- what the network and the clock do ----
  /** The header is in: the length is known, and a start asked for before it is gone to. */
  header(duration: number) {
    if (this.kind === 'none' || this.readyState > 0 || this.error) return
    this.duration = duration
    this.readyState = 1
    this.add('loadedmetadata')
    if (this.startAt && !this.goesToWhatItHas()) {
      const to = this.startAt
      this.startAt = 0
      this.seek(to)
    }
  }
  /** Firefox, told to start further on in a pipe: it waits for data, and goes to its end. */
  private goesToWhatItHas(): boolean {
    return this.kind === 'piped' && FakeVideo.browser === 'firefox'
  }
  /** Data for the next `sec` seconds is in: a picture, and playing starts if it is to. */
  data(sec: number) {
    if (this.kind === 'none' || this.readyState < 1 || this.error || this.ended || this.over) return
    const first = this.readyState < 2
    this.loaded = Math.min(this.duration || Infinity, Math.max(this.loaded, this.t + sec))
    this.add('progress')
    if (this.readyState >= 3) return
    if (this.startAt) {
      this.t = Math.min(this.startAt, this.loaded)
      this.startAt = 0
      this.seeking = true
      this.add('seeking')
    }
    this.readyState = 4
    if (this.seeking) {
      this.add('timeupdate')
      this.add('seeked', () => (this.seeking = false))
    }
    if (first) this.add('loadeddata')
    this.add('canplay')
    if (!this.paused) this.startsPlaying()
  }
  /** Data that comes, but not enough yet for a picture. */
  trickle() {
    if (this.src && !this.error && !this.over) this.add('progress')
  }
  /** The browser has fetched what it wants for now (a paused one, often no more than the header). */
  suspend() {
    if (this.src && !this.error) this.add('suspend')
  }
  /** Time passes: a time update every quarter of a second, as far as there is data. */
  pass(sec: number) {
    this.say() // (what it has to say takes milliseconds, not a quarter of a second)
    for (let left = this.gathers ? 0 : sec; left > 1e-9 && !this.paused && this.readyState >= 3 && !this.ended; left -= 0.25) {
      this.t = Math.min(this.loaded, this.t + 0.25 * this.rate)
      this.add('timeupdate')
      if (this.duration > 0 && this.t >= this.duration - 1e-9) {
        this.paused = true
        this.ended = true
        this.add('pause')
        this.add('ended')
      } else if (this.t >= this.loaded - 1e-9) {
        if (this.over) this.runsOut()
        else {
          this.readyState = 2
          this.add('waiting')
        }
      }
      this.say()
    }
  }
  /**
   * The stream breaks off. The file fails; so does a piped one with no picture yet, and else
   * it plays what it has and ends (a paused one shows nothing of it until it is played).
   */
  cut() {
    if (this.kind === 'none' || this.error || this.ended || this.over) return
    if (this.kind !== 'piped' || this.readyState < 2) return this.fail(this.readyState === 0 ? 4 : 2)
    this.over = true
    if (!this.paused && this.t >= this.loaded - 1e-9) this.runsOut()
  }
  /** What there is of a broken stream has played: it ends (Chrome jumps to the length its header says first). */
  private runsOut() {
    if (FakeVideo.browser === 'chrome') this.t = this.duration
    this.paused = true
    this.ended = true
    this.add('timeupdate')
    this.add('pause')
    this.add('ended')
  }
  fail(code: number) {
    if (this.kind === 'none' || this.error) return
    this.queue = []
    this.error = { code }
    this.add('error')
    if (code === 4 || this.plays.length) {
      if (!this.paused) this.add('pause')
      this.paused = true
    }
    const refused = this.plays.splice(0)
    queueMicrotask(() => refused.forEach((p) => p.no(new DOMException('The element has no supported sources.', 'NotSupportedError'))))
  }

  // ---- its events ----
  private add(type: string, before?: () => void) {
    this.queue.push({ type, before })
  }
  get unsaid(): number {
    return this.queue.length
  }
  /** Lets the events out, in their order (`n` of them: the page can act between two). */
  say(n = Infinity) {
    while (n-- > 0 && this.queue.length) {
      const e = this.queue.shift()!
      e.before?.()
      this.el.dispatchEvent(new Event(e.type))
    }
  }

  /** Puts the stand-in behind every media element of the page; returns what takes it out again. */
  static install(): () => void {
    const proto = HTMLMediaElement.prototype
    const get = (el: HTMLMediaElement) => FakeVideo.get(el)
    const range = (from: number, to: number | null) => ({ length: to == null ? 0 : 1, start: () => from, end: () => to ?? 0 })
    const props: Record<string, PropertyDescriptor & ThisType<HTMLMediaElement>> = {
      currentTime: { get() { return get(this).currentTime }, set(x: number) { get(this).currentTime = x } },
      paused: { get() { return get(this).paused } },
      ended: { get() { return get(this).ended } },
      seeking: { get() { return get(this).seeking } },
      readyState: { get() { return get(this).readyState } },
      duration: { get() { return get(this).duration || NaN } },
      error: { get() { return get(this).error } },
      playbackRate: { get() { return get(this).rate }, set(x: number) { get(this).rate = x } },
      buffered: { get() { const f = get(this); return range(0, f.loaded > 0 ? f.told : null) } },
      networkState: { get() { const f = get(this); return f.src === '' ? 0 : f.error ? 3 : f.reads ? 2 : 1 } },
      seekable: { get() { const f = get(this); return range(0, f.readyState < 1 ? null : f.kind === 'file' ? f.duration : FakeVideo.browser === 'chrome' ? 0 : f.loaded) } },
      src: { get() { return get(this).src }, set(x: string) { get(this).open(x) } },
    }
    const was = Object.getOwnPropertyDescriptors(proto) as PropertyDescriptorMap
    const { play, pause, load } = proto
    for (const [k, d] of Object.entries(props)) Object.defineProperty(proto, k, { configurable: true, ...d })
    proto.play = function (this: HTMLMediaElement) { return get(this).play() }
    proto.pause = function (this: HTMLMediaElement) { get(this).pause() }
    proto.load = function (this: HTMLMediaElement) { get(this).open(this.hasAttribute('src') ? get(this).src : '') }
    const width = Object.getOwnPropertyDescriptor(HTMLVideoElement.prototype, 'videoWidth')
    Object.defineProperty(HTMLVideoElement.prototype, 'videoWidth', { configurable: true, get() { return get(this).readyState >= 1 ? 1920 : 0 } })
    return () => {
      for (const k of Object.keys(props)) if (was[k]) Object.defineProperty(proto, k, was[k])
      proto.play = play
      proto.pause = pause
      proto.load = load
      if (width) Object.defineProperty(HTMLVideoElement.prototype, 'videoWidth', width)
    }
  }
}
