// @vitest-environment jsdom
// What an audit of the player found (2026-12-13), each as the case that showed it.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { RESTORE_AGAIN_MS, currentTrack, player, resetPlayerForTests, restorePlayer } from './player'

const song = (id: string, seconds = 200, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: seconds * 1000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})
const songs = (...ids: string[]) => ids.map((id) => song(id))
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const sounding = () => FakeAudio.made.find((a) => a.src.includes(`/v1/music/tracks/${currentTrack()!.id}/stream`) && !a.paused) ?? null
const kept = (profile = 'p') => JSON.parse(localStorage.getItem('roxy.music.' + profile) ?? 'null')

let calls: { method: string; url: string; body?: Record<string, unknown> }[]
let library: MusicTrack[]
let status: (url: string) => number
/** Whether the server answers when it is asked if it is there. */
let up: boolean

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  calls = []
  status = () => 200
  up = true
  library = songs('a', 'b', 'c', 'd')
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string; body?: string }) => {
      calls.push({ method: init?.method ?? 'GET', url, body: init?.body ? JSON.parse(init.body) : undefined })
      const st = status(url)
      // A server that is away answers nothing at all, whatever is asked of it.
      if (!up) return Promise.reject(new TypeError('Failed to fetch'))
      if (url === '/healthz') return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => ({ status: 'ok' }), text: async () => '{"status":"ok"}' })
      const body = url.startsWith('/v1/music/tracks?') ? { total: library.length, tracks: library.filter((t) => decodeURIComponent(url).includes(t.id)) } : st === 200 ? { playCount: 1 } : { error: 'x' }
      return Promise.resolve({ ok: st === 200, status: st, headers: { get: () => 'application/json' }, json: async () => body, text: async () => JSON.stringify(body) })
    }),
  )
  localStorage.clear()
  session.set(S)
  connection.answered()
  resetPlayerForTests()
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
const counted = () => calls.filter((c) => c.method === 'POST' && c.url.endsWith('/played')).map((c) => c.url.split('/')[4])
const tick = () => new Promise((r) => setTimeout(r, 0))

describe('two tabs of one profile', () => {
  it('a tab that only restored the queue writes its snapshot back over what the other tab saved since', async () => {
    const atOpen = { ids: ['a', 'b', 'c', 'd'], index: 0, position: 10, shuffle: false, repeat: 'off', volume: 1, muted: false }
    localStorage.setItem('roxy.music.p', JSON.stringify(atOpen))
    resetPlayerForTests()
    await restorePlayer() // this is "tab 2": opened, queue brought back, never touched
    // "tab 1" goes on playing and saves its place: two songs on, 90 s in
    const tab1 = { ...atOpen, index: 2, position: 90 }
    localStorage.setItem('roxy.music.p', JSON.stringify(tab1))
    window.dispatchEvent(new Event('pagehide')) // tab 2 is closed
    expect(kept()).toEqual(tab1)
  })
})

describe('conversion that fails mid-song', () => {
  it('counts one listen for a long song whose conversion fails after it was counted', async () => {
    musicPrefs.set({ quality: 128 })
    library = [song('mix', 1200, { codec: 'flac', container: 'flac', lossless: true, bitrate: 900_000 })]
    player.playTracks(library, 0, { shuffle: false })
    vi.useFakeTimers({ toFake: ['Date'] })
    const conv = FakeAudio.made.find((a) => a.src.includes('format='))!
    conv.playTo(241, 1200)
    await tick()
    expect(counted()).toEqual(['mix'])
    vi.setSystemTime(Date.now() + 1000)
    conv.fail()
    const plain = FakeAudio.made.find((a) => a.src.endsWith('/v1/music/tracks/mix/stream'))!
    expect(plain).toBeTruthy()
    plain.playTo(485, 1200)
    await tick()
    expect(counted()).toEqual(['mix'])
  })
})

describe('progress listeners', () => {
  it('are told when another song is loaded while paused', () => {
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(100, 200)
    player.pause()
    let told = 0
    const off = player.subscribeProgress(() => told++)
    player.next()
    off()
    expect(told).toBeGreaterThan(0)
  })
})

describe('storage that refuses writes', () => {
  it('still reports a listen', async () => {
    const set = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('quota', 'QuotaExceededError')
    })
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(120, 200)
    await tick()
    await tick()
    set.mockRestore()
    expect(counted()).toEqual(['a'])
  })
})

