// ASS/SSA over the video with jassub (libass in WebAssembly), using the MKV's own fonts.
// Every URL handed to jassub is absolute: Vite's ?url imports resolve to root-relative
// paths that the worker, which loads libass relative to itself, can follow.
// jassub 2 (libass 0.17.5: CVE-2026-61627, an out-of-bounds write in its line wrapping
// that a crafted subtitle reaches, is fixed there; 1.8 carried libass 0.17.3). Its
// worker is a module built by Vite from jassub's own files (?worker&url), and nothing of
// it evaluates text as code: the worker runs under the page's policy, with no
// 'unsafe-eval' (1.8's needed it, and had a 3.7 MB asm.js fallback that 2 has not).
import JASSUB from 'jassub'
import workerUrl from 'jassub/dist/worker/worker.js?worker&url'
import wasmUrl from 'jassub/dist/wasm/jassub-worker.wasm?url'
import wasmWorkerUrl from 'jassub/dist/wasm/jassub-worker.js?url'
import modernWasmUrl from 'jassub/dist/wasm/jassub-worker-modern.wasm?url'
import modernWasmWorkerUrl from 'jassub/dist/wasm/jassub-worker-modern.js?url'
import defaultFontUrl from 'jassub/dist/default.woff2?url'
import { api, ApiError, type FallbackScript } from '../api/client'
import type { Attachment, MediaStream } from '../api/types'
import { isAss, plainToAss } from './plainSubs'

const abs = (u: string) => new URL(u, window.location.href).href

// "Off" is a script with no lines on the same renderer. jassub 2's freeTrack takes the
// track out of libass and draws nothing after it, so the last line drawn stayed on the
// canvas; setting a track repaints at once, also while the video is paused.
const NO_LINES = '[Script Info]\nScriptType: v4.00+\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n'

// The renderer's own font (Liberation Sans, from jassub) has no Chinese, Japanese, Korean,
// Arabic or Thai: a plain track in those scripts was drawn as boxes. libass looks for a
// letter its line's font lacks in the default family, so a plain track (written as ASS in
// Liberation Sans, see plainSubs) with such letters gets the server's font for its script
// (GET /v1/subtitles/fallback-font, ?script=arab|thai; Chinese, Japanese and Korean with
// none) as its default. One default at a time: a track with letters of two such scripts
// gets the font of the one it has most of. Not a styled track: one of its styles may name
// a font that is not there (Arial), whose lines then fall to the default family whole,
// and those fonts have no Latin letters. Such a track keeps its own fonts as before.
const DEFAULT_FONT = 'liberation sans'
const SCRIPTS: [FallbackScript, RegExp][] = [
  ['cjk', /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/gu],
  ['arab', /\p{Script=Arabic}/gu],
  ['thai', /\p{Script=Thai}/gu],
]

/** The script whose fallback font a subtitle script needs (the one with most such letters), or null when its letters are all in the renderer's own font. */
export function fallbackScript(script: string): FallbackScript | null {
  let best: FallbackScript | null = null
  let most = 0
  for (const [name, letters] of SCRIPTS) {
    const n = script.match(letters)?.length ?? 0
    if (n > most) {
      best = name
      most = n
    }
  }
  return best
}

const FONT_MIME = /font|ttf|otf|truetype|opentype|woff/i
const FONT_EXT = /\.(ttf|otf|ttc|woff2?)$/i

export function fontAttachments(attachments: Attachment[] | undefined): Attachment[] {
  return (attachments ?? []).filter((a) => FONT_MIME.test(a.mime ?? '') || FONT_EXT.test(a.filename ?? ''))
}

/**
 * Fonts by their content (the SHA-256 the server names each by), kept while the page lives.
 * The episodes of a season carry the same fonts, megabytes of them (4.6 MB in the middle
 * file of the library, 27 MB in one of ten), and every episode's renderer fetched them all
 * again. Held to a budget of bytes: past it the longest unused is let go, and a font larger
 * than all of it is not kept.
 */
export class FontShelf {
  private kept = new Map<string, Uint8Array>() // in the order they were last used
  bytes = 0
  constructor(private budget: number) {}

  get(sha: string): Uint8Array | undefined {
    const font = this.kept.get(sha)
    if (font) {
      this.kept.delete(sha)
      this.kept.set(sha, font)
    }
    return font
  }

  put(sha: string, font: Uint8Array): void {
    if (font.byteLength > this.budget || this.kept.has(sha)) return
    this.kept.set(sha, font)
    this.bytes += font.byteLength
    for (const [old, bytes] of this.kept) {
      if (this.bytes <= this.budget) break
      this.kept.delete(old)
      this.bytes -= bytes.byteLength
    }
  }

