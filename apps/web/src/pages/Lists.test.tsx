// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// My Lists' pictures are asked for at the width their cards are drawn (each card measures
// its picture's box: useDrawnWidth). The grid's columns stretch past their least width,
// and the page asked for a fixed 320 px picture (120 px on the phone's Watchlist): a
// smaller picture stretched over cards drawn 390-420 px wide on a desktop window, a bigger
// one than needed on a phone's two columns.

const api = vi.hoisted(() => ({
  favorites: vi.fn(),
  history: vi.fn(),
  imageUrl: (item: { id: string }, type: string, w?: number) => `/v1/items/${item.id}/images/${type}?w=${w}`,
}))
vi.mock('../api/client', () => ({ api }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
vi.mock('../components/PhoneChrome', () => ({ TabSearchLink: () => null }))
vi.mock('../components/Cards', async (actual) => ({ ...(await actual<typeof import('../components/Cards')>()), CardMenu: () => null }))
;(globalThis as { ResizeObserver?: unknown }).ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
}

import { clearAsyncCache } from '../hooks/useAsync'
import { Lists } from './Lists'

const film = { id: 'm1', type: 'movie', title: 'A Film', images: { backdrop: 'b' } } as unknown as Item
const episode = { id: 'e1', type: 'episode', title: 'One', seriesTitle: 'Show', images: { thumb: 't' } } as unknown as Item

let host: HTMLDivElement
let root: Root
const settle = () => act(async () => { for (let i = 0; i < 6; i++) await Promise.resolve() })
const laidOut = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'offsetWidth')!

beforeEach(() => {
  clearAsyncCache()
  api.favorites.mockResolvedValue({ items: [film] })
  api.history.mockResolvedValue({ items: [episode] })
  // jsdom lays nothing out: a card's picture is drawn 420 px wide, as on a 1920 px window.
  Object.defineProperty(HTMLElement.prototype, 'offsetWidth', {
    configurable: true,
    get(this: HTMLElement) {
      return this.classList.contains('card__art') ? 420 : 0
    },
  })
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  Object.defineProperty(HTMLElement.prototype, 'offsetWidth', laidOut)
})

const open = async (path: string) => {
  await act(async () => { root.render(<MemoryRouter initialEntries={[path]}><Lists /></MemoryRouter>) })
  await settle()
}

describe("My Lists' pictures", () => {
  it('are asked for at the width the Watchlist draws its cards', async () => {
    await open('/lists')
    // The server's step at or above 420: 480.
    const shown = [...host.querySelectorAll<HTMLImageElement>('.lists__one img')].map((i) => i.getAttribute('src'))
    expect(shown).toEqual(['/v1/items/m1/images/backdrop?w=480', '/v1/items/m1/images/poster?w=480'])
  })

  it('and at the width History draws its stills', async () => {
    await open('/lists?tab=history')
    expect(host.querySelector<HTMLImageElement>('.lists__grid img')?.getAttribute('src')).toBe('/v1/items/e1/images/thumb?w=480')
  })
})
