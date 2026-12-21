// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { HomeRow, Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// "Remove from Continue Watching" on a card: the server is told, the card stays (faded)
// until it says yes, then goes, and Home is read again. Refused, the card is as it was and
// a note says so: it used to go at the press and come back without a word (audit
// 2026-12-20 WG-1).

const api = vi.hoisted(() => ({ home: vi.fn(), item: vi.fn(), next: vi.fn(), removeFromContinue: vi.fn() }))
vi.mock('../api/client', () => ({ api }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
vi.mock('../components/Hero', () => ({ Hero: () => null }))
vi.mock('../components/Cards', () => ({
  ContinueTile: ({ item, onRemove, leaving }: { item: Item; onRemove?: () => void; leaving?: boolean }) => (
    <button className="ctile" onClick={onRemove} data-leaving={leaving ? 'yes' : undefined}>
      {item.id}
    </button>
  ),
  ThumbTile: () => null,
  TitleCard: () => null,
  Row: ({ children }: { children: React.ReactNode }) => <div className="row">{children}</div>,
}))

import { clearAsyncCache } from '../hooks/useAsync'
import { toast } from '../music/toast'
import { Home } from './Home'

const ep = (id: string, seriesId: string): Item => ({ id, type: 'episode', title: id, seriesId }) as Item
const rows = (cont: Item[]): { rows: HomeRow[] } => ({ rows: [{ key: 'continue', title: 'Continue', items: cont }] as HomeRow[] })

let host: HTMLDivElement
let root: Root
const settle = () => act(async () => { for (let i = 0; i < 8; i++) await Promise.resolve() })
const cards = () => Array.from(host.querySelectorAll('.ctile')).map((b) => b.textContent)
const leaving = () => Array.from(host.querySelectorAll('.ctile[data-leaving]')).map((b) => b.textContent)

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
    // Not gone before the server has said so: there, faded.
    expect(cards()).toEqual(['a3', 'b2'])
    expect(leaving()).toEqual(['a3'])
    expect(api.removeFromContinue).toHaveBeenCalledWith('a3')
    await act(async () => { (host.querySelectorAll('.ctile')[0] as HTMLButtonElement).click() })
    expect(api.removeFromContinue, 'asked once').toHaveBeenCalledTimes(1)

    served = [ep('b2', 'b')]
    await act(async () => { told!() })
    await settle()
    expect(api.home).toHaveBeenCalledTimes(2)
    expect(cards()).toEqual(['b2'])
  })

  it('leaves the card as it was when the server refuses, and says so', async () => {
    api.home.mockImplementation(async () => rows([ep('a3', 'a')]))
    api.removeFromContinue.mockImplementation(async () => {
      throw Object.assign(new Error("Something went wrong on the server (reference cw500). The server's log says what."), { status: 500 })
    })
    await act(async () => { root.render(<MemoryRouter><Home /></MemoryRouter>) })
    await settle()
    await act(async () => { (host.querySelector('.ctile') as HTMLButtonElement).click() })
    await settle()
    expect(cards()).toEqual(['a3'])
    expect(leaving()).toEqual([])
    expect(toast.text()).toBe("\"a3\" wasn't removed from Continue Watching. Something went wrong on the server (reference cw500). The server's log says what.")
    document.querySelectorAll('.mtoast').forEach((t) => t.remove())
  })
})
