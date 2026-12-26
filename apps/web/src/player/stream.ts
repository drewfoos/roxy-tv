// What the player streams, and how it tells a stream that ran out from the real end.
// Kept out of Player.tsx so it can be tested without a browser (stream.test.ts).

/** Codecs every browser decodes; a file whose chosen track is anything else is remuxed. */
export const BROWSER_AUDIO = new Set(['aac', 'opus', 'flac', 'vorbis', 'mp3'])

/** Direct play, or a server stream (remux or transcode) whose clock starts at `offset`. */
export type Mode = { kind: 'direct' } | { kind: 'server'; audio: number | null; offset: number }

export interface AudioTrack {
  index: number
  codec: string
}

/**
 * How to play: the file itself when the quality is the original and the chosen audio
 * track is the file's first and one browsers decode; a remux when only the audio is the
 * problem (another track chosen, or AC3/DTS and the like), or when this browser does not
 * play the file's container as it comes ([fileAsIs] false: see prefersMp4); a transcode for
 * any other quality.
 */
export function chooseStream(quality: 'original' | number, tracks: AudioTrack[], audio: number | null, fileAsIs = true): 'direct' | 'remux' | 'transcode' {
  if (quality !== 'original') return 'transcode'
  if (!fileAsIs) return 'remux'
  const first = tracks[0]
  const chosen = tracks.find((t) => t.index === audio) ?? first
  if (!chosen || (chosen.index === first?.index && BROWSER_AUDIO.has(chosen.codec.toLowerCase()))) return 'direct'
  return 'remux'
}

/**
 * Whether this browser is sent fragmented MP4 for the streams the server makes (a remux, a
 * conversion: `container=mp4`), and a Matroska file is remuxed for it rather than played as
 * it is. Firefox (145 and later) waits for the WHOLE of a Matroska file before it plays
 * (measured, Firefox 157: a 300 MB file 14.5 s, the whole of it fetched; a remux or a
 * conversion through a pipe, which has no whole: never), and before 145 it played no
 * Matroska at all; Safari plays none, and on an iPhone or an iPad every browser is Safari's
 * engine. The same streams as fragmented MP4 start as they come. Chromium plays both as they
 * come and keeps Matroska. (Jellyfin's web turns Firefox's Matroska off for the same reason.)
 * Told in this order: an iPhone or an iPad (its Chrome says CriOS, its Firefox FxiOS, its
 * Edge EdgiOS: all of them WebKit), Firefox, then Chromium by its own word, "Chrome/" or
 * "Chromium/" anywhere (Chrome without a window says "HeadlessChrome/"; Edge, Opera,
 * Samsung Internet and Android's WebView say "Chrome/" too), and only then Safari, any
 * other WebKit.
 */
