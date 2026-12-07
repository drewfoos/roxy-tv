// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({
  tmdb: vi.fn(async (): Promise<{ set: boolean; source?: string }> => ({ set: true })),
  fanart: vi.fn(async (): Promise<{ enabled: boolean }> => ({ enabled: false })),
  saveTmdb: vi.fn(async (..._a: unknown[]) => undefined),
  saveFanart: vi.fn(async (..._a: unknown[]) => undefined),
  trakt: vi.fn(async (): Promise<{ enabled: boolean }> => ({ enabled: false })),
  saveTrakt: vi.fn(async (..._a: unknown[]) => undefined),
}))
vi.mock('../../api/client', () => ({ api, ApiError: class extends Error {} }))
const who = vi.hoisted(() => ({ refreshLogin: vi.fn(async () => undefined) }))
vi.mock('../../app/whoAmI', () => who)

import { clearAsyncCache } from '../../hooks/useAsync'
import { KeysPage } from './Keys'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.clearAllMocks()
  clearAsyncCache()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})
const open = async () => {
  await act(async () => root.render(<KeysPage />))
  await act(async () => {})
}
const notices = () => Array.from(host.querySelectorAll('.notice')).map((n) => n.textContent ?? '')

// When either state could not be read its line stayed "…" for good, with no word of why.
// Comments come from Trakt and are off until the owner enters a key of their own: the page
// says which it is, what Trakt gets to know, and takes the key.
describe('Trakt', () => {
  const section = () => Array.from(host.querySelectorAll('.notice')).map((n) => n.textContent ?? '').find((n) => /^Comments are/.test(n))
  const button = (label: RegExp) => Array.from(host.querySelectorAll('button')).find((b) => label.test(b.textContent ?? ''))
  // (the third key on the page: its show/hide button names it)
  const type = async (value: string) => {
    const input = host.querySelector('button[aria-label="Show Trakt Client ID"]')?.parentElement?.querySelector('input') as HTMLInputElement
    expect(input).toBeTruthy()
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value)
      input.dispatchEvent(new Event('input', { bubbles: true }))
    })
  }

  it('says comments are off, and what a key brings', async () => {
    await open()
    expect(section()).toMatch(/^Comments are off\. With a key/)
    expect(host.textContent).toContain('Trakt sees the server\'s address and which episode it is, not who asked')
    expect(host.textContent).toContain('Roxy uses Trakt but is not endorsed or certified by Trakt.')
    // Nothing is typed and comments are off: there is nothing to save, and nothing to turn off.
    expect(button(/Turn comments off/)).toBeUndefined()
    expect((button(/Save Trakt key/) as HTMLButtonElement).disabled).toBe(true)
  })

  it('offers to turn comments off when they are on', async () => {
    api.trakt.mockResolvedValue({ enabled: true })
    await open()
    expect(section()).toMatch(/^Comments are on/)
    api.trakt.mockResolvedValue({ enabled: false })
    await act(async () => button(/Turn comments off/)!.click())
    await act(async () => {})
    expect(api.saveTrakt).toHaveBeenCalledWith('')
    expect(section()).toMatch(/^Comments are off/)
  })

  it('saves a key and says comments are on', async () => {
    await open()
    await type('  my-client-id ')
    api.trakt.mockResolvedValue({ enabled: true })
    await act(async () => button(/Save Trakt key/)!.click())
    await act(async () => {})
    expect(api.saveTrakt).toHaveBeenCalledWith('my-client-id')
    // (so that the comments section is there on this browser's next page, not its next visit)
    expect(who.refreshLogin).toHaveBeenCalledTimes(1)
    expect(section()).toMatch(/^Comments are on/)
  })

  it('says so when Trakt refuses the key', async () => {
    await open()
    await type('not-a-key')
    api.saveTrakt.mockRejectedValueOnce(new Error('Trakt refused this key.'))
    await act(async () => button(/Save Trakt key/)!.click())
    await act(async () => {})
    expect(notices()).toContain('Trakt refused this key.')
  })
})

describe('TMDB & fanart.tv', () => {
  it('says what is saved', async () => {
    await open()
    expect(notices()[0]).toMatch(/^A TMDB key is saved/)
    expect(notices().some((n) => n === '…')).toBe(false)
  })

  it('says so when it could not read whether a key is saved', async () => {
    api.tmdb.mockRejectedValueOnce(new Error('The server did not answer.'))
    api.fanart.mockRejectedValueOnce(new Error('The server did not answer.'))
    await open()
    expect(notices().filter((n) => n === 'The server did not answer.')).toHaveLength(2)
    expect(notices().some((n) => n === '…')).toBe(false)
    expect(notices().some((n) => n.startsWith('Roxy could not read whether a TMDB key is saved'))).toBe(true)
  })
})
