// @vitest-environment jsdom
import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { PageErrorBoundary } from '../components/PageErrorBoundary'
import { entryOf, newBuild } from './newBuild'
import { NewBuildNotice } from './NewBuildNotice'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// A tab left open across an update crashed on a newer answer's shape with JavaScript's own
// words, and nothing said the server had been updated (audit 2026-12-20 WG-16).
const page = (entry: string) => `<!doctype html><html><head><script type="module" crossorigin src="${entry}"></script></head><body></body></html>`

let script: HTMLScriptElement
beforeEach(() => {
  newBuild.reset()
  script = document.createElement('script')
  script.type = 'module'
  script.setAttribute('src', '/assets/index-OLD111.js')
  document.head.appendChild(script)
})
afterEach(() => {
  script.remove()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('a newer build of the web', () => {
  it('reads the name of a page\'s own script', () => {
    expect(entryOf(page('/assets/index-NEW222.js'))).toBe('/assets/index-NEW222.js')
    expect(entryOf('<html></html>')).toBeNull()
  })

  it('is said, with Reload, once the server sends another', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, text: async () => page('/assets/index-OLD111.js') })))
    expect(await newBuild.look(true)).toBe(false)
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, text: async () => page('/assets/index-NEW222.js') })))
    const host = document.createElement('div')
    const root = createRoot(host)
    await act(async () => root.render(<NewBuildNotice />))
    expect(host.textContent).toBe('')
    await act(async () => { await newBuild.look(true) })
    expect(host.querySelector('.passnote')?.textContent).toContain('Roxy was updated. Reload to get the new version.')
    act(() => root.unmount())
  })

  it('a page that crashes shows its own words, never JavaScript\'s', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, text: async () => page('/assets/index-OLD111.js') })))
    const Broken = () => {
      throw new TypeError("Cannot read properties of undefined (reading 'find')")
    }
    const host = document.createElement('div')
    const root = createRoot(host)
    await act(async () => root.render(<PageErrorBoundary><Broken /></PageErrorBoundary>))
    expect(host.textContent).toContain('Something on this page broke.')
    expect(host.textContent).not.toContain('Cannot read properties')
    act(() => root.unmount())
  })
})
