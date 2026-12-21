// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { ERROR_SHOWN_MS, STALL_MS, currentTrack, forgetProfilesMusic, playAnswer, player, resetPlayerForTests, restorePlayer, sendPlays } from './player'
import { FakeAudio } from './fakeAudio'
import { Engine } from './engine'
import { eqPreset } from './eqPresets'
import { musicPrefs } from './prefs'

const song = (id: string, seconds = 200): MusicTrack => ({ id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: seconds * 1000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '' })
const songs = (...ids: string[]) => ids.map((id) => song(id))
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }

/** The element that is sounding: the one whose file is the current song's. */
const sounding = () => FakeAudio.made.find((a) => a.src.endsWith(`/v1/music/tracks/${currentTrack()!.id}/stream`) && !a.paused) ?? null
const playing = () => currentTrack()?.id
let calls: { method: string; url: string }[]
let library: MusicTrack[]

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  calls = []
  library = songs('a', 'b', 'c', 'd')
  vi.stubGlobal('Audio', FakeAudio)
  // jsdom plays nothing: here the browser plays every file as it is.
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string }) => {
      calls.push({ method: init?.method ?? 'GET', url })
      // (The server is there: asked, it says so.)
      const body = url === '/healthz' ? { status: 'ok' } : url.startsWith('/v1/music/tracks?') ? { total: library.length, tracks: library.filter((t) => decodeURIComponent(url).includes(t.id)) } : { playCount: 1 }
      return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => body, text: async () => JSON.stringify(body) })
    }),
  )
  localStorage.clear()
  session.set(S)
  resetPlayerForTests()
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

const counted = () => calls.filter((c) => c.method === 'POST' && c.url.endsWith('/played')).map((c) => c.url.split('/')[4])

describe('playing', () => {
  it('plays the list from the chosen song', () => {
    player.playTracks(library, 1, { shuffle: false })
    expect(playing()).toBe('b')
    expect(player.get().playing).toBe(true)
    expect(sounding()?.src).toBe('/v1/music/tracks/b/stream')
    expect(player.progress().duration).toBe(200) // the library's length until the file says its own
  })

  it('goes on to the next song when one ends, and stops at the end of the queue', () => {
    player.playTracks(library, 2, { shuffle: false })
    sounding()!.finish()
    expect(playing()).toBe('d')
    expect(player.get().playing).toBe(true)
    sounding()!.finish()
    expect(playing()).toBe('d') // still the last song, ready to play again
    expect(player.get().playing).toBe(false)
    expect(player.progress().position).toBe(0)
  })

  it('has the next song loaded before the current one ends, and hands over to it', () => {
    player.playTracks(library, 0, { shuffle: false })
    const first = sounding()!
    first.playTo(175, 200)
    expect(FakeAudio.made.some((a) => a.src.endsWith('/b/stream'))).toBe(false) // 25 s to go: not yet
    first.playTo(185)
    const second = FakeAudio.made.find((a) => a.src.endsWith('/b/stream'))!
    expect(second).toBeTruthy()
    expect(second.paused).toBe(true) // loaded, silent
    const loads = second.loads
    first.finish()
    expect(playing()).toBe('b')
    expect(second.paused).toBe(false)
    expect(second.loads).toBe(loads) // the same element, not fetched again
    // What the first element says from now on is no longer the song's.
    first.currentTime = 199
    first.emit('timeupdate')
    expect(player.progress().position).toBe(0)
  })

  it('pauses and resumes', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    player.toggle()
    expect(el.paused).toBe(true)
    expect(player.get().playing).toBe(false)
    player.toggle()
    expect(el.paused).toBe(false)
    expect(player.get().playing).toBe(true)
  })

  it('shows paused when something else paused the sound (a headset, the browser)', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    vi.spyOn(performance, 'now').mockReturnValue(performance.now() + 5000) // well after the song started
    el.pause()
    expect(player.get().playing).toBe(false)
  })

  it('Previous restarts a song that is under way, and goes back from its first seconds', () => {
    player.playTracks(library, 1, { shuffle: false })
    sounding()!.playTo(30, 200)
    player.previous()
    expect(playing()).toBe('b')
    expect(player.progress().position).toBe(0)
    player.previous()
    expect(playing()).toBe('a')
    player.previous() // the first song: nothing before it
    expect(playing()).toBe('a')
  })

  it('repeats one song, or the whole queue', () => {
    player.playTracks(songs('a', 'b'), 1, { shuffle: false })
    player.cycleRepeat() // all
    sounding()!.finish()
    expect(playing()).toBe('a')
    player.cycleRepeat() // one
    const el = sounding()!
    el.playTo(150, 200)
    el.finish()
    expect(playing()).toBe('a')
    expect(el.paused).toBe(false)
    expect(el.currentTime).toBe(0)
    player.next() // Next still moves on
    expect(playing()).toBe('b')
    player.cycleRepeat() // off
    expect(player.get().repeat).toBe('off')
  })

  it('seeks, within the song', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    player.seek(90)
    expect(el.currentTime).toBe(90)
    expect(player.progress().position).toBe(90)
    player.seek(9999)
    expect(el.currentTime).toBe(200)
    player.seek(-5)
    expect(el.currentTime).toBe(0)
  })

  it('sets the volume on whichever element plays next too', () => {
    player.playTracks(library, 0, { shuffle: false })
    player.setVolume(0.4)
    player.toggleMute()
    for (const el of FakeAudio.made) {
      expect(el.volume).toBe(0.4)
      expect(el.muted).toBe(true)
    }
    player.setVolume(0.6) // moving the volume un-mutes
    expect(player.get().muted).toBe(false)
  })
})

