import { describe, expect, it } from 'vitest'
import { ageLabel, audioBadge, episodeCode, languageName, minutesLabel, nextToPlay, pickAudio, pickForcedSubtitle, pickSignsSubtitle, pickSubtitle, playLabel, progressFraction, ratingCountLabel, runtimeLabel, seriesPlayLabel, sortEpisodes, soundLike, starScore, timeLeftLabel } from './items'
import type { Item, MediaSource, MediaStream } from './types'

const item = (p: Partial<Item>) => ({ id: 'x', type: 'episode', title: 'T', ...p }) as Item
const ep = (season: number, n: number, ud?: Partial<NonNullable<Item['userData']>>) =>
  item({ id: `s${season}e${n}`, seasonAired: season, indexAired: n, userData: ud ? ({ positionMs: 0, played: false, ...ud } as Item['userData']) : undefined })

describe('episodes', () => {
  it('codes episodes', () => {
    expect(episodeCode(ep(1, 3))).toBe('S1 E3')
    expect(episodeCode(item({ seasonAired: 2, indexAbsolute: 27 }))).toBe('S2 E27')
    expect(episodeCode(item({ seasonAired: 1 }))).toBe('S1')
    expect(episodeCode(item({ type: 'movie' }))).toBe('')
  })
  it('sorts by season, specials last', () => {
    expect(sortEpisodes([ep(0, 1), ep(2, 1), ep(1, 2), ep(1, 1)]).map((e) => e.id)).toEqual(['s1e1', 's1e2', 's2e1', 's0e1'])
  })
  // The server places each episode in the order of watching (the season list read from
  // the top): an OVA that came out between two seasons plays between them. Before, the
  // next episode after a season's last was the next season's first, past the OVA.
  it('sorts by the place the server gives each episode, when it gives every one its place', () => {
    const placed = (season: number, n: number, place: number | null) => ({ ...ep(season, n), watchOrder: place })
    const show = [placed(0, 2, 900), placed(2, 1, 400), placed(0, 9, 320), placed(1, 12, 212), placed(0, 8, 310)]
    expect(sortEpisodes(show).map((e) => e.id)).toEqual(['s1e12', 's0e8', 's0e9', 's2e1', 's0e2'])
    // One without a place (an older server's answer mixed in): the seasons' numbers, for all.
    const mixed = show.map((e) => (e.id === 's2e1' ? { ...e, watchOrder: null } : e))
    expect(sortEpisodes(mixed).map((e) => e.id)).toEqual(['s1e12', 's2e1', 's0e2', 's0e8', 's0e9'])
    expect(sortEpisodes([])).toEqual([])
  })
})

