import { IMPORT_PIECE } from '../api/music'

/**
 * A Google Takeout's history file (Takeout → "YouTube and YouTube Music" → history:
 * watch-history.html, Takeout's own default, or watch-history.json), read in the browser and
 * sent to the server as it is, in pieces. A history of years is a hundred megabytes: it is
 * read a slice at a time and cut into its entries as it comes, so the page never holds more
 * than a slice and a piece of it (read whole, it was several times its size in a tab's
 * memory). What an entry means is the server's to read (music/imported.go); here it only
 * has to be cut into its entries. The app does the same (music/Takeout.kt).
 */

/** What begins an entry of the history as a web page (the server's TakeoutPageEntry). */
export const PAGE_ENTRY = '<p class="mdl-typography--title">'

/** The most entries of the web page one request sends: each is about 1.5 KB of the page. */
export const PAGE_PIECE = 2000

/** How much of the file is read at a time. */
export const SLICE_BYTES = 4 << 20

/** Cuts text that comes a part at a time into entries. */
export interface Cutter {
  /** The entries the text completes. */
  push(text: string): unknown[]
  /** The entries left when the text has ended. */
  end(): unknown[]
  /** How many entries a request takes of this kind. */
  readonly piece: number
}

/** The history as a web page: its text from each entry's head to the next's, as a string. */
export class PageCutter implements Cutter {
  readonly piece = PAGE_PIECE
  private held = ''
  private started = false

  push(text: string): unknown[] {
    this.held += text
    const out: string[] = []
    for (;;) {
      if (!this.started) {
        const at = this.held.indexOf(PAGE_ENTRY)
        if (at < 0) {
          // (the head may be cut between two parts: keep what could be its start)
          this.held = this.held.slice(Math.max(0, this.held.length - PAGE_ENTRY.length))
          return out
        }
        this.held = this.held.slice(at)
        this.started = true
      }
      const next = this.held.indexOf(PAGE_ENTRY, PAGE_ENTRY.length)
      if (next < 0) return out
      out.push(this.held.slice(0, next))
      this.held = this.held.slice(next)
    }
  }

  end(): unknown[] {
    if (!this.started) throw new Error('This page holds no history. Pick watch-history.html from Takeout/YouTube and YouTube Music/history.')
    const last = this.held
    this.held = ''
    return last ? [last] : []
  }
}

/** The history as JSON: the list's entries, each read on its own. */
export class ListCutter implements Cutter {
  readonly piece = IMPORT_PIECE
  private state: 'before' | 'inside' | 'ended' = 'before'
  private entry = ''
  private depth = 0
  private inText = false
  private escaped = false

  push(text: string): unknown[] {
    const out: unknown[] = []
    for (const ch of text) {
      if (this.state === 'ended') {
        if (ch.trim()) throw notAList()
        continue
      }
      if (this.state === 'before') {
        if (ch === '﻿' || !ch.trim()) continue
        if (ch !== '[') throw new Error('This is not a Takeout history file. Pick watch-history.html or watch-history.json from Takeout/YouTube and YouTube Music/history.')
        this.state = 'inside'
        continue
      }
      if (this.inText) {
        this.entry += ch
        if (this.escaped) this.escaped = false
        else if (ch === '\\') this.escaped = true
        else if (ch === '"') this.inText = false
        continue
      }
      if (this.depth === 0) {
        // Between entries: a comma, the list's end, or the start of the next one.
        if (!ch.trim() || ch === ',') continue
        if (ch === ']') {
          this.state = 'ended'
          continue
        }
        if (ch !== '{') throw notAList()
      }
      this.entry += ch
      if (ch === '"') this.inText = true
      else if (ch === '{' || ch === '[') this.depth++
      else if (ch === '}' || ch === ']') {
        this.depth--
        if (this.depth === 0) {
          out.push(JSON.parse(this.entry))
          this.entry = ''
        }
      }
    }
    return out
  }

  end(): unknown[] {
    if (this.state !== 'ended') throw new Error('The file ends in the middle of the history: was it downloaded whole?')
    return []
  }
}

const notAList = () => new Error('This is not a Takeout history file: watch-history.json is a list of what was played.')

/** The cutter for a file that begins with this text: a web page or a JSON list. */
export const cutterFor = (start: string): Cutter => (start.trimStart().startsWith('<') ? new PageCutter() : new ListCutter())

/** A slice of a file as bytes (FileReader: read the same in every browser). */
function sliceBytes(f: Blob, from: number, to: number): Promise<ArrayBuffer> {
  return new Promise((resolve, reject) => {
    const r = new FileReader()
    r.onload = () => resolve(r.result as ArrayBuffer)
    r.onerror = () => reject(new Error('The file could not be read.'))
    r.readAsArrayBuffer(f.slice(from, to))
  })
}

/**
 * Reads the file a slice at a time, cuts it into entries, and sends them a piece at a time,
 * one piece after another, saying after each how far it came. A piece that fails stops the
 * sending (the server keeps what came: sending the file again adds only what it does not
 * have). read: how many the server took for things played.
 */
export async function sendTakeout(
  file: Blob,
  send: (piece: unknown[]) => Promise<{ read: number; added: number }>,
  sent: (entries: number, bytes: number) => void,
  slice = SLICE_BYTES,
): Promise<{ entries: number; read: number; added: number }> {
  const decoder = new TextDecoder('utf-8')
  let cutter: Cutter | null = null
  let waiting: unknown[] = []
  let entries = 0
  let read = 0
  let added = 0
  let bytesDone = 0
  const flush = async (all: boolean) => {
    while (cutter && waiting.length >= (all ? 1 : cutter.piece)) {
      const piece = waiting.slice(0, cutter.piece)
      waiting = waiting.slice(piece.length)
      const r = await send(piece)
      entries += piece.length
      read += r.read
      added += r.added
      sent(entries, bytesDone)
    }
  }
  for (let at = 0; at < file.size; at += slice) {
    const end = Math.min(file.size, at + slice)
    const text = decoder.decode(await sliceBytes(file, at, end), { stream: end < file.size })
    bytesDone = end
    cutter ??= cutterFor(text)
    waiting.push(...cutter.push(text))
    await flush(false)
  }
  if (!cutter) throw new Error('The file is empty.')
  waiting.push(...cutter.end())
  await flush(true)
  return { entries, read, added }
}
