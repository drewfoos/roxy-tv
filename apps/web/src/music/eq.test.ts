import { describe, expect, it } from 'vitest'
import { biquad, boundedPreamp, curveFrequencies, EQ_MAX_FILTERS, EQ_OFF, filtersDb, formatEq, parseEq, peakDb, readEq, safePreamp, type EqFilter } from './eq'
import { EQ_PRESET_TEXT, EQ_PRESETS, eqPreset } from './eqPresets'

const K702 = `Preamp: -6.1 dB
Filter 1: ON LSC Fc 105 Hz Gain 7.1 dB Q 0.70
Filter 2: ON PK Fc 119 Hz Gain -2.7 dB Q 0.23
Filter 3: ON PK Fc 9459 Hz Gain 3.2 dB Q 3.19`

describe('an equalizer setting as text', () => {
  it('is read as AutoEq and Equalizer APO write it', () => {
    expect(parseEq(K702)).toEqual({
      preamp: -6.1,
      filters: [
        { type: 'lowshelf', hz: 105, gain: 7.1, q: 0.7 },
        { type: 'peak', hz: 119, gain: -2.7, q: 0.23 },
        { type: 'peak', hz: 9459, gain: 3.2, q: 3.19 },
      ],
    })
  })

  it('leaves out what is switched off, unknown, or makes no filter', () => {
    const read = parseEq(
      [
        'some words first',
        'Filter 1: OFF PK Fc 100 Hz Gain 3 dB Q 1',
        'Filter 2: ON NO Fc 100 Hz Q 1', // a notch: not a kind known here
        'Filter 3: ON PK Fc 0 Hz Gain 3 dB Q 1',
        'Filter 4: ON PK Fc 100 Hz Gain 90 dB Q 1',
        'Filter 5: ON PK Fc 100 Hz Gain 3 dB', // a peak needs its Q
        'Filter 6: ON PK Fc 100 Hz Gain 0 dB Q 1', // does nothing
        'Filter 7: ON HSC Fc 8000 Hz Gain -2 dB', // a shelf without one is the plain shelf
        'filter: on pk fc 1000,5 hz gain 2,5 db q 1,41', // no number, small letters, commas
      ].join('\r\n'),
    )
    expect(read).toEqual({
      preamp: null,
      filters: [
        { type: 'highshelf', hz: 8000, gain: -2, q: Math.SQRT1_2 },
        { type: 'peak', hz: 1000.5, gain: 2.5, q: 1.41 },
      ],
    })
    expect(parseEq('Preamp: -3 dB\nnothing else')).toBeNull()
    expect(parseEq('')).toBeNull()
  })

  it('takes no more filters than a setting may have', () => {
    const many = Array.from({ length: 60 }, (_, i) => `Filter ${i + 1}: ON PK Fc ${100 + i} Hz Gain 1 dB Q 1`).join('\n')
    expect(parseEq(many)!.filters.length).toBe(EQ_MAX_FILTERS)
  })

  it('is written back the way it is read', () => {
    const read = parseEq(K702)!
    expect(parseEq(formatEq({ preamp: read.preamp!, filters: read.filters }))).toEqual(read)
  })
})

describe('what the filters do', () => {
  const at = (f: EqFilter, hz: number, rate = 48000) => filtersDb([f], hz, rate)

  it('a peak adds its gain at its frequency, and nothing far from it', () => {
    const peak: EqFilter = { type: 'peak', hz: 1000, gain: 6, q: 2 }
    for (const rate of [44100, 48000, 96000]) expect(at(peak, 1000, rate)).toBeCloseTo(6, 9)
    expect(at({ ...peak, gain: -4.5 }, 1000)).toBeCloseTo(-4.5, 9)
    expect(Math.abs(at(peak, 50))).toBeLessThan(0.05)
    expect(Math.abs(at(peak, 15000))).toBeLessThan(0.05)
    // A higher Q is a narrower peak.
    expect(at({ ...peak, q: 5 }, 1300)).toBeLessThan(at({ ...peak, q: 1 }, 1300))
  })

  it('a low shelf adds its gain below, half of it at its frequency, nothing above', () => {
    const shelf: EqFilter = { type: 'lowshelf', hz: 105, gain: 7.1, q: 0.7 }
    expect(at(shelf, 2)).toBeCloseTo(7.1, 2)
    expect(at(shelf, 105)).toBeCloseTo(3.55, 9)
    expect(Math.abs(at(shelf, 8000))).toBeLessThan(0.01)
  })

  it('a high shelf adds its gain above, half of it at its frequency, nothing below', () => {
    const shelf: EqFilter = { type: 'highshelf', hz: 10000, gain: -1.7, q: 0.7 }
    expect(at(shelf, 23900)).toBeCloseTo(-1.7, 2)
    expect(at(shelf, 10000)).toBeCloseTo(-0.85, 9)
    expect(Math.abs(at(shelf, 100))).toBeLessThan(0.01)
  })

  it('a filter at or past half the sample rate is not made', () => {
    const high: EqFilter = { type: 'peak', hz: 23000, gain: 6, q: 1 }
    expect(biquad(high, 48000)).not.toBeNull()
    expect(biquad(high, 44100)).toBeNull()
    expect(biquad({ ...high, hz: 22050 }, 44100)).toBeNull()
    expect(filtersDb([high], 1000, 44100)).toBe(0)
  })

  it('filters add up', () => {
    const a: EqFilter = { type: 'peak', hz: 500, gain: 3, q: 1 }
    const b: EqFilter = { type: 'lowshelf', hz: 200, gain: -2, q: 0.7 }
    expect(filtersDb([a, b], 400, 48000)).toBeCloseTo(at(a, 400) + at(b, 400), 9)
  })

  it('the curve is looked at from 20 Hz to 20 kHz, evenly by pitch', () => {
    const f = curveFrequencies(4)
    expect(f.map((x) => Math.round(x))).toEqual([20, 200, 2000, 20000])
  })
})

