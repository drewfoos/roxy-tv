// The names libass finds a font by, read from the font itself (its OpenType 'name' table),
// so the web can tell which fonts a styled subtitle names that no font it was handed has.
// libass (ass_fontselect.c, get_font_info and matches_full_or_postscript_name) knows a
// face by its families (name ID 1, Windows records, any language) and, as Windows does, by
// its full names (ID 4) when its outlines are TrueType or by its PostScript name (ID 6)
// when they are PostScript (CFF); names are compared without regard to ASCII case. A face
// with no Windows family takes FreeType's (here: the Macintosh record's).

/** A face's names, as libass matches them: lower case (ASCII only, as libass compares). */
export interface FaceNames {
  families: string[]
  /** Full names (TrueType outlines) or the PostScript name (PostScript outlines): what a name like "Arial Bold" matches. */
  full: string[]
  /** The face's full name as written in it (English first), to ask for this face by. */
  fullName: string
  postscript: boolean
}

/** ASCII lower case: libass compares names with ass_strcasecmp, which folds A-Z only. */
export const asciiLower = (s: string) => s.replace(/[A-Z]/g, (c) => c.toLowerCase())

const tag = (b: DataView, at: number) => String.fromCharCode(b.getUint8(at), b.getUint8(at + 1), b.getUint8(at + 2), b.getUint8(at + 3))

function utf16be(b: DataView, at: number, length: number): string {
  let s = ''
  for (let i = 0; i + 1 < length; i += 2) s += String.fromCharCode(b.getUint16(at + i))
  return s
}

function latin1(b: DataView, at: number, length: number): string {
  let s = ''
  for (let i = 0; i < length; i++) s += String.fromCharCode(b.getUint8(at + i))
  return s
}

const SFNT = new Set(['\x00\x01\x00\x00', 'OTTO', 'true', 'typ1'])

function face(b: DataView, at: number): FaceNames | null {
  if (!SFNT.has(tag(b, at))) return null
  const tables = b.getUint16(at + 4)
  let name = -1
  let end = 0
  let postscript = tag(b, at) === 'OTTO'
  for (let i = 0; i < tables; i++) {
    const rec = at + 12 + i * 16
    const t = tag(b, rec)
    if (t === 'name') {
      name = b.getUint32(rec + 8)
      end = Math.min(b.byteLength, name + b.getUint32(rec + 12))
    }
    if (t === 'CFF ' || t === 'CFF2') postscript = true
  }
  if (name < 0) return null
  const count = b.getUint16(name + 2)
  const strings = name + b.getUint16(name + 4)
  const families: string[] = []
  const full: { text: string; english: boolean }[] = []
  let psName = ''
  let macFamily = ''
  for (let i = 0; i < count; i++) {
    const rec = name + 6 + i * 12
    const platform = b.getUint16(rec)
    const language = b.getUint16(rec + 4)
    const id = b.getUint16(rec + 6)
    const length = b.getUint16(rec + 8)
    const start = strings + b.getUint16(rec + 10)
    if (start + length > end) continue // FreeType leaves out a record past its table, and so does libass
    if (platform === 3 && (id === 1 || id === 4 || id === 6)) {
      const text = utf16be(b, start, length).trim()
      if (!text) continue
      if (id === 1) families.push(text)
      else if (id === 4) full.push({ text, english: language === 0x409 })
      else if (!psName) psName = text
    } else if (platform === 1 && length) {
      if (id === 1 && !macFamily) macFamily = latin1(b, start, length).trim()
      if (id === 6 && !psName) psName = latin1(b, start, length).trim()
    }
  }
  if (!families.length && macFamily) families.push(macFamily)
  if (!families.length) return null // libass takes no face without a name
  full.sort((a, b) => Number(b.english) - Number(a.english))
  const fullName = postscript ? psName : (full[0]?.text ?? '')
  return {
    families: [...new Set(families.map(asciiLower))],
    full: postscript ? (psName ? [asciiLower(psName)] : []) : [...new Set(full.map((f) => asciiLower(f.text)))],
    fullName,
    postscript,
  }
}

