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
 * The slides that share a song: a song plays on over the two or three slides that tell one
 * part of the story (the owner: "a lot of repeat songs, maybe stretch a song out over 2 to 3
 * cards"), and no song comes twice while there are others. The order is the one in which
 * the parts choose their song: the top song's part first (its song is that song), then the
 * artists' (the top artist's song played most), the new artists' (the first one's), and the
 * others the next top songs not heard yet.
 */
const PARTS: { slides: Slide[]; want: (w: Wrapped, ours: string[]) => string | null | undefined }[] = [
  { slides: ['topSong', 'topSongs'], want: (_, ours) => ours[0] },
  { slides: ['intro', 'topArtist', 'topArtists'], want: (w) => w.topArtists[0]?.song },
  { slides: ['found', 'days'], want: (w) => w.newArtistsTop[0]?.song },
  { slides: ['albums', 'genres', 'when'], want: () => null },
  { slides: ['missing', 'summary'], want: () => null },
]

/**
 * What plays under each slide: a song of the library by its id (null: none, the year has no
 * song of the library). See PARTS.
 */
export function soundtrack(slides: Slide[], w: Wrapped): (string | null)[] {
  const ours = w.topSongs.flatMap((s) => (s.id ? [s.id] : []))
  const pool = [...ours, w.topArtists[0]?.song, w.newArtistsTop[0]?.song].filter((id): id is string => !!id)
  const used = new Set<string>()
  const take = (want: string | null | undefined): string | null => {
    const id = want && !used.has(want) ? want : (pool.find((p) => !used.has(p)) ?? want ?? pool[0] ?? null)
    if (id) used.add(id)
    return id
  }
  const song = new Map<Slide, string | null>()
  for (const part of PARTS) {
    const here = part.slides.filter((s) => slides.includes(s))
    if (here.length === 0) continue
    const id = take(part.want(w, ours))
    for (const s of here) song.set(s, id)
  }
  return slides.map((s) => song.get(s) ?? null)
}

/** Whether the story's songs are silenced, kept in this browser. */
export const MUTED_KEY = 'roxy.wrapped.muted'

/**
 * The year Roxy Wrapped is about on [day] (where the listener is): the year that is ending,
 * or in the first half of January the year just ended. Its season is December 1 to January
 * 15; the server chooses the same year when none is asked for, and the phone's card says
 * the same.
 */
/**
 * Wrapped's season: December, and January to the 15th (the phone's WrappedSeason). The way
 * to it on Music's Home is there only then; the page itself is always there.
 */
export function wrappedInSeason(day: Date): boolean {
  return day.getMonth() === 11 || (day.getMonth() === 0 && day.getDate() <= 15)
}

/** Where the card's X is remembered: per profile, the year it put away (the phone's wrappedClosedKey). */
export const wrappedClosedKey = (profileId: string | null | undefined) => 'roxy.wrappedClosed.' + (profileId ?? 'none')

/** The card was put away for [year] on this profile. */
export function wrappedClosed(profileId: string | null | undefined, year: number): boolean {
  try {
    return localStorage.getItem(wrappedClosedKey(profileId)) === String(year)
  } catch {
    return false
  }
}

/** Puts the card away for [year] on this profile; next season's comes back. */
export function closeWrapped(profileId: string | null | undefined, year: number): void {
  try {
    localStorage.setItem(wrappedClosedKey(profileId), String(year))
  } catch {
    // (private browsing: it is put away for this visit only)
  }
}

export function wrappedYearOf(day: Date): number {
  return day.getMonth() === 0 && day.getDate() <= 15 ? day.getFullYear() - 1 : day.getFullYear()
}
