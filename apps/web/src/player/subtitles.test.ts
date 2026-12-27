// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { MediaStream, StandInTable } from '../api/types'
import { fontNames } from './fontNames'
import { namedFont } from './fontTesting'

// What the renderer (libass) was handed: it reads ASS only, and says nothing when it is
// given something else. A SubRip track went to it as it was and drew nothing.
// jassub 2: the renderer is in the worker, and its calls are messages answered later.
const { made, live, drawn, videos, setTracks, calls, held, api } = vi.hoisted(() => ({
  videos: [] as unknown[], // the videos it was told to go with after its first
  made: [] as { subContent: string; fonts: Uint8Array[]; timeOffset?: number; defaultFont?: string }[],
  live: [] as { timeOffset: number; _lastDemandTime?: { mediaTime: number; width: number; height: number } }[], // the renderers made, as they are now
  drawn: [] as { mediaTime: number; width: number; height: number; at: number }[], // drawn again when told to, and for which time in the film
  held: { fonts: null as Promise<void> | null }, // fonts still on their way to the worker
  setTracks: [] as string[],
  calls: [] as string[],
  api: {
    source: vi.fn(),
    subtitleText: vi.fn(),
    attachmentBytes: vi.fn(async (_source: string, _index: number) => new Uint8Array([1, 2, 3])),
    sourceFonts: vi.fn(async (_source: string): Promise<{ index: number; filename: string; size: number; sha256: string }[]> => []),
    subtitleFallbackFont: vi.fn(async (_script?: string): Promise<{ family: string; bytes: Uint8Array } | null> => null),
    subtitleStandIns: vi.fn(async (): Promise<StandInTable> => ({ standIns: [] })),
    subtitleStandInFont: vi.fn(async (_family: string, _face: string): Promise<Uint8Array> => new Uint8Array()),
  },
}))
vi.mock('jassub', () => ({
  default: class {
    timeOffset = 0
    /** The last picture it drew for (none before the first). */
    _lastDemandTime: { mediaTime: number; width: number; height: number } | undefined
    constructor(o: { subContent: string; fonts: Uint8Array[]; timeOffset?: number; defaultFont?: string }) {
      made.push({ subContent: o.subContent, fonts: o.fonts, timeOffset: o.timeOffset, defaultFont: o.defaultFont })
      this.timeOffset = o.timeOffset ?? 0
      live.push(this)
    }
    renderer = {
      setTrack: async (text: string) => {
        calls.push('setTrack')
        setTracks.push(text)
      },
      setDefaultFont: async (name: string) => {
        calls.push(`setDefaultFont:${name}`)
      },
      addFonts: async (fonts: Uint8Array[]) => {
        calls.push(`addFonts:${fonts.length}`)
        if (held.fonts) await held.fonts
        return true
      },
      freeTrack: async () => {
        calls.push('freeTrack')
      },
    }
    async resize() {}
    async setVideo(video: unknown) {
      videos.push(video)
    }
    async manualRender(at: { mediaTime: number; width: number; height: number }, repaint = false) {
      this._lastDemandTime = at
      if (repaint) drawn.push({ ...at, at: at.mediaTime + this.timeOffset })
    }
    async destroy() {}
  },
}))

vi.mock('../api/client', () => ({ api, ApiError: class extends Error {} }))

import { createSubtitleRenderer, FontShelf, fontShelf, forgetFontNames, shelfBudget } from './subtitles'

const SRT = '1\n00:00:01,000 --> 00:00:02,500\nHello there\n'
const ASS = '[Script Info]\nScriptType: v4.00+\n\n[Events]\nDialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,Hello there\n'
const film = {
  id: 'src',
  attachments: [{ index: 9, filename: 'Sign.ttf', mime: 'font/ttf' }],
  streams: [
    { index: 0, type: 'video', codec: 'hevc', width: 3840, height: 1604 },
    { index: 3, type: 'subtitle', codec: 'subrip', isTextFormat: true },
    { index: 4, type: 'subtitle', codec: 'ass', isTextFormat: true },
  ],
}
const track = (index: number) => film.streams.find((s) => s.index === index) as MediaStream
const CJK_FONT = new Uint8Array([7, 7, 7])

