// @vitest-environment jsdom
// A bar that cannot be drawn leaves the page without a bar, and is tried again with the
// next song (it used to stay away for the whole visit). The bar itself is stood in for by
// one that fails on a song named "bad".
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { session } from '../api/session'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const drawn = vi.hoisted(() => ({ times: 0 }))
vi.mock('./MusicBar', async () => {
  const { currentTrack } = await import('./player')
  const { usePlayer } = await import('./usePlayer')
  return {
    MusicBar: () => {
      usePlayer()
      const id = currentTrack()?.id
      if (id === 'bad') throw new Error('this bar cannot be drawn')
      drawn.times++
      return <div className="mbar">bar for {id}</div>
    },
  }
})

import { FakeAudio } from './fakeAudio'
import { MusicBarHost } from './MusicBarHost'
import { player, resetPlayerForTests } from './player'

const song = (id: string): MusicTrack => ({
  id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: 200000, container: 'mp3', codec: 'mp3', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '',
})

let host: HTMLDivElement
let root: Root
const bar = () => document.body.querySelector('.mbar')?.textContent ?? null
const settle = async () => { for (let i = 0; i < 30; i++) await act(async () => { await new Promise((r) => setTimeout(r, 5)) }) }

beforeEach(() => {
  drawn.times = 0
  FakeAudio.made = []
  FakeAudio.broken = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.spyOn(HTMLMediaElement.prototype, 'canPlayType').mockReturnValue('probably')
  vi.spyOn(console, 'error').mockImplementation(() => {}) // React says what the boundary caught
  vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json' } }))))
  localStorage.clear()
  session.set({ token: 't', userId: 'u', userName: 'n', isAdmin: false, profileId: 'p', profileName: 'P', profileHasAvatar: false, profileAvatarKey: '' })
  resetPlayerForTests()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(async () => {
  await act(async () => root.unmount())
  host.remove()
  document.body.className = ''
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('a bar that cannot be drawn', () => {
  it('leaves the page without one, comes back with the next song, and stays through the songs after it', async () => {
    await act(async () => player.playTracks([song('a'), song('bad'), song('c'), song('d')], 0, { shuffle: false }))
    await act(async () =>
      root.render(
        <MemoryRouter>
          <p>page</p>
          <MusicBarHost />
        </MemoryRouter>,
      ),
    )
    await settle()
    expect(bar()).toBe('bar for a')
    await act(async () => player.next())
    await settle()
    expect(bar(), 'on the song it cannot be drawn for').toBeNull()
    expect(document.body.textContent).toContain('page') // the page itself is as it was
    await act(async () => player.next())
    await settle()
    expect(bar(), 'tried again with the next song').toBe('bar for c')
    await act(async () => player.next())
    await settle()
    expect(bar()).toBe('bar for d')
  })
})
