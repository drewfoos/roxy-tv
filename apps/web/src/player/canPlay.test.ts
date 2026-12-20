import { describe, expect, it } from 'vitest'
import { canPlayVideo, NEVER, videoContentType, type Probe } from './canPlay'

// A browser with no HEVC decoder (Chrome without a hardware one, Firefox) was handed the
// HEVC file anyway and the page said "This file cannot be played in this browser". Asked
// first, the file starts as a conversion.
describe('videoContentType', () => {
  it('names HEVC by its bit depth', () => {
    expect(videoContentType({ codec: 'hevc', bitDepth: 10 })).toBe('video/mp4; codecs="hvc1.2.4.L153.B0"')
    expect(videoContentType({ codec: 'hevc', bitDepth: 8 })).toBe('video/mp4; codecs="hvc1.1.6.L153.B0"')
    expect(videoContentType({ codec: 'HEVC' })).toBe('video/mp4; codecs="hvc1.1.6.L153.B0"')
  })
  it('tells 10-bit H.264, which no browser decodes, from the ordinary kind', () => {
    expect(videoContentType({ codec: 'h264', bitDepth: 8 })).toBe('video/mp4; codecs="avc1.640033"')
    expect(videoContentType({ codec: 'h264', bitDepth: 10 })).toBe('video/mp4; codecs="avc1.6E0033"')
  })
  it('names AV1 and VP9', () => {
    expect(videoContentType({ codec: 'av1', bitDepth: 10 })).toBe('video/mp4; codecs="av01.0.13M.10"')
    expect(videoContentType({ codec: 'vp9' })).toBe('video/mp4; codecs="vp09.00.51.08"')
  })
  // Chroma that is not 4:2:0 is a profile of its own, which many decoders do not have:
  // asked about as 4:2:0 the browser said yes and the file failed to play.
  it('names the profile of 4:2:2 and 4:4:4 pictures', () => {
    expect(videoContentType({ codec: 'h264', bitDepth: 8, pixFmt: 'yuv422p' })).toBe('video/mp4; codecs="avc1.7A0033"')
    expect(videoContentType({ codec: 'h264', bitDepth: 10, pixFmt: 'yuv422p10le' })).toBe('video/mp4; codecs="avc1.7A0033"')
    expect(videoContentType({ codec: 'h264', bitDepth: 8, pixFmt: 'yuv444p' })).toBe('video/mp4; codecs="avc1.F40033"')
    expect(videoContentType({ codec: 'hevc', bitDepth: 10, pixFmt: 'yuv422p10le' })).toBe('video/mp4; codecs="hvc1.4.10.L153.B0"')
    expect(videoContentType({ codec: 'vp9', bitDepth: 8, pixFmt: 'yuv444p' })).toBe('video/mp4; codecs="vp09.01.51.08"')
    expect(videoContentType({ codec: 'vp9', bitDepth: 10, pixFmt: 'yuv422p10le' })).toBe('video/mp4; codecs="vp09.03.51.10"')
    expect(videoContentType({ codec: 'av1', bitDepth: 8, pixFmt: 'yuv444p' })).toBe('video/mp4; codecs="av01.1.13M.08"')
    expect(videoContentType({ codec: 'av1', bitDepth: 10, pixFmt: 'yuv422p10le' })).toBe('video/mp4; codecs="av01.2.13M.10"')
    // 4:2:0, and a picture whose format is not known, as before.
    expect(videoContentType({ codec: 'h264', bitDepth: 8, pixFmt: 'yuv420p' })).toBe('video/mp4; codecs="avc1.640033"')
    expect(videoContentType({ codec: 'hevc', bitDepth: 10, pixFmt: 'yuv420p10le' })).toBe('video/mp4; codecs="hvc1.2.4.L153.B0"')
    expect(videoContentType({ codec: 'h264', pixFmt: 'yuvj420p' })).toBe('video/mp4; codecs="avc1.640033"')
  })
  it('knows the codecs no browser has', () => {
    for (const codec of ['mpeg2video', 'mpeg4', 'vc1', 'wmv3']) expect(videoContentType({ codec }), codec).toBe(NEVER)
  })
  // Anything but the five codecs browsers decode is converted: tried as it is, a camcorder's
  // DV or a phone's H.263 played its sound over a black picture with nothing said.
  it('converts an unknown or legacy video codec', () => {
    for (const codec of ['dvvideo', 'mjpeg', 'prores', 'h263', 'theora', 'wmv1', 'wmv2', 'msmpeg4v2', 'cinepak', 'somethingnew']) {
      expect(videoContentType({ codec }), codec).toBe(NEVER)
    }
    // A file that names no codec at all is tried as it is.
    expect(videoContentType({})).toBeNull()
    expect(videoContentType({ codec: '' })).toBeNull()
  })
})

