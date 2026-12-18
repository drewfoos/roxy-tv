// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { HomeRow, Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// "Remove from Continue Watching" on a card: the card goes at once, the server is told,
// and Home is read again. Refused, the card comes back.

const api = vi.hoisted(() => ({ home: vi.fn(), item: vi.fn(), next: vi.fn(), removeFromContinue: vi.fn() }))
vi.mock('../api/client', () => ({ api }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
vi.mock('../components/Hero', () => ({ Hero: () => null }))
vi.mock('../components/Cards', () => ({
  ContinueTile: ({ item, onRemove }: { item: Item; onRemove?: () => void }) => (
    <button className="ctile" onClick={onRemove}>
      {item.id}
    </button>
  ),
  ThumbTile: () => null,
  TitleCard: () => null,
  Row: ({ children }: { children: React.ReactNode }) => <div className="row">{children}</div>,
}))

import { clearAsyncCache } from '../hooks/useAsync'
import { Home } from './Home'

const ep = (id: string, seriesId: string): Item => ({ id, type: 'episode', title: id, seriesId }) as Item
const rows = (cont: Item[]): { rows: HomeRow[] } => ({ rows: [{ key: 'continue', title: 'Continue', items: cont }] as HomeRow[] })

let host: HTMLDivElement
let root: Root
const settle = () => act(async () => { for (let i = 0; i < 8; i++) await Promise.resolve() })
const cards = () => Array.from(host.querySelectorAll('.ctile')).map((b) => b.textContent)

beforeEach(() => {
  clearAsyncCache()
  for (const f of Object.values(api)) f.mockReset()
  api.item.mockImplementation(async (id: string) => ({ id, type: 'series', title: id }))
  api.next.mockImplementation(async () => null)
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

describe('Remove from Continue Watching', () => {
  it('takes the card away, tells the server and reads Home again', async () => {
    let served = [ep('a3', 'a'), ep('b2', 'b')]
    api.home.mockImplementation(async () => rows(served))
    let told: (() => void) | undefined
    api.removeFromContinue.mockImplementation(() => new Promise<void>((done) => { told = done }))
    await act(async () => { root.render(<MemoryRouter><Home /></MemoryRouter>) })
    await settle()
    expect(cards()).toEqual(['a3', 'b2'])

    await act(async () => { (host.querySelectorAll('.ctile')[0] as HTMLButtonElement).click() })
    expect(cards()).toEqual(['b2'])
    expect(api.removeFromContinue).toHaveBeenCalledWith('a3')

    served = [ep('b2', 'b')]
    await act(async () => { told!() })
    await settle()
    expect(api.home).toHaveBeenCalledTimes(2)
    expect(cards()).toEqual(['b2'])
  })

  it('puts the card back when the server refuses', async () => {
    api.home.mockImplementation(async () => rows([ep('a3', 'a')]))
    api.removeFromContinue.mockImplementation(async () => { throw new Error('no') })
    await act(async () => { root.render(<MemoryRouter><Home /></MemoryRouter>) })
    await settle()
    await act(async () => { (host.querySelector('.ctile') as HTMLButtonElement).click() })
    await settle()
    expect(cards()).toEqual(['a3'])
  })
})
