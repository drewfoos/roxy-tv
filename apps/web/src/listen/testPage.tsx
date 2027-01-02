// For tests only: a page of the podcasts as the app draws it, with its bar.
import { act, type ReactNode } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { vi } from 'vitest'
import { connection } from '../api/connection'
import { sound } from '../app/sound'
import { clearAsyncCache } from '../hooks/useAsync'
import { FakeAudio } from '../music/fakeAudio'
import { ListenItem } from '../pages/ListenItem'
import { Podcasts } from '../pages/Podcasts'
import { PodcastShow } from '../pages/PodcastShow'
import { resetNextForTests } from './next'
import { resetListenForTests } from './player'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

let host: HTMLDivElement
let root: Root
let where = ''
function Where() {
  const l = useLocation()
  where = l.pathname + l.search
  return null
}

export const one = (sel: string) => document.body.querySelector<HTMLElement>(sel)
export const all = (sel: string) => Array.from(document.body.querySelectorAll<HTMLElement>(sel))
export const words = (el: Element | null | undefined) => el?.textContent?.replace(/\s+/g, ' ').trim() ?? ''
/** A button or a link by its name, or by what it says. */
export const named = (name: string) => all('button, a, [role="menuitem"]').find((b) => b.getAttribute('aria-label') === name || words(b) === name) ?? null
export const settle = async () => {
  for (let i = 0; i < 6; i++) await act(async () => void (await new Promise((r) => setTimeout(r, 0))))
}
export const press = async (el: Element | null) => {
  if (!el) throw new Error('there is nothing to press')
  await act(async () => void el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true })))
  await settle()
}
export const type = async (el: Element | null, value: string, wait = 0) => {
  await act(async () => {
    Object.getOwnPropertyDescriptor(el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype, 'value')!.set!.call(el, value)
    el!.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }))
    await new Promise((r) => setTimeout(r, wait))
  })
  await settle()
}
export const at = () => where

export function setUp() {
  FakeAudio.made = []
  FakeAudio.broken = false
  FakeAudio.late = false
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} unobserve() {} })
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
  localStorage.clear()
  sound.reset()
  connection.reset()
  clearAsyncCache()
  resetListenForTests()
  resetNextForTests()
  document.querySelector('.mtoast')?.remove()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
}

export async function tearDown() {
  await act(async () => root.unmount())
  host.remove()
  document.body.className = ''
  resetListenForTests()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
}

export async function open(path: string, beside?: ReactNode) {
  await act(async () =>
    root.render(
      <MemoryRouter initialEntries={[path]}>
        <Where />
        <Routes>
          <Route path="/podcasts" element={<Podcasts />} />
          <Route path="/podcasts/show/:id" element={<PodcastShow />} />
          <Route path="/podcasts/item/:id" element={<ListenItem />} />
          <Route path="*" element={<p>elsewhere</p>} />
        </Routes>
        {beside}
      </MemoryRouter>,
    ),
  )
  await settle()
}
