// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { IMPORT_PIECE } from '../api/music'
import { ListCutter, PAGE_ENTRY, PAGE_PIECE, PageCutter, cutterFor, sendTakeout } from './takeout'

/** Text pushed through a cutter in parts of n characters (a slice ends anywhere). */
function cut(c: { push(t: string): unknown[]; end(): unknown[] }, text: string, n: number): unknown[] {
  const out: unknown[] = []
  for (let i = 0; i < text.length; i += n) out.push(...c.push(text.slice(i, i + n)))
  out.push(...c.end())
  return out
}

const entry = (i: number) => ({ header: 'YouTube Music', title: `Watched Song ${i} [live], "quoted" {x} ] } [`, titleUrl: `https://music.youtube.com/watch?v=abcdefghij${i % 10}`, subtitles: [{ name: 'A\\B - Topic' }], time: '2024-03-01T12:00:00Z', note: 'one " } quote' })

describe('a Takeout history as JSON', () => {
  const list = [0, 1, 2, 3, 4].map(entry)
  const text = '﻿[ ' + list.map((e) => JSON.stringify(e, null, 2)).join(' ,\n') + ' ]\n'
  it('is its list of entries, however the reading slices it', () => {
    for (const n of [1, 2, 3, 7, 64, text.length]) expect(cut(new ListCutter(), text, n)).toEqual(list)
  })
  it('says what it is not: a list, or a whole one', () => {
    expect(() => cut(new ListCutter(), '{"a":1}', 4)).toThrow(/not a Takeout history file/)
    expect(() => cut(new ListCutter(), '[1, 2]', 4)).toThrow(/not a Takeout history file/)
    expect(() => cut(new ListCutter(), text.slice(0, 200), 50)).toThrow(/ends in the middle/)
  })
})

describe('a Takeout history as a web page', () => {
  const page = '<html><head><style>p{}</style></head><body>' + PAGE_ENTRY + 'YouTube Music<br></p>one</div>' + PAGE_ENTRY + 'YouTube<br></p>two</div></body></html>'
  it('is the page cut at each entry, each sent as the page has it, however the reading slices it', () => {
    for (const n of [1, 5, 33, page.length]) {
      expect(cut(new PageCutter(), page, n)).toEqual([PAGE_ENTRY + 'YouTube Music<br></p>one</div>', PAGE_ENTRY + 'YouTube<br></p>two</div></body></html>'])
    }
  })
  it('without entries, says so', () => {
    expect(() => cut(new PageCutter(), '<html><body>nothing</body></html>', 8)).toThrow(/holds no history/)
  })
  it('is told from JSON by its first character', () => {
    expect(cutterFor('  <html>').piece).toBe(PAGE_PIECE)
    expect(cutterFor('[{').piece).toBe(IMPORT_PIECE)
  })
})

describe('sending a file', () => {
  it('reads it a slice at a time and sends it in pieces the server takes, in order, every entry once', async () => {
    // Slices end inside a head and inside a character of two bytes (é).
    const count = PAGE_PIECE * 2 + 3
    const page = '<html>' + Array.from({ length: count }, (_, i) => PAGE_ENTRY + `YouTube Music<br></p>é ${i}</div>`).join('') + '</html>'
    const file = new Blob([page])
    const pieces: unknown[][] = []
    const said: number[] = []
    const got = await sendTakeout(file, async (p) => { pieces.push(p); return { read: p.length, added: p.length - 1 } }, (done) => said.push(done), 997)
    expect(pieces.map((p) => p.length)).toEqual([PAGE_PIECE, PAGE_PIECE, 3])
    expect((pieces.flat() as string[]).map((e) => e.replace(/<\/html>$/, '')).every((e, i) => e === PAGE_ENTRY + `YouTube Music<br></p>é ${i}</div>`)).toBe(true)
    expect(said).toEqual([PAGE_PIECE, PAGE_PIECE * 2, count])
    expect(got).toEqual({ entries: count, read: count, added: count - 3 })
  })
  it('stops at a piece that failed', async () => {
    const list = Array.from({ length: IMPORT_PIECE + 1 }, (_, i) => entry(i))
    let sent = 0
    await expect(sendTakeout(new Blob([JSON.stringify(list)]), async () => { if (sent++ === 0) throw new Error('away'); return { read: 0, added: 0 } }, () => {})).rejects.toThrow('away')
    expect(sent).toBe(1)
  })
})
