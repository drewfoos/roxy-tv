// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { MediaStream } from '../api/types'

// What the renderer (libass) was handed: it reads ASS only, and says nothing when it is
// given something else. A SubRip track went to it as it was and drew nothing.
// jassub 2: the renderer is in the worker, and its calls are messages answered later.
const { made, live, setTracks, calls, held, api } = vi.hoisted(() => ({
  made: [] as { subContent: string; fonts: Uint8Array[]; timeOffset?: number; defaultFont?: string }[],
  live: [] as { timeOffset: number }[], // the renderers made, as they are now
  held: { fonts: null as Promise<void> | null }, // fonts still on their way to the worker
  setTracks: [] as string[],
  calls: [] as string[],
  api: {
    source: vi.fn(),
    subtitleText: vi.fn(),
    attachmentBytes: vi.fn(async (_source: string, _index: number) => new Uint8Array([1, 2, 3])),
    subtitleFallbackFont: vi.fn(async (_script?: string): Promise<{ family: string; bytes: Uint8Array } | null> => null),
  },
}))
vi.mock('jassub', () => ({
  default: class {
    timeOffset = 0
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
    async destroy() {}
  },
}))

vi.mock('../api/client', () => ({ api, ApiError: class extends Error {} }))

import { createSubtitleRenderer } from './subtitles'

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
const JAPANESE = '1\n00:00:01,000 --> 00:00:02,500\nこんにちは、世界\n'

describe('the subtitle renderer', () => {
  beforeEach(() => {
    vi.spyOn(console, 'warn').mockImplementation(() => {}) // a font that fails is logged
    made.length = 0
    live.length = 0
    setTracks.length = 0
    calls.length = 0
    held.fonts = null
    api.source.mockReset().mockResolvedValue(film)
    api.subtitleText.mockReset()
    api.attachmentBytes.mockClear()
    api.subtitleFallbackFont.mockReset().mockResolvedValue({ family: 'Droid Sans Fallback', bytes: CJK_FONT })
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

  it('does not change the default font of a styled track', async () => {
    api.subtitleText.mockResolvedValue(ASS.replace('Hello there', '東京へようこそ'))
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(4))
    expect(api.subtitleFallbackFont).not.toHaveBeenCalled()
    expect(made[0].defaultFont).toBe('liberation sans')
  })

  it('does not ask for that font for a script without such letters, nor use it when there is none', async () => {
    api.subtitleText.mockResolvedValue(SRT)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(3))
    expect(api.subtitleFallbackFont).not.toHaveBeenCalled()
    expect(made[0].defaultFont).toBe('liberation sans')
    api.subtitleFallbackFont.mockResolvedValue(null) // a server without one
    api.subtitleText.mockResolvedValue(JAPANESE)
    await createSubtitleRenderer(document.createElement('video')).setTrack('src', track(3))
    expect(made[1].fonts).toEqual([])
    expect(made[1].defaultFont).toBe('liberation sans')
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
})