  clear(): void {
    this.kept.clear()
    this.bytes = 0
  }
}

/**
 * How many bytes of fonts the page keeps: 128 MB (the library's largest file carries 79 MB
 * of them), less on a device that says it has little memory (Chromium's deviceMemory, in
 * GB: a phone).
 */
export function shelfBudget(deviceMemory: number | undefined): number {
  if (deviceMemory != null && deviceMemory <= 2) return 32 << 20
  if (deviceMemory != null && deviceMemory <= 4) return 64 << 20
  return 128 << 20
}

/** The page's fonts. */
export const fontShelf = new FontShelf(shelfBudget(typeof navigator === 'undefined' ? undefined : (navigator as { deviceMemory?: number }).deviceMemory))

export interface SubtitleRenderer {
  setTrack(sourceId: string, stream: MediaStream | null): Promise<void>
  /** The stream's clock starts this many seconds into the file (a remux started mid-file). */
  setOffset(seconds: number): void
  /** The viewer's delay: lines come this many seconds later (earlier when below 0), on any stream. */
  setDelay(seconds: number): void
  destroy(): void
}

/**
 * A font of a file: where it is in the file, its name, and what it is known by. That is
 * its content when the server names its fonts so (a font another file carries too is then
 * the same font), else the file and its place in it.
 */
interface FileFont {
  index: number
  name: string
  key: string
}

/**
 * The file's fonts, by their content as the server names them (/v1/sources/{id}/fonts: the
 * attachments that really are fonts). When it does not answer, the attachments the file
 * lists that look like fonts, each known by its place in this file, as before.
 */
async function fileFonts(sourceId: string, attachments: Attachment[] | undefined): Promise<FileFont[]> {
  try {
    return (await api.sourceFonts(sourceId)).map((f) => ({ index: f.index, name: f.filename, key: f.sha256 }))
  } catch (e) {
    console.warn('subtitles: the fonts were not named by their content, so they are fetched for this file alone:', e)
    return fontAttachments(attachments).map((a) => ({ index: a.index, name: a.filename, key: `${sourceId}/${a.index}` }))
  }
}

/** Fonts on their way, by what they are known by: two tracks that want one at a time share the asking. */
const fetching = new Map<string, Promise<Uint8Array | null>>()

/**
 * One font from the file, from the shelf when the page holds it. Fetched, it is retried once
 * unless the server said it is not there (a 4xx other than timeout / rate limit): a dropped
 * connection should not cost a font.
 */
function fetchFont(sourceId: string, font: FileFont): Promise<Uint8Array | null> {
  const held = fontShelf.get(font.key)
  if (held) return Promise.resolve(held)
  let coming = fetching.get(font.key)
  if (coming) return coming
  coming = (async () => {
    for (let attempt = 0; ; attempt++) {
      try {
        const bytes = await api.attachmentBytes(sourceId, font.index)
        fontShelf.put(font.key, bytes)
        return bytes
      } catch (e) {
        const final = e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429
        if (final || attempt >= 1) {
          console.warn(`subtitle font ${font.name || font.index} did not load:`, e)
          return null
        }
        await new Promise((r) => setTimeout(r, 600))
      }
    }
  })().finally(() => fetching.delete(font.key))
  fetching.set(font.key, coming)
  return coming
}

/**
 * One renderer per video element; tracks and fonts are swapped without rebuilding it.
 * [onFontsFailed] hears the names of fonts that could not be loaded: libass then draws
 * those styles in the fallback font, so signs and karaoke can look wrong.
 */
