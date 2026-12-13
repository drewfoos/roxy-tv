// A song's own address: what is in the address bar while "now playing" is open, and what
// "Copy link" gives. Opened, it shows that song (pages/Music.tsx, MusicSongPage).

/** The path of a song's own page. */
export function songPath(id: string): string {
  return '/music/song/' + encodeURIComponent(id)
}

/** Whether a path is a song's own. */
export function isSongPath(path: string): boolean {
  return path.startsWith('/music/song/')
}

// While "now playing" is open the address bar holds the song's address in place of the
// page's (MusicBar does that to the browser's own entry for the page). The entry can be
// left while it holds it: by a link followed from the panel, by Back. What it was lent is
// then given back before a new entry is made (MusicBar), and an entry come back to by
// Back or Forward that still holds a song's address is known here as the page it is
// (MusicSongPage shows that page). Kept by the router's own name for the entry.
const lent = new Map<string, string>()

function entryKey(): string | undefined {
  return (window.history.state as { key?: string } | null)?.key
}

/** The entry in view now holds a song's address; `page` is the address that is its own. */
export function addressLent(page: string): void {
  const key = entryKey()
  if (key) lent.set(key, page)
}

/** The entry in view has its own address again. */
export function addressReturned(): void {
  const key = entryKey()
  if (key) lent.delete(key)
}

/** The page whose entry this is, when the entry in view was lent a song's address and still holds it. */
export function ownAddress(): string | undefined {
  const key = entryKey()
  if (!key || !isSongPath(window.location.pathname)) return undefined
  return lent.get(key)
}

/** For tests: no entry holds a lent address. */
export function forgetLentAddresses(): void {
  lent.clear()
}

/** The whole address of a song, to hand to somebody. */
export function songLink(id: string, origin: string = window.location.origin): string {
  return origin + songPath(id)
}

// "Now playing" is the bar's to open; a page that wants it open (a song arrived at by its
// link) asks here. Asked before the bar is there, the wish is kept until it is.
const openers = new Set<() => void>()
let wished = false

/** Opens "now playing". */
export function openNowPlaying(): void {
  if (openers.size === 0) wished = true
  else openers.forEach((open) => open())
}

/** The bar says how "now playing" is opened; it is opened at once when that was wished for already. */
export function onOpenNowPlaying(open: () => void): () => void {
  openers.add(open)
  if (wished) {
    wished = false
    open()
  }
  return () => {
    openers.delete(open)
  }
}