// The server's stand-ins, as the image has them, and their faces made up with the names they have.
const STAND_INS: StandInTable = {
  generic: 'Liberation Sans',
  standIns: [
    { family: 'Liberation Sans', for: ['arial', 'helvetica', 'sans-serif', 'trebuchet ms'], faces: ['regular', 'bold', 'italic', 'boldItalic'] },
    { family: 'Liberation Serif', for: ['times new roman', 'georgia', 'cambria'], faces: ['regular', 'bold', 'italic', 'boldItalic'] },
    { family: 'Tahoma', for: ['tahoma'], faces: ['regular', 'bold'] },
  ],
}
const FACE_NAMES: Record<string, string> = { regular: '', bold: ' Bold', italic: ' Italic', boldItalic: ' Bold Italic' }
const standInFont = (family: string, face: string) => namedFont(family, family + FACE_NAMES[face])
// A styled script, its styles in the fonts named, its lines as given.
const styled = (fonts: [string, string, number?][], ...lines: [string, string][]) =>
  '[Script Info]\nScriptType: v4.00+\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n' +
  fonts.map(([name, font, bold]) => `Style: ${name},${font},48,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,${bold ?? 0},0,0,0,100,100,0,0,1,2,0,2,10,10,10,1\n`).join('') +
  '\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n' +
  lines.map(([style, text]) => `Dialogue: 0,0:00:01.00,0:00:02.00,${style},,0,0,0,,${text}\n`).join('')
// The file carries one font, this one.
const carries = (font: Uint8Array<ArrayBuffer>) => {
  api.sourceFonts.mockResolvedValue([{ index: 9, filename: 'Carried.ttf', size: font.length, sha256: 'carried-' + font.length }])
  api.attachmentBytes.mockResolvedValue(font)
}
const JAPANESE = '1\n00:00:01,000 --> 00:00:02,500\nこんにちは、世界\n'

