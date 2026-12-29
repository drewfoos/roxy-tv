// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Item } from '../api/types'

// The page runs west of UTC here, as it does at home: a bare "2026-10-30" read as UTC
// midnight is the evening of the 29th there. Set before anything makes a Date.
vi.hoisted(() => {
  process.env.TZ = 'America/Chicago'
})
;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const api = vi.hoisted(() => ({
  item: vi.fn(),
  allItems: vi.fn(async () => ({ items: [] })),
  imageUrl: () => '',
}))
vi.mock('../api/client', () => ({ api, px: (n: number) => n, ApiError: class extends Error {} }))
/** What the page gave the player last. */
const player = vi.hoisted(() => ({ props: null as null | { item: Item; next: Item | null; onNext: () => void; onEnded: () => void; onOtherFile: () => Promise<boolean> } }))
vi.mock('../player/Player', () => ({ Player: (props: never) => ((player.props = props), null) }))
vi.mock('../components/TopBar', () => ({ TopBar: () => null }))
vi.mock('../components/Footer', () => ({ Footer: () => null }))

import { Watch } from './Watch'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})

async function show(item: Item) {
  api.item.mockResolvedValue(item)
  await act(async () => {
    root.render(
      <MemoryRouter initialEntries={[`/watch/${item.id}`]}>
        <Routes>
          <Route path="/watch/:id" element={<Watch />} />
        </Routes>
      </MemoryRouter>,
    )
  })
  await act(async () => {})
}
const film = (airDate: string): Item => ({ id: 'f1', type: 'movie', title: 'A film', airDate }) as Item

describe('the watch page', () => {
  it('runs in a timezone west of UTC (or the next test proves nothing)', () => {
    expect(new Date('2026-10-30').getDate()).toBe(29)
  })

  it('shows the release date as the calendar day the server sent, not the day before', async () => {
    await show(film('2026-10-30'))
    expect(host.querySelector('.watch__date')?.textContent).toBe('Released on Oct 30, 2026')
  })

  it('shows a date it cannot read as it came', async () => {
    await show(film('unknown'))
    expect(host.querySelector('.watch__date')?.textContent).toBe('Released on unknown')
  })

  // The episode plays on until the next one's facts are in, seconds on a slow link: each
  // press meanwhile put the same page into the history once more, and Back did nothing.
  it('goes to the next episode once, however often it is asked for, and Back comes back', async () => {
    const ep = (id: string, n: number): Item => ({ id, type: 'episode', title: id, seriesId: 's', seasonNumber: 1, episodeNumber: n, mediaSources: [{ id: 'src-' + id, streams: [] }] }) as unknown as Item
    const eps = [ep('e1', 1), ep('e2', 2)]
    let let2: () => void = () => undefined
    api.allItems.mockResolvedValue({ items: eps } as never)
    api.item.mockImplementation((id: string) => (id === 'e2' ? new Promise((ok) => (let2 = () => ok(eps[1]))) : Promise.resolve(id === 'e1' ? eps[0] : { id: 's', type: 'series', title: 'S' })))
    let back: () => void = () => undefined
    const Back = () => {
      const nav = useNavigate()
      back = () => nav(-1)
      return null
    }
    await act(async () => {
      root.render(
        <MemoryRouter initialEntries={['/watch/e1']}>
          <Back />
          <Routes>
            <Route path="/watch/:id" element={<Watch />} />
          </Routes>
        </MemoryRouter>,
      )
    })
    await act(async () => {})
    for (const ask of ['onNext', 'onNext', 'onEnded'] as const) await act(async () => player.props![ask]())
    expect(player.props!.item.id).toBe('e1')
    await act(async () => let2())
    expect(player.props!.item.id).toBe('e2')
    await act(async () => back())
    await act(async () => {})
    expect(player.props!.item.id).toBe('e1')
  })

  // An import deletes the old file before the new one is there: the episode goes with it and is
  // made anew, under another id. The new file was asked for and thrown away (another id), and an
  // episode opened by its old id had nothing after it (seen on the TV first, 2026-12-28).
  it('goes on in the new file of an episode made anew, and knows what follows', async () => {
    const ep = (id: string, n: number, file = 'src-' + id): Item => ({ id, type: 'episode', title: 'Episode ' + n, seriesId: 's', seasonNumber: 1, episodeNumber: n, mediaSources: [{ id: file, size: 10, streams: [] }] }) as unknown as Item
    api.allItems.mockResolvedValue({ items: [ep('e1', 1), ep('e2', 2), ep('e3', 3)] } as never)
    const now: Record<string, Item> = { e1: ep('e1', 1), e2: ep('e2', 2), e3: ep('e3', 3) }
    api.item.mockImplementation((id: string) => Promise.resolve(now[id] ?? ({ id: 's', type: 'series', title: 'S' } as unknown as Item)))
    await act(async () => {
      root.render(
        <MemoryRouter initialEntries={['/watch/e1']}>
          <Routes>
            <Route path="/watch/:id" element={<Watch />} />
          </Routes>
        </MemoryRouter>,
      )
    })
    await act(async () => {})
    now.e1 = ep('e1-anew', 1, 'better')
    now.e2 = ep('e2-anew', 2, 'better2')
    let there = false
    await act(async () => { there = await player.props!.onOtherFile() })
    expect(there).toBe(true)
    expect(player.props!.item.mediaSources![0].id).toBe('better')
    expect(player.props!.item.id).toBe('e1') // the same video to the player: it goes on where it is
    expect(player.props!.next?.id).toBe('e2')
    await act(async () => player.props!.onEnded())
    await act(async () => {})
    expect(player.props!.item.mediaSources![0].id).toBe('better2')
    expect(player.props!.next?.id).toBe('e3')
  })
})
