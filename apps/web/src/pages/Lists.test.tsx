// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// My Lists' pictures are asked for at the width their cards are drawn. The grid's columns
// stretch past their least width, and the page asked for a fixed 320 px picture (120 px
// on the phone's Watchlist): a smaller picture stretched over cards drawn 390-420 px wide
// on a desktop window, a bigger one than needed on a phone's two columns.

const api = vi.hoisted(() => ({
  favorites: vi.fn(),
  history: vi.fn(),
  imageUrl: (item: { id: string }, type: string, w?: number) => `/v1/items/${item.id}/images/${type}?w=${w}`,
}))
vi.mock('../api/client', () => ({ api, px: (w: number) => w }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
vi.mock('../components/PhoneChrome', () => ({ TabSearchLink: () => null }))
vi.mock('../components/Cards', () => ({
  Art: ({ url }: { url: string | null }) => <img className="art" src={url ?? ''} alt="" />,
  PosterTile: ({ width }: { width: number }) => <div className="poster-tile" data-w={width} />,
  ThumbTile: ({ width }: { width: number }) => <div className="card thumb-tile" data-w={width} />,
  itemPath: (it: { id: string }) => `/title/${it.id}`,
}))
;(globalThis as { ResizeObserver?: unknown }).ResizeObserver ??= class {
  observe() {}
  disconnect() {}
}

import { clearAsyncCache } from '../hooks/useAsync'
import { Lists } from './Lists'

const film = { id: 'm1', type: 'movie', title: 'A Film', images: { backdrop: 'b' } } as unknown as Item
const episode = { id: 'e1', type: 'episode', title: 'One', seriesTitle: 'Show', images: { thumb: 't' } } as unknown as Item

let host: HTMLDivElement
let root: Root
const settle = () => act(async () => { for (let i = 0; i < 6; i++) await Promise.resolve() })
const box = Element.prototype.getBoundingClientRect

beforeEach(() => {
  clearAsyncCache()
  api.favorites.mockResolvedValue({ items: [film] })
  api.history.mockResolvedValue({ items: [episode] })
  // jsdom lays nothing out: a cell of the grid is drawn 420 px wide, as on a 1920 px window.
  Element.prototype.getBoundingClientRect = function (this: Element) {
    const cell = this.parentElement?.classList.contains('lists__grid') ?? false
    return { width: cell ? 420 : 0, height: 0, top: 0, left: 0, right: 0, bottom: 0, x: 0, y: 0, toJSON: () => ({}) } as DOMRect
  }
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  Element.prototype.getBoundingClientRect = box
})

const open = async (path: string) => {
  await act(async () => { root.render(<MemoryRouter initialEntries={[path]}><Lists /></MemoryRouter>) })
  await settle()
}

describe("My Lists' pictures", () => {
  it('are asked for at the width the Watchlist draws its cards', async () => {
    await open('/lists')
    expect(host.querySelector<HTMLImageElement>('.lists__one img.art')?.getAttribute('src')).toBe('/v1/items/m1/images/backdrop?w=420')
    expect(host.querySelector('.poster-tile')?.getAttribute('data-w')).toBe('420')
  })

  it('and at the width History draws its stills', async () => {
    await open('/lists?tab=history')
    expect(host.querySelector('.thumb-tile')?.getAttribute('data-w')).toBe('420')
  })
})
