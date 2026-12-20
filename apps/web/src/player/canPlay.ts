// Whether this browser can play a file's video as it is. Browsers have no decoder for
// some of what a library holds (HEVC without a hardware decoder, 10-bit H.264, MPEG-2),
// and the player used to find out by failing: "This file cannot be played in this
// browser". Asked first, such a file starts as a conversion instead.

export interface VideoFacts {
  codec?: string
  profile?: string
  bitDepth?: number
  /** ffprobe's pixel format: what the chroma is (yuv420p, yuv422p10le, yuv444p...). */
  pixFmt?: string
  width?: number
  height?: number
  fps?: number
  bitrate?: number
  rangeType?: string
  dvProfile?: number
  dvOnly?: boolean
  /** ffprobe's field order: tt, bb, tb, bt for an interlaced video. */
  fieldOrder?: string
}

/**
 * Dolby Vision alone (profile 5, or no compatible picture underneath): no browser draws it
 * in its colours (a browser with HEVC played it green and purple). The conversion makes it
 * SDR from its own metadata.
 */
export function dolbyVisionOnly(s: VideoFacts): boolean {
  return s.dvOnly === true || (s.rangeType === 'DV' && s.dvProfile === 5)
}

/** An interlaced video, by the only word worth trusting: its field order. */
export function interlaced(s: VideoFacts): boolean {
  return ['tt', 'bb', 'tb', 'bt'].includes(s.fieldOrder ?? '')
}

/** A codec no browser decodes: no question needs asking. */
export const NEVER = 'never'

/**
 * The chroma of a pixel format when it is not 4:2:0: '422' or '444' (planar RGB counts as
 * 4:4:4); '' for 4:2:0 or a format not known.
 */
export function chroma(pixFmt: string | undefined): '' | '422' | '444' {
  const f = (pixFmt ?? '').toLowerCase()
  if (/^yuvj?422/.test(f)) return '422'
  if (/^yuvj?444/.test(f) || /^gbrp/.test(f)) return '444'
  return ''
}

/**
 * The type a browser is asked about for a video stream; NEVER for every codec but the five
 * browsers decode (H.264, HEVC, AV1, VP9, VP8); null when the file names no codec (it is
 * then tried as it is). Only those five are asked about: a codec not on a list of the ones
 * no browser has (DV from a camcorder, MJPEG from a camera, ProRes, H.263 from a phone,
 * Theora, WMV1/2) used to be tried as it is, and a browser that cannot decode the picture
 * but can the sound raises no error: it played the sound over a black picture. Levels are
 * the highest that matter here (5.1): a browser that decodes the codec decodes that.
 * Chroma that is not 4:2:0 is a profile of its own (H.264 High 4:2:2 / 4:4:4, HEVC
 * range extensions, VP9 profiles 1 and 3, AV1 High and Professional), which many decoders
 * do not have: asked about as 4:2:0, the browser said yes and the file failed to play.
 */
export function videoContentType(s: VideoFacts): string | null {
  const codec = (s.codec ?? '').toLowerCase()
  const deep = (s.bitDepth ?? 8) > 8
  const c = chroma(s.pixFmt)
  const type = (codecs: string) => `video/mp4; codecs="${codecs}"`
  switch (codec) {
    case 'h264':
    case 'avc':
    case 'avc1':
      // High 10 ("Hi10P"): common in older fansubs, decoded by no browser.
      if (c === '422') return type('avc1.7A0033')
      if (c === '444') return type('avc1.F40033')
      return type(deep ? 'avc1.6E0033' : 'avc1.640033')
    case 'hevc':
    case 'h265':
    case 'hvc1':
    case 'hev1':
      if (c) return type('hvc1.4.10.L153.B0')
      return type(deep ? 'hvc1.2.4.L153.B0' : 'hvc1.1.6.L153.B0')
    case 'av1':
      if (c === '444') return type(deep ? 'av01.1.13M.10' : 'av01.1.13M.08')
      if (c === '422') return type(deep ? 'av01.2.13M.10' : 'av01.2.13M.08')
      return type(deep ? 'av01.0.13M.10' : 'av01.0.13M.08')
    case 'vp9':
      if (c) return type(deep ? 'vp09.03.51.10' : 'vp09.01.51.08')
      return type(deep ? 'vp09.02.51.10' : 'vp09.00.51.08')
    case 'vp8':
      return 'video/webm; codecs="vp8"'
    case '':
      return null
    default:
      // MPEG-1/2, MPEG-4 Part 2, VC-1, WMV, RealVideo, VVC, DV, MJPEG, ProRes, H.263,
      // Theora and anything newer: converted.
      return NEVER
  }
}

/** How the browser is asked; replaced in tests. */
export interface Probe {
  /** MediaCapabilities' answer, or null when the browser has none to give. */
  decoding(type: string, s: VideoFacts): Promise<{ supported: boolean; smooth: boolean } | null>
  /** canPlayType's answer. */
  canPlayType(type: string): string
}

const browser: Probe = {
  async decoding(type, s) {
    const mc = typeof navigator !== 'undefined' ? navigator.mediaCapabilities : undefined
    if (!mc?.decodingInfo) return null
    try {
      const info = await mc.decodingInfo({
        type: 'file',
        video: {
          contentType: type,
          width: s.width && s.width > 0 ? s.width : 1920,
          height: s.height && s.height > 0 ? s.height : 1080,
          bitrate: s.bitrate && s.bitrate > 0 ? s.bitrate : 8_000_000,
          framerate: s.fps && s.fps > 0 ? s.fps : 24,
        },
      })
      return { supported: info.supported, smooth: info.smooth }
    } catch {
      return null // a type the browser does not even parse: canPlayType decides
    }
  },
  canPlayType(type) {
    return typeof document === 'undefined' ? '' : document.createElement('video').canPlayType(type)
  },
}

const known = new Map<string, Promise<boolean>>()

/**
 * Whether the browser plays this video as it is. "Supported but not smooth" (a picture too
 * large for its decoder) counts as no: the conversion plays without stutter, and so does
 * an interlaced video: the conversion deinterlaces it. A file that names no codec counts
 * as yes, and is found out the old way (see the player's own fallbacks).
 */
export function canPlayVideo(s: VideoFacts | undefined, probe: Probe = browser): Promise<boolean> {
  if (!s) return Promise.resolve(true)
  if (dolbyVisionOnly(s)) return Promise.resolve(false)
  // A browser shows its two fields woven into one picture, every moving edge combed (and
  // so does a remux, which copies the video): the server's conversion deinterlaces it.
  if (interlaced(s)) return Promise.resolve(false)
  const type = videoContentType(s)
  if (type === null) return Promise.resolve(true)
  if (type === NEVER) return Promise.resolve(false)
  const key = `${type}|${s.width ?? 0}x${s.height ?? 0}`
  const ask = async () => {
    const d = await probe.decoding(type, s)
    if (d) return d.supported && d.smooth
    return probe.canPlayType(type) !== ''
  }
  if (probe !== browser) return ask()
  let answer = known.get(key)
  if (!answer) {
    answer = ask()
    known.set(key, answer)
  }
  return answer
}
