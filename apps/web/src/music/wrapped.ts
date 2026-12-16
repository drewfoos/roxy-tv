import type { Wrapped } from '../api/music'

/**
 * Roxy Wrapped's rules as the web tells it (the phone's are ui/phone/music/MusicWrapped.kt,
 * the same): which slides a year has, and how its hours and days are said.
 */

export type Slide = 'intro' | 'topArtist' | 'topArtists' | 'topSong' | 'topSongs' | 'albums' | 'genres' | 'when' | 'found' | 'days' | 'missing' | 'summary'

/** The slides a year has: one with nothing in it has the opening alone; a slide with nothing to tell is left out. */
export function wrappedSlides(w: Wrapped): Slide[] {
  if (w.listens === 0) return ['intro']
  const out: Slide[] = ['intro']
  if (w.topArtists.length > 0) out.push('topArtist')
  if (w.topArtists.length > 1) out.push('topArtists')
  if (w.topSongs.length > 0) out.push('topSong')
  if (w.topSongs.length > 1) out.push('topSongs')
  if (w.topAlbums.length > 0) out.push('albums')
  if (w.topGenres.length > 0) out.push('genres')
  out.push('when')
  if (w.newArtists > 0) out.push('found')
  if (w.biggestDay) out.push('days')
  if (w.notInLibrary > 0 && w.missing.length > 0) out.push('missing')
  out.push('summary')
  return out
}

/** The index of the largest count (the first of equals), or -1 when all are 0. */
export function peakOf(counts: number[]): number {
  const max = Math.max(0, ...counts)
  return max <= 0 ? -1 : counts.indexOf(max)
}

/** An hour of the day as said: "5 pm", "midnight", "noon". */
export function hourName(h: number): string {
  if (h === 0) return 'midnight'
  if (h === 12) return 'noon'
  return h < 12 ? `${h} am` : `${h - 12} pm`
}

/** The part of the day with the most listens. */
export function partOfDay(hours: number[]): string | null {
  if (hours.length !== 24 || hours.every((h) => h === 0)) return null
  const sum = (hs: number[]) => hs.reduce((n, h) => n + hours[h], 0)
  const parts: [string, number][] = [
    ['in the morning', sum([5, 6, 7, 8, 9, 10, 11])],
    ['in the afternoon', sum([12, 13, 14, 15, 16])],
    ['in the evening', sum([17, 18, 19, 20, 21])],
    ['at night', sum([22, 23, 0, 1, 2, 3, 4])],
  ]
  return parts.reduce((a, b) => (b[1] > a[1] ? b : a))[0]
}

export const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December']
export const WEEKDAYS = ['Mondays', 'Tuesdays', 'Wednesdays', 'Thursdays', 'Fridays', 'Saturdays', 'Sundays']

/** A date of the year as said: "December 15". */
export function dayName(date: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date)
  if (!m) return date
  return `${MONTHS[Number(m[2]) - 1]} ${Number(m[3])}`
}

/** This browser's time zone by its name (the server counts the year in it). */
export const ownZone = () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'

/**
 * What plays under each slide, as the services' stories have songs under theirs: a song of
 * the library by its id (null: none, the year has no song of the library). The top song
 * under the opening, the top song's slide and the summary; an artist's slide their song
 * played most; the others the next top songs in turn.
 */
export function soundtrack(slides: Slide[], w: Wrapped): (string | null)[] {
  const ours = w.topSongs.flatMap((s) => (s.id ? [s.id] : []))
  const pick = (i: number) => (ours.length > 0 ? ours[i % ours.length] : null)
  let next = 2
  return slides.map((s) => {
    switch (s) {
      case 'intro':
      case 'topSong':
      case 'summary':
        return pick(0)
      case 'topArtist':
        return w.topArtists[0]?.song ?? pick(0)
      case 'topArtists':
        return w.topArtists[1]?.song ?? pick(1)
      case 'topSongs':
        return pick(1)
      case 'found':
        return w.newArtistsTop[0]?.song ?? pick(next++)
      default:
        return pick(next++)
    }
  })
}

/** Whether the story's songs are silenced, kept in this browser. */
export const MUTED_KEY = 'roxy.wrapped.muted'
