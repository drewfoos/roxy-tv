import { describe, expect, it } from 'vitest'
import type { StandInTable } from '../api/types'
import { facesFor, namedFonts, renameFonts, standInFor } from './standIns'

const HEAD = `[Script Info]
ScriptType: v4.00+

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
`
const style = (name: string, font: string, bold = 0, italic = 0) => `Style: ${name},${font},48,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,${bold},${italic},0,0,100,100,0,0,1,2,0,2,10,10,10,1\n`
const EVENTS = '\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n'
const line = (style: string, text: string) => `Dialogue: 0,0:00:01.00,0:00:02.00,${style},,0,0,0,,${text}\n`

const TABLE: StandInTable = {
  generic: 'Liberation Sans',
  standIns: [
    { family: 'Liberation Sans', for: ['arial', 'helvetica', 'sans-serif', 'trebuchet ms'], faces: ['regular', 'bold', 'italic', 'boldItalic'] },
    { family: 'Liberation Serif', for: ['times new roman', 'georgia'], faces: ['regular', 'bold', 'italic', 'boldItalic'] },
    { family: 'Tahoma', for: ['tahoma'], faces: ['regular', 'bold'] },
  ],
}

describe('the fonts a styled script names', () => {
  it('are its styles\' and its \\fn tags\', as libass reads them', () => {
    const s = HEAD + style('Default', 'Trebuchet MS') + style('Sign', ' @Times New Roman ') + style('Empty', '') + EVENTS +
      line('Default', 'Hi {\\fnArial Bold\\fs20}there{\\fn}{\\fn0} {\\ fn  Tahoma \\b1}x{\\t(0,100,\\fnGeorgia)}') +
      line('Sign', '{\\p1}m 0 0 l 1 1{\\p0}') +
      'Comment: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\fnNot Drawn}\n'
    const n = namedFonts(s)
    expect([...n.names].sort()).toEqual(['', 'arial bold', 'georgia', 'tahoma', 'times new roman', 'trebuchet ms'])
    expect(n).toMatchObject({ bold: true, italic: false, untold: false })
  })

  it('say whether a line may be bold or italic: a style, or a tag that makes one', () => {
    expect(namedFonts(HEAD + style('Default', 'Arial', -1) + EVENTS + line('Default', 'x'))).toMatchObject({ bold: true, italic: false })
    expect(namedFonts(HEAD + style('Default', 'Arial', 0, 1) + EVENTS + line('Default', 'x'))).toMatchObject({ bold: false, italic: true })
    expect(namedFonts(HEAD + style('Default', 'Arial') + EVENTS + line('Default', '{\\i1\\b700}x'))).toMatchObject({ bold: true, italic: true })
    // \b0, \b300 (lighter), \blur, \be, \bord and \iclip make nothing bold or italic.
    expect(namedFonts(HEAD + style('Default', 'Arial') + EVENTS + line('Default', '{\\b0\\b300\\blur1\\be1\\bord2\\iclip(0,0,1,1)\\i0}x'))).toMatchObject({ bold: false, italic: false })
  })

  // A line whose style is not in the script takes its "Default"; with none, libass's own
  // (Arial), which no line of the script names to be renamed: the names are not all told.
  it('are not all told when a line takes libass\'s own style, or the script carries fonts of its own', () => {
    expect(namedFonts(HEAD + style('Sign', 'Arial') + EVENTS + line('Missing', 'x')).untold).toBe(true)
    expect(namedFonts(HEAD + style('Default', 'Arial') + EVENTS + line('Missing', 'x')).untold).toBe(false)
    expect(namedFonts(HEAD + style('Sign', 'Arial') + EVENTS + line('*Sign', 'x') + line('default', 'x').replace('default', 'Sign')).untold).toBe(false)
    expect(namedFonts(HEAD + style('Default', 'Arial') + EVENTS + line('Default', 'x') + '\n[Fonts]\nfontname: a_0.ttf\nM(\n').untold).toBe(true)
  })

  it('are renamed in styles and \\fn tags, and nothing else changes', () => {
    const s = HEAD + style('Default', 'Trebuchet MS') + style('Sign', ' @Times New Roman ') + style('Kept', 'Carried Font') + style('Empty', '') + EVENTS +
      line('Default', 'Hi {\\fnArial Bold\\fs20}there{\\fn}{\\fn0} {\\ fn  Tahoma \\b1}x{\\t(0,100,\\fnTahoma)} Arial {fnArial}') +
      'Comment: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\fnTahoma}\n'
    const to = new Map([
      ['trebuchet ms', 'Liberation Sans'],
      ['times new roman', 'Liberation Serif'],
      ['arial bold', 'Liberation Sans Bold'],
      ['tahoma', 'Tahoma'],
      ['', 'Liberation Sans'],
    ])
    const out = renameFonts(s.replace(/\n/g, '\r\n'), to)
    expect(out).toBe(
      (HEAD + style('Default', 'Liberation Sans') + style('Sign', ' @Liberation Serif ') + style('Kept', 'Carried Font') + style('Empty', 'Liberation Sans') + EVENTS +
        line('Default', 'Hi {\\fnLiberation Sans Bold\\fs20}there{\\fn}{\\fn0} {\\ fn  Tahoma \\b1}x{\\t(0,100,\\fnTahoma)} Arial {fnArial}') +
        'Comment: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\fnTahoma}\n').replace(/\n/g, '\r\n'),
    )
    expect(renameFonts(s, new Map())).toBe(s)
  })

  it('are renamed by the section\'s own Format: the font name need not be second', () => {
    const s = '[V4+ Styles]\nFormat: Fontname, Name, Fontsize\nStyle: Arial,Default,20\n\n[Events]\nFormat: Text, Layer, Start, End, Style\nDialogue: {\\fnArial}a,b,0,0:00:00.00,0:00:01.00,Default\n'
    expect(namedFonts(s).names).toEqual(new Set(['arial']))
    expect(renameFonts(s, new Map([['arial', 'Liberation Sans']]))).toBe(
      '[V4+ Styles]\nFormat: Fontname, Name, Fontsize\nStyle: Liberation Sans,Default,20\n\n[Events]\nFormat: Text, Layer, Start, End, Style\nDialogue: {\\fnLiberation Sans}a,b,0,0:00:00.00,0:00:01.00,Default\n',
    )
  })
})

