// Plain-text subtitles (SubRip, WebVTT) as the ASS script the renderer reads. The server
// sends a text track byte for byte, and libass reads ASS only: handed an .srt as it is, it
// finds no lines in it and draws nothing, with no error (every SubRip track and every
// .srt beside a video was blank on the web).

/** ASS/SSA as it is; anything else is taken for SubRip or WebVTT. */
export function isAss(text: string): boolean {
  return /^﻿?\s*\[(Script Info|V4\+? Styles|Events)\]/i.test(text) || /^\s*\[Events\]\s*$/im.test(text)
}

/** One line of a plain-text track. */
export interface PlainCue {
  startMs: number
  endMs: number
  /** As written: its lines, with whatever tags the file has. */
  lines: string[]
  /** WebVTT cue settings (what follows the times), '' for SubRip. */
  settings: string
}

// 00:01:02,345 --> 00:01:04,000 (SubRip), 01:02.345 --> 01:04.000 line:10% (WebVTT). The
// seconds may have one digit, as ffmpeg reads them (00:00:1,000: the app showed the cue).
const TIMES = /^\s*((?:\d+:)?\d{1,2}:\d{1,2}[.,]\d{1,3})\s*-->\s*((?:\d+:)?\d{1,2}:\d{1,2}[.,]\d{1,3})(.*)$/

function ms(stamp: string): number {
  const [clock, frac = '0'] = stamp.split(/[.,]/)
  const parts = clock.split(':').map(Number)
  const [h, m, s] = parts.length === 3 ? parts : [0, parts[0], parts[1]]
  return ((h * 60 + m) * 60 + s) * 1000 + Math.round(Number('0.' + frac) * 1000)
}

/** The cues of a SubRip or WebVTT file, in the file's order. Headers, notes and styles have no times and are left out. */
export function parsePlain(text: string): PlainCue[] {
  const lines = text.replace(/^﻿/, '').split(/\r\n|\r|\n/)
  const cues: PlainCue[] = []
  for (let i = 0; i < lines.length; i++) {
    const m = TIMES.exec(lines[i])
    if (!m) continue
    const body: string[] = []
    while (i + 1 < lines.length && lines[i + 1].trim() !== '' && !TIMES.test(lines[i + 1])) body.push(lines[++i])
    // SubRip numbers its cues on the line before the times: a number left at the end of
    // this cue's lines, with the next cue's times right after it, is the next one's.
    if (body.length > 1 && /^\d+$/.test(body[body.length - 1].trim()) && i + 1 < lines.length && TIMES.test(lines[i + 1])) body.pop()
    const startMs = ms(m[1])
    const endMs = ms(m[2])
    if (body.length === 0 || endMs <= startMs) continue
    cues.push({ startMs, endMs, lines: body, settings: m[3].trim() })
  }
  return cues
}

const ENTITIES: Record<string, string> = { amp: '&', lt: '<', gt: '>', nbsp: ' ', quot: '"', apos: "'", lrm: '‎', rlm: '‏' }

const SWITCHES: Record<string, string> = { i: 'i', em: 'i', b: 'b', strong: 'b', u: 'u', s: 's', strike: 's' }

/** #RRGGBB or a few names, as ASS writes a colour (blue first). */
function assColour(value: string): string | null {
  const named: Record<string, string> = { white: 'ffffff', black: '000000', red: 'ff0000', green: '008000', lime: '00ff00', blue: '0000ff', yellow: 'ffff00', cyan: '00ffff', magenta: 'ff00ff' }
  const hex = /^#?([0-9a-f]{6})$/i.exec(value.trim())?.[1] ?? named[value.trim().toLowerCase()]
  if (!hex) return null
  return `&H${hex.slice(4, 6)}${hex.slice(2, 4)}${hex.slice(0, 2)}&`.toUpperCase()
}

/**
 * One cue's text as an ASS event's text. Kept: italics, bold, underline, strike-through,
 * a font colour, and the ASS tags some .srt files carry ({\an8} and the like). Every other
 * tag goes, and a brace that is not such a tag is written so that it shows.
 */
