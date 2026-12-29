// A series' season list in release order (Crunchyroll's): its seasons, the specials that
// came out between them ("OVAs"), and the franchise's films the library holds, from
// GET /v1/items/{id}/sections. Kept apart from the page so it is tested (sections.test.ts).
import type { Item, Section } from './types'

/** One entry of the season list, and where its rows come from. */
export interface SeasonEntry {
  key: string
  title: string
  /** A season: all its episodes. Specials: those of this season listed in `ids`. */
  seasonId?: string
  ids?: string[]
  /** A film: its one row. */
  movie?: Item
  /** Episodes, when the server said ("2 Episodes"). */
  count?: number
  /** Said instead of a count ("Film · 2014"). */
  label?: string
}

/** The plain list: the library's seasons by number, Specials last. */
export function plainEntries(seasons: Item[]): SeasonEntry[] {
  const key = (s: Item) => {
    const n = s.indexAired ?? Number.MAX_SAFE_INTEGER
    return n === 0 ? Number.MAX_SAFE_INTEGER - 1 : n
  }
  return seasons
    .slice()
    .sort((a, b) => key(a) - key(b))
    .map((s, i) => ({ key: s.id, title: s.title || `Season ${s.indexAired ?? i + 1}`, seasonId: s.id }))
}

/**
 * The entries from the server's sections, or null when they cannot be used (none; a
 * season it names is not among `seasons`): the plain list then.
 */
/**
 * An entry's key that stays the same when the list is read again: by what it holds, not by
 * its place ("section:3" became another entry when a new OVA came in before it).
 */
export function sectionKey(sec: Section, i: number): string {
  if (sec.kind === 'movie') return sec.item ? `film:${sec.item.id}` : `section:${i}`
  const first = sec.episodeIds?.[0]
  return first ? `specials:${sec.seasonId}:${first}:${sec.title}` : `section:${i}`
}

export function sectionEntries(sections: Section[] | null | undefined, seasons: Item[]): SeasonEntry[] | null {
  if (!sections?.length) return null
  const byId = new Map(seasons.map((s) => [s.id, s]))
  const out: SeasonEntry[] = []
  for (const [i, sec] of sections.entries()) {
    if (sec.kind === 'season') {
      const s = sec.seasonId ? byId.get(sec.seasonId) : undefined
      if (!s) return null
      out.push({ key: s.id, title: sec.title || s.title || `Season ${s.indexAired ?? i + 1}`, seasonId: s.id, count: sec.episodes })
    } else if (sec.kind === 'specials') {
      if (!sec.seasonId) return null
      out.push({ key: sectionKey(sec, i), title: sec.title, seasonId: sec.seasonId, ids: sec.episodeIds ?? [], count: sec.episodes })
    } else if (sec.kind === 'movie' && sec.item) {
      const year = sec.year ?? sec.item.year
      out.push({ key: sectionKey(sec, i), title: sec.title || sec.item.title, movie: sec.item, label: year ? `Film · ${year}` : 'Film' })
    }
  }
  return out
}

/**
 * The entry a series' page opens on: the one that holds the episode Play plays (a special
 * stands in a group of its own, not under its season's name), else the one whose rows the
 * server sent (`parent`), else the first.
 */
export function openingIndex(entries: SeasonEntry[], next: Item | null, parent?: string): number {
  if (next) {
    const own = entries.findIndex((e) => e.ids?.includes(next.id) || e.movie?.id === next.id)
    if (own >= 0) return own
    const season = entries.findIndex((e) => !e.ids && !e.movie && e.seasonId != null && e.seasonId === next.parentId)
    if (season >= 0) return season
  }
  return Math.max(0, entries.findIndex((e) => parent != null && (e.movie?.id === parent || e.seasonId === parent)))
}

/** An entry's rows from its season's episodes: a group of specials keeps its own, in its order. */
export function entryRows(entry: SeasonEntry, episodes: Item[]): Item[] {
  if (!entry.ids) return episodes
  const byId = new Map(episodes.map((e) => [e.id, e]))
  return entry.ids.map((id) => byId.get(id)).filter((e): e is Item => !!e)
}

/**
 * The number a row shows: in a group of specials its place in the group (1, 2, 3: the
 * TheTVDB numbers files carry, KonoSuba's 3 to 7, mean nothing on screen), none on a
 * film's row, the episode's own number in a season.
 */
export function rowNumber(entry: SeasonEntry | undefined, rows: Item[], ep: Item): number | null {
  if (entry?.movie) return null
  if (entry?.ids) {
    const i = rows.findIndex((r) => r.id === ep.id)
    return i >= 0 ? i + 1 : null
  }
  return ep.indexAired ?? ep.indexAbsolute ?? null
}

/**
 * Whether an entry's rows are all there: the read was whole, and a group of specials got
 * every episode it names (one missing from the read would otherwise just not be there).
 * expected is what the screen says "of": the group's size, or the read's total.
 */
export function entryCompleteness(entry: SeasonEntry | undefined, rows: Item[], read: { complete?: boolean; total?: number } | undefined): { complete: boolean; expected: number } {
  const readWhole = read?.complete !== false
  if (entry?.ids) return { complete: readWhole && rows.length >= entry.ids.length, expected: entry.ids.length }
  return { complete: readWhole, expected: Math.max(read?.total ?? rows.length, rows.length) }
}
