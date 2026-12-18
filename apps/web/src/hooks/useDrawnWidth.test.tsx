// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { tmdbSized, tmdbWidth } from '../api/tmdbSizes'
import { useDrawnWidth } from './useDrawnWidth'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// A picture is asked for at the width it is drawn (the web asked for fixed sizes: a smaller
// picture stretched over a desktop's cards, 2-4x the pixels on a phone), never at a guess.

let resized: ((entries: { target: Element }[]) => void) | null = null
;(globalThis as { ResizeObserver?: unknown }).ResizeObserver = class {
  constructor(cb: (entries: { target: Element }[]) => void) {
    resized = cb
  }
  observe() {}
  unobserve() {}
  disconnect() {}
}

let box = { w: 0, h: 0 }
const sizes = ['offsetWidth', 'offsetHeight'] as const
const kept = sizes.map((k) => Object.getOwnPropertyDescriptor(HTMLElement.prototype, k)!)
let host: HTMLDivElement
let root: Root
let seen: (number | null)[]

function Picture({ hint = 320, aspect, snap }: { hint?: number; aspect?: number; snap?: (px: number) => number }) {
  const [ref, w] = useDrawnWidth<HTMLDivElement>(hint, { aspect, snap })
  seen.push(w)
  return <div ref={ref} className="pic" />
}

beforeEach(() => {
  seen = []
  box = { w: 0, h: 0 }
  Object.defineProperty(HTMLElement.prototype, 'offsetWidth', { configurable: true, get: () => box.w })
  Object.defineProperty(HTMLElement.prototype, 'offsetHeight', { configurable: true, get: () => box.h })
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  sizes.forEach((k, i) => Object.defineProperty(HTMLElement.prototype, k, kept[i]))
})

const draw = (el: React.ReactElement) => act(() => root.render(el))
const resize = (w: number, h = 0) =>
  act(() => {
    box = { w, h }
    resized?.([{ target: host.querySelector('.pic')! }])
  })

describe('useDrawnWidth', () => {
  it('asks for nothing until the box is measured, then the server step at or above it', async () => {
    box = { w: 420, h: 236 }
    await draw(<Picture />)
    expect(seen[0]).toBeNull()
    expect(seen.at(-1)).toBe(480)
  })

  it('goes by the width a cover-fitted picture is drawn at, wider than a box of another shape', async () => {
    box = { w: 300, h: 300 } // a 16:9 picture filling a square is drawn 533 wide
    await draw(<Picture aspect={16 / 9} />)
    expect(seen.at(-1)).toBe(640)
  })

  it('follows a box that grows and keeps its picture when it shrinks', async () => {
    box = { w: 300, h: 0 }
    await draw(<Picture />)
    expect(seen.at(-1)).toBe(320)
    await resize(900)
    expect(seen.at(-1)).toBe(960)
    await resize(200)
    expect(seen.at(-1)).toBe(960)
  })

  it('takes the hint where nothing is laid out', async () => {
    await draw(<Picture hint={250} />)
    expect(seen.at(-1)).toBe(320)
  })

  it("asks TMDB at its own sizes", async () => {
    box = { w: 64, h: 96 }
    await draw(<Picture snap={tmdbWidth} />)
    expect(seen.at(-1)).toBe(92)
  })
})

describe('tmdbSized', () => {
  const at = (size: string) => `https://image.tmdb.org/t/p/${size}/abc.jpg`
  it('picks the TMDB size at or above the width', () => {
    expect(tmdbSized(at('w500'), 64)).toBe(at('w92'))
    expect(tmdbSized(at('w342'), 477)).toBe(at('w500'))
    expect(tmdbSized(at('w185'), 700)).toBe(at('w780'))
  })
  it('stays at w1280 past it, unless the server sent the original', () => {
    expect(tmdbSized(at('w1280'), 1920)).toBe(at('w1280'))
    expect(tmdbSized(at('original'), 1920)).toBe(at('original'))
    expect(tmdbSized(at('original'), 700)).toBe(at('w780'))
  })
  it('leaves other addresses alone and waits for a width', () => {
    expect(tmdbSized('/v1/items/x/images/poster?v=1', 64)).toBe('/v1/items/x/images/poster?v=1')
    expect(tmdbSized(at('w500'), null)).toBeNull()
    expect(tmdbSized(null, 64)).toBeNull()
  })
})
