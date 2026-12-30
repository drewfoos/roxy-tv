// @vitest-environment jsdom
// What a sweep of the audio engine found. The stand-ins here do with events what Chromium
// was measured to do: 'pause' and 'play' are told later, as tasks of their own, and a new
// address or load() takes the ones not yet told away.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Engine, type EngineEvent, type EngineTrack } from './engine'
import { FakeAudio } from './fakeAudio'

class FakeNode {
  buffer: { duration: number } | null = null
  onended: (() => void) | null = null
  started: { when: number; offset: number } | null = null
  stopped = false
  constructor(private ctx: FakeContext) {}
  connect() {}
  disconnect() {}
  start(when: number, offset: number) {
    this.started = { when, offset }
    this.ctx.nodes.push(this)
  }
  stop() {
    this.stopped = true
  }
}
class Wired {
  gain = { value: 1, setTargetAtTime() {} }
  fftSize = 0
  smoothingTimeConstant = 0
  connect() {}
  disconnect() {}
}
class FakeContext {
  static last: FakeContext | null = null
  baseLatency = undefined
  currentTime = 100
  sampleRate = 48000
  state = 'running'
  onstatechange: (() => void) | null = null
  destination = {}
  nodes: FakeNode[] = []
  constructor() {
    FakeContext.last = this
  }
  createGain() {
    return new Wired()
  }
  createAnalyser() {
    return new Wired()
  }
  createMediaElementSource() {
    return { connect() {} }
  }
  createBufferSource() {
    return new FakeNode(this)
  }
  resume() {
    return Promise.resolve()
  }
  decodeAudioData(bytes: ArrayBuffer) {
    return Promise.resolve({ duration: bytes.byteLength, length: bytes.byteLength * this.sampleRate, numberOfChannels: 2, tag: 'a decoded song' })
  }
}

/** An <audio> whose 'pause', 'play' and 'playing' are told later, and dropped by a load. */
class QueuedAudio extends FakeAudio {
  static pending: { el: QueuedAudio; name: string }[] = []
  static flush() {
    while (QueuedAudio.pending.length) {
      const e = QueuedAudio.pending.shift()!
      FakeAudio.prototype.emit.call(e.el, e.name)
    }
  }
  private later(name: string) {
    QueuedAudio.pending.push({ el: this, name })
  }
  load() {
    QueuedAudio.pending = QueuedAudio.pending.filter((e) => e.el !== this)
    super.load()
  }
  play() {
    this.paused = false
    this.ended = false
    this.later('play')
    this.later('playing')
    return Promise.resolve()
  }
  pause() {
    if (this.paused) return
    this.paused = true
    this.later('pause')
  }
}

const track = (id: string, over: Partial<EngineTrack> = {}): EngineTrack => ({ id, url: `/s/${id}`, duration: 200, gainDb: 0, exact: true, measured: 200, ...over })
let events: EngineEvent[]
let fetched: string[]
const settle = async () => {
  for (let i = 0; i < 60; i++) await Promise.resolve()
}
/** Until the song made ready to follow is decoded and in memory (5 ms was too little for it on a busy machine). */
const ready = async (engine: Engine, kind = 'buffer') => {
  await vi.waitFor(() => expect((engine as unknown as { next: { kind: string } | null }).next?.kind, 'made ready from memory, for a join to the sample').toBe(kind), { timeout: 3000, interval: 2 })
  await settle()
}
const sounding = () => FakeContext.last!.nodes.filter((n) => !n.stopped)

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  FakeContext.last = null
  QueuedAudio.pending = []
  events = []
  fetched = []
  vi.stubGlobal('AudioContext', FakeContext)
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { signal?: AbortSignal }) => {
      fetched.push(url)
      return new Promise((resolve, reject) => {
        init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')))
        setTimeout(() => resolve({ ok: true, arrayBuffer: async () => new ArrayBuffer(200) }), 0)
      })
    }),
  )
})
afterEach(() => vi.unstubAllGlobals())

describe('a pause made by something else (a call, a headset pulled)', () => {
  it('is heard on a song that was chosen while another played', () => {
    vi.stubGlobal('Audio', QueuedAudio)
    const engine = new Engine()
    engine.on((e) => events.push(e))
    engine.load(track('a', { exact: false }), true)
    QueuedAudio.flush()
    engine.load(track('b', { exact: false }), true) // Next pressed: the same element takes another file
    QueuedAudio.flush()
    const el = FakeAudio.made.find((a) => a.src.endsWith('/s/b'))!
    events.length = 0
    el.pause() // not the player's doing
    QueuedAudio.flush()
    expect(events.map((e) => e.type)).toEqual(['paused'])
    // The player's own pause is still its own: nothing is told for it.
    engine.play()
    QueuedAudio.flush()
    events.length = 0
    engine.pause()
    QueuedAudio.flush()
    expect(events.map((e) => e.type)).toEqual([])
  })

  it('an old pause told after the element plays again says nothing', () => {
    vi.stubGlobal('Audio', FakeAudio)
    const engine = new Engine()
    engine.on((e) => events.push(e))
    engine.load(track('a', { exact: false }), true)
    const el = FakeAudio.made[0]
    events.length = 0
    el.emit('pause') // told late: the element is playing
    expect(el.paused).toBe(false)
    expect(events.map((e) => e.type)).toEqual([])
  })
})

