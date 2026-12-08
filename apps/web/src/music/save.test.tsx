// @vitest-environment jsdom
// "Download" in the menus: a song as a file, an album or a playlist as one ZIP. The
// browser is sent to the server's address for it; nothing is read into the page.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { SongsMenu } from './Menus'
import { saveFile } from './save'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const song: MusicTrack = {
  id: 't 1',
  title: 'Song',
  artist: 'Ann',
  artistId: 'a1',
  albumId: 'al1',
  album: 'Red',
  durationMs: 1000,
  container: 'mp3',
  codec: 'mp3',
  lossless: false,
  size: 10,
  favorite: false,
  playCount: 0,
  addedAt: '2026-01-01T00:00:00Z',
}

/** Every address the page sent the browser to, to save, in order. */
let saved: { href: string; download: string | null }[]
let host: HTMLDivElement
let root: Root | null
beforeEach(() => {
  saved = []
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
    saved.push({ href: this.getAttribute('href') ?? '', download: this.getAttribute('download') })
  })
  host = document.createElement('div')
  document.body.appendChild(host)
  root = null
})
afterEach(async () => {
  await close()
  host.remove()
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
        <SongsMenu at={{ x: 10, y: 10 } as never} onClose={() => {}} tracks={async () => [song]} {...props} />
      </MemoryRouter>,
    )
  })
}
const item = (name: string) => [...document.querySelectorAll('[role="menuitem"]')].find((b) => b.textContent!.trim() === name) ?? null
const click = (el: Element | null) => act(async () => { el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })) })

describe('saving music as files', () => {
  it('sends the browser to the address, to save and not to open, and leaves nothing in the page', () => {
    saveFile('/v1/music/tracks/x/download')
    expect(saved).toEqual([{ href: '/v1/music/tracks/x/download', download: '' }])
    expect(document.querySelector('a[href="/v1/music/tracks/x/download"]')).toBeNull()
  })

  it("a song's menu saves the song", async () => {
    await open({ single: song })
    await click(item('Download'))
    expect(saved).toEqual([{ href: '/v1/music/tracks/t%201/download', download: '' }])
  })

  it("an album's menu saves the album as one archive, a playlist's the playlist", async () => {
    await open({ from: { kind: 'album', id: 'al 1' } })
    await click(item('Download'))
    await open({ from: { kind: 'playlist', id: 'p1' } })
    await click(item('Download'))
    expect(saved.map((s) => s.href)).toEqual(['/v1/music/albums/al%201/download', '/v1/music/playlists/p1/download'])
  })

  it('an artist, the queue and a loose list of songs are not one thing to save', async () => {
    await open({ from: { kind: 'artist', id: 'a1' } })
    expect(item('Download')).toBeNull()
    await open({})
    expect(item('Download')).toBeNull()
    expect(item('Play next')).not.toBeNull()
  })
})
