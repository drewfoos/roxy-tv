// @vitest-environment jsdom
// The player with an element that says what it did a moment later, as a browser's does:
// "play", "playing" and "pause" are told after the call that caused them has returned.
// The stand-in the other tests use says them within the call, which is an order of
// things no browser has; what the player makes of the real order is tried here.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { currentTrack, player, resetPlayerForTests } from './player'

const song = (id: string, seconds = 200): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: seconds * 1000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '',
})
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const elementOf = (id: string) => FakeAudio.made.find((a) => a.src.includes(`/v1/music/tracks/${id}/stream`)) ?? null
const later = async () => {
  for (let i = 0; i < 40; i++) await Promise.resolve()
}

let calls: { method: string; url: string }[]

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  FakeAudio.late = true
  calls = []
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string }) => {
      calls.push({ method: init?.method ?? 'GET', url })
      const body = url === '/healthz' ? { status: 'ok' } : { playCount: 1 }
      return Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, json: async () => body, text: async () => JSON.stringify(body) })
    }),
  )
  localStorage.clear()
  session.set(S)
  connection.answered()
  resetPlayerForTests()
})
afterEach(() => {
  FakeAudio.late = false
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('with an element that says what it did a moment later', () => {
  it('plays, is paused and goes on', async () => {
    player.playTracks([song('a'), song('b')], 0, { shuffle: false })
    await later()
    expect([currentTrack()?.id, player.get().playing, elementOf('a')!.paused]).toEqual(['a', true, false])
    player.toggle()
    await later()
    expect([player.get().playing, elementOf('a')!.paused]).toEqual([false, true])
    player.toggle()
    await later()
    expect([player.get().playing, elementOf('a')!.paused]).toEqual([true, false])
  })

  it('shows paused when something else paused the sound, and playing when it goes on', async () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    await later()
    elementOf('a')!.pause() // a headset's button
    await later()
    expect(player.get().playing).toBe(false)
    void elementOf('a')!.play()
    await later()
    expect(player.get().playing).toBe(true)
  })

  it("does not take its own pause of the song before for the listener's: Next goes on playing", async () => {
    player.playTracks([song('a'), song('b'), song('c')], 0, { shuffle: false })
    await later()
    player.next()
    await later()
    expect([currentTrack()?.id, player.get().playing]).toEqual(['b', true])
    expect(elementOf('b')!.paused).toBe(false)
    // And at once again, before the element has said anything of the first.
    player.next()
    player.previous()
    await later()
    expect(player.get().playing).toBe(true)
    expect(elementOf(currentTrack()!.id)!.paused).toBe(false)
  })

  it('goes on to the next song when one ends, and that one plays', async () => {
    player.playTracks([song('a'), song('b')], 0, { shuffle: false })
    await later()
    const first = elementOf('a')!
    first.playTo(199, 200)
    first.finish()
    await later()
    expect([currentTrack()?.id, player.get().playing]).toEqual(['b', true])
  })

  it('pressed twice in one breath, ends as it was asked last', async () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    await later()
    player.toggle() // pause
    player.toggle() // and play, before the element has said it paused
    await later()
    expect([player.get().playing, elementOf('a')!.paused]).toEqual([true, false])
    player.toggle()
    player.toggle()
    player.toggle() // paused in the end
    await later()
    expect([player.get().playing, elementOf('a')!.paused]).toEqual([false, true])
  })

  it('counts a listen once when half a song was heard', async () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    await later()
    elementOf('a')!.playTo(120, 200)
    await later()
    expect(calls.filter((c) => c.method === 'POST' && c.url.endsWith('/played')).length).toBe(1)
  })
})