describe('the song made ready to follow', () => {
  it('is the one last asked for: an earlier asking that fails late does not take its place', async () => {
    vi.stubGlobal('Audio', FakeAudio)
    const engine = new Engine()
    engine.load(track('a'), true)
    engine.setNext(track('b'))
    await settle() // the fetch of b is under way
    engine.setNext(null) // let go (the queue changed), which stops that fetch
    engine.setNext(track('b')) // and asked for again
    await ready(engine)
  })

  it('is not held on to after everything was let go', async () => {
    vi.stubGlobal('Audio', FakeAudio)
    const engine = new Engine()
    engine.load(track('a'), true)
    engine.setNext(track('b'))
    await ready(engine)
    expect(engine.memory().songs).toBeGreaterThan(0)
    engine.clear()
    expect(engine.memory().songs).toBe(0)
    // The line that keeps decodes one at a time must not keep the last decoded song.
    const last = await (engine as unknown as { decoding: Promise<unknown> }).decoding
    expect(last).toBeUndefined()
  })
})

describe('a pause that lands in the moment a song ends', () => {
  const setup = async (nextOver: Partial<EngineTrack> = {}) => {
    vi.stubGlobal('Audio', FakeAudio)
    const engine = new Engine()
    engine.on((e) => events.push(e))
    engine.load(track('a'), true)
    engine.setNext(track('b', nextOver))
    await ready(engine, nextOver.exact === false ? 'element' : 'buffer')
    const el = FakeAudio.made.find((a) => a.src.endsWith('/s/a'))!
    // The browser has the element paused and ended already; its two events are still to come.
    el.paused = true
    el.ended = true
    events.length = 0
    engine.pause() // the listener's Pause is handled first
    el.emit('pause')
    el.emit('ended')
    return engine
  }

  it('leaves what follows in place and silent, when it was decoded into memory', async () => {
    const engine = await setup()
    expect(sounding().length, 'nothing sounds under a paused player').toBe(0)
    const advanced = events.find((e) => e.type === 'advanced')
    expect(advanced).toMatchObject({ type: 'advanced', playing: false })
    expect(events.some((e) => e.type === 'playing')).toBe(false)
    expect(engine.voice()).toBe('buffer')
    // Play starts it, from its beginning; Pause stops it.
    engine.play()
    expect(sounding().length).toBe(1)
    expect(sounding()[0].started!.offset).toBe(0)
    engine.pause()
    expect(sounding().length).toBe(0)
  })

  it('leaves what follows in place and silent, when it plays through an element', async () => {
    const engine = await setup({ exact: false, measured: undefined })
    const next = FakeAudio.made.find((a) => a.src.endsWith('/s/b'))!
    expect(next.paused, 'the next element was not started').toBe(true)
    expect(events.find((e) => e.type === 'advanced')).toMatchObject({ playing: false })
    engine.play()
    expect(next.paused).toBe(false)
  })

  it('leaves what follows silent also when it was not ready yet (still being fetched)', async () => {
    vi.stubGlobal('Audio', FakeAudio)
    const engine = new Engine()
    engine.on((e) => events.push(e))
    engine.load(track('a'), true)
    engine.setNext(track('b')) // its fetch has only begun
    const el = FakeAudio.made.find((a) => a.src.endsWith('/s/a'))!
    el.paused = true
    el.ended = true
    events.length = 0
    engine.pause()
    el.emit('pause')
    el.emit('ended')
    expect(events.find((e) => e.type === 'advanced')).toMatchObject({ playing: false })
    const next = FakeAudio.made.find((a) => a.src.endsWith('/s/b'))!
    expect(next.paused).toBe(true)
    expect(sounding().length).toBe(0)
  })

  it('goes on to what follows as before when nobody paused', async () => {
    vi.stubGlobal('Audio', FakeAudio)
    const engine = new Engine()
    engine.on((e) => events.push(e))
    engine.load(track('a', { exact: false, measured: undefined }), true)
    engine.setNext(track('b', { exact: false, measured: undefined }))
    await settle()
    const el = FakeAudio.made.find((a) => a.src.endsWith('/s/a'))!
    events.length = 0
    el.finish()
    const advanced = events.find((e) => e.type === 'advanced') as { playing?: boolean } | undefined
    expect(advanced).toBeTruthy()
    expect(advanced!.playing).not.toBe(false)
    expect(FakeAudio.made.find((a) => a.src.endsWith('/s/b'))!.paused).toBe(false)
  })
})
