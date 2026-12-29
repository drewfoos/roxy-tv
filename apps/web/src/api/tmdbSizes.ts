/**
 * TMDB's own sizes for a picture's address (`https://image.tmdb.org/t/p/<size>/<file>`).
 * The server hands Discover's pictures out at one size each (w342 or w500 for a poster,
 * whatever it is drawn at): a request's 64 px poster came as a 113 KB w500, where a 9 KB
 * w92 fills it, and a card drawn 477 device pixels wide came as a w342. TMDB serves every
 * one of these sizes for any picture (checked 2026-12-17).
 */
export const TMDB_WIDTHS = [92, 154, 185, 300, 342, 500, 780, 1280] as const

/** TMDB's width at or above `px`; past its largest, 3840 (see tmdbSized). */
export function tmdbWidth(px: number): number {
  return TMDB_WIDTHS.find((w) => px <= w) ?? 3840
}

const sized = /^(https:\/\/image\.tmdb\.org\/t\/p\/)([a-z0-9]+)(\/)/

/**
 * `url` at the TMDB size for `widthPx` (from tmdbWidth or any width); an address that is
 * not TMDB's is left as it is; a TMDB one is null while no width is known yet (nothing is
 * shown until then, see useDrawnWidth). Past w1280 it stays at w1280 unless the server
 * sent the original, as it does for a Discover title's banner, drawn across the window (an
 * original can be 3840 px and megabytes).
 */
export function tmdbSized(url: string | null | undefined, widthPx: number | null): string | null {
  if (!url) return null
  if (!sized.test(url)) return url
  if (widthPx == null) return null
  const w = tmdbWidth(widthPx)
  if (w > 1280) return url.includes('/t/p/original/') ? url : url.replace(sized, '$1w1280$3')
  return url.replace(sized, `$1w${w}$3`)
}
