// @vitest-environment jsdom
// Why a song would not play, said (audit 2026-12-20 WP-8, WP-14, WP-17): the note said only
// "could not be played" whatever the cause, went after 6 s even when the player had
// stopped, a busy conversion silently gave up "data saver" for ten minutes, and a refused
// media pass made every song fail with nothing saying why.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { mediaPass } from '../app/mediaPass'
import { FakeAudio } from './fakeAudio'
import { musicPrefs } from './prefs'
import { ERROR_SHOWN_MS, RESTORE_AGAIN_MS, currentTrack, player, resetPlayerForTests, restoreAgainNow, restorePlayer } from './player'

const song = (id: string, seconds = 200, over: Partial<MusicTrack> = {}): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: seconds * 1000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '', ...over,
})
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const sounding = () => FakeAudio.made.find((a) => a.src.includes(`/v1/music/tracks/${currentTrack()!.id}/stream`) && !a.paused) ?? null

interface Said {
  status: number
  body?: unknown
  headers?: Record<string, string>
}
let calls: { method: string; url: string }[]
/** What the server answers to a call (null: OK). */
let answer: (method: string, url: string) => Said | null

beforeEach(() => {
  FakeAudio.made = []
  FakeAudio.broken = false
  calls = []
  answer = () => null
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  musicPrefs.reset()
  mediaPass.reset()
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: { method?: string }) => {
      const method = init?.method ?? 'GET'
      calls.push({ method, url })
      if (url === '/healthz') return { ok: true, status: 200, headers: new Headers({ 'content-type': 'application/json' }), json: async () => ({ status: 'ok' }) }
      const a = answer(method, url) ?? { status: 200, body: {} }
      return { ok: a.status < 400, status: a.status, headers: new Headers({ 'content-type': 'application/json', ...a.headers }), json: async () => a.body ?? {}, text: async () => JSON.stringify(a.body ?? {}) }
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
const settle = async () => {
  for (let i = 0; i < 8; i++) await new Promise((r) => setTimeout(r, 0))
}

describe('a song that would not play', () => {
  it('whose file is gone says so, in place of "could not be played"', async () => {
    answer = (method, url) => (method === 'HEAD' && url.includes('/tracks/a/stream') ? { status: 404, headers: { 'X-Roxy-Code': 'file_gone' } } : null)
    player.playTracks([song('a'), song('b')], 0, { shuffle: false })
    sounding()!.fail()
    expect(player.get().error).toBe('"Song a" could not be played.')
    await settle()
    expect(player.get().error).toBe('"Song a" is no longer on the server.')
    expect(currentTrack()!.id).toBe('b') // and the next song plays, as before
  })

  it('refused for another reason says the server\'s words for it, with the reference', async () => {
    answer = (method, url) => (method === 'HEAD' && url.includes('/tracks/a/stream') ? { status: 415, headers: { 'X-Roxy-Code': 'not_media', 'X-Roxy-Ref': 'nm000001' } } : null)
    player.playTracks([song('a'), song('b')], 0, { shuffle: false })
    sounding()!.fail()
    await settle()
    expect(player.get().error).toBe(`"Song a" could not be played. This file isn't a video or a song any more. The server's owner can see why. Reference nm000001.`)
  })

  it('three in a row stop the player, and say so until a song plays', async () => {
    FakeAudio.broken = true // the files never start sounding
    player.playTracks([song('a'), song('b'), song('c'), song('d')], 0, { shuffle: false })
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    for (let i = 0; i < 3; i++) sounding()!.fail()
    expect(player.get().playing).toBe(false)
    expect(player.get().error).toMatch(/^3 songs in a row could not be played\./)
    await vi.advanceTimersByTimeAsync(ERROR_SHOWN_MS * 3)
    expect(player.get().error).toMatch(/^3 songs in a row could not be played\./)
    vi.useRealTimers()
    // Played again and sounding: the note goes.
    FakeAudio.broken = false
    player.toggle()
    await settle()
    expect(player.get().playing).toBe(true)
    expect(player.get().error).toBeNull()
  })

  it('whose media pass was refused has the pass asked for again, and is loaded once more', async () => {
    let passes = 0
    answer = (method, url) => {
      if (method === 'HEAD' && url.includes('/tracks/a/stream')) return passes === 0 ? { status: 401, body: { error: 'Not signed in.', code: 'unauthorized' } } : null
      if (method === 'POST' && url === '/v1/auth/cookie') {
        passes++
        return { status: 204 }
      }
      return null
    }
    player.playTracks([song('a')], 0, { shuffle: false })
    const first = FakeAudio.made.length
    sounding()!.fail()
    await settle()
    await settle()
    expect(calls.some((c) => c.method === 'POST' && c.url === '/v1/auth/cookie')).toBe(true)
    expect(player.get().playing).toBe(true)
    expect(FakeAudio.made.length).toBeGreaterThanOrEqual(first)
    expect(player.get().error).toBeNull()
  })
})

describe('a conversion the server is too busy for', () => {
  it('plays the original file and says why, only for the wait the server named', async () => {
    musicPrefs.set({ quality: 128 })
    const flac = song('f', 300, { codec: 'flac', container: 'flac', lossless: true, bitrate: 900_000 })
    answer = (method, url) => (method === 'GET' && url.includes('format=') ? { status: 429, body: { error: 'busy', code: 'conversions_busy' }, headers: { 'Retry-After': '3' } } : null)
    player.playTracks([flac], 0, { shuffle: false })
    const conv = FakeAudio.made.find((a) => a.src.includes('format='))!
    conv.fail()
    await settle()
    expect(player.get().stream?.url).not.toContain('format=') // the file itself plays
    expect(player.get().error).toBe('Playing the original file: Roxy is busy converting.')
  })

  it('that cannot be converted says so', async () => {
    musicPrefs.set({ quality: 128 })
    const flac = song('g', 300, { codec: 'flac', container: 'flac', lossless: true, bitrate: 900_000 })
    answer = (method, url) => (method === 'GET' && url.includes('format=') ? { status: 500, body: { error: 'x', code: 'cannot_convert', ref: 'cc000001' } } : null)
    player.playTracks([flac], 0, { shuffle: false })
    FakeAudio.made.find((a) => a.src.includes('format='))!.fail()
    await settle()
    expect(player.get().error).toBe("This song can't be converted, so its original file plays.")
  })
})

// A kept queue that could not be read back (the songs' lookup refused every time) was
// gone for the visit with no word (audit 2026-12-20 WP-13).
describe('a kept queue that cannot be read back', () => {
  it('is said in the bar\'s place after the tries, and Try again brings it back', async () => {
    localStorage.setItem('roxy.music.p', JSON.stringify({ ids: ['a', 'b'], index: 1, position: 30, shuffle: false, repeat: 'off', volume: 1, muted: false }))
    resetPlayerForTests()
    let refusing = true
    answer = (_method, url) => {
      if (!url.startsWith('/v1/music/tracks?')) return null
      if (refusing) return { status: 500, body: { error: 'x', code: 'server_error', ref: 'q0000500' } }
      return { status: 200, body: { total: 2, tracks: [song('a'), song('b')] } }
    }
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    await restorePlayer()
    for (const ms of RESTORE_AGAIN_MS) await vi.advanceTimersByTimeAsync(ms + 10)
    vi.useRealTimers()
    await settle()
    expect(player.get().restoreFailed).toBe("Your queue couldn't be brought back. Roxy had a problem. Try again in a moment. Reference q0000500.")
    expect(player.get().queue.tracks.length).toBe(0)
    refusing = false
    await restoreAgainNow()
    expect(player.get().restoreFailed).toBeNull()
    expect(player.get().queue.tracks.map((t) => t.id)).toEqual(['a', 'b'])
    expect(currentTrack()!.id).toBe('b')
  })
})
