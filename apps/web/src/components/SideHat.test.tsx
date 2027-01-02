// @vitest-environment jsdom
// The hat's list of Roxy's parts on a phone.
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const has = vi.hoisted(() => ({ music: true, manga: false }))
vi.mock('../music/MusicBarHost', () => ({ useHasMusic: () => has.music }))
vi.mock('../manga/useHasManga', () => ({ useHasManga: () => has.manga }))

import { SideHat } from './SideHat'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})
const open = (path: string) =>
  act(async () =>
    root.render(
      <MemoryRouter initialEntries={[path]}>
        <SideHat />
        <button>elsewhere</button>
      </MemoryRouter>,
    ),
  )
const hat = () => host.querySelector<HTMLButtonElement>('.sidehat__hat')!
const links = () => Array.from(host.querySelectorAll<HTMLAnchorElement>('.sidehat__list a'))
const press = (el: Element) => act(async () => void el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 })))

describe('the hat', () => {
  it('opens the list of what this server has, the part one is in marked', async () => {
    await open('/podcasts/show/x')
    expect(links()).toEqual([])
    await press(hat())
    expect(links().map((a) => a.textContent)).toEqual(['Shows & Movies', 'Music', 'Podcasts & Audiobooks'])
    expect(links().filter((a) => a.getAttribute('aria-current')).map((a) => a.textContent)).toEqual(['Podcasts & Audiobooks'])
    expect(hat().getAttribute('aria-label')).toContain('Podcasts & Audiobooks')
    expect(document.activeElement).toBe(links()[0])
  })

  it('goes there and closes', async () => {
    await open('/')
    await press(hat())
    await press(links().at(-1)!)
    expect(links()).toEqual([])
    expect(hat().getAttribute('aria-label')).toContain('Podcasts & Audiobooks')
  })

  it('closes at Escape, with the keyboard back on the hat, and at a press elsewhere', async () => {
    await open('/')
    await press(hat())
    await act(async () => void document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })))
    expect(links()).toEqual([])
    expect(document.activeElement).toBe(hat())
    await press(hat())
    await act(async () => void host.lastElementChild!.dispatchEvent(new Event('pointerdown', { bubbles: true })))
    expect(links()).toEqual([])
  })
})
