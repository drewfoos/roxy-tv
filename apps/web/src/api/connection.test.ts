// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, NetworkError } from './client'
import { connection, connectionWords, PROBE_DELAYS_MS, PROBE_LIMIT_MS } from './connection'
import { session } from './session'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const ok = (body: unknown) => ({ ok: true, status: 200, text: async () => JSON.stringify(body), json: async () => body })
const dead = () => Promise.reject(new TypeError('Failed to fetch'))

function online(v: boolean) {
  Object.defineProperty(navigator, 'onLine', { configurable: true, get: () => v })
}

describe('a server that cannot be reached', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    localStorage.clear()
    session.set(S)
    connection.reset()
    online(true)
  })
  afterEach(() => {
    connection.reset()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    session.set(null)
    online(true)
  })

  it('is told in plain words, never as the browser\'s "Failed to fetch"', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    const err = await api.item('x').catch((e: unknown) => e)
    expect(err).toBeInstanceOf(NetworkError)
    expect((err as Error).message).toBe("Can't reach your Roxy server")
    expect(connection.get()).toBe('away')
  })

  it('is "offline" when the browser itself has no network', async () => {
    online(false)
    vi.stubGlobal('fetch', vi.fn(dead))
    const err = await api.item('x').catch((e: unknown) => e)
    expect((err as Error).message).toBe("You're offline")
    expect(connection.get()).toBe('offline')
  })

  it('does not sign the browser out', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    await api.item('x').catch(() => undefined)
    expect(session.get()?.token).toBe('t')
  })

  it('is checked again by itself, and says once when it is back', async () => {
    let up = false
    const fetchMock = vi.fn((url: string) => (up ? Promise.resolve(ok(url === '/healthz' ? { status: 'ok' } : { id: 'x' })) : dead()))
    vi.stubGlobal('fetch', fetchMock)
    let back = 0
    const off = connection.onBack(() => back++)
    await api.item('x').catch(() => undefined)
    expect(fetchMock).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(PROBE_DELAYS_MS[0])
    expect(fetchMock).toHaveBeenLastCalledWith('/healthz', expect.anything())
    expect(connection.get()).toBe('away')
    expect(back).toBe(0)

    up = true
    await vi.advanceTimersByTimeAsync(PROBE_DELAYS_MS[1])
    expect(connection.get()).toBe('ok')
    expect(back).toBe(1)

    // Back: the checks stop.
    const calls = fetchMock.mock.calls.length
    await vi.advanceTimersByTimeAsync(60_000)
    expect(fetchMock.mock.calls.length).toBe(calls)
    off()
  })

  it('counts any answer as reachable, an error status too', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    await api.item('x').catch(() => undefined)
    expect(connection.get()).toBe('away')
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 404, json: async () => ({ error: 'no such item' }) })))
    await expect(api.item('x')).rejects.toThrow("This title isn't in the library any more.")
    expect(connection.get()).toBe('ok')
  })

  it('Try again asks at once', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    await api.item('x').catch(() => undefined)
    vi.stubGlobal('fetch', vi.fn(async () => ok({ status: 'ok' })))
    await expect(connection.check()).resolves.toBe(true)
    expect(connection.get()).toBe('ok')
  })

  // Whether Roxy answers is the only thing that decides. A network, or the internet, says
  // nothing about a server at home; and a server on this network answers without either.
  it('asks the server when the browser loses its network, instead of declaring it gone', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ok({ status: 'ok' })))
    online(false)
    window.dispatchEvent(new Event('offline'))
    await vi.advanceTimersByTimeAsync(0)
    expect(connection.get()).toBe('ok')

    vi.stubGlobal('fetch', vi.fn(dead))
    window.dispatchEvent(new Event('offline'))
    await vi.advanceTimersByTimeAsync(0)
    expect(connection.get()).toBe('offline')
  })

  it("does not take a proxy's gateway page for the server answering", async () => {
    const page = (status: number) => ({ ok: false, status, headers: new Headers({ 'content-type': 'text/html' }), json: async () => { throw new SyntaxError('<html>') } })
    for (const status of [502, 503, 504]) {
      connection.reset()
      vi.stubGlobal('fetch', vi.fn(async () => page(status)))
      const err = await api.item('x').catch((e: unknown) => e)
      expect(err).toBeInstanceOf(NetworkError)
      expect((err as Error).message).toBe("Can't reach your Roxy server")
      expect(connection.get()).toBe('away')
    }
    // Roxy's own 503 ("already transcoding as much as it can") is an answer.
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 503, headers: new Headers({ 'content-type': 'application/json' }), json: async () => ({ error: 'busy' }) })))
    await expect(api.item('x')).rejects.toThrow('Roxy had a problem. Try again in a moment.')
    expect(connection.get()).toBe('ok')
  })

  it('is not back until Roxy itself answers the check', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    await api.item('x').catch(() => undefined)
    // A Wi-Fi sign-in page answering every address with 200:
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, json: async () => { throw new SyntaxError('<html>') } })))
    await expect(connection.check()).resolves.toBe(false)
    expect(connection.get()).toBe('away')
    vi.stubGlobal('fetch', vi.fn(async () => ok({ hello: 'world' })))
    await expect(connection.check()).resolves.toBe(false)
    expect(connection.get()).toBe('away')
  })

  it('looks at once when a hidden tab is shown again', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    await api.item('x').catch(() => undefined)
    const up = vi.fn(async () => ok({ status: 'ok' }))
    vi.stubGlobal('fetch', up)
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(0)
    expect(up).toHaveBeenCalledTimes(1)
    expect(connection.get()).toBe('ok')
  })

  // A link that takes the connection and then says nothing: the look never ended, and
  // since only one look runs at a time, no other was ever made.
  it('gives up on a look that gets no answer, and looks again', async () => {
    vi.stubGlobal('fetch', vi.fn(dead))
    await api.item('x').catch(() => undefined)
    const silent = vi.fn(
      (_url: string, init?: RequestInit) =>
        new Promise((_res, rej) => init?.signal?.addEventListener('abort', () => rej(new DOMException('aborted', 'AbortError')))),
    )
    vi.stubGlobal('fetch', silent)
    const first = connection.check()
    await vi.advanceTimersByTimeAsync(PROBE_LIMIT_MS)
    expect(await first).toBe(false)
    vi.stubGlobal('fetch', vi.fn(async () => ok({ status: 'ok' })))
    expect(await connection.check()).toBe(true)
    expect(connection.get()).toBe('ok')
  })

  it('does not keep asking from a tab that is not shown', async () => {
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true)
    const probe = vi.fn(dead)
    vi.stubGlobal('fetch', probe)
    await api.item('x').catch(() => undefined)
    probe.mockClear()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(probe).not.toHaveBeenCalled()
    hidden.mockRestore()
  })

  it('claims nothing about the internet, which it cannot know', () => {
    for (const link of ['offline', 'away'] as const) {
      const w = connectionWords(link)
      expect(`${w.strip} ${w.title} ${w.body}`).not.toMatch(/internet|is online/i)
    }
  })

  it('never speaks of downloads: the web app has none', () => {
    for (const link of ['offline', 'away'] as const) {
      const w = connectionWords(link)
      expect(`${w.strip} ${w.title} ${w.body}`).not.toMatch(/ownload/)
    }
  })
})