describe('counting a listen', () => {
  it('counts a song once, when half of it has been heard', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    el.playTo(99, 200)
    expect(counted()).toEqual([])
    el.playTo(101)
    expect(counted()).toEqual(['a'])
    el.playTo(190)
    expect(counted()).toEqual(['a'])
  })

  it('does not count time that was skipped over', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    el.playTo(10, 200)
    player.seek(180)
    el.playTo(195)
    expect(counted()).toEqual([]) // 25 seconds heard of 200
  })

  it('counts by where the song is, however seldom the browser reports the time', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    el.duration = 200
    // A tab the browser has slowed down reports every thirty seconds.
    for (const t of [30, 60, 90]) {
      el.currentTime = t
      el.emit('timeupdate')
    }
    expect(counted()).toEqual([])
    el.currentTime = 120
    el.emit('timeupdate')
    expect(counted()).toEqual(['a'])
  })

  it('counts a part of the song heard twice only once', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    el.playTo(60, 200)
    player.seek(0) // the first minute again, and again
    el.playTo(60)
    player.seek(0)
    el.playTo(60)
    expect(counted()).toEqual([]) // three minutes of listening, one minute of the song
    el.playTo(101)
    expect(counted()).toEqual(['a'])
  })

  it('does not count while the sound has stopped to load', () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    el.playTo(40, 200)
    el.emit('waiting') // the connection dropped: the song stands still
    el.currentTime = 40
    player.seek(150) // moved on by hand meanwhile
    el.emit('playing')
    el.playTo(190)
    expect(counted()).toEqual([]) // 40 + 40 seconds
    el.playTo(200)
    expect(counted()).toEqual([])
  })

  it('counts a long song after four minutes', () => {
    player.playTracks([song('long', 1200)], 0, { shuffle: false })
    const el = sounding()!
    el.playTo(239, 1200)
    expect(counted()).toEqual([])
    el.playTo(241)
    expect(counted()).toEqual(['long'])
  })

  it('counts each time round when a song repeats', async () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    player.cycleRepeat()
    player.cycleRepeat() // one
    const el = sounding()!
    vi.useFakeTimers({ toFake: ['Date'] })
    el.playTo(150, 200)
    el.finish()
    vi.setSystemTime(Date.now() + 200_000) // the second time round is minutes later
    el.playTo(150)
    await vi.waitFor(() => expect(counted()).toEqual(['a', 'a']))
  })
})