describe('nextToPlay', () => {
  it('resumes the latest episode in progress', () => {
    expect(nextToPlay([ep(1, 1, { played: true }), ep(1, 2, { positionMs: 5000 }), ep(1, 3)])?.id).toBe('s1e2')
    // Two in progress: the later one (the earlier was left part-way and moved on from).
    expect(nextToPlay([ep(2, 1, { positionMs: 9000 }), ep(1, 4, { positionMs: 5000 }), ep(1, 5)])?.id).toBe('s2e1')
  })
  it('goes on after the last watched one', () => {
    expect(nextToPlay([ep(1, 1, { played: true }), ep(1, 2), ep(1, 3, { played: true }), ep(1, 4)])?.id).toBe('s1e4')
  })
  it('starts over when everything is watched', () => {
    expect(nextToPlay([ep(1, 1, { played: true }), ep(1, 2, { played: true })])?.id).toBe('s1e1')
  })
  // An episode in progress wins only when it comes after the last watched one, or was
  // played after the latest finish: Continue Watching's rule (the server's nextToPlay and
  // the apps' upNextOf have the same cases). It won always, so an old episode left
  // part-way made Play say "Resume E2" while Continue Watching offered E5.
  it('resumes only what is still where the show stands', () => {
    const at = (e: Item, d: number) => ({ ...e, userData: { ...e.userData!, lastPlayedAt: `2026-11-${String(d).padStart(2, '0')}T20:00:00Z` } })
    expect(nextToPlay([at(ep(1, 1, { played: true }), 1), at(ep(1, 2, { positionMs: 300000 }), 2), at(ep(1, 3, { played: true }), 3), at(ep(1, 4, { played: true }), 4), ep(1, 5)])?.id).toBe('s1e5')
    expect(nextToPlay([at(ep(1, 1, { played: true }), 1), at(ep(1, 2, { positionMs: 300000 }), 4), at(ep(1, 3, { played: true }), 3), ep(1, 4)])?.id).toBe('s1e2')
    // Of two in progress, the one played last.
    expect(nextToPlay([at(ep(1, 4, { positionMs: 5000 }), 2), at(ep(2, 1, { positionMs: 9000 }), 1), ep(2, 2)])?.id).toBe('s1e4')
    // No dates: one before the last watched is not resumed.
    expect(nextToPlay([ep(1, 1, { played: true }), ep(1, 2, { positionMs: 5000 }), ep(1, 3, { played: true }), ep(1, 4)])?.id).toBe('s1e4')
  })
  it('leaves specials until nothing else is left, and skips what cannot play', () => {
    expect(nextToPlay([ep(0, 1), ep(1, 1)])?.id).toBe('s1e1')
    expect(nextToPlay([ep(0, 1)])?.id).toBe('s0e1')
    expect(nextToPlay([item({ ...ep(1, 1), availability: 'missing' }), ep(1, 2)])?.id).toBe('s1e2')
    expect(nextToPlay([])).toBeNull()
  })
  it('labels the button', () => {
    expect(playLabel(ep(1, 2, { positionMs: 1 }))).toBe('Resume S1 E2')
    expect(playLabel(ep(1, 2))).toBe('Start watching S1 E2')
    expect(playLabel(item({ type: 'movie' }))).toBe('Start watching')
    expect(playLabel(null)).toBe('Nothing to play yet')
  })
  it('has no words for a series until what plays next is read', () => {
    expect(seriesPlayLabel(null, true)).toBeNull() // not "Play", which then changed
    expect(seriesPlayLabel(null, false)).toBe('Nothing to play yet')
    expect(seriesPlayLabel(ep(1, 2), true)).toBe('Start watching S1 E2') // known from an earlier visit
    expect(seriesPlayLabel(ep(1, 2, { positionMs: 1 }), false)).toBe('Resume S1 E2')
  })
})

describe('progress and runtime', () => {
  it('shows progress for a position, full for watched', () => {
    expect(progressFraction(item({ runtimeMs: 1000, userData: { positionMs: 250, played: false } as Item['userData'] }))).toBe(0.25)
    expect(progressFraction(item({ runtimeMs: 1000, userData: { positionMs: 0, played: true } as Item['userData'] }))).toBe(1)
    expect(progressFraction(item({ runtimeMs: 1000 }))).toBeNull()
  })
  it('says what is left and how long', () => {
    expect(timeLeftLabel(item({ runtimeMs: 24 * 60000, userData: { positionMs: 12 * 60000, played: false } as Item['userData'] }))).toBe('13m left')
    expect(runtimeLabel(item({ runtimeMs: 102 * 60000 }))).toBe('1h 42m')
    expect(runtimeLabel(item({ runtimeMs: 24 * 60000 }))).toBe('24m')
    expect(runtimeLabel(item({}))).toBeNull()
  })
})

describe('labels', () => {
  it('names languages from two- and three-letter codes', () => {
    expect(languageName('jpn')).toBe('Japanese')
    expect(languageName('ger')).toBe('German')
    expect(languageName('en')).toBe('English')
    expect(languageName('qqq')).toBe('QQQ')
    // A sidecar whose language the server could not read ("Film.xx.srt"): in some language.
    expect(languageName('mis')).toBe('Other language')
  })
  it('keeps ratings as issued', () => {
    expect(ageLabel('TV-Y7')).toBe('TV-Y7') // not folded into "ALL"
    expect(ageLabel('us-pg13')).toBe('PG-13')
  })
  it('badges anime audio as Dub / Sub', () => {
    const anime = (langs: string[]) => item({ type: 'series', isAnime: true, audioLanguages: langs })
    expect(audioBadge(anime(['jpn', 'eng']))).toBe('Dub | Sub')
    expect(audioBadge(anime(['jpn']))).toBe('Sub')
    expect(audioBadge(anime(['eng']))).toBe('Dub')
    expect(audioBadge(item({ type: 'movie', audioLanguages: ['eng', 'fre'] }))).toBe('English, French')
  })
})

