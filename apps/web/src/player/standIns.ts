// Fonts a styled subtitle names and no font handed to the renderer has (its file did not
// carry them): which the web stands in, and the script with their names changed to the
// stand-ins'. libass in the browser has only the fonts it is handed: every such name fell
// to its one default family, Liberation Sans, so Times New Roman came out a sans 9% wider,
// Tahoma 8% wider, a bold line in a synthetic bold, and the app (whose fontconfig stands in
// fonts of the same widths) drew it otherwise. The server lists the stand-ins (GET
// /v1/subtitles/stand-ins: the families each is for, the faces it has); a name it does
// not list gets the generic one (Liberation Sans, Arial's widths), as the app's does.
//
// Once every name is found, the default family is free for the letters the fonts lack
// (Chinese, Arabic, Thai: see subtitles.ts), as it is for a plain track.
import type { StandInFace as Face, StandInTable } from '../api/types'
import { asciiLower } from './fontNames'

/** How libass reads a font name: '@' (a vertical font) and the spaces around it apart. */
function nameOf(raw: string): { name: string; vertical: boolean } {
  const t = raw.trim()
  return t.startsWith('@') ? { name: t.slice(1).trim(), vertical: true } : { name: t, vertical: false }
}

const STYLES = new Set(['[v4+ styles]', '[v4 styles]', '[v4++ styles]'])
// libass's own formats when a section has no Format line (ass.c).
const STYLE_FORMAT = ['name', 'fontname', 'fontsize', 'primarycolour', 'secondarycolour', 'outlinecolour', 'backcolour', 'bold', 'italic']
const EVENT_FORMAT = ['layer', 'start', 'end', 'style', 'name', 'marginl', 'marginr', 'marginv', 'effect', 'text']

// A \fn tag in an override block: its name runs to the next tag, the block's end or a
// parenthesis (libass ends a tag's name at '(' and a nested tag's argument at ')').
const FN = /(\\\s*fn)([^\\}()]*)/g
const BLOCK = /\{[^}]*\}/g

interface Line {
  text: string
  section: string
  format: string[] | null
}

function* lines(script: string): Generator<Line & { end: string }> {
  let section = ''
  const formats: Record<string, string[]> = {}
  for (const m of script.matchAll(/([^\r\n]*)(\r\n|\r|\n|$)/g)) {
    if (m[0] === '') break
    const text = m[1]
    const t = text.trim()
    if (t.startsWith('[') && t.endsWith(']')) section = asciiLower(t)
    else if (/^format\s*:/i.test(t)) formats[section] = t.slice(t.indexOf(':') + 1).split(',').map((f) => asciiLower(f.trim()))
    yield { text, end: m[2], section, format: formats[section] ?? null }
  }
}

/** Splits "Style: a,b,c" into its fields as libass does: the last field takes the rest. */
function fields(text: string, count: number): { head: string; parts: string[] } {
  const colon = text.indexOf(':')
  const head = text.slice(0, colon + 1)
  const parts: string[] = []
  let rest = text.slice(colon + 1)
  for (let i = 0; i < count - 1; i++) {
    const comma = rest.indexOf(',')
    if (comma < 0) break
    parts.push(rest.slice(0, comma))
    rest = rest.slice(comma + 1)
  }
  parts.push(rest)
  return { head, parts }
}

/** What a styled script asks of fonts. */
export interface NamedFonts {
  /** The names it draws in (lower case, as libass compares them; '' for a style that names none). */
  names: Set<string>
  /** Whether a line may be bold or italic (a style that is, or a \b or \i tag that makes one). */
  bold: boolean
  italic: boolean
  /** Its own fonts ([Fonts] section) or a line in libass's built-in style (Arial, no line to rename): not every name can be told or changed. */
  untold: boolean
}

