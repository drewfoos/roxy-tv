// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

// Where a viewer got to, as the server is told it: a report it does not take is kept and
// sent again until it is, with the age it has by then (audit 2026-12-20 WP-1).
const api = vi.hoisted(() => ({ progress: vi.fn(async (..._a: unknown[]) => undefined) }))
vi.mock('../api/client', () => ({ api }))

import { connection } from '../api/connection'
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

describe('what the player says while its place is not saved', () => {
  it('has the reference when the server gave one, and says playback goes on', () => {
    expect(placeNotSaved(refused('0fbb5793'))).toBe("Roxy can't save your place right now (reference 0fbb5793). Playback goes on, and Roxy keeps trying.")
    expect(placeNotSaved(Object.assign(new Error('item not found'), { status: 404 }))).toBe("Roxy can't save your place right now. Item not found. Playback goes on, and Roxy keeps trying.")
    expect(placeNotSaved(Object.assign(new Error('x'), { status: 0, name: 'TimedOut' }))).toBe("Roxy isn't answering when asked to save your place. Playback goes on, and Roxy keeps trying.")
  })
})
