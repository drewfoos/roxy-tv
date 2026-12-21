// @vitest-environment jsdom
// "Download" in the menus: a song as a file, an album or a playlist as one ZIP. The
// browser is sent to the server's address for it once the server has said it sends it;
// nothing is read into the page.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { MusicTrack } from '../api/music'
import { SongsMenu } from './Menus'
import { ARCHIVE_GIVE_BACK_MS, saveFile } from './save'
import { toast } from './toast'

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
/** How the server answers the download's own address when the page asks it first; every address asked. */
let answer: (url: string) => { status: number; body?: unknown; type?: string } = () => ({ status: 200 })
let asked: string[]
beforeEach(() => {
  saved = []
  asked = []
  answer = () => ({ status: 200 })
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: { signal?: AbortSignal; method?: string }) => {
      asked.push((init?.method ?? 'GET') + ' ' + url)
      if (url === '/v1/auth/cookie') return { ok: true, status: 204, headers: new Headers(), json: async () => ({}), text: async () => '' }
      const a = answer(url)
      const body = a.body === undefined ? '' : JSON.stringify(a.body)
      return { ok: a.status < 300, status: a.status, headers: new Headers({ 'content-type': a.type ?? 'application/json' }), json: async () => JSON.parse(body), text: async () => body }
    }),
  )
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
  vi.unstubAllGlobals()
  vi.useRealTimers()
  document.querySelectorAll('.mtoast').forEach((t) => t.remove())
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
const settle = () => act(async () => { for (let i = 0; i < 10; i++) await new Promise((r) => setTimeout(r, 0)) })
/** Waits out the moment an archive's check gives back its place (save.ts). */
const archiveWait = () => act(async () => { await new Promise((r) => setTimeout(r, ARCHIVE_GIVE_BACK_MS + 50)) })

describe('saving music as files', () => {
  it('sends the browser to the address, to save and not to open, and leaves nothing in the page', () => {
    saveFile('/v1/music/tracks/x/download')
    expect(saved).toEqual([{ href: '/v1/music/tracks/x/download', download: '' }])
    expect(document.querySelector('a[href="/v1/music/tracks/x/download"]')).toBeNull()
  })

  it("a song's menu saves the song, once the server has said it sends it", async () => {
    await open({ single: song })
    await click(item('Download'))
    await settle()
    expect(asked).toEqual(['GET /v1/music/tracks/t%201/download'])
    expect(saved).toEqual([{ href: '/v1/music/tracks/t%201/download', download: '' }])
    expect(toast.text()).toBe('Downloading the song')
  })

  it("an album's menu saves the album as one archive, a playlist's the playlist", async () => {
    await open({ from: { kind: 'album', id: 'al 1' } })
    await click(item('Download'))
    await settle()
    await archiveWait()
    await open({ from: { kind: 'playlist', id: 'p1' } })
    await click(item('Download'))
    await settle()
    await archiveWait()
    expect(saved.map((s) => s.href)).toEqual(['/v1/music/albums/al%201/download', '/v1/music/playlists/p1/download'])
  })

  // Whatever the server answered, the page said "Downloading the album", and the browser
  // saved a failed download.json; its own list of downloads was the only place that said
  // so, and never why (audit 2026-12-20 WG-7).
  describe('a download the server will not send', () => {
    it('too many at once: nothing is saved, and the page says why', async () => {
      answer = () => ({ status: 429, body: { error: 'too many downloads are under way; try again when one has finished', code: 'downloads_busy' } })
      await open({ from: { kind: 'album', id: 'al1' } })
      await click(item('Download'))
      await settle()
      await archiveWait()
      expect(saved).toEqual([])
      expect(toast.text()).toBe("Couldn't download the album. Too many downloads are under way. Try again when one has finished.")
    })

    it("a failure of the server's: its words and reference", async () => {
      answer = () => ({ status: 500, body: { error: "Something went wrong on the server (reference f00d0007). The server's log says what.", ref: 'f00d0007' } })
      await open({ from: { kind: 'playlist', id: 'p1' } })
      await click(item('Download'))
      await settle()
      expect(saved).toEqual([])
      expect(toast.text()).toBe("Couldn't download the playlist. Roxy had a problem. Try again in a moment. Reference f00d0007.")
    })

    // The table's words for the server's code (docs/api/errors.md), not its own text.
    it('a song whose file is gone says so in the words for its code', async () => {
      answer = () => ({ status: 404, body: { error: 'file missing on disk', code: 'file_gone', ref: 'a1b2c3d4' } })
      await open({ single: song })
      await click(item('Download'))
      await settle()
      expect(saved).toEqual([])
      expect(toast.text()).toBe("Couldn't download the song. This song is no longer on the server.")
    })

    it('a refused media pass is asked for anew once, and then it is saved', async () => {
      let tries = 0
      answer = () => (++tries === 1 ? { status: 401, body: { error: 'Not signed in.', code: 'unauthorized' } } : { status: 200 })
      await open({ single: song })
      await click(item('Download'))
      await settle()
      expect(asked).toEqual(['GET /v1/music/tracks/t%201/download', 'POST /v1/auth/cookie', 'GET /v1/music/tracks/t%201/download'])
      expect(saved.map((s) => s.href)).toEqual(['/v1/music/tracks/t%201/download'])
    })

    it('the song gone, and the server away', async () => {
      answer = () => ({ status: 404, body: { error: 'track not found' } })
      await open({ single: song })
      await click(item('Download'))
      await settle()
      expect(toast.text()).toBe("Couldn't download the song. That song isn't in the library any more.")
      answer = () => ({ status: 502, type: 'text/html', body: 'Bad Gateway' })
      await click(item('Download'))
      await settle()
      expect(toast.text()).toBe("Couldn't download the song. Can't reach your Roxy server. Try again when it's back.")
      expect(saved).toEqual([])
    })
  })

  it('an artist, the queue and a loose list of songs are not one thing to save', async () => {
    await open({ from: { kind: 'artist', id: 'a1' } })
    expect(item('Download')).toBeNull()
    await open({})
    expect(item('Download')).toBeNull()
    expect(item('Play next')).not.toBeNull()
  })
})