const probe = (decoding: { supported: boolean; smooth: boolean } | null, canPlayType = ''): Probe & { asked: string[] } => {
  const asked: string[] = []
  return { asked, decoding: async (type) => { asked.push(type); return decoding }, canPlayType: (type) => { asked.push('cpt:' + type); return canPlayType } }
}
const film = { codec: 'hevc', bitDepth: 10, width: 3840, height: 1604, fps: 23.976 }

describe('canPlayVideo', () => {
  it('is yes when the browser decodes it smoothly', async () => {
    expect(await canPlayVideo(film, probe({ supported: true, smooth: true }))).toBe(true)
  })
  // A browser shows an interlaced video's two fields woven into one picture, every moving
  // edge combed; the server's conversion deinterlaces it. Only the field order counts.
  it('is no for an interlaced video, which a conversion deinterlaces', async () => {
    const dvd = { codec: 'h264', bitDepth: 8, width: 720, height: 480, fps: 29.97 }
    const p = probe({ supported: true, smooth: true })
    for (const fieldOrder of ['tt', 'bb', 'tb', 'bt']) expect(await canPlayVideo({ ...dvd, fieldOrder }, p), fieldOrder).toBe(false)
    expect(p.asked).toEqual([])
    for (const fieldOrder of ['progressive', '', undefined]) expect(await canPlayVideo({ ...dvd, fieldOrder }, p), String(fieldOrder)).toBe(true)
  })
  it('is no when the browser has no decoder for it', async () => {
    expect(await canPlayVideo(film, probe({ supported: false, smooth: false }))).toBe(false)
  })
  it('is no when the browser would decode it with stutter', async () => {
    expect(await canPlayVideo(film, probe({ supported: true, smooth: false }))).toBe(false)
  })
  it('asks the older way when the browser cannot say', async () => {
    const p = probe(null, 'probably')
    expect(await canPlayVideo(film, p)).toBe(true)
    expect(p.asked).toEqual(['video/mp4; codecs="hvc1.2.4.L153.B0"', 'cpt:video/mp4; codecs="hvc1.2.4.L153.B0"'])
    expect(await canPlayVideo(film, probe(null, ''))).toBe(false)
  })
  it('does not ask about a codec no browser has, and says no', async () => {
    const p = probe({ supported: true, smooth: true }, 'probably')
    expect(await canPlayVideo({ codec: 'mpeg2video' }, p)).toBe(false)
    expect(p.asked).toEqual([])
  })
  it('says no to Dolby Vision alone without asking, whatever the browser decodes', async () => {
    const p = probe({ supported: true, smooth: true }, 'probably')
    expect(await canPlayVideo({ ...film, rangeType: 'DV', dvProfile: 5 }, p)).toBe(false)
    expect(await canPlayVideo({ ...film, rangeType: 'DV', dvProfile: 10, dvOnly: true }, p)).toBe(false)
    expect(p.asked).toEqual([])
    // Profile 8 has an HDR10 picture underneath: the browser is asked as for any HEVC.
    expect(await canPlayVideo({ ...film, rangeType: 'DV', dvProfile: 8 }, p)).toBe(true)
  })
  it('tries a file it knows nothing about as it is', async () => {
    const p = probe({ supported: false, smooth: false })
    expect(await canPlayVideo({}, p)).toBe(true)
    expect(await canPlayVideo(undefined, p)).toBe(true)
    expect(p.asked).toEqual([])
  })
  it('converts a codec it does not ask about, without asking', async () => {
    const p = probe({ supported: true, smooth: true }, 'probably')
    for (const codec of ['dvvideo', 'theora', 'somethingnew']) expect(await canPlayVideo({ codec }, p), codec).toBe(false)
    expect(p.asked).toEqual([])
  })
})
