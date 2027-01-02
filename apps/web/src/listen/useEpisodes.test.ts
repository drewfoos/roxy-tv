import { describe, expect, it } from 'vitest'
import type { ListenItem } from '../api/listen'
import { joined } from './useEpisodes'

const some = (from: number, to: number): ListenItem[] => Array.from({ length: to - from }, (_, i) => ({ id: `e${from + i}`, kind: 'episode', title: `Episode ${from + i}` }))

describe('a show\u2019s episodes, a part at a time', () => {
  it('goes on behind what is there, to the end', () => {
    const one = joined(some(0, 50), { episodes: some(50, 100), total: 130 })
    expect([one.list.length, one.total]).toEqual([100, 130])
    const end = joined(one.list, { episodes: some(100, 130), total: 130 })
    expect([end.list.length, end.total]).toEqual([130, 130])
  })

  it('draws none twice when a new one came meanwhile, and still has an end', () => {
    // A new one in front: everything else is one further on, and the server counts 131.
    const one = joined(some(0, 50), { episodes: some(49, 99), total: 131 })
    expect([one.list.length, one.total]).toEqual([99, 131])
    const two = joined(one.list, { episodes: some(98, 130), total: 131 })
    expect([two.list.length, two.total]).toEqual([130, 130])
    expect(new Set(two.list.map((x) => x.id)).size).toBe(130)
  })

  it('ends where nothing more comes, whatever the number says', () => {
    expect(joined(some(0, 50), { episodes: [], total: 130 }).total).toBe(50)
    expect(joined(some(0, 50), { episodes: some(0, 50), total: 130 }).total).toBe(50)
  })
})
