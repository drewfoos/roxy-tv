// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item, SearchResponse } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// The search from the top bar (/browse?q=): the server's answer, in its order, with why a
// title was found and how the words were read; until it is there, and where it cannot be
// had, the titles that have the words.

const api = vi.hoisted(() => ({
  allItems: vi.fn(),
  search: vi.fn(),
  imageUrl: () => null,
}))
vi.mock('../api/client', () => ({ api }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
vi.mock('../components/PhoneChrome', () => ({ TabSearchLink: () => null }))
vi.mock('../components/Cards', () => ({
  TitleCard: ({ item, sub }: { item: Item; sub?: string }) => (
    <div className="t-title">
      {item.title}|{sub}
    </div>
  ),
  ThumbTile: ({ item }: { item: Item }) => <div className="t-episode">{item.title}</div>,
}))

import { clearAsyncCache } from '../hooks/useAsync'
import { Browse } from './Browse'

const show = (id: string, title: string, year: number) => ({ id, type: 'series', title, year, genres: [] }) as unknown as Item
const diaries = show('apo', 'The Apothecary Diaries', 2023)
const jujutsu = show('jjk', 'Jujutsu Kaisen', 2020)
const episode = { id: 'e1', type: 'episode', title: 'Caravan', seriesTitle: 'The Apothecary Diaries' } as unknown as Item

let host: HTMLDivElement
let root: Root
const settle = () =>
  act(async () => {
    for (let i = 0; i < 8; i++) await Promise.resolve()
  })
const texts = (sel: string) => Array.from(host.querySelectorAll(sel)).map((e) => e.textContent)
const open = async (q: string) => {
  await act(async () => {
    root.render(
      <MemoryRouter key={q} initialEntries={['/browse?q=' + encodeURIComponent(q)]}>
        <Browse />
      </MemoryRouter>,
    )
  })
  await settle()
}

beforeEach(() => {
  clearAsyncCache()
  api.allItems.mockReset().mockResolvedValue({ items: [jujutsu, diaries] })
  api.search.mockReset()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

describe('the search from the top bar', () => {
  it('shows what the server found, in its order, why, and how the words were read', async () => {
    api.search.mockResolvedValue({ titles: [diaries, jujutsu], episodes: [episode], why: { jjk: { by: 'otherName', text: 'Sorcery Fight' } }, corrected: 'apothecary' } satisfies SearchResponse)
    await open('apothacary')
    expect(api.search).toHaveBeenCalledWith('apothacary')
    expect(texts('.t-title')).toEqual(['The Apothecary Diaries|2023  ·  Series', 'Jujutsu Kaisen|Also called Sorcery Fight'])
    expect(texts('.t-episode')).toEqual(['Caravan'])
    expect(texts('.browse__head span')).toEqual(['2 titles · 1 episode'])
    expect(texts('.readas')).toEqual(['Showing results for apothecary'])
  })

  it('names the character or the person a title was found by', async () => {
    api.search.mockResolvedValue({ titles: [diaries], episodes: [], why: { apo: { by: 'character', text: 'Jinshi' } }, corrected: '' })
    await open('jinshi')
    expect(texts('.t-title')).toEqual(['The Apothecary Diaries|With Jinshi'])
    expect(texts('.browse__head span')).toEqual(['1 title'])
    expect(host.querySelector('.readas')).toBeNull()
  })

  it('shows episodes alone where only they fit', async () => {
    api.search.mockResolvedValue({ titles: [], episodes: [episode], why: {}, corrected: '' })
    await open('caravan')
    expect(texts('.t-episode')).toEqual(['Caravan'])
    expect(texts('.browse__head span')).toEqual(['1 episode'])
    expect(host.querySelector('.empty')).toBeNull()
  })

  it('shows the titles that have the words, in any order, until the server answers', async () => {
    let answer = (_: SearchResponse) => {}
    api.search.mockReturnValue(new Promise((r) => (answer = r)))
    await open('diaries apothecary')
    expect(texts('.t-title')).toEqual(['The Apothecary Diaries|2023  ·  Series'])
    // And where none has them, nothing is said yet.
    await open('kusuriya')
    expect(host.querySelector('.empty')).toBeNull()
    expect(texts('.browse__head span')).toEqual([])
    await act(async () => answer({ titles: [diaries], episodes: [], why: {}, corrected: '' }))
    await settle()
    expect(texts('.t-title')).toEqual(['The Apothecary Diaries|2023  ·  Series'])
  })

  it.each([
    ['a server without this search', () => api.search.mockResolvedValue(null)],
    ['a server that cannot answer', () => api.search.mockRejectedValue(new Error('no'))],
  ])('stays with the titles that have the words: %s', async (_what, set) => {
    set()
    await open('kaisen')
    expect(texts('.t-title')).toEqual(['Jujutsu Kaisen|2020  ·  Series'])
    await open('nothing of the kind')
    expect(texts('.t-title')).toEqual([])
    expect(host.querySelector('.empty')!.textContent).toContain('Nothing in the library for "nothing of the kind".')
  })

  it('leads on to Discover with the same words when the library has nothing', async () => {
    api.search.mockResolvedValue({ titles: [], episodes: [], why: {}, corrected: '' })
    await open('breaking bad')
    expect(host.querySelector('.empty a')!.getAttribute('href')).toBe('/discover?q=breaking%20bad')
  })
})
