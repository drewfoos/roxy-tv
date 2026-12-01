// Headphone corrections from the AutoEq project (https://github.com/jaakkopasanen/AutoEq),
// measurements by oratory1990: each makes its headphone sound close to the Harman target.
// The numbers are AutoEq's "ParametricEQ" results, word for word. AutoEq has results for
// thousands of headphones (autoeq.app): any of them can be pasted into the equalizer.
//
// AutoEq is MIT licensed:
//
//   Copyright (c) 2018-2022 Jaakko Pasanen
//
//   Permission is hereby granted, free of charge, to any person obtaining a copy of this
//   software and associated documentation files (the "Software"), to deal in the Software
//   without restriction, including without limitation the rights to use, copy, modify,
//   merge, publish, distribute, sublicense, and/or sell copies of the Software, and to
//   permit persons to whom the Software is furnished to do so, subject to the following
//   conditions: The above copyright notice and this permission notice shall be included
//   in all copies or substantial portions of the Software.
//
//   THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED,
//   INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A
//   PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
//   HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF
//   CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE
//   OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
import { parseEq, type EqCurve } from './eq'

export interface EqPreset extends EqCurve {
  id: string
  /** The headphone. */
  name: string
}

/** Each preset as AutoEq publishes it. */
export const EQ_PRESET_TEXT: { id: string; name: string; text: string }[] = [
  {
    id: 'akg-k702',
    name: 'AKG K702',
    text: `Preamp: -6.1 dB
Filter 1: ON LSC Fc 105 Hz Gain 7.1 dB Q 0.70
Filter 2: ON PK Fc 119 Hz Gain -2.7 dB Q 0.23
Filter 3: ON PK Fc 9459 Hz Gain 3.2 dB Q 3.19
Filter 4: ON PK Fc 730 Hz Gain 3.2 dB Q 1.22
Filter 5: ON PK Fc 2241 Hz Gain -3.5 dB Q 3.80
Filter 6: ON HSC Fc 10000 Hz Gain -1.7 dB Q 0.70
Filter 7: ON PK Fc 3721 Hz Gain 3.4 dB Q 2.02
Filter 8: ON PK Fc 5483 Hz Gain -4.7 dB Q 4.79
Filter 9: ON PK Fc 2633 Hz Gain -2.0 dB Q 5.29
Filter 10: ON PK Fc 56 Hz Gain -0.6 dB Q 2.62`,
  },
  {
    id: 'sennheiser-hd-560s',
    name: 'Sennheiser HD 560S',
    text: `Preamp: -6.6 dB
Filter 1: ON LSC Fc 105 Hz Gain 9.0 dB Q 0.70
Filter 2: ON PK Fc 8983 Hz Gain 4.4 dB Q 2.63
Filter 3: ON PK Fc 54 Hz Gain -5.4 dB Q 0.48
Filter 4: ON PK Fc 1148 Hz Gain -1.5 dB Q 2.38
Filter 5: ON PK Fc 491 Hz Gain 0.6 dB Q 1.23
Filter 6: ON HSC Fc 10000 Hz Gain -3.9 dB Q 0.70
Filter 7: ON PK Fc 7451 Hz Gain 2.0 dB Q 3.91
Filter 8: ON PK Fc 4502 Hz Gain -1.7 dB Q 6.00
Filter 9: ON PK Fc 1937 Hz Gain 0.9 dB Q 3.93
Filter 10: ON PK Fc 5639 Hz Gain -0.9 dB Q 6.00`,
  },
  {
    id: 'sennheiser-hd-600',
    name: 'Sennheiser HD 600',
    text: `Preamp: -6.3 dB
Filter 1: ON LSC Fc 105 Hz Gain 6.5 dB Q 0.70
Filter 2: ON PK Fc 125 Hz Gain -2.7 dB Q 0.55
Filter 3: ON PK Fc 8445 Hz Gain 3.3 dB Q 1.61
Filter 4: ON PK Fc 522 Hz Gain 0.7 dB Q 1.02
Filter 5: ON PK Fc 1298 Hz Gain -1.2 dB Q 2.14
Filter 6: ON HSC Fc 10000 Hz Gain -3.1 dB Q 0.70
Filter 7: ON PK Fc 3158 Hz Gain -1.8 dB Q 3.67
Filter 8: ON PK Fc 2166 Hz Gain 0.9 dB Q 3.32
Filter 9: ON PK Fc 6639 Hz Gain 2.2 dB Q 5.82
Filter 10: ON PK Fc 5433 Hz Gain -1.2 dB Q 5.70`,
  },
  {
    id: 'sennheiser-hd-650',
    name: 'Sennheiser HD 650',
    text: `Preamp: -6.1 dB
Filter 1: ON LSC Fc 105 Hz Gain 6.4 dB Q 0.70
Filter 2: ON PK Fc 8800 Hz Gain 5.1 dB Q 1.42
Filter 3: ON PK Fc 118 Hz Gain -3.1 dB Q 0.50
Filter 4: ON PK Fc 37 Hz Gain 0.7 dB Q 3.96
Filter 5: ON PK Fc 3169 Hz Gain -1.7 dB Q 3.89
Filter 6: ON HSC Fc 10000 Hz Gain -2.1 dB Q 0.70
Filter 7: ON PK Fc 1227 Hz Gain -1.2 dB Q 2.53
Filter 8: ON PK Fc 2055 Hz Gain 1.2 dB Q 3.23
Filter 9: ON PK Fc 587 Hz Gain 0.4 dB Q 1.19
Filter 10: ON PK Fc 5332 Hz Gain -1.1 dB Q 5.75`,
  },
  {
    id: 'audio-technica-ath-m50x',
    name: 'Audio-Technica ATH-M50x',
    text: `Preamp: -3.1 dB
Filter 1: ON LSC Fc 105 Hz Gain 0.6 dB Q 0.70
Filter 2: ON PK Fc 156 Hz Gain -5.2 dB Q 0.73
Filter 3: ON PK Fc 326 Hz Gain 5.3 dB Q 1.59
Filter 4: ON PK Fc 7077 Hz Gain 2.8 dB Q 2.22
Filter 5: ON PK Fc 3483 Hz Gain 2.1 dB Q 5.82
Filter 6: ON HSC Fc 10000 Hz Gain -4.1 dB Q 0.70
Filter 7: ON PK Fc 45 Hz Gain -1.1 dB Q 1.90
Filter 8: ON PK Fc 66 Hz Gain 1.4 dB Q 3.59
Filter 9: ON PK Fc 787 Hz Gain -0.5 dB Q 1.79
Filter 10: ON PK Fc 1640 Hz Gain 0.9 dB Q 3.41`,
  },
  {
    id: 'sony-wh-1000xm4',
    name: 'Sony WH-1000XM4',
    text: `Preamp: -6.1 dB
Filter 1: ON LSC Fc 105 Hz Gain -4.2 dB Q 0.70
Filter 2: ON PK Fc 143 Hz Gain -5.2 dB Q 1.10
Filter 3: ON PK Fc 2289 Hz Gain 6.1 dB Q 1.57
Filter 4: ON PK Fc 56 Hz Gain 1.2 dB Q 1.19
Filter 5: ON PK Fc 5144 Hz Gain -3.2 dB Q 6.00
Filter 6: ON HSC Fc 10000 Hz Gain -1.0 dB Q 0.70
Filter 7: ON PK Fc 407 Hz Gain 1.7 dB Q 3.14
Filter 8: ON PK Fc 6715 Hz Gain 3.0 dB Q 5.99
Filter 9: ON PK Fc 1007 Hz Gain 1.0 dB Q 3.41
Filter 10: ON PK Fc 576 Hz Gain -1.2 dB Q 3.55`,
  },
]

export const EQ_PRESETS: EqPreset[] = EQ_PRESET_TEXT.map((p) => {
  const read = parseEq(p.text)!
  return { id: p.id, name: p.name, preamp: read.preamp ?? 0, filters: read.filters }
})

export const eqPreset = (id: string) => EQ_PRESETS.find((p) => p.id === id) ?? null
