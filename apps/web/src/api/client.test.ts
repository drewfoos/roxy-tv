// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, CALL_LIMIT_MS, callLimitMs, NetworkError, orEmpty, QUICK_CHANGE_LIMIT_MS, SLOW_CALL_LIMIT_MS, TimedOut, TOOK_TOO_LONG } from './client'
import { PROBE_LIMIT_MS } from './connection'
import { music } from './music'
import { connection } from './connection'
import { session } from './session'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const refused = { ok: false, status: 401, json: async () => ({ error: 'sign in again' }) }

// A file is asked for as it is (a download, an MP4), or as a player reads it in one pass (a
// Matroska file played by the browser: its fonts apart, the Tags after its clusters not
// pointed at), which is a query the server reads.
describe('the address of a file', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('names the player\'s view only when asked to', () => {
    expect(api.streamUrl('s1', 'tok')).toBe('/v1/stream/s1?mt=tok')
    expect(api.streamUrl('s1', 'tok', true)).toBe('/v1/stream/s1?mt=tok&attachments=apart')
  })
  it('asks for a conversion, and says when it is for a slow line', () => {
    expect(api.transcodeUrl('s1', { height: 1080, kbps: 8000, light: false }, 2, 12.5, 'tok')).toBe('/v1/sources/s1/transcode?height=1080&bitrate=8000&start=12.500&web=1&audio=2&mt=tok')
    expect(api.transcodeUrl('s1', { height: 1080, kbps: 2000, light: true }, null, 0, 'tok', true)).toBe('/v1/sources/s1/transcode?height=1080&bitrate=2000&start=0.000&web=1&light=1&container=mp4&mt=tok')
  })

  it('reads a file\'s fonts as the server names them, and none as none', async () => {
    const fonts = [{ index: 4, filename: 'A.ttf', size: 9, sha256: 'ab' }]
    const fetched = vi.fn(async (_url: string) => ({ ok: true, status: 200, text: async () => JSON.stringify({ fonts }) }))
    vi.stubGlobal('fetch', fetched)
    expect(await api.sourceFonts('s1')).toEqual(fonts)
    expect(fetched.mock.calls[0][0]).toBe('/v1/sources/s1/fonts')
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, text: async () => '{"fonts":null}' })))
    expect(await api.sourceFonts('s1')).toEqual([])
  })
})

// What a 401 does to the session. It means the token the request carried is dead, which
// is this browser's session only if that is still the token it holds.
describe('a request the server answers with 401', () => {
  beforeEach(() => {
    localStorage.clear()
    session.set(S)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    session.set(null)
  })

  it('signs this browser out', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => refused))
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    expect(session.get()).toBeNull()
    expect(localStorage.getItem('roxy.session')).toBeNull()
  })

  it('leaves alone a newer session another tab stored while the request was out', async () => {
    const newer = { ...S, token: 't2' }
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        localStorage.setItem('roxy.session', JSON.stringify(newer)) // the other tab signs in again
        return refused
      }),
    )
    let told = 0
    const off = session.subscribe(() => told++)
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    off()
    expect(JSON.parse(localStorage.getItem('roxy.session')!)).toEqual(newer)
    expect(session.get()).toEqual(newer) // and this tab goes on with it
    expect(told).toBe(1)
  })

  it('leaves alone a session this tab started while the request was out', async () => {
    const newer = { ...S, token: 't2' }
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        session.set(newer)
        return refused
      }),
    )
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    expect(session.get()).toEqual(newer)
  })

  it('signs out a session kept for the tab only (storage refuses writes)', async () => {
    localStorage.clear()
    const spy = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('QuotaExceededError')
    })
    session.set(S)
    spy.mockRestore()
    vi.stubGlobal('fetch', vi.fn(async () => refused))
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    expect(session.get()).toBeNull()
  })
})