describe('pickSubtitle', () => {
  const sub = (p: Partial<MediaStream>) => ({ index: 1, type: 'subtitle', codec: 'subrip', isTextFormat: true, ...p }) as MediaStream
  const src = (streams: MediaStream[]) => ({ id: 's', streams }) as MediaSource
  it('prefers styled English dialogue over forced signs', () => {
    const got = pickSubtitle(src([sub({ index: 1, language: 'eng', isForced: true, codec: 'ass', title: 'Signs' }), sub({ index: 2, language: 'eng', codec: 'ass' }), sub({ index: 3, language: 'eng' })]))
    expect(got?.index).toBe(2)
  })
  it('trusts the detected language over the tag, and ignores image tracks', () => {
    const got = pickSubtitle(src([sub({ index: 1, language: 'eng', detectedLanguage: 'fre' }), sub({ index: 2, language: 'und', detectedLanguage: 'eng' }), sub({ index: 3, codec: 'hdmv_pgs_subtitle', isTextFormat: false, language: 'eng' })]))
    expect(got?.index).toBe(2)
    expect(pickSubtitle(src([sub({ isTextFormat: false })]))).toBeNull()
  })
  // Files tag German, French, Dutch and Chinese with the older codes (ger, fre, dut, chi) or
  // two letters; Preferences offers deu, fra, nld, zho. Compared as written, the wanted
  // language never matched and the first track (English, usually) was shown.
  it('matches a language whichever of its codes the file and the preference use', () => {
    const file = src([sub({ index: 1, language: 'eng' }), sub({ index: 2, language: 'ger' }), sub({ index: 3, language: 'fre' }), sub({ index: 4, language: 'dut' }), sub({ index: 5, language: 'chi' }), sub({ index: 6, language: 'pt-BR' })])
    expect(pickSubtitle(file, 'deu')?.index).toBe(2)
    expect(pickSubtitle(file, 'fra')?.index).toBe(3)
    expect(pickSubtitle(file, 'nld')?.index).toBe(4)
    expect(pickSubtitle(file, 'zho')?.index).toBe(5)
    expect(pickSubtitle(file, 'por')?.index).toBe(6)
    expect(pickSubtitle(file, 'eng')?.index).toBe(1)
    // The detected language still wins over the tag, in either spelling.
    expect(pickSubtitle(src([sub({ index: 1, language: 'eng' }), sub({ index: 2, language: 'und', detectedLanguage: 'fr' })]), 'fra')?.index).toBe(2)
    // No language on the track and none wanted is not a match.
    expect(pickSubtitle(src([sub({ index: 1, language: 'und' }), sub({ index: 2, language: 'eng', isDefault: true })]), '')?.index).toBe(2)
  })
  // Vinland Saga S02E02 (a MULTi release): a French styled track, flagged default, a French
  // forced one, and Bazarr's English sidecar. Styled counted for more than the language,
  // and the episode opened with French subtitles.
  it('a track in the viewer\'s language beats a styled track in another', () => {
    const vinland = src([sub({ index: 3, language: 'fra', codec: 'ass', isDefault: true }), sub({ index: 4, language: 'fre', codec: 'ass', isForced: true }), sub({ index: 19, language: 'eng', isExternal: true })])
    expect(pickSubtitle(vinland, 'eng')?.index).toBe(19)
    // Among the viewer's language, styled still comes first.
    expect(pickSubtitle(src([sub({ index: 1, language: 'eng' }), sub({ index: 2, language: 'eng', codec: 'ass' }), sub({ index: 3, language: 'jpn', codec: 'ass', isDefault: true })]), 'eng')?.index).toBe(2)
  })
  // Kodi turns on, after the viewer's language, only a track of no known language: another
  // language is never put on screen by itself (NEVER French).
  it('turns on no other language: only an untagged track stands in', () => {
    expect(pickSubtitle(src([sub({ index: 1, language: 'fre' }), sub({ index: 2, language: 'spa', codec: 'ass', isDefault: true })]), 'eng')).toBeNull()
    expect(pickSubtitle(src([sub({ index: 1, language: 'fre', codec: 'ass' }), sub({ index: 2, language: 'und' }), sub({ index: 3 })]), 'eng')?.index).toBe(2)
    // A track tagged one way and found to be another counts as what it was found to be.
    expect(pickSubtitle(src([sub({ index: 1, language: 'und', detectedLanguage: 'fra' }), sub({ index: 2, language: 'und' })]), 'eng')?.index).toBe(2)
    // The viewer's language, untagged or not, is still worth more than an untagged track.
    expect(pickSubtitle(src([sub({ index: 1, codec: 'ass' }), sub({ index: 2, language: 'eng' })]), 'eng')?.index).toBe(2)
  })
  // A sidecar whose name has a word no table reads in the language's place ("Film.xx.srt";
  // "Film.cz.srt" before "cz" was read) comes as "mis", another language: never turned on
  // by itself, where an untagged track would be (a Czech file was turned on for an English
  // viewer). C still turns it on when nothing else is there; its text, read, decides.
  it('never turns on a track in a language nobody could read', () => {
    expect(pickSubtitle(src([sub({ index: 1004, language: 'mis', title: 'cz', isExternal: true })]), 'eng')).toBeNull()
    expect(pickSubtitle(src([sub({ index: 1004, language: 'mis', isExternal: true }), sub({ index: 1005, isExternal: true })]), 'eng')?.index).toBe(1005)
    expect(pickSubtitle(src([sub({ index: 1004, language: 'mis', isExternal: true })]), 'eng', true)?.index).toBe(1004)
    expect(pickSubtitle(src([sub({ index: 1004, language: 'mis', detectedLanguage: 'eng', isExternal: true })]), 'eng')?.index).toBe(1004)
  })
  // 226 sources carry an English SDH track and a plain English one; the first listed won.
  it('plain dialogue beats the same language for the hard of hearing, in either order; SDH alone is still chosen', () => {
    const plain = sub({ index: 1, language: 'eng' })
    for (const sdh of [sub({ index: 2, language: 'eng', isHearingImpaired: true }), sub({ index: 2, language: 'eng', title: 'English (SDH)' }), sub({ index: 2, language: 'eng', title: 'English [CC]' })]) {
      expect(pickSubtitle(src([sdh, plain]), 'eng')?.index).toBe(1)
      expect(pickSubtitle(src([plain, sdh]), 'eng')?.index).toBe(1)
      expect(pickSubtitle(src([sdh]), 'eng')?.index).toBe(2)
      // Still dialogue: before a signs track, and a styled SDH track before nothing but its plain twin.
      expect(pickSubtitle(src([sub({ index: 3, language: 'eng', isForced: true }), sdh]), 'eng')?.index).toBe(2)
      expect(pickSubtitle(src([{ ...sdh, codec: 'ass' }, plain]), 'eng')?.index).toBe(1)
    }
    // "Hindi" in a title is not "hi".
    expect(pickSubtitle(src([sub({ index: 2, language: 'eng', title: 'Hindi subs, in English' }), sub({ index: 1, language: 'eng' })]), 'eng')?.index).toBe(2)
  })
})

