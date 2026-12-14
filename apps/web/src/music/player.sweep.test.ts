// @vitest-environment jsdom
// What a sweep of the player found: each case is a thing a listener does, or that happens
// to one (the server restarts, the page is closed at a bad moment), with what the player
// did wrong then.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { currentTrack, player, resetPlayerForTests, restorePlayer } from './player'

const song = (id: string, seconds = 200, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: seconds * 1000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})
const songs = (...ids: string[]) => ids.map((id) => song(id))
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const elementOf = (id: string) => FakeAudio.made.find((a) => a.src.includes(`/v1/music/tracks/${id}/stream`)) ?? null
const sounding = () => FakeAudio.made.find((a) => a.src.includes(`/v1/music/tracks/${currentTrack()!.id}/stream`) && !a.paused) ?? null
const playing = () => currentTrack()?.id
const kept = (profile = 'p') => JSON.parse(localStorage.getItem('roxy.music.' + profile) ?? 'null')

let calls: { method: string; url: string; body?: Record<string, unknown> }[]
let library: MusicTrack[]
let serverUp: boolean
/** When set, the reading of songs by their ids is held back until let go. */
let hold: ((release: () => void) => void) | null

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  calls = []
  serverUp = true
  hold = null
  library = songs('a', 'b', 'c', 'd')
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string; body?: string }) => {
      calls.push({ method: init?.method ?? 'GET', url, body: init?.body ? JSON.parse(init.body) : undefined })
      if (!serverUp) return Promise.reject(new TypeError('Failed to fetch'))
      const body = url.startsWith('/v1/music/tracks?') ? { total: library.length, tracks: library.filter((t) => decodeURIComponent(url).includes(t.id)) } : { playCount: 1 }
      const answer = () => ({ ok: true, status: 200, headers: { get: () => 'application/json' }, text: async () => JSON.stringify(body) })
      const h = url.includes('ids=') ? hold : null
      return h ? new Promise((resolve) => h(() => resolve(answer()))) : Promise.resolve(answer())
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
const said = () => calls.filter((c) => c.url === '/v1/music/playing').map((c) => c.body!)
const tick = () => new Promise((r) => setTimeout(r, 0))

describe('Play, after a song could not be loaded', () => {
  it('loads the song again and plays it', () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    const el = FakeAudio.made[0]
    el.fail()
    expect(player.get()).toMatchObject({ playing: false, waiting: false })
    const loads = el.loads
    const play = vi.spyOn(el, 'play')
    player.toggle() // the server is back: the file loads this time
    expect(el.loads, 'the element was given the file again').toBe(loads + 1)
    expect(play).toHaveBeenCalled()
    expect(player.get()).toMatchObject({ playing: true, waiting: false })
  })

  it('does so after a run of failures stopped the player (the server was away, and is back)', () => {
    FakeAudio.broken = true
    player.playTracks(songs('a', 'b', 'c', 'd', 'e'), 0, { shuffle: false })
    for (let i = 0; i < 6 && player.get().playing; i++) elementOf(playing()!)!.fail()
    expect(player.get().playing).toBe(false)
    const stoppedOn = playing()!
    FakeAudio.broken = false
    const el = elementOf(stoppedOn)!
    const loads = el.loads
    player.toggle()
    expect(playing()).toBe(stoppedOn)
    expect(el.loads).toBe(loads + 1)
    expect(player.get()).toMatchObject({ playing: true, waiting: false })
  })

  it('starts over with the failures: Play while the server is still away tries on as a first Play does', () => {
    FakeAudio.broken = true
    player.playTracks(songs('a', 'b', 'c', 'd', 'e', 'f', 'g'), 0, { shuffle: false })
    for (let i = 0; i < 6 && player.get().playing; i++) elementOf(playing()!)!.fail()
    expect(player.get().playing).toBe(false)
    const stoppedOn = playing()!
    player.toggle() // still away
    elementOf(stoppedOn)!.fail()
    // One failure is a song skipped, not the end: the run that stopped the player before is not counted on.
    expect(player.get().playing).toBe(true)
    expect(playing()).not.toBe(stoppedOn)
  })
})