describe('songs that will not play', () => {
  it('skips one bad file and plays the next', () => {
    vi.useFakeTimers()
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.fail()
    expect(playing()).toBe('b')
    expect(player.get().playing).toBe(true)
    // The note says why the song changed, while the next one plays; then it goes.
    expect(player.get().error).toContain('Song a')
    vi.advanceTimersByTime(ERROR_SHOWN_MS + 100)
    expect(player.get().error).toBeNull()
    // The next song played, so a later bad file is one bad file again, not the third in a row.
    sounding()!.fail()
    sounding()!.fail()
    expect(player.get().playing).toBe(true)
    expect(playing()).toBe('d')
  })

  it('stops after a few in a row instead of racing through the queue', () => {
    FakeAudio.broken = true
    player.playTracks(songs('a', 'b', 'c', 'd', 'e', 'f'), 0, { shuffle: false })
    for (let i = 0; i < 6 && player.get().playing; i++) {
      FakeAudio.made.find((a) => a.src.endsWith(`/${playing()}/stream`))!.fail()
    }
    expect(player.get().playing).toBe(false)
    expect(playing()).toBe('c') // tried three, stopped there
  })

  it('shows paused when the browser will not start sound by itself', async () => {
    player.playTracks(library, 0, { shuffle: false })
    player.pause()
    const el = FakeAudio.made[0]
    el.refuse = 'NotAllowedError'
    player.toggle()
    await Promise.resolve()
    await Promise.resolve()
    expect(player.get().playing).toBe(false)
    expect(player.get().waiting).toBe(false)
  })
})

// A song whose stream stops coming while the connection stays open (a hung server or
// disk, a link that drops packets): the bar said "Pause" over silence, the time stuck, for
// as long as one looked (audit 2026-12-20 WP-2).
describe('a song that stops coming', () => {
  const stall = async () => {
    sounding()!.emit('waiting')
    expect(player.get().waiting).toBe(true)
    await vi.advanceTimersByTimeAsync(STALL_MS)
  }
  const element = () => FakeAudio.made.find((a) => a.src.endsWith(`/v1/music/tracks/${currentTrack()!.id}/stream`))!

  it('is asked for anew where it was after a while, and after a few times in a row is said and passed', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(30, 200)
    const loads = element().loads
    await stall()
    expect(calls.some((c) => c.url === '/healthz'), 'the server was asked').toBe(true)
    expect(element().loads, 'its file asked for anew').toBe(loads + 1)
    expect(element().currentTime).toBe(30)
    expect([playing(), player.get().playing, player.get().error]).toEqual(['a', true, null])
    await stall()
    expect(element().loads).toBe(loads + 2)
    await stall()
    expect(player.get().error).toBe('"Song a" stopped coming from the server.')
    expect(playing()).toBe('b')
  })

  it('a song that plays on in time, or a paused one, is left alone', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(30, 200)
    const loads = element().loads
    sounding()!.emit('waiting')
    await vi.advanceTimersByTimeAsync(STALL_MS - 1000)
    sounding()!.emit('playing')
    await vi.advanceTimersByTimeAsync(STALL_MS)
    player.pause()
    element().emit('waiting')
    await vi.advanceTimersByTimeAsync(STALL_MS * 2)
    expect(element().loads).toBe(loads)
    expect(calls.some((c) => c.url === '/healthz')).toBe(false)
  })

  it('waits on its place for a server that is away, and plays on from there when it is back', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(30, 200)
    vi.stubGlobal('fetch', vi.fn(() => Promise.reject(new TypeError('Failed to fetch'))))
    await stall()
    expect(player.get().error).toBe('The server is not answering. The music goes on when it is back.')
    expect([playing(), player.get().playing]).toEqual(['a', false])
  })
})

describe('the queue while it plays', () => {
  it('takes songs to play next and at the end', () => {
    player.playTracks(songs('a', 'b'), 0, { shuffle: false })
    player.playNext(songs('x'))
    player.addToQueue(songs('y'))
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('axby')
    expect(playing()).toBe('a')
  })

  it('moves a song it holds when it is asked to play it next, and keeps playing', () => {
    player.playTracks(songs('a', 'b', 'c', 'd'), 0, { shuffle: false })
    player.playNext(songs('d'))
    player.addToQueue(songs('b'))
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('adcb')
    expect(playing()).toBe('a')
    player.playNext(songs('a'))
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('adcb')
  })

  it('starts playing when the first song is added to nothing', () => {
    player.addToQueue(songs('a'))
    expect(playing()).toBe('a')
    expect(player.get().playing).toBe(true)
  })

  it('moves on when the song playing is removed, and empties when the last one is', () => {
    player.playTracks(songs('a', 'b'), 0, { shuffle: false })
    player.remove(0)
    expect(playing()).toBe('b')
    expect(player.get().playing).toBe(true)
    player.remove(0)
    expect(currentTrack()).toBeNull()
    expect(player.get().playing).toBe(false)
  })

  it('does not hand over to a song that is no longer next', () => {
    player.playTracks(songs('a', 'b', 'c'), 0, { shuffle: false })
    const first = sounding()!
    first.playTo(185, 200) // b is loaded in the other element
    player.remove(1) // and then b leaves the queue
    first.finish()
    expect(playing()).toBe('c')
    expect(sounding()?.src).toBe('/v1/music/tracks/c/stream')
  })

  it('clears', () => {
    player.playTracks(library, 0, { shuffle: false })
    player.clear()
    expect(currentTrack()).toBeNull()
    expect(FakeAudio.made.every((a) => a.paused && a.src === '')).toBe(true)
  })
})

