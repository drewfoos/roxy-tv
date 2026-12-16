import { describe, expect, it } from 'vitest'
import { IMPORT_PIECE } from '../api/music'
import { sendInPieces, takeoutEntries } from './takeout'

describe('a Takeout history file', () => {
  it('is its list of entries', () => {
    expect(takeoutEntries('[{"header":"YouTube Music"},{"header":"YouTube"}]')).toHaveLength(2)
  })
  it('says what it is not: JSON, or a list', () => {
    expect(() => takeoutEntries('<html>')).toThrow(/not JSON/)
    expect(() => takeoutEntries('{"a":1}')).toThrow(/not a Takeout history file/)
  })
})

describe('sending it', () => {
  it('goes in pieces the server takes, in order, every entry once', async () => {
    const entries = Array.from({ length: IMPORT_PIECE * 2 + 3 }, (_, i) => i)
    const pieces: unknown[][] = []
    const said: number[] = []
    const added = await sendInPieces(entries, async (p) => { pieces.push(p); return { added: p.length - 1 } }, (done) => said.push(done))
    expect(pieces.map((p) => p.length)).toEqual([IMPORT_PIECE, IMPORT_PIECE, 3])
    expect(pieces.flat()).toEqual(entries)
    expect(said).toEqual([IMPORT_PIECE, IMPORT_PIECE * 2, IMPORT_PIECE * 2 + 3])
    expect(added).toBe(entries.length - 3)
  })
  it('stops at a piece that failed', async () => {
    const entries = Array.from({ length: IMPORT_PIECE + 1 }, (_, i) => i)
    let sent = 0
    await expect(sendInPieces(entries, async () => { if (sent++ === 0) throw new Error('away'); return { added: 0 } }, () => {})).rejects.toThrow('away')
    expect(sent).toBe(1)
  })
})
