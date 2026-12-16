// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const empty = { entries: 0, listens: 0, short: 0, other: 0, missing: 0, misses: [] as { title: string; artist: string; plays: number }[], video: false, pending: false }
const music = vi.hoisted(() => ({
  importState: vi.fn(),
  importTakeout: vi.fn(async (entries: unknown[]) => ({ read: entries.length, added: entries.length, skipped: 0 })),
  importMatch: vi.fn(),
  importForget: vi.fn(async () => ({ listens: 2 })),
  importAliases: vi.fn(async (): Promise<{ name: string; artist: string; gone?: boolean }[]> => []),
  importMatches: vi.fn(async (): Promise<{ title: string; artist: string; plays: number; track: { id: string; title: string; artist: string } }[]> => []),
  setImportAlias: vi.fn(),
  allArtists: vi.fn(async () => [{ id: 'a1', name: '幾田りら' }, { id: 'a2', name: 'Joost' }]),
}))
vi.mock('../../api/music', async (orig) => ({ ...(await orig<typeof import('../../api/music')>()), music }))
vi.mock('../../app/useSession', () => ({ useSession: () => ({ profileName: 'Drew', userName: 'drew' }) }))

import { clearAsyncCache } from '../../hooks/useAsync'
import { ImportHistoryPage } from './ImportHistory'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.clearAllMocks()
  clearAsyncCache()
  music.importState.mockResolvedValue(empty)
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
})
const open = async () => {
  await act(async () => root.render(<ImportHistoryPage />))
  await act(async () => {})
}
const pick = async (text: string) => {
  const input = host.querySelector('input[type=file]') as HTMLInputElement
  const file = new File([text], 'watch-history.json', { type: 'application/json' })
  Object.defineProperty(input, 'files', { value: [file], configurable: true })
  await act(async () => input.dispatchEvent(new Event('change', { bubbles: true })))
  for (let i = 0; i < 5; i++) await act(async () => {})
}

describe('Listening History', () => {
  it('sends the file, matches it, and says what it came to', async () => {
    music.importMatch.mockResolvedValue({ ...empty, entries: 3, listens: 2, missing: 1, misses: [{ title: 'Gone Song', artist: 'Nobody', plays: 1 }], added: 2 })
    await open()
    await pick('[{"header":"YouTube Music"},{"header":"YouTube Music"},{"header":"YouTube Music"}]')
    expect(music.importTakeout).toHaveBeenCalledTimes(1)
    expect(music.importTakeout.mock.calls[0][0]).toHaveLength(3)
    expect(music.importMatch).toHaveBeenCalledWith()
    expect(host.textContent).toContain('2 listens added.')
    expect(host.textContent).toContain('Gone Song')
    expect(host.textContent).toContain('1 play')
  })

  it('says what is wrong with a file that is not the history, and sends nothing', async () => {
    await open()
    await pick('not it')
    expect(music.importTakeout).not.toHaveBeenCalled()
    expect(host.querySelector('.notice')?.textContent).toMatch(/not a Takeout history file/)
  })

  it('says so when nothing in the file was something played (the search history), and matches nothing', async () => {
    music.importTakeout.mockResolvedValueOnce({ read: 0, added: 0, skipped: 2 })
    await open()
    await pick('<html>' + '<p class="mdl-typography--title">YouTube<br></p>Searched for x' + '<p class="mdl-typography--title">YouTube<br></p>Searched for y')
    expect(music.importTakeout).toHaveBeenCalledTimes(1)
    expect(music.importMatch).not.toHaveBeenCalled()
    expect(host.querySelector('.notice')?.textContent).toMatch(/Nothing in this file was something played/)
  })

  it('takes the import back when asked twice', async () => {
    music.importState.mockResolvedValue({ ...empty, entries: 3, listens: 2 })
    const now = vi.spyOn(Date, 'now')
    now.mockReturnValue(1_000)
    await open()
    const button = () => Array.from(host.querySelectorAll('button')).find((b) => /Take back|Press again/.test(b.textContent ?? '')) as HTMLButtonElement
    await act(async () => button().click())
    expect(music.importForget).not.toHaveBeenCalled()
    now.mockReturnValue(5_000)
    await act(async () => button().click())
    await act(async () => {})
    expect(music.importForget).toHaveBeenCalledTimes(1)
    expect(host.textContent).toContain('2 listens removed')
    now.mockRestore()
  })

  it('says how far a stopped import came, and how to finish it', async () => {
    music.importTakeout.mockResolvedValueOnce({ read: 1, added: 1, skipped: 0 }).mockRejectedValueOnce(new Error('The server did not answer.'))
    music.importState.mockResolvedValue({ ...empty, entries: 1, missing: 1, pending: true })
    music.importMatch.mockResolvedValue({ ...empty, entries: 1, listens: 1, added: 1 })
    await open()
    const entries = Array.from({ length: 2001 }, (_, i) => '<p class="mdl-typography--title">YouTube Music<br></p>' + i).join('')
    await pick('<html>' + entries)
    expect(host.querySelector('.notice--error')?.textContent).toMatch(/2,000 entries were sent before it stopped: pick the file again/)
    const finish = host.querySelector('.import__finish') as HTMLButtonElement
    expect(finish).toBeTruthy()
    await act(async () => finish.click())
    await act(async () => {})
    expect(music.importMatch).toHaveBeenCalledTimes(1)
    expect(host.textContent).toContain('1 listens added.')
  })

  it('says a name of the history is an artist of the library, and shows the listens it brought', async () => {
    music.importState.mockResolvedValue({ ...empty, entries: 3, missing: 3, misses: [{ title: '百花繚乱', artist: 'Lilas', plays: 3 }] })
    music.setImportAlias.mockResolvedValue({ ...empty, entries: 3, listens: 2, added: 2 })
    await open()
    const same = host.querySelector('.import__same') as HTMLButtonElement
    expect(same.textContent).toBe('Lilas is in my library')
    await act(async () => same.click())
    await act(async () => {})
    const input = host.querySelector('.import__name input') as HTMLInputElement
    const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
    // An artist the library does not have is said to be none, and nothing is sent.
    await act(async () => { set.call(input, 'Nobody'); input.dispatchEvent(new Event('input', { bubbles: true })) })
    await act(async () => (host.querySelector('.import__name') as HTMLFormElement).requestSubmit())
    expect(music.setImportAlias).not.toHaveBeenCalled()
    expect(host.querySelector('.notice--error')?.textContent).toMatch(/No artist in your library is called "Nobody"/)
    await act(async () => { set.call(input, '幾田りら'); input.dispatchEvent(new Event('input', { bubbles: true })) })
    await act(async () => (host.querySelector('.import__name') as HTMLFormElement).requestSubmit())
    await act(async () => {})
    expect(music.setImportAlias).toHaveBeenCalledWith('Lilas', 'a1')
    expect(host.textContent).toContain('"Lilas" is 幾田りら now: 2 listens added.')
  })

  it('lists the names said with a word for one whose artist is gone, and what was matched under another name', async () => {
    music.importState.mockResolvedValue({ ...empty, entries: 3, listens: 3 })
    music.importAliases.mockResolvedValue([{ name: 'Lilas', artist: '幾田りら', gone: true }])
    music.importMatches.mockResolvedValue([{ title: '百花繚乱', artist: 'Lilas', plays: 128, track: { id: 't1', title: '百花繚乱', artist: '幾田りら' } }])
    await open()
    expect(host.textContent).toContain('no artist of that name now')
    expect(host.textContent).toContain('Matched under another name')
    expect(host.textContent).toContain('128 plays')
  })
})