describe('across a reload', () => {
  it('remembers the queue, the place in it and the settings; comes back paused', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 2, { shuffle: false })
    sounding()!.playTo(42, 200)
    player.cycleRepeat()
    player.setVolume(0.5)
    vi.advanceTimersByTime(1000) // the save waits a moment
    vi.useRealTimers()

    resetPlayerForTests() // a new page
    FakeAudio.made = []
    await restorePlayer()
    expect(playing()).toBe('c')
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('abcd')
    expect(player.get().playing).toBe(false)
    expect(player.get().repeat).toBe('all')
    expect(player.get().volume).toBe(0.5)
    expect(player.progress().position).toBe(42)
    expect(FakeAudio.made.length).toBe(0) // nothing is fetched until Play is pressed
    // Play: from where it was.
    player.toggle()
    const el = FakeAudio.made.find((a) => a.src.endsWith('/c/stream'))!
    expect(el.currentTime).toBe(42)
    expect(el.paused).toBe(false)
  })

  it('remembers what the queue was started from, so its tile still says it is the one', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 1, { shuffle: false, from: { kind: 'album', id: 'al' } })
    expect(player.get().from).toEqual({ kind: 'album', id: 'al' })
    vi.advanceTimersByTime(1000)
    vi.useRealTimers()
    resetPlayerForTests()
    expect(player.get().from).toBeNull()
    await restorePlayer()
    expect(playing()).toBe('b')
    expect(player.get().from).toEqual({ kind: 'album', id: 'al' })
    // A queue of songs from a list of songs has none; a saved one that is not one of the three kinds is not believed.
    player.playTracks(library, 0, { shuffle: false })
    expect(player.get().from).toBeNull()
    const key = Object.keys(localStorage).find((k) => k.startsWith('roxy.music.') && !k.includes('plays') && !k.includes('prefs'))!
    localStorage.setItem(key, JSON.stringify({ ...JSON.parse(localStorage.getItem(key)!), ids: ['a'], index: 0, from: { kind: 'genre', id: 'al' } }))
    resetPlayerForTests()
    await restorePlayer()
    expect(playing()).toBe('a')
    expect(player.get().from).toBeNull()
  })

  it('leaves out songs that are gone from the library', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 1, { shuffle: false })
    vi.advanceTimersByTime(1000)
    vi.useRealTimers()
    resetPlayerForTests()
    library = songs('a', 'c', 'd') // b was removed meanwhile
    await restorePlayer()
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('acd')
    expect(playing()).toBe('a') // its song is gone: the first, from the start
    expect(player.progress().position).toBe(0)
  })

  it("does not replace what was started while the saved queue was being read", async () => {
    localStorage.setItem('roxy.music.p', JSON.stringify({ ids: ['a', 'b'], index: 0, position: 10 }))
    const restoring = restorePlayer()
    player.playTracks(songs('z'), 0, { shuffle: false })
    await restoring
    expect(playing()).toBe('z')
  })

  it('survives a saved queue that is not what it should be', async () => {
    for (const junk of ['not json', '{"ids":"nope"}', '{"ids":[1,2],"index":"x","volume":7,"repeat":"sideways"}', 'null']) {
      resetPlayerForTests()
      localStorage.setItem('roxy.music.p', junk)
      await restorePlayer()
      expect(currentTrack()).toBeNull()
      expect(player.get().volume).toBe(1)
      expect(player.get().repeat).toBe('off')
    }
  })

  it("stops and forgets the queue when another profile takes over", () => {
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    session.set({ ...S, profileId: 'someone-else' })
    expect(currentTrack()).toBeNull()
    expect(player.get().playing).toBe(false)
    expect(el.paused).toBe(true)
  })
})