/**
 * The faces of a font file (one, or each of a collection's), with the names libass knows
 * each by. null when the file cannot be read as an OpenType or TrueType font (or
 * collection): what it may be called is then not known.
 */
export function fontFaces(font: Uint8Array): FaceNames[] | null {
  try {
    const b = new DataView(font.buffer, font.byteOffset, font.byteLength)
    if (font.byteLength < 12) return null
    if (tag(b, 0) === 'ttcf') {
      const n = b.getUint32(8)
      if (n === 0 || n > 4096) return null
      const faces: FaceNames[] = []
      for (let i = 0; i < n; i++) {
        const f = face(b, b.getUint32(12 + i * 4))
        if (!f) return null
        faces.push(f)
      }
      return faces
    }
    const f = face(b, 0)
    return f ? [f] : null
  } catch {
    return null // a table past the end: not a font that can be read
  }
}

/** Every name a font is found by (all its faces'), or null when it cannot be read. */
export function fontNames(font: Uint8Array): string[] | null {
  const faces = fontFaces(font)
  return faces && [...new Set(faces.flatMap((f) => [...f.families, ...f.full]))]
}

/**
 * The font with one more family name (a Windows record, in English), so libass finds it
 * among that family's faces too: a face of the family that lacks a letter then gives way
 * to this one for it (libass takes, of a family's faces, the nearest in weight and slant
 * that has the letter; of equals, the one handed first). A copy; null when the font is not
 * one this can change (a collection, a name table of another format).
 */
export function withFamily(font: Uint8Array, family: string): Uint8Array<ArrayBuffer> | null {
  try {
    const b = new DataView(font.buffer, font.byteOffset, font.byteLength)
    if (font.byteLength < 12 || !SFNT.has(tag(b, 0))) return null
    const tables = b.getUint16(4)
    let rec = -1
    for (let i = 0; i < tables; i++) if (tag(b, 12 + i * 16) === 'name') rec = 12 + i * 16
    if (rec < 0) return null
    const at = b.getUint32(rec + 8)
    const length = b.getUint32(rec + 12)
    if (at + length > font.byteLength || b.getUint16(at) !== 0) return null
    const count = b.getUint16(at + 2)
    const storage = at + b.getUint16(at + 4)
    if (storage > at + length || at + 6 + count * 12 > at + length) return null
    const old = font.subarray(storage, at + length)
    const text = [...family].flatMap((c) => [c.charCodeAt(0) >> 8, c.charCodeAt(0) & 255])
    // The records, the new one among them in the order the format asks for (platform, encoding, language, name).
    const records: number[][] = []
    for (let i = 0; i < count; i++) records.push([...font.subarray(at + 6 + i * 12, at + 18 + i * 12)])
    const key = (r: number[]) => [(r[0] << 8) | r[1], (r[2] << 8) | r[3], (r[4] << 8) | r[5], (r[6] << 8) | r[7]]
    const added = [0, 3, 0, 1, 0x04, 0x09, 0, 1, text.length >> 8, text.length & 255, old.length >> 8, old.length & 255]
    const before = (a: number[], z: number[]) => {
      const [x, y] = [key(a), key(z)]
      for (let i = 0; i < 4; i++) if (x[i] !== y[i]) return x[i] < y[i]
      return false
    }
    const place = records.findIndex((r) => before(added, r))
    records.splice(place < 0 ? records.length : place, 0, added)
    if (old.length + text.length > 0xffff) return null
    const head = 6 + records.length * 12
    const table = [0, 0, records.length >> 8, records.length & 255, head >> 8, head & 255, ...records.flat(), ...old, ...text]
    // The new table goes at the end (on a 4-byte boundary); the directory points at it.
    const end = (font.byteLength + 3) & ~3
    const out = new Uint8Array(end + ((table.length + 3) & ~3))
    out.set(font)
    out.set(table, end)
    const v = new DataView(out.buffer)
    v.setUint32(rec + 8, end)
    v.setUint32(rec + 12, table.length)
    return out
  } catch {
    return null
  }
}
