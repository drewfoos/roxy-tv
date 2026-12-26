/**
 * Text as the library search compares it: lower case with the accents off, so "pokemon"
 * finds "Pokémon". Full-width letters fold to plain ones too (NFKD).
 */
export function searchFold(s: string): string {
  return s.normalize('NFKD').replace(/\p{M}+/gu, '').toLowerCase()
}

/**
 * True when a title or one of its genres has every word of the query, in any order. A
 * blank query matches nothing. (What is shown until the server's own search answers, which
 * also knows other names, people and misspelled words.)
 */
export function matchesSearch(query: string, title: string, genres: string[] = []): boolean {
  const words = searchFold(query).split(/\s+/).filter(Boolean)
  if (!words.length) return false
  const name = searchFold(title)
  const kinds = genres.map(searchFold)
  return words.every((w) => name.includes(w) || kinds.some((g) => g.includes(w)))
}