// A profile deleted on another device: the server refuses requests naming it (409 with
// code profile_gone). The browser forgets the profile, which shows "Who's watching?".
describe('a request the server refuses because its profile is gone', () => {
  const gone = { ok: false, status: 409, json: async () => ({ error: 'That profile no longer exists.', code: 'profile_gone' }) }
  beforeEach(() => {
    localStorage.clear()
    session.set(S)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    session.set(null)
  })

  it('forgets the profile and stays signed in', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => gone))
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    expect(session.get()).toEqual({ ...S, profileId: null, profileName: '' })
  })

  it('leaves alone a profile picked while the request was out', async () => {
    const picked = { ...S, profileId: 'p2', profileName: 'Coffee' }
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        session.set(picked)
        return gone
      }),
    )
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    expect(session.get()).toEqual(picked)
  })

  it('keeps the profile on any other conflict', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 409, json: async () => ({ error: 'already requested' }) })))
    await expect(api.item('x')).rejects.toBeInstanceOf(ApiError)
    expect(session.get()).toEqual(S)
  })
})

// A side load a page can do without used to be remembered as empty whatever went wrong,
// so a row lost to a dropped connection stayed away after the server was back.
describe('orEmpty', () => {
  it('gives the empty value for an error the server answered with', () => {
    expect(orEmpty({ items: [] })(new ApiError(404, 'not found'))).toEqual({ items: [] })
  })
  it('throws on when there was no answer at all', () => {
    expect(() => orEmpty({ items: [] })(new NetworkError("Can't reach your Roxy server"))).toThrow(NetworkError)
  })
})

