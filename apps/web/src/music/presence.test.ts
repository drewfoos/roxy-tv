// @vitest-environment jsdom
// What the music player tells the server it is doing (for the owner's "Now playing"
// page): the rule by itself, and the player wired to it.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { player, resetPlayerForTests } from './player'
import { BEAT_MS, makePresence } from './presence'

describe('when a player says what it is doing', () => {
  let said: string[]
  let clock: number
  let p: ReturnType<typeof makePresence>
  beforeEach(() => {
    said = []
    clock = 1_000_000
    p = makePresence((id, state, positionMs, last) => said.push([id ?? '-', state, positionMs, last ? 'last' : ''].join(' ').trim()), () => clock)
  })

  it('says a song started, once, and again only every quarter of a minute while it plays', () => {
    p.look({ id: 'a', playing: true, positionMs: 0 })
    p.look({ id: 'a', playing: true, positionMs: 250 })
    p.look({ id: 'a', playing: true, positionMs: 500 })
    expect(said).toEqual(['a playing 0'])
    clock += BEAT_MS - 1
    p.look({ id: 'a', playing: true, positionMs: 14_999 })
    expect(said.length).toBe(1)
    clock += 1
    p.look({ id: 'a', playing: true, positionMs: 15_000 })
    expect(said).toEqual(['a playing 0', 'a playing 15000'])
    p.look({ id: 'a', playing: true, positionMs: 15_250 })
    expect(said.length).toBe(2)
  })

  it('says a pause and a going on at once, with the place, and nothing while it stays paused', () => {
    p.look({ id: 'a', playing: true, positionMs: 0 })
    p.look({ id: 'a', playing: false, positionMs: 7000 })
    clock += BEAT_MS * 4
    p.look({ id: 'a', playing: false, positionMs: 7000 })
    p.look({ id: 'a', playing: true, positionMs: 7000 })
    expect(said).toEqual(['a playing 0', 'a paused 7000', 'a playing 7000'])
  })

  it('says the next song at once', () => {
    p.look({ id: 'a', playing: true, positionMs: 100_000 })
    p.look({ id: 'b', playing: true, positionMs: 0 })
    expect(said).toEqual(['a playing 100000', 'b playing 0'])
  })

  it('says nothing of a queue that was put back and not played', () => {
    p.look({ id: 'a', playing: false, positionMs: 30_000 })
    p.look({ id: 'a', playing: false, positionMs: 30_000 })
    p.look({ id: null, playing: false, positionMs: 0 })
    p.leave()
    expect(said).toEqual([])
    // Played now: it is a session from here on, and a pause is said.
    p.look({ id: 'a', playing: true, positionMs: 30_000 })
    p.look({ id: 'a', playing: false, positionMs: 31_000 })
    expect(said).toEqual(['a playing 30000', 'a paused 31000'])
  })

  it('says it stopped when the queue is emptied, once', () => {
    p.look({ id: 'a', playing: true, positionMs: 0 })
    p.look({ id: null, playing: false, positionMs: 0 })
    p.look({ id: null, playing: false, positionMs: 0 })
    expect(said).toEqual(['a playing 0', '- stopped 0'])
  })

  it('says it stopped as the page closes, in a message that may outlive the page, and only when something was said', () => {
    p.look({ id: 'a', playing: true, positionMs: 0 })
    p.look({ id: 'a', playing: false, positionMs: 500 })
    p.leave()
    p.leave()
    expect(said).toEqual(['a playing 0', 'a paused 500', '- stopped 0 last'])
  })

  it('starts over after a reset: nothing has been said, as on a page just opened', () => {
    p.look({ id: 'a', playing: true, positionMs: 0 })
    p.reset()
    // Paused now: to a player that has said nothing this is a queue nobody played.
    p.look({ id: 'a', playing: false, positionMs: 50 })
    p.leave()
    expect(said).toEqual(['a playing 0'])
    p.look({ id: 'a', playing: true, positionMs: 100 })
    expect(said).toEqual(['a playing 0', 'a playing 100'])
  })
})

describe('the player, wired to it', () => {
  const song = (id: string): MusicTrack => ({
    id, title: 'Song ' + id, artist: 'Ann', artistId: 'a1', durationMs: 200_000, container: 'mp3', codec: 'mp3', lossless: false, size: 10, favorite: false, playCount: 0, addedAt: '',
  })
  let posts: { url: string; body: Record<string, unknown>; keepalive: boolean }[]
  const playing = () => posts.filter((p) => p.url === '/v1/music/playing').map((p) => p.body)

  beforeEach(() => {
    posts = []
    FakeAudio.made = []
    FakeAudio.broken = false
    vi.stubGlobal('Audio', FakeAudio)
    vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: { method?: string; body?: string; keepalive?: boolean }) => {
        if (init?.method === 'POST') posts.push({ url, body: JSON.parse(init.body ?? '{}'), keepalive: !!init.keepalive })
        return Promise.resolve(new Response(null, { status: 204 }))
      }),
    )
    localStorage.clear()
    session.set({ token: 't', userId: 'u', userName: 'n', isAdmin: false, profileId: 'p', profileName: 'P', profileHasAvatar: false, profileAvatarKey: '' })
    resetPlayerForTests()
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('tells the server the song that starts, a pause, the next song and the end of the queue', () => {
    player.playTracks([song('a'), song('b')], 0, { shuffle: false })
    expect(playing()).toMatchObject([{ trackId: 'a', state: 'playing', positionMs: 0 }])
    player.toggle()
    expect(playing().at(-1)).toMatchObject({ trackId: 'a', state: 'paused' })
    player.toggle()
    expect(playing().at(-1)).toMatchObject({ trackId: 'a', state: 'playing' })
    player.next()
    expect(playing().at(-1)).toMatchObject({ trackId: 'b', state: 'playing' })
    player.clear()
    expect(playing().at(-1)).toMatchObject({ state: 'stopped' })
    expect(playing().at(-1)).not.toHaveProperty('trackId')
    const n = playing().length
    player.clear()
    expect(playing().length).toBe(n)
    // Each says which player it is and its place among that player's reports: the server
    // takes them in the order they were made, not the order they arrive in (the last
    // report of a closing page came after its "stopped", and the song was back).
    const all = playing() as { player: string; seq: number }[]
    expect(new Set(all.map((r) => r.player)).size).toBe(1)
    expect(all[0].player.length).toBeGreaterThan(8)
    const seqs = all.map((r) => r.seq)
    expect(seqs).toEqual([...seqs].sort((x, y) => x - y))
    expect(new Set(seqs).size).toBe(seqs.length)
  })

  it('says it stopped as the page closes, in a call that outlives the page', () => {
    player.playTracks([song('a')], 0, { shuffle: false })
    window.dispatchEvent(new Event('pagehide'))
    const last = posts.filter((p) => p.url === '/v1/music/playing').at(-1)!
    expect(last.body).toMatchObject({ state: 'stopped' })
    expect(last.body).not.toHaveProperty('trackId')
    expect(last.keepalive).toBe(true)
  })

  it('says nothing when nobody is signed in', () => {
    session.set(null)
    player.playTracks([song('a')], 0, { shuffle: false })
    expect(playing()).toEqual([])
  })
})
