// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { music } from '../api/music'
import { clearAsyncCache, useAsync } from '../hooks/useAsync'
import { readAhead, readTab, useAhead } from './ahead'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

let root: Root
let box: HTMLElement
beforeEach(() => {
  vi.useFakeTimers()
  clearAsyncCache()
  box = document.body.appendChild(document.createElement('div'))
  root = createRoot(box)
})
afterEach(() => {
  act(() => root.unmount())
  box.remove()
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
const album = { album: { id: 'a1', title: 'One' }, tracks: [] } as never
const Tile = () => <div className="tile" {...useAhead({ kind: 'album', id: 'a1' })} />
const drawn: (string | null)[] = []
function AlbumPage() {
  const p = useAsync('music-album:a1', () => music.album('a1') as Promise<unknown>)
  drawn.push(p.data ? 'here' : null)
  return null
}
const point = (name: string) => act(async () => box.querySelector('.tile')!.dispatchEvent(new PointerEvent(name, { bubbles: true })))

describe('a tile that opens a page', () => {
  it('has the page read while the pointer rests on it: the page opens with it', async () => {
    const asked = vi.spyOn(music, 'album').mockResolvedValue(album)
    await act(async () => root.render(<Tile />))
    await point('pointerover')
    expect(asked).not.toHaveBeenCalled()
    await act(async () => vi.advanceTimersByTimeAsync(80))
    expect(asked).toHaveBeenCalledTimes(1)
    drawn.length = 0
    await act(async () => root.render(<AlbumPage />))
    expect(drawn[0]).toBe('here')
  })

  it('asks for nothing when the pointer only passes over', async () => {
    const asked = vi.spyOn(music, 'album').mockResolvedValue(album)
    await act(async () => root.render(<Tile />))
    await point('pointerover')
    await act(async () => vi.advanceTimersByTimeAsync(30))
    await point('pointerout')
    await act(async () => vi.advanceTimersByTimeAsync(500))
    expect(asked).not.toHaveBeenCalled()
  })

  it('shares its answer with a page opened before it came, and a failure is not kept', async () => {
    let answer: (v: never) => void = () => {}
    const asked = vi.spyOn(music, 'album').mockImplementation(() => new Promise((res) => (answer = res)))
    await act(async () => root.render(<Tile />))
    await point('pointerdown')
    await act(async () => root.render(<AlbumPage />))
    expect(asked).toHaveBeenCalledTimes(1)
    await act(async () => answer(album))
    expect(drawn.at(-1)).toBe('here')

    clearAsyncCache()
    asked.mockReset().mockRejectedValueOnce(new Error('away')).mockResolvedValue(album)
    await act(async () => root.render(<Tile />))
    await point('pointerdown')
    await act(async () => root.render(<AlbumPage />))
    expect(drawn.at(-1)).toBe('here')
  })
})

describe('the other tabs', () => {
  const spies = () => [vi.spyOn(music, 'allTracks').mockResolvedValue([]), vi.spyOn(music, 'allArtists').mockResolvedValue([])]
  it('are read once the page has been quiet, each once', async () => {
    const [tracks, artists] = spies()
    readAhead(['home', 'songs', 'artists'])
    await vi.advanceTimersByTimeAsync(1000)
    expect(tracks).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1000)
    expect(tracks).toHaveBeenCalledTimes(1)
    expect(artists).toHaveBeenCalledTimes(1)
    readTab('songs')
    expect(tracks).toHaveBeenCalledTimes(1)
  })

  it('are left alone when the page is gone, and on a line that is to be spared', async () => {
    const [tracks] = spies()
    readAhead(['songs'])()
    vi.stubGlobal('navigator', { connection: { saveData: true } })
    readAhead(['songs'])
    vi.stubGlobal('navigator', { connection: { effectiveType: '3g' } })
    readAhead(['songs'])
    await vi.advanceTimersByTimeAsync(5000)
    expect(tracks).not.toHaveBeenCalled()
  })
})