export function createSubtitleRenderer(video: HTMLVideoElement, onFontsFailed?: (names: string[]) => void): SubtitleRenderer {
  let instance: JASSUB | null = null
  // Fonts handed to libass, by what each is known by (its content: see FileFont). Only
  // fonts that loaded are recorded, so a failed one is tried again with the next track (it
  // used to be skipped for good).
  const loadedFonts = new Set<string>()
  let gen = 0
  let offset = 0
  let delay = 0
  // libass is asked for the line at the stream's time plus where it starts in the file, less
  // the viewer's delay.
  const clock = () => offset - delay
  // The server's fonts by script: each asked for once, by the first track that needs it
  // (none: null). handed: the families in the renderer's fonts (a server from before the
  // fonts by script answers each with the same one, handed once).
  const fallback = new Map<FallbackScript, Promise<{ family: string; bytes: Uint8Array } | null>>()
  const handed = new Set<string>()
  let defaultFont = DEFAULT_FONT
  const fallbackFont = (script: FallbackScript) => {
    let font = fallback.get(script)
    if (!font) {
      font = api.subtitleFallbackFont(script).catch((e: unknown) => {
        console.warn(`subtitles: the font for ${script} did not load:`, e)
        fallback.delete(script) // asked again by the next such track
        return null
      })
      fallback.set(script, font)
    }
    return font
  }

  const ensure = (subContent: string, fonts: Uint8Array[], my: number, family: string) => {
    if (instance) {
      // The renderer lives in the worker: its calls are messages, answered later. Fonts
      // first, so the new track's lines are laid out in them; a track chosen (or "off")
      // while they were on their way goes in after them and must not be undone.
      const r = instance.renderer
      const refamily = family !== defaultFont
      defaultFont = family
      void (fonts.length ? r.addFonts(fonts) : Promise.resolve(true))
        .then(() => (my === gen && refamily ? r.setDefaultFont(family) : undefined))
        .then(() => (my === gen ? r.setTrack(subContent) : undefined))
        .catch((e: unknown) => console.warn('subtitles:', e))
      return
    }
    defaultFont = family
    instance = new JASSUB({
      video,
      subContent,
      fonts,
      workerUrl: abs(workerUrl),
      wasmUrl: abs(wasmUrl),
      wasmWorkerUrl: abs(wasmWorkerUrl),
      modernWasmUrl: abs(modernWasmUrl),
      modernWasmWorkerUrl: abs(modernWasmWorkerUrl),
      availableFonts: { [DEFAULT_FONT]: abs(defaultFontUrl) },
      defaultFont: family,
      queryFonts: false,
      prescaleFactor: 1,
      timeOffset: clock(),
    })
  }

  return {
    setOffset(seconds) {
      offset = seconds
      if (instance) instance.timeOffset = clock()
    },
    setDelay(seconds) {
      delay = seconds
      if (!instance) return
      instance.timeOffset = clock()
      // Drawn again at once: while paused no new frame would ask for it.
      void instance.resize(true).catch(() => undefined)
    },
    async setTrack(sourceId, stream) {
      const my = ++gen
      if (!stream) {
        instance?.renderer.setTrack(NO_LINES).catch((e: unknown) => console.warn('subtitles:', e))
        return
      }
      const source = await api.source(sourceId)
      // The file's fonts this renderer has not been handed yet (one file may carry a font
      // twice), and their bytes: from the page's shelf, or fetched.
      const fontsOf = async () => {
        const seen = new Set<string>()
        const wanted = (await fileFonts(sourceId, source.attachments)).filter((f) => !loadedFonts.has(f.key) && !seen.has(f.key) && !!seen.add(f.key))
        return { wanted, fonts: await Promise.all(wanted.map((f) => fetchFont(sourceId, f))) }
      }
      // The file's fonts are for its styled tracks. A track said to be plain text is read
      // first: only if it turns out to be ASS after all are the fonts fetched for it.
      const saidStyled = stream.codec === 'ass' || stream.codec === 'ssa'
      const none = { wanted: [] as FileFont[], fonts: [] as (Uint8Array | null)[] }
      let [text, { wanted, fonts }] = await Promise.all([api.subtitleText(sourceId, stream.index), saidStyled ? fontsOf() : none])
      const styled = isAss(text)
      if (styled && !saidStyled) ({ wanted, fonts } = await fontsOf())
      if (my !== gen) return
      // libass reads ASS only: SubRip and WebVTT are written as ASS first (see plainSubs).
      // The picture as shown (a DVD's 720 x 480 is 4:3), which is the renderer's canvas.
      const video = (source.streams ?? []).find((s) => s.type === 'video')
      const shown = video ? { width: video.displayWidth ?? video.width ?? 0, height: video.displayHeight ?? video.height ?? 0 } : null
      const script = styled ? text : plainToAss(text, shown)
      const needs = styled ? null : fallbackScript(script)
      const extra = needs ? await fallbackFont(needs) : null
      if (my !== gen) return
      const family = extra ? extra.family.trim().toLowerCase() : DEFAULT_FONT
      const handing = extra && !handed.has(family) ? [extra.bytes] : []
      ensure(script, [...fonts.filter((f): f is Uint8Array => !!f), ...handing], my, family)
      if (extra) handed.add(family)
      const failed: string[] = []
      wanted.forEach((f, i) => (fonts[i] ? loadedFonts.add(f.key) : failed.push(f.name || `font ${f.index}`)))
      if (failed.length) onFontsFailed?.(failed)
    },
    destroy() {
      gen++
      void instance?.destroy().catch(() => {}) // the worker is ended either way
      instance = null
      handed.clear() // a renderer made after this one is handed the fonts again
      defaultFont = DEFAULT_FONT
    },
  }
}