export function prefersMp4(userAgent: string): boolean {
  if (/\b(iPhone|iPad|iPod)\b/.test(userAgent)) return true
  if (/\bFirefox\//.test(userAgent)) return true
  if (/Chrom(e|ium)\//.test(userAgent)) return false
  return /AppleWebKit\//.test(userAgent)
}

/** A file in Matroska (as the server names its container): what prefersMp4 browsers do not play as it comes. */
export function isMatroska(container: string | undefined | null): boolean {
  return (container ?? '').toLowerCase() === 'mkv'
}

/**
 * The containers (as the server names them) no browser opens but whose picture a remux
 * copies cleanly: MPEG-TS (the server's "ts" for .ts, .m2ts, .mts and a DVR's .tp, .trp,
 * .rec) and FLV. AVI is not among them: it carries no presentation times, and Matroska
 * refuses packets without them ("Can't write packet with unknown timestamp"); a file in it,
 * or in any other container, is tried as it is and converted when that fails, as before.
 */
const REMUXED = new Set(['ts', 'flv'])

/**
 * Whether this browser opens the file's container as it comes ([mp4]: it prefers fragmented
 * MP4, see prefersMp4): not Matroska where MP4 is preferred, and not a recording in MPEG-TS
 * or FLV (REMUXED), which is remuxed for every browser: its picture and sound copied into a
 * container the browser opens, as Jellyfin's and Plex's "direct stream" do. Played as it
 * is, such a file failed at once and went on as a full conversion (re-encoded, a conversion
 * place taken) where the picture needed none. A file whose video the browser cannot decode
 * is converted anyway (canPlayVideo), and a remux that still fails goes on as a conversion.
 */
export function opensAsIs(container: string | undefined | null, mp4: boolean): boolean {
  const c = (container ?? '').toLowerCase()
  return !REMUXED.has(c) && !(c === 'mkv' && mp4)
}

/**
 * The quality an episode starts at, from the one saved in Preferences. That one is for
 * saving data, so a file already that small plays as it is: re-encoding it saves nothing
 * (the server never makes the picture taller than the file's). "A few lines taller"
 * counts as that size, as in the apps (0.94). Only for the saved preference: a quality
 * picked in the gear menu is used as picked. [srcHeight] is the file's classHeight.
 */
export function startQuality(pref: 'original' | number, srcHeight: number): 'original' | QualityStep {
  const step = QUALITY_STEPS.find((h) => h === pref)
  if (!step) return 'original'
  return srcHeight > 0 && step >= srcHeight * 0.94 ? 'original' : step
}

/** The sizes the server converts to, largest first, named by height. The apps offer the same ones. */
export const QUALITY_STEPS = [2160, 1440, 1080, 720, 480] as const
export type QualityStep = (typeof QUALITY_STEPS)[number]

/** The video bitrate asked for with each (kbps), as in the apps. */
export const QUALITY_KBPS: Record<QualityStep, number> = { 2160: 40000, 1440: 16000, 1080: 8000, 720: 4000, 480: 1500 }

/**
 * The height that names a picture's size: its own, or, for a picture wider than 16:9, the
 * height a 16:9 picture of its width has. A 3840 x 1604 film is 4K (2160) and a 1920 x 802
 * one 1080p, which is how the server's conversions count them. By height alone they were
 * "1604p" and "802p", and the 4K film was offered nothing between itself and 1080p.
 */
export function classHeight(width: number | undefined, height: number | undefined): number {
  if (!height || !(height > 0)) return 0
  return Math.max(height, width && width > 0 ? Math.round((width * 9) / 16) : 0)
}

/** "4K", "1080p": what a picture of that (class) height is called; a few lines short still counts. */
export function resolutionLabel(height: number): string {
  if (!(height > 0)) return ''
  const std = [4320, 2160, 1440, 1080, 720, 576, 480, 360].find((s) => height >= s * 0.94)
  return std === 4320 ? '8K' : std === 2160 ? '4K' : `${std ?? height}p`
}

/**
 * The conversion that stands in for a file this browser cannot play as it is: the file's
 * own size, 1440p at most (a 4K conversion is more than a home server makes as fast as it
 * plays). 1080p when the size is not known.
 */
export function fallbackStep(srcHeight: number): QualityStep {
  if (!(srcHeight > 0)) return 1080
  return QUALITY_STEPS.find((h) => h <= 1440 && h * 0.94 <= srcHeight) ?? 480
}

/** The quality a stream is opened at: the one chosen, or the stand-in when the file itself cannot be played here. */
export function playedQuality(quality: 'original' | QualityStep, playable: boolean, srcHeight: number): 'original' | QualityStep {
  return quality === 'original' && !playable ? fallbackStep(srcHeight) : quality
}

/**
 * What the gear menu lists. A file the browser plays: itself, then the smaller
 * conversions. One it cannot play: the stand-in first (there is no "original" to pick),
 * then the smaller ones.
 */
export function offeredQualities(playable: boolean, srcHeight: number): ('original' | QualityStep)[] {
  if (playable) return ['original', ...smallerSteps(srcHeight)]
  const top = fallbackStep(srcHeight)
  return [top, ...QUALITY_STEPS.filter((h) => h < top)]
}

/**
 * The conversions the gear menu lists for a file of that class height: only the ones
 * really smaller than the file (all of them when its size is not known).
 */
export function smallerSteps(srcHeight: number): QualityStep[] {
  return QUALITY_STEPS.filter((h) => srcHeight <= 0 || h < srcHeight * 0.94)
}

/** The part of a <video> element the clock reads. */
export interface VideoClock {
  currentTime: number
  seeking: boolean
  playbackRate: number
}

/**
 * How far a stream really played. When a server stream (transcode, remux) runs out early
 * (the server ended it, restarted, ffmpeg died), Chrome moves the playhead to the
 * duration in the file's header, stretches `buffered` to match, and fires pause then
 * ended: the element itself then says "the end". Only its readings before that jump say
 * where the stream got to. A jump the viewer made is a seek, which resets the clock.
 */
export class StreamClock {
  /** The element's time the stream really played to. */
  playedTo = 0
  private last = 0
  /** Where it jumped to, until it moves on from there. */
  private jumpedTo: number | null = null

  /** A jump larger than normal playback makes between two readings, with no seek. */
  jumped(v: VideoClock): boolean {
    return !v.seeking && Math.abs(v.currentTime - this.last) > 1 + 2 * v.playbackRate
  }

  /**
   * A time update. False when a server stream jumped (ran out): that reading is not
   * where the viewer is, so it is neither shown nor reported. Direct play is never
   * second-guessed (the browser reads the file itself and seeks in it).
   */
  tick(v: VideoClock, server: boolean): boolean {
    const still = v.currentTime === this.jumpedTo // (said again where it jumped to: nothing played)
    const jump = server && !v.seeking && (still || this.jumped(v))
    this.last = v.currentTime
    this.jumpedTo = jump ? v.currentTime : null
    if (jump) return false
    this.playedTo = v.currentTime
    return true
  }

  /** A pause: false when a server stream paused at the jump (not the viewer's position). */
  pauseIsReal(v: VideoClock, server: boolean): boolean {
    return !server || Math.abs(v.currentTime - this.playedTo) <= 1 + 2 * v.playbackRate
  }

  /** A seek done, or a new stream (its clock starts again): playing goes on from here. */
  reset(v: VideoClock): void {
    this.playedTo = v.currentTime
    this.last = v.currentTime
    this.jumpedTo = null
  }
}

/** The part of a <video> element that says where in its stream it can go. */
export interface SeekRange {
  readonly length: number
  start(i: number): number
  end(i: number): number
}

/**
 * Whether the browser itself can go to `t` in a server stream (on the stream's own clock):
 * there is data for it, and the browser says it can seek there. Data alone is not enough. A
 * stream from the server is a pipe, with no byte ranges to ask for, and Chrome can seek
 * nowhere in one but to its start (`seekable` is 0 to 0), whatever it has of it: "back 10
 * seconds", twenty minutes into a conversion, went to where the conversion had been opened,
 * and the place saved went back with it (measured, Chrome 159). Firefox goes anywhere in
 * what it has. Where the answer is no, a new stream is opened at the place.
 */
export function seeksWithin(v: { seekable: SeekRange; buffered: SeekRange }, t: number): boolean {
  const inside = (r: SeekRange) => {
    for (let i = 0; i < r.length; i++) if (t >= r.start(i) && t <= r.end(i)) return true
    return false
  }
  return inside(v.seekable) && inside(v.buffered)
}

/** How many times in a row a stream is reopened before the player gives up. */
export const MAX_REOPENS = 3

/** How much a reopened stream must play, past where it was reopened, to count as recovered. */
export const RECOVERED_AFTER_SEC = 30

/**
 * Reopenings in a row. "In a row" ends only when a reopened stream has really played on
 * (RECOVERED_AFTER_SEC past the point it was reopened at): the browser's 'playing' event,
 * which used to reset the count, fires as soon as a reopened stream starts, so a stream
 * that died again two seconds after each reopening was reopened for ever.
 */
export class ReopenBudget {
  private count = 0
  private from = 0 // the absolute time the last reopening started at

  /** How many reopenings in a row so far (for reopenAt). */
  get used(): number {
    return this.count
  }

  /** A reopening at absolute time `at`. */
  reopened(at: number): void {
    this.count++
    this.from = at
  }

  /** Real playback reached absolute time `t`: far enough past the reopening, it recovered. */
  progress(t: number): void {
    if (this.count > 0 && t >= this.from + RECOVERED_AFTER_SEC) this.count = 0
  }

  /** A new title, a seek or a quality change: a fresh start. */
  reset(): void {
    this.count = 0
    this.from = 0
  }
}

/**
 * Where to reopen a stream that ended or dropped, or null when it is the real end (or
 * not a server stream, or reopened too often in a row): a server stream that stopped
 * more than 10 s before the end of the file is a lost connection.
 */
export function reopenAt(mode: Mode, playedTo: number, duration: number, reopens: number): number | null {
  const e = streamEnded(mode, playedTo, duration, reopens)
  return e.kind === 'reopen' ? e.at : null
}

/**
 * How far from where the last decode error taken for a cut stopped a stream another one
 * must stop it to be another cut (decodeErrorIsCut): more than what the decoders hold ahead
 * of the playhead (measured in Chrome: 0.23 s on a picture, 1.28 s on a sound packet at 4x
 * speed), so a reopened stream failing on the same packet again lands within it.
 */
export const CUT_SLACK_SEC = 3

/**
 * Whether a decode error (MediaError code 3) that stopped a server stream is the stream cut
 * short rather than the browser failing on what the file holds. A fragmented-MP4 stream
 * that ends in the middle of a fragment (its ffmpeg ended, the link dropped) is not the end
 * to the browser: Chrome hands the cut last packet to a decoder, which fails on it with the
 * playhead just short of the end of what came (8.78 s played and 9.01 s buffered, or 7.68 s
 * and 8.96 s on a sound packet); Firefox's demuxer says "Sample data byte range beyond end
 * of resource" as soon as it reaches the cut, however far ahead of the playhead (0.09 s
 * played, 7.03 s buffered: the cut stream had come at once). Taken for the file's own
 * fault, a remux went on as a conversion and a conversion stopped with "The video could not
 * be decoded". Nothing the element says tells the two apart; the file's fault comes back at
 * the same place when the stream is reopened, a cut does not. So a server stream that had
 * played ([playedTo] > 0, on its own clock: one that failed before it played anything
 * failed on the file) and stopped at [place] (absolute seconds) is a cut unless the last
 * error taken for a cut stopped one within CUT_SLACK_SEC of it ([lastCutAt]). Direct play
 * reads the file itself: never a cut.
 */
export function decodeErrorIsCut(mode: Mode, playedTo: number, place: number, lastCutAt: number | null): boolean {
  if (mode.kind !== 'server' || !(playedTo > 0)) return false
  return lastCutAt == null || Math.abs(place - lastCutAt) > CUT_SLACK_SEC
}

/** A saved position this close to the end starts the file over (the app's END_STRETCH_MS). */
export const END_STRETCH_SEC = 15

/**
 * Where a title opens from its saved position (seconds): there, but from the start for one
 * in the first 5 s, in the last 15 s (the credits: resumed there, the file ended at once)
 * or past the end ([lengthSec]: a file replaced by a shorter one keeps the old position).
 * The app's rule (playRequest).
 */
export function resumeFrom(savedSec: number, lengthSec: number): number {
  if (!(savedSec > 5)) return 0
  if (lengthSec > 0 && savedSec >= lengthSec - END_STRETCH_SEC) return 0
  return savedSec
}

/**
 * What a stream that stopped means: the real end (within 10 s of the end, or not a server
 * stream); a lost connection to reopen at `at`; or one lost too often in a row ('lost'),
 * which is still NOT the end. Telling the last two apart only by "no reopening" made a
 * fourth cut in a row count as the end: the episode was marked watched at the header's
 * duration and autoplay moved on.
 */
export type StreamEnd = { kind: 'end' } | { kind: 'reopen'; at: number } | { kind: 'lost'; at: number }

export function streamEnded(mode: Mode, playedTo: number, duration: number, reopens: number): StreamEnd {
  if (mode.kind !== 'server' || duration <= 0) return { kind: 'end' }
  const at = mode.offset + playedTo
  if (at >= duration - 10) return { kind: 'end' }
  return reopens >= MAX_REOPENS ? { kind: 'lost', at } : { kind: 'reopen', at }
}

/** A report's position counts as moved (fresh) past this; a paused frame's clock jitters less. */
export const MOVED_SEC = 0.5
