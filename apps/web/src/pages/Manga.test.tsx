// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
const server = vi.hoisted(() => ({ shelf: vi.fn(), home: vi.fn(), series: vi.fn(), volume: vi.fn(), choose: vi.fn(), progress: vi.fn(), mark: vi.fn() }))
vi.mock('../api/manga', async (real) => {
  const m = await real<typeof import('../api/manga')>()
  return { ...m, manga: { ...m.manga, ...server } }
})

import { connection } from '../api/connection'
import { session } from '../api/session'
import { clearAsyncCache } from '../hooks/useAsync'
import { at, editionOf, noChoices, seriesOf, seriesPageOf, volumeOf, volumePageOf } from '../manga/fixtures'
import { look } from '../manga/look'
import { featured, found, Manga, sorted } from './Manga'
import { MangaReader } from './MangaReader'
import { MangaSeriesView, openEdition, readNext } from './MangaSeries'

let host: HTMLDivElement
let root: Root
let where = ''
const $ = (s: string) => document.body.querySelector<HTMLElement>(s)
const $$ = (s: string) => Array.from(document.body.querySelectorAll<HTMLElement>(s))
const button = (label: string) => $$('button, a').find((b) => b.getAttribute('aria-label') === label || b.textContent!.trim() === label) ?? null
const settle = async () => {
  for (let i = 0; i < 5; i++) await act(async () => void (await new Promise((r) => setTimeout(r, 0))))
}
const click = async (el: Element | null) => {
  expect(el, 'something to press').toBeTruthy()
  await act(async () => void el!.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, clientX: 40, clientY: 40 })))
  await settle()
}
const press = async (key: string) => {
  await act(async () => void window.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true })))
  await settle()
}
function Where() {
  const l = useLocation()
  where = l.pathname + l.search
  return null
}
async function open(path: string) {
  await act(async () =>
    root.render(
      <MemoryRouter initialEntries={[path]}>
        <Where />
        <Routes>
          <Route path="/manga" element={<Manga />} />
          <Route path="/manga/series/:id" element={<MangaSeriesView />} />
          <Route path="/manga/read/:id" element={<MangaReader />} />
        </Routes>
      </MemoryRouter>,
    ),
  )
  await settle()
}
const names = (within = '.mggrid') => $$(within + ' .mgtile__name').map((n) => n.textContent)

