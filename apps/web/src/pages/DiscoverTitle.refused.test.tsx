// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { DiscoverDetail } from '../api/types'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({
  discoverDetail: vi.fn(),
  discoverFilms: vi.fn(),
  discoverRequest: vi.fn(),
  discoverMoreDetails: vi.fn(),
}))
vi.mock('../api/client', () => ({ api, ApiError: class extends Error {} }))
vi.mock('../app/useSession', () => ({ useSession: () => ({ isAdmin: false }) }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))
vi.mock('../components/PhoneChrome', () => ({ PhoneTitleHeader: () => null }))
vi.mock('../components/TitlePage', () => ({
  TitleBanner: ({ actions }: { actions?: unknown }) => <div className="title__actions">{actions as never}</div>,
  MoreDetails: () => null,
  TitleInfo: ({ children }: { children?: unknown }) => <div className="below">{children as never}</div>,
}))

import { clearAsyncCache } from '../hooks/useAsync'
import { DiscoverTitle } from './DiscoverTitle'

// A refused request was said under the synopsis, below the fold of a 1366 x 768 window,
// and taken away after 6 s: the button went back to "Request" and nothing else changed on
// screen (audit 2026-12-20 WG-2). A failed request's line kept no reference (WG-4).

const detail = (over: Partial<DiscoverDetail> = {}): DiscoverDetail =>
  ({ tmdbId: 500, type: 'tv', title: 'A show', isAnime: false, requestsEnabled: true, seasons: [{ number: 1, name: 'Season 1', episodes: 12, have: 0, requested: false }], ...over }) as DiscoverDetail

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
  vi.useRealTimers()
  act(() => root.unmount())
  host.remove()
})

const open = async () => {
  await act(async () => {
    root.render(
      <MemoryRouter initialEntries={['/discover/tv/500']}>
        <Routes>
          <Route path="/discover/:type/:tmdbId" element={<DiscoverTitle />} />
        </Routes>
      </MemoryRouter>,
    )
  })
  await act(async () => {})
  await act(async () => {})
}
const button = (text: RegExp) => [...host.querySelectorAll('button')].find((b) => text.test(b.textContent ?? '')) as HTMLButtonElement

describe('a request Roxy refuses', () => {
  it('is said beside the button, and stays until the next press', async () => {
    api.discoverDetail.mockResolvedValue(detail())
    api.discoverRequest.mockRejectedValue(new Error('Those seasons are already in the library.'))
    await open()
    vi.useFakeTimers()
    await act(async () => button(/^Request$/).click())
    await act(async () => {})
    const said = () => host.querySelector('.title__actions .dtitle__said')?.textContent
    expect(said()).toBe('Those seasons are already in the library.')
    await act(async () => vi.advanceTimersByTime(10_000))
    expect(said()).toBe('Those seasons are already in the library.')
    // The next press takes it away while it is sent.
    api.discoverRequest.mockReturnValue(new Promise(() => undefined))
    await act(async () => button(/^Request$/).click())
    expect(said()).toBeUndefined()
  })

  it("that failed to send says the server's reference small", async () => {
    api.discoverDetail.mockResolvedValue(detail({ request: { id: 'r1', type: 'tv', tmdbId: 500, title: 'A show', status: 'failed', error: 'Sonarr refused it.', errorRef: 'abcd1234' } }))
    await open()
    const line = host.querySelector('.dtitle__line')!
    expect(line.textContent).toContain('Request failed  ·  Sonarr refused it.')
    expect(line.querySelector('.said__ref')?.textContent).toBe('Reference abcd1234')
  })
})
