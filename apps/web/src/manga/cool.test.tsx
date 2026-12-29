// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { PageSize } from '../api/manga'
import { backsOf, BACKS_A_SHEET, boards, plateWidth, thickness } from './boards'
import { at, volumeOf } from './fixtures'
import { fly, land } from './fly'
import { dusk } from './glow'
import { Ink } from './Ink'
import { look } from './look'
import { Shelf } from './Shelf'
import { lay, turning } from './turning'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const P: PageSize = [1000, 1500]
const WIDE: PageSize = [2000, 1500]
const size = { w: 1600, h: 900 }

describe('a page of paper', () => {
  it('goes over in an open book with the next page on its back', () => {
    // Right to left: 1|2 lie open, 2 at the left; 3 is on its back, 4 lies under it.
    const t = turning([1, 2], [3, 4], [P, P, P, P, P], 'rtl', size)
    expect(t.hinge).toBe('right')
    expect([t.front.n, t.back?.n, t.keep.map((p) => p.n)]).toEqual([2, 3, [1]])
    expect(t.under.map((p) => p.n)).toEqual([4, 3])
    expect(t.front.x + t.front.w).toBeCloseTo(800) // it hangs in the middle of the book
  })
  it('the other way round from left to right', () => {
    const t = turning([1, 2], [3, 4], [P, P, P, P, P], 'ltr', size)
    expect([t.hinge, t.front.n, t.back?.n, t.keep.map((p) => p.n)]).toEqual(['left', 2, 3, [1]])
    expect(t.front.x).toBeCloseTo(800)
  })
  it('a drawing across both pages is two halves', () => {
    const t = turning([1], [2, 3], [P, WIDE, P, P], 'rtl', size)
    expect(t.front).toMatchObject({ n: 1, from: 0, to: 0.5 })
    expect(t.keep[0]).toMatchObject({ n: 1, from: 0.5, to: 1 })
    expect(t.back?.n).toBe(2)
  })
  it('a page by itself swings away at the side it is bound', () => {
    const t = turning([0], [1], [P, P], 'rtl', { w: 400, h: 800 })
    expect([t.front.n, t.back, t.keep, t.hinge]).toEqual([0, null, [], 'right'])
  })
  it('pages lie side by side, whole in the window', () => {
    const [a, b] = lay([1, 2], [P, P, P], 'ltr', size)
    expect(a.x + a.w).toBeCloseTo(b.x)
    expect(a.h).toBe(900)
  })
})

describe('the shelf', () => {
  const run = (key: string, n: number) => ({ key, volumes: Array.from({ length: n }, (_, i) => volumeOf(i + 1, { id: key + i, pages: 200 })) })
  it('a book is as thick as it has pages, within reason', () => {
    expect(thickness({ pages: 400 }, 240)).toBeGreaterThan(thickness({ pages: 200 }, 240))
    expect(thickness({ pages: 4 }, 240)).toBe(24)
    expect(thickness({ pages: 5000 }, 240)).toBe(58)
  })
  it('every book stands on a board once, with room for one pulled out', () => {
    const room = 600
    const all = boards([run('a', 20), run('b', 9)], room, 240, 160, 2, 26)
    expect(all.flatMap((b) => b.runs.flatMap((r) => r.books.map((v) => v.id)))).toEqual([...run('a', 20).volumes, ...run('b', 9).volumes].map((v) => v.id))
    for (const b of all) {
      const used = b.runs.reduce((sum, r) => sum + r.books.reduce((s, v) => s + thickness(v, 240) + 2, 0), (b.runs.length - 1) * 26)
      expect(used).toBeLessThanOrEqual(room - 160)
    }
  })
})

describe("a series' name under its books", () => {
  const books = (key: string, n: number) => Array.from({ length: n }, (_, i) => volumeOf(i + 1, { id: key + i, pages: 200 }))
  const runs = [
    { key: 'a', title: 'Akira', volumes: books('a', 6) },
    { key: 'b', title: 'Akira - Akira Club', volumes: books('b', 1) },
    { key: 'c', title: 'Akira - Epic Colored Edition', volumes: books('c', 6) },
  ]
  it('has room of its own beside a single thin book', () => {
    const [board] = boards(runs, 1800, 240, 160, 2, 26)
    expect(board.runs.map((r) => r.run.key)).toEqual(['a', 'b', 'c'])
    expect(board.runs[1].wide).toBe(plateWidth('Akira - Akira Club'))
    expect(board.runs[1].wide).toBeGreaterThan(2 * thickness({ pages: 200 }, 240))
  })
  it('and is counted: what no longer fits goes to the next board', () => {
    for (const room of [340, 420, 700, 900, 1300])
      for (const b of boards(runs, room, 240, 160, 2, 26)) expect(b.runs.reduce((sum, r) => sum + r.wide, (b.runs.length - 1) * 26)).toBeLessThanOrEqual(room - 160)
  })
  it('a book finds its back on the sheets, whichever way the shelf is turned', () => {
    const of = books('x', BACKS_A_SHEET + 2)
    const backs = backsOf({ key: 'x', volumes: [...of].reverse(), of, backs: ['one', 'two'] })
    expect(backs.get('x0')).toEqual({ sheet: 'one', cell: 0 })
    expect(backs.get('x' + (BACKS_A_SHEET + 1))).toEqual({ sheet: 'two', cell: 1 })
    expect(backsOf({ key: 'x', volumes: of }).size).toBe(0) // an older server: books without pictures
  })
})

