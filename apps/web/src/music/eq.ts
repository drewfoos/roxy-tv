// The equalizer: a few filters between the player and the speakers, to correct what a
// pair of headphones does to the sound (or to taste).
//
// A setting is what the AutoEq project publishes for a headphone, and what Equalizer APO
// reads: a preamp and a list of filters, each a peak or a shelf with its frequency, gain
// and Q. That text can be pasted in as it is (parseEq).
//
// The filters are the ones of the Audio EQ Cookbook (R. Bristow-Johnson), which AutoEq
// and Equalizer APO use too: computed here, for the rate the sound is played at, and
// given to the browser as they are (an IIR filter each), so what is heard is what the
// curve drawn in the settings shows. The browser's own shelf filter has no Q, which is
// why it is not used.

export type EqFilterType = 'peak' | 'lowshelf' | 'highshelf'

export interface EqFilter {
  type: EqFilterType
  /** Centre (a peak) or midpoint (a shelf), in Hz. */
  hz: number
  /** In dB. */
  gain: number
  q: number
}

export interface EqCurve {
  /** In dB, before the filters: room for what they add, so that nothing clips. */
  preamp: number
  filters: EqFilter[]
}

export interface EqSetting extends EqCurve {
  on: boolean
  /** A preset's id (eqPresets.ts), or 'custom' for a pasted one. */
  preset: string
  /** What a pasted setting is called. */
  name?: string
}

export const EQ_OFF: EqSetting = { on: false, preset: 'none', preamp: 0, filters: [] }

/** No setting has more filters than this (the pasted ones are cut here). */
export const EQ_MAX_FILTERS = 32

const TYPES: Record<string, EqFilterType> = { PK: 'peak', PEQ: 'peak', LS: 'lowshelf', LSC: 'lowshelf', LSQ: 'lowshelf', HS: 'highshelf', HSC: 'highshelf', HSQ: 'highshelf' }

const number = (text: string | undefined) => (text == null ? NaN : Number(text.replace(',', '.')))

/**
 * Reads a setting as AutoEq and Equalizer APO write it:
 *
 *   Preamp: -6.1 dB
 *   Filter 1: ON LSC Fc 105 Hz Gain 7.1 dB Q 0.70
 *   Filter 2: ON PK Fc 119 Hz Gain -2.7 dB Q 0.23
 *
 * Filters that are switched off, of a kind not known here, or with numbers that make no
 * filter are left out. Null when the text holds no filter at all. A shelf without a Q
 * gets 0.707 (the plain shelf). Without a Preamp line the preamp is null: the caller
 * works out a safe one (safePreamp).
 */
export function parseEq(text: string): { preamp: number | null; filters: EqFilter[] } | null {
  let preamp: number | null = null
  const filters: EqFilter[] = []
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim()
    const pre = /^preamp\s*:\s*(-?[\d.,]+)\s*dB/i.exec(line)
    if (pre) {
      const v = number(pre[1])
      if (Number.isFinite(v)) preamp = Math.max(-30, Math.min(30, v))
      continue
    }
    const m = /^filter(?:\s+\d+)?\s*:\s*(ON|OFF)\s+([A-Z]+)\s+(.*)$/i.exec(line)
    if (!m || m[1].toUpperCase() !== 'ON') continue
    const type = TYPES[m[2].toUpperCase()]
    if (!type) continue
    const hz = number(/Fc\s+(-?[\d.,]+)\s*Hz/i.exec(m[3])?.[1])
    const gain = number(/Gain\s+(-?[\d.,]+)\s*dB/i.exec(m[3])?.[1])
    const qText = /\bQ\s+(-?[\d.,]+)/i.exec(m[3])?.[1]
    const q = qText == null ? (type === 'peak' ? NaN : Math.SQRT1_2) : number(qText)
    if (!(hz >= 10 && hz <= 24000) || !Number.isFinite(gain) || Math.abs(gain) > 30 || !(q >= 0.05 && q <= 50)) continue
    if (gain === 0) continue
    filters.push({ type, hz, gain, q })
    if (filters.length === EQ_MAX_FILTERS) break
  }
  return filters.length ? { preamp, filters } : null
}

/** A setting as text, the way it is read. */
export function formatEq(curve: EqCurve): string {
  const kind = { peak: 'PK', lowshelf: 'LSC', highshelf: 'HSC' } as const
  const lines = [`Preamp: ${curve.preamp.toFixed(1)} dB`]
  curve.filters.forEach((f, i) => lines.push(`Filter ${i + 1}: ON ${kind[f.type]} Fc ${Math.round(f.hz)} Hz Gain ${f.gain.toFixed(1)} dB Q ${f.q.toFixed(2)}`))
  return lines.join('\n')
}

export interface Biquad {
  /** Feedforward: b0, b1, b2. */
  b: [number, number, number]
  /** Feedback: a0, a1, a2. */
  a: [number, number, number]
}

/**
 * A filter's numbers at a sample rate (the Audio EQ Cookbook's). Null where the filter
 * cannot be made at that rate: its frequency is at or past half of it.
 */
