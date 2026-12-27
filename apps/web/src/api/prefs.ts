// Playback preferences for this browser, one set per profile (the phone keeps the same
// set in its DataStore; neither syncs to the server). One listener set so pages and the
// player re-render on change, and a one-time migration of the old `roxy.autoplay` key.
import { useSyncExternalStore } from 'react'
import { CONVERSIONS, rateLabel, streamKbps, type QualityChoice } from '../player/quality'
import { session } from './session'

export type SubMode = 'signs' | 'foreign' | 'full' | 'none'
/** The qualities the web player can be given (its own menu and the apps offer the same): what the line has room for, the file as it is, or a conversion lighter than it. */
export type QualityPref = QualityChoice

export interface Prefs {
  /** ISO 639-2 of the audio to pick when a title has more than one. */
  audioLang: string
  /** ISO 639-2 of the subtitles to pick. */
  subLang: string
  subMode: SubMode
  quality: QualityPref
  autoSkip: boolean
  /** Seconds the Skip button stays; 0 = the whole intro / outro. */
  skipWindowSec: number
  autoplay: boolean
}

export const DEFAULT_PREFS: Prefs = { audioLang: 'eng', subLang: 'eng', subMode: 'full', quality: 'auto', autoSkip: false, skipWindowSec: 20, autoplay: true }

export const SUB_MODES: { id: SubMode; label: string; hint: string }[] = [
  { id: 'signs', label: 'Signs & songs with a dub', hint: 'Full subtitles with the original audio; only signs and songs when you watch a dub' },
  { id: 'foreign', label: 'Foreign audio only', hint: 'Subtitles only when the audio is not in your language' },
  { id: 'full', label: 'Always full dialogue', hint: 'Every line, whatever the audio' },
  { id: 'none', label: 'Off', hint: 'No subtitles until you turn them on in the player' },
]

export const QUALITY_PREFS: { id: QualityPref; label: string }[] = [
  { id: 'auto', label: 'Auto (the best your connection has room for)' },
  { id: 'original', label: 'Best (the file as it is)' },
  // A ceiling: a file that takes no more of the line plays as it is (the player's `played`),
  // so 4K and 1440p change something for very heavy files only.
  ...CONVERSIONS.map((c) => ({ id: c.id, label: `${c.label}, up to ${rateLabel(streamKbps(c))}` })),
]

export const SKIP_WINDOWS: { id: number; label: string }[] = [
  { id: 5, label: '5 seconds' },
  { id: 10, label: '10 seconds' },
  { id: 15, label: '15 seconds' },
  { id: 20, label: '20 seconds' },
  { id: 30, label: '30 seconds' },
  { id: 0, label: 'Whole intro / outro' },
]

/**
 * A saved quality as one of the choices. The settings page used to save a picked height as
 * text ("720"), which the player took for no choice at all: it is read as what was meant.
 * What is no choice is Auto.
 */
export function qualityPref(saved: unknown): QualityPref {
  if (typeof saved !== 'number' && typeof saved !== 'string') return 'auto'
  return QUALITY_PREFS.find((q) => String(q.id) === String(saved))?.id ?? 'auto'
}

// KEY alone is the set this browser had before each profile got its own
// (`roxy.prefs.<profile id>`): a profile starts from it until its first change, so nobody
// lost their settings, and a login with no profile picked still uses it.
const KEY = 'roxy.prefs'
const keyFor = (profile: string | null) => (profile ? `${KEY}.${profile}` : KEY)
/**
 * What a saved set was saved as (`v` in it). 4 (2026-12-26): the quality starts at Auto. The
 * default was "Best" before, and every save carried it, so one of before is read as Auto (at
 * home that is the file itself too).
 */
const SAVED_AS = 4
const listeners = new Set<() => void>()
let cached: Prefs | undefined
let cachedFor: string | null = null // the profile `cached` belongs to