describe('the light behind a page', () => {
  it('keeps a hue and stays dim; black on white is dusk', () => {
    const [r, g, b] = dusk(240, 80, 40).match(/\d+/g)!.map(Number)
    expect(r).toBeGreaterThan(2 * g)
    expect(Math.max(r, g, b)).toBeLessThan(150)
    expect(dusk(200, 200, 200)).toBe('rgb(28 28 28)')
    expect(dusk(0, 0, 0)).toBe('rgb(0 0 0)')
  })
})

describe('in the page', () => {
  let host: HTMLDivElement
  let root: Root
  beforeEach(() => {
    localStorage.clear()
    look.forget()
    host = document.body.appendChild(document.createElement('div'))
    root = createRoot(host)
  })
  afterEach(() => {
    act(() => root.unmount())
    host.remove()
    vi.unstubAllGlobals()
  })
  const draw = (el: React.ReactNode) => act(async () => root.render(<MemoryRouter>{el}</MemoryRouter>))
  const books = () => Array.from(host.querySelectorAll<HTMLElement>('.mgbook'))
  const tap = async (el: Element, pointerType: string) => {
    let went = false
    const seen = (e: Event) => {
      went = !e.defaultPrevented
      e.preventDefault()
    }
    window.addEventListener('click', seen, { once: true, capture: false })
    await act(async () => {
      const down = new MouseEvent('pointerdown', { bubbles: true })
      Object.defineProperty(down, 'pointerType', { value: pointerType })
      el.dispatchEvent(down)
      el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, detail: 1 }))
    })
    return went
  }

  it('a finger has a look at a book first; only one is out', async () => {
    await draw(<Shelf runs={[{ key: 'x', title: 'Akira', to: '/x', volumes: [volumeOf(1), volumeOf(2, { progress: at(9, true) })] }]} />)
    expect(host.querySelector('.mgplate')!.textContent).toBe('Akira')
    const [one, two] = books().map((b) => b.querySelector('a')!)
    expect(two.getAttribute('aria-label')).toBe('Akira, Volume 2, Read')
    expect(one.querySelector('.mgbook__cover img')).toBeNull() // no cover before it is looked at
    await tap(one, 'touch')
    expect(books().map((b) => b.classList.contains('mgbook--out'))).toEqual([true, false])
    expect(one.querySelector('.mgbook__cover img')).toBeTruthy()
    await tap(two, 'touch')
    expect(books().map((b) => b.classList.contains('mgbook--out'))).toEqual([false, true])
    await act(async () => void document.body.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true })))
    expect(books().some((b) => b.classList.contains('mgbook--out'))).toBe(false)
  })

  it('a shelf asks for one picture a series, and is flat until a book is reached for', async () => {
    await draw(<Shelf runs={[{ key: 'x', title: 'Akira', volumes: [volumeOf(1), volumeOf(2), volumeOf(3)], backs: ['aa'] }]} />)
    expect(host.querySelectorAll('img').length).toBe(0)
    const made = new Set(books().map((b) => b.querySelector<HTMLElement>('.mgbook__back')!.style.backgroundImage))
    expect([...made]).toEqual(['url("/v1/manga/backs/aa?x=1")'])
    expect(host.querySelectorAll('.mgbook--box, .mgbook__cover').length).toBe(0)
    await tap(books()[1].querySelector('a')!, 'touch')
    expect(host.querySelectorAll('.mgbook--box').length).toBe(1)
  })

  it('without WebGL the banner is the picture as it is', async () => {
    vi.stubGlobal('matchMedia', () => ({ matches: false }))
    const asked = vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
    await draw(<section><Ink src="/b.jpg" /></section>)
    expect(asked).toHaveBeenCalled()
    expect(host.querySelector('img')!.getAttribute('src')).toBe('/b.jpg')
    expect(host.querySelector('.mgink--on')).toBeNull()
    asked.mockRestore()
  })

  it('where less motion is asked for nothing is drawn in ink and no cover flies', async () => {
    vi.stubGlobal('matchMedia', () => ({ matches: true }))
    const asked = vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
    await draw(<section><Ink src="/b.jpg" /></section>)
    expect(asked).not.toHaveBeenCalled()
    asked.mockRestore()
    const img = document.createElement('img')
    Object.defineProperties(img, { complete: { value: true }, naturalWidth: { value: 10 }, naturalHeight: { value: 15 } })
    img.getBoundingClientRect = () => new DOMRect(0, 0, 100, 150)
    fly(img)
    expect(document.querySelector('.mgfly')).toBeNull()
  })

  it('a cover that flew is gone when the page is there, and without one too', () => {
    vi.useFakeTimers()
    vi.stubGlobal('matchMedia', () => ({ matches: false }))
    Element.prototype.animate = vi.fn(() => ({}) as Animation)
    const img = document.createElement('img')
    Object.defineProperties(img, { complete: { value: true }, naturalWidth: { value: 10 }, naturalHeight: { value: 15 } })
    img.getBoundingClientRect = () => new DOMRect(0, 0, 100, 150)
    fly(img)
    fly(img) // (twice: the first gives way)
    expect(document.querySelectorAll('.mgfly').length).toBe(1)
    land()
    vi.advanceTimersByTime(1200)
    expect(document.querySelector('.mgfly')).toBeNull()
    fly(img) // nobody lands it
    vi.advanceTimersByTime(4000)
    expect(document.querySelector('.mgfly')).toBeNull()
    delete (Element.prototype as { animate?: unknown }).animate
    vi.useRealTimers()
  })

  it("an old browser's choices are read, what is new has its start", () => {
    localStorage.setItem('roxy:manga-look', JSON.stringify({ back: 'grey', slide: false }))
    look.forget()
    expect(look.get()).toMatchObject({ back: 'grey', turn: 'paper', shelf: true })
    localStorage.setItem('roxy:manga-look', '{}')
    look.forget()
    expect(look.get().back).toBe('glow')
  })
})