describe('listens while the server fails every report', () => {
  it('keeps listens through an outage that answers 500 to everything', async () => {
    const now = Date.now()
    localStorage.setItem('roxy.music.plays.p', JSON.stringify([{ id: 'a', at: now - 5000 }, { id: 'b', at: now - 4000 }]))
    status = (url) => (url.endsWith('/played') ? 500 : 200)
    const { sendPlays } = await import('./player')
    for (let pass = 0; pass < 5; pass++) await sendPlays()
    expect(JSON.parse(localStorage.getItem('roxy.music.plays.p') ?? '[]')).toHaveLength(2)
  })
})

describe('a kept queue whose reading got an error answer', () => {
  it('is asked for again after a while (the server answering again is not news: it never stopped)', async () => {
    vi.useFakeTimers()
    localStorage.setItem('roxy.music.p', JSON.stringify({ ids: ['a', 'b'], index: 1, position: 5, shuffle: false, repeat: 'off', volume: 1, muted: false }))
    resetPlayerForTests()
    status = (url) => (url.includes('ids=') ? 503 : 200)
    await restorePlayer()
    expect(player.get().queue.index).toBe(-1)
    // Still failing at the first try after it; answering at the second.
    await vi.advanceTimersByTimeAsync(RESTORE_AGAIN_MS[0] + 10)
    expect(player.get().queue.index).toBe(-1)
    status = () => 200
    await vi.advanceTimersByTimeAsync(RESTORE_AGAIN_MS[1] + 10)
    expect(player.get().queue.index).toBe(1)
    expect(player.progress().position).toBe(5)
  })

  it('asks for a long kept queue a part at a time', async () => {
    const ids = Array.from({ length: 400 }, (_, i) => 'song' + i)
    library = ids.map((id) => song(id))
    localStorage.setItem('roxy.music.p', JSON.stringify({ ids, index: 399, position: 0, shuffle: false, repeat: 'off', volume: 1, muted: false }))
    resetPlayerForTests()
    await restorePlayer()
    const asked = calls.filter((c) => c.url.includes('ids='))
    expect(asked.length).toBeGreaterThan(1)
    for (const c of asked) expect(c.url.length).toBeLessThan(8000)
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(ids)
    expect(player.get().queue.index).toBe(399)
  })
})

describe('the server going away under a song', () => {
  it('is not the songs\' doing: the player waits on the song it was playing, and plays on when the server is back', async () => {
    player.playTracks(library, 1, { shuffle: false })
    sounding()!.playTo(42, 200)
    // The server stops answering: the song fails, and so does the next.
    up = false
    FakeAudio.broken = true
    sounding()!.fail()
    await tick()
    await tick()
    expect(currentTrack()?.id).toBe('b')
    expect(player.get().playing).toBe(false)
    expect(player.progress().position).toBe(42)
    expect(player.get().error).toMatch(/server/i)
    // It answers again.
    up = true
    FakeAudio.broken = false
    connection.answered()
    await tick()
    expect(currentTrack()?.id).toBe('b')
    expect(player.get().playing).toBe(true)
    expect(player.progress().position).toBe(42)
    expect(player.get().error).toBeNull()
  })

  it('is told from a song that will not play: with the server there, that one is skipped', async () => {
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.fail()
    await tick()
    await tick()
    expect(currentTrack()?.id).toBe('b')
    expect(player.get().playing).toBe(true)
  })

  it('leaves the player alone when the listener had paused: nothing starts by itself', async () => {
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(10, 200)
    player.pause()
    up = false
    FakeAudio.made.find((a) => a.src.endsWith('/a/stream'))!.fail()
    await tick()
    await tick()
    up = true
    connection.answered()
    await tick()
    expect(player.get().playing).toBe(false)
  })
})

describe('shuffle off with one song in the queue twice', () => {
  it('stays on the entry that plays', () => {
    const a = song('a'), b = song('b'), c = song('c')
    player.playTracks([a, b, a, c], 2, { shuffle: false }) // the SECOND a plays
    player.setShuffle(true)
    player.setShuffle(false)
    expect(player.get().queue.index).toBe(2)
  })
})

describe('a song taken out of a shuffled queue that holds it twice', () => {
  it('is the copy that was taken out, in the order shuffle goes back to', () => {
    const a = song('a'), b = song('b'), c = song('c')
    player.playTracks([a, b, a, c], 0, { shuffle: false })
    player.setShuffle(true)
    // The second copy of a, wherever shuffle put it.
    const at = player.get().queue.tracks.map((t, i) => (t.id === 'a' ? i : -1)).filter((i) => i > 0)[0]
    player.remove(at)
    player.setShuffle(false)
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('abc')
  })
})

