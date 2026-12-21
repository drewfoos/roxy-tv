// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { tick, type MusicTrack } from '../api/music'
import type { DiscoverCard, DiscoverGet, GetState } from '../api/musicDiscover'
import { session } from '../api/session'
import { GETS_LATER_MS, GETS_POLL_MS, gets, pollAfter } from './gets'
import { player } from './player'
import { toast } from './toast'

const S = { token: 't', userId: 'u', userName: 'drew', isAdmin: false, profileId: 'p', profileName: 'Drew', profileHasAvatar: false, profileAvatarKey: '' }
const track = (id: string): MusicTrack => ({ id, title: 'Song ' + id, artist: 'A', artistId: 'a', durationMs: 1000, container: 'opus', codec: 'opus', lossless: false, size: 1, favorite: false, playCount: 0, addedAt: '' })
const card = (name: string): DiscoverCard => ({ kind: 'song', ref: 's-' + name, key: 'k-' + name, title: name, artists: [{ name: 'Zed', ref: 'a-zed' }], album: { title: 'Fruit' }, seconds: 180, art: 'p-' + name })
const get = (name: string, state: GetState, over: Partial<DiscoverGet> = {}): DiscoverGet => ({ id: 'g-' + name, ref: 's-' + name, key: 'k-' + name, title: name, artist: 'Zed', state, createdAt: '', updatedAt: state, ...over })

/** The stand-in server: the profile's gets as it has them, and what it was asked. */
let server: { gets: DiscoverGet[]; calls: { method: string; url: string; body?: unknown }[]; refuse: { status: number; body: unknown } | null; hold: ((go: () => void) => void) | null }
const asked = (method: string, path: string) => server.calls.filter((c) => c.method === method && c.url === path).length
const wait = (ms: number) => vi.advanceTimersByTimeAsync(ms)