describe('what one profile must not leave for the next', () => {
  it('forgets what the queue was started from with the queue, and does not save it as the next profile\'s', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 0, { shuffle: false, from: { kind: 'album', id: 'theirs' } })
    session.set({ ...S, profileId: 'other' })
    // Nothing is playing for the next profile, and no album of the one before is "the one playing".
    expect(player.get().queue.index).toBe(-1)
    expect(player.get().from).toBeNull()
    // The next profile plays songs from a list: what is saved for it names no album.
    player.playTracks(library, 1, { shuffle: false })
    vi.advanceTimersByTime(1000)
    vi.useRealTimers()
    expect(JSON.parse(localStorage.getItem('roxy.music.other')!).from).toBeUndefined()
    // The first profile's own queue still knows its album.
    expect(JSON.parse(localStorage.getItem('roxy.music.p')!).from).toEqual({ kind: 'album', id: 'theirs' })
  })

  it('reads the kept queue once however often it is asked for, and everybody waits for the same reading', async () => {
    vi.useFakeTimers()
    player.playTracks(library, 2, { shuffle: false })
    vi.advanceTimersByTime(1000)
    vi.useRealTimers()
    resetPlayerForTests()
    const first = restorePlayer()
    const second = restorePlayer()
    expect(player.get().queue.index).toBe(-1) // still being read
    await second
    expect(playing()).toBe('c') // the second asker's wait ended with the queue there
    await first
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('abcd')
  })
})

describe('what signing out must not leave in the browser', () => {
  it('takes every profile\'s queue and unsent listens with it, and leaves what is the browser\'s own', () => {
    vi.useFakeTimers()
    player.playTracks(library, 1, { shuffle: false })
    vi.advanceTimersByTime(1000)
    vi.useRealTimers()
    expect(localStorage.getItem('roxy.music.p')).not.toBeNull()
    localStorage.setItem('roxy.music.plays.p', JSON.stringify([{ id: 'a', at: Date.now() }]))
    localStorage.setItem('roxy.music.kid', JSON.stringify({ ids: ['x'], index: 0 })) // another profile of this sign-in, used earlier
    localStorage.setItem('roxy.music.plays.kid', JSON.stringify([{ id: 'x', at: Date.now() }]))
    localStorage.setItem('roxy.music.prefs', '{"gapless":false}')
    localStorage.setItem('roxy.music.nodecode', '["/s/killer"]')
    localStorage.setItem('roxy.volume', '0.4')
    session.set(null)
    for (const gone of ['roxy.music.p', 'roxy.music.plays.p', 'roxy.music.kid', 'roxy.music.plays.kid']) expect(localStorage.getItem(gone), gone).toBeNull()
    expect(localStorage.getItem('roxy.music.prefs')).toBe('{"gapless":false}')
    expect(localStorage.getItem('roxy.music.nodecode')).toBe('["/s/killer"]')
    expect(localStorage.getItem('roxy.volume')).toBe('0.4')
    // Nothing plays, and leaving the page does not write the queue back.
    expect(player.get().queue.index).toBe(-1)
    window.dispatchEvent(new Event('pagehide'))
    expect(Object.keys(localStorage).filter((k) => k.startsWith('roxy.music.') && !['roxy.music.prefs', 'roxy.music.nodecode'].includes(k))).toEqual([])
  })

  it('does so too when nothing was playing', () => {
    localStorage.setItem('roxy.music.p', JSON.stringify({ ids: ['a'], index: 0 }))
    session.set(null)
    expect(localStorage.getItem('roxy.music.p')).toBeNull()
    // And asked for by itself (a page that signs out without the player loaded has it done at the next start).
    localStorage.setItem('roxy.music.plays.p', '[]')
    forgetProfilesMusic()
    expect(localStorage.getItem('roxy.music.plays.p')).toBeNull()
  })
})

