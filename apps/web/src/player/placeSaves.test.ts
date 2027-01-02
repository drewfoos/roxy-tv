// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

// Where a viewer got to, as the server is told it: a report it does not take is kept and
// sent again until it is, with the age it has by then (audit 2026-12-20 WP-1).
const api = vi.hoisted(() => ({ progress: vi.fn(async (..._a: unknown[]) => undefined) }))
vi.mock('../api/client', () => ({ api }))

import { connection } from '../api/connection'
import { session } from '../api/session'
import { toast } from '../music/toast'
import { KEEP_MS, placeNotSaved, placeSaves, RETRY_EVERY_MS, RETRY_FIRST_MS, type Place } from './placeSaves'

const refused = (ref = 'disk1') => Object.assign(new Error(`Something went wrong on the server (reference ${ref}). The server's log says what.`), { status: 500 })
const place = (over: Partial<Place> = {}): Place => ({ itemId: 'film', title: 'Direct', positionMs: 87_000, state: 'playing', reachedAt: Date.now(), sourceId: 'src', durationMs: 180_000, ...over })
/** [position, ageMs, state] of each report sent. */
const sent = () => api.progress.mock.calls.map((c) => [c[1], c[4], c[7]])

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(1_000_000)
  placeSaves.reset()
  connection.reset()
  api.progress.mockReset().mockImplementation(async () => undefined)
})
afterEach(() => {
  placeSaves.reset()
  connection.reset()
  vi.useRealTimers()
  document.querySelectorAll('.mtoast').forEach((t) => t.remove())
})

const SESSION = { token: 't', userId: 'u', userName: 'alice', isAdmin: false, profileId: 'p', profileName: 'Alice', profileHasAvatar: false, profileAvatarKey: '' }
/** [profile, position] of each report sent. */
const sentFor = () => api.progress.mock.calls.map((c) => [c[9], c[1]])

describe('who watched', () => {
  afterEach(() => session.set(null))

  it('a place sent again after another profile was chosen is still the one who watched it', async () => {
    session.set(SESSION)
    api.progress.mockRejectedValue(refused())
    await placeSaves.send(place())
    session.set({ ...SESSION, profileId: 'q', profileName: 'Bo' })
    await vi.advanceTimersByTimeAsync(RETRY_FIRST_MS)
    expect(sentFor()).toEqual([['p', 87_000], ['p', 87_000]])
  })

  it('each keeps a place of its own in the same title, and hears only of that', async () => {
    const heard: boolean[] = []
    const off = placeSaves.listen((_, o) => heard.push(o.taken))
    session.set(SESSION)
    api.progress.mockRejectedValue(refused())
    await placeSaves.send(place())
    session.set({ ...SESSION, profileId: 'q', profileName: 'Bo' })
    expect(placeSaves.kept('film')).toBeNull()
    api.progress.mockImplementation(async (...a: unknown[]) => { if (a[9] === 'p') throw refused() })
    await placeSaves.send(place({ positionMs: 5_000, reachedAt: Date.now() + 1 }))
    api.progress.mockClear().mockImplementation(async () => undefined)
    heard.length = 0
    await vi.advanceTimersByTimeAsync(RETRY_FIRST_MS)
    expect(sentFor(), 'the first one\'s is not let go of for the other\'s').toEqual([['p', 87_000]])
    expect(heard).toEqual([])
    off()
  })
})

describe('a place the server does not take', () => {
  it('is kept and sent again soon, then every few seconds, with its age grown, until it is taken', async () => {
    api.progress.mockRejectedValue(refused())
    expect(await placeSaves.send(place())).toBe(false)
    expect(placeSaves.kept('film')?.positionMs).toBe(87_000)
    await vi.advanceTimersByTimeAsync(RETRY_FIRST_MS)
    await vi.advanceTimersByTimeAsync(RETRY_EVERY_MS)
    expect(sent()).toEqual([
      [87_000, 0, 'playing'],
      [87_000, RETRY_FIRST_MS, 'playing'],
      [87_000, RETRY_FIRST_MS + RETRY_EVERY_MS, 'playing'],
    ])
    api.progress.mockImplementation(async () => undefined)
    await vi.advanceTimersByTimeAsync(RETRY_EVERY_MS)
    expect(placeSaves.kept('film')).toBeNull()
    api.progress.mockClear()
    await vi.advanceTimersByTimeAsync(RETRY_EVERY_MS * 3)
    expect(sent(), 'nothing more once it was taken').toEqual([])
  })

  it('keeps the newest place of a title, and lets an older one go when a newer one is taken', async () => {
    api.progress.mockRejectedValue(refused())
    await placeSaves.send(place({ positionMs: 60_000, reachedAt: Date.now() - 5000 }))
    await placeSaves.send(place({ positionMs: 70_000 }))
    expect(placeSaves.kept('film')?.positionMs).toBe(70_000)
    api.progress.mockImplementation(async () => undefined)
    await placeSaves.send(place({ positionMs: 80_000, reachedAt: Date.now() + 1 }))
    expect(placeSaves.kept('film')).toBeNull()
  })

  it('is sent at once when the server is back', async () => {
    api.progress.mockRejectedValue(Object.assign(new Error("Can't reach your Roxy server"), { status: 0 }))
    await placeSaves.send(place())
    api.progress.mockImplementation(async () => undefined)
    api.progress.mockClear()
    connection.failed()
    connection.answered()
    await vi.advanceTimersByTimeAsync(0)
    expect(sent()).toEqual([[87_000, 0, 'playing']])
    expect(placeSaves.kept('film')).toBeNull()
  })

  it('is let go after a while', async () => {
    api.progress.mockRejectedValue(refused())
    await placeSaves.send(place())
    await vi.advanceTimersByTimeAsync(KEEP_MS + RETRY_EVERY_MS * 2)
    expect(placeSaves.kept('film')).toBeNull()
  })

  it('one the player closed on says so itself, once', async () => {
    api.progress.mockRejectedValue(refused())
    await placeSaves.send(place({ state: 'stopped' }))
    expect(toast.text()).toBe("Your place in \"Direct\" isn't saved yet. Something went wrong on the server (reference disk1). The server's log says what. Roxy keeps trying for a few minutes.")
    document.querySelectorAll('.mtoast').forEach((t) => t.remove())
    await vi.advanceTimersByTimeAsync(RETRY_FIRST_MS)
    expect(toast.text()).toBeNull()
  })

  it('one the player closed on says so also when places from while it played were kept already', async () => {
    api.progress.mockRejectedValue(refused())
    await placeSaves.send(place({ positionMs: 60_000, reachedAt: Date.now() - 2000 }))
    expect(toast.text()).toBeNull()
    await placeSaves.send(place({ state: 'stopped' }))
    expect(toast.text()).toContain('Your place in "Direct" isn\'t saved yet.')
    expect(placeSaves.kept('film')?.state).toBe('stopped')
  })

  it('tells whoever listens what became of each report, the tries again too', async () => {
    const seen: string[] = []
    const stop = placeSaves.listen((id, o) => seen.push(id + ':' + (o.taken ? 'taken' : 'not')))
    api.progress.mockRejectedValueOnce(refused())
    await placeSaves.send(place())
    await vi.advanceTimersByTimeAsync(RETRY_FIRST_MS)
    expect(seen).toEqual(['film:not', 'film:taken'])
    stop()
  })
})

