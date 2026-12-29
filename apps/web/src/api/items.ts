// Item helpers shared by every page, mirroring the Android app's Item extensions so the
// two clients read a title the same way.
import { lang3 } from './prefs'
import type { Item, MediaSource, MediaStream } from './types'

export const isEpisode = (it: Item) => it.type === 'episode'
export const isSeries = (it: Item) => it.type === 'series'
export const isMovie = (it: Item) => it.type === 'movie'

export const isPlayable = (it: Item) => (it.hasMedia ?? true) && it.availability !== 'missing' && it.availability !== 'unaired'

export function primarySource(it: Item): MediaSource | undefined {
  const s = it.mediaSources ?? []
  return s.find((x) => x.isPrimary) ?? s[0]
}


/** "S1 E3" for episodes ("S1" when the episode number is unknown), "" otherwise. */
export function episodeCode(it: Item): string {
  if (!isEpisode(it)) return ''
  const e = it.indexAired ?? it.indexAbsolute
  const s = it.seasonAired ?? 0
  return e != null ? `S${s} E${e}` : `S${s}`
}

/** "E3" style number for the episode page header. */
export function episodeNumber(it: Item): string | null {
  const e = it.indexAired ?? it.indexAbsolute
  return e != null ? `E${e}` : null
}

/** Whole minutes, or null when unknown. */
export function runtimeMinutes(it: Item): number | null {
  const ms = it.runtimeMs ?? primarySource(it)?.durationMs ?? 0
  if (ms <= 0) return null
  const m = Math.round(ms / 60000)
  return m > 0 ? m : null
}

/** "1h 42m" / "24m". */
export function runtimeLabel(it: Item): string | null {
  const m = runtimeMinutes(it)
  if (m == null) return null
  return m >= 60 ? `${Math.floor(m / 60)}h ${m % 60}m` : `${m}m`
}

/** 0..1 for a resumable position, 1 when played, null otherwise (the bar under a thumb). */
export function progressFraction(it: Item): number | null {
  const ud = it.userData
  if (!ud) return null
  const len = it.runtimeMs ?? primarySource(it)?.durationMs ?? 0
  if (ud.positionMs > 0 && len > 0) return Math.min(1, Math.max(0, ud.positionMs / len))
  return ud.played ? 1 : null
}

/** "12m left" for a resumable episode. */
export function timeLeftLabel(it: Item): string | null {
  const ud = it.userData
  const len = it.runtimeMs ?? primarySource(it)?.durationMs ?? 0
  if (!ud || ud.positionMs <= 0 || len <= ud.positionMs) return null
  return `${Math.max(1, Math.floor((len - ud.positionMs) / 60000) + 1)}m left`
}

/** Continue Watching's tag (as in the apps): "23m left" part-way, the length ("24m") when not started. */
export function minutesLabel(it: Item): string | null {
  const len = it.runtimeMs ?? primarySource(it)?.durationMs ?? 0
  if (len <= 0) return null
  const pos = it.userData?.positionMs ?? 0
  if (pos > 0) return `${Math.max(1, Math.round((len - pos) / 60000))}m left`
  return `${Math.round(len / 60000)}m`
}

export function languageName(code: string): string {
  // A subtitle whose name has a language's place filled with a word nothing reads ("cz"
  // before it was known, "xx"): ISO's "uncoded languages", in some language, not the viewer's.
  if (code.toLowerCase() === 'mis') return 'Other language'
  try {
    const n = new Intl.DisplayNames(['en'], { type: 'language' }).of(code.length === 3 ? iso3to2(code) : code)
    return n && n.toLowerCase() !== code.toLowerCase() ? n : code.toUpperCase()
  } catch {
    return code.toUpperCase()
  }
}

const ISO3: Record<string, string> = { eng: 'en', jpn: 'ja', ger: 'de', deu: 'de', fre: 'fr', fra: 'fr', spa: 'es', ita: 'it', por: 'pt', kor: 'ko', chi: 'zh', zho: 'zh', rus: 'ru', ara: 'ar', hin: 'hi', pol: 'pl', dut: 'nl', nld: 'nl', swe: 'sv', tur: 'tr', tha: 'th', vie: 'vi', ind: 'id', ukr: 'uk', ces: 'cs', cze: 'cs', hun: 'hu', fin: 'fi', dan: 'da', nor: 'no', ell: 'el', gre: 'el', heb: 'he', ron: 'ro', rum: 'ro' }
function iso3to2(code: string): string {
  return ISO3[code.toLowerCase()] ?? code
}

/**
 * "Dub | Sub" from the audio tracks: English plus another language = Dub | Sub, another
 * language only = Sub, English only = Dub (anime). Other titles list the language names.
 */
