// @vitest-environment jsdom
import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { DatabaseInfo } from '../../api/admin'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const answer = (): DatabaseInfo => ({
  since: new Date(Date.now() - 3 * 3600 * 1000).toISOString(),
  file: { bytes: 24 * 1024 * 1024, freeBytes: 2 * 1024 * 1024, fileBytes: 22 * 1024 * 1024, logBytes: 4 * 1024 * 1024 },
  connections: { max: 1, open: 1, busy: 0, waits: 1200, waitedMs: 114000 },
  statements: 51234,
  errors: 3,
  texts: 212,
  transactions: { count: 880, totalMs: 9000, maxMs: 812 },
  statistics: { gatheredAt: new Date(Date.now() - 40 * 60 * 1000).toISOString() },
  prepared: { on: true, kept: 112, prepared: 120, reused: 48800, evicted: 8 },
  slowFromMs: 250,
  bucketsMs: [0.1, 1, 5, 25, 100, 500, 2000],
  top: [
    { text: 'SELECT t.id FROM music_tracks t WHERE t.search LIKE ? ORDER BY t.sort_title', count: 400, errors: 0, totalMs: 32000, meanMs: 80, maxMs: 910, hist: [0, 0, 0, 10, 380, 6, 4, 0] },
    { text: 'UPDATE devices SET last_seen = ? WHERE id = ?', count: 30000, errors: 2, totalMs: 390, meanMs: 0.013, maxMs: 4.1, hist: [29000, 990, 10, 0, 0, 0, 0, 0] },
  ],
  slowest: [{ text: 'SELECT <b>bold</b> FROM items WHERE id IN (?…)', count: 2, errors: 0, totalMs: 4100, meanMs: 2050, maxMs: 4000, hist: [0, 0, 0, 0, 0, 0, 1, 1] }],
})

const api = vi.hoisted(() => ({ database: vi.fn(), databaseCheck: vi.fn() }))
vi.mock('../../api/client', () => ({ api, ApiError: class extends Error {} }))

import { clearAsyncCache } from '../../hooks/useAsync'
import { DatabasePage } from './Database'

let host: HTMLDivElement
let root: Root
beforeEach(() => {
  vi.clearAllMocks()
  clearAsyncCache()
  api.database.mockImplementation(async () => answer())
  host = document.createElement('div')
  document.body.appendChild(host)
  root = createRoot(host)
})
afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.useRealTimers()
})
const open = async () => {
  await act(async () => root.render(<DatabasePage />))
  await act(async () => {})
}
const rows = () => Array.from(host.querySelectorAll('.dbq__row')).map((r) => r.textContent ?? '')