describe('reports on a slow line', () => {
  /** Each report's answer, given when the test says so. */
  const answers: ((ok: boolean) => void)[] = []
  beforeEach(() => {
    answers.length = 0
    api.progress.mockImplementation(() => new Promise((yes, no) => answers.push((ok) => (ok ? yes(undefined) : no(refused())))))
  })

  it('go one at a time: the newest place waits for the answer, and has the age it has by then', async () => {
    const first = placeSaves.send(place({ positionMs: 60_000 }))
    await vi.advanceTimersByTimeAsync(2000)
    const second = placeSaves.send(place({ positionMs: 62_000 }))
    await vi.advanceTimersByTimeAsync(3000)
    const last = placeSaves.send(place({ positionMs: 170_000, state: 'stopped' }))
    // (Sent now, it could arrive before the first, which would then count as the newer.)
    expect(sent()).toEqual([[60_000, 0, 'playing']])
    await vi.advanceTimersByTimeAsync(4000)
    answers[0](true)
    expect(await first).toBe(true)
    await vi.advanceTimersByTimeAsync(0)
    expect(sent(), 'the newest only, four seconds old').toEqual([[60_000, 0, 'playing'], [170_000, 4000, 'stopped']])
    answers[1](true)
    expect(await second).toBe(true)
    expect(await last).toBe(true)
    // Nothing is on its way: the next goes at once.
    void placeSaves.send(place({ positionMs: 63_000 }))
    expect(sent()).toHaveLength(3)
  })

  it('of two titles do not wait for each other', () => {
    void placeSaves.send(place())
    void placeSaves.send(place({ itemId: 'other', positionMs: 5000 }))
    expect(sent()).toHaveLength(2)
  })

  it('a kept place is not tried again while a newer one is on its way, and goes on being tried if that is not taken', async () => {
    const first = placeSaves.send(place({ positionMs: 60_000 }))
    answers[0](false)
    expect(await first).toBe(false)
    void placeSaves.send(place({ positionMs: 70_000 }))
    await vi.advanceTimersByTimeAsync(RETRY_FIRST_MS + RETRY_EVERY_MS)
    expect(sent().map((s) => s[0])).toEqual([60_000, 70_000])
    answers[1](false)
    await vi.advanceTimersByTimeAsync(RETRY_EVERY_MS)
    expect(sent().map((s) => s[0])).toEqual([60_000, 70_000, 70_000])
  })

  it('the last place goes at once when the page is closed, and what waited too', async () => {
    void placeSaves.send(place({ positionMs: 60_000 }))
    void placeSaves.send(place({ positionMs: 62_000 }))
    window.dispatchEvent(new Event('pagehide'))
    void placeSaves.send(place({ positionMs: 63_000, state: 'stopped' }))
    expect(sent().map((s) => s[0])).toEqual([60_000, 62_000, 63_000])
    // A page brought back (the browser kept it) goes on as before.
    window.dispatchEvent(new Event('pageshow'))
    for (const a of answers) a(true)
    await vi.advanceTimersByTimeAsync(0)
    void placeSaves.send(place({ positionMs: 64_000 }))
    void placeSaves.send(place({ positionMs: 65_000 }))
    expect(sent()).toHaveLength(4)
  })
})

describe('what the player says while its place is not saved', () => {
  it('has the reference when the server gave one, and says playback goes on', () => {
    expect(placeNotSaved(refused('0fbb5793'))).toBe("Roxy can't save your place right now (reference 0fbb5793). Playback goes on, and Roxy keeps trying.")
    expect(placeNotSaved(Object.assign(new Error('item not found'), { status: 404 }))).toBe("Roxy can't save your place right now. Item not found. Playback goes on, and Roxy keeps trying.")
    expect(placeNotSaved(Object.assign(new Error('x'), { status: 0, name: 'TimedOut' }))).toBe("Roxy isn't answering when asked to save your place. Playback goes on, and Roxy keeps trying.")
  })
})
