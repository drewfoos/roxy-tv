import { describe, expect, it } from 'vitest'
import type { Wrapped } from '../api/music'
import { dayName, hourName, partOfDay, peakOf, soundtrack, wrappedSlides, wrappedYearOf } from './wrapped'

const year: Wrapped = {
  year: 2025, years: [2026, 2025], listens: 100, minutes: 300, days: 20, songs: 40, artists: 10, notInLibrary: 5,
  topArtists: [{ name: 'A', plays: 9, minutes: 30 }, { name: 'B', plays: 5, minutes: 20 }],
  topSongs: [{ title: 'S', artist: 'A', id: 't1', plays: 4, minutes: 12 }, { title: 'T', artist: 'B', plays: 3, minutes: 9 }],
  topAlbums: [{ title: 'Al', artist: 'A', id: 'al1', plays: 6 }], topGenres: [{ name: 'Pop', plays: 50 }],
  missing: [{ title: 'T', artist: 'B', plays: 3, minutes: 9 }], months: Array(12).fill(1), weekdays: Array(7).fill(1), hours: Array(24).fill(0),
  newArtists: 3, newArtistsTop: [{ name: 'B', plays: 5, minutes: 20 }], biggestDay: { date: '2025-12-15', listens: 9 },
}

describe('Roxy Wrapped on the web', () => {
  it('has the slides a year has something for', () => {
    expect(wrappedSlides(year)).toEqual(['intro', 'topArtist', 'topArtists', 'topSong', 'topSongs', 'albums', 'genres', 'when', 'found', 'days', 'missing', 'summary'])
    expect(wrappedSlides({ ...year, listens: 0 })).toEqual(['intro'])
    expect(wrappedSlides({ ...year, topAlbums: [], newArtists: 0, notInLibrary: 0, topGenres: [] })).not.toContain('albums')
  })
  it('says hours and days as people say them', () => {
    expect([0, 9, 12, 17].map(hourName)).toEqual(['midnight', '9 am', 'noon', '5 pm'])
    const hours = Array(24).fill(0)
    hours[17] = 5
    hours[2] = 1
    expect(peakOf(hours)).toBe(17)
    expect(peakOf(Array(24).fill(0))).toBe(-1)
    expect(partOfDay(hours)).toBe('in the evening')
    hours[17] = 0
    expect(partOfDay(hours)).toBe('at night')
    expect(dayName('2025-12-15')).toBe('December 15')
  })
  it('plays a song over the two or three slides of a part, and no song twice while there are others', () => {
    const w: Wrapped = {
      ...year,
      topSongs: ['s1', 's2', 's3', 's4', 's5'].map((id) => ({ title: id, artist: 'X', id, plays: 1, minutes: 1 })),
      topArtists: [{ name: 'A', plays: 9, minutes: 30, song: 's1' }, { name: 'B', plays: 5, minutes: 20 }],
      newArtistsTop: [{ name: 'N', plays: 2, minutes: 5, song: 'n1' }],
    }
    const slides = wrappedSlides(w)
    const songs = soundtrack(slides, w)
    const by = Object.fromEntries(slides.map((s, i) => [s, songs[i]]))
    // The top song's part has the top song; the top artist's song is that same song, so their part has another.
    expect([by.topSong, by.topSongs]).toEqual(['s1', 's1'])
    expect(by.intro).toBe(by.topArtist)
    expect(by.topArtists).toBe(by.topArtist)
    expect(by.intro).not.toBe('s1')
    expect([by.found, by.days]).toEqual(['n1', 'n1'])
    expect(by.albums).toBe(by.when)
    expect(by.missing).toBe(by.summary)
    // Five parts, five songs.
    expect(new Set(songs).size).toBe(5)
    // Changes of song: one at each part's start, never at every slide.
    const changes = songs.filter((s, i) => i > 0 && s !== songs[i - 1]).length
    expect(changes).toBe(4)
  })
  it('with one song of the library, plays it all along; with none, nothing', () => {
    const one: Wrapped = { ...year, topSongs: [{ title: 'S', artist: 'A', id: 't1', plays: 4, minutes: 12 }], topArtists: [{ name: 'A', plays: 9, minutes: 30 }], newArtistsTop: [] }
    expect(new Set(soundtrack(wrappedSlides(one), one))).toEqual(new Set(['t1']))
    const none: Wrapped = { ...year, topSongs: [{ title: 'S', artist: 'A', plays: 4, minutes: 12 }], topArtists: [{ name: 'A', plays: 9, minutes: 30 }], newArtistsTop: [] }
    expect(new Set(soundtrack(wrappedSlides(none), none))).toEqual(new Set([null]))
  })
})

describe('wrappedYearOf', () => {
  it('is the year ending, and in the first half of January the year just ended', () => {
    expect(wrappedYearOf(new Date(2026, 11, 16))).toBe(2026)
    expect(wrappedYearOf(new Date(2027, 0, 1))).toBe(2026)
    expect(wrappedYearOf(new Date(2027, 0, 15, 23, 59))).toBe(2026)
    expect(wrappedYearOf(new Date(2027, 0, 16))).toBe(2027)
    expect(wrappedYearOf(new Date(2027, 5, 1))).toBe(2027)
  })
})
