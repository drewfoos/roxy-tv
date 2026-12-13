// @vitest-environment jsdom
// What an audit of the player found (2026-12-13): the player as a page really loads it
// (the other tests' reset sets what a page does not), at the first change of a setting.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }

beforeEach(() => {
  vi.resetModules()
  localStorage.clear()
})
afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('first change of a setting on a page just loaded', () => {
  it('leaves the song made ready to follow alone when the visualizer style changes', async () => {
    const { FakeAudio } = await import('./fakeAudio')
    FakeAudio.made = []
    vi.stubGlobal('Audio', FakeAudio)
    vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve({ ok: true, status: 200, headers: { get: () => 'application/json' }, text: async () => '{"playCount":1}' })))
    const { session } = await import('../api/session')
    session.set(S)
    const { musicPrefs } = await import('./prefs')
    const { player } = await import('./player') // module state as a page has it
    const song = (id: string) => ({ id, title: id, artist: 'A', artistId: 'a', durationMs: 200000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '' })
    player.playTracks([song('a'), song('b'), song('c')], 0, { shuffle: false })
    const at = (id: string) => FakeAudio.made.find((a: { src: string }) => a.src.endsWith(`/${id}/stream`))!
    at('a').playTo(195, 200)
    expect(at('b')).toBeTruthy()
    const loads = at('b').loads
    // The first change of any setting since the page was read.
    musicPrefs.set({ visualizer: 'wave' })
    const after1 = at('b').loads
    expect(after1).toBe(loads)
  })
})