describe('pickSignsSubtitle', () => {
  const sub = (p: Partial<MediaStream>) => ({ index: 1, type: 'subtitle', codec: 'subrip', isTextFormat: true, ...p }) as MediaStream
  const src = (streams: MediaStream[]) => ({ id: 's', streams }) as MediaSource
  it('finds the signs track by its flag or by its name, in the wanted language', () => {
    expect(pickSignsSubtitle(src([sub({ index: 1, language: 'eng', title: 'Full' }), sub({ index: 2, language: 'eng', isForced: true })]), 'eng')?.index).toBe(2)
    for (const title of ['Signs & Songs', 'Signs/Songs', 'English [ForcedNarrative]', '[FOR DUB]', 'Dubtitles', 'S&S'])
      expect(pickSignsSubtitle(src([sub({ index: 1, language: 'eng' }), sub({ index: 2, language: 'eng', title })]), 'eng')?.index, title).toBe(2)
    // Another language's signs track is no use; "ger" is the "deu" the preference names.
    expect(pickSignsSubtitle(src([sub({ index: 1, language: 'spa', isForced: true })]), 'eng')).toBeNull()
    expect(pickSignsSubtitle(src([sub({ index: 1, language: 'ger', title: 'Signs' })]), 'deu')?.index).toBe(1)
  })
  it('is null when there is none: full dialogue is not a stand-in, nor a picture track', () => {
    expect(pickSignsSubtitle(src([sub({ index: 1, language: 'eng', title: 'Full Subtitles' }), sub({ index: 2, language: 'eng' })]), 'eng')).toBeNull()
    expect(pickSignsSubtitle(src([sub({ index: 1, language: 'eng', isForced: true, codec: 'hdmv_pgs_subtitle', isTextFormat: false })]), 'eng')).toBeNull()
    expect(pickSignsSubtitle(undefined, 'eng')).toBeNull()
  })
  it('takes an untagged signs track only when no track has the language, and prefers styled', () => {
    expect(pickSignsSubtitle(src([sub({ index: 1, title: 'Signs' }), sub({ index: 2, language: 'eng', title: 'Dialogue' })]), 'eng')).toBeNull()
    expect(pickSignsSubtitle(src([sub({ index: 1, title: 'Signs' }), sub({ index: 2, language: 'jpn' })]), 'eng')?.index).toBe(1)
    expect(pickSignsSubtitle(src([sub({ index: 1, language: 'eng', title: 'Signs' }), sub({ index: 2, language: 'eng', title: 'Signs', codec: 'ass' })]), 'eng')?.index).toBe(2)
  })
})

