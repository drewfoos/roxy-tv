// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, call, errorOfAnswer, NetworkError } from './client'
import { connection } from './connection'
import { session } from './session'
import { CODE_WORDS, CUT_SHORT, NOT_ROXY, SERVER, splitReference, wordsFor } from './words'

// The one table of every code and its words (docs/api/errors.md, written with the server
// in round 1 of the error work). The web says the table's words for each: read from the
// document itself, as the picture widths are read from the server's Go file.
// (Read from the web app's folder: under jsdom a module's own address is not a file's.)
const doc = readFileSync(resolve(process.cwd(), '../../docs/api/errors.md'), 'utf8')

/** Each row of the document's code tables: its code, and what it says a client says. */
function rows(): { code: string; says: string }[] {
  const out: { code: string; says: string }[] = []
  let saysAt = -1
  for (const line of doc.split('\n')) {
    if (!line.startsWith('|')) {
      saysAt = -1
      continue
    }
    const cells = line.split('|').slice(1, -1).map((c) => c.trim())
    if (cells[0] === 'Code') {
      saysAt = cells.indexOf('What a client says')
      continue
    }
    const code = /^`([a-z_]+)`$/.exec(cells[0])?.[1]
    if (code && saysAt > 0) out.push({ code, says: cells[saysAt] })
  }
  return out
}

