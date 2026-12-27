// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { currentTrack, player, resetPlayerForTests, restorePlayer } from './player'
import { musicPrefs } from './prefs'
import { NOTE_LIGHTER } from './slowLine'
import { toast } from './toast'

// The player over a line that carries so much and no more (music audit 2026-12-27, MA-9,
// on the web): every element that reads and every song fetched whole share it, a song
// sounds while it is there and stands still when it runs dry, and the seconds nothing was
// heard are counted. Measured in Chrome before, 24-bit FLACs over half the line they need:
// 34 s of 45 silent, with half of that line going to the next song.

const KBPS = 3_000
const song = (n: number, seconds = 200, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id: 's' + n, title: 'Song ' + n, artist: 'A', artistId: 'a', albumId: 'al', disc: 1, track: n, durationMs: seconds * 1000, measuredMs: seconds * 1000,
  container: 'flac', codec: 'flac', lossless: true, bitrate: KBPS * 1000, channels: 2, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})
let library: MusicTrack[]
const lengthOf = (url: string) => library.find((t) => url.includes(`/${t.id}/`))!.durationMs / 1000
const kbpsOf = (url: string) => Number(/bitrate=(\d+)/.exec(url)?.[1] ?? KBPS)

/** What the line carries, kbit/s. */
let carries: number
/** Songs being fetched whole, and what is still to come of each (kbit). */
let whole: { url: string; left: number; done: () => void }[]
let silent: number
let asked: string[]
let listens: string[]
/** What the listener was told, in order. */
let notes: string[]

/** An element that reads ahead 16 s and stands still when it runs dry, as Chrome's does. */
class LineAudio extends FakeAudio {
  static AHEAD = 16
  /** It has to have this much in hand to sound again. (Firefox waits for far more.) */
  static STARTS = 1
  /** How much of what is there it says is there. (Reckoned from bytes, it may be less.) */
  static SAYS = 1
  /** Seconds of the song it has and does not say, until they are about to be played (Chrome). */
  static KEEPS = 0
  from = 0
  to = 0
  dry = true
  /** Its connection is dead: nothing more comes of it until it is loaded anew. */
  hung = false
  private at = ''
  get url() {
    return this.src.replace(/^https?:\/\/[^/]+/, '')
  }
  get buffered() {
    const some = this.to > this.from
    return { length: some ? 1 : 0, start: () => this.from, end: () => {
      const said = this.from + (this.to - this.from) * LineAudio.SAYS
      return LineAudio.KEEPS ? Math.max(said - LineAudio.KEEPS, Math.min(this.to, this.currentTime + 2.3)) : said
    } }
  }
  play() {
    this.paused = false
    this.ended = false
    this.emit('play')
    // (Asked to play what is not there yet, a browser says so a moment later.)
    if (this.dry) queueMicrotask(() => this.dry && !this.paused && this.emit('waiting'))
    return Promise.resolve()
  }
  load() {
    super.load()
    this.from = this.to = 0
    this.dry = true
    this.hung = false
    this.at = this.src
  }
  reads() {
    if (!this.src || this.at !== this.src || this.ended) return false
    if (this.currentTime < this.from || this.currentTime > this.to + 0.01) {
      // Moved to where nothing is there yet.
      this.from = this.to = this.currentTime
      if (!this.dry && !this.paused) this.emit('waiting')
      this.dry = true
    }
    if (this.hung) return false
    return this.to < lengthOf(this.url) && this.to - this.currentTime < LineAudio.AHEAD
  }
  gets(kbit: number) {
    this.emit('progress')
    this.duration = lengthOf(this.url)
    this.to = Math.min(this.duration, this.to + kbit / kbpsOf(this.url))
  }
  plays(seconds: number) {
    if (this.paused || !this.src) return
    const all = this.to >= this.duration
    if (this.dry) {
      if (!all && this.to - this.currentTime < LineAudio.STARTS) return
      this.dry = false
      this.emit('playing')
    }
    this.currentTime = Math.min(this.to, this.currentTime + seconds)
    this.emit('timeupdate')
    if (all && this.currentTime >= this.duration - 0.001) this.finish()
    else if (this.currentTime >= this.to - 0.001) {
      this.dry = true
      this.emit('waiting')
    }
  }
}
const line = () => FakeAudio.made as LineAudio[]

