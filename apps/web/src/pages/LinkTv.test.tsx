// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({ linkInfo: vi.fn(), linkApprove: vi.fn() }))
vi.mock('../api/client', () => ({ api, ApiError: class extends Error {}, NetworkError: class extends Error {} }))
vi.mock('../app/useSession', () => ({ useSession: () => ({ userName: 'drew', isAdmin: false }) }))

import { connection } from '../api/connection'
import { clearAsyncCache } from '../hooks/useAsync'
import { LinkTv } from './LinkTv'

// The page a TV's QR code opens. A failed approval replaced the form with the error and
// "Back to Roxy": the typed code gone, nothing to press again; a lookup that got no answer
// said "Can't reach your Roxy server" for good, beside the strip's "Back online", while the
// TV waited on its code (audit 2026-12-20 WG-3).

const away = () => Object.assign(new Error("Can't reach your Roxy server"), { status: 0 })
const info = { code: 'ABC123', client: 'roxy-tv', device: 'Living room TV', expiresIn: 500, approved: false, network: 'home' }

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.clearAllMocks()
  clearAsyncCache()
  connection.reset()
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.unstubAllGlobals()
})

const open = async () => {
  await act(async () => {
    root.render(
      <MemoryRouter initialEntries={[{ pathname: '/link/ABC123', state: { typed: 'ABC123' } }]}>
        <Routes>
          <Route path="/link/:code" element={<LinkTv />} />
        </Routes>
      </MemoryRouter>,
    )
  })
  for (let i = 0; i < 3; i++) await act(async () => {})
}
const approveButton = () => [...host.querySelectorAll('button')].find((b) => /Sign in this TV/.test(b.textContent ?? '')) as HTMLButtonElement | undefined
const input = () => host.querySelector('#confirm-code') as HTMLInputElement | null

describe('approving a TV that is signing in', () => {
  it('that fails keeps the form and the code, says why under the button, and can be pressed again', async () => {
    api.linkInfo.mockResolvedValue(info)
    api.linkApprove.mockRejectedValueOnce(away())
    await open()
    await act(async () => approveButton()!.click())
    await act(async () => {})
    expect(host.querySelector('[role="alert"] .notice--error')?.textContent).toBe("Couldn't sign the TV in. Can't reach your Roxy server")
    expect(approveButton()).toBeTruthy()
    expect(approveButton()!.disabled).toBe(false)
    api.linkApprove.mockResolvedValueOnce(undefined)
    await act(async () => approveButton()!.click())
    await act(async () => {})
    expect(api.linkApprove).toHaveBeenCalledTimes(2)
    expect(host.textContent).toContain('Done')
  })

  it('whose code the server no longer knows says so, as the end', async () => {
    api.linkInfo.mockResolvedValue(info)
    api.linkApprove.mockRejectedValueOnce(Object.assign(new Error('This code has expired. Ask the TV for a new one.'), { status: 404, code: 'link_expired' }))
    await open()
    await act(async () => approveButton()!.click())
    await act(async () => {})
    expect(host.querySelector('p.error')?.textContent).toBe('This code has expired. Ask the TV for a new one.')
    expect(approveButton()).toBeUndefined()
  })

  it('whose lookup got no answer is looked up again when the server is back', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, json: async () => ({ status: 'ok' }) })))
    api.linkInfo.mockRejectedValueOnce(away())
    act(() => connection.failed())
    await open()
    expect(input()).toBeNull()
    expect(host.textContent).toContain("Can't reach your Roxy server")
    api.linkInfo.mockResolvedValue(info)
    await act(async () => connection.answered())
    for (let i = 0; i < 3; i++) await act(async () => {})
    expect(api.linkInfo).toHaveBeenCalledTimes(2)
    expect(input()?.value).toBe('ABC123')
    expect(approveButton()).toBeTruthy()
  })
})