describe('room for what the filters add', () => {
  it('is as much down as they go up at their highest', () => {
    expect(safePreamp([{ type: 'peak', hz: 1000, gain: 6, q: 2 }])).toBe(-6)
    expect(safePreamp([{ type: 'peak', hz: 1000, gain: -6, q: 2 }])).toBe(0) // only taking away needs none
    expect(Object.is(safePreamp([]), 0)).toBe(true)
    expect(peakDb([{ type: 'lowshelf', hz: 100, gain: 5, q: 0.7 }], 48000)).toBeCloseTo(5, 1)
  })

  // The proof that these are the filters AutoEq means: AutoEq gives each headphone the
  // preamp that makes room for its own filters' highest point, and the highest point
  // worked out here is that number, for every preset.
  it('comes out as AutoEq\'s own preamp for each of its headphones', () => {
    expect(EQ_PRESETS.length).toBeGreaterThanOrEqual(6)
    for (const p of EQ_PRESETS) {
      expect(p.filters.length).toBe(10)
      for (const rate of [44100, 48000, 96000]) expect(Math.abs(peakDb(p.filters, rate) + p.preamp), `${p.name} at ${rate}`).toBeLessThan(0.06)
    }
  })
})

describe('the presets', () => {
  it('are AutoEq\'s results word for word, each read whole', () => {
    for (const p of EQ_PRESET_TEXT) {
      const read = parseEq(p.text)!
      expect(read.preamp).not.toBeNull()
      expect(read.filters.length).toBe(p.text.split('\n').filter((l) => l.startsWith('Filter')).length)
      expect(eqPreset(p.id)).toEqual({ id: p.id, name: p.name, preamp: read.preamp, filters: read.filters })
    }
    expect(eqPreset('akg-k702')!.filters[0]).toEqual({ type: 'lowshelf', hz: 105, gain: 7.1, q: 0.7 })
    expect(eqPreset('akg-k702')!.preamp).toBe(-6.1)
    expect(new Set(EQ_PRESETS.map((p) => p.id)).size).toBe(EQ_PRESETS.length)
    expect(eqPreset('nope')).toBeNull()
  })
})

describe('a setting kept by an earlier visit', () => {
  it('is read back, and anything else is "off"', () => {
    const kept = { on: true, preset: 'custom', name: 'Mine', preamp: -3, filters: [{ type: 'peak', hz: 1000, gain: 3, q: 1 }] }
    expect(readEq(JSON.parse(JSON.stringify(kept)))).toEqual(kept)
    expect(readEq(null)).toBe(EQ_OFF)
    expect(readEq('on')).toBe(EQ_OFF)
    expect(readEq({ on: true, filters: [] })).toBe(EQ_OFF)
    expect(readEq({ on: true, filters: 'x' })).toBe(EQ_OFF)
  })

  it('drops filters that are none, and makes room where no preamp was kept', () => {
    const read = readEq({ on: 'yes', preset: 7, preamp: 'loud', filters: [{ type: 'peak', hz: 1000, gain: 4, q: 1 }, { type: 'bell', hz: 1000, gain: 4, q: 1 }, { type: 'peak', hz: 1e9, gain: 4, q: 1 }, null] })
    expect(read).toEqual({ on: false, preset: 'custom', preamp: -4, filters: [{ type: 'peak', hz: 1000, gain: 4, q: 1 }] })
    expect(readEq({ on: true, preamp: -99, filters: [{ type: 'peak', hz: 1000, gain: 4, q: 1 }] }).preamp).toBe(-30)
  })
})

describe('a preamp somebody gave', () => {
  const loud: EqFilter[] = [{ type: 'peak', hz: 1000, gain: 30, q: 0.05 }]
  const mild: EqFilter[] = [{ type: 'peak', hz: 1000, gain: 4, q: 1 }]

  it('is never more than leaves room for the filters: the equalizer comes after the volume control', () => {
    // "Preamp: 30 dB" with a +30 dB filter was sixty decibels over whatever the volume was set to.
    expect(boundedPreamp(30, loud)).toBe(safePreamp(loud))
    expect(boundedPreamp(30, loud) + peakDb(loud, 48000)).toBeLessThanOrEqual(0.05)
    expect(boundedPreamp(0, mild)).toBe(-4)
    expect(boundedPreamp(6, [])).toBe(0) // no filters: nothing to make room for, and nothing added
  })

  it('may be lower than that (a quieter setting is the listener\'s to choose), down to -30', () => {
    expect(boundedPreamp(-10, mild)).toBe(-10)
    expect(boundedPreamp(-99, mild)).toBe(-30)
  })

  it('is bounded when a kept setting is read back, too', () => {
    const kept = readEq({ on: true, preset: 'custom', preamp: 30, filters: loud })
    expect(kept.preamp).toBe(safePreamp(loud))
    expect(readEq({ on: true, preset: 'custom', preamp: -7, filters: mild }).preamp).toBe(-7)
  })
})