describe('the queue kept from the last visit', () => {
  const was = { ids: ['a', 'b', 'c'], index: 1, position: 42, shuffle: false, repeat: 'all', volume: 0.5, muted: false }
  beforeEach(() => {
    localStorage.setItem('roxy.music.p', JSON.stringify(was))
    resetPlayerForTests()
  })

  it('is not replaced by nothing when the page closes after it could not be read', async () => {
    serverUp = false
    await restorePlayer()
    window.dispatchEvent(new Event('pagehide'))
    expect(kept()).toEqual(was)
  })

  it('is not replaced by nothing when the page closes while it is being read', async () => {
    let go = () => {}
    hold = (release) => { go = release }
    const reading = restorePlayer()
    window.dispatchEvent(new Event('pagehide')) // the tab reloaded again at once
    expect(kept()).toEqual(was)
    hold = null
    go()
    await reading
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'c'])
  })

  it('keeps its songs, and takes the new volume, when the volume is moved before it was read', async () => {
    vi.useFakeTimers()
    serverUp = false
    const reading = restorePlayer()
    player.setVolume(0.3)
    vi.advanceTimersByTime(1000)
    expect(kept()).toEqual({ ...was, volume: 0.3 })
    vi.useRealTimers()
    await reading
  })

  it('is read when the server answers again, having been away as the page opened', async () => {
    serverUp = false
    connection.failed()
    await restorePlayer()
    expect(player.get().queue.index).toBe(-1)
    serverUp = true
    connection.answered()
    await tick()
    await tick()
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'c'])
    expect(player.get().queue.index).toBe(1)
  })

  it('is replaced by nothing when the listener clears the queue: that is their doing', async () => {
    await restorePlayer()
    player.clear()
    expect(kept().ids).toEqual([])
  })

  it('a profile with nothing kept writes its first empty queue down like any other', async () => {
    session.set({ ...S, profileId: 'new' })
    await restorePlayer()
    player.setVolume(0.4)
    window.dispatchEvent(new Event('pagehide'))
    expect(kept('new')).toMatchObject({ ids: [], volume: 0.4 })
  })
})

describe('a listen', () => {
  it('is counted each time the last song of a queue is played again after it ended', async () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    const el = sounding()!
    vi.useFakeTimers({ toFake: ['Date'] })
    el.playTo(150, 200)
    el.finish()
    expect(player.get().playing).toBe(false)
    expect(player.progress().position).toBe(0)
    expect(counted()).toEqual(['a'])
    for (const expected of [2, 3]) {
      vi.setSystemTime(Date.now() + 300_000)
      player.toggle()
      const again = sounding()!
      again.currentTime = 0
      again.playTo(200, 200)
      await tick()
      expect(counted().length).toBe(expected)
      again.finish()
    }
  })

  it('is counted again when a song is taken back to its start with Previous and heard once more', async () => {
    player.playTracks([song('a'), song('b')], 0, { shuffle: false })
    const el = FakeAudio.made[0]
    vi.useFakeTimers({ toFake: ['Date'] })
    el.playTo(190, 200)
    expect(counted()).toEqual(['a'])
    vi.setSystemTime(Date.now() + 60_000)
    player.previous()
    expect(playing()).toBe('a')
    const again = sounding()!
    again.currentTime = 0
    again.playTo(190, 200)
    await tick()
    expect(counted()).toEqual(['a', 'a'])
  })

  it('is one listen when the quality is changed in the middle of a long song', async () => {
    library = [song('mix', 1200, { codec: 'flac', container: 'flac', lossless: true, bitrate: 900_000 })]
    player.playTracks(library, 0, { shuffle: false })
    vi.useFakeTimers({ toFake: ['Date'] })
    sounding()!.playTo(241, 1200)
    expect(counted()).toEqual(['mix'])
    vi.setSystemTime(Date.now() + 1000)
    musicPrefs.set({ quality: 128 })
    const el = FakeAudio.made.find((a) => a.src.includes('format='))!
    expect(el, 'the song goes on as another stream').toBeTruthy()
    el.playTo(485, 1200)
    await tick()
    expect(counted()).toEqual(['mix'])
  })
})

