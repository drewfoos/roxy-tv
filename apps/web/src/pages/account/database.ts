import type { DatabaseStatement } from '../../api/admin'

/** A size in the unit that reads best: "812 KB", "24.3 MB", "1.20 GB". */
export function bytesText(n: number): string {
  if (!(n > 0)) return '0 KB'
  const kb = n / 1024
  if (kb < 1000) return `${Math.max(1, Math.round(kb))} KB`
  const mb = kb / 1024
  if (mb < 1000) return `${mb < 100 ? mb.toFixed(1) : Math.round(mb)} MB`
  return `${(mb / 1024).toFixed(2)} GB`
}

/** A time given in milliseconds: "0.04 ms", "3.2 ms", "850 ms", "12.4 s", "3 min 20 s", "2 h 5 min". */
export function msText(ms: number): string {
  if (!(ms > 0)) return '0 ms'
  if (ms < 1) return `${ms.toFixed(2)} ms`
  if (ms < 100) return `${ms.toFixed(1)} ms`
  if (ms < 1000) return `${Math.round(ms)} ms`
  const s = ms / 1000
  if (s < 60) return `${s.toFixed(1)} s`
  const min = Math.floor(s / 60)
  if (min < 60) return `${min} min ${Math.round(s - min * 60)} s`
  return `${Math.floor(min / 60)} h ${min % 60} min`
}

/** A count with its thousands apart: 1234567 is "1,234,567". */
export function countText(n: number): string {
  return Math.round(n).toLocaleString('en-US')
}

/** How often, in words: "once", "twice", "1,200 times". */
export function timesText(n: number): string {
  return n === 1 ? 'once' : n === 2 ? 'twice' : `${countText(n)} times`
}

/** How long ago an ISO time was, in words: "4 minutes", "3 hours", "2 days". */
export function sinceText(iso: string, now = Date.now()): string {
  const at = Date.parse(iso)
  if (!Number.isFinite(at)) return ''
  const min = Math.max(0, Math.round((now - at) / 60000))
  const say = (n: number, unit: string) => `${n} ${unit}${n === 1 ? '' : 's'}`
  if (min < 1) return 'under a minute'
  if (min < 60) return say(min, 'minute')
  if (min < 48 * 60) return say(Math.round(min / 60), 'hour')
  return say(Math.round(min / 1440), 'day')
}

/**
 * How many of a statement's runs were slow (took longer than slowFromMs), by its
 * histogram: the runs in the buckets that lie wholly above the mark.
 */
export function slowRuns(s: DatabaseStatement, bucketsMs: number[], slowFromMs: number): number {
  let n = 0
  for (let i = 0; i < s.hist.length; i++) {
    // Bucket i holds the runs above bucketsMs[i - 1] (above nothing for the first).
    const from = i === 0 ? 0 : (bucketsMs[i - 1] ?? Infinity)
    if (from >= slowFromMs) n += s.hist[i] ?? 0
  }
  return n
}
