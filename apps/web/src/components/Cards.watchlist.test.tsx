// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({ item: vi.fn(), setFavorite: vi.fn(), setPlayed: vi.fn() }))
vi.mock('../api/client', () => ({ api }))

import { CardMenu, SaveButton } from './Cards'
import { toast } from '../music/toast'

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

// The Watchlist and watched, pressed and not taken by the server (audit 2026-12-20 WG-1):
// they showed done at the press and quietly undid themselves when refused, or after two
// minutes of no answer. Now nothing shows done until the server has said yes, the press
// shows it is under way meanwhile, and a refusal is said, with the server's reference.
describe('a change the server does not take', () => {
  const refused = () => Object.assign(new Error("Something went wrong on the server (reference eeee0001). The server's log says what."), { status: 500 })
  const held = () => {
    let answer: (ok: boolean) => void = () => undefined
    const p = new Promise<object>((done, no) => (answer = (ok) => (ok ? done({}) : no(refused()))))
    return { p, answer: (ok: boolean) => answer(ok) }
  }
  const dots = () => host.querySelector('button[aria-label="More"]') as HTMLButtonElement
  afterEach(() => document.querySelectorAll('.mtoast').forEach((t) => t.remove()))

  it('Mark as watched: under way until the server says yes, and only then watched', async () => {
    const call = held()
    api.setPlayed.mockReset().mockReturnValue(call.p)
    const changed: boolean[] = []
    const ep = { id: 'e1', type: 'episode', title: 'Pilot', seriesId: 'show', userData: data } as Item
    await act(async () => { root.render(<MemoryRouter><CardMenu item={ep} played={false} onPlayedChange={(v) => changed.push(v)} /></MemoryRouter>) })
    await act(async () => { dots().click() })
    await press('Mark as watched')
    expect(changed, 'not watched before the server has it').toEqual([])
    expect(dots().getAttribute('aria-busy')).toBe('true')
    await act(async () => { dots().click() })
    expect(entries()).toContain('Marking as watched…')
    await act(async () => { call.answer(true); await call.p })
    expect(changed).toEqual([true])
    expect(dots().getAttribute('aria-busy')).toBeNull()
  })

  it('Mark as watched refused: nothing changes, and it says so', async () => {
    api.setPlayed.mockReset().mockRejectedValue(refused())
    const changed: boolean[] = []
    const ep = { id: 'e1', type: 'episode', title: 'Pilot', seriesId: 'show', userData: data } as Item
    await act(async () => { root.render(<MemoryRouter><CardMenu item={ep} played={false} onPlayedChange={(v) => changed.push(v)} /></MemoryRouter>) })
    await act(async () => { dots().click() })
    await press('Mark as watched')
    await act(async () => { await Promise.resolve() })
    expect(changed).toEqual([])
    expect(toast.text()).toBe("\"Pilot\" wasn't marked as watched. Something went wrong on the server (reference eeee0001). The server's log says what.")
    await act(async () => { dots().click() })
    expect(entries()).toContain('Mark as watched')
  })

  it("the card menu's Watchlist refused: still not on it, and it says so", async () => {
    api.setFavorite.mockReset().mockRejectedValue(refused())
    await open({ id: 'm1', type: 'movie', title: 'Film', userData: data } as Item)
    await press('Add to Watchlist')
    await act(async () => { await Promise.resolve() })
    expect(toast.text()).toContain("\"Film\" wasn't added to your Watchlist")
    await act(async () => { dots().click() })
    expect(entries()).toContain('Add to Watchlist')
  })

  it('the Watchlist button: under way, then saved; refused, back and said', async () => {
    const call = held()
    api.setFavorite.mockReset().mockReturnValueOnce(call.p).mockRejectedValueOnce(refused())
    const film = { id: 'm1', type: 'movie', title: 'Film', userData: data } as Item
    await act(async () => { root.render(<MemoryRouter><SaveButton item={film} /></MemoryRouter>) })
    const button = () => host.querySelector('.save-btn') as HTMLButtonElement
    await act(async () => { button().click() })
    expect(button().getAttribute('aria-label')).toBe('Adding to Watchlist…')
    expect(button().getAttribute('aria-busy')).toBe('true')
    await act(async () => { call.answer(true); await call.p })
    expect(button().getAttribute('aria-label')).toBe('Remove from Watchlist')
    await act(async () => { button().click() })
    await act(async () => { await Promise.resolve() })
    expect(button().getAttribute('aria-label')).toBe('Remove from Watchlist')
    expect(toast.text()).toContain("\"Film\" wasn't taken off your Watchlist. Something went wrong on the server (reference eeee0001).")
  })
})