describe('the stand-in for a font a file does not carry', () => {
  it('is the table\'s for its family, else the generic one', () => {
    expect(standInFor('times new roman', TABLE)).toEqual({ family: 'Liberation Serif', face: null })
    expect(standInFor('trebuchet ms', TABLE)).toEqual({ family: 'Liberation Sans', face: null })
    expect(standInFor('fot-rodin pro b', TABLE)).toEqual({ family: 'Liberation Sans', face: null })
    expect(standInFor('fot-rodin pro b', { standIns: TABLE.standIns })).toBeNull() // a server without the generic one
  })

  // "Arial Bold" (13 tracks here) is Arial's bold face, found by its full name on Windows.
  it('is that face of its family\'s stand-in for a family named with a face', () => {
    expect(standInFor('arial bold', TABLE)).toEqual({ family: 'Liberation Sans', face: 'bold' })
    expect(standInFor('arial bold italic', TABLE)).toEqual({ family: 'Liberation Sans', face: 'boldItalic' })
    expect(standInFor('georgia italic', TABLE)).toEqual({ family: 'Liberation Serif', face: 'italic' })
    expect(standInFor('tahoma italic', TABLE)).toEqual({ family: 'Tahoma', face: null }) // a face it does not have: the family
    expect(standInFor('arial rounded mt bold', TABLE)).toEqual({ family: 'Liberation Sans', face: null }) // not Arial's
  })

  it('brings the faces the lines may use, of those the server has', () => {
    const plain = { names: new Set<string>(), bold: false, italic: false, untold: false }
    expect(facesFor({ family: 'Liberation Serif', face: null }, plain, TABLE.standIns[1].faces)).toEqual(['regular'])
    expect(facesFor({ family: 'Liberation Serif', face: null }, { ...plain, bold: true, italic: true }, TABLE.standIns[1].faces)).toEqual(['regular', 'bold', 'italic', 'boldItalic'])
    expect(facesFor({ family: 'Tahoma', face: null }, { ...plain, bold: true, italic: true }, TABLE.standIns[2].faces)).toEqual(['regular', 'bold'])
    expect(facesFor({ family: 'Liberation Sans', face: 'bold' }, plain, TABLE.standIns[0].faces)).toEqual(['bold'])
  })
})