describe('Database (admin)', () => {
  it('says the size, the waits and what was counted', async () => {
    await open()
    const tiles = Array.from(host.querySelectorAll('.np-stat')).map((t) => t.textContent ?? '')
    expect(tiles[0]).toContain('24.0 MB')
    expect(tiles[0]).toContain('2.0 MB of it unused')
    expect(tiles[1]).toContain('4.0 MB')
    expect(tiles[2]).toContain('51,234')
    expect(tiles[2]).toContain('counted for 3 hours, 3 failed')
    const facts = host.querySelector('.facts')?.textContent ?? ''
    expect(facts).toContain('One, shared by everything')
    expect(facts).toContain('1,200 times, 1 min 54 s in all (95.0 ms a wait, 2% of statements)')
    expect(facts).toContain('880, the longest open 812 ms')
    expect(facts).toContain('Planner statisticsGathered 40 minutes ago')
    expect(facts).toContain('Statements kept prepared112, run 48,800 times without being read again')
  })

  it('lists the statements with their figures, the slow and the failed ones marked', async () => {
    await open()
    const all = rows()
    expect(all).toHaveLength(3)
    expect(all[0]).toContain('SELECT t.id FROM music_tracks t')
    expect(all[0]).toContain('32.0 s in all')
    expect(all[0]).toContain('400 runs')
    expect(all[0]).toContain('80.0 ms each')
    expect(all[0]).toContain('slowest 910 ms')
    expect(all[0]).toContain('4 slow')
    expect(all[1]).toContain('30,000 runs')
    expect(all[1]).toContain('2 failed')
    expect(all[1]).not.toContain('slow ')
  })

  it("shows a statement's text as text, never as markup", async () => {
    await open()
    expect(host.querySelector('.dbq b[class], .dbq__text b')).toBeNull()
    expect(rows()[2]).toContain('SELECT <b>bold</b> FROM items')
  })

  it('says so when the server could not be asked, and when nothing has run', async () => {
    api.database.mockRejectedValueOnce(new Error('The server did not answer.'))
    await open()
    expect(Array.from(host.querySelectorAll('.notice--error')).map((n) => n.textContent)).toEqual(['The server did not answer.'])
    expect(host.querySelector('.dbq')).toBeNull()

    act(() => root.unmount())
    clearAsyncCache()
    root = createRoot(host)
    api.database.mockImplementation(async () => ({ ...answer(), prepared: { on: false, kept: 0, prepared: 0, reused: 0, evicted: 0 }, statistics: { gatheredAt: '' }, statements: 0, errors: 0, top: [], slowest: [], connections: { max: 1, open: 1, busy: 0, waits: 0, waitedMs: 0 }, transactions: { count: 0, totalMs: 0, maxMs: 0 } }))
    await open()
    expect(Array.from(host.querySelectorAll('.notice')).map((n) => n.textContent)).toEqual(['Nothing has run yet.', 'Nothing has run yet.'])
    const facts = host.querySelector('.facts')?.textContent ?? ''
    expect(facts).toContain('Waited for a connectionNever')
    expect(facts).toContain('TransactionsNone yet')
    expect(facts).toContain('Planner statisticsNot gathered yet')
    expect(facts).toContain('Statements kept preparedTurned off (ROXY_DB_PREPARED=0)')
  })

  it('says so when the server reads through connections of their own', async () => {
    const readers = { count: 4, open: 4, busy: 1, waits: 30, waitedMs: 600, logEmptied: 3, logEmptiedAt: new Date(Date.now() - 5 * 60 * 1000).toISOString(), gaveUp: 1, lastLogBytes: 33 * 1024 * 1024, lastPausedMs: 42 }
    api.database.mockImplementation(async () => ({ ...answer(), readers }))
    await open()
    let facts = host.querySelector('.facts')?.textContent ?? ''
    expect(facts).toContain('ConnectionsOne that writes, 4 that only read, 1 in use now')
    expect(facts).toContain('Waited to write1,200 times, 1 min 54 s in all')
    expect(facts).toContain('Waited to read30 times, 600 ms in all (20.0 ms a wait)')
    expect(facts).toContain('Write-ahead log emptied3 times, last 5 minutes ago (33.0 MB, reads held 42.0 ms); given up once with a read under way')
    expect(facts).not.toContain('Waited for a connection')

    // Never emptied yet, and none of them waited for: said plainly. With none at all
    // (the server as it is started by default) the page is the one it was.
    act(() => root.unmount())
    clearAsyncCache()
    root = createRoot(host)
    api.database.mockImplementation(async () => ({ ...answer(), readers: { ...readers, busy: 0, waits: 0, waitedMs: 0, logEmptied: 0, logEmptiedAt: '', gaveUp: 0 } }))
    await open()
    facts = host.querySelector('.facts')?.textContent ?? ''
    expect(facts).toContain('ConnectionsOne that writes, 4 that only read')
    expect(facts).toContain('Waited to readNever')
    expect(facts).toContain('Write-ahead log emptiedNot yet (it is emptied past 32 MB, and when the server stops)')
    act(() => root.unmount())
    clearAsyncCache()
    root = createRoot(host)
    api.database.mockImplementation(async () => ({ ...answer(), readers: { ...readers, count: 0, open: 0 } }))
    await open()
    facts = host.querySelector('.facts')?.textContent ?? ''
    expect(facts).toContain('ConnectionsOne, shared by everything')
    expect(facts).toContain('Waited for a connection1,200 times')
    expect(facts).not.toContain('Write-ahead log emptied')
  })

  it('checks the database when asked, and says what was found', async () => {
    const fine = {
      ok: true,
      deep: false,
      tookMs: 240,
      checks: [
        { name: "The database's pages", ok: true, detail: 'every page read, nothing wrong', ms: 115 },
        { name: 'The schema', ok: true, detail: 'what the migrations make', ms: 1.2 },
        { name: 'Another', ok: true, skipped: true, detail: 'not looked at: it cannot be here', ms: 0 },
      ],
    }
    api.databaseCheck.mockImplementation(async () => fine)
    await open()
    // Nothing is looked at until it is asked for.
    expect(api.databaseCheck).not.toHaveBeenCalled()
    expect(host.querySelector('.dbq--checks')).toBeNull()
    const press = async (label: string) => {
      const button = Array.from(host.querySelectorAll('button')).find((b) => b.textContent === label)
      expect(button, label).toBeTruthy()
      await act(async () => button!.click())
      await act(async () => {})
    }
    await press('Check now')
    expect(api.databaseCheck).toHaveBeenLastCalledWith(false)
    const notices = () => Array.from(host.querySelectorAll('.notice')).map((n) => n.textContent ?? '')
    // (One of the three could not be made: said beside "nothing is wrong".)
    expect(notices()).toContain('Nothing is wrong in what was looked at. Looked at in 240 ms; one check could not be made, marked below.')
    let found = Array.from(host.querySelectorAll('.dbq--checks .dbq__row')).map((r) => r.textContent ?? '')
    expect(found).toEqual(["The database's pagesFine115 msevery page read, nothing wrong", 'The schemaFine1.2 mswhat the migrations make', 'AnotherNot looked at0 msnot looked at: it cannot be here'])
    expect(host.querySelector('.dbq--checks .dbq__warn')).toBeNull()

    // Every index too; and something wrong is said as wrong, with what it is.
    api.databaseCheck.mockImplementation(async () => ({
      ok: false,
      deep: true,
      tookMs: 900,
      checks: [fine.checks[0], { name: 'The schema', ok: false, detail: 'differs from what the migrations make, first at line 12: <b>made_by_hand</b>', ms: 2 }],
    }))
    await press('Check every index too')
    expect(api.databaseCheck).toHaveBeenLastCalledWith(true)
    expect(notices().some((n) => n.startsWith('One thing is wrong.'))).toBe(true)
    expect(notices().some((n) => n.startsWith('Nothing is wrong'))).toBe(false)
    expect(notices().some((n) => n.startsWith('A newer build'))).toBe(false)
    found = Array.from(host.querySelectorAll('.dbq--checks .dbq__row')).map((r) => r.textContent ?? '')
    expect(found[1]).toBe('The schemaWrong2.0 msdiffers from what the migrations make, first at line 12: <b>made_by_hand</b>')
    expect(host.querySelector('.dbq--checks .dbq__warn')?.textContent).toBe('Wrong')
    // (What was found is shown as text, never as markup.)
    expect(host.querySelector('.dbq--checks b:not(.dbq__figures b)')).toBeNull()

    // Every check made and fine: said plainly. A database a newer build migrated: said too.
    api.databaseCheck.mockImplementation(async () => ({ ok: true, deep: true, tookMs: 300, build: 'newer', checks: [fine.checks[0], fine.checks[1]] }))
    await press('Check every index too')
    expect(notices()).toContain('Nothing is wrong. Looked at in 300 ms, every index included.')
    expect(notices()).toContain('A newer build of the server has migrated this database: only what this build knows of was looked at.')

    // A check that could not be made says so, and what was shown before is gone.
    api.databaseCheck.mockImplementation(async () => {
      throw new Error('A check of the database is already running.')
    })
    await press('Check now')
    expect(notices()).toContain('A check of the database is already running.')
    expect(host.querySelector('.dbq--checks')).toBeNull()
  })

  it('asks again while it is in view', async () => {
    vi.useFakeTimers()
    await act(async () => root.render(<DatabasePage />))
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0)
    })
    expect(api.database).toHaveBeenCalledTimes(1)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10000)
    })
    expect(api.database).toHaveBeenCalledTimes(2)
  })
})
