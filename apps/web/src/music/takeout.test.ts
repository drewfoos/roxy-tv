import { describe, expect, it } from 'vitest'
import { IMPORT_PIECE } from '../api/music'
import { PAGE_ENTRY, PAGE_PIECE, pieceOf, sendInPieces, takeoutEntries } from './takeout'

describe('a Takeout history file', () => {
  it('is its list of entries', () => {
    expect(takeoutEntries('[{"header":"YouTube Music"},{"header":"YouTube"}]')).toHaveLength(2)
  })
  it('says what it is not: a history, or a list', () => {
    expect(() => takeoutEntries('nonsense')).toThrow(/not a Takeout history file/)
    expect(() => takeoutEntries('{"a":1}')).toThrow(/not a Takeout history file/)
    expect(() => takeoutEntries('<html><body>nothing</body></html>')).toThrow(/holds no history/)
  })
  it('as a web page, is the page cut at each entry, each sent as the page has it', () => {
    const page = '<html><head><style>p{}</style></head><body>' + PAGE_ENTRY + 'YouTube Music<br></p>one</div>' + PAGE_ENTRY + 'YouTube<br></p>two</div></body></html>'
    const entries = takeoutEntries(page)
    expect(entries).toEqual([PAGE_ENTRY + 'YouTube Music<br></p>one</div>', PAGE_ENTRY + 'YouTube<br></p>two</div></body></html>'])
    expect(pieceOf(entries)).toBe(PAGE_PIECE)
    expect(pieceOf([{ header: 'YouTube' }])).toBe(IMPORT_PIECE)
  })
})

describe('sending it', () => {
  it('goes in pieces the server takes, in order, every entry once', async () => {
    const entries = Array.from({ length: IMPORT_PIECE * 2 + 3 }, (_, i) => i)
    const pieces: unknown[][] = []
    const said: number[] = []
    const got = await sendInPieces(entries, async (p) => { pieces.push(p); return { read: p.length, added: p.length - 1 } }, (done) => said.push(done))
    expect(pieces.map((p) => p.length)).toEqual([IMPORT_PIECE, IMPORT_PIECE, 3])
    expect(pieces.flat()).toEqual(entries)
    expect(said).toEqual([IMPORT_PIECE, IMPORT_PIECE * 2, IMPORT_PIECE * 2 + 3])
    expect(got).toEqual({ read: entries.length, added: entries.length - 3 })
  })
  it('stops at a piece that failed', async () => {
    const entries = Array.from({ length: IMPORT_PIECE + 1 }, (_, i) => i)
    let sent = 0
    await expect(sendInPieces(entries, async () => { if (sent++ === 0) throw new Error('away'); return { read: 0, added: 0 } }, () => {})).rejects.toThrow('away')
    expect(sent).toBe(1)
  })
})