beforeEach(() => {
  connection.reset()
  vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  localStorage.clear()
  look.forget()
  look.set({ shelf: false }) // (covers; the shelf has tests of its own)
  clearAsyncCache()
  for (const f of Object.values(server)) f.mockReset().mockResolvedValue(undefined)
  session.set({ token: 't', userId: 'u', userName: 'drew', isAdmin: true, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' } as never)
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  session.set(null)
})

describe('the manga home', () => {
  const lib = [seriesOf('Akira', { score: 8.4, year: 1982, authors: [{ name: 'Katsuhiro Ōtomo' }] }), seriesOf('Horimiya', { score: 8.1, year: 2011, genres: ['Romance'], readAt: '2026-02-01', favorite: true }), seriesOf('Solo Leveling', { score: 8.5, year: 2018 })]

  it('sorts and finds', () => {
    expect(sorted(lib, 'title').map((s) => s.title)).toEqual(['Akira', 'Horimiya', 'Solo Leveling'])
    expect(sorted(lib, 'score')[0].title).toBe('Solo Leveling')
    expect(sorted(lib, 'read')[0].title).toBe('Horimiya')
    expect(found(lib, 'otomo').map((s) => s.title)).toEqual(['Akira'])
    expect(found(lib, 'romance hori').map((s) => s.title)).toEqual(['Horimiya'])
    expect(found(lib, '  ')).toHaveLength(3)
    expect(featured({ continue: [], series: [] })).toBeNull()
  })

  it('opens on what is being read, with the way back to its page', async () => {
    server.home.mockResolvedValue({ continue: [{ series: lib[1], volume: volumeOf(3, { progress: at(4) }), next: false }, { series: lib[0], volume: volumeOf(2), next: true }], series: lib })
    await open('/manga')
    expect($('.mghero h1')!.textContent).toBe('Horimiya')
    expect($('.mghero__at')!.textContent).toContain('Volume 3')
    expect($('.mghero__at')!.textContent).toContain('Page 5 of 10')
    expect(button('Continue')!.getAttribute('href')).toBe('/manga/read/v3')
    expect($$('.row__title').map((t) => t.textContent)).toEqual(['Also reading', 'Saved'])
    expect($('.row .mgtile__sub')!.textContent).toBe('Volume 2 · Next up')
    expect(names()).toEqual(['Akira', 'Horimiya', 'Solo Leveling'])
  })

  it('keeps the order and the search in the address, and says when nothing is found', async () => {
    server.home.mockResolvedValue({ continue: [], series: lib })
    await open('/manga?sort=score&q=zzz')
    expect($('.empty, .mempty')?.textContent ?? document.body.textContent).toContain('Nothing called "zzz"')
    await click(button('Clear the search'))
    expect(where).toBe('/manga?sort=score')
    expect(names()[0]).toBe('Solo Leveling')
  })

  it('stands as books on a shelf, in the order chosen, and as covers again', async () => {
    server.home.mockResolvedValue({ continue: [], series: [seriesOf('Akira', { score: 7 }), seriesOf('Berserk', { score: 9 })] })
    server.shelf.mockResolvedValue({ series: [{ id: 's-Akira', title: 'Akira', volumes: [volumeOf(1)] }, { id: 's-Berserk', title: 'Berserk', volumes: [volumeOf(2), volumeOf(3)] }] })
    await open('/manga?sort=score')
    expect(server.shelf).not.toHaveBeenCalled()
    await click(button('Books on a shelf'))
    expect($$('.mgplate').map((p) => p.textContent)).toEqual(['Berserk', 'Akira'])
    expect($$('.mgbook').length).toBe(3)
    await click(button('Covers'))
    expect(names()).toEqual(['Berserk', 'Akira'])
  })

  it('a shelf that could not be loaded says so and is asked for again', async () => {
    look.set({ shelf: true })
    server.home.mockResolvedValue({ continue: [], series: [seriesOf('Akira')] })
    server.shelf.mockRejectedValueOnce(new Error('no')).mockResolvedValue({ series: [{ id: 's-Akira', title: 'Akira', volumes: [volumeOf(1)] }] })
    await open('/manga')
    expect(document.body.textContent).toContain("Your shelf couldn't be loaded")
    await click($$('button').find((b) => /again/i.test(b.textContent!)) ?? null)
    expect($$('.mgbook').length).toBe(1)
  })

  it('empty says how to begin; failed says so and asks again', async () => {
    server.home.mockResolvedValue({ continue: [], series: [] })
    await open('/manga')
    expect(document.body.textContent).toContain('No manga yet')
    expect(button('Add a manga folder')!.getAttribute('href')).toBe('/account/library')
    act(() => root.unmount())
    root = createRoot(host)
    clearAsyncCache()
    server.home.mockRejectedValue(Object.assign(new Error('x'), { status: 500 }))
    await open('/manga')
    expect(document.body.textContent).toContain("Your manga couldn't be loaded")
    expect(document.body.textContent).not.toContain('No manga yet')
  })
})

describe("a series' page", () => {
  const two = () => seriesPageOf({ editions: [editionOf('e1', [volumeOf(1), volumeOf(2), volumeOf(3)]), editionOf('e2', [volumeOf(7)], { name: 'VIZ Media', kind: 'other' }), editionOf('x', [volumeOf(9, { name: 'Fanbook' })], { name: 'Extras', kind: 'extra' })] })

  it('opens the edition chosen, else the one being read, else the first', () => {
    const p = two()
    expect(openEdition(p)!.id).toBe('e1')
    expect(openEdition({ ...p, continue: { volume: { ...volumeOf(7), editionId: 'e2' }, next: false } })!.id).toBe('e2')
    expect(openEdition({ ...p, choices: { ...noChoices, editionId: 'e2' } })!.id).toBe('e2')
    expect(openEdition({ ...p, choices: { ...noChoices, editionId: 'gone' } })!.id).toBe('e1')
  })

  it('the button begins, goes on, or begins again', () => {
    const p = two()
    expect(readNext(p, p.editions[0])!.label).toBe('Start reading')
    const on = { ...p, continue: { volume: { ...volumeOf(2), editionId: 'e1', progress: at(4) }, next: false } }
    expect(readNext(on, p.editions[0])!.label).toBe('Continue Volume 2')
    // Beside another edition's volumes it is about those.
    expect(readNext(on, p.editions[1])).toMatchObject({ label: 'Start reading', volume: { id: 'v7' } })
    const all = editionOf('e1', [1, 2].map((n) => volumeOf(n, { progress: at(9, true) })))
    expect(readNext({ ...p, editions: [all] }, all)).toMatchObject({ label: 'Read it again', volume: { id: 'v1' } })
  })

  it('switches the edition and keeps it; the extras stay on a shelf of their own', async () => {
    server.series.mockResolvedValue(two())
    await open('/manga/series/s1')
    expect(names()).toEqual(['Volume 1', 'Volume 2', 'Volume 3', 'Fanbook'])
    await click($$('.mged')[1])
    expect(names()).toEqual(['Volume 7', 'Fanbook'])
    expect(server.choose).toHaveBeenCalledWith('s1', { editionId: 'e2' })
  })

  it('marks all up to a volume as read, and shows it only once the server has it', async () => {
    server.series.mockResolvedValue(two())
    await open('/manga/series/s1')
    await click($$('.mgtile__more')[1])
    server.mark.mockRejectedValueOnce(Object.assign(new Error('down'), { status: 0 }))
    await click($$('[role="menuitem"]').find((m) => m.textContent === 'Mark all up to here as read')!)
    expect(server.mark).toHaveBeenLastCalledWith(['v1', 'v2'], true)
    expect($('.mgtile__done')).toBeNull()
    const read = two()
    read.editions[0].volumes.slice(0, 2).forEach((v) => (v.progress = at(9, true)))
    server.series.mockResolvedValue(read)
    await click($$('.mgtile__more')[1])
    await click($$('[role="menuitem"]').find((m) => m.textContent === 'Mark all up to here as read')!)
    expect($$('.mgtile__done')).toHaveLength(2)
  })
})

describe('the reader', () => {
  const count = () => $('.mrcount')!.textContent
  const said = () => server.progress.mock.calls.map((c) => c[1])

  it('turns right to left by default: the left arrow goes on', async () => {
    server.volume.mockResolvedValue(volumePageOf())
    await open('/manga/read/v1')
    expect(count()).toBe('1 / 10')
    await press('ArrowLeft')
    expect(count()).toBe('2 / 10')
    await press('ArrowRight')
    await press('ArrowRight')
    expect(count()).toBe('1 / 10')
    expect($('.mrfirst')!.textContent).toContain('first page')
    await press(' ')
    expect(count()).toBe('2 / 10')
  })

  it('a page turns like paper, is drawn again on the way, and the reader has its own page after it', async () => {
    server.volume.mockResolvedValue(volumePageOf())
    await open('/manga/read/v1')
    await act(async () => void window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })))
    expect($('.mrleaf')).toBeTruthy()
    expect($('.mrtrack--under')).toBeTruthy()
    await act(async () => look.set({ back: 'grey' })) // the reader is drawn again: the page goes on
    await act(async () => void (await new Promise((r) => setTimeout(r, 1000))))
    expect($('.mrleaf')).toBeNull()
    expect($('.mrtrack--under')).toBeNull()
    expect($('.mrslide--on img')!.getAttribute('alt')).toBe('Page 2')
    await act(async () => look.set({ turn: 'slide' }))
    await press('ArrowLeft')
    expect($('.mrleaf')).toBeNull()
  })

  it('left to right the other way round', async () => {
    server.volume.mockResolvedValue(volumePageOf({ choices: { ...noChoices, mode: 'single', direction: 'ltr' } }))
    await open('/manga/read/v1')
    await press('ArrowRight')
    expect(count()).toBe('2 / 10')
  })

  it('opens where one was, and opening alone is not reading', async () => {
    server.volume.mockResolvedValue(volumePageOf({ volume: volumeOf(1, { progress: at(6) }) }))
    await open('/manga/read/v1')
    expect(count()).toBe('7 / 10')
    expect($('.mrtop__names')!.textContent).toContain('Chapter 2: Pursuit')
    act(() => root.unmount())
    root = createRoot(host)
    expect(server.progress).not.toHaveBeenCalled()
  })

  it('two pages at a time: the cover alone, then pairs, told by the later page', async () => {
    server.volume.mockResolvedValue(volumePageOf({ choices: { ...noChoices, mode: 'double' } }))
    await open('/manga/read/v1')
    await press('ArrowLeft')
    expect(count()).toBe('2–3 / 10')
    act(() => root.unmount())
    root = createRoot(host)
    expect(said()).toEqual([2])
  })

  it('after the last page comes the next volume, a press away', async () => {
    server.volume.mockImplementation(async (id: string) => (id === 'v1' ? volumePageOf() : volumePageOf({ volume: volumeOf(2), next: undefined })))
    await open('/manga/read/v1')
    await press('End')
    expect(count()).toBe('10 / 10')
    expect(said()).toEqual([9]) // at once: the volume is read
    await press('ArrowLeft')
    expect($('.mrend')!.textContent).toContain('Up next')
    await press('ArrowLeft')
    expect(where).toBe('/manga/read/v2')
    expect(count()).toBe('1 / 10')
  })

  it('says when the place cannot be kept', async () => {
    server.progress.mockRejectedValue(Object.assign(new Error('down'), { status: 0 }))
    server.volume.mockResolvedValue(volumePageOf())
    await open('/manga/read/v1')
    await press('End')
    expect($('.mrfoot__note')!.textContent).toContain("isn't saved")
  })

  it('Space goes on reading after a sheet was closed or a button pressed', async () => {
    server.volume.mockResolvedValue(volumePageOf())
    await open('/manga/read/v1')
    const settings = button('Reading settings')!
    settings.focus()
    await click(settings)
    expect($('.mrsheet')).toBeTruthy()
    await press('Escape')
    expect($('.mrsheet:not(.mrsheet--going)')).toBeNull()
    expect(document.activeElement).toBe($('.mrview'))
    await act(async () => void document.activeElement!.dispatchEvent(new KeyboardEvent('keydown', { key: ' ', bubbles: true })))
    expect(count()).toBe('2 / 10')
  })

  it('a layout that could not be saved goes back to the one before', async () => {
    server.volume.mockResolvedValue(volumePageOf())
    server.choose.mockRejectedValue(Object.assign(new Error('down'), { status: 0 }))
    await open('/manga/read/v1')
    await click(button('Reading settings'))
    await click($$('.mrset__one').find((b) => b.textContent === 'Two pages')!)
    expect($$('.mrset__one--on').map((b) => b.textContent)).toContain('One page')
  })

  it('a page that does not come says so and is asked for again', async () => {
    server.volume.mockResolvedValue(volumePageOf())
    await open('/manga/read/v1')
    await act(async () => void $('.mrslide--on img')!.dispatchEvent(new Event('error')))
    expect($('.mrslide--on [role="alert"]')!.textContent).toContain("Page 1 couldn't be loaded")
    await click(button('Try again'))
    expect($('.mrslide--on img')!.getAttribute('src')).toContain('again=1')
  })

  it('a volume that does not open says so, with a way out', async () => {
    server.volume.mockRejectedValue(Object.assign(new Error('x'), { status: 404 }))
    await open('/manga/read/v1')
    expect(document.body.textContent).toContain("This volume couldn't be opened")
    await click(button('Back'))
    expect(where).toBe('/manga')
  })
})