export function audioBadge(it: Item | null | undefined): string | null {
  if (!it) return null
  const fromServer = (it.audioLanguages ?? []).map((l) => l.toLowerCase())
  const streams = primarySource(it)?.streams ?? []
  const langs = (fromServer.length ? fromServer : streams.filter((s) => s.type === 'audio').map((s) => (s.language ?? '').toLowerCase()).filter(Boolean)).filter((l) => l !== 'und')
  const uniq = Array.from(new Set(langs))
  if (!uniq.length) return null
  const eng = uniq.some((l) => l === 'eng' || l === 'en')
  const other = uniq.some((l) => l !== 'eng' && l !== 'en')
  const anime = it.isAnime || (it.genres ?? []).some((g) => g.toLowerCase() === 'anime')
  if (anime) {
    if (eng && other) return 'Dub | Sub'
    if (other) return 'Sub'
    return 'Dub'
  }
  return uniq.slice(0, 3).map(languageName).join(', ')
}

/** TV and MPAA ratings folded into Crunchyroll's short labels. */
/**
 * The rating as the board issued it (TV-Y7, TV-14, PG-13), not folded into short badges:
 * "ALL" for TV-Y7 claimed a 7+ show was for everyone. Only spelling is tidied.
 */
export function ageLabel(rating: string): string {
  const r = rating.trim().toUpperCase().replace(/^US-/, '')
  if (r === 'PG13') return 'PG-13'
  if (r === 'NC17') return 'NC-17'
  return r.startsWith('TV') || ['G', 'PG', 'PG-13', 'R', 'NC-17', 'NR'].includes(r) ? r : rating.trim()
}

export const yearOf = (it: Item): number | null => it.year ?? (it.premiered ? Number(it.premiered.slice(0, 4)) || null : null)

/**
 * The subtitle track shown by itself, or null: one in the viewer's language (the detected
 * language over the tag), else one of no known language, never one in another language
 * (Kodi's rule since 2025: a French track turned on over a missing English one is worse
 * than none; Drew: never French). Among those: dialogue, then dialogue for the hard of
 * hearing (flagged, or SDH / CC / HI in its title: it was left to the order, and the first
 * of the two won), then signs & songs or forced; then styled (ASS/SSA) before plain, then
 * a track titled as full dialogue, then the default flag, then the file's order. An SDH
 * track that is the only one in the language is still shown. Language came after styled
 * here, so a French ASS track beat the viewer's English .srt (Vinland Saga S02E02/E03
 * opened in French); the Android app ranks language first too. [anyLanguage]: another
 * language last instead of never (the track C turns on when the viewer asks for subtitles
 * and none is in their language). With no language wanted, the language plays no part.
 * Languages are compared as lang3 folds them: a file says "ger", "fre", "dut", "chi" or
 * two letters where the preference says "deu", "fra", "nld", "zho".
 */
export function pickSubtitle(source: MediaSource | undefined, wantLang = 'eng', anyLanguage = false): MediaStream | null {
  const want = lang3(wantLang)
  const lang = (s: MediaStream) => lang3(s.detectedLanguage || s.language)
  const langRank = (s: MediaStream) => (!want ? 0 : lang(s) === want ? 2 : !lang(s) ? 1 : 0)
  const subs = (source?.streams ?? []).filter((s) => s.type === 'subtitle' && s.isTextFormat && (!want || anyLanguage || langRank(s) > 0))
  const ranks = (s: MediaStream) => [
    langRank(s),
    s.isForced || SIGNS_TITLE.test(s.title ?? '') ? 0 : forHearing(s) ? 1 : 2,
    s.codec === 'ass' || s.codec === 'ssa' ? 1 : 0,
    FULL_TITLE.test(s.title ?? '') ? 1 : 0,
    s.isDefault ? 1 : 0,
  ]
  const before = (a: MediaStream, b: MediaStream) => {
    const x = ranks(a)
    const y = ranks(b)
    for (let i = 0; i < x.length; i++) if (x[i] !== y[i]) return y[i] - x[i]
    return 0
  }
  return subs.slice().sort(before)[0] ?? null
}

/**
 * The audio track a title starts on when none was chosen: mpv's own choice, which is the
 * Android app's (MpvTracks.audioMpvOpens): one in the viewer's language, then the one the
 * file flags as default, then the file's order. The first track in the language used to
 * win, else the file's first, so an audio description listed before the main mix (it is
 * not the default) started, and with nothing in the viewer's language the first track
 * played, not the file's default. A track with no language is never "in" one.
 */
