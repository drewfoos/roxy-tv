import { describe, expect, it } from 'vitest'
import { assText, isAss, parsePlain, plainToAss, wrapLine } from './plainSubs'

const SRT = `1
00:26:15,115 --> 00:26:18,243
Typhoon Devil.

2
00:26:21,538 --> 00:26:26,084
The contract is that once
I get my hands on Chainsaw's heart,

3
01:02:03,004 --> 01:02:04,500
<i>[door creaks]</i>
`

const events = (script: string) => script.split('\n').filter((l) => l.startsWith('Dialogue:'))

describe('plain-text subtitles as ASS', () => {
  it('writes each SubRip cue as an ASS line, at its times', () => {
    expect(events(plainToAss(SRT))).toEqual([
      'Dialogue: 0,0:26:15.12,0:26:18.24,Default,,0,0,0,,Typhoon Devil.',
      "Dialogue: 0,0:26:21.54,0:26:26.08,Default,,0,0,0,,The contract is that once\\NI get my hands on Chainsaw's heart,",
      'Dialogue: 0,1:02:03.00,1:02:04.50,Default,,0,0,0,,{\\i1}[door creaks]{\\i0}',
    ])
  })

  it('is a script libass reads: the three sections, one style', () => {
    const script = plainToAss(SRT)
    expect(isAss(script)).toBe(true)
    expect(script).toMatch(/^\[Script Info\]\n/)
    expect(script).toContain('\n[V4+ Styles]\n')
    expect(script).toContain('\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n')
    expect(script.split('\n').filter((l) => l.startsWith('Style:'))).toHaveLength(1)
  })

  it('takes the proportions of the picture, so text is not stretched over a wide film', () => {
    expect(plainToAss(SRT, { width: 3840, height: 1604 })).toContain('PlayResX: 1920\nPlayResY: 802\n')
    expect(plainToAss(SRT)).toContain('PlayResX: 1920\nPlayResY: 1080\n')
    expect(plainToAss(SRT, { width: 0, height: 0 })).toContain('PlayResY: 1080\n')
  })

  // libass takes a picture's pixel shape from the size the frame is STORED at (which the
  // renderer hands it from the video: 720 x 480 for a DVD shown as 640 x 480) unless the
  // script names its layout size. Without it, text on such a picture was drawn with the
  // pixels' shape: 11.5% too narrow on a DVD with 8:9 pixels (three Yu-Gi-Oh! sources),
  // whatever the script's own size said. mpv gives a converted track no storage size either.
  it('names its layout as the picture shown, so the stored pixels\' shape does not squeeze the text', () => {
    const dvd = plainToAss(SRT, { width: 640, height: 480 })
    expect(dvd).toContain('PlayResX: 1440\nPlayResY: 1080\nLayoutResX: 1440\nLayoutResY: 1080\n')
    const wide = plainToAss(SRT, { width: 3840, height: 1604 })
    expect(wide).toContain('PlayResX: 1920\nPlayResY: 802\nLayoutResX: 1920\nLayoutResY: 802\n')
    expect(plainToAss(SRT)).toContain('LayoutResX: 1920\nLayoutResY: 1080\n')
  })

  // The script was 1920 wide whatever the picture, so text was a share of the picture's
  // WIDTH: a 4:3 picture (309 sources: Pokémon, Avatar, Digimon...) pillarboxed in a 16:9
  // box drew it 25% smaller than a 16:9 one in the same box. Sized as the app's mpv sizes
  // it (by the window), a line is as tall on every shape; a film wider than 16:9 keeps
  // the size it had (as wide as a 16:9 picture in the box, so the same text).
  it('draws a line as tall on a 4:3 picture as on a 16:9 one in the same box, and a wide film as before', () => {
    const res = (w: number, h: number) => {
      const script = plainToAss(SRT, { width: w, height: h })
      const x = Number(/PlayResX: (\d+)/.exec(script)![1])
      const y = Number(/PlayResY: (\d+)/.exec(script)![1])
      const size = Number(/^Style: Default,[^,]*,(\d+(?:\.\d+)?),/m.exec(script)![1])
      return { x, y, size }
    }
    // A 16:9 box 1000 high: where each picture lies in it, and how tall its text is there.
    const lineIn = (w: number, h: number) => {
      const { y, size } = res(w, h)
      const boxW = 1000 * 16 / 9
      const shownH = Math.min(1000, (boxW * h) / w)
      return (size * shownH) / y
    }
    expect(lineIn(1440, 1080)).toBeCloseTo(lineIn(1920, 1080), 6)
    expect(lineIn(720, 540)).toBeCloseTo(lineIn(1920, 1080), 6)
    expect(lineIn(3840, 1604)).toBeCloseTo(lineIn(1920, 1080), 1)
    // The script keeps the picture's shape: 4:3 is 1440 x 1080, not stretched.
    expect(res(1440, 1080)).toMatchObject({ x: 1440, y: 1080 })
    expect(res(1920, 1080)).toMatchObject({ x: 1920, y: 1080 })
  })

  // libass lays a line out left to right unless the style asks it to find the direction
  // (Encoding -1, as mpv sets for every converted track): Arabic and Hebrew came out with
  // their words and brackets in the wrong order.
  it('lets libass find each line\'s direction', () => {
    const style = plainToAss(SRT).split('\n').find((l) => l.startsWith('Style:'))!
    expect(style.split(',').at(-1)).toBe('-1')
  })

  it('reads Windows line ends and a byte-order mark', () => {
    const windows = '﻿' + SRT.replace(/\n/g, '\r\n')
    expect(events(plainToAss(windows))).toEqual(events(plainToAss(SRT)))
  })

  it('reads WebVTT: no header, note or style as a line; hours may be left out', () => {
    const vtt = `WEBVTT - made by hand

NOTE this is a comment
over two lines

STYLE
::cue { color: lime }

intro
00:05.000 --> 00:07.500 line:10% align:center
<v Makima>Hello &amp; <c.loud>welcome</c>

01:00:00.000 --> 01:00:01.000
Bottom line
`
    expect(events(plainToAss(vtt))).toEqual(['Dialogue: 0,0:00:05.00,0:00:07.50,Default,,0,0,0,,{\\an8}Hello & welcome', 'Dialogue: 0,1:00:00.00,1:00:01.00,Default,,0,0,0,,Bottom line'])
  })

  it('keeps what a cue is written with, and nothing that would hide text', () => {
    expect(assText(['<b>Bold</b> and <u>under</u> and <s>struck</s>'])).toBe('{\\b1}Bold{\\b0} and {\\u1}under{\\u0} and {\\s1}struck{\\s0}')
    expect(assText(['<font color="#FF8000">orange</font> plain'])).toBe('{\\c&H0080FF&}orange{\\c} plain')
    expect(assText(['<font face="Arial" size="20">sized</font>'])).toBe('sized')
    expect(assText(['<i></i>', '{\\an8}'])).toBe('')
    // ASS tags some .srt files carry are tags; any other brace is text and must show.
    expect(assText(['{\\an8}Sign at the top'])).toBe('{\\an8}Sign at the top')
    expect(assText(['{laughs} really'])).toBe('\\{laughs\\} really')
    expect(assText(['1 < 2 and 3 > 2'])).toBe('1 < 2 and 3 > 2')
    expect(assText(['&lt;not a tag&gt; &#9834; &nbsp;x'])).toBe('<not a tag> ♪  x')
    expect(assText(['  padded  ', '', 'second'])).toBe('padded\\Nsecond')
  })

  it('leaves out cues with no text or no length, and a cue number is not text', () => {
    const odd = `1
00:00:01,000 --> 00:00:02,000

2
00:00:03,000 --> 00:00:03,000
never shown

3
00:00:04,000 --> 00:00:05,000
kept
4
00:00:06,000 --> 00:00:07,000
<font></font>
`
    expect(parsePlain(odd).map((c) => c.lines)).toEqual([['kept'], ['<font></font>']])
    expect(events(plainToAss(odd))).toEqual(['Dialogue: 0,0:00:04.00,0:00:05.00,Default,,0,0,0,,kept'])
  })

  // The browser's libass has no line-breaking library: it breaks a line only at a space,
  // so a long Chinese, Japanese or Thai line (no spaces between words) ran off both edges
  // of the picture as one line, where mpv (the app) wraps it. The script carries the breaks.
  describe('long lines with no spaces between words', () => {
    const text = (script: string) => events(script).map((l) => l.split(',,0,0,0,,')[1])
    const ROOM = 1920 - 200 // the script's width less the margins, at 1920 wide
    const visible = (s: string) => s.replace(/\{\\[^}]*\}/g, '')
    it('breaks a long Japanese line into balanced lines that fit, and never before a closing mark', () => {
      const line = '今日はとても良い天気ですね、一緒に公園へ散歩に行きませんか。それとも家で映画を見ますか。'
      const [got] = text(plainToAss(`1\n00:00:01,000 --> 00:00:04,000\n${line}\n`))
      const parts = got.split('\\N')
      expect(parts.length).toBe(2)
      expect(parts.join('')).toBe(line)
      for (const p of parts) expect([...p].length * 52 * 0.8).toBeLessThanOrEqual(ROOM)
      expect(Math.abs([...parts[0]].length - [...parts[1]].length)).toBeLessThanOrEqual(8)
      for (const p of parts.slice(1)) expect(p).not.toMatch(/^[、。」』）！？]|^\p{Script=Hiragana}/u)
      // A particle stays with its word: "散歩に", "ですか".
      expect(wrapLine('「あなたは本当にそれでいいと思っているのですか？私はそうは思いません。絶対に違います」', ROOM, 52).split('\\N').slice(1).every((p) => !/^\p{Script=Hiragana}/u.test(p))).toBe(true)
    })
    it('breaks a Thai line only between words', () => {
      const line = 'ฉันไม่รู้ว่าเขาจะมาหรือไม่แต่ฉันจะรอเขาที่นี่จนกว่าเขาจะมาถึงบ้านหลังนี้ในตอนเย็นของวันพรุ่งนี้แน่นอนที่สุดเลยนะครับ'
      const parts = wrapLine(line, ROOM, 52).split('\\N')
      expect(parts.length).toBeGreaterThan(1)
      expect(parts.join('')).toBe(line)
      const words = new Set<number>()
      let at = 0
      for (const w of new Intl.Segmenter('th', { granularity: 'word' }).segment(line)) words.add((at += w.segment.length))
      let cut = 0
      for (const p of parts.slice(0, -1)) expect(words.has((cut += p.length))).toBe(true)
    })
    it('leaves a line that fits, and a line with spaces libass can break, as they are', () => {
      expect(wrapLine('こんにちは、世界', ROOM, 52)).toBe('こんにちは、世界')
      const english = 'The contract is that once I get my hands on the heart, the devil is mine and I will never let it go again'
      expect(wrapLine(english, ROOM, 52)).toBe(english)
      expect(text(plainToAss(`1\n00:00:01,000 --> 00:00:04,000\n${english}\n`))[0]).toBe(english)
    })
    it('keeps tags and the cue\'s own lines, and breaks at a space where there is one', () => {
      const line = '{\\i1}東京タワーへ行こう{\\i0} and then we will see what happens 今日はとても良い天気ですね、一緒に公園へ散歩に行きませんか'
      const got = wrapLine(line, ROOM, 52)
      expect(got).toContain('\\N')
      expect(visible(got).replace(/\\N| /g, '')).toBe(visible(line).replace(/ /g, ''))
      expect(got).toContain('{\\i1}東京')
      for (const p of got.split('\\N')) expect(p).not.toMatch(/^ | $/)
      const two = text(plainToAss(`1\n00:00:01,000 --> 00:00:04,000\n短い行\n今日はとても良い天気ですね、一緒に公園へ散歩に行きませんか。それとも家で映画を見ますか。\n`))[0]
      expect(two.startsWith('短い行\\N')).toBe(true)
      expect(two.split('\\N').length).toBe(3)
    })
    it('measures the room of a narrower script (a 4:3 picture is 1440 wide)', () => {
      const line = 'ねえ、今日はとても良い天気ですね、一緒に公園へ散歩に行きませんか'
      expect(text(plainToAss(`1\n00:00:01,000 --> 00:00:04,000\n${line}\n`))[0]).toBe(line)
      expect(text(plainToAss(`1\n00:00:01,000 --> 00:00:04,000\n${line}\n`, { width: 1440, height: 1080 }))[0]).toContain('\\N')
    })
  })

  // ffmpeg (the app's reader, and the server's when it converts) reads a seconds field of
  // one digit; the web dropped the cue.
  it('reads one-digit seconds as ffmpeg does', () => {
    const loose = `1
00:00:1,000 --> 00:00:2,500
One

2
0:01:05.5 --> 0:01:07,25
Two
`
    expect(events(plainToAss(loose))).toEqual(['Dialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,One', 'Dialogue: 0,0:01:05.50,0:01:07.25,Default,,0,0,0,,Two'])
  })

  it('knows ASS when it sees it', () => {
    expect(isAss('[Script Info]\nTitle: x\n')).toBe(true)
    expect(isAss('﻿[Script Info]\r\n')).toBe(true)
    expect(isAss('; comment\n[V4 Styles]\n\n[Events]\nDialogue: ...')).toBe(true)
    expect(isAss(SRT)).toBe(false)
    expect(isAss('WEBVTT\n\n00:01.000 --> 00:02.000\n[Events] were held')).toBe(false)
    expect(isAss('')).toBe(false)
  })
})