// A server that takes the connection and then says nothing. A call had no limit and
// waited as long as the browser did (minutes), the page on its skeleton all the while.
describe('a call that gets no answer', () => {
  const silent = () =>
    vi.fn(
      (_url: string, init?: RequestInit) =>
        new Promise<never>((_res, rej) => init?.signal?.addEventListener('abort', () => rej(new DOMException('aborted', 'AbortError')))),
    )
  beforeEach(() => {
    vi.useFakeTimers()
    localStorage.clear()
    session.set(S)
    connection.reset()
  })
  afterEach(() => {
    connection.reset()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    session.set(null)
  })

  it('is given up on after its limit, as a server that is away', async () => {
    vi.stubGlobal('fetch', silent())
    let outcome: unknown = 'waiting'
    api.item('x').then(
      () => (outcome = 'answered'),
      (e) => (outcome = e),
    )
    await vi.advanceTimersByTimeAsync(CALL_LIMIT_MS - 1)
    expect(outcome).toBe('waiting')
    // Given up on, the server is looked for (its health check, which says nothing either).
    await vi.advanceTimersByTimeAsync(1 + PROBE_LIMIT_MS)
    expect(outcome).toBeInstanceOf(NetworkError)
    expect(connection.get()).toBe('away')
  })

  // A call given up on while the server answers its health check is a slow call, not a
  // server away: the strip said "Can't reach your Roxy server" while the server answered
  // (audit 2026-12-20 WG-13).
  it('given up on while the server answers, says it took too long and leaves the connection alone', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string, init?: RequestInit) =>
        url === '/healthz'
          ? Promise.resolve({ ok: true, status: 200, json: async () => ({ status: 'ok' }) })
          : new Promise<never>((_res, rej) => init?.signal?.addEventListener('abort', () => rej(new DOMException('aborted', 'AbortError')))),
      ),
    )
    const call = api.discoverRequest('tv', 1).catch((e: unknown) => e)
    await vi.advanceTimersByTimeAsync(SLOW_CALL_LIMIT_MS + 1)
    const e = (await call) as Error
    expect(e).toBeInstanceOf(TimedOut)
    expect(e.message).toBe(TOOK_TOO_LONG)
    expect(connection.get()).toBe('ok')
  })

  it('also when the answer began and its body never came', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_url: string, init?: RequestInit) => ({
        ok: true,
        status: 200,
        headers: new Headers({ 'content-type': 'application/json' }),
        text: () => new Promise<string>((_res, rej) => init?.signal?.addEventListener('abort', () => rej(new DOMException('aborted', 'AbortError')))),
      })),
    )
    const call = api.item('x').catch((e) => e)
    await vi.advanceTimersByTimeAsync(CALL_LIMIT_MS)
    expect(await call).toBeInstanceOf(NetworkError)
    expect(connection.get()).toBe('away')
  })

  it('waits longer for the calls that are slow by nature', async () => {
    const fetchMock = silent()
    vi.stubGlobal('fetch', fetchMock)
    let films: unknown = 'waiting'
    api.discoverFilms(1).then(
      () => (films = 'answered'),
      (e) => (films = e),
    )
    let change: unknown = 'waiting'
    api.linkApprove('ABCD').then(
      () => (change = 'answered'),
      (e) => (change = e),
    )
    await vi.advanceTimersByTimeAsync(SLOW_CALL_LIMIT_MS - 1)
    expect(films).toBe('waiting')
    expect(change).toBe('waiting')
    await vi.advanceTimersByTimeAsync(1 + PROBE_LIMIT_MS)
    expect(films).toBeInstanceOf(NetworkError)
    expect(change).toBeInstanceOf(NetworkError)
  })

  it('knows which calls those are', () => {
    expect(callLimitMs('GET', '/v1/items/x')).toBe(CALL_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/home')).toBe(CALL_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/discover/tv/1/films')).toBe(SLOW_CALL_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/listen/find?q=x')).toBe(SLOW_CALL_LIMIT_MS)
    expect(callLimitMs('POST', '/v1/listen/shows')).toBe(SLOW_CALL_LIMIT_MS) // (the podcast's own server is asked)
    for (const quick of ['/v1/listen/items/x/place', '/v1/listen/next', '/v1/listen/choices/x']) expect(callLimitMs('PUT', quick)).toBe(QUICK_CHANGE_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/link/ABCD/wait?secret=s')).toBe(SLOW_CALL_LIMIT_MS)
    // Music Discover's pages wait for the music source; its rows never do.
    expect(callLimitMs('GET', '/v1/music/discover/search?q=x')).toBe(SLOW_CALL_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/music/discover/artists/a-1')).toBe(SLOW_CALL_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/music/discover')).toBe(CALL_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/music/tracks')).toBe(CALL_LIMIT_MS)
    expect(callLimitMs('POST', '/v1/discover/requests')).toBe(SLOW_CALL_LIMIT_MS)
    expect(callLimitMs('PUT', '/v1/settings/arr')).toBe(SLOW_CALL_LIMIT_MS)
    expect(CALL_LIMIT_MS).toBeLessThan(SLOW_CALL_LIMIT_MS)
  })

  // A heart, the Watchlist, watched, Continue Watching: given the 120 s of every change, a
  // hung one looked saved for two minutes (audit 2026-12-20 WG-1). They are given up on at
  // QUICK_CHANGE_LIMIT_MS, as calls that got no answer in time (TimedOut).
  it('gives up on a one-flag change sooner, as one that got no answer in time', async () => {
    vi.stubGlobal('fetch', silent())
    const calls = [api.setFavorite('x', true), api.setPlayed('x', true), api.removeFromContinue('x'), music.favorite('track', 'a', true)].map((c) => c.then(() => 'answered', (e: unknown) => e))
    const outcomes: unknown[] = ['waiting', 'waiting', 'waiting', 'waiting']
    calls.forEach((c, i) => void c.then((o) => (outcomes[i] = o)))
    await vi.advanceTimersByTimeAsync(QUICK_CHANGE_LIMIT_MS - 1)
    expect(outcomes).toEqual(['waiting', 'waiting', 'waiting', 'waiting'])
    await vi.advanceTimersByTimeAsync(1 + PROBE_LIMIT_MS)
    for (const o of outcomes) {
      expect(o).toBeInstanceOf(TimedOut)
      expect(o).toBeInstanceOf(NetworkError) // everything that waits for the server takes it as one
    }
    expect(callLimitMs('DELETE', '/v1/me/continue/x')).toBe(QUICK_CHANGE_LIMIT_MS)
    expect(callLimitMs('GET', '/v1/me/favorite/x')).toBe(CALL_LIMIT_MS)
    expect(QUICK_CHANGE_LIMIT_MS).toBeLessThan(SLOW_CALL_LIMIT_MS)
  })

  it('keeps the code of a refusal the server named', async () => {
    vi.useRealTimers()
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 429, headers: new Headers({ 'content-type': 'application/json' }), json: async () => ({ error: 'too many downloads', code: 'downloads_busy' }) })))
    const e = (await api.item('x').catch((err: unknown) => err)) as ApiError
    // Said in the table's words for its code (docs/api/errors.md); the server's own kept beside them.
    expect([e.status, e.code, e.message, e.serverWords]).toEqual([429, 'downloads_busy', 'Too many downloads are under way. Try again when one has finished.', 'too many downloads'])
  })

  it('leaves no timer behind once a call is answered', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, text: async () => '{"id":"x"}' })))
    const before = vi.getTimerCount()
    await api.item('x')
    expect(vi.getTimerCount()).toBe(before)
  })
})