export function biquad(f: EqFilter, rate: number): Biquad | null {
  if (!(f.hz > 0) || f.hz >= rate / 2 || !(f.q > 0)) return null
  const A = Math.pow(10, f.gain / 40)
  const w = (2 * Math.PI * f.hz) / rate
  const cos = Math.cos(w)
  const alpha = Math.sin(w) / (2 * f.q)
  if (f.type === 'peak') return { b: [1 + alpha * A, -2 * cos, 1 - alpha * A], a: [1 + alpha / A, -2 * cos, 1 - alpha / A] }
  const s = 2 * Math.sqrt(A) * alpha
  if (f.type === 'lowshelf')
    return {
      b: [A * (A + 1 - (A - 1) * cos + s), 2 * A * (A - 1 - (A + 1) * cos), A * (A + 1 - (A - 1) * cos - s)],
      a: [A + 1 + (A - 1) * cos + s, -2 * (A - 1 + (A + 1) * cos), A + 1 + (A - 1) * cos - s],
    }
  return {
    b: [A * (A + 1 + (A - 1) * cos + s), -2 * A * (A - 1 + (A + 1) * cos), A * (A + 1 + (A - 1) * cos - s)],
    a: [A + 1 - (A - 1) * cos + s, 2 * (A - 1 - (A + 1) * cos), A + 1 - (A - 1) * cos - s],
  }
}

/** What one filter does to a frequency, in dB. */
function gainAt(q: Biquad, hz: number, rate: number): number {
  const w = (2 * Math.PI * hz) / rate
  const c1 = Math.cos(w)
  const s1 = Math.sin(w)
  const c2 = Math.cos(2 * w)
  const s2 = Math.sin(2 * w)
  const nr = q.b[0] + q.b[1] * c1 + q.b[2] * c2
  const ni = -(q.b[1] * s1 + q.b[2] * s2)
  const dr = q.a[0] + q.a[1] * c1 + q.a[2] * c2
  const di = -(q.a[1] * s1 + q.a[2] * s2)
  return 10 * Math.log10((nr * nr + ni * ni) / (dr * dr + di * di))
}

/** What the filters together do to a frequency, in dB (the preamp not counted). */
export function filtersDb(filters: EqFilter[], hz: number, rate: number): number {
  let db = 0
  for (const f of filters) {
    const q = biquad(f, rate)
    if (q) db += gainAt(q, hz, rate)
  }
  return db
}

/** The frequencies a curve is looked at: from 20 Hz to 20 kHz, evenly by pitch. */
export function curveFrequencies(count = 160): number[] {
  return Array.from({ length: count }, (_, i) => 20 * Math.pow(1000, i / (count - 1)))
}

/** The most the filters add anywhere that is heard, in dB (0 when they only take away). */
export function peakDb(filters: EqFilter[], rate: number): number {
  let top = 0
  // Across the range, and at every filter's own frequency: a narrow peak (Q 50 is 2% of
  // its frequency wide) stands between two of the frequencies looked at, which are 1.75%
  // apart, and a setting with one was given 5 dB less room than it takes.
  for (const hz of [...curveFrequencies(400), ...filters.map((f) => f.hz)]) if (hz < rate / 2) top = Math.max(top, filtersDb(filters, hz, rate))
  return top
}

/**
 * The preamp that leaves room for what the filters add: as much down as they go up at
 * their highest, to a tenth of a dB (never up).
 */
export function safePreamp(filters: EqFilter[], rate = 48000): number {
  // (Less a millionth: at a filter's own frequency its gain is exactly what it says, give
  // or take the last digit of a float, and 6.000000000000001 dB was given 6.1 of room.)
  return -Math.ceil(peakDb(filters, rate) * 10 - 1e-6) / 10 || 0
}

/**
 * A preamp somebody gave (in a pasted setting, or kept from one): never more than leaves
 * room for what the filters add. The equalizer comes after the volume control, so a
 * setting that said "Preamp: 30 dB" with a filter of +30 was sixty decibels over
 * whatever the volume was set to, the moment it was used.
 */
export function boundedPreamp(given: number, filters: EqFilter[], rate = 48000): number {
  return Math.max(-30, Math.min(given, safePreamp(filters, rate)))
}

/** A setting read from a preference kept by an earlier visit (anything else: off). */
export function readEq(v: unknown): EqSetting {
  if (!v || typeof v !== 'object') return EQ_OFF
  const s = v as Partial<EqSetting>
  const filters = (Array.isArray(s.filters) ? s.filters : [])
    .filter((f): f is EqFilter => !!f && (f.type === 'peak' || f.type === 'lowshelf' || f.type === 'highshelf') && f.hz >= 10 && f.hz <= 24000 && Number.isFinite(f.gain) && Math.abs(f.gain) <= 30 && f.q >= 0.05 && f.q <= 50)
    .slice(0, EQ_MAX_FILTERS)
    .map((f) => ({ type: f.type, hz: f.hz, gain: f.gain, q: f.q }))
  if (!filters.length) return EQ_OFF
  const preamp = typeof s.preamp === 'number' && Number.isFinite(s.preamp) ? boundedPreamp(s.preamp, filters) : safePreamp(filters)
  return { on: s.on === true, preset: typeof s.preset === 'string' ? s.preset : 'custom', preamp, filters, ...(typeof s.name === 'string' && s.name ? { name: s.name.slice(0, 80) } : {}) }
}
