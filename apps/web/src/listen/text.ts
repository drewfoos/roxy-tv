// Lengths, days and what is said of an episode or a book, as plain words.
import type { ListenItem } from '../api/listen'

/** Where an item has its page, and a podcast its own. */
export const itemPath = (id: string) => '/podcasts/item/' + encodeURIComponent(id)
export const showPath = (id: string) => '/podcasts/show/' + encodeURIComponent(id)

/** 754000 -> "12:34", 4530000 -> "1:15:30". */
export function clock(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const two = (n: number) => String(n).padStart(2, '0')
  return h ? `${h}:${two(m)}:${two(s % 60)}` : `${m}:${two(s % 60)}`
}

/** "34 min", "1 hr 12 min", "under a minute". */
export function lasts(ms: number): string {
  const m = Math.round(ms / 60_000)
  if (m < 1) return 'under a minute'
  if (m < 60) return `${m} min`
  const h = Math.floor(m / 60)
  return m % 60 ? `${h} hr ${m % 60} min` : `${h} hr`
}

/** What is left of it: undefined where its length is not known. */
export function leftOf(item: ListenItem, positionMs = item.place?.positionMs ?? 0): number | undefined {
  return item.lengthMs ? Math.max(0, item.lengthMs - positionMs) : undefined
}

/** How much of it was heard, 0 to 1. */
export function shareOf(item: ListenItem, positionMs = item.place?.positionMs ?? 0): number {
  return item.lengthMs ? Math.max(0, Math.min(1, positionMs / item.lengthMs)) : 0
}

export const begun = (item: ListenItem) => !!item.place && !item.place.finished && item.place.positionMs > 0

/** "Today", "Yesterday", "Tuesday" within the week, "Dec 14"; "Dec 14, 2024" where the day alone could be taken for a later one. */
export function dayOf(iso: string | undefined, now = new Date()): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  const day = (x: Date) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime()
  const ago = Math.round((day(now) - day(d)) / 86_400_000)
  if (ago === 0) return 'Today'
  if (ago === 1) return 'Yesterday'
  if (ago > 1 && ago < 7) return d.toLocaleDateString('en-US', { weekday: 'long' })
  return d.toLocaleDateString('en-US', d.getFullYear() === now.getFullYear() || (ago > 0 && ago < 300) ? { month: 'short', day: 'numeric' } : { month: 'short', day: 'numeric', year: 'numeric' })
}

/** Which one of its show it is: "S2 E14", "E14", "Trailer", "Bonus". */
export function numberOf(item: ListenItem): string {
  if (item.part === 'trailer') return 'Trailer'
  if (item.part === 'bonus') return 'Bonus'
  if (!item.number) return ''
  return item.season ? `S${item.season} E${item.number}` : `E${item.number}`
}

/** How long it is, or how much is left of one that was begun, or that it was heard. */
export function howLong(item: ListenItem, positionMs?: number): string {
  if (item.place?.finished && positionMs == null) return 'Played'
  const at = positionMs ?? item.place?.positionMs ?? 0
  const left = leftOf(item, at)
  if (left == null) return ''
  return at > 0 ? (left < 60_000 ? 'Under a minute left' : `${lasts(left)} left`) : lasts(left)
}

/** Whose it is: the show of an episode, the writer of a book. */
export const byOf = (item: ListenItem) => (item.kind === 'book' ? (item.author ?? '') : (item.showTitle ?? item.author ?? ''))

/** 1.25 -> "1.25×", 1 -> "1×". */
export const speedText = (speed: number) => `${Number(speed.toFixed(2))}×`

/** What the trouble of a show is, in words. */
export function troubleOf(t: string | undefined): string {
  switch (t) {
    case undefined:
      return ''
    case 'gone':
      return 'Its server says this podcast has ended. What is here stays.'
    case 'missing':
      return "Its server doesn't have it at that address any more. What is here stays."
    case 'locked':
      return "Its server doesn't let Roxy in any more. If it's a paid podcast, its address may have changed."
    case 'no_feed':
      return "What its server sends isn't a podcast right now. Roxy keeps trying."
    case 'too_large':
      return 'Its list of episodes is too large to read.'
    default:
      return "Its server isn't answering right now. Roxy keeps trying."
  }
}