class Ctx {
  static last: Ctx | null = null
  currentTime = 100
  sampleRate = 48000
  state = 'running'
  destination = {}
  nodes: { ends: number; onended: (() => void) | null }[] = []
  constructor() {
    Ctx.last = this
  }
  createGain() {
    return { gain: { value: 1, setTargetAtTime() {} }, connect() {}, disconnect() {} }
  }
  createAnalyser() {
    return { connect() {}, disconnect() {} }
  }
  createMediaElementSource() {
    return { connect() {} }
  }
  createBufferSource() {
    const node = {
      buffer: null as { duration: number } | null, onended: null as (() => void) | null, ends: Infinity, connect() {}, disconnect() {},
      start: (when: number, from: number) => {
        node.ends = when + node.buffer!.duration - from
        this.nodes.push(node)
      },
      stop: () => { node.ends = Infinity },
    }
    return node
  }
  resume() {
    return Promise.resolve()
  }
  decodeAudioData(b: ArrayBuffer) {
    return Promise.resolve({ duration: b.byteLength, length: b.byteLength * 48000, numberOfChannels: 2 })
  }
}

const STEP = 0.1
/** ROXY_MUSIC_LOG=1 says every second what the player does. */
const env = (globalThis as { process?: { env: Record<string, string | undefined> } }).process?.env ?? {}
const log = env.ROXY_MUSIC_LOG === '1'
let ticks = 0
/** Whether something of the song playing is heard now. */
const sounds = () => {
  if (!player.get().playing) return false
  if (player.joins().voice === 'buffer') return true
  const el = line().find((a) => !a.paused && a.url.includes(`/${currentTrack()!.id}/`))
  return el != null && !el.dry
}
/** `seconds` go by. */
async function pass(seconds: number, until: () => boolean = () => false) {
  for (let i = 0; i < seconds / STEP && !until(); i++) {
    const reading = line().filter((a) => a.reads())
    const share = (carries * STEP) / Math.max(1, reading.length + whole.length)
    reading.forEach((a) => a.gets(share))
    for (const w of [...whole]) {
      w.left -= share
      if (w.left <= 0) {
        whole = whole.filter((x) => x !== w)
        w.done()
      }
    }
    line().forEach((a) => a.plays(STEP))
    const ctx = Ctx.last
    if (ctx) {
      ctx.currentTime += STEP
      for (const n of [...ctx.nodes]) if (n.ends <= ctx.currentTime) {
        n.ends = Infinity
        n.onended?.()
      }
    }
    await vi.advanceTimersByTimeAsync(STEP * 1000)
    if (!sounds()) silent += STEP
    if (log && ++ticks % 10 === 0) {
      const s = player.get()
      console.log(`${(ticks * STEP).toFixed(0)} s, line ${carries}: ${s.playing ? (sounds() ? 'heard' : 'SILENT') : 'paused'} ${currentTrack()?.id} ${sentAs()} at ${player.progress().position.toFixed(1)} of ${player.progress().duration} by ${player.joins().voice}; there: ${line().filter((a) => a.src).map((a) => `${a.url.split('/')[4]} ${a.from.toFixed(0)}-${a.to.toFixed(0)}${a.paused ? ' paused' : ''}${a.hung ? ' dead' : ''}`).join(', ')}; whole: ${whole.map((w) => w.url.split('/')[4] + ' ' + (w.left / KBPS).toFixed(0) + ' s left')}; ${notes.length} notes ${s.error ?? ''}`)
    }
  }
}

const sentAs = () => player.get().stream?.converted?.kbps ?? 'as it is'
const play = (from = 0) => player.playTracks(library, from, { shuffle: false })
/** Songs asked for whole so far (each file once). */
const fetchedWhole = () => asked.filter((u) => u.includes('/stream'))