describe('what a reload or another profile must not lose', () => {
  it('writes the place in the song down for the profile that was listening when another takes over', async () => {
    player.playTracks(library, 1, { shuffle: false })
    sounding()!.playTo(42, 200) // no pause, no reload: just a switch of profile
    session.set({ ...S, profileId: 'other' })
    const saved = JSON.parse(localStorage.getItem('roxy.music.p')!)
    expect(saved.ids).toEqual(['a', 'b', 'c', 'd'])
    expect(saved.index).toBe(1)
    expect(saved.position).toBe(42)
    expect(localStorage.getItem('roxy.music.other')).toBeNull() // nothing of it under the new profile
    // Back: the queue, at the place.
    session.set(S)
    await restorePlayer()
    expect(playing()).toBe('b')
    expect(player.progress().position).toBe(42)
  })

  it('saves the place as the song goes, not only when something is pressed', () => {
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(37, 200)
    const saved = JSON.parse(localStorage.getItem('roxy.music.p')!)
    expect(saved.position).toBeGreaterThanOrEqual(35) // within a few seconds of where it is
  })

  it('brings shuffle back with the order it will return to', async () => {
    const order = songs('a', 'b', 'c', 'd', 'e', 'f', 'g', 'h')
    library = order
    player.playTracks(order, 3, { shuffle: true })
    const shuffledOrder = player.get().queue.tracks.map((t) => t.id)
    expect(shuffledOrder[0]).toBe('d')
    player.pause() // saved
    resetPlayerForTests()
    await restorePlayer()
    expect(player.get().shuffle).toBe(true)
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(shuffledOrder)
    player.setShuffle(false)
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'])
    expect(playing()).toBe('d')
  })
})

