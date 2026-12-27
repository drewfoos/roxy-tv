// The qualities the player offers: the file itself, or an H.264 conversion the server makes
// while it plays. The app's rules are the same (player/Quality.kt), and so are the tests
// (quality.test.ts, QualityTest.kt): change both.
//
// Two kinds of conversion. A FULL one ("1080p" of a 4K film) is for a screen or a line that
// cannot take the file: its kbps is the picture's, its sound comes on top. A LIGHT one is for
// a slow or a metered line: its kbps is the most the whole stream takes, and the server makes
// it with its processor, which spends what a picture needs where a graphics card fills the
// rate it is given. 720p and 480p are light: 720p took 4.3 Mb/s before, more than four in
// five of a library's 1080p files themselves.

/** The choices, by what they are saved as: a size, or a size made light where there are both. */
export type QualityStep = 2160 | 1440 | 1080 | '1080-light' | 720 | 480
export type Quality = 'original' | QualityStep
/** What can be chosen: one of them, or whatever the line has room for (autoQuality.ts). */
export type QualityChoice = Quality | 'auto'

/** A conversion as the server is asked for it. */
export interface Conversion {
  /** The choice it is; 'original' for the one that stands in for a file this browser cannot play. */
  id: Quality
  label: string
  height: number
  kbps: number
  light: boolean
}

const full = (id: Quality, label: string, height: number, kbps: number): Conversion => ({ id, label, height, kbps, light: false })
const light = (id: Quality, label: string, height: number, kbps: number): Conversion => ({ id, label, height, kbps, light: true })

/** Every conversion the player offers, the heaviest first. */
export const CONVERSIONS: readonly Conversion[] = [
  full(2160, '4K', 2160, 40000),
  full(1440, '1440p', 1440, 16000),
  full(1080, '1080p', 1080, 8000),
  light('1080-light', '1080p light', 1080, 2000),
  light(720, '720p', 720, 1200),
  light(480, '480p', 480, 600),
]

/** What the sound of a full conversion is counted as, on top of its picture. */
const SOUND_KBPS = 256
/** A light stream is not asked for at less than this share of its rate: below it the next size down looks better. */
const LEAST_SHARE = 0.7

/** The most the whole stream takes of the line, in kb/s. */
export function streamKbps(c: Conversion): number {
  return c.light ? c.kbps : c.kbps + SOUND_KBPS
}

/** Whether the server sends the same for both (null: the file's own picture). */
export function sameStream(a: Conversion | null, b: Conversion | null): boolean {
  return a === b || (!!a && !!b && a.height === b.height && a.kbps === b.kbps && a.light === b.light)
}

/** "6.5 Mbit/s", "2 Mbit/s", "40 Mbit/s": a rate as people read it. */
export function rateLabel(kbps: number): string {
  const mbit = kbps >= 10_000 ? Math.round(kbps / 1000) : Math.max(Math.round(kbps / 100), 1) / 10
  return `${mbit} Mbit/s`
}

/** What a file takes, in kb/s: its size over its length; 0 when either is not known. */
export function fileKbps(source: { size?: number; durationMs?: number } | null | undefined): number {
  const { size, durationMs } = source ?? {}
  return size && durationMs && size > 0 && durationMs > 0 ? Math.trunc((size * 8) / durationMs) : 0
}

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
 * [c] held to [limit] kb/s (0: no limit): as it is where it fits, a light one at a lower rate
 * down to LEAST_SHARE of its own; null where it cannot be had for that.
 */
export function within(c: Conversion, limit: number): Conversion | null {
  if (limit <= 0 || streamKbps(c) <= limit) return c
  return c.light && limit >= c.kbps * LEAST_SHARE ? { ...c, kbps: Math.trunc(limit / 10) * 10 } : null
}

/** A conversion is worth offering from a fifth lighter than the file: the most it may take of the line. */
const lighterThan = (file: number) => (file > 0 ? Math.trunc(file * 0.8) : 0)

/** Whether [c] is a picture of the file's own size or larger. */
const notSmaller = (c: Conversion, srcHeight: number) => srcHeight > 0 && c.height >= srcHeight * 0.94

/**
 * The conversions the menu lists for a file of that class height and rate (0: not known):
 * full ones of a smaller picture, light ones of its own size too (named apart from the file
 * itself), and none that is not at least a fifth lighter than the file.
 */