export function namedFonts(script: string): NamedFonts {
  const names = new Set<string>()
  let bold = false
  let italic = false
  let untold = false
  const styles = new Set<string>()
  const used = new Set<string>()
  for (const l of lines(script)) {
    const t = l.text.trimStart()
    if (l.section === '[fonts]' && /^fontname\s*:/i.test(t)) untold = true
    if (STYLES.has(l.section) && /^style\s*:/i.test(t)) {
      const format = l.format ?? STYLE_FORMAT
      const { parts } = fields(t, format.length)
      const at = (f: string) => parts[format.indexOf(f)]
      const font = format.indexOf('fontname') >= 0 ? at('fontname') : undefined
      names.add(asciiLower(font === undefined ? 'Arial' : nameOf(font).name))
      if (Number(at('bold') ?? 0) !== 0) bold = true
      if (Number(at('italic') ?? 0) !== 0) italic = true
      styles.add((at('name') ?? '').trim().replace(/^\*+/, ''))
    } else if (l.section === '[events]' && /^dialogue\s*:/i.test(t)) {
      const format = l.format ?? EVENT_FORMAT
      const { parts } = fields(t, format.length)
      const style = (parts[format.indexOf('style')] ?? '').trim().replace(/^\*+/, '')
      used.add(asciiLower(style) === 'default' ? 'Default' : style)
      const text = parts[format.indexOf('text')] ?? ''
      for (const block of text.matchAll(BLOCK)) {
        for (const m of block[0].matchAll(FN)) {
          const n = nameOf(m[2]).name
          if (n && n !== '0') names.add(asciiLower(n))
        }
        if (/\\\s*b\s*(1|[5-9]\d\d)(?!\d)/.test(block[0])) bold = true
        if (/\\\s*i\s*1(?!\d)/.test(block[0])) italic = true
      }
    }
  }
  // A line whose style is not there takes the script's "Default", else libass's own
  // (Arial), which is in no line of the script to be renamed.
  if (!styles.has('Default') && [...used].some((s) => !styles.has(s))) untold = true
  return { names, bold, italic, untold }
}

/** The script with each font name in `to` (by its lower-case name) changed, in styles and \fn tags; everything else as it was. */
export function renameFonts(script: string, to: Map<string, string>): string {
  if (!to.size) return script
  const rename = (raw: string) => {
    const lead = raw.match(/^\s*/)![0]
    const trail = raw.match(/\s*$/)![0]
    const { name, vertical } = nameOf(raw)
    const target = to.get(asciiLower(name))
    return target === undefined ? raw : lead + (vertical ? '@' : '') + target + trail
  }
  let out = ''
  for (const l of lines(script)) {
    const t = l.text
    if (STYLES.has(l.section) && /^\s*style\s*:/i.test(t)) {
      const format = l.format ?? STYLE_FORMAT
      const i = format.indexOf('fontname')
      const { head, parts } = fields(t, format.length)
      if (i >= 0 && i < parts.length) parts[i] = rename(parts[i])
      out += head + parts.join(',') + l.end
    } else if (l.section === '[events]' && /^\s*dialogue\s*:/i.test(t)) {
      const format = l.format ?? EVENT_FORMAT
      const { head, parts } = fields(t, format.length)
      const i = format.indexOf('text')
      if (i >= 0 && i < parts.length) {
        parts[i] = parts[i].replace(BLOCK, (block) =>
          block.replace(FN, (all, tagText: string, raw: string) => {
            const n = nameOf(raw).name
            return !n || n === '0' ? all : tagText + rename(raw)
          }),
        )
      }
      out += head + parts.join(',') + l.end
    } else out += t + l.end
  }
  return out
}

/** A stand-in to hand the renderer: a family, and the face a name asked for (null: the faces the lines may use). */
export interface StandIn {
  family: string
  face: Face | null
}

const FACE_SUFFIX: [RegExp, Face][] = [
  [/^(.*\S)\s+bold\s+italic$/, 'boldItalic'],
  [/^(.*\S)\s+bold\s+oblique$/, 'boldItalic'],
  [/^(.*\S)\s+bold$/, 'bold'],
  [/^(.*\S)\s+italic$/, 'italic'],
  [/^(.*\S)\s+oblique$/, 'italic'],
]

/**
 * The stand-in for a name no handed font has: the table's family for it; for a family
 * named with a face ("Arial Bold", which Windows finds by its full name) that face of the
 * family's stand-in; else the generic one. null when the server has no generic one.
 */
export function standInFor(name: string, table: StandInTable): StandIn | null {
  const of = (n: string) => table.standIns.find((s) => s.for.includes(n))
  const whole = of(name)
  if (whole) return { family: whole.family, face: null }
  for (const [suffix, face] of FACE_SUFFIX) {
    const m = name.match(suffix)
    const st = m && of(m[1])
    if (st) return { family: st.family, face: st.faces.includes(face) ? face : null }
  }
  return table.generic ? { family: table.generic, face: null } : null
}

/** The faces of a stand-in the lines may use: regular, and bold and italic where the script has them. */
export function facesFor(st: StandIn, named: NamedFonts, has: Face[]): Face[] {
  if (st.face) return [st.face]
  const want: Face[] = ['regular']
  if (named.bold) want.push('bold')
  if (named.italic) want.push('italic')
  if (named.bold && named.italic) want.push('boldItalic')
  return want.filter((f) => has.includes(f))
}