describe('reports of a listen', () => {
  const posts = () => calls.filter((c) => c.method === 'POST' && c.url.endsWith('/played'))

  it('are kept when the server does not answer, and sent later with the time they were counted at', async () => {
    let up = false
    const bodies: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: { method?: string; body?: string }) => {
        calls.push({ method: init?.method ?? 'GET', url })
        // (The reports of a listen only: the player also says what it is doing, for "Now playing".)
        if (init?.body && url.endsWith('/played')) bodies.push(init.body)
        if (!up) return Promise.reject(new TypeError('Failed to fetch'))
        return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, text: async () => '{"playCount":1,"counted":true}' })
      }),
    )
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(120, 200)
    await vi.waitFor(() => expect(posts().length).toBe(1))
    await vi.waitFor(() => expect(JSON.parse(localStorage.getItem('roxy.music.plays.p')!)).toHaveLength(1))
    const kept = JSON.parse(localStorage.getItem('roxy.music.plays.p')!)[0]
    expect(kept.id).toBe('a')
    await new Promise((r) => setTimeout(r, 0)) // the failed attempt has ended
    // The server is back: sent again, as the same listen.
    up = true
    await sendPlays()
    expect(posts().length).toBe(2)
    expect(JSON.parse(bodies[0]).at).toBe(kept.at)
    expect(JSON.parse(bodies[1]).at).toBe(kept.at)
    expect(localStorage.getItem('roxy.music.plays.p')).toBeNull()
    // Nothing left: nothing sent.
    await sendPlays()
    expect(posts().length).toBe(2)
  })

  /** Answers every report by the song it is for. */
  const answering = (statusOf: (songId: string) => number) =>
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: { method?: string }) => {
        calls.push({ method: init?.method ?? 'GET', url })
        const status = url.endsWith('/played') ? statusOf(url.split('/')[4]) : 200
        const body = status === 200 ? '{"playCount":1,"counted":true}' : '{"error":"x"}'
        return Promise.resolve({ ok: status === 200, status, headers: { get: () => 'application/json' }, json: async () => JSON.parse(body), text: async () => body })
      }),
    )
  const kept = () => (JSON.parse(localStorage.getItem('roxy.music.plays.p') ?? '[]') as { id: string; tries?: number }[]).map((p) => p.id + (p.tries ? ':' + p.tries : ''))
  const keep = (...ids: string[]) => localStorage.setItem('roxy.music.plays.p', JSON.stringify(ids.map((id, i) => ({ id, at: Date.now() - 10_000 + i }))))

  it('says what an answer means for the report', () => {
    expect([200, 204].map(playAnswer)).toEqual(['done', 'done'])
    expect([400, 404, 410, 422].map(playAnswer)).toEqual(['done', 'done', 'done', 'done']) // the server will never take it
    expect([0, 401, 409, 426, 429].map(playAnswer)).toEqual(['later', 'later', 'later', 'later', 'later']) // nothing wrong with the report
    expect([500, 502, 503].map(playAnswer)).toEqual(['failed', 'failed', 'failed'])
  })

  it('one report the server fails on does not hold the others back, and is let go after a few tries', async () => {
    keep('poison', 'b', 'c')
    answering((id) => (id === 'poison' ? 500 : 200))
    await sendPlays()
    // The first was sent first at every pass, for good, and the two behind it never went.
    expect(counted()).toEqual(['poison', 'b', 'c'])
    expect(kept()).toEqual(['poison:1'])
    // A pass in which the server took another report says it is this report's doing.
    const another = (id: string) => localStorage.setItem('roxy.music.plays.p', JSON.stringify([...JSON.parse(localStorage.getItem('roxy.music.plays.p') ?? '[]'), { id, at: Date.now() }]))
    for (let pass = 2; pass <= 4; pass++) {
      another('later' + pass)
      await sendPlays()
      expect(kept()).toEqual(['poison:' + pass])
    }
    another('last')
    await sendPlays()
    expect(kept()).toEqual([])
    expect(counted().filter((id) => id === 'poison')).toHaveLength(5)
    await sendPlays()
    expect(counted().filter((id) => id === 'poison')).toHaveLength(5)
  })

  it('gives nothing up while the server fails every report: that is the server, not the reports', async () => {
    keep('a', 'b')
    answering(() => 500)
    for (let pass = 0; pass < 8; pass++) await sendPlays()
    expect(kept()).toEqual(['a', 'b'])
    answering(() => 200)
    await sendPlays()
    expect(kept()).toEqual([])
  })

  it('takes a report the server refused for no proof that it is taking reports', async () => {
    // The server can read (it knows a song is gone) and cannot write a listen down: every
    // pass has a report it refuses and the one it fails on. A refusal counted as "took
    // another", and the listen was given up after five passes of a server that took none.
    keep('a')
    answering((id) => (id.startsWith('gone') ? 404 : 500))
    for (let pass = 0; pass < 8; pass++) {
      localStorage.setItem('roxy.music.plays.p', JSON.stringify([...JSON.parse(localStorage.getItem('roxy.music.plays.p') ?? '[]'), { id: 'gone' + pass, at: Date.now() }]))
      await sendPlays()
      expect(kept()).toEqual(['a'])
    }
    // It writes again: the listen counts.
    answering(() => 200)
    await sendPlays()
    expect(kept()).toEqual([])
  })

  it('keeps every report, and stops asking, when the server says "not now"', async () => {
    keep('a', 'b', 'c')
    answering(() => 429)
    await sendPlays()
    expect(counted()).toEqual(['a'])
    expect(kept()).toEqual(['a', 'b', 'c'])
    // Let in again: all three go, in the order they were counted.
    answering(() => 200)
    await sendPlays()
    expect(counted()).toEqual(['a', 'a', 'b', 'c'])
    expect(kept()).toEqual([])
  })

  it('does not send a listen kept for longer than a month', async () => {
    localStorage.setItem('roxy.music.plays.p', JSON.stringify([{ id: 'ancient', at: Date.now() - 40 * 24 * 3600 * 1000 }, { id: 'b', at: Date.now() - 1000 }]))
    answering(() => 200)
    await sendPlays()
    expect(counted()).toEqual(['b'])
    expect(kept()).toEqual([])
  })

  it('are dropped when the server says the song is gone', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: { method?: string }) => {
        calls.push({ method: init?.method ?? 'GET', url })
        return Promise.resolve({ ok: false, status: 404, headers: { get: () => 'application/json' }, json: async () => ({ error: 'song not found' }), text: async () => '{"error":"song not found"}' })
      }),
    )
    player.playTracks(library, 0, { shuffle: false })
    sounding()!.playTo(120, 200)
    await vi.waitFor(() => expect(posts().length).toBe(1))
    await vi.waitFor(() => expect(localStorage.getItem('roxy.music.plays.p')).toBeNull())
  })
})

describe('what the engine is told of a song\'s length', () => {
  it('hands on the length the server measured, and none for a song it has not measured', () => {
    const load = vi.spyOn(Engine.prototype, 'load')
    resetPlayerForTests()
    const measured: MusicTrack = { ...song('a', 180), measuredMs: 7_200_300 } // the file says three minutes; two hours came out of it
    player.playTracks([measured, song('b')], 0, { shuffle: false })
    expect(load.mock.calls[0][0]).toMatchObject({ id: 'a', duration: 180, measured: 7200.3 })
    player.next()
    expect(load.mock.calls.at(-1)![0]).toMatchObject({ id: 'b', duration: 200 })
    expect(load.mock.calls.at(-1)![0].measured).toBeUndefined()
    // A length of nothing is no measurement.
    player.playTracks([{ ...song('c'), measuredMs: 0 }], 0, { shuffle: false })
    expect(load.mock.calls.at(-1)![0].measured).toBeUndefined()
  })
})

