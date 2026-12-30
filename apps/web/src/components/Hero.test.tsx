// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { expect, it } from 'vitest'
import type { Item } from '../api/types'
import { Hero } from './Hero'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const series = (id: string) => ({ id, type: 'series', title: id }) as Item

// Every slide is in the page at once and only one is shown: Tab must not walk through the
// links and buttons of the slides that are not (they are see-through, not gone).
it('keeps the slides that are not shown out of reach of the keyboard', async () => {
  const host = document.createElement('div')
  const root = createRoot(host)
  await act(async () =>
    root.render(
      <MemoryRouter>
        <Hero heroes={['a', 'b', 'c'].map((id) => ({ title: series(id), play: series(id) }))} />
      </MemoryRouter>,
    ),
  )
  const slides = [...host.querySelectorAll('.hero__slide')]
  expect(slides.map((s) => s.hasAttribute('inert'))).toEqual([false, true, true])
  act(() => root.unmount())
})

// The blur under the words and behind the card is a stretched, blurred picture: the
// smallest copy does. Lazy, so a phone (where the stylesheet hides it) never fetches it.
it('blurs the smallest copy of the art, and only where it is shown', async () => {
  const host = document.createElement('div')
  const root = createRoot(host)
  const withArt = { ...series('a'), images: { backdrop: '/v1/items/a/images/backdrop?tag=1' } } as Item
  await act(async () =>
    root.render(
      <MemoryRouter>
        <Hero heroes={[{ title: withArt, play: withArt }, { title: series('b'), play: series('b') }]} />
      </MemoryRouter>,
    ),
  )
  const blurs = [...host.querySelectorAll('.hero__glow img, .hero__back img')]
  expect(blurs.map((i) => [i.getAttribute('src'), i.getAttribute('loading')])).toEqual([
    ['/v1/items/a/images/backdrop?tag=1&w=160', 'lazy'],
    ['/v1/items/a/images/backdrop?tag=1&w=160', 'lazy'],
  ])
  act(() => root.unmount())
})

// As wide as the page, a 1920 px backdrop was stretched 1.8 times on a 3440 monitor and
// looked poor: from 800 px the art is as tall as the card and keeps its own shape.
it('draws the wide art at its own shape, not as wide as the page', () => {
  const css = readFileSync('src/styles/app.css', 'utf8')
  const start = css.indexOf('@media (min-width: 800px) {\n  .hero {')
  expect(start).toBeGreaterThan(-1)
  const wide = css.slice(start, css.indexOf('\n}', start))
  const art = /\.hero__bg \{([^}]*)\}/.exec(wide)?.[1] ?? ''
  expect(art).toMatch(/[ ;]width: auto;/)
  expect(art).toMatch(/[ ;]height: 100%;/)
  expect(art).toMatch(/aspect-ratio: 16 \/ 9;/)
  expect(wide).toMatch(/\.hero \{[^}]*padding: 16px var\(--gutter\) 0;/)
  // As much room under the buttons (to the pills) as above them: one measure for both.
  expect(wide).toMatch(/\.hero__actions \{ margin-top: var\(--hero-gap\); \}/)
  expect(wide).toMatch(/\.hero__grid \{[^}]*calc\(var\(--hero-pad\) \+ 8px \+ var\(--hero-gap\)/)
})

// Titles' logos are of every shape: in a tall box a square one began far over a wide one,
// and the name jumped up and down as the slides turned (Drew, 2026-12-30).
it('gives a tall logo little more height than a wide one, so the name stays put', () => {
  const css = readFileSync('src/styles/app.css', 'utf8')
  const start = css.indexOf('@media (min-width: 800px) {\n  .hero {')
  const wide = css.slice(start, css.indexOf('\n}', start))
  const box = /\.hero__head > a \{([^}]*)\}/.exec(wide)?.[1] ?? ''
  const [, w, h] = /aspect-ratio: (\d+) \/ (\d+)/.exec(box) ?? []
  // A wide logo (Bunny Girl Senpai's) is about 4.6 to 1.
  expect(4.6 / (Number(w) / Number(h))).toBeLessThan(1.6)
  // And they are large (Drew: "too small"): the box grows with the window and has half of the
  // card's columns, at every width from here on (it had three of twelve from 1024 px).
  expect(box).toMatch(/--logo-h: clamp\([^)]*vw/)
  const after = css.slice(start)
  expect(after.match(/\.hero__head \{ grid-column: [^;]+/g)).toEqual(['.hero__head { grid-column: 1 / span 6'])
})

// A press anywhere on the card goes to the title; Play, the list button and the name stay
// what they are, over it.
it('the whole card goes to the title, under its buttons', async () => {
  const host = document.createElement('div')
  const root = createRoot(host)
  const film = { id: 'm', type: 'movie', title: 'Film' } as Item
  await act(async () =>
    root.render(
      <MemoryRouter>
        <Hero heroes={[{ title: series('a'), play: series('a') }, { title: film, play: film }]} />
      </MemoryRouter>,
    ),
  )
  const all = [...host.querySelectorAll('.hero__all')]
  expect(all.map((a) => a.getAttribute('href'))).toEqual(['/series/a', '/movie/m'])
  expect(all.map((a) => a.getAttribute('tabindex'))).toEqual(['-1', '-1']) // the name is the link for the keyboard
  expect(all[0].nextElementSibling?.className).toBe('hero__grid')
  const css = readFileSync('src/styles/app.css', 'utf8')
  expect(css).toContain('.hero__slide .hero__grid { pointer-events: none; }')
  expect(css).toContain('.hero__slide--on .hero__grid :is(a, button) { pointer-events: auto; }')
  // Over the link, not under it: words that are not positioned lie below one that is, and
  // the manga home's Continue could not be pressed.
  expect(css).toMatch(/\n\.hero__grid \{ position: absolute;/)
  expect(readFileSync('src/styles/manga.css', 'utf8')).toContain('.mghero .mghero__in { position: relative; pointer-events: none; }')
  act(() => root.unmount())
})
