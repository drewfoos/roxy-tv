// @vitest-environment jsdom
import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { mediaPass } from './mediaPass'
import { PassNotice } from './PassNotice'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// The media pass (the cookie pictures and songs are fetched with) refused at sign-in was
// dropped: every poster drew broken, every song "could not be played", nothing said why
// (audit 2026-12-20 WG-9, WP-14).
const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const json = (status: number, body: unknown) => ({ ok: status < 400, status, headers: new Headers({ 'content-type': 'application/json' }), json: async () => body, text: async () => JSON.stringify(body) })

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  mediaPass.reset()
  connection.reset()
  session.set(S)
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  session.set(null)
})

describe("the browser's media pass", () => {
  it('refused is asked again once, then said on the page with the reference', async () => {
    const cookie = vi.fn(async () => json(500, { error: 'x', code: 'server_error', ref: 'ck000500' }))
    vi.stubGlobal('fetch', cookie)
    const asked = mediaPass.renew()
    await vi.advanceTimersByTimeAsync(2000)
    expect(await asked).toBe(false)
    expect(cookie).toHaveBeenCalledTimes(2)
    expect(mediaPass.refused()).toBe("Pictures and music can't load: Roxy didn't give this browser its pass for them. Roxy had a problem. Try again in a moment. Reference ck000500.")

    const host = document.createElement('div')
    const root = createRoot(host)
    await act(async () => root.render(<PassNotice />))
    expect(host.querySelector('.passnote')?.textContent).toContain("Pictures and music can't load")
    expect(host.querySelector('.passnote .said__ref')?.textContent).toBe('Reference ck000500')
    // Given at last (Try again): the notice goes.
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 204, headers: new Headers() })))
    await act(async () => (host.querySelector('.passnote button') as HTMLButtonElement).click())
    await act(async () => { await vi.advanceTimersByTimeAsync(0) })
    expect(host.querySelector('.passnote')).toBeNull()
    act(() => root.unmount())
  })

  it('refused once and then given says nothing', async () => {
    let n = 0
    vi.stubGlobal('fetch', vi.fn(async () => (++n === 1 ? json(500, { error: 'x', ref: 'r' }) : { ok: true, status: 204, headers: new Headers() })))
    const asked = mediaPass.renew()
    await vi.advanceTimersByTimeAsync(2000)
    expect(await asked).toBe(true)
    expect(mediaPass.refused()).toBeNull()
  })

  it('with the server away is not said (the app says that already)', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => { throw new TypeError('Failed to fetch') }))
    expect(await mediaPass.renew()).toBe(false)
    expect(mediaPass.refused()).toBeNull()
  })
})
