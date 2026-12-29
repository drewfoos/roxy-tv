// What the server answers about manga, for the tests.
import type { MangaEdition, MangaSeries, MangaSeriesPage, MangaVolume, MangaVolumePage } from '../api/manga'

export const seriesOf = (title: string, over: Partial<MangaSeries> = {}): MangaSeries => ({ id: 's-' + title, title, genres: [], authors: [], addedAt: '2026-01-01T00:00:00Z', volumes: 3, read: 0, favorite: false, cover: 'c-' + title.replace(/\W/g, ''), ...over })
export const volumeOf = (n: number, over: Partial<MangaVolume> = {}): MangaVolume => ({ id: 'v' + n, editionId: 'e1', name: 'Volume ' + n, unit: 'volume', number: n, pages: 10, strip: false, cover: 'cv' + n, addedAt: '2026-01-01T00:00:00Z', ...over })
export const at = (page: number, finished = false) => ({ page, finished, readAt: '2026-01-02T00:00:00Z' })
export const editionOf = (id: string, volumes: MangaVolume[], over: Partial<MangaEdition> = {}): MangaEdition => ({ id, name: 'Main edition', kind: 'main', volumes: volumes.map((v) => ({ ...v, editionId: id })), ...over })
export const noChoices = { mode: '', direction: '', shifted: false, editionId: '', favorite: false } as const
export const seriesPageOf = (over: Partial<MangaSeriesPage> = {}): MangaSeriesPage => ({ series: seriesOf('Akira'), editions: [editionOf('e1', [volumeOf(1), volumeOf(2), volumeOf(3)])], choices: { ...noChoices }, anime: [], ...over })
export const volumePageOf = (over: Partial<MangaVolumePage> = {}): MangaVolumePage => ({
  series: seriesOf('Akira'),
  volume: volumeOf(1),
  edition: { id: 'e1', name: 'Main edition', kind: 'main', of: 1 },
  pages: Array.from({ length: 10 }, () => [1000, 1500] as [number, number]),
  chapters: [
    { page: 0, name: 'Chapter 1' },
    { page: 6, name: 'Chapter 2', title: 'Pursuit' },
  ],
  choices: { ...noChoices, mode: 'single' },
  version: 'abc',
  next: volumeOf(2),
  ...over,
})
