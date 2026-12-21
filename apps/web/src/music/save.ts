// Saving music as files ("Download" in a menu). The browser saves what an address sends
// as an attachment when it is sent there by a link that says so; the server names the
// file (a song by what it is, an album or a playlist as a ZIP: docs/api/music.md).
import { errorOfAnswer } from '../api/client'
import { mediaPass } from '../app/mediaPass'

/**
 * Has the browser save what is at `address` (one of the music download addresses, on
 * this server). Nothing is read into the page: an album can be gigabytes.
 */
export function saveFile(address: string): void {
  const link = document.createElement('a')
  link.href = address
  // The server's own name for the file is used; the attribute says "save, do not open".
  link.download = ''
  link.rel = 'noopener'
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  link.remove()
}

export type DownloadKind = 'song' | 'album' | 'playlist'

/** How long the server may take to say whether it sends a download. */
export const DOWNLOAD_CHECK_MS = 20_000
/**
 * After an archive's check: the moment the server is given to see the check go and give
 * its place among the archives being written back (two a person), before the download
 * itself asks for one.
 */
export const ARCHIVE_GIVE_BACK_MS = 400

export interface DownloadOutcome {
  ok: boolean
  /** What to say: "Downloading the album", or why it is not. */
  said: string
}

/**
 * Asks the server whether it will send the download, and only then has the browser save
 * it. Whatever the server answered, the page said "Downloading…" and the browser saved a
 * file called download.json that failed (signed out, too many downloads at once, a
 * failure of the server's): the browser's own list of downloads was the only place that
 * said so, and never why (audit 2026-12-20 WG-7).
 *
 * The check is the download's own request, given up once its first answer says yes: the
 * server makes an album's or a playlist's archive as it sends it and answers nothing but
 * GET for it. A refused media pass (the browser's cookie) is asked for anew once.
 */
export async function startDownload(address: string, kind: DownloadKind): Promise<DownloadOutcome> {
  let look = await check(address)
  if (look.status === 401) {
    await mediaPass.renew()
    look = await check(address)
  }
  if (look.status >= 200 && look.status < 300) {
    if (kind !== 'song') await new Promise((r) => setTimeout(r, ARCHIVE_GIVE_BACK_MS))
    saveFile(address)
    return { ok: true, said: `Downloading the ${kind}` }
  }
  return { ok: false, said: `Couldn't download the ${kind}. ${refusal(look, kind)}` }
}

interface Look {
  /** 0: no answer; -1: no answer in time. */
  status: number
  code: string
  /** What the table of codes says for the answer (docs/api/errors.md), with its reference. */
  words: string
}

async function check(address: string): Promise<Look> {
  const stop = new AbortController()
  let late = false
  const limit = setTimeout(() => {
    late = true
    stop.abort()
  }, DOWNLOAD_CHECK_MS)
  try {
    const res = await fetch(address, { signal: stop.signal, cache: 'no-store' })
    if (res.ok) {
      stop.abort() // the download itself is the browser's to make
      return { status: res.status, code: '', words: '' }
    }
    let body: unknown = null
    if ((res.headers.get('content-type') ?? '').includes('json')) {
      try {
        body = await res.json()
      } catch {
        /* cut short: the status says enough */
      }
    } else if (res.status >= 502 && res.status <= 504) {
      // A proxy in front of the server answering for it: the server is not there.
      return { status: 0, code: '', words: '' }
    }
    const e = errorOfAnswer(res.status, res.headers, body)
    return { status: res.status, code: e.code, words: e.message }
  } catch {
    return { status: late ? -1 : 0, code: '', words: '' }
  } finally {
    clearTimeout(limit)
  }
}

/**
 * Why a download was refused: the table's words for the server's code (docs/api/errors.md,
 * through errorOfAnswer), with this page's own words where the table's speak of a video.
 */
export function refusal(l: Look, kind: DownloadKind): string {
  if (l.status === -1) return "Roxy didn't answer in time. Try again."
  if (l.status === 0) return "Can't reach your Roxy server. Try again when it's back."
  if (l.code === 'file_gone') return kind === 'song' ? 'This song is no longer on the server.' : `That ${kind} isn't in the library any more.`
  if (l.status === 401 && (l.code === '' || l.code === 'unauthorized') && !/signed out|account/i.test(l.words))
    return 'Roxy did not take this browser\'s sign-in for it. Reload the page and try again.'
  if (l.status === 404 && (l.code === '' || l.code === 'not_found')) return `That ${kind} isn't in the library any more.`
  if (l.status === 429 && !l.code) return 'Roxy is busy. Wait a moment and try again.'
  return l.words || `Roxy refused it (error ${l.status}). Try again.`
}
