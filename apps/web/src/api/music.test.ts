import { describe, expect, it } from 'vitest'
import { boundedLyrics, clock, codecName, isHiRes, longDuration, MAX_LYRIC_CHARS, MAX_LYRIC_LINES, music, qualityLabel, qualityMark } from './music'

const file = (over: Partial<Parameters<typeof qualityLabel>[0]>) => ({ codec: 'mp3', container: 'mp3', lossless: false, ...over })

describe('names that come from the library, used as addresses and as keys', () => {
  it('gives a picture an address only for a name of letters and digits', () => {
    expect(music.artUrl('0123456789abcdef0123456789abcdef01234567')).toBe('/v1/music/art/0123456789abcdef0123456789abcdef01234567')
    expect(music.artUrl('abc', 320)).toBe('/v1/music/art/abc?w=320')
    expect(music.artUrl(undefined)).toBeNull()
    // Put into a style as it is, a name with a bracket and a comma would be two pictures, one of them anywhere.
    for (const bad of ['x), url(https://host/p', '../../v1/music/scan', 'a b', 'a"b', "a'b", 'a?w=1', 'a#b', 'a/b', '', 'x'.repeat(200)]) expect(music.artUrl(bad)).toBeNull()
  })

  it('looks a codec up among the ones it knows, not among what every object has', () => {
    for (const odd of ['__proto__', 'constructor', 'toString', 'hasOwnProperty']) {
      expect(codecName({ codec: odd, container: 'x' })).toBe(odd.toUpperCase())
      expect(typeof qualityLabel(file({ codec: odd }))).toBe('string')
    }
    expect(codecName({ codec: 'flac', container: 'flac' })).toBe('FLAC')
  })
})

describe('how a song is encoded, in words', () => {
  it('names a lossless file by its resolution', () => {
    expect(qualityLabel(file({ codec: 'flac', container: 'flac', lossless: true, bitDepth: 24, sampleRate: 96000 }))).toBe('FLAC · 24-bit / 96 kHz')
    expect(qualityLabel(file({ codec: 'flac', container: 'flac', lossless: true, bitDepth: 16, sampleRate: 44100 }))).toBe('FLAC · 16-bit / 44.1 kHz')
    expect(qualityLabel(file({ codec: 'flac', container: 'flac', lossless: true }))).toBe('FLAC')
    expect(qualityLabel(file({ codec: 'pcm_s16le', container: 'wav', lossless: true, bitDepth: 16, sampleRate: 48000 }))).toBe('WAV · 16-bit / 48 kHz')
  })
  it('names the rest by its bitrate', () => {
    expect(qualityLabel(file({ bitrate: 320000 }))).toBe('MP3 · 320 kbps')
    expect(qualityLabel(file({ bitrate: 281457 }))).toBe('MP3 · 281 kbps')
    expect(qualityLabel(file({ codec: 'aac', container: 'm4a' }))).toBe('AAC')
    expect(codecName({ codec: 'somethingnew', container: 'x' })).toBe('SOMETHINGNEW')
  })
  it('marks what is better than a CD', () => {
    expect(isHiRes({ lossless: true, bitDepth: 24, sampleRate: 44100 })).toBe(true)
    expect(isHiRes({ lossless: true, bitDepth: 16, sampleRate: 96000 })).toBe(true)
    expect(isHiRes({ lossless: true, bitDepth: 16, sampleRate: 48000 })).toBe(false)
    expect(isHiRes({ lossless: false, bitDepth: 24, sampleRate: 96000 })).toBe(false) // a lossy file is never hi-res
    expect(qualityMark({ lossless: true, bitDepth: 24, sampleRate: 96000 })).toBe('Hi-Res')
    expect(qualityMark({ lossless: true, bitDepth: 16, sampleRate: 44100 })).toBe('Lossless')
    expect(qualityMark({ lossless: false })).toBe('')
  })
})

describe('times', () => {
  it('reads as a clock', () => {
    expect(clock(0)).toBe('0:00')
    expect(clock(187000)).toBe('3:07')
    expect(clock(3765000)).toBe('1:02:45')
    expect(clock(-5)).toBe('0:00')
  })
  it('reads as a length', () => {
    expect(longDuration(20000)).toBe('1 min')
    expect(longDuration(42 * 60000)).toBe('42 min')
    expect(longDuration(72 * 60000)).toBe('1 hr 12 min')
    expect(longDuration(120 * 60000)).toBe('2 hr')
  })
})

describe('addresses', () => {
  it("builds a cover's, with its size when one is asked for", () => {
    expect(music.artUrl('abc', 320)).toBe('/v1/music/art/abc?w=320')
    expect(music.artUrl('abc')).toBe('/v1/music/art/abc')
    expect(music.artUrl(undefined, 320)).toBeNull()
    expect(music.artUrl('', 320)).toBeNull()
  })
  it("builds a song's", () => {
    expect(music.streamUrl('a b')).toBe('/v1/music/tracks/a%20b/stream')
  })
})

describe('lyrics as long as a page can draw', () => {
  const lyrics = (n: number, text = 'la') => ({ source: 'lrc', synced: true, lines: Array.from({ length: n }, (_, i) => ({ ms: i * 1000, text })) })

  it('leaves a song\'s lyrics as they are', () => {
    const l = lyrics(80)
    const out = boundedLyrics(l)
    expect(out.lines).toEqual(l.lines)
    expect(out.cut).toBeUndefined()
    expect(out.source).toBe('lrc')
  })

  it('stops at the most lines drawn and says that it did', () => {
    const out = boundedLyrics(lyrics(MAX_LYRIC_LINES + 500))
    expect(out.lines).toHaveLength(MAX_LYRIC_LINES)
    expect(out.cut).toBe(true)
    expect(boundedLyrics(lyrics(MAX_LYRIC_LINES)).cut).toBeUndefined()
  })

  it('stops at the most text drawn, on a whole line', () => {
    const line = 'x'.repeat(1000)
    const out = boundedLyrics(lyrics(1000, line))
    expect(out.lines.length).toBe(Math.floor(MAX_LYRIC_CHARS / 1000))
    expect(out.lines.every((l) => l.text === line)).toBe(true)
    expect(out.cut).toBe(true)
  })

  it('reads an answer that is not lyrics as none, without failing', () => {
    expect(boundedLyrics({ source: 'x', synced: false } as never).lines).toEqual([])
    expect(boundedLyrics({ source: 'x', synced: false, lines: 'no' } as never).lines).toEqual([])
    const odd = boundedLyrics({ source: 'x', synced: true, lines: [{ ms: 'soon', text: 7 }, null, { ms: 5, text: 'ok' }] } as never)
    expect(odd.lines).toEqual([{ ms: 0, text: '' }, { ms: 0, text: '' }, { ms: 5, text: 'ok' }])
  })
})