describe('how a song is sent and how loud', () => {
  it('asks for a conversion when a lower quality is set, and reloads the song where it is when the setting changes', () => {
    library = [{ ...song('big'), codec: 'flac', container: 'flac', lossless: true, bitrate: 2_800_000 }, song('small')]
    library[1] = { ...library[1], bitrate: 128_000 }
    player.playTracks(library, 0, { shuffle: false })
    expect(player.get().stream).toEqual({ url: '/v1/music/tracks/big/stream' })
    sounding()!.playTo(50, 200)
    musicPrefs.set({ quality: 128 })
    expect(player.get().stream?.converted).toEqual({ codec: 'opus', kbps: 128 })
    const el = FakeAudio.made.find((a) => a.src.includes('format=opus'))!
    expect(el.src).toBe('/v1/music/tracks/big/stream?format=opus&bitrate=128')
    expect(el.currentTime).toBe(50)
    expect(el.paused).toBe(false)
    // A file already that small goes as it is.
    player.next()
    expect(player.get().stream).toEqual({ url: '/v1/music/tracks/small/stream' })
  })

  it('turns a loud song down, and leaves it alone with levelling off', () => {
    library = [{ ...song('loud'), loudness: -8 }, song('plain')]
    player.playTracks(library, 0, { shuffle: false })
    const el = sounding()!
    expect(el.volume).toBeCloseTo(Math.pow(10, -3 / 20), 3) // -8 LUFS to -11
    musicPrefs.set({ levelling: 'quiet' })
    expect(el.volume).toBeCloseTo(Math.pow(10, -6 / 20), 3) // to -14
    musicPrefs.set({ levelling: 'off' })
    expect(el.volume).toBe(1)
    musicPrefs.set({ levelling: 'on' })
    player.setVolume(0.5)
    expect(el.volume).toBeCloseTo(0.5 * Math.pow(10, -3 / 20), 3)
  })
})

describe('the queue rearranged', () => {
  it('moves a song without disturbing the one that plays, and what follows it follows', () => {
    player.playTracks(library, 1, { shuffle: false }) // a [b] c d
    const el = sounding()!
    player.move(3, 2) // a [b] d c
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('abdc')
    expect(playing()).toBe('b')
    expect(el.paused).toBe(false)
    player.move(1, 0) // the song playing itself, moved up: [b] a d c
    expect(player.get().queue.index).toBe(0)
    expect(playing()).toBe('b')
    el.finish()
    expect(playing()).toBe('a')
    player.move(9, 0) // nowhere: nothing
    expect(player.get().queue.tracks.map((t) => t.id).join('')).toBe('badc')
  })
})

describe('the equalizer\'s setting', () => {
  it('is given to the engine when it changes, and only then; switched off, the sound is left as it is', () => {
    const set = vi.spyOn(Engine.prototype, 'setEq')
    try {
      const k702 = eqPreset('akg-k702')!
      musicPrefs.set({ eq: { on: true, preset: k702.id, preamp: k702.preamp, filters: k702.filters } })
      expect(set.mock.calls).toEqual([[{ preamp: -6.1, filters: k702.filters }]])
      // Another setting: the filters are not put in the sound's path anew.
      musicPrefs.set({ gapless: false })
      musicPrefs.set({ visualizer: 'wave' })
      expect(set.mock.calls.length).toBe(1)
      musicPrefs.set({ eq: { ...musicPrefs.get().eq, on: false } })
      expect(set.mock.calls.length).toBe(2)
      expect(set.mock.calls[1]).toEqual([null])
      // A new page (a new engine) is given the setting kept from the last visit.
      musicPrefs.set({ eq: { ...musicPrefs.get().eq, on: true } })
      set.mockClear()
      resetPlayerForTests()
      expect(set.mock.calls).toEqual([[{ preamp: -6.1, filters: k702.filters }]])
    } finally {
      set.mockRestore()
      musicPrefs.set({ eq: { on: false, preset: 'none', preamp: 0, filters: [] } })
    }
  })
})
