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
  api.item.mockImplementation(async (id: string) => ({ id, type: 'series', title: id }))
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

const episode = { id: 'e2', type: 'episode', title: 'E2', seriesId: 'show', userData: { positionMs: 0, played: false, isFavorite: false } } as Item
const entries = () => Array.from(document.body.querySelectorAll('.menu button, .menu a')).map((b) => b.textContent?.trim())

describe('the card menu on Continue Watching', () => {
  it('offers Remove from Continue Watching only where the card says so', async () => {
    const onRemove = vi.fn()
    await act(async () => { root.render(<MemoryRouter><CardMenu item={episode} onRemoveFromContinue={onRemove} /></MemoryRouter>) })
    await act(async () => { (host.querySelector('button[aria-label="More"]') as HTMLButtonElement).click() })
    expect(entries()).toContain('Remove from Continue Watching')
    const remove = Array.from(document.body.querySelectorAll('.menu button')).find((b) => b.textContent?.includes('Remove from Continue')) as HTMLButtonElement
    await act(async () => { remove.click() })
    expect(onRemove).toHaveBeenCalledTimes(1)
    expect(document.body.querySelector('.menu')).toBeNull()

    await act(async () => { root.render(<MemoryRouter><CardMenu item={episode} /></MemoryRouter>) })
    await act(async () => { (host.querySelector('button[aria-label="More"]') as HTMLButtonElement).click() })
    expect(entries()).not.toContain('Remove from Continue Watching')
  })
})
