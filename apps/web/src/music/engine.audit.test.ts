// @vitest-environment jsdom
// What an audit of the engine found (2026-12-13), each as the case that showed it. (The
// stand-in for Web Audio is the engine tests' own, in shape.)
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { Engine, type EngineEvent, type EngineTrack } from './engine'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { player, resetPlayerForTests } from './player'
import { filtersDb, peakDb, type EqFilter } from './eq'

class FakeNode {
  buffer: { duration: number } | null = null
  onended: (() => void) | null = null
  started: { when: number; offset: number } | null = null
  stopped = false
  gainAtStart = NaN
  constructor(private ctx: FakeContext) {}
  to: any = null
  connect(n: any) {
    this.to = n
  }
  disconnect() {}
  start(when: number, offset: number) {
    this.started = { when, offset }
    this.ctx.nodes.push(this)
  }
  stop() {
    this.stopped = true
  }
  end() {
    this.onended?.()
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
    return Promise.resolve({ duration: bytes.byteLength, length: bytes.byteLength * this.sampleRate, numberOfChannels: 2 })
  }
}

const settle = async () => {
  for (let i = 0; i < 80; i++) await Promise.resolve()
}
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  FakeContext.last = null
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('AudioContext', FakeContext)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal(
    'fetch',
    vi.fn((_url: string) => Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, text: async () => '{"playCount":1}', arrayBuffer: async () => new ArrayBuffer(200) })),
  )
  localStorage.clear()
  sessionStorage.clear()
  musicPrefs.reset()
  session.set(S)
  connection.answered()
  resetPlayerForTests()
})
afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('a seek that moves the song from its element to memory', () => {
  it('ends the "waiting" the element had said', async () => {
    const t = (id: string, n: number): MusicTrack => ({ id, title: id, artist: 'A', artistId: 'a', albumId: 'X', disc: 1, track: n, durationMs: 200000, measuredMs: 200000, container: 'flac', codec: 'flac', lossless: true, size: 1, favorite: false, playCount: 0, addedAt: '' })
    player.playTracks([t('a', 1), t('b', 2)], 0, { shuffle: false })
    await settle() // b, then a, decoded into memory; a still plays from its element
    const elA = FakeAudio.made.find((x) => x.src.endsWith('/a/stream'))!
    expect(player.joins().voice).toBe('element')
    elA.emit('waiting') // the element stopped to load (the link dropped)
    expect(player.get().waiting).toBe(true)
    player.seek(40) // the listener moves the song: it goes on from memory, at once
    const live = FakeContext.last!.nodes.filter((n) => !n.stopped)
    expect(player.joins().voice).toBe('buffer')
    expect(live.length).toBeGreaterThan(0)
    expect(player.get().waiting).toBe(false)
  })
})

describe('the level of a song already on the clock', () => {
  it('follows a change of its level made after it was put there', async () => {
    const track = (id: string, over: Partial<EngineTrack> = {}): EngineTrack => ({ id, url: `/s/${id}`, duration: 200, gainDb: 0, exact: true, measured: 200, ...over })
    const engine = new Engine()
    const events: EngineEvent['type'][] = []
    engine.on((e) => events.push(e.type))
    engine.load(track('a'), true)
    engine.setNext(track('b', { gainDb: 0 }))
    await settle()
    engine.seek(10) // a from memory, b on the clock for its end
    const ctx = FakeContext.last!
    const [a, b] = ctx.nodes.filter((n) => !n.stopped)
    // The player tells the same song again with another level (its neighbours changed).
    engine.setNext(track('b', { gainDb: -6 }))
    ctx.currentTime += 195
    a.end() // b is the one playing now
    const gainOfB = (b.to as Wired).gain.value
    expect(gainOfB).toBeCloseTo(Math.pow(10, -6 / 20), 3)
  })
})

describe('the room an equalizer setting is given', () => {
  it('covers a narrow, high peak that lies between the frequencies looked at', () => {
    const rate = 48000
    let worst = { hz: 0, real: 0, seen: 0 }
    for (let hz = 900; hz < 1100; hz += 0.5) {
      const f: EqFilter[] = [{ type: 'peak', hz, gain: 12, q: 50 }]
      const real = filtersDb(f, hz, rate)
      const seen = peakDb(f, rate)
      if (real - seen > worst.real - worst.seen) worst = { hz, real, seen }
    }
    expect(worst.real - worst.seen).toBeLessThan(0.2)
  })
})
