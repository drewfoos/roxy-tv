// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const progress = vi.hoisted(() => vi.fn())
const who = vi.hoisted(() => ({ profileId: 'p1' }))
vi.mock('../api/manga', () => ({ manga: { progress } }))
vi.mock('../api/session', () => ({ session: { get: () => who } }))

import { AGAIN_FIRST_MS, PlaceKeeper, SETTLE_MS, afterPlaces, tellUnsent, unsentPlace } from './place'

const down = () => Object.assign(new Error('down'), { status: 0 })
const told = () => progress.mock.calls.map((c) => [c[0], c[1]])

beforeEach(() => {
  vi.useFakeTimers()
  localStorage.clear()
  who.profileId = 'p1'
  progress.mockReset().mockResolvedValue({ saved: true })
})
afterEach(() => vi.useRealTimers())

describe('the place in a volume', () => {
  it('is told once the pages stop turning, not for each page', async () => {
    const k = new PlaceKeeper('v', 100)
    k.reached(1)
    await vi.advanceTimersByTimeAsync(SETTLE_MS / 2)
    k.reached(2)
    k.reached(3)
    await vi.advanceTimersByTimeAsync(SETTLE_MS)
    expect(told()).toEqual([['v', 3]])
    expect(unsentPlace('v')).toBeNull()
    k.close()
  })

  it('is told for the one who read it, whoever is there by then', async () => {
    const k = new PlaceKeeper('v', 100)
    k.reached(3)
    who.profileId = 'p2'
    await vi.advanceTimersByTimeAsync(SETTLE_MS)
    expect(progress.mock.calls.map((c) => [c[1], c[3]])).toEqual([[3, 'p1']])
    who.profileId = 'p1'
    expect(unsentPlace('v')).toBeNull()
    k.close()
  })

  it('kept from before is told for the one who read it, also when another one is chosen meanwhile', async () => {
    progress.mockRejectedValue(down())
    for (const id of ['v', 'w']) {
      const k = new PlaceKeeper(id, 100)
      k.reached(5)
      k.close()
    }
    await vi.advanceTimersByTimeAsync(0)
    progress.mockReset().mockImplementation(async () => {
      who.profileId = 'p2'
      return { saved: true }
    })
    await tellUnsent()
    expect(progress.mock.calls.map((c) => [c[0], c[3]])).toEqual([['v', 'p1'], ['w', 'p1']])
    who.profileId = 'p1'
    expect([unsentPlace('v'), unsentPlace('w')]).toEqual([null, null])
  })

  it('is told at once on the last page, and when the reader closes', async () => {
    const k = new PlaceKeeper('v', 10)
    k.reached(9)
    await vi.advanceTimersByTimeAsync(0)
    expect(told()).toEqual([['v', 9]])
    k.reached(4)
    k.close()
    expect(told()).toEqual([['v', 9], ['v', 4]])
  })

  it('stays in the browser while the server is away, says so once, and is told again', async () => {
    const trouble = vi.fn()
    progress.mockRejectedValue(down())
    const k = new PlaceKeeper('v', 100, trouble)
    k.reached(5)
    await vi.advanceTimersByTimeAsync(SETTLE_MS + AGAIN_FIRST_MS)
    expect(progress.mock.calls.length).toBe(2)
    expect(trouble.mock.calls).toEqual([[true]])
    expect(unsentPlace('v')?.page).toBe(5)
    progress.mockResolvedValue({ saved: true })
    await vi.advanceTimersByTimeAsync(AGAIN_FIRST_MS * 2)
    expect(trouble.mock.calls).toEqual([[true], [false]])
    expect(unsentPlace('v')).toBeNull()
    k.close()
  })

  it('is not asked for ever when the volume is gone', async () => {
    progress.mockRejectedValue(Object.assign(new Error('gone'), { status: 404 }))
    const k = new PlaceKeeper('v', 100)
    k.reached(5)
    await vi.advanceTimersByTimeAsync(120_000)
    expect(progress).toHaveBeenCalledTimes(1)
    expect(unsentPlace('v')).toBeNull()
    k.close()
  })

  it('left behind by a closed tab is told with the time it was reached, before a page shows it', async () => {
    progress.mockRejectedValue(down())
    const k = new PlaceKeeper('v', 100)
    const at = Date.now()
    k.reached(7)
    k.close()
    await vi.advanceTimersByTimeAsync(60_000)
    progress.mockReset().mockResolvedValue({ saved: true })
    const order: string[] = []
    progress.mockImplementation(async () => void order.push('told'))
    await afterPlaces(async () => void order.push('read'))
    expect(order).toEqual(['told', 'read'])
    expect(progress.mock.calls[0]).toEqual(['v', 7, new Date(at), 'p1'])
  })

  it("is one profile's: another one's visit does not tell it as its own", async () => {
    progress.mockRejectedValue(down())
    const k = new PlaceKeeper('v', 100)
    k.reached(7)
    k.close()
    await vi.advanceTimersByTimeAsync(0)
    progress.mockClear()
    who.profileId = 'p2'
    await tellUnsent()
    expect(progress).not.toHaveBeenCalled()
    who.profileId = 'p1'
    expect(unsentPlace('v')?.page).toBe(7)
  })
})