beforeEach(() => {
  vi.useFakeTimers()
  FakeAudio.made = []
  LineAudio.AHEAD = 16
  LineAudio.STARTS = 1
  LineAudio.SAYS = 1
  LineAudio.KEEPS = 0
  Ctx.last = null
  whole = []
  asked = []
  listens = []
  notes = []
  vi.spyOn(toast, 'show').mockImplementation((words) => void notes.push(words))
  silent = 0
  library = [song(1), song(2), song(3), song(4)]
  vi.stubGlobal('Audio', LineAudio)
  vi.stubGlobal('AudioContext', Ctx)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal('fetch', vi.fn((url: string, init?: { method?: string; signal?: AbortSignal; cache?: string }) => {
    // (A line that carries nothing carries no answer either.)
    if (carries === 0) return Promise.reject(new TypeError('Failed to fetch'))
    asked.push(url)
    if (url.endsWith('/played')) listens.push(url.split('/')[4])
    // (Asked with no-store it is a look at the answer, not the song: see player/look.ts.)
    if (/\/stream(\?|$)/.test(url) && init?.cache !== 'no-store') {
      return new Promise((resolve, reject) => {
        const w = { url, left: kbpsOf(url) * lengthOf(url), done: () => resolve({ ok: true, status: 200, arrayBuffer: async () => new ArrayBuffer(lengthOf(url)) }) }
        whole.push(w)
        init?.signal?.addEventListener('abort', () => {
          whole = whole.filter((x) => x !== w)
          reject(new DOMException('aborted', 'AbortError'))
        })
      })
    }
    const body = url === '/healthz' ? { status: 'ok' } : { playCount: 1 }
    return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => body, text: async () => JSON.stringify(body) })
  }))
  musicPrefs.reset()
  localStorage.clear()
  session.set({ token: 't', userId: 'u', userName: 'n', isAdmin: false, profileId: 'p', profileName: 'N', profileHasAvatar: false, profileAvatarKey: '' })
  resetPlayerForTests()
})
afterEach(() => {
  player.clear()
  resetPlayerForTests()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('on a line that carries half a song', () => {
  it('the song goes on lighter from where it is, and is said to once', async () => {
    carries = KBPS / 2
    play()
    await pass(60)
    expect(sentAs()).toBe(256) // (Opus has no use for the 320 the line carries)
    expect(player.get().stream?.lighter).toBe(true)
    expect(silent).toBeLessThan(10)
    expect(player.progress().position).toBeCloseTo(60 - silent, 0)
    expect(notes).toEqual([NOTE_LIGHTER])
    expect(player.get().error).toBeNull()
  })

  it('the songs after it come as light from their beginning, and are not said again', async () => {
    carries = KBPS / 2
    play()
    await pass(60)
    silent = 0
    await pass(200, () => currentTrack()?.id === 's2')
    await pass(20)
    expect([currentTrack()?.id, sentAs()]).toEqual(['s2', 256])
    expect(silent, 'the next song was at hand').toBeLessThan(0.5)
    player.next()
    await pass(10)
    expect([currentTrack()?.id, sentAs()]).toEqual(['s3', 256])
    expect(silent).toBeLessThan(2)
    expect(notes).toEqual([NOTE_LIGHTER])
  })

  it('nothing is fetched beside a song that has not enough for itself', async () => {
    carries = KBPS / 2
    play()
    await pass(60)
    expect(fetchedWhole()).toEqual([])
  })

  it('lower again when even that is too much', async () => {
    carries = KBPS / 2
    play()
    await pass(30)
    carries = 100
    silent = 0
    await pass(90)
    expect(sentAs()).toBe(64)
    expect(silent).toBeLessThan(20)
    expect(notes).toEqual([NOTE_LIGHTER])
  })

  it('what was heard before and after counts together, once', async () => {
    library = [song(1, 60, { albumId: undefined }), song(2, 60, { albumId: undefined })]
    carries = KBPS
    play()
    await pass(16)
    carries = KBPS / 8
    await pass(30)
    expect(sentAs()).toBe(256)
    expect(listens).toEqual(['s1']) // 30 s of 60: neither part alone is half
    await pass(20, () => currentTrack()?.id === 's2')
    expect(listens).toEqual(['s1'])
  })

  it('a quality picked by hand is what is asked for', async () => {
    carries = KBPS / 2
    play()
    await pass(30)
    expect(sentAs()).toBe(256)
    carries = KBPS * 10
    musicPrefs.set({ quality: 320 })
    musicPrefs.set({ quality: 'original' })
    await pass(5)
    expect(sentAs()).toBe('as it is')
  })

  it('as light as it takes at the first go, though the browser says less is there than is', async () => {
    LineAudio.SAYS = 0.9
    library = [song(1)]
    carries = KBPS * 10
    play()
    await pass(60)
    carries = 200
    await pass(30, () => notes.length > 0)
    expect(notes).toEqual([NOTE_LIGHTER])
    expect(sentAs()).toBe(128)
  })

  it('what the browser had to itself is not taken for the line', async () => {
    LineAudio.KEEPS = 3
    carries = 20_000
    play()
    await pass(12)
    expect(whole, 'the next song is on its way as well').toHaveLength(1)
    carries = 200
    const lighter: unknown[] = []
    await pass(60, () => {
      if (sentAs() !== 'as it is' && lighter.at(-1) !== sentAs()) lighter.push(sentAs())
      return false
    })
    expect(lighter, 'what the line carries, at the first go').toEqual([128])
    expect(silent).toBeLessThan(14)
  })

  it('moved to a place that is not there yet, it is measured from there', async () => {
    library = [song(1)]
    carries = KBPS * 10
    play()
    await pass(20)
    carries = KBPS / 2
    player.seek(150)
    silent = 0
    await pass(25)
    expect(sentAs()).toBe(256)
    expect(silent, 'found out in seconds').toBeLessThan(5)
  })

  it('one that stops coming while it is light is not asked for as it is', async () => {
    carries = KBPS / 2
    play()
    await pass(30)
    expect(sentAs()).toBe(256)
    // Its connection dies, and that of each opening after it.
    for (let i = 0; i < 1200 && currentTrack()?.id === 's1'; i++) {
      line().forEach((a) => (a.hung = true))
      await pass(0.1)
      expect(sentAs()).toBe(256)
    }
    expect(player.get().error).toBe('"Song 1" stopped coming from the server.')
    await pass(10)
    expect([currentTrack()?.id, sentAs()]).toEqual(['s2', 256])
  })

  it('a song whose conversion fails is not asked for lighter', async () => {
    carries = KBPS / 8
    musicPrefs.set({ quality: 320 })
    play()
    line().find((a) => a.url.includes('/s1/'))!.fail()
    expect(sentAs()).toBe('as it is')
    await pass(40)
    expect(sentAs()).toBe('as it is')
    expect(notes).toEqual([])
    player.next()
    expect(sentAs(), 'nothing was found out about the others').toBe(256)
  })
})

describe('on a line that carries the song and little more', () => {
  it('the next song of the album is not taken from the one playing', async () => {
    carries = KBPS * 1.3
    play()
    await pass(150)
    expect(silent).toBeLessThan(2)
    expect(sentAs()).toBe('as it is')
    expect(notes).toEqual([])
  })

  // (Fetched whole in its last seconds, the next one was not there in time and began from nothing.)
  it('and the browser needs a good deal in hand: the next one is at hand all the same', async () => {
    LineAudio.STARTS = 12
    LineAudio.AHEAD = 60
    library = [song(1, 60), song(2, 60), song(3, 60)]
    carries = KBPS * 1.02
    player.playTracks(library.slice(0, 2), 0, { shuffle: false })
    await pass(14)
    silent = 0
    await pass(80, () => currentTrack()?.id === 's2')
    await pass(20)
    expect(currentTrack()?.id).toBe('s2')
    expect(silent).toBeLessThan(1.5)
    expect(fetchedWhole()).toEqual([])
    // Another one put next when all of this one is there: still a line for one song.
    await pass(60, () => player.progress().position > 54)
    player.playNext([library[2]])
    await pass(4)
    expect(fetchedWhole()).toEqual([])
  })

  it('what was begun beside it gives way when the line gets slower, and the song stays as it is', async () => {
    carries = KBPS * 10
    library = [song(1, 200), song(2, 280)]
    play()
    await pass(6)
    expect(whole.map((w) => w.url)).toEqual(['/v1/music/tracks/s2/stream'])
    carries = KBPS * 1.2
    silent = 0
    await pass(100)
    expect(whole).toEqual([])
    expect(silent).toBeLessThan(1)
    expect(sentAs()).toBe('as it is')
    // The next one is at hand all the same, once all of this one has come.
    await pass(120, () => currentTrack()?.id === 's2')
    await pass(3)
    expect(currentTrack()?.id).toBe('s2')
    expect(silent).toBeLessThan(1)
  })

  it('a next song that is there already is kept, and plays whatever the line does', async () => {
    carries = KBPS * 60
    play()
    await pass(12)
    expect(whole).toEqual([])
    expect(player.memory().songs).toBe(2)
    carries = 0
    // (This one is in memory too by now: the element runs dry and it goes on from there.)
    silent = 0
    await pass(200, () => currentTrack()?.id === 's2')
    await pass(20)
    expect(currentTrack()?.id).toBe('s2')
    expect(player.joins().voice).toBe('buffer')
    expect(silent).toBeLessThan(1)
  })

  it('... and stays when this one is asked for lighter', async () => {
    // (Not measured yet, so never held in memory itself.)
    library = [song(1, 200, { measuredMs: undefined }), song(2), song(3)]
    carries = KBPS * 60
    play()
    await pass(8)
    expect(player.memory().songs).toBe(1)
    carries = KBPS / 4
    await pass(60)
    expect(sentAs()).toBe(256)
    silent = 0
    await pass(200, () => currentTrack()?.id === 's2')
    await pass(20)
    expect([currentTrack()?.id, player.joins().voice, sentAs()]).toEqual(['s2', 'buffer', 'as it is'])
    expect(silent).toBeLessThan(0.5)
  })

  it('... and when only the copy of this one, still on its way, gives way', async () => {
    library = [song(1, 260), song(2, 60), song(3)]
    carries = KBPS * 20
    play()
    await pass(100, () => player.memory().songs === 1)
    await pass(1)
    expect(whole.map((w) => w.url)).toEqual(['/v1/music/tracks/s1/stream'])
    carries = KBPS * 0.98
    await pass(80, () => whole.length === 0)
    expect(whole).toEqual([])
    expect(player.memory().songs).toBe(1)
    await pass(10)
    expect(player.memory().songs).toBe(1)
  })

  it('a copy in memory that will not be played from does not stand in the way of a lighter one', async () => {
    carries = KBPS * 60
    play()
    await pass(12)
    expect(player.memory().songs).toBe(2)
    musicPrefs.set({ gapless: false })
    player.seek(100) // (it goes on from memory)
    player.jump(0)
    await pass(1)
    expect(player.joins().voice).toBe('element')
    carries = KBPS / 4
    await pass(60)
    expect(sentAs()).toBe(256)
    silent = 0
    await pass(20)
    expect(silent).toBe(0)
  })

  // Firefox: no sound before it has a good deal in hand. On a line that carries the song it
  // was opened anew every fifteen seconds and never got there.
  it('a song that comes is not begun again because it has no sound yet', async () => {
    LineAudio.STARTS = 20
    LineAudio.AHEAD = 60
    library = [song(1)]
    carries = KBPS
    play()
    const loads = line()[0].loads
    await pass(30)
    expect(line()[0].loads).toBe(loads)
    expect(player.progress().position).toBeGreaterThan(8)
  })
})

describe('on a line with room', () => {
  it('nothing changes: the next song is fetched whole early on, and joined to the sample', async () => {
    carries = KBPS * 10
    play()
    await pass(3)
    expect(fetchedWhole()).toEqual(['/v1/music/tracks/s2/stream'])
    await pass(200, () => currentTrack()?.id === 's2')
    await pass(1)
    expect(currentTrack()?.id).toBe('s2')
    expect(player.joins().voice).toBe('buffer')
    expect(silent).toBeLessThan(1)
    expect(notes).toEqual([])
  })

  it('a moment without anything is not a slow line', async () => {
    carries = KBPS * 3
    library = [song(1)]
    play()
    await pass(20)
    carries = 0
    await pass(20)
    expect(silent).toBeGreaterThan(2)
    carries = KBPS * 3
    await pass(20)
    expect(sentAs()).toBe('as it is')
    expect(notes).toEqual([])
  })
})

// A listener who presses things over a line that does as it likes. Whatever came before,
// once the line is well the music plays, and nothing was read beside it that has no use.
// ROXY_MUSIC_SEED=<n> runs one of them, ROXY_MUSIC_SEEDS=<n> so many, ROXY_MUSIC_LOG=1 tells what happened.
describe('any listener on any line', () => {
  const one = Number(env.ROXY_MUSIC_SEED ?? 0)
  const seeds = one ? [one] : Array.from({ length: Number(env.ROXY_MUSIC_SEEDS ?? 25) }, (_, i) => i + 1)
  it.each(seeds)('listener %i', async (seed) => {
    let r = seed * 2654435761
    const random = () => {
      r = (r + 0x6d2b79f5) | 0
      let t = Math.imul(r ^ (r >>> 15), 1 | r)
      t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296
    }
    vi.spyOn(Math, 'random').mockImplementation(random) // (shuffle's)
    const pick = <T,>(of: T[]) => of[Math.floor(random() * of.length)]
    LineAudio.STARTS = pick([1, 1, 12])
    LineAudio.AHEAD = LineAudio.STARTS === 1 ? 16 : 60
    LineAudio.KEEPS = LineAudio.STARTS === 1 ? pick([0, 3]) : 0
    library = [1, 2, 3, 4, 5].map((n) => song(n, pick([25, 40, 90, 200]), pick([{}, {}, { albumId: undefined }, { measuredMs: undefined }])))
    const did: string[] = []
    const well = () => ['line well', () => (carries = KBPS * 20)] as const
    carries = KBPS
    await restorePlayer() // (as a page does when it opens)
    play()
    for (let i = 0; i < 40; i++) {
      const [name, act] = pick<readonly [string, () => unknown]>([
        ...[0, 0.03, 0.1, 0.3, 0.6, 0.9, 1.2, 2].map((x) => ['line ' + x, () => (carries = KBPS * x)] as const),
        well(),
        ['its connection dies', () => line().forEach((a) => (a.hung ||= !a.paused))],
        ['next', () => player.next()],
        ['previous', () => player.previous()],
        ['jump', () => player.jump(Math.floor(random() * library.length))],
        ['seek', () => player.seek(random() * player.progress().duration)],
        ['pause or play', () => player.toggle()],
        ['move', () => player.move(player.get().queue.index, 0)],
        ['shuffle', () => player.setShuffle(random() < 0.5)],
        ['repeat', () => player.cycleRepeat()],
        ['quality', () => musicPrefs.set({ quality: pick(['original', 320, 128]) })],
        ['gapless', () => musicPrefs.set({ gapless: random() < 0.7 })],
      ])
      const seconds = pick([0.3, 2, 6, 60])
      did.push(`${name} (${seconds} s)`)
      if (log) console.log('  ' + did.at(-1))
      act()
      await pass(seconds)
      // A line that stays as it is for a minute or more: what it carries is heard. (What a
      // song had in hand may only now have run out, or its dead connection been found.)
      if (seconds === 60 && player.get().playing && carries >= KBPS * 0.1) expect(await settles(), did.join(', ')).toBe(true)
      expect(whole.length, did.join(', ')).toBeLessThanOrEqual(1)
      expect(line().filter((a) => a.reads()).length, did.join(', ')).toBeLessThanOrEqual(2)
    }
    well()[1]()
    while (player.get().repeat !== 'all') player.cycleRepeat()
    if (!player.get().playing) player.toggle()
    // (What is dead is found out by the stall watch, which waits on what came lately.)
    await pass(90)
    expect(await settles(2), did.join(', ')).toBe(true)
    expect(player.get(), did.join(', ')).toMatchObject({ playing: true, error: null })
  })
  /** Whether forty seconds go by with as good as no silence, in so many tries (or the queue comes to its end). */
  async function settles(tries = 3) {
    for (; tries > 0; tries--) {
      silent = 0
      await pass(40)
      if (silent < 3 || (!player.get().playing && !player.get().error)) return true
    }
    return false
  }
})