describe('pickForcedSubtitle', () => {
  const sub = (p: Partial<MediaStream>) => ({ index: 1, type: 'subtitle', codec: 'subrip', isTextFormat: true, ...p }) as MediaStream
  const src = (streams: MediaStream[]) => ({ id: 's', streams }) as MediaSource
  it('is a forced track in the wanted language, styled first; another language\'s never', () => {
    expect(pickForcedSubtitle(src([sub({ index: 1, language: 'eng' }), sub({ index: 2, language: 'eng', isForced: true }), sub({ index: 3, language: 'eng', isForced: true, codec: 'ass' })]), 'eng')?.index).toBe(3)
    expect(pickForcedSubtitle(src([sub({ index: 1, language: 'fre', isForced: true }), sub({ index: 2, language: 'eng' })]), 'eng')).toBeNull()
    // Named like signs but not flagged: the app's rule goes by the flag.
    expect(pickForcedSubtitle(src([sub({ index: 1, language: 'eng', title: 'Signs' })]), 'eng')).toBeNull()
  })
  it('takes an untagged forced track only when no track has the language', () => {
    expect(pickForcedSubtitle(src([sub({ index: 1, isForced: true }), sub({ index: 2, language: 'jpn' })]), 'eng')?.index).toBe(1)
    expect(pickForcedSubtitle(src([sub({ index: 1, isForced: true }), sub({ index: 2, language: 'eng' })]), 'eng')).toBeNull()
  })
})

