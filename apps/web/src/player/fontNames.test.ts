import { describe, expect, it } from 'vitest'
import { fontFaces, fontNames, withFamily } from './fontNames'
import { madeUpCollection, madeUpFont, namedFont } from './fontTesting'

// libass finds a face by its families (name ID 1) and, as Windows does, by its full name
// (ID 4) when it is TrueType or its PostScript name (ID 6) when it is PostScript; the web
// reads the same names to tell which fonts a subtitle names that it was not handed.
describe('the names a font is found by', () => {
  it('are its families and, for TrueType, its full names, in lower case', () => {
    const f = fontFaces(namedFont('Arial', 'Arial Bold', 'Arial-BoldMT'))!
    expect(f).toEqual([{ families: ['arial'], full: ['arial bold'], fullName: 'Arial Bold', postscript: false }])
    expect(fontNames(namedFont('Arial', 'Arial Bold', 'Arial-BoldMT'))).toEqual(['arial', 'arial bold'])
  })

  it('are its families and its PostScript name for PostScript outlines (Windows does not find those by their full name)', () => {
    expect(fontNames(namedFont('Source Sans 3', 'Source Sans 3 Bold', 'SourceSans3-Bold', true))).toEqual(['source sans 3', 'sourcesans3-bold'])
    expect(fontFaces(namedFont('Source Sans 3', 'Source Sans 3 Bold', 'SourceSans3-Bold', true))![0].fullName).toBe('SourceSans3-Bold')
  })

  it('take every Windows family and full name, in any language; the English full name is the one to ask for', () => {
    const f = fontFaces(
      madeUpFont([
        { platform: 3, id: 1, language: 0x411, text: 'ＭＳ ゴシック' },
        { platform: 3, id: 1, text: 'MS Gothic' },
        { platform: 3, id: 4, language: 0x411, text: 'ＭＳ ゴシック 標準' },
        { platform: 3, id: 4, text: 'MS Gothic' },
        { platform: 1, id: 1, text: 'MacOnly' }, // not a Windows record: libass does not read it
      ]),
    )![0]
    expect(f.families).toEqual(['ＭＳ ゴシック', 'ms gothic']) // ASCII folded only, as libass compares
    expect(f.full).toEqual(['ms gothic', 'ＭＳ ゴシック 標準'])
    expect(f.fullName).toBe('MS Gothic')
  })

  it('fall back to the Macintosh family when there is no Windows one, as FreeType gives libass', () => {
    expect(fontNames(madeUpFont([{ platform: 1, id: 1, text: 'Old Mac Font' }]))).toEqual(['old mac font'])
  })

  it('are each face\'s of a collection', () => {
    const ttc = madeUpCollection([
      [{ platform: 3, id: 1, text: 'Cambria' }, { platform: 3, id: 4, text: 'Cambria' }],
      [{ platform: 3, id: 1, text: 'Cambria Math' }, { platform: 3, id: 4, text: 'Cambria Math' }],
    ])
    expect(fontNames(ttc)).toEqual(['cambria', 'cambria math'])
  })

  // Barmeno-Medium.ttf (ten files of the library) has two name records past its table:
  // FreeType leaves them out and reads the rest; so does this, and the font is not "unreadable".
  it('leave out a record past the end of its table and read the rest', () => {
    const f = namedFont('Barmeno', 'Barmeno Medium')
    // The full name's record (the second) points far past the end of the table.
    const view = new DataView(f.buffer)
    const nameTable = view.getUint32(12 + 8)
    view.setUint16(nameTable + 6 + 12 + 10, 0x7000)
    expect(fontNames(f)).toEqual(['barmeno'])
  })

  it('are not known for what is not an OpenType or TrueType font', () => {
    expect(fontNames(new Uint8Array([1, 2, 3]))).toBeNull()
    expect(fontNames(new TextEncoder().encode('wOF2 a compressed font, not read here'))).toBeNull()
    expect(fontNames(madeUpFont([{ platform: 3, id: 4, text: 'No Family' }]))).toBeNull() // libass takes no face without a family
    const cut = namedFont('Arial').subarray(0, 20) // the table directory past the end
    expect(fontNames(cut)).toBeNull()
  })

  // The server's Thai font is handed as a face of Liberation Sans too, so libass finds it
  // among that family's faces for a letter Liberation Sans lacks.
  it('can be given one more family, the rest of the font as it was', () => {
    const thai = madeUpFont([
      { platform: 1, id: 1, text: 'Noto Sans Thai UI' },
      { platform: 3, id: 1, text: 'Noto Sans Thai UI' },
      { platform: 3, id: 4, text: 'Noto Sans Thai UI' },
      { platform: 3, id: 6, text: 'NotoSansThaiUI' },
    ])
    const joined = withFamily(thai, 'Liberation Sans')!
    expect(fontFaces(joined)).toEqual([{ families: ['noto sans thai ui', 'liberation sans'], full: ['noto sans thai ui'], fullName: 'Noto Sans Thai UI', postscript: false }])
    expect(joined.subarray(0, thai.length - 4)).toEqual(thai.subarray(0, thai.length - 4).map((b, i) => (i >= 12 + 8 && i < 12 + 16 ? joined[i] : b))) // only the name table's place in the directory moved
    expect(joined.length % 4).toBe(0)
    // The records stay in the order the format asks for (platform, encoding, language, name).
    const v = new DataView(joined.buffer)
    const table = v.getUint32(12 + 8)
    const keys = Array.from({ length: v.getUint16(table + 2) }, (_, i) => [0, 2, 4, 6].map((o) => v.getUint16(table + 6 + i * 12 + o)).join('.'))
    expect(keys).toEqual(['1.0.0.1', '3.1.1033.1', '3.1.1033.1', '3.1.1033.4', '3.1.1033.6'])
    expect(withFamily(new Uint8Array([1, 2, 3]), 'Liberation Sans')).toBeNull()
    expect(withFamily(madeUpCollection([[{ platform: 3, id: 1, text: 'A' }]]), 'Liberation Sans')).toBeNull()
  })
})