export function smallerThan(srcHeight: number, file: number): Conversion[] {
  return CONVERSIONS.flatMap((c) => {
    const sizeFits = srcHeight <= 0 || (c.light ? c.height * 0.94 <= srcHeight : !notSmaller(c, srcHeight))
    const held = sizeFits ? within(c, lighterThan(file)) : null
    return held ? [named(held, srcHeight)] : []
  })
}

const named = (c: Conversion, srcHeight: number): Conversion =>
  c.light && !c.label.endsWith(' light') && notSmaller(c, srcHeight) ? { ...c, label: `${c.label} light` } : c

/**
 * The conversion that stands in for a file this browser cannot play as it is: the file's own
 * size, 1440p at most (a 4K conversion is more than a home server makes as fast as it plays),
 * and a full one, for it is not the line that asks. 1080p when the size is not known.
 */
export function standIn(srcHeight: number): Conversion {
  const steps = [full('original', '1440p', 1440, 16000), full('original', '1080p', 1080, 8000), full('original', '720p', 720, 4000), full('original', '480p', 480, 1500)]
  if (!(srcHeight > 0)) return steps[1]
  return steps.find((c) => c.height * 0.94 <= srcHeight) ?? steps[3]
}

/**
 * What was chosen, and what for: a pick in the player's menu for the episode it was made on
 * ('now') or one before it ('before'), or Preferences ('prefs').
 */
export type Chosen = 'now' | 'before' | 'prefs'

/**
 * What plays when [quality] was chosen: a conversion, or null for the file itself. A pick made
 * on this very episode is played as picked. One from before, or from Preferences, says "no more
 * than this": a file that takes no more plays as it is (from Preferences, a round figure, one a
 * fifth past it too); where that is not known, its size decides.
 */
export function played(quality: Quality, chosen: Chosen, playable: boolean, srcHeight: number, file: number): Conversion | null {
  const itself = playable ? null : standIn(srcHeight)
  const c = CONVERSIONS.find((s) => s.id === quality)
  if (!c) return itself
  if (chosen !== 'now') {
    const noLarger = c.light ? srcHeight > 0 && srcHeight < c.height * 0.94 : notSmaller(c, srcHeight)
    if (playable ? (file > 0 ? file <= streamKbps(c) * (chosen === 'prefs' ? 1.2 : 1) : noLarger) : !c.light && noLarger) return itself
  }
  return (playable ? within(c, lighterThan(file)) : null) ?? c
}

/** A row of the gear menu. (Its hint is one line long: with two a row, the last ones were out of sight in a window of 1440 x 900.) */
export interface QualityRow {
  id: QualityChoice
  label: string
  hint: string
}

/**
 * What the gear menu lists: Auto, the file itself (or its stand-in, where this browser cannot
 * play it), then the conversions lighter than that. What plays ([now]) is there whatever the
 * file, at the rate it has; [auto]: Auto chose it, and says so.
 */
export function qualityRows(playable: boolean, srcHeight: number, file: number, now: Conversion | null, auto = false): QualityRow[] {
  const top = standIn(srcHeight)
  const lower = playable ? smallerThan(srcHeight, file) : CONVERSIONS.filter((c) => (c.light ? !(srcHeight > 0) || c.height * 0.94 <= srcHeight : c.height < top.height))
  const listed = !now || now.id === 'original' ? lower : lower.some((c) => c.id === now.id) ? lower.map((c) => (c.id === now.id ? named(now, srcHeight) : c)) : [...lower, named(now, srcHeight)].sort((a, b) => streamKbps(b) - streamKbps(a))
  const first: QualityRow = playable
    ? { id: 'original', label: srcHeight ? `${resolutionLabel(srcHeight)} (Original)` : 'Original', hint: file > 0 ? `${rateLabel(file)}, the file as it is` : 'The file as it is' }
    : { id: 'original', label: top.label, hint: 'Converted by the server: this browser cannot play the file itself.' }
  const rows: QualityRow[] = [first, ...listed.map((c) => ({ id: c.id, label: c.label, hint: `Up to ${rateLabel(streamKbps(c))}` }))]
  const plays = auto ? rows.find((r) => r.id === (now?.id ?? 'original')) : undefined
  return [{ id: 'auto', label: 'Auto', hint: plays ? `Now ${plays.label}` : 'The best your connection has room for' }, ...rows]
}
