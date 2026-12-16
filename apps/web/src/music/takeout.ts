import { IMPORT_PIECE } from '../api/music'

/**
 * A Google Takeout's history file (Takeout → "YouTube and YouTube Music" → history:
 * watch-history.html, Takeout's own default, or watch-history.json), read in the browser and
 * sent to the server as it is, in pieces: a history of years is larger than a request may
 * be. What an entry means is the server's to read (music/imported.go); here it only has to
 * be cut into its entries.
 */

/** What begins an entry of the history as a web page (the server's TakeoutPageEntry). */
export const PAGE_ENTRY = '<p class="mdl-typography--title">'

/** The most entries of the web page one request sends: each is about 1.5 KB of the page. */
export const PAGE_PIECE = 2000

/**
 * The file's entries: of the JSON file, its list; of the web page, the page's text from
 * each entry's head to the next's. Or an error that says what the file is not.
 */
export function takeoutEntries(text: string): unknown[] {
  if (text.trimStart().startsWith('<')) {
    const parts = text.split(PAGE_ENTRY)
    if (parts.length < 2) throw new Error('This page holds no history. Pick watch-history.html from Takeout/YouTube and YouTube Music/history.')
    return parts.slice(1).map((p) => PAGE_ENTRY + p)
  }
  let read: unknown
  try {
    read = JSON.parse(text)
  } catch {
    throw new Error('This is not a Takeout history file. Pick watch-history.html or watch-history.json from Takeout/YouTube and YouTube Music/history.')
  }
  if (!Array.isArray(read)) throw new Error('This is not a Takeout history file: watch-history.json is a list of what was played.')
  return read
}

/** How many entries go in one request: fewer of the web page's, which are larger. */
export const pieceOf = (entries: unknown[]) => (typeof entries[0] === 'string' ? PAGE_PIECE : IMPORT_PIECE)

/**
 * Sends every entry, a piece at a time, one after another, saying after each how many
 * went. A piece that fails stops the sending (the server keeps what came: sending the file
 * again adds only what it does not have). read: how many the server took for things played.
 */
export async function sendInPieces(
  entries: unknown[],
  send: (piece: unknown[]) => Promise<{ read: number; added: number }>,
  sent: (done: number, added: number) => void,
  size = pieceOf(entries),
): Promise<{ read: number; added: number }> {
  let added = 0
  let read = 0
  for (let i = 0; i < entries.length; i += size) {
    const piece = entries.slice(i, i + size)
    const r = await send(piece)
    added += r.added
    read += r.read
    sent(i + piece.length, added)
  }
  return { read, added }
}
