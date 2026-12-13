// @vitest-environment jsdom
// What an audit of the engine found (2026-12-13): the playing song started again.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Engine, type EngineTrack } from './engine'
import { FakeAudio } from './fakeAudio'
class N { buffer: any = null; onended: any = null; stopped = false; connect() {} disconnect() {} start() {} stop() { this.stopped = true } }
class W { gain = { value: 1, setTargetAtTime() {} }; fftSize = 0; smoothingTimeConstant = 0; connect() {} disconnect() {} }
class Ctx { baseLatency = undefined; currentTime = 100; sampleRate = 48000; state = 'running'; onstatechange: any = null; destination = {}
  createGain() { return new W() } createAnalyser() { return new W() } createMediaElementSource() { return { connect() {} } } createBufferSource() { return new N() }
  resume() { return Promise.resolve() }
  decodeAudioData(b: ArrayBuffer) { return Promise.resolve({ duration: b.byteLength, length: b.byteLength * 48000, numberOfChannels: 2 }) } }
const track = (id: string): EngineTrack => ({ id, url: `/s/${id}`, duration: 200, gainDb: 0, exact: true, measured: 200 })
const settle = async () => { for (let i = 0; i < 80; i++) await Promise.resolve() }
let fetched: string[]
beforeEach(() => {
  FakeAudio.made = []; fetched = []
  vi.stubGlobal('Audio', FakeAudio); vi.stubGlobal('AudioContext', Ctx)
  vi.stubGlobal('fetch', vi.fn((url: string) => (fetched.push(url), Promise.resolve({ ok: true, arrayBuffer: async () => new ArrayBuffer(200) }))))
})
afterEach(() => vi.unstubAllGlobals())
describe('the song playing started again (Previous past 3 s)', () => {
  it('keeps what was decoded', async () => {
    const e = new Engine()
    e.load(track('a'), true)
    e.setNext(track('b'))
    await settle()
    e.seek(40) // a from memory, b joined
    expect(e.voice()).toBe('buffer')
    e.load(track('a'), true) // what player.previous() does past three seconds
    e.setNext(track('b')) // the player says what follows again
    await settle()
    expect(fetched.length).toBe(2)
  })
})
