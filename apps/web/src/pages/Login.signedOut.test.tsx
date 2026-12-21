// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api } from '../api/client'
import { connection } from '../api/connection'
import { session } from '../api/session'
import { PasswordSignIn } from './Login'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

// Signed out by the server in the middle of a visit (from Devices on another device, a
// changed password): the app turned into a plain sign-in form with no word why, and the
// film or the song that was open was gone with it (audit 2026-12-20 WG-8, WP-9). A
// sign-in the server failed hid its reference and cleared the password (WG-12).

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const json = (status: number, body: unknown) => ({ ok: status < 400, status, headers: new Headers({ 'content-type': 'application/json' }), json: async () => body, text: async () => JSON.stringify(body) })
const terms = { needed: false, version: null, agreed: true, setAgreed: () => undefined, show: () => undefined }

let host: HTMLDivElement
let root: Root | null = null
beforeEach(() => {
  localStorage.clear()
  connection.reset()
  host = document.createElement('div')
  document.body.appendChild(host)
})
afterEach(async () => {
  if (root) await act(async () => root!.unmount())
  root = null
  host.remove()
  vi.unstubAllGlobals()
  session.set(null)
  window.history.replaceState(null, '', '/')
})

async function draw() {
  root = createRoot(host)
  await act(async () => root!.render(<PasswordSignIn terms={terms} onPhone={() => undefined} />))
}
const input = (n: number) => host.querySelectorAll('input')[n] as HTMLInputElement
const type = (el: HTMLInputElement, value: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value)
    el.dispatchEvent(new Event('input', { bubbles: true }))
  })
const submit = () =>
  act(async () => {
    host.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
    for (let i = 0; i < 5; i++) await new Promise((r) => setTimeout(r, 0))
  })

describe('signed out by the server', () => {
  it('says why on the sign-in page, keeps the name, and goes back to the page that was open', async () => {
    session.set(S)
    window.history.replaceState(null, '', '/watch/film1')
    vi.stubGlobal('fetch', vi.fn(async () => json(401, { error: 'This device was signed out.', code: 'unauthorized', reason: 'removed' })))
    await expect(api.item('film1')).rejects.toBeTruthy()
    expect(session.get()).toBeNull()

    await draw()
    expect(host.querySelector('.signin__ended')?.textContent).toBe('This device was signed out from another device. Sign in again.')
    expect(input(0).value).toBe('drew')

    // Signed in again: the page that was open is where "Who's watching?" goes back to.
    session.set({ ...S, token: 't2', profileId: null })
    expect(session.ended()).toBeNull()
    expect(session.takeReturnPath()).toBe('/watch/film1')
    expect(session.takeReturnPath()).toBeNull()
  })

  it('with no reason still says so', async () => {
    session.set(S)
    vi.stubGlobal('fetch', vi.fn(async () => json(401, { error: 'Not signed in.', code: 'unauthorized' })))
    await expect(api.item('x')).rejects.toBeTruthy()
    await draw()
    expect(host.querySelector('.signin__ended')?.textContent).toBe("You're signed out. Sign in again.")
  })

  it('a profile deleted elsewhere is said on "Who\'s watching?"', async () => {
    session.set(S)
    vi.stubGlobal('fetch', vi.fn(async () => json(409, { error: 'That profile no longer exists. Choose a profile again.', code: 'profile_gone' })))
    await expect(api.item('x')).rejects.toBeTruthy()
    expect(session.get()?.profileId).toBeNull()
    expect(session.takeProfileNote()).toBe('That profile no longer exists. Choose a profile.')
    expect(session.takeProfileNote()).toBeNull()
  })
})

describe('a sign-in that fails', () => {
  it("on the server's side shows its reference and keeps the password", async () => {
    vi.stubGlobal('fetch', vi.fn(async () => json(500, { error: 'Something went wrong on the server (reference bbbb0001).', code: 'server_error', ref: 'bbbb0001' })))
    await draw()
    await type(input(0), 'drew')
    await type(input(1), 'secret')
    await submit()
    const said = host.querySelector('.signin__error')!
    expect(said.textContent).toContain('Roxy had a problem signing you in. Try again in a moment.')
    expect(said.querySelector('.said__ref')?.textContent).toBe('Reference bbbb0001')
    expect(input(1).value).toBe('secret')
  })

  it('with a wrong password clears it', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => json(401, { error: 'invalid username or password' })))
    await draw()
    await type(input(0), 'drew')
    await type(input(1), 'wrong')
    await submit()
    expect(host.querySelector('.signin__error')?.textContent).toBe("That username and password don't match. Check both and try again.")
    expect(input(1).value).toBe('')
  })
})
