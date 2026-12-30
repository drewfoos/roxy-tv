// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Later, useGrowing } from './useGrowing'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

/** Items 50 px tall under each other, the page scrolled `scrolled` px. */
let scrolled = 0
let near: { el: Element; tell: () => void }[] = []
let root: Root
let box: HTMLElement
const items = () => box.querySelectorAll('.item').length
const reach = () => act(async () => near.at(-1)!.tell())

beforeEach(() => {
  scrolled = 0
  near = []
  vi.stubGlobal('IntersectionObserver', class {
    constructor(private seen: (e: { isIntersecting: boolean }[]) => void) {}
    observe(el: Element) { near.push({ el, tell: () => this.seen([{ isIntersecting: true }]) }) }
    disconnect() {}
  })
  vi.stubGlobal('innerHeight', 800)
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    const i = this.parentElement ? Array.from(this.parentElement.children).indexOf(this) : 0
    return { top: i * 50 - scrolled, bottom: i * 50 + 50 - scrolled } as DOMRect
  })
  box = document.createElement('div')
  root = createRoot(box)
})
afterEach(() => {
  act(() => root.unmount())
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

function List({ of, first = 40 }: { of: number[]; first?: number }) {
  const grow = useGrowing(of, of.length, first)
  return <div>{of.slice(0, grow.shown).map((n) => <div className="item" key={n} />)}{grow.rest}</div>
}
const long = Array.from({ length: 800 }, (_, i) => i)

describe('a long list', () => {
  it('draws its first items, and a blank as tall as the others', async () => {
    await act(async () => root.render(<List of={long} />))
    expect(items()).toBe(40)
    expect((box.querySelector('.mrest') as HTMLElement).style.height).toBe('38000px')
  })

  it('draws more as its end comes near, as far as it was scrolled to, until all are there', async () => {
    await act(async () => root.render(<List of={long} />))
    scrolled = 1000
    await reach()
    expect(items()).toBe(64)
    scrolled = 20_000 // the scroll bar thrown
    await reach()
    expect(items()).toBeGreaterThanOrEqual(416)
    scrolled = 39_000
    await reach()
    expect(items()).toBe(800)
    expect(box.querySelector('.mrest')).toBeNull()
  })

  it('never leaves the blank in the window', async () => {
    await act(async () => root.render(<List of={long} first={4} />))
    expect(items() * 50).toBeGreaterThan(800)
  })

  it('starts over with another list looked at from its top, and stays as it is further down', async () => {
    await act(async () => root.render(<List of={long} />))
    scrolled = 5000
    await reach()
    const grown = items()
    vi.stubGlobal('scrollY', 5000)
    await act(async () => root.render(<List of={[...long]} />))
    expect(items()).toBe(grown)
    scrolled = 0
    vi.stubGlobal('scrollY', 0)
    await act(async () => root.render(<List of={[...long].reverse()} />))
    expect(items()).toBe(40)
  })

  it('is drawn whole where nothing can be observed', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    await act(async () => root.render(<List of={long} />))
    expect(items()).toBe(800)
  })
})

describe('what stands under the window', () => {
  it('is drawn when it comes near', async () => {
    scrolled = -3000
    await act(async () => root.render(<Later height="200px"><p>Row</p></Later>))
    expect(box.textContent).toBe('')
    expect((box.firstElementChild as HTMLElement).style.height).toBe('200px')
    await reach()
    expect(box.textContent).toBe('Row')
  })
})