export function pickAudio(tracks: MediaStream[], wantLang = 'eng'): MediaStream | null {
  const want = lang3(wantLang)
  const rank = (t: MediaStream) => [want && lang3(t.language) === want ? 0 : 1, t.isDefault ? 0 : 1]
  let best: MediaStream | null = null
  for (const t of tracks) {
    if (!best) best = t
    else {
      const [a, b] = [rank(t), rank(best)]
      if (a[0] < b[0] || (a[0] === b[0] && a[1] < b[1])) best = t
    }
  }
  return best
}

/** A commentary, or a description for the blind: in the film's language, and not its sound. */
const BESIDE_THE_FILM = /comment|descri/i

/**
 * The track among `tracks` that is the sound `heard` in another file of the same video: its
 * language and title, else its language (releases name the same dub differently), never a
 * commentary unless that is what was heard. Null: there is none, or its language is not
 * known. The app's soundLike.
 */
export function soundLike(heard: MediaStream, tracks: MediaStream[]): MediaStream | null {
  const lang = lang3(heard.language)
  if (!lang || lang === 'und') return null
  const same = tracks.filter((t) => lang3(t.language) === lang)
  return same.find((t) => (t.title ?? '') === (heard.title ?? '')) ?? same.find((t) => !BESIDE_THE_FILM.test(t.title ?? '')) ?? null
}

// A signs & songs track goes by many names: "Signs/Songs", "Forced", "[FOR DUB]",
// "English [ForcedNarrative]", "Dubtitles" (the Android app's list, MpvTracks.signsRegex).
const SIGNS_TITLE = /\b(signs?|songs?|s&s|forced\w*|for dub|dubtitles?)\b/i
// A track for the deaf and hard of hearing, by its title (MpvTracks.hearingRegex in the app).
const HEARING_TITLE = /\b(sdh|cc|hi|hearing[ -]?impaired|closed captions?)\b/i
const forHearing = (s: MediaStream) => !!s.isHearingImpaired || HEARING_TITLE.test(s.title ?? '')
// A track named as the whole dialogue (MpvTracks.fullRegex in the app).
const FULL_TITLE = /\b(full|dialog(ue)?|complete)\b/i

/**
 * The signs & songs track for a dub in the viewer's language: flagged forced, or named
 * like one, in the wanted language (an untagged one only when no track has the language);
 * styled first. Null when the file has none: full dialogue is never a stand-in, the caller
 * turns subtitles off. The same rule as the Android app's chooseSubtitle.
 */
export function pickSignsSubtitle(source: MediaSource | undefined, wantLang = 'eng'): MediaStream | null {
  const subs = (source?.streams ?? []).filter((s) => s.type === 'subtitle' && s.isTextFormat)
  const want = lang3(wantLang)
  const lang = (s: MediaStream) => lang3(s.detectedLanguage || s.language)
  const mine = subs.filter((s) => want && lang(s) === want)
  const pool = (mine.length ? mine : subs.filter((s) => !lang(s))).filter((s) => s.isForced || SIGNS_TITLE.test(s.title ?? ''))
  const score = (s: MediaStream) => (s.codec === 'ass' || s.codec === 'ssa' ? 5 : 0) + (s.isDefault ? 1 : 0)
  return pool.slice().sort((a, b) => score(b) - score(a))[0] ?? null
}

/**
 * The forced track for audio already in the viewer's language ("only with foreign audio"):
 * flagged forced, in the wanted language (an untagged one only when no track has the
 * language), styled first. Null when there is none: the caller turns subtitles off. The
 * Android app's rule (chooseSubtitle with a dub, in "foreign" mode).
 */
export function pickForcedSubtitle(source: MediaSource | undefined, wantLang = 'eng'): MediaStream | null {
  const subs = (source?.streams ?? []).filter((s) => s.type === 'subtitle' && s.isTextFormat)
  const want = lang3(wantLang)
  const lang = (s: MediaStream) => lang3(s.detectedLanguage || s.language)
  const mine = subs.filter((s) => want && lang(s) === want)
  const pool = (mine.length ? mine : subs.filter((s) => !lang(s))).filter((s) => s.isForced)
  const score = (s: MediaStream) => (s.codec === 'ass' || s.codec === 'ssa' ? 5 : 0) + (s.isDefault ? 1 : 0)
  return pool.slice().sort((a, b) => score(b) - score(a))[0] ?? null
}

/**
 * A show's episodes in the order they are watched: the server's (each episode's
 * watchOrder: the season list read from the top, so after a season's last episode come
 * the OVAs that came out before the next season, not that season's first). Where an
 * episode has no place (an older server): by season with the specials (season 0) last,
 * then by number, for all of them.
 */
