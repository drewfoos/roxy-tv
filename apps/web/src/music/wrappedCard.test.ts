import { describe, expect, it } from 'vitest'
import type { Wrapped } from '../api/music'
import { drawCard, fitText, type Pen } from './wrappedCard'

/** A pen that notes what is written, each letter 10 wide. */
function notingPen() {
  const written: string[] = []
  const pen: Pen = {
    fillStyle: '', font: '', textBaseline: 'alphabetic',
    createLinearGradient: () => ({ addColorStop() {} }) as unknown as CanvasGradient,
    fillRect() {}, fillText: (t) => void written.push(t), measureText: (t) => ({ width: t.length * 10 }),
    beginPath() {}, arc() {}, fill() {}, save() {}, restore() {}, clip() {}, drawImage() {},
  }
  return { pen, written }
}

describe('the picture of a year', () => {
  it('cuts what does not fit, with an ellipsis', () => {
    const { pen } = notingPen()
    expect(fitText(pen, 'short', 100)).toBe('short')
    expect(fitText(pen, 'a name far too long', 100)).toBe('a name fa…')
  })
  it('says the year, the top artist, the lists, the minutes and the genre, and no address', () => {
    const { pen, written } = notingPen()
    const w = {
      year: 2025, years: [2025], listens: 12539, minutes: 41938, days: 342, songs: 1, artists: 1, notInLibrary: 0,
      topArtists: [{ name: 'OneRepublic', plays: 1, minutes: 1, art: 'abc' }], topSongs: [{ title: 'Jaka Jaan', artist: 'Zedd', plays: 1, minutes: 1 }],
      topAlbums: [], topGenres: [{ name: 'Soundtrack', plays: 1 }], missing: [], months: [], weekdays: [], hours: [], newArtists: 0, newArtistsTop: [],
    } as Wrapped
    drawCard({ ...pen, measureText: () => ({ width: 1 }) }, w, null)
    expect(written).toEqual(expect.arrayContaining(['Your 2025 in music', 'OneRepublic', '1  OneRepublic', '1  Jaka Jaan', (41938).toLocaleString(), 'Soundtrack']))
    expect(written.some((t) => /https?:|\/v1\//.test(t))).toBe(false)
  })
})
