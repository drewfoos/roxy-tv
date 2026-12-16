import { describe, expect, it } from 'vitest'
import type { Wrapped } from '../api/music'
import { dayName, hourName, partOfDay, peakOf, wrappedSlides } from './wrapped'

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
})
