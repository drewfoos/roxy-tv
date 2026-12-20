// Fonts made up for tests: an OpenType file with nothing in it but its names (and, for a
// PostScript one, an empty CFF table), as fontNames reads them. No real font is kept in
// the repository.

export interface NameRecord {
  platform: number
  encoding?: number
  language?: number
  id: number
  text: string
}

const enc = (r: NameRecord): number[] => {
  if (r.platform === 3) return [...r.text].flatMap((c) => [c.charCodeAt(0) >> 8, c.charCodeAt(0) & 255])
  return [...r.text].map((c) => c.charCodeAt(0) & 255)
}

/** The bytes of one face (at [at] in a larger file, for a collection). */
function face(records: NameRecord[], postscript: boolean, at: number): number[] {
  const strings: number[] = []
  const recs: number[] = []
  const u16 = (n: number) => [n >> 8, n & 255]
  const u32 = (n: number) => [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255]
  for (const r of records) {
    const bytes = enc(r)
    recs.push(...u16(r.platform), ...u16(r.encoding ?? (r.platform === 3 ? 1 : 0)), ...u16(r.language ?? (r.platform === 3 ? 0x409 : 0)), ...u16(r.id), ...u16(bytes.length), ...u16(strings.length))
    strings.push(...bytes)
  }
  const name = [...u16(0), ...u16(records.length), ...u16(6 + recs.length), ...recs, ...strings]
  const tables: [string, number[]][] = postscript ? [['CFF ', [1, 0, 4, 4]], ['name', name]] : [['name', name]]
  const head = 12 + tables.length * 16
  const out: number[] = [...(postscript ? [0x4f, 0x54, 0x54, 0x4f] : [0, 1, 0, 0]), ...u16(tables.length), 0, 0, 0, 0, 0, 0]
  let offset = at + head
  const bodies: number[] = []
  for (const [tag, body] of tables) {
    out.push(...[...tag].map((c) => c.charCodeAt(0)), 0, 0, 0, 0, ...u32(offset), ...u32(body.length))
    bodies.push(...body)
    offset += body.length
  }
  return [...out, ...bodies]
}

/** A made-up font with these names (family, full and PostScript, as a font has them). */
export function madeUpFont(records: NameRecord[], postscript = false): Uint8Array<ArrayBuffer> {
  return new Uint8Array(face(records, postscript, 0))
}

/** A made-up font of the usual kind: Windows family, full and PostScript names. */
export function namedFont(family: string, full = family, postscriptName = full.replace(/ /g, ''), postscript = false): Uint8Array<ArrayBuffer> {
  return madeUpFont(
    [
      { platform: 3, id: 1, text: family },
      { platform: 3, id: 4, text: full },
      { platform: 3, id: 6, text: postscriptName },
    ],
    postscript,
  )
}

/** A made-up collection of faces. */
export function madeUpCollection(faces: NameRecord[][]): Uint8Array<ArrayBuffer> {
  const head = 12 + faces.length * 4
  const out: number[] = [0x74, 0x74, 0x63, 0x66, 0, 1, 0, 0, 0, 0, 0, faces.length]
  const bodies: number[] = []
  for (const f of faces) {
    const at = head + bodies.length
    out.push((at >>> 24) & 255, (at >>> 16) & 255, (at >>> 8) & 255, at & 255)
    bodies.push(...face(f, false, at))
  }
  return new Uint8Array([...out, ...bodies])
}