describe('the words for every code', () => {
  afterEach(() => session.set(null))

  it('has words for every code the document lists, and none it does not', () => {
    const listed = rows().map((r) => r.code)
    expect(listed.length).toBeGreaterThan(50)
    expect([...listed].sort()).toEqual(Object.keys(CODE_WORDS).sort())
  })

  it('says the document\'s words', () => {
    const facts = { upstream: 'sonarr', retryAfterSec: 30, serverWords: 'the server says so' }
    for (const { code, says } of rows()) {
      const said = CODE_WORDS[code]
      if (said === SERVER) {
        expect(says, code).toMatch(/server's `error`|Nothing/)
        continue
      }
      // The sentences the row quotes, with its placeholders as a person reads them.
      const quoted = [...says.matchAll(/"([^"]+)"/g)].map((m) => m[1].replace('{Service}', 'Sonarr').replace('{wait}', '30 seconds').replace('{ doing X}', ''))
      const shown = typeof said === 'string' ? said : said(facts, false)
      // "as `rate_limited`": the same words as that row's.
      const as = /as `([a-z_]+)`/.exec(says)?.[1]
      if (!quoted.length && as) {
        expect(shown, code).toBe(CODE_WORDS[as])
        continue
      }
      expect(quoted, `${code}: ${says}`).toContain(shown)
    }
  })

  it('gives an admin the words an admin can act on where the table has them', () => {
    expect(wordsFor(503, 'discover_not_set_up', {}, false)).toBe("Discover isn't set up on this server yet.")
    expect(wordsFor(503, 'discover_not_set_up', {}, true)).toBe('Discover needs a TMDB key: add one under Account → Server.')
    expect(wordsFor(502, 'upstream_away', { upstream: 'radarr', ref: 'ab12cd34' }, true)).toBe("Radarr isn't answering. Check its address under Account → Server. Reference ab12cd34.")
    expect(wordsFor(502, 'upstream_error', { upstream: 'sonarr', serverWords: 'sonarr refused it', detail: 'Folder is not writable' }, true)).toBe('Sonarr refused it. Folder is not writable.')
    expect(wordsFor(502, 'upstream_error', { upstream: 'sonarr', serverWords: 'sonarr refused it', detail: 'Folder is not writable', ref: 'r1r1' }, false)).toBe("Sonarr couldn't do this. The server's owner can see why. Reference r1r1.")
  })

  it('says a refusal with no code in the server\'s words, and a failure with none as Roxy\'s problem', () => {
    expect(wordsFor(400, '', { serverWords: 'a profile name is required' })).toBe('A profile name is required.')
    expect(wordsFor(500, '', { serverWords: 'database is locked', ref: 'beef0001' })).toBe('Roxy had a problem. Try again in a moment. Reference beef0001.')
    // A code this web does not know yet: the server's words.
    expect(wordsFor(409, 'something_new', { serverWords: 'Something new happened.' })).toBe('Something new happened.')
  })

  it('keeps the reference apart for a place that shows it small', () => {
    expect(splitReference('Roxy had a problem. Try again in a moment. Reference 6004615f.')).toEqual({ words: 'Roxy had a problem. Try again in a moment.', ref: '6004615f' })
    expect(splitReference('No reference here.')).toEqual({ words: 'No reference here.', ref: null })
  })
})

describe('an error answer', () => {
  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
    connection.reset()
    session.set(null)
  })

  const answer = (status: number, body: unknown, headers: Record<string, string> = {}) => ({
    ok: status < 400,
    status,
    headers: new Headers({ 'content-type': 'application/json', ...headers }),
    json: async () => body,
    text: async () => JSON.stringify(body),
  })

  it('is read with its code, its reference and its wait, from the body or the headers', () => {
    const e = errorOfAnswer(503, new Headers({ 'Retry-After': '10', 'X-Roxy-Ref': 'cafe0042', 'X-Roxy-Code': 'conversions_full' }), null)
    expect([e.code, e.ref, e.retryAfterSec]).toEqual(['conversions_full', 'cafe0042', 10])
    expect(e.message).toBe('The server is converting as many videos as it can. Try again when one ends, or choose Original quality. Reference cafe0042.')
    // A header that is not in its own shape is not taken (a proxy's, a stand-in's).
    const odd = errorOfAnswer(500, new Headers({ 'X-Roxy-Code': 'application/json', 'X-Roxy-Ref': 'a b', 'Retry-After': 'soon' }), { error: 'x' })
    expect([odd.code, odd.ref, odd.retryAfterSec]).toEqual(['', '', undefined])
  })

  it('that is not JSON is not Roxy\'s: its page is not said (it read "500 POST /v1/music/playlists")', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 500, headers: new Headers({ 'content-type': 'text/html' }), json: async () => { throw new SyntaxError('<html>') } })))
    const e = (await api.item('x').catch((x: unknown) => x)) as ApiError
    expect(e).toBeInstanceOf(ApiError)
    expect(e.message).toBe(NOT_ROXY)
    expect(e.message).not.toMatch(/500|POST|\/v1/)
  })

  it('of a title the library no longer has says so in words, not "item not found" (WG-15)', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => answer(404, { error: 'item not found' })))
    const e = (await api.item('x').catch((x: unknown) => x)) as ApiError
    expect(e.message).toBe("This title isn't in the library any more.")
  })

  it('cut short is said as such, not as the browser\'s JSON error (WG-6)', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, headers: new Headers({ 'content-type': 'application/json' }), text: async () => '{"items":[{"id' })))
    const e = (await api.item('x').catch((x: unknown) => x)) as ApiError
    expect(e.message).toBe(CUT_SHORT)
    expect(e.message).not.toMatch(/JSON|position/)
  })

  it('whose body stops coming is no answer: the server is looked for (WG-6)', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: true, status: 200, headers: new Headers({ 'content-type': 'application/json' }), text: async () => { throw new TypeError('Failed to fetch') } })))
    const e = (await api.item('x').catch((x: unknown) => x)) as ApiError
    expect(e).toBeInstanceOf(NetworkError)
    expect(e.message).not.toMatch(/Failed to fetch/)
    expect(connection.get()).toBe('away')
  })

  // "too many requests; slow down" was a page's error (WG-15): the server named the wait,
  // and asking again after it is what the document says a client does, quietly.
  it('of too many requests is asked again after its wait, and said only when that fails too', async () => {
    vi.useFakeTimers()
    let n = 0
    const fetchMock = vi.fn(async () => (++n === 1 ? answer(429, { error: 'too many requests; slow down', code: 'rate_limited' }, { 'Retry-After': '1' }) : answer(200, { id: 'x', title: 'Long' })))
    vi.stubGlobal('fetch', fetchMock)
    const call = api.item('x')
    await vi.advanceTimersByTimeAsync(1000)
    await expect(call).resolves.toMatchObject({ title: 'Long' })
    expect(fetchMock).toHaveBeenCalledTimes(2)

    n = 0
    const always = vi.fn(async () => answer(429, { error: 'too many requests; slow down', code: 'rate_limited' }, { 'Retry-After': '1' }))
    vi.stubGlobal('fetch', always)
    const failing = api.item('x').catch((x: unknown) => x)
    await vi.advanceTimersByTimeAsync(3000)
    const e = (await failing) as ApiError
    expect(always).toHaveBeenCalledTimes(3)
    expect(e.message).toBe('Roxy is getting too many requests from this device. Try again in a moment.')
  })

  it('asked again after its wait it is still for the profile that made it, with another one there by then', async () => {
    vi.useFakeTimers()
    const one = { token: 't', userId: 'u', userName: 'alice', isAdmin: false, profileId: 'p', profileName: 'Alice', profileHasAvatar: false, profileAvatarKey: '' }
    session.set(one)
    const named: unknown[] = []
    vi.stubGlobal('fetch', vi.fn(async (_: string, init: RequestInit) => {
      named.push((init.headers as Record<string, string>)['X-Roxy-Profile'])
      return named.length === 1 ? answer(429, { error: 'too many requests; slow down', code: 'rate_limited' }, { 'Retry-After': '1' }) : answer(200, {})
    }))
    const put = call.put('/v1/me/favorite/x')
    await vi.advanceTimersByTimeAsync(500)
    session.set({ ...one, profileId: 'q', profileName: 'Bo' })
    await vi.advanceTimersByTimeAsync(500)
    await put
    expect(named).toEqual(['p', 'p'])
    session.set(null)
  })

  it('of a wrong password is never asked again by itself, and says the wait', async () => {
    const fetchMock = vi.fn(async () => answer(429, { error: 'Too many wrong passwords. Try again in 30 seconds.', code: 'too_many_wrong_passwords' }, { 'Retry-After': '30' }))
    vi.stubGlobal('fetch', fetchMock)
    const e = (await api.login('drew', 'x').catch((x: unknown) => x)) as ApiError
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(e.message).toBe('Too many wrong passwords. Try again in 30 seconds.')
  })
})
