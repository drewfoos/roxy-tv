// The equalizer's part of the playback settings: a headphone's correction picked from a
// short list (the AutoEq project's results), or any AutoEq / Equalizer APO setting pasted
// in, with a drawing of what it does to the sound.
import { useMemo, useState } from 'react'
import { boundedPreamp, curveFrequencies, filtersDb, parseEq, safePreamp, type EqSetting } from './eq'
import { EQ_PRESETS, eqPreset } from './eqPresets'
import { musicPrefs } from './prefs'
import { usePrefs } from './usePrefs'

/** What a setting is called where it is shown. */
export function eqName(eq: EqSetting): string {
  if (!eq.filters.length) return 'None'
  return eqPreset(eq.preset)?.name ?? eq.name ?? 'Pasted setting'
}

/** The line that says what the equalizer does to the song playing. */
export function eqFact(eq: EqSetting, active: boolean): string {
  if (!eq.on || !eq.filters.length) return 'Off'
  if (!active) return `${eqName(eq)} (not in use: this browser gives no access to the sound)`
  return `${eqName(eq)}, ${eq.filters.length} filters, preamp ${eq.preamp.toFixed(1)} dB`
}

const W = 300
const H = 96
const FREQS = curveFrequencies(120)

/** The curve as an SVG path: 20 Hz at the left, 20 kHz at the right, 0 dB across the middle. */
export function curvePath(eq: EqSetting, rate: number, span: number): string {
  return FREQS.map((hz, i) => {
    const db = hz < rate / 2 ? filtersDb(eq.filters, hz, rate) : 0
    const x = (i / (FREQS.length - 1)) * W
    const y = H / 2 - (Math.max(-span, Math.min(span, db)) / span) * (H / 2 - 4)
    return `${i ? 'L' : 'M'}${x.toFixed(1)} ${y.toFixed(1)}`
  }).join(' ')
}

/** How many dB the drawing shows up and down: 12, or more for a setting that goes further. */
export function curveSpan(eq: EqSetting, rate: number): number {
  let most = 0
  for (const hz of FREQS) if (hz < rate / 2) most = Math.max(most, Math.abs(filtersDb(eq.filters, hz, rate)))
  return most <= 12 ? 12 : Math.ceil(most / 6) * 6
}

/**
 * The equalizer's page of the playback settings: off, a headphone from the list, or a
 * pasted setting; the curve of the one in use; and where to paste another.
 */
export function EqSettings({ rate, active, onBack }: { rate: number | null; active: boolean; onBack: () => void }) {
  const eq = usePrefs().eq
  const [pasting, setPasting] = useState(false)
  const [text, setText] = useState('')
  const [problem, setProblem] = useState('')
  const at = rate ?? 48000
  const span = useMemo(() => curveSpan(eq, at), [eq, at])
  const path = useMemo(() => curvePath(eq, at, span), [eq, at, span])
  const has = eq.filters.length > 0
  const on = eq.on && has
  // A pasted setting is kept, and stays in the list, while no headphone is picked over it.
  const pasted = has && !eqPreset(eq.preset)

  const use = () => {
    const read = parseEq(text)
    if (!read) return setProblem('No filters were found in that text. A line of a setting reads like "Filter 1: ON PK Fc 105 Hz Gain -2.7 dB Q 0.70".')
    musicPrefs.set({ eq: { on: true, preset: 'custom', name: 'Pasted setting', preamp: read.preamp == null ? safePreamp(read.filters, at) : boundedPreamp(read.preamp, read.filters, at), filters: read.filters } })
    setText('')
    setProblem('')
    setPasting(false)
  }
  const option = (key: string, label: string, hint: string, chosen: boolean, pick: () => void) => (
    <button key={key} type="button" role="radio" aria-checked={chosen} className={chosen ? 'on' : ''} onClick={pick}>
      <b>{label}</b>
      <span>{hint}</span>
    </button>
  )

  return (
    <div className="mequal">
      <button type="button" className="mequal__back" onClick={onBack}>
        <span aria-hidden="true">‹</span> Playback settings
      </button>
      <h3>Equalizer</h3>
      <div className="mset__options" role="radiogroup" aria-label="Equalizer">
        {option('none', 'Off', 'The sound as it is', !on, () => musicPrefs.set({ eq: { ...eq, on: false } }))}
        {EQ_PRESETS.map((p) => option(p.id, p.name, '', on && eq.preset === p.id, () => musicPrefs.set({ eq: { on: true, preset: p.id, preamp: p.preamp, filters: p.filters } })))}
        {pasted && option('custom', eq.name ?? 'Pasted setting', `${eq.filters.length} filters`, on, () => musicPrefs.set({ eq: { ...eq, on: true } }))}
      </div>
      {on && (
        <>
          <svg className="mequal__curve" viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`What the equalizer does from 20 Hz to 20 kHz, within ${span} dB up and down`}>
            <line x1="0" y1={H / 2} x2={W} y2={H / 2} />
            <path d={path} />
            <text x="2" y={H - 3}>20 Hz</text>
            <text x={W - 2} y={H - 3} textAnchor="end">20 kHz</text>
            <text x="2" y="10">+{span} dB</text>
          </svg>
          <p className="mequal__note">
            {eqName(eq)}: {eq.filters.length} filters, preamp {eq.preamp.toFixed(1)} dB (the room the filters need, so that nothing clips).
            {!active && rate != null && ' This browser gives no access to the sound, so it cannot be used here.'}
          </p>
        </>
      )}
      {pasting ? (
        <div className="mequal__paste">
          <textarea aria-label="An equalizer setting" rows={6} spellCheck={false} placeholder={'Preamp: -6.1 dB\nFilter 1: ON LSC Fc 105 Hz Gain 7.1 dB Q 0.70\nFilter 2: ON PK Fc 119 Hz Gain -2.7 dB Q 0.23'} value={text} onChange={(e) => { setText(e.target.value); setProblem('') }} />
          {problem && <p className="mequal__problem" role="alert">{problem}</p>}
          <div className="mequal__row">
            <button type="button" className="btn btn--ghost" onClick={() => { setPasting(false); setProblem('') }}>
              Cancel
            </button>
            <button type="button" className="btn" disabled={!text.trim()} onClick={use}>
              Use it
            </button>
          </div>
        </div>
      ) : (
        <button type="button" className="mequal__more" onClick={() => setPasting(true)}>
          Paste a setting for other headphones
        </button>
      )}
      <p className="mequal__from">
        The headphone corrections are the AutoEq project's (measurements by oratory1990). It has one for most headphones at autoeq.app: its "Parametric EQ" text can be pasted here, and so can an Equalizer APO setting.
      </p>
    </div>
  )
}
