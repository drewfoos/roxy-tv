// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item, TitlePageAnswer } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({
  titlePage: vi.fn(),
  item: vi.fn(),
  items: vi.fn(),
  allItems: vi.fn(),
  similar: vi.fn(),
  itemDetails: vi.fn(),
  setPlayed: vi.fn(),
  setFavorite: vi.fn(),
  imageUrl: vi.fn((): string | null => null),
}))
vi.mock('../api/client', () => ({ api, px: (n: number) => n, ApiError: class extends Error {} }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))

import { clearAsyncCache } from '../hooks/useAsync'
import { Movie } from './Movie'
import { Series } from './Series'

;(globalThis as { ResizeObserver?: unknown }).ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
}

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.resetAllMocks()
  localStorage.clear()
  clearAsyncCache()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

const settle = async () => {
  for (let i = 0; i < 5; i++) await act(async () => {})
}
const open = async (path: string) => {
  await act(async () => {
    root.render(
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/series/:id" element={<Series />} />
          <Route path="/movie/:id" element={<Movie />} />
          <Route path="/watch/:id" element={<p className="player" />} />
        </Routes>
      </MemoryRouter>,
    )
  })
  await settle()
}
const later = <T,>() => {
  let answer!: (v: T) => void
  let refuse!: (e: unknown) => void
  const promise = new Promise<T>((yes, no) => ((answer = yes), (refuse = no)))
  return { promise, answer: async (v: T) => { answer(v); await settle() }, refuse: async (e: unknown) => { refuse(e); await settle() } }
}
const press = async (el: Element | null | undefined) => {
  await act(async () => (el as HTMLElement).click())
  await settle()
}
const text = (sel: string) => host.querySelector(sel)?.textContent?.trim()
const all = (sel: string) => [...host.querySelectorAll(sel)].map((e) => e.textContent?.trim())

const film = (over: Partial<Item> = {}): Item => ({ id: 'm', type: 'movie', title: 'A film', year: 2016, overview: 'What happens.', runtimeMs: 7_800_000, availability: 'available', hasMedia: true, ...over }) as Item
const details = { item: {}, tmdb: { cast: [{ name: 'Lead One' }, { name: 'Lead Two' }], keywords: ['friendship'] }, directors: ['Dee Rector'] }
const filmPage = (over: Partial<TitlePageAnswer> = {}, it: Partial<Item> = {}) => ({ item: film(it), partOf: [], related: [], extras: [], similar: [], details, ...over }) as unknown as TitlePageAnswer

