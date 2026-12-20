// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({ item: vi.fn(), setFavorite: vi.fn(), setPlayed: vi.fn() }))
vi.mock('../api/client', () => ({ api }))

import { CardMenu } from './Cards'

let host: HTMLDivElement
let root: Root

beforeEach(() => {
  api.item.mockImplementation(async (id: string) => ({ id, type: 'series', title: id, userData: { isFavorite: false } }))
  api.setFavorite.mockReset().mockResolvedValue({})
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

const data = { positionMs: 0, played: false, isFavorite: false }
const entries = () => Array.from(document.body.querySelectorAll('.menu button, .menu a')).map((b) => b.textContent?.trim())
const open = async (item: Item) => {
  await act(async () => { root.render(<MemoryRouter><CardMenu item={item} /></MemoryRouter>) })
  await act(async () => { (host.querySelector('button[aria-label="More"]') as HTMLButtonElement).click() })
}
const press = async (words: string) => {
  const b = Array.from(document.body.querySelectorAll('.menu button')).find((x) => x.textContent?.includes(words)) as HTMLButtonElement
  await act(async () => { b.click() })
}

// The Watchlist holds shows and films, and the server refuses a favourite on anything
// else (not_a_title): an episode's menu saves its show, and a card with no title to save
// does not offer it. An episode without its show used to save the episode itself, a
// favourite no page shows or can take back.
describe('the card menu and the Watchlist', () => {
  it("saves an episode's show", async () => {
    await open({ id: 'e1', type: 'episode', title: 'E1', seriesId: 'show', userData: data } as Item)
    await press('Add to Watchlist')
    expect(api.setFavorite).toHaveBeenCalledWith('show', true)
  })
  it('saves a film itself', async () => {
    await open({ id: 'm1', type: 'movie', title: 'Film', userData: data } as Item)
    await press('Add to Watchlist')
    expect(api.setFavorite).toHaveBeenCalledWith('m1', true)
  })
  it('offers nothing to save for an episode without its show, or an extra', async () => {
    for (const item of [
      { id: 'e2', type: 'episode', title: 'E2', userData: data },
      { id: 'x1', type: 'extra', title: 'Trailer', userData: data },
    ] as Item[]) {
      await open(item)
      expect(entries()).toContain('Watch now')
      expect(entries().some((e) => e?.includes('Watchlist'))).toBe(false)
      await act(async () => { root.render(<></>) })
    }
    expect(api.setFavorite).not.toHaveBeenCalled()
  })
})