describe('what the server is told is playing', () => {
  it('names a new song with its own place, not where the song before it stood', () => {
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(180, 200)
    player.next()
    expect(said().at(-1)).toMatchObject({ trackId: 'b', state: 'playing', positionMs: 0 })
    const second = sounding()!
    second.playTo(199, 200)
    second.finish()
    expect(playing()).toBe('c')
    expect(said().at(-1)).toMatchObject({ trackId: 'c', state: 'playing' })
    expect(Number(said().at(-1)!.positionMs)).toBeLessThan(2000)
  })
})

describe('Pause, pressed in the moment a song ends', () => {
  it('holds: the song that follows is in place and does not start', () => {
    player.playTracks(library, 0, { shuffle: false })
    const first = sounding()!
    first.playTo(197, 200) // what follows has been made ready
    const next = elementOf('b')!
    expect(next).toBeTruthy()
    // The browser has the element at its end, paused; its 'ended' is still to be told.
    first.paused = true
    first.ended = true
    player.pause()
    first.emit('ended')
    expect(playing()).toBe('b')
    expect(player.get().playing, 'the player stays paused').toBe(false)
    expect(next.paused, 'and the next song is not sounding').toBe(true)
    player.toggle()
    expect(player.get().playing).toBe(true)
    expect(elementOf('b')!.paused).toBe(false)
  })
})

describe('a setting changed while a song plays', () => {
  it('leaves the song made ready to follow alone, unless it changes what is asked for', () => {
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(195, 200) // near the end: what follows is made ready
    const next = elementOf('b')!
    expect(next, 'the next song is being made ready').toBeTruthy()
    const loads = next.loads
    musicPrefs.set({ visualizer: musicPrefs.get().visualizer === 'bars' ? 'wave' : 'bars' })
    musicPrefs.set({ waveform: !musicPrefs.get().waveform })
    expect(elementOf('b')!.loads, 'not fetched again for a setting that is none of its business').toBe(loads)
    // Levelling does change how the next song is played: it is told again.
    musicPrefs.set({ levelling: 'off' })
    expect(elementOf('b')).toBeTruthy()
  })
})

describe('a change of profile', () => {
  it('does not hand shuffle, repeat and mute on to a profile that kept nothing here', async () => {
    player.playTracks([song('a'), song('b')], 0, { shuffle: true })
    player.cycleRepeat()
    player.cycleRepeat()
    player.setVolume(0.6)
    player.toggleMute()
    expect(player.get()).toMatchObject({ shuffle: true, repeat: 'one', muted: true })
    session.set({ ...S, profileId: 'kid' })
    await restorePlayer()
    expect(player.get()).toMatchObject({ shuffle: false, repeat: 'off', muted: false, volume: 0.6 })
    player.playTracks([song('x')], 0)
    expect(kept('kid')).toMatchObject({ shuffle: false, repeat: 'off', muted: false })
    // The first profile's own are with its queue.
    expect(kept('p')).toMatchObject({ shuffle: true, repeat: 'one', muted: true })
  })
})

describe('a song asked for converted', () => {
  const flac = (id: string) => song(id, 200, { codec: 'flac', container: 'flac', lossless: true, bitrate: 900_000 })

  it('is played as the file itself when the conversion fails, instead of being skipped', () => {
    musicPrefs.set({ quality: 128 })
    player.playTracks([flac('x'), flac('y')], 0, { shuffle: false })
    const converted = FakeAudio.made.find((a) => a.src.includes('/x/stream') && a.src.includes('format='))!
    expect(converted).toBeTruthy()
    converted.playTo(30, 200)
    converted.fail() // the server could not convert it
    expect(playing(), 'still the same song').toBe('x')
    expect(player.get().error).toBeNull()
    const plain = FakeAudio.made.find((a) => a.src.endsWith('/v1/music/tracks/x/stream'))
    expect(plain, 'asked for as the file itself').toBeTruthy()
    expect(player.progress().position).toBe(30)
    // The file itself fails too: now it is a song that cannot be played, and is skipped.
    plain!.fail()
    expect(playing()).toBe('y')
    expect(player.get().error).toContain('could not be played')
  })

  it('a song played as its own file is skipped at its first failure, as before', () => {
    player.playTracks(songs('a', 'b'), 0, { shuffle: false })
    elementOf('a')!.fail()
    expect(playing()).toBe('b')
  })
})