describe('a conversion that failed once', () => {
  it('is asked for again after a while (the song was pinned to its full file for the rest of the visit)', () => {
    musicPrefs.set({ quality: 128 })
    library = [song('big', 300, { codec: 'flac', container: 'flac', lossless: true, bitrate: 900_000 }), song('other')]
    vi.useFakeTimers({ toFake: ['Date'] })
    player.playTracks(library, 0, { shuffle: false })
    expect(sounding()?.src).toContain('format=')
    sounding()!.fail() // the conversion is refused: the file itself is played
    expect(sounding()?.src.endsWith('/v1/music/tracks/big/stream')).toBe(true)
    // Played again at once: the file itself still.
    player.playTracks(library, 0, { shuffle: false })
    expect(sounding()?.src.endsWith('/v1/music/tracks/big/stream')).toBe(true)
    // A while later, the conversion is asked for again.
    vi.setSystemTime(Date.now() + 11 * 60 * 1000)
    player.playTracks(library, 0, { shuffle: false })
    expect(sounding()?.src).toContain('format=')
  })
})

describe('the media keys and the system\'s "now playing"', () => {
  it('are given up while a video has the screen, and taken again after it', async () => {
    const { claimMediaKeys, releaseMediaKeys } = await import('./player')
    const handlers = new Map<string, unknown>()
    const ms = { metadata: null as unknown, playbackState: 'none', setActionHandler: (a: string, h: unknown) => void handlers.set(a, h), setPositionState: () => {} }
    vi.stubGlobal('navigator', { ...navigator, mediaSession: ms, onLine: true })
    vi.stubGlobal('MediaMetadata', class { constructor(public init: { title: string }) {} })
    player.playTracks(library, 0, { shuffle: false })
    claimMediaKeys()
    expect(typeof handlers.get('play')).toBe('function')
    expect((ms.metadata as { init: { title: string } }).init.title).toBe('Song a')
    expect(ms.playbackState).toBe('playing')
    // A video starts in this tab: the music is paused, and the keys are the video's.
    player.pause()
    releaseMediaKeys()
    for (const action of ['play', 'pause', 'nexttrack', 'previoustrack', 'seekto']) expect(handlers.get(action), action).toBeNull()
    expect(ms.metadata).toBeNull()
    expect(ms.playbackState).toBe('none')
    // Nothing of the music reaches the system meanwhile.
    player.next()
    expect(ms.metadata).toBeNull()
    expect(ms.playbackState).toBe('none')
    // Back on a page with the bar.
    claimMediaKeys()
    expect(typeof handlers.get('play')).toBe('function')
    expect((ms.metadata as { init: { title: string } }).init.title).toBe('Song b')
  })
})

describe('an album that has played to its end', () => {
  it('is not "the one playing" any more: its Play starts it again from the top', () => {
    player.playTracks(songs('m', 'n', 'o'), 0, { shuffle: false, from: { kind: 'album', id: 'al' } })
    expect(player.get().from).toEqual({ kind: 'album', id: 'al' })
    for (let i = 0; i < 3; i++) sounding()!.finish()
    expect(currentTrack()?.id).toBe('o') // stopped on the last song
    expect(player.get().playing).toBe(false)
    expect(player.get().from).toBeNull()
    expect(JSON.parse(localStorage.getItem('roxy.music.p') ?? '{}').from).toBeUndefined()
  })
})

// A video opened while the music waited for the server: the page pauses the music, which
// did nothing (it was not playing just then), and it began under the video when the server
// was back.
describe('music waiting for the server, paused meanwhile', () => {
  const WAITS = 'The server is not answering. The music goes on when it is back.'
  const back = async () => {
    up = true
    FakeAudio.broken = false
    connection.answered()
    await tick()
  }
  const lose = () => {
    player.playTracks(library, 1, { shuffle: false })
    sounding()!.playTo(30, 200)
    up = false
    FakeAudio.broken = true
    sounding()!.fail()
  }
  it('stays paused at its place when the server is back, and Play goes on from there', async () => {
    lose()
    await tick()
    await tick()
    expect(player.get().error).toBe(WAITS)
    player.pause()
    expect(player.get().error).toBe('The server is not answering.')
    await back()
    expect([player.get().playing, sounding(), player.get().error]).toEqual([false, null, null])
    player.toggle()
    expect(currentTrack()?.id).toBe('b')
    expect(player.progress().position).toBe(30)
  })
  it('stays paused too when it was paused before it was known that the server is away', async () => {
    lose()
    player.pause()
    await tick()
    await tick()
    expect(currentTrack()?.id).toBe('b')
    expect(player.get().error).toBe('The server is not answering.')
    await back()
    expect([player.get().playing, sounding(), currentTrack()?.id, player.get().error]).toEqual([false, null, 'b', null])
  })
})