describe("a film's page", () => {
  it('asks one question, and says who is in it from the answer', async () => {
    api.titlePage.mockResolvedValue(filmPage({ partOf: [{ id: 's', type: 'series', title: 'Its series' } as Item], similar: [{ type: 'movie', tmdbId: 1, title: 'Alike' }] as never }))
    await open('/movie/m')
    expect(api.titlePage).toHaveBeenCalledTimes(1)
    for (const other of [api.item, api.items, api.similar, api.itemDetails]) expect(other).not.toHaveBeenCalled()
    expect(text('.title__credits')).toContain('Starring: Lead One, Lead Two')
    expect(text('.title__credits')).toContain('Director: Dee Rector')
    expect(text('.title__credits')).toContain('Part of: Its series')
    expect(host.querySelector('.title__partof a')?.getAttribute('href')).toBe('/series/s')
    expect(text('.about')).toContain('friendship')
    expect(host.querySelectorAll('.alike .dcard')).toHaveLength(1)
  })

  it.each([
    ['Play', {}],
    ['Resume', { userData: { positionMs: 60_000, played: false } }],
    ['Watch again', { userData: { positionMs: 0, played: true } }],
    ['Not out yet', { availability: 'unaired', hasMedia: false }],
  ])('says %s', async (words, it) => {
    api.titlePage.mockResolvedValue(filmPage({}, it as Partial<Item>))
    await open('/movie/m')
    expect(text('.title__actions .btn')).toBe(words)
    expect(host.querySelector('.title__left') != null).toBe(words === 'Resume')
  })

  it('asks apart for what the server had not at hand, with lines in its place, and shows it', async () => {
    const [similar, about] = [later<{ items: unknown[] }>(), later<unknown>()]
    api.titlePage.mockResolvedValue(filmPage({ similar: null, details: null }))
    api.similar.mockReturnValue(similar.promise)
    api.itemDetails.mockReturnValue(about.promise)
    await open('/movie/m')
    expect(host.querySelector('.title__credits [data-pending]')).toBeTruthy()
    expect(host.querySelector('.alike .bone')).toBeTruthy()
    await about.answer(details)
    await similar.answer({ items: [{ type: 'movie', tmdbId: 1, title: 'Alike' }] })
    expect(host.querySelector('[data-pending], .alike .bone')).toBeNull()
    expect(text('.title__credits')).toContain('Dee Rector')
    expect(all('.alike .card__name')).toEqual(['Alike'])
  })

  it('never waits for good: a failed look says so and can be asked again, failed details leave their lines', async () => {
    api.titlePage.mockResolvedValue(filmPage({ similar: null, details: null }, { studio: 'A studio' }))
    api.similar.mockRejectedValue(new Error('no'))
    api.itemDetails.mockRejectedValue(new Error('no'))
    await open('/movie/m')
    expect(host.querySelector('[data-pending], .bone')).toBeNull()
    expect(host.querySelector('.title__credits')).toBeNull()
    expect(text('.about')).toContain('A studio')
    expect(host.querySelector('[role=alert]')?.textContent).toMatch(/Couldn't load/)
    api.similar.mockResolvedValue({ items: [{ type: 'movie', tmdbId: 1, title: 'Alike' }] })
    await press(host.querySelector('[role=alert] button'))
    expect(all('.alike .card__name')).toEqual(['Alike'])
  })

  it('is watched once the server has said so, not before', async () => {
    const taken = later<unknown>()
    api.titlePage.mockResolvedValueOnce(filmPage()).mockResolvedValue(filmPage({}, { userData: { positionMs: 0, played: true } as Item['userData'] }))
    api.setPlayed.mockReturnValue(taken.promise)
    await open('/movie/m')
    const button = () => host.querySelector('.title__watched') as HTMLButtonElement
    await press(button())
    expect(api.setPlayed).toHaveBeenCalledWith('m', true)
    expect(button().getAttribute('aria-pressed')).toBe('false')
    expect(button().getAttribute('aria-busy')).toBe('true')
    await taken.answer({})
    expect(button().getAttribute('aria-pressed')).toBe('true')
    expect(button().getAttribute('aria-busy')).toBeNull()
  })

  it('says its name where its logo does not load', async () => {
    api.imageUrl.mockReturnValue('/x.png')
    api.titlePage.mockResolvedValue(filmPage())
    await open('/movie/m')
    expect(text('h1')).toBe('')
    await act(async () => host.querySelector('.title__logo')!.dispatchEvent(new Event('error')))
    expect(text('h1')).toBe('A film')
  })
})

const ep = (season: number, n: number, over: Partial<Item> = {}): Item => ({ id: `s${season}e${n}`, type: 'episode', title: `Part ${n}`, parentId: `s${season}`, seasonAired: season, indexAired: n, availability: 'available', hasMedia: true, ...over }) as Item
const eps = (season: number, count: number) => Array.from({ length: count }, (_, i) => ep(season, i + 1))
const seriesPage = (over: Partial<TitlePageAnswer> = {}) =>
  ({
    item: { id: 'show', type: 'series', title: 'A show', seasonCount: 2 },
    seasons: [1, 2].map((n) => ({ id: `s${n}`, type: 'season', title: `Season ${n}`, indexAired: n })),
    sections: [],
    counts: { s1: 2, s2: 4 },
    next: ep(2, 3),
    episodes: { parent: 's2', items: eps(2, 4), total: 4 },
    partOf: [], related: [], extras: [], similar: [], details,
    ...over,
  }) as unknown as TitlePageAnswer

describe("a series' page", () => {
  const picker = () => host.querySelector('.seasonsel__btn')
  const pick = async (n: number) => {
    await press(picker())
    await press(host.querySelectorAll('.seasonsel__row')[n])
  }

  it('opens on the season that is next, with the rows that came with the page', async () => {
    api.titlePage.mockResolvedValue(seriesPage())
    await open('/series/show')
    expect(picker()?.textContent).toBe('Season 2')
    expect(all('.ep__name')).toEqual(['1. Part 1', '2. Part 2', '3. Part 3', '4. Part 4'])
    expect(text('.title__actions .btn')).toBe('Start watching S2 E3')
    expect(text('.title__left')).toBe('Up nextPart 3')
    expect(api.allItems).not.toHaveBeenCalled()
    expect(api.titlePage).toHaveBeenCalledTimes(1)
  })

  // "i dont know the language of the episode": only the show said it, for all of them at once.
  it('says the languages of each episode, by its own sound', async () => {
    const heard = (n: number, ...langs: string[]) => ep(2, n, { isAnime: true, mediaSources: [{ id: `f${n}`, streams: langs.map((language, index) => ({ index, type: 'audio', language })) }] as never })
    const items = [heard(1, 'jpn', 'eng'), heard(2, 'jpn'), heard(3, 'eng'), heard(4, 'und')]
    api.titlePage.mockResolvedValue(seriesPage({ episodes: { parent: 's2', items, total: 4 } }))
    await open('/series/show')
    expect(all('.ep__lang')).toEqual(['Dub | Sub', 'Sub', 'Dub', ''])
    expect(host.querySelector('.ep__name')?.getAttribute('title')).toBe('Part 1')
  })

  it('says which episode was begun, and how much is left of it', async () => {
    api.titlePage.mockResolvedValue(seriesPage({ next: ep(2, 3, { runtimeMs: 1_440_000, userData: { positionMs: 600_000, played: false } as Item['userData'] }) }))
    await open('/series/show')
    expect(text('.title__left')).toBe('Part 315m left')
    expect((host.querySelector('.title__bar i') as HTMLElement).style.width).toMatch(/^41\.6/)
  })

  it('opens its row at the next episode', async () => {
    const rect = vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      const i = this.classList.contains('ep') ? [...this.parentElement!.children].indexOf(this) : 0
      return { left: i * 100, right: i * 100 + 90, top: 0, bottom: 0, width: 90, height: 0, x: 0, y: 0 } as DOMRect
    })
    const wide = vi.spyOn(HTMLElement.prototype, 'scrollWidth', 'get').mockReturnValue(1000)
    api.titlePage.mockResolvedValue(seriesPage())
    await open('/series/show')
    expect(host.querySelector('.eps .row__track')?.scrollLeft).toBe(200)
    rect.mockRestore()
    wide.mockRestore()
  })

  it("asks for another season's rows, and says when they did not come", async () => {
    api.titlePage.mockResolvedValue(seriesPage())
    api.allItems.mockRejectedValueOnce(new Error('no')).mockResolvedValue({ items: eps(1, 2), complete: true })
    await open('/series/show')
    await press(picker())
    expect(all('.seasonsel__row')).toEqual(['Season 12 Episodes', 'Season 24 Episodes'])
    await press(picker())
    await pick(0)
    expect(api.allItems.mock.calls[0][0]).toMatchObject({ parent: 's1' })
    expect(text('.eps .notice')).toMatch(/Couldn't load the episodes/)
    await press(host.querySelector('.eps .notice button'))
    expect(all('.ep__name')).toEqual(['1. Part 1', '2. Part 2'])
    expect(host.querySelector('.eps .notice')).toBeNull()
  })

  it('reads a list that came in part by its own address, and says what is missing', async () => {
    api.titlePage.mockResolvedValue(seriesPage({ episodes: { parent: 's2', items: eps(2, 2), total: 4 } }))
    api.allItems.mockResolvedValue({ items: eps(2, 3), total: 4, complete: false })
    await open('/series/show')
    expect(api.allItems.mock.calls[0][0]).toMatchObject({ parent: 's2' })
    expect(text('.eps .notice')).toMatch(/3 of 4/)
  })

  it('stays on its season when what is next moves on, and reads that one again', async () => {
    api.titlePage.mockResolvedValue(seriesPage())
    await open('/series/show')
    api.titlePage.mockResolvedValue(seriesPage({ next: ep(1, 1) }))
    await act(async () => window.dispatchEvent(new Event('focus')))
    await settle()
    expect(api.titlePage.mock.calls.at(-1)?.[2]).toBe('s2')
    expect(picker()?.textContent).toBe('Season 2')
    expect(text('.title__actions .btn')).toBe('Start watching S1 E1')
  })

  it('keeps to a few episodes on the phone, from the next one on, until asked for all', async () => {
    api.titlePage.mockResolvedValue(seriesPage({ next: ep(2, 10), episodes: { parent: 's2', items: eps(2, 24), total: 24 } }))
    await open('/series/show')
    expect(all('.ep:not(.ep--away) .ep__name')).toEqual([10, 11, 12, 13, 14, 15].map((n) => `${n}. Part ${n}`))
    expect(text('.eps__all')).toBe('All 24 episodes')
    await press(host.querySelector('.eps__all'))
    expect(host.querySelectorAll('.ep--away')).toHaveLength(0)
    expect(host.querySelector('.eps__all')).toBeNull()
  })

  it('shows them all at once when asked, and remembers it', async () => {
    api.titlePage.mockResolvedValue(seriesPage())
    await open('/series/show')
    expect(host.querySelector('.eps__grid')).toBeNull()
    await press(host.querySelector('.eps__tool--icon'))
    expect(host.querySelectorAll('.eps__grid .ep')).toHaveLength(4)
    act(() => root.unmount())
    root = createRoot(host)
    await open('/series/show')
    expect(host.querySelectorAll('.eps__grid .ep')).toHaveLength(4)
  })

  it('says what went wrong when the page did not come, and loads it when asked again', async () => {
    api.titlePage.mockRejectedValueOnce(new Error('The server is busy.')).mockResolvedValue(seriesPage())
    await open('/series/show')
    expect(host.textContent).toContain('The server is busy.')
    await press(host.querySelector('button'))
    expect(host.querySelectorAll('.ep')).toHaveLength(4)
  })
})