// Continue Watching's tag: the time left once started, the length before (it was blank).
describe('minutesLabel', () => {
  const ep = (positionMs: number, runtimeMs?: number) => ({ id: 'e', type: 'episode', title: 'E', runtimeMs, userData: { positionMs, played: false, playCount: 0, isFavorite: false } }) as unknown as Item
  it('says the length of an episode not started', () => expect(minutesLabel(ep(0, 1_440_000))).toBe('24m'))
  it('says what is left part-way', () => expect(minutesLabel(ep(60_000, 1_440_000))).toBe('23m left'))
  it('says nothing without a length', () => expect(minutesLabel(ep(0))).toBeNull())

  it('writes how many ratings a rating comes from', () => {
    expect(ratingCountLabel(null)).toBeNull()
    expect(ratingCountLabel(0)).toBeNull()
    expect(ratingCountLabel(87)).toBe('(87)')
    expect(ratingCountLabel(42950)).toBe('(42.9K)')
    expect(ratingCountLabel(2000)).toBe('(2K)')
    expect(ratingCountLabel(1_250_000)).toBe('(1.2M)')
  })

  it('writes a score out of ten as stars out of five', () => {
    expect(starScore(7.6)).toBe('3.8')
    expect(starScore(10)).toBe('5.0')
    expect(starScore(0)).toBe('0.0')
    expect(starScore(null)).toBeNull()
    expect(starScore(undefined)).toBeNull()
  })
})

// The sound that goes on when a title's file is another one while it plays: the app's
// soundLike (FileGoneTest), case for case.
describe('soundLike', () => {
  const a = (index: number, language?: string, title?: string) => ({ index, type: 'audio', codec: 'aac', language, title }) as MediaStream
  const now = [a(1, 'jpn'), a(2, 'eng', 'Commentary with the director'), a(3, 'eng'), a(4, 'eng', 'Stereo')]
  it('is the language and the title, else the language, and no commentary', () => {
    expect(soundLike(a(1, 'eng', 'English Dub'), now)?.index).toBe(3)
    expect(soundLike(a(1, 'en', 'Stereo'), now)?.index).toBe(4)
    expect(soundLike(a(1, 'eng', 'Commentary with the director'), now)?.index).toBe(2)
    expect(soundLike(a(2, 'jpn', 'Japanese'), now)?.index).toBe(1)
  })
  it('is nothing when there is none, or its language is not known', () => {
    expect(soundLike(a(1, 'fre'), now)).toBeNull()
    expect(soundLike(a(1, 'und'), [a(1, 'und')])).toBeNull()
    expect(soundLike(a(1), [a(1)])).toBeNull()
    expect(soundLike(a(1, 'eng'), now.slice(0, 2))).toBeNull()
  })
})

// The audio a title starts on with nothing chosen: mpv's choice, which the Android app makes
// (MpvTracks.audioMpvOpens): the viewer's language, then the default flag, then the order.
describe('pickAudio', () => {
  const a = (index: number, p: Partial<MediaStream> = {}) => ({ index, type: 'audio', codec: 'aac', ...p }) as MediaStream
  it('takes the default track among the viewer\'s language: an audio description listed first is not the main mix', () => {
    const film = [a(1, { language: 'eng', title: 'Audio Description' }), a(2, { language: 'eng', isDefault: true }), a(3, { language: 'eng', title: 'Commentary' }), a(4, { language: 'jpn' })]
    expect(pickAudio(film, 'eng')?.index).toBe(2)
    expect(pickAudio(film, 'jpn')?.index).toBe(4)
  })
  it('with nothing in the viewer\'s language, the file\'s default track, else its first', () => {
    expect(pickAudio([a(1, { language: 'ger' }), a(2, { language: 'fre', isDefault: true })], 'eng')?.index).toBe(2)
    expect(pickAudio([a(1, { language: 'ger' }), a(2, { language: 'fre' })], 'eng')?.index).toBe(1)
    expect(pickAudio([], 'eng')).toBeNull()
  })
  it('the viewer\'s language before the default; the first of it when none is the default; codes folded', () => {
    expect(pickAudio([a(1, { language: 'eng', isDefault: true }), a(2, { language: 'jpn' }), a(3, { language: 'jpn' })], 'jpn')?.index).toBe(2)
    expect(pickAudio([a(1, { language: 'jpn', isDefault: true }), a(2, { language: 'ger' })], 'deu')?.index).toBe(2)
    // A track of no language is in none: with none wanted, the default, then the first.
    expect(pickAudio([a(1), a(2, { language: 'eng', isDefault: true })], '')?.index).toBe(2)
    expect(pickAudio([a(1, { language: 'und' }), a(2, { language: 'jpn' })], 'eng')?.index).toBe(1)
  })
})