describe('the subtitle renderer', () => {
  beforeEach(() => {
    vi.spyOn(console, 'warn').mockImplementation(() => {}) // a font that fails is logged
    made.length = 0
    live.length = 0
    drawn.length = 0
    videos.length = 0
    setTracks.length = 0
    calls.length = 0
    held.fonts = null
    api.source.mockReset().mockResolvedValue(film)
    api.subtitleText.mockReset()
    api.attachmentBytes.mockReset().mockImplementation(async () => new Uint8Array([1, 2, 3]))
    // The file's one font, named by its content (a hash of its own per file, unless a test says otherwise).
    api.sourceFonts.mockReset().mockImplementation(async (source: string) => [{ index: 9, filename: 'Sign.ttf', size: 3, sha256: 'sha-of-' + source }])
    api.subtitleFallbackFont.mockReset().mockResolvedValue({ family: 'Droid Sans Fallback', bytes: CJK_FONT })
    api.subtitleStandIns.mockReset().mockResolvedValue(STAND_INS)
    api.subtitleStandInFont.mockReset().mockImplementation(async (family: string, face: string) => standInFont(family, face))
    fontShelf.clear()
    forgetFontNames()
  })

  it('is handed a SubRip track as ASS, in the proportions of the picture', async () => {
    api.subtitleText.mockResolvedValue(SRT)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(3))
    expect(made).toHaveLength(1)
    expect(made[0].subContent).toMatch(/^\[Script Info\]/)
    expect(made[0].subContent).toContain('PlayResY: 802')
    expect(made[0].subContent).toContain('Dialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,Hello there')
    // The file's fonts are for its styled tracks: a plain one does not fetch them.
    expect(api.attachmentBytes).not.toHaveBeenCalled()
    expect(made[0].fonts).toEqual([])
  })

  // A DVD's 720 x 480 is shown 4:3 (pixels not square: 31 files): the script took the
  // stored shape, and the text came out a stretched eighth wider than it is tall.
  it('takes the picture as it is shown, not as it is stored', async () => {
    api.source.mockResolvedValue({ ...film, streams: [{ index: 0, type: 'video', codec: 'mpeg2video', width: 720, height: 480, displayWidth: 640, displayHeight: 480 }, ...film.streams.slice(1)] })
    api.subtitleText.mockResolvedValue(SRT)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(3))
    expect(made[0].subContent).toContain('PlayResX: 1440\nPlayResY: 1080\n')
  })

  it('is handed an ASS track as it is, with the file fonts', async () => {
    api.subtitleText.mockResolvedValue(ASS)
    const failed = vi.fn()
    await createSubtitleRenderer(document.createElement('video'), failed).setTrack('src', track(4))
    expect(made[0].subContent).toBe(ASS)
    expect(api.attachmentBytes).toHaveBeenCalledWith('src', 9)
    expect(made[0].fonts).toHaveLength(1)
    expect(failed).not.toHaveBeenCalled()
  })

  it('a track said to be plain that is ASS after all gets the fonts too', async () => {
    api.subtitleText.mockResolvedValue(ASS)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(3))
    expect(made[0].subContent).toBe(ASS)
    expect(api.attachmentBytes).toHaveBeenCalledWith('src', 9)
  })

  it('a plain track after a styled one is converted too, and reports no missing font', async () => {
    const failed = vi.fn()
    const subs = createSubtitleRenderer(document.createElement('video'), failed)
    api.attachmentBytes.mockRejectedValueOnce(new Error('gone')).mockRejectedValueOnce(new Error('gone'))
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    expect(failed).toHaveBeenCalledTimes(1) // the styled track's font did not load
    api.subtitleText.mockResolvedValue(SRT)
    await subs.setTrack('src', track(3))
    await vi.waitFor(() => expect(setTracks).toHaveLength(1))
    expect(setTracks[0]).toMatch(/^\[Script Info\]/)
    expect(failed).toHaveBeenCalledTimes(1)
  })

  it('on a renderer already made, gives the worker the new fonts before the track that needs them', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue(SRT)
    await subs.setTrack('src', track(3)) // made, with no font: a plain track wants none
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    await vi.waitFor(() => expect(calls).toEqual(['addFonts:1', 'setTrack']))
  })

  // jassub 2's freeTrack takes the track out of libass and draws nothing after it, so the
  // last line drawn stayed on screen (seen in Chrome: C turned the subtitles "off").
  it('turned off, is handed a script with no lines, which wipes what was drawn', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    await subs.setTrack('src', null)
    await vi.waitFor(() => expect(setTracks).toHaveLength(1))
    expect(setTracks[0]).toMatch(/^\[Script Info\]/)
    expect(setTracks[0]).toContain('[Events]')
    expect(setTracks[0]).not.toContain('Dialogue:')
    expect(calls).not.toContain('freeTrack')
  })

  it('turned off while the fonts of the track before it go to the worker, stays off', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue(SRT)
    await subs.setTrack('src', track(3)) // made, with no font
    let letGo = () => {}
    held.fonts = new Promise<void>((r) => (letGo = r))
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4)) // its font is on its way
    await subs.setTrack('src', null)
    letGo()
    await vi.waitFor(() => expect(calls).toContain('addFonts:1'))
    await new Promise((r) => setTimeout(r, 10))
    expect(setTracks.at(-1)).not.toContain('Dialogue:')
    expect(setTracks).toHaveLength(1)
  })

  // The episodes of a season carry the same fonts (megabytes of them: 4.6 MB in the middle
  // file of the library, 79 MB at most), and each episode's renderer fetched them all
  // again, by the file and its place in it. The server names a file's fonts by their
  // content: a font the page holds is not fetched again, whichever file carries it.
  it('fetches a font once for every file that carries it', async () => {
    api.sourceFonts.mockImplementation(async (source: string) => [
      { index: source === 'ep1' ? 9 : 4, filename: 'Sign.ttf', size: 3, sha256: 'same-font' },
      { index: 10, filename: 'Only.ttf', size: 3, sha256: 'only-in-' + source },
    ])
    api.attachmentBytes.mockImplementation(async (source: string, index: number) => new TextEncoder().encode(`${source}/${index}`))
    api.subtitleText.mockResolvedValue(ASS)
    await createSubtitleRenderer(document.createElement('video')).setTrack('ep1', track(4))
    expect(api.attachmentBytes.mock.calls).toEqual([['ep1', 9], ['ep1', 10]])
    // The next episode, a renderer of its own: the font both carry is at hand.
    api.attachmentBytes.mockClear()
    const failed = vi.fn()
    await createSubtitleRenderer(document.createElement('video'), failed).setTrack('ep2', track(4))
    expect(api.attachmentBytes.mock.calls).toEqual([['ep2', 10]])
    expect(made).toHaveLength(2)
    expect(made[1].fonts.map((f) => new TextDecoder().decode(f))).toEqual(['ep1/9', 'ep2/10'])
    expect(failed).not.toHaveBeenCalled()
  })

  it('hands a renderer each font once, and asks for the same font once when two tracks want it at a time', async () => {
    api.sourceFonts.mockResolvedValue([
      { index: 9, filename: 'A.ttf', size: 3, sha256: 'aa' },
      { index: 10, filename: 'A copy.ttf', size: 3, sha256: 'aa' }, // the same font twice in one file
    ])
    let give = (_: Uint8Array<ArrayBuffer>) => {}
    api.attachmentBytes.mockImplementation(() => new Promise<Uint8Array<ArrayBuffer>>((r) => (give = r)))
    api.subtitleText.mockResolvedValue(ASS)
    const one = createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    const two = createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    await vi.waitFor(() => expect(api.attachmentBytes).toHaveBeenCalled())
    give(new Uint8Array([5]))
    await Promise.all([one, two])
    expect(api.attachmentBytes).toHaveBeenCalledTimes(1)
    expect(made.map((m) => m.fonts.length)).toEqual([1, 1])
  })

  // The server could not name the fonts (the call failed): they are fetched as before, by
  // the file's own list of what it attaches.
  it('fetches the fonts the file lists when the server does not name them', async () => {
    api.sourceFonts.mockRejectedValue(new Error('no answer'))
    api.subtitleText.mockResolvedValue(ASS)
    const subs = createSubtitleRenderer(document.createElement('video'))
    await subs.setTrack('src', track(4))
    expect(api.attachmentBytes.mock.calls).toEqual([['src', 9]])
    expect(made[0].fonts).toHaveLength(1)
    // And not again for the next track of the same file.
    await subs.setTrack('src', track(4))
    await vi.waitFor(() => expect(setTracks).toHaveLength(1))
    expect(api.attachmentBytes).toHaveBeenCalledTimes(1)
  })

  it('keeps fonts within its budget, the longest unused let go first', () => {
    const shelf = new FontShelf(10)
    const font = (n: number) => new Uint8Array(n)
    shelf.put('a', font(4))
    shelf.put('b', font(4))
    expect(shelf.get('a')).toBeDefined() // used: b is now the longest unused
    shelf.put('c', font(4))
    expect(shelf.get('b')).toBeUndefined()
    expect(shelf.get('a')).toBeDefined()
    expect(shelf.get('c')).toBeDefined()
    // One larger than the whole budget is not kept (and pushes nothing out).
    shelf.put('huge', font(11))
    expect(shelf.get('huge')).toBeUndefined()
    expect(shelf.get('a')).toBeDefined()
    expect(shelf.bytes).toBe(8)
    // The budget: room for the library's largest set of fonts, less where memory is short.
    expect(shelfBudget(undefined)).toBe(128 << 20)
    expect(shelfBudget(8)).toBe(128 << 20)
    expect(shelfBudget(4)).toBe(64 << 20)
    expect(shelfBudget(2)).toBe(32 << 20)
  })

  // A Japanese line was drawn as boxes: the renderer's own font has no such letters. A
  // script that has them gets the server's font for them, as the family libass falls
  // back to, asked for once.
  it('is handed the font for Chinese, Japanese and Korean for a script that has such letters', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue(JAPANESE)
    await subs.setTrack('src', track(3))
    expect(made[0].fonts).toEqual([CJK_FONT])
    expect(made[0].defaultFont).toBe('droid sans fallback')
    // Another such track: the font is in the renderer already.
    await subs.setTrack('src', track(3))
    await vi.waitFor(() => expect(setTracks).toHaveLength(1))
    // A track without such letters: the default goes back.
    api.subtitleText.mockResolvedValue(SRT)
    await subs.setTrack('src', track(3))
    await vi.waitFor(() => expect(calls).toEqual(['setTrack', 'setDefaultFont:liberation sans', 'setTrack']))
    expect(api.subtitleFallbackFont).toHaveBeenCalledTimes(1)
    expect(api.subtitleFallbackFont).toHaveBeenCalledWith('cjk')
  })

  // Arabic and Thai were boxes too: the font the server had for the web was for Chinese,
  // Japanese and Korean only. It is asked for by the script the track is written in.
  it('is handed a fallback font for Arabic and Thai, asked for by the script', async () => {
    const ARABIC_FONT = new Uint8Array([8])
    const THAI_FONT = new Uint8Array([9])
    api.subtitleFallbackFont.mockImplementation(async (script?: string) =>
      script === 'arab' ? { family: 'Noto Sans Arabic', bytes: ARABIC_FONT } : script === 'thai' ? { family: 'Noto Sans Thai', bytes: THAI_FONT } : { family: 'Droid Sans Fallback', bytes: CJK_FONT },
    )
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue('1\n00:00:01,000 --> 00:00:02,500\nهل أنت بخير؟ (نعم) OK\n')
    await subs.setTrack('src', track(3))
    expect(api.subtitleFallbackFont).toHaveBeenLastCalledWith('arab')
    expect(made[0].fonts).toEqual([ARABIC_FONT])
    expect(made[0].defaultFont).toBe('noto sans arabic')
    api.subtitleText.mockResolvedValue('1\n00:00:01,000 --> 00:00:02,500\nสวัสดีครับ\n')
    await subs.setTrack('src', track(3))
    expect(api.subtitleFallbackFont).toHaveBeenLastCalledWith('thai')
    await vi.waitFor(() => expect(calls).toEqual(['addFonts:1', 'setDefaultFont:noto sans thai', 'setTrack']))
    api.subtitleText.mockResolvedValue(JAPANESE)
    await subs.setTrack('src', track(3))
    expect(api.subtitleFallbackFont).toHaveBeenLastCalledWith('cjk')
    await vi.waitFor(() => expect(calls.slice(3)).toEqual(['addFonts:1', 'setDefaultFont:droid sans fallback', 'setTrack']))
    // Back to Arabic: its font is in the renderer already, asked for once.
    api.subtitleText.mockResolvedValue('1\n00:00:01,000 --> 00:00:02,500\nمرحبا\n')
    await subs.setTrack('src', track(3))
    await vi.waitFor(() => expect(calls.slice(6)).toEqual(['setDefaultFont:noto sans arabic', 'setTrack']))
    expect(api.subtitleFallbackFont).toHaveBeenCalledTimes(3)
  })

  it('a track mostly in one such script asks for that one; a font that comes back under a family it has is not handed twice', async () => {
    // A server from before the fonts by script answers every one with its one font.
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue('1\n00:00:01,000 --> 00:00:02,500\n東京 สวัสดีครับ ขอบคุณมากครับ\n')
    await subs.setTrack('src', track(3))
    expect(api.subtitleFallbackFont).toHaveBeenLastCalledWith('thai')
    expect(made[0].fonts).toEqual([CJK_FONT])
    api.subtitleText.mockResolvedValue(JAPANESE)
    await subs.setTrack('src', track(3))
    await vi.waitFor(() => expect(calls).toEqual(['setTrack']))
  })

  // A styled track keeps Liberation Sans as its default: a style naming a font that is not
  // there falls to the default family whole, and the script fonts have no Latin letters.
  it('keeps Liberation Sans as the default of a styled track', async () => {
    api.subtitleText.mockResolvedValue(ASS.replace('Hello there', '東京へようこそ'))
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(made[0].defaultFont).toBe('liberation sans')
    expect(made[0].subContent).toBe(ASS.replace('Hello there', '東京へようこそ'))
  })

  // S4 (2026-12-20): a font the file does not carry fell to Liberation Sans whole: Times New
  // Roman a sans 9% wider, Tahoma 8% wider, a bold face a synthetic bold. It is stood in for
  // by the server's font of the same widths, as the app does, its name changed in the script.
  it('stands in the server\'s font of the same widths for one the file does not carry', async () => {
    carries(namedFont('Carried Sign'))
    const script = styled([['Default', 'Times New Roman'], ['Sign', 'Carried Sign'], ['Russian', 'Tahoma', -1]], ['Default', 'Hello'], ['Sign', 'x'], ['Russian', 'Привет'])
    api.subtitleText.mockResolvedValue(script)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(made[0].subContent).toBe(script.replace('Default,Times New Roman,', 'Default,Liberation Serif,'))
    // The faces its lines may use (a style is bold: the bold ones too), the file's own font kept.
    expect(api.subtitleStandInFont.mock.calls.sort()).toEqual([['Liberation Serif', 'bold'], ['Liberation Serif', 'regular'], ['Tahoma', 'bold'], ['Tahoma', 'regular']])
    expect(made[0].fonts).toHaveLength(5)
    expect(made[0].defaultFont).toBe('liberation sans')
  })

  it('stands in a face named with its family ("Arial Bold") by that face, and the generic font for a family it does not know', async () => {
    carries(namedFont('Carried Sign'))
    const script = styled([['Default', 'Arial Bold'], ['Sign', 'FOT-Rodin Pro B']], ['Default', '{\\fnArial Bold Italic}Hello'], ['Sign', 'x'])
    api.subtitleText.mockResolvedValue(script)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(made[0].subContent).toContain('Style: Default,Liberation Sans Bold,')
    expect(made[0].subContent).toContain('Style: Sign,Liberation Sans,')
    expect(made[0].subContent).toContain('{\\fnLiberation Sans Bold Italic}Hello')
    expect(api.subtitleStandInFont.mock.calls.sort()).toEqual([['Liberation Sans', 'bold'], ['Liberation Sans', 'boldItalic'], ['Liberation Sans', 'regular']])
  })

  it('hands a renderer each stand-in once, and does not stand in for a font a file it had carried', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    carries(namedFont('Arial'))
    api.subtitleText.mockResolvedValue(styled([['Default', 'Arial'], ['Sign', 'Georgia']], ['Default', 'x']))
    await subs.setTrack('src', track(4))
    expect(made[0].subContent).toContain('Style: Default,Arial,') // the file's own Arial
    expect(made[0].subContent).toContain('Style: Sign,Liberation Serif,')
    // The next file carries no font: its Arial is the one the renderer has (libass has it still), Georgia's stand-in is handed already.
    api.sourceFonts.mockResolvedValue([])
    api.subtitleText.mockResolvedValue(styled([['Default', 'Arial'], ['Sign', 'Georgia']], ['Default', 'y']))
    await subs.setTrack('ep2', track(4))
    await vi.waitFor(() => expect(setTracks).toHaveLength(1))
    expect(setTracks[0]).toContain('Style: Default,Arial,')
    expect(setTracks[0]).toContain('Style: Sign,Liberation Serif,')
    expect(calls).toEqual(['setTrack'])
    expect(api.subtitleStandInFont).toHaveBeenCalledTimes(1)
  })

  // S5 (2026-12-20): the web lost the letters a styled track's fonts lack (Thai, Arabic,
  // Chinese: 175 tracks, Crunchyroll's in Trebuchet MS). The server's font for each script
  // the track has is handed as one more face of Liberation Sans, after Liberation Sans
  // itself: libass, looking in the default family for a letter, takes Liberation Sans's
  // where it has it (Latin, symbols) and the script's font for the rest.
  it('hands a styled track the server\'s font for each script it has, as a face of Liberation Sans after Liberation Sans', async () => {
    const THAI = namedFont('Noto Sans Thai UI')
    const ARABIC = namedFont('Noto Sans Arabic UI')
    api.subtitleFallbackFont.mockImplementation(async (script?: string) =>
      script === 'thai' ? { family: 'Noto Sans Thai UI', bytes: THAI } : script === 'arab' ? { family: 'Noto Sans Arabic UI', bytes: ARABIC } : null,
    )
    carries(namedFont('Carried Sign'))
    const subs = createSubtitleRenderer(document.createElement('video'))
    api.subtitleText.mockResolvedValue(styled([['Default', 'Carried Sign']], ['Default', 'สวัสดีครับ ครับ'], ['Default', 'مرحبا']))
    await subs.setTrack('src', track(4))
    expect(made[0].defaultFont).toBe('liberation sans')
    const names = made[0].fonts.map((f) => fontNames(f))
    // The file's font, Liberation Sans (no style asked for it: fetched for this), then the scripts' fonts, most letters first.
    expect(names).toEqual([['carried sign'], ['liberation sans'], ['noto sans thai ui', 'liberation sans'], ['noto sans arabic ui', 'liberation sans']])
    expect(api.subtitleStandInFont.mock.calls).toEqual([['Liberation Sans', 'regular']])
    // The next track of the renderer: all of them are in it already.
    api.subtitleText.mockResolvedValue(styled([['Default', 'Trebuchet MS']], ['Default', 'ขอบคุณ']))
    await subs.setTrack('src', track(4))
    await vi.waitFor(() => expect(setTracks).toHaveLength(1))
    expect(calls).toEqual(['setTrack'])
    expect(setTracks[0]).toContain('Style: Default,Liberation Sans,')
  })

  it('hands them also when the track\'s fonts cannot all be told, but not without Liberation Sans to put first', async () => {
    const THAI = namedFont('Noto Sans Thai UI')
    api.subtitleFallbackFont.mockResolvedValue({ family: 'Noto Sans Thai UI', bytes: THAI })
    api.subtitleText.mockResolvedValue(ASS.replace('Hello there', 'สวัสดีครับ')) // its file's font cannot be read
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(made[0].fonts.map((f) => fontNames(f))).toEqual([null, ['liberation sans'], ['noto sans thai ui', 'liberation sans']])
    expect(made[0].subContent).toBe(ASS.replace('Hello there', 'สวัสดีครับ'))
    // A server with no stand-ins (or none listed): the script's font would come before any
    // Liberation Sans for the letters both have, so it is not handed.
    api.subtitleStandIns.mockResolvedValue({ standIns: [] })
    forgetFontNames()
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(made[1].fonts).toHaveLength(1)
    expect(made[1].defaultFont).toBe('liberation sans')
    // A script's font that cannot be made a face of Liberation Sans is not handed either.
    api.subtitleStandIns.mockResolvedValue(STAND_INS)
    api.subtitleFallbackFont.mockResolvedValue({ family: 'Unreadable', bytes: new Uint8Array([9]) })
    forgetFontNames()
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(made[2].fonts.map((f) => fontNames(f))).toEqual([null, ['liberation sans']])
  })

  it('starts its clock where the stream starts in the file', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    subs.setOffset(312.5)
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    expect(made[0].timeOffset).toBe(312.5)
  })

  // A delay the viewer sets (a sidecar made for another cut): the lines come that much
  // later (or earlier), on whatever stream plays. libass is asked for the time less it.
  it('moves its clock by the viewer\'s delay, on top of where the stream starts', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    subs.setDelay(1.5)
    subs.setOffset(312.5)
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    expect(made[0].timeOffset).toBe(311)
    subs.setDelay(-2)
    subs.setOffset(0)
    expect(live[0].timeOffset).toBe(2)
  })

  // It draws when the video shows a picture; until the next one there is none to draw for.
  it('takes the last line off when its picture goes, wherever the next stream starts', async () => {
    const subs = createSubtitleRenderer(document.createElement('video'))
    subs.clear() // (nothing yet: nothing to take off)
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    subs.clear()
    expect(drawn).toEqual([])
    live[0]._lastDemandTime = { mediaTime: 20, width: 1920, height: 1080 }
    subs.setOffset(36_000)
    subs.clear()
    expect(drawn).toMatchObject([{ width: 1920, height: 1080 }])
    expect(drawn[0].at).toBeLessThan(0)
  })

  // Another quality: another video goes on with the film (changeOver.ts). What it drew last
  // was for the old one's clock; a window resized while paused draws that again.
  it('goes with another video, its lines timed by where that one begins', async () => {
    const first = document.createElement('video'), second = document.createElement('video')
    const subs = createSubtitleRenderer(first)
    subs.setVideo(second, 100) // (before there is a renderer: it is made for the one there is by then)
    subs.setVideo(first, 0)
    expect(videos).toEqual([])
    api.subtitleText.mockResolvedValue(ASS)
    await subs.setTrack('src', track(4))
    live[0]._lastDemandTime = { mediaTime: 220, width: 1920, height: 1080 }
    Object.defineProperties(second, { currentTime: { value: 1.5 }, videoWidth: { value: 1280 }, videoHeight: { value: 720 } })
    subs.setVideo(second, 220)
    expect(videos).toEqual([second])
    expect(live[0].timeOffset).toBe(220)
    expect(drawn.at(-1)).toMatchObject({ at: 221.5, width: 1280, height: 720 })
  })
})
