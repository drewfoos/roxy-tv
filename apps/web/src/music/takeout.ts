import { IMPORT_PIECE } from '../api/music'

/**
 * A Google Takeout's history file (Takeout → "YouTube and YouTube Music" → history, in
 * JSON: watch-history.json), read in the browser and sent to the server as it is, in
 * pieces: a history of years is larger than a request may be. What an entry means is the
 * server's to read (music/imported.go); here it only has to be the file's list.
 */

/** The file's entries, or an error that says what the file is not. */
export function takeoutEntries(text: string): unknown[] {
  let read: unknown
  try {
    read = JSON.parse(text)
  } catch {
    throw new Error('This file is not JSON. In Takeout, pick JSON as the format of the history, then choose watch-history.json.')
  }
  if (!Array.isArray(read)) throw new Error('This is not a Takeout history file: watch-history.json is a list of what was played.')
  return read
}

/**
 * Sends every entry, IMPORT_PIECE at a time, one after another, saying after each how
 * many went. A piece that fails stops the sending (the server keeps what came: sending
 * the file again adds only what it does not have).
 */
export async function sendInPieces(entries: unknown[], send: (piece: unknown[]) => Promise<{ added: number }>, sent: (done: number, added: number) => void): Promise<number> {
  let added = 0
  for (let i = 0; i < entries.length; i += IMPORT_PIECE) {
    const piece = entries.slice(i, i + IMPORT_PIECE)
    added += (await send(piece)).added
    sent(i + piece.length, added)
  }
  return added
}