export function sortEpisodes(eps: Item[]): Item[] {
  if (eps.length && eps.every((e) => e.watchOrder != null)) return eps.slice().sort((a, b) => a.watchOrder! - b.watchOrder!)
  const key = (e: Item) => {
    const s = e.seasonAired ?? 0
    return s === 0 ? Number.MAX_SAFE_INTEGER : s
  }
  return eps.slice().sort((a, b) => key(a) - key(b) || (a.indexAired ?? a.indexAbsolute ?? 0) - (b.indexAired ?? b.indexAbsolute ?? 0))
}

/**
 * The episode a title page's Play means, across every season (upNextOf in the apps, the
 * server's nextToPlay): one in progress that is still where the show stands (see
 * resumeIn), else the first unwatched after the last watched, else the first unwatched,
 * else the first (watch again). Specials count only when there is nothing else.
 */
export function nextToPlay(eps: Item[]): Item | null {
  const playable = eps.filter(isPlayable)
  const regular = playable.filter((e) => (e.seasonAired ?? 1) !== 0)
  const ordered = (regular.length ? regular : playable)
    .slice()
    .sort((a, b) => (a.seasonAired ?? 1) - (b.seasonAired ?? 1) || (a.indexAired ?? a.indexAbsolute ?? 0) - (b.indexAired ?? b.indexAbsolute ?? 0))
  let lastWatched = -1
  ordered.forEach((e, i) => {
    if (e.userData?.played) lastWatched = i
  })
  const resumed = resumeIn(eps, ordered, lastWatched)
  if (resumed) return resumed
  return ordered.slice(lastWatched + 1).find((e) => !e.userData?.played) ?? ordered.find((e) => !e.userData?.played) ?? ordered[0] ?? null
}

/** When an episode was last played, in ms; null when unknown. */
function playedAt(e: Item): number | null {
  const t = e.userData?.lastPlayedAt ? Date.parse(e.userData.lastPlayedAt) : NaN
  return Number.isNaN(t) ? null : t
}

/**
 * The episode in progress a show's Play resumes, or null: Continue Watching's rule, so the
 * two name the same episode. One counts only when it was played at or after the show's
 * latest finish (of all its episodes) or, where either time is unknown, when it comes
 * after the last watched one in order. Of those, the one played last; on equal or unknown
 * times the later in order. It took any episode in progress, however old: one left
 * part-way months ago made Play say "Resume E2" while Continue Watching offered E5.
 */
function resumeIn(eps: Item[], ordered: Item[], lastWatched: number): Item | null {
  let finished: number | null = null
  for (const e of eps) {
    const t = e.userData?.played ? playedAt(e) : null
    if (t != null && (finished == null || t > finished)) finished = t
  }
  let best: Item | null = null
  ordered.forEach((e, i) => {
    if ((e.userData?.positionMs ?? 0) <= 0) return
    const t = playedAt(e)
    if (t != null && finished != null ? t < finished : i < lastWatched) return
    // ordered goes forward: on equal or unknown times the later wins.
    if (!best || !((t ?? -Infinity) < (playedAt(best) ?? -Infinity))) best = e
  })
  return best
}

export function playLabel(next: Item | null): string {
  if (!next) return 'Nothing to play yet'
  const resumable = (next.userData?.positionMs ?? 0) > 0
  const code = episodeCode(next)
  if (resumable) return isEpisode(next) ? `Resume ${code}` : 'Resume'
  return isEpisode(next) && code ? `Start watching ${code}` : 'Start watching'
}

/**
 * A series page's Play label, or null while what plays next is still being read. The
 * page then draws a faint line in the button: "Play" that becomes "Resume S1 E4" is
 * words changing under the reader, and "Nothing to play yet" would be untrue.
 */
export function seriesPlayLabel(next: Item | null, loading: boolean): string | null {
  return !next && loading ? null : playLabel(next)
}

/** "3.8": a provider's score out of ten as stars out of five; null when there is none. */
export function starScore(rating: number | null | undefined): string | null {
  return rating != null ? (rating / 2).toFixed(1) : null
}

/** "(42.9K)" beside a rating: how many ratings it comes from, as Crunchyroll writes it; null when unknown. */
export function ratingCountLabel(n: number | null | undefined): string | null {
  if (!n || n <= 0) return null
  if (n < 1000) return `(${n})`
  if (n < 1_000_000) return `(${(Math.floor(n / 100) / 10).toFixed(1).replace(/\.0$/, '')}K)`
  return `(${(Math.floor(n / 100_000) / 10).toFixed(1).replace(/\.0$/, '')}M)`
}