function read(): Prefs {
  const profile = session.get()?.profileId ?? null
  if (cached && cachedFor === profile) return cached
  let p: Prefs = { ...DEFAULT_PREFS }
  try {
    const own = profile ? localStorage.getItem(keyFor(profile)) : null
    const raw = own ?? localStorage.getItem(KEY)
    let savedAs = SAVED_AS
    if (raw) {
      const { v, ...saved } = JSON.parse(raw) as Partial<Prefs> & { v?: number }
      p = { ...p, ...saved }
      savedAs = v ?? 1
    }
    else if (localStorage.getItem('roxy.autoplay') === 'off') p.autoplay = false
    p.quality = qualityPref(p.quality)
    if (savedAs < 4 && p.quality === 'original') p.quality = 'auto'
    // Defaults that changed: every save stores the whole set, so a save made before carried
    // the old default. v2 (2026-10-28): full subtitles. v3 (2026-11-08): the Skip button
    // stays 20 s, not 15 (a saved 15 was the old default; any other choice is kept).
    // A profile's own set was saved after these (reading comes first, and moves them).
    const v = Number(localStorage.getItem('roxy.prefs.v')) || 1
    if (v < 3 && !own) {
      if (v < 2) p.subMode = 'full'
      if (p.skipWindowSec === 15) p.skipWindowSec = 20
      localStorage.setItem('roxy.prefs.v', '3')
      if (raw) localStorage.setItem(KEY, JSON.stringify({ ...p, v: SAVED_AS }))
    }
  } catch {
    /* defaults */
  }
  cached = p
  cachedFor = profile
  return p
}

// Another profile (or signing out) is another set: the pages showing one re-read.
session.subscribe(() => {
  if ((session.get()?.profileId ?? null) !== cachedFor) listeners.forEach((l) => l())
})

export const prefs = {
  get: read,
  set(patch: Partial<Prefs>) {
    cached = { ...read(), ...patch }
    try {
      localStorage.setItem(keyFor(cachedFor), JSON.stringify({ ...cached, v: SAVED_AS }))
    } catch {
      /* private mode */
    }
    listeners.forEach((l) => l())
  },
  subscribe(l: () => void) {
    listeners.add(l)
    return () => {
      listeners.delete(l)
    }
  },
}

export function usePrefs(): Prefs {
  return useSyncExternalStore(prefs.subscribe, prefs.get, prefs.get)
}

/** Two-letter codes some files carry, folded to the three-letter ones the picker uses. */
const ISO1: Record<string, string> = { en: 'eng', ja: 'jpn', es: 'spa', fr: 'fra', de: 'deu', pt: 'por', it: 'ita', ru: 'rus', ko: 'kor', zh: 'zho', ar: 'ara', hi: 'hin', pl: 'pol', tr: 'tur', nl: 'nld', sv: 'swe' }
export function lang3(code: string | undefined | null): string {
  const c = (code ?? '').toLowerCase().split('-')[0]
  if (!c || c === 'und') return ''
  if (c.length === 2) return ISO1[c] ?? c
  if (c === 'jap') return 'jpn'
  if (c === 'ger') return 'deu'
  if (c === 'fre') return 'fra'
  if (c === 'chi') return 'zho'
  if (c === 'dut') return 'nld'
  return c
}

/** The languages the pickers offer: the usual anime set first, then more. */
export const LANGUAGES: { code: string; name: string }[] = [
  { code: 'eng', name: 'English' },
  { code: 'jpn', name: 'Japanese' },
  { code: 'spa', name: 'Spanish' },
  { code: 'por', name: 'Portuguese' },
  { code: 'fra', name: 'French' },
  { code: 'deu', name: 'German' },
  { code: 'ita', name: 'Italian' },
  { code: 'rus', name: 'Russian' },
  { code: 'kor', name: 'Korean' },
  { code: 'zho', name: 'Chinese' },
  { code: 'ara', name: 'Arabic' },
  { code: 'hin', name: 'Hindi' },
  { code: 'pol', name: 'Polish' },
  { code: 'tur', name: 'Turkish' },
  { code: 'nld', name: 'Dutch' },
  { code: 'swe', name: 'Swedish' },
  { code: 'tha', name: 'Thai' },
  { code: 'vie', name: 'Vietnamese' },
  { code: 'ind', name: 'Indonesian' },
  { code: 'tam', name: 'Tamil' },
  { code: 'tel', name: 'Telugu' },
]