export function assText(lines: string[]): string {
  let coloured = 0 // font colours open: a closing </font> ends a colour only if one was set
  const one = (line: string): string => {
    let out = ''
    for (let i = 0; i < line.length; ) {
      const c = line[i]
      if (c === '<') {
        const end = line.indexOf('>', i)
        const tag = end > i ? line.slice(i + 1, end) : ''
        const name = /^\/?\s*([a-z]+)/i.exec(tag)?.[1]?.toLowerCase()
        if (end > i && (name || /^\/?\d/.test(tag) || tag.startsWith('/'))) {
          const closing = tag.startsWith('/')
          if (name && SWITCHES[name]) out += `{\\${SWITCHES[name]}${closing ? 0 : 1}}`
          else if (name === 'font') {
            const colour = closing ? null : assColour(/color\s*=\s*["']?([^"'\s>]+)/i.exec(tag)?.[1] ?? '')
            if (colour) {
              coloured++
              out += `{\\c${colour}}`
            } else if (closing && coloured > 0) {
              coloured--
              out += '{\\c}'
            }
          }
          i = end + 1
          continue
        }
      }
      if (c === '{') {
        const end = line.indexOf('}', i)
        if (end > i && line[i + 1] === '\\') {
          out += line.slice(i, end + 1)
          i = end + 1
          continue
        }
        out += '\\{'
        i++
        continue
      }
      if (c === '}') {
        out += '\\}'
        i++
        continue
      }
      if (c === '&') {
        const m = /^&(#\d+|#x[0-9a-f]+|[a-z]+);/i.exec(line.slice(i, i + 12))
        if (m) {
          const code = m[1]
          const text = code[0] === '#' ? String.fromCodePoint(code[1].toLowerCase() === 'x' ? parseInt(code.slice(2), 16) : Number(code.slice(1))) : ENTITIES[code.toLowerCase()]
          if (text !== undefined) {
            out += text
            i += m[0].length
            continue
          }
        }
      }
      out += c
      i++
    }
    return out.trim()
  }
  const written = lines.map(one).filter((l) => l !== '')
  // Tags and nothing to read: not a line.
  if (!written.some((l) => l.replace(/\{\\[^}]*\}/g, '').trim() !== '')) return ''
  return written.join('\\N')
}

function assTime(msIn: number): string {
  const cs = Math.max(0, Math.round(msIn / 10))
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${Math.floor(cs / 360000)}:${pad(Math.floor(cs / 6000) % 60)}:${pad(Math.floor(cs / 100) % 60)}.${pad(cs % 100)}`
}

/** A WebVTT cue placed in the top part of the picture (line:0, line:10%) is written at the top. */
function atTop(settings: string): boolean {
  const line = /(?:^|\s)line:(-?[\d.]+)(%?)/.exec(settings)
  if (!line) return false
  const n = Number(line[1])
  return line[2] === '%' ? n < 40 : n >= 0 && n < 5
}

// ---- line breaks where libass in the browser makes none ----
// jassub's libass is built without a line-breaking library: it breaks a line only at a
// space. Chinese, Japanese and Thai put none between words, so a long line ran off both
// edges as one line (mpv, in the app, breaks it by Unicode's rules). The script carries
// the breaks instead: \N where the line is estimated to run past the room it has.

/** Scripts written without spaces between words. Korean has spaces, which libass breaks at. */
const UNSPACED = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Thai}]/u
/** Full-width letters and marks: as wide as the font's em. */
const FULL_WIDTH = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}\u3000-\u303f\uff01-\uff60\uffe0-\uffe6]/u
/** Never the first of a line (Japanese and Chinese typesetting: closing marks, small kana, the long vowel). */
const NO_START = /^[、。，．・：；？！ー」』）］｝〕〉》】〙〗’”…‥々ゝゞヽヾぁぃぅぇぉっゃゅょゎゕゖァィゥェォッャュョヮヵヶ,.!?:;)\]}%]/u
/** Never the last of a line: opening marks. */
const NO_END = /[「『（［｛〔〈《【〘〖‘“(\[{]$/u

/**
 * How wide a letter is, as a share of the font size: full width 0.8 (the server's
 * fallback font draws them 0.76 of the size: one em, by libass's sizing), Thai 0.5,
 * a mark over a letter nothing, other letters 0.55 (Liberation Sans is near 0.45 on
 * average): a little over, so a line broken here is never broken again by libass.
 */
function letterWidth(c: string): number {
  if (c === ' ') return 0.25
  if (/\p{M}/u.test(c)) return 0
  if (FULL_WIDTH.test(c)) return 0.8
  if (/\p{Script=Thai}/u.test(c)) return 0.5
  return 0.55
}

/** The words of a run of text (Unicode's word boundaries, with a dictionary for Thai and Japanese); without Intl.Segmenter, every unspaced letter is one. */
let segmenter: Intl.Segmenter | null | undefined
function wordsOf(run: string): string[] {
  if (segmenter === undefined) segmenter = typeof Intl !== 'undefined' && 'Segmenter' in Intl ? new Intl.Segmenter(undefined, { granularity: 'word' }) : null
  if (segmenter) return [...segmenter.segment(run)].map((x) => x.segment)
  const out: string[] = []
  for (const c of run) {
    if (out.length && (/\p{M}/u.test(c) || (!UNSPACED.test(c) && !UNSPACED.test(out[out.length - 1].slice(-1))))) out[out.length - 1] += c
    else out.push(c)
  }
  return out
}

const visibleText = (s: string) => s.replace(/\{\\[^}]*\}/g, '')

/**
 * One line of an event (no \N in it) with \N put in where it would run past [room]
 * script pixels at font [size]: only a line with Chinese, Japanese or Thai letters (any
 * other has spaces, which libass breaks at). Lines come out even, broken between words, at
 * a space where there is one, never before a closing mark, kana alone (a particle) or after
 * an opening one. Tags ({\i1}) and escapes stay whole.
 */
export function wrapLine(line: string, room: number, size: number): string {
  if (!UNSPACED.test(line)) return line
  // Pieces that are never split: a tag goes with what follows it.
  type Piece = { text: string; width: number; space: boolean }
  const pieces: Piece[] = []
  let tags = ''
  const add = (text: string, space = false) => {
    pieces.push({ text: tags + text, width: [...text].reduce((w, c) => w + letterWidth(c), 0) * size, space })
    tags = ''
  }
  for (let i = 0; i < line.length; ) {
    if (line[i] === '{') {
      const end = line.indexOf('}', i)
      if (end > i) {
        tags += line.slice(i, end + 1)
        i = end + 1
        continue
      }
    }
    if (line[i] === ' ') {
      add(' ', true)
      i++
      continue
    }
    // A run up to the next space or tag; an escape (\h, \{) stays inside its word.
    let j = i
    while (j < line.length && line[j] !== ' ' && line[j] !== '{') j += line[j] === '\\' ? 2 : 1
    for (const w of wordsOf(line.slice(i, j))) add(w)
    i = j
  }
  if (tags) {
    if (pieces.length) pieces[pieces.length - 1].text += tags
    else return line
  }
  // Where a line may end: after a space, or between two words where one side is unspaced.
  const mayBreakBefore = (k: number): boolean => {
    const a = pieces[k - 1]
    const b = pieces[k]
    if (b.space) return false
    if (a.space) return true
    const left = visibleText(a.text)
    const right = visibleText(b.text)
    if (!left || !right) return false
    if (!UNSPACED.test(left.slice(-1)) && !UNSPACED.test(right[0])) return false
    // Kana alone (a particle, an inflection's ending) stays with the word before it:
    // "散歩に" and "ですか" are not broken.
    if (/^\p{Script=Hiragana}+$/u.test(right)) return false
    return !NO_START.test(right) && !NO_END.test(left)
  }
  // Pieces between two places a line may end are one chunk.
  const chunks: Piece[] = []
  pieces.forEach((p, k) => {
    if (k === 0 || mayBreakBefore(k)) chunks.push({ ...p })
    else {
      const c = chunks[chunks.length - 1]
      c.text += p.text
      c.width += p.width
    }
  })
  const total = chunks.reduce((w, c) => w + c.width, 0)
  if (total <= room) return line
  // As many lines as it takes, each as near the same width as the breaks allow.
  const target = total / Math.ceil(total / room)
  const lines: string[] = []
  let cur = ''
  let width = 0
  for (const c of chunks) {
    const after = width + c.width
    if (cur && (after > room || (after > target && after - target > target - width))) {
      lines.push(cur)
      cur = ''
      width = 0
    }
    cur += c.text
    width += c.width
  }
  lines.push(cur)
  return lines.map((l) => l.replace(/^ +| +$/g, '')).join('\\N')
}

/**
 * The script is the picture as it lies in a 1920 x 1080 frame (a 16:9 window): a film
 * wider than that is 1920 wide, a narrower picture 1080 high. So a line is the same height
 * on a 16:9 screen whatever the picture's shape, as mpv draws plain subtitles in the app
 * (sized by the window, not the picture). The script was 1920 wide on every file, and a
 * 4:3 picture's text, a share of its width, came out 25% smaller.
 */
const FRAME_WIDTH = 1920
const FRAME_HEIGHT = 1080
/** The plain style's font size and side margins, in script pixels. */
const FONT_SIZE = 52
const SIDE_MARGIN = 100

/** The script's size for a picture of [shape] (any units): its proportions, inside the frame. */
export function scriptSize(shape?: { width: number; height: number } | null): { width: number; height: number } {
  if (!shape || !(shape.width > 0) || !(shape.height > 0)) return { width: FRAME_WIDTH, height: FRAME_HEIGHT }
  const aspect = shape.width / shape.height
  return aspect >= FRAME_WIDTH / FRAME_HEIGHT
    ? { width: FRAME_WIDTH, height: Math.round(FRAME_WIDTH / aspect) }
    : { width: Math.round(FRAME_HEIGHT * aspect), height: FRAME_HEIGHT }
}

/**
 * A SubRip or WebVTT file as an ASS script, in one plain style: white, a thin dark edge,
 * bottom centre, in the renderer's own font. [shape] is the picture's size (any units):
 * the script takes its proportions, so the text is not stretched over a wide film (see
 * scriptSize). The style's encoding is -1, so libass finds each line's direction (mpv
 * does the same for every converted track): at 1 it laid Arabic and Hebrew out left to
 * right, their brackets misplaced.
 */
export function plainToAss(text: string, shape?: { width: number; height: number } | null): string {
  const { width: wide, height: tall } = scriptSize(shape)
  const margin = Math.max(30, Math.round(tall * 0.045))
  // The width a line has: the script's, less the side margins and the outline.
  const room = wide - 2 * SIDE_MARGIN - 8
  const events = parsePlain(text)
    .map((c) => ({ c, text: assText(c.lines) }))
    .filter((e) => e.text !== '')
    .map((e) => ({ ...e, text: e.text.split('\\N').map((l) => wrapLine(l, room, FONT_SIZE)).join('\\N') }))
    .map((e) => `Dialogue: 0,${assTime(e.c.startMs)},${assTime(e.c.endMs)},Default,,0,0,0,,${atTop(e.c.settings) && !/\{\\an?\d/.test(e.text) ? '{\\an8}' : ''}${e.text}`)
  return [
    '[Script Info]',
    'ScriptType: v4.00+',
    `PlayResX: ${wide}`,
    `PlayResY: ${tall}`,
    // The layout size, named: libass then lays the text out in the script's own shape.
    // Left out, it takes the pixels' shape from the size the frame is stored at, which the
    // renderer hands it from the video (720 x 480 for a DVD shown as 640 x 480), and drew
    // the text 11.5% too narrow there whatever the script's size (mpv gives a converted
    // track no storage size for the same reason).
    `LayoutResX: ${wide}`,
    `LayoutResY: ${tall}`,
    'WrapStyle: 0',
    'ScaledBorderAndShadow: yes',
    '',
    '[V4+ Styles]',
    'Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding',
    `Style: Default,Liberation Sans,${FONT_SIZE},&H00FFFFFF,&H000000FF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2.6,0.8,2,${SIDE_MARGIN},${SIDE_MARGIN},${margin},-1`,
    '',
    '[Events]',
    'Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text',
    ...events,
    '',
  ].join('\n')
}