beforeEach(() => {
  vi.useFakeTimers()
  server = { gets: [], calls: [], refuse: null, hold: null }
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: { method?: string; body?: string }) => {
      const method = init?.method ?? 'GET'
      const body = init?.body ? JSON.parse(init.body) : undefined
      server.calls.push({ method, url, body })
      // A list is the list as it was when it was asked for, however late its answer comes.
      const listed = { status: 200, body: { gets: server.gets, limits: { atOnce: 3, perDay: 50, underWay: server.gets.length, today: server.gets.length } } }
      const act = () => {
        let a: { status: number; body: unknown } = listed
        if (server.refuse && method === 'POST') a = server.refuse
        else if (method === 'POST') {
          const made = get((body as { ref: string }).ref.slice(2), 'queued')
          server.gets = [made, ...server.gets.filter((g) => g.id !== made.id)]
          a = { status: 202, body: made }
        } else if (method === 'DELETE') {
          server.gets = server.gets.filter((g) => !url.endsWith('/' + g.id))
          a = { status: 204, body: null }
        }
        return { ok: a.status < 400, status: a.status, headers: { get: () => 'application/json' }, json: async () => a.body, text: async () => (a.body == null ? '' : JSON.stringify(a.body)) }
      }
      const hold = server.hold
      return hold ? new Promise((resolve) => hold(() => resolve(act()))) : Promise.resolve(act())
    }),
  )
  localStorage.clear()
  session.set(S)
  gets.reset()
})
afterEach(() => {
  gets.reset()
  document.querySelector('.mtoast')?.remove()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('when the gets are asked about', () => {
  it('is every few seconds while one waits or is fetched, once a minute while all are held back, and not at all otherwise', () => {
    expect(pollAfter([])).toBe(0)
    expect(pollAfter([get('a', 'done'), get('b', 'failed'), get('c', 'found')])).toBe(0)
    expect(pollAfter([get('a', 'later')])).toBe(GETS_LATER_MS)
    expect(pollAfter([get('a', 'later'), get('b', 'queued')])).toBe(GETS_POLL_MS)
    expect(pollAfter([get('a', 'fetching')])).toBe(GETS_POLL_MS)
    expect(GETS_POLL_MS).toBeLessThan(GETS_LATER_MS)
  })
})

describe('a get from the press to the song', () => {
  it('asks for the song with what its card shows, follows it, and says once that it arrived, with Play', async () => {
    const played = vi.spyOn(player, 'playTracks').mockImplementation(() => undefined)
    expect(await gets.ask(card('Pear'))).toBe(true)
    expect(server.calls[0]).toEqual({ method: 'POST', url: '/v1/music/discover/gets', body: { ref: 's-Pear', title: 'Pear', artists: ['Zed'], album: 'Fruit', seconds: 180, art: 'p-Pear' } })
    expect(gets.of('k-Pear')?.state).toBe('queued')
    // Nothing is asked before its turn, and then every few seconds.
    expect(asked('GET', '/v1/music/discover/gets')).toBe(0)
    await wait(GETS_POLL_MS)
    expect(asked('GET', '/v1/music/discover/gets')).toBe(1)
    server.gets = [get('Pear', 'fetching', { progress: 0.5 })]
    await wait(GETS_POLL_MS)
    expect(gets.of('k-Pear')).toMatchObject({ state: 'fetching', progress: 0.5 })
    expect(toast.text()).toBeNull()
    // It arrived.
    server.gets = [get('Pear', 'done', { trackId: 't1', track: track('t1') })]
    await wait(GETS_POLL_MS)
    expect(gets.of('k-Pear')?.state).toBe('done')
    expect(toast.text()).toBe('Pear is in your library')
    expect(toast.button()?.textContent).toBe('Play')
    toast.button()!.click()
    expect(played).toHaveBeenCalledWith([track('t1')], 0, { shuffle: false })
    expect(toast.text()).toBeNull()
    // Nothing is under way: nothing more is asked, however long the page stays.
    const before = server.calls.length
    await wait(10 * GETS_LATER_MS)
    expect(server.calls.length).toBe(before)
    // And it is not said again when the list is read again.
    gets.seen(server.gets, undefined, tick())
    expect(toast.text()).toBeNull()
  })

  it('asks once a minute while the source holds every get back', async () => {
    server.gets = [get('Plum', 'later', { retryAt: '2026-12-19T23:00:00Z' })]
    gets.seen(server.gets, undefined, tick())
    await wait(GETS_POLL_MS * 3)
    expect(asked('GET', '/v1/music/discover/gets')).toBe(0)
    await wait(GETS_LATER_MS)
    expect(asked('GET', '/v1/music/discover/gets')).toBe(1)
  })

  it('asks nothing while nobody looks at the tab', async () => {
    await gets.ask(card('Pear'))
    const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true)
    await wait(GETS_POLL_MS * 5)
    expect(asked('GET', '/v1/music/discover/gets')).toBe(0)
    hidden.mockReturnValue(false)
    await wait(GETS_POLL_MS)
    expect(asked('GET', '/v1/music/discover/gets')).toBe(1)
  })

  it('says why a get failed, and nothing of one that had ended before this page knew of it', async () => {
    // Ended before the page was opened: old news.
    gets.seen([get('Old', 'failed', { message: 'The source could not find this song.' }), get('Had', 'done', { track: track('t0') })], undefined, tick())
    expect(toast.text()).toBeNull()
    await gets.ask(card('Pear'))
    server.gets = [get('Pear', 'failed', { reason: 'not_found', message: 'The source could not find this song.' })]
    await wait(GETS_POLL_MS)
    expect(toast.text()).toBe('Pear: The source could not find this song.')
    expect(toast.button()).toBeNull()
  })

  // A word of the source's own was shown as it came: "Pear: an error in the helper
  // (TypeError)" (audit 2026-12-20 WG-15).
  it('says a failure the source named in its own word plainly', async () => {
    await gets.ask(card('Pear'))
    server.gets = [get('Pear', 'failed', { reason: 'helper_crashed', message: 'an error in the helper (TypeError)' })]
    await wait(GETS_POLL_MS)
    expect(toast.text()).toBe("Pear: It couldn't be fetched. The source had a problem.")
  })

  it('says the server\'s own words when a song may not be asked for, and has the list read again', async () => {
    server.refuse = { status: 429, body: { error: '3 songs are being fetched for you already. Wait for one to arrive.', code: 'too_many_gets', limit: 'at_once' } }
    expect(await gets.ask(card('Pear'))).toBe(false)
    expect(toast.text()).toBe('3 songs are being fetched for you already. Wait for one to arrive.')
    expect(gets.of('k-Pear')).toBeUndefined()
    await wait(0)
    expect(asked('GET', '/v1/music/discover/gets')).toBe(1)
  })
})

describe('whose word is the later one', () => {
  it('leaves a list that was asked for before a press here (it does not know of the press)', async () => {
    const before = tick() // a page's rows, asked for...
    await gets.ask(card('Pear')) // ...and a press whose answer came first
    gets.seen([], undefined, before)
    expect(gets.of('k-Pear')?.state).toBe('queued')
    // A list asked for after the press is the newer word.
    gets.seen([get('Pear', 'fetching')], undefined, tick())
    expect(gets.of('k-Pear')?.state).toBe('fetching')
  })

  it('leaves an answer on its way when a get is given up, and asks again in its turn', async () => {
    await gets.ask(card('Pear'))
    let go = () => {}
    server.hold = (g) => (go = g)
    await wait(GETS_POLL_MS) // the list is asked for, and held on its way
    server.hold = null
    await gets.giveUp(gets.of('k-Pear')!)
    expect(asked('DELETE', '/v1/music/discover/gets/g-Pear')).toBe(1)
    expect(gets.of('k-Pear')).toBeUndefined()
    // The held answer comes: the list as it was before the giving up, with the get in it.
    go()
    await wait(0)
    expect(gets.of('k-Pear')).toBeUndefined()
  })

  it('is another profile\'s when the profile is another: nothing of the one before is kept, or said', async () => {
    await gets.ask(card('Pear'))
    session.set({ ...S, profileId: 'p2' })
    expect(gets.of('k-Pear')).toBeUndefined()
    expect(gets.list()).toEqual([])
    server.gets = [get('Pear', 'done', { track: track('t1') })]
    await wait(GETS_LATER_MS)
    expect(toast.text()).toBeNull()
    expect(asked('GET', '/v1/music/discover/gets')).toBe(0)
  })

  it('keeps a get as it is while nothing of it changed (whoever draws it is not drawn again)', async () => {
    await gets.ask(card('Pear'))
    const was = gets.of('k-Pear')
    server.gets = [get('Pear', 'queued')]
    await wait(GETS_POLL_MS)
    expect(gets.of('k-Pear')).toBe(was)
    server.gets = [get('Pear', 'fetching')]
    await wait(GETS_POLL_MS)
    expect(gets.of('k-Pear')).not.toBe(was)
  })
})
