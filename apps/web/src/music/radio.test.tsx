// @vitest-environment jsdom
// "Start radio" in the menus: the server is asked for songs that go with a song, an
// artist or an album, and they are played from the first.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'
import { FakeAudio } from './fakeAudio'
import { SongsMenu } from './Menus'
import { currentTrack, player, resetPlayerForTests } from './player'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const song = (id: string): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'Ann', artistId: 'a1', albumId: 'al1', album: 'Red', durationMs: 1000,
  container: 'mp3', codec: 'mp3', lossless: false, size: 10, favorite: false, playCount: 0, addedAt: '2026-01-01T00:00:00Z',
})

/** What the stand-in server was asked for, and what it answers a radio with (null: it fails). */
let asked: string[]
let answer: MusicTrack[] | null
let host: HTMLDivElement
let root: Root | null

beforeEach(() => {
  asked = []
  answer = [song('r1'), song('r2'), song('r3')]
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      asked.push(url)
      if (url.startsWith('/v1/music/radio') && answer === null) return Promise.resolve(new Response('{"error":"no"}', { status: 500, headers: { 'Content-Type': 'application/json' } }))
      const body = url.startsWith('/v1/music/radio') ? { tracks: answer, seed: 7 } : {}
      return Promise.resolve(new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } }))
    }),
  )
  localStorage.clear()
  session.set({ token: 't', userId: 'u', userName: 'n', isAdmin: false, profileId: 'p', profileName: 'P', profileHasAvatar: false, profileAvatarKey: '' })
  resetPlayerForTests()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = null
})
afterEach(async () => {
  await close()
  host.remove()
  document.querySelectorAll('.mtoast').forEach((t) => t.remove())
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

async function close() {
  if (root) await act(async () => root!.unmount())
  root = null
}
async function open(props: Partial<Parameters<typeof SongsMenu>[0]>) {
  await close()
  root = createRoot(host)
  await act(async () => {
    root!.render(
      <MemoryRouter>
        <SongsMenu at={{ x: 10, y: 10 } as never} onClose={() => {}} tracks={async () => [song('own')]} {...props} />
      </MemoryRouter>,
    )
  })
}
const item = (name: string) => [...document.querySelectorAll('[role="menuitem"]')].find((b) => b.textContent!.trim() === name) ?? null
const press = async (el: Element | null) => {
  await act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })
  for (let i = 0; i < 5; i++) await act(async () => { await new Promise((r) => setTimeout(r, 0)) })
}
const radios = () => asked.filter((u) => u.startsWith('/v1/music/radio')).map((u) => Object.fromEntries(new URLSearchParams(u.split('?')[1] ?? '')))
const queue = () => player.get().queue.tracks.map((t) => t.id)
const said = () => document.querySelector('.mtoast')?.textContent ?? ''

describe('a radio from a menu', () => {
  it("a song's menu starts a radio from that song and plays it from the first", async () => {
    // Something else is playing: the radio takes its place, as Play does (it is not added after it).
    player.playTracks([song('before-1'), song('before-2')], 1, { shuffle: true })
    await open({ single: song('s 1') })
    await press(item('Start radio'))
    expect(radios()).toEqual([{ track: 's 1', limit: '50' }])
    expect(queue()).toEqual(['r1', 'r2', 'r3'])
    expect(currentTrack()!.id).toBe('r1')
    expect(player.get().shuffle).toBe(false)
    // A radio is not the album or the artist itself: no tile lights up as "the one playing".
    expect(player.get().from ?? null).toBeNull()
    expect(said()).toBe('Radio started: 3 songs')
  })

  it("an album's menu and an artist's start one from the album and the artist", async () => {
    await open({ from: { kind: 'album', id: 'al1' } })
    await press(item('Start radio'))
    await open({ from: { kind: 'artist', id: 'a1' } })
    await press(item('Start radio'))
    expect(radios()).toEqual([{ album: 'al1', limit: '50' }, { artist: 'a1', limit: '50' }])
  })

  it('a playlist, the queue and a loose list of songs are nothing a radio is made from', async () => {
    await open({ from: { kind: 'playlist', id: 'p1' } })
    expect(item('Start radio')).toBeNull()
    await open({})
    expect(item('Start radio')).toBeNull()
    expect(item('Add to queue')).not.toBeNull()
  })

  it('leaves what is playing alone when the radio cannot be made, and says so', async () => {
    player.playTracks([song('mine')], 0)
    answer = null
    await open({ single: song('s1') })
    await press(item('Start radio'))
    expect(queue()).toEqual(['mine'])
    expect(said()).toBe('The radio could not be made')
  })

  it('leaves what is playing alone when the radio comes empty', async () => {
    player.playTracks([song('mine')], 0)
    answer = []
    await open({ single: song('s1') })
    await press(item('Start radio'))
    expect(queue()).toEqual(['mine'])
    expect(said()).toBe('')
  })
})