// A call the page that made it no longer waits for (the sign-in code's wait, held open
// by the server for 25 s): leaving ends it, and that says nothing about the server.
describe('a call whose page is gone', () => {
  beforeEach(() => {
    localStorage.clear()
    session.set(null)
    connection.reset()
  })
  afterEach(() => {
    connection.reset()
    vi.unstubAllGlobals()
  })

  it('ends at once, without the server being taken for away', async () => {
    let sent: AbortSignal | undefined
    vi.stubGlobal(
      'fetch',
      vi.fn((_url: string, init?: RequestInit) => {
        sent = init?.signal ?? undefined
        return new Promise<never>((_res, rej) => init?.signal?.addEventListener('abort', () => rej(new DOMException('aborted', 'AbortError'))))
      }),
    )
    const left = new AbortController()
    const wait = api.linkWait('ABCDEF', 's', left.signal).catch((e) => e)
    left.abort()
    const e = await wait
    expect(sent?.aborted).toBe(true)
    expect(e).not.toBeInstanceOf(NetworkError)
    expect((e as Error).name).toBe('AbortError')
    expect(connection.get()).toBe('ok')
  })
})

// The fallback font is asked for by script; Chinese, Japanese and Korean the way it always
// was (no script named), so the address of that one does not change.
describe('the subtitle fallback font', () => {
  beforeEach(() => {
    localStorage.clear()
    session.set(S)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    session.set(null)
  })

  it('is asked for by the script, with the family the server names', async () => {
    const urls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        urls.push(url)
        return { ok: true, status: 200, headers: new Headers({ 'X-Roxy-Font-Family': 'Noto Sans Arabic' }), arrayBuffer: async () => new Uint8Array([1, 2]).buffer }
      }),
    )
    expect(await api.subtitleFallbackFont('arab')).toEqual({ family: 'Noto Sans Arabic', bytes: new Uint8Array([1, 2]) })
    await api.subtitleFallbackFont('thai')
    await api.subtitleFallbackFont('cjk')
    await api.subtitleFallbackFont()
    expect(urls).toEqual(['/v1/subtitles/fallback-font?script=arab', '/v1/subtitles/fallback-font?script=thai', '/v1/subtitles/fallback-font', '/v1/subtitles/fallback-font'])
  })

  it('asks for a stand-in face by its family and face, signed in, and says when it did not come', async () => {
    const asked: [string, string | undefined][] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        asked.push([url, (init?.headers as Record<string, string> | undefined)?.Authorization])
        return url.includes('Mono') ? { ok: false, status: 404 } : { ok: true, status: 200, arrayBuffer: async () => new Uint8Array([4, 2]).buffer }
      }),
    )
    expect(await api.subtitleStandInFont('Liberation Serif', 'boldItalic')).toEqual(new Uint8Array([4, 2]))
    await expect(api.subtitleStandInFont('Liberation Mono', 'regular')).rejects.toMatchObject({ status: 404 })
    expect(asked).toEqual([
      ['/v1/subtitles/stand-in-font?family=Liberation%20Serif&face=boldItalic', 'Bearer ' + S.token],
      ['/v1/subtitles/stand-in-font?family=Liberation%20Mono&face=regular', 'Bearer ' + S.token],
    ])
  })
})
