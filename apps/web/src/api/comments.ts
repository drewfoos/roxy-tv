/**
 * Comments on an episode, read from Trakt by the server (docs/api/comments.md). Their text
 * is Trakt users' writing: it is shown as text, and no markup is built from it.
 */

export type CommentSort = 'likes' | 'newest' | 'oldest' | 'replies'

/** A stretch of a comment's text; `spoiler`: it stays covered until the reader uncovers it. */
export interface CommentPart {
  text: string
  spoiler?: boolean
}

export interface Comment {
  id: number
  parts: CommentPart[]
  /** The whole comment is a spoiler. */
  spoiler: boolean
  review?: boolean
  likes: number
  replies: number
  createdAt: string
  user: string
  /** What its writer gave the episode, 1 to 10. */
  rating?: number
}

export interface CommentsPage {
  /** False: the server has no Trakt key, and there is nothing to show. */
  enabled: boolean
  source?: string
  /** The episode's page at Trakt. */
  url?: string
  /** False (with no problem): Trakt has no such episode. */
  known?: boolean
  /** Why there are none just now: Trakt refuses the server's key, asked for a pause, or does not answer. */
  problem?: 'key' | 'busy' | 'down' | string
  sort?: CommentSort
  sorts?: CommentSort[]
  page: number
  pages: number
  total: number
  comments: Comment[]
}

export const SORT_LABELS: Record<CommentSort, string> = {
  likes: 'Most liked',
  newest: 'Newest',
  oldest: 'Oldest',
  replies: 'Most replies',
}

/** One line for a page of comments that has none to show, or null when it has some. */
export function emptyLine(page: CommentsPage, admin: boolean): string | null {
  if (!page.enabled) return null
  switch (page.problem) {
    case 'key':
      return admin
        ? 'Trakt refuses this server\'s key. It may have been deleted for not being used: enter it again under Account, Keys.'
        : 'Comments are not available right now.'
    case 'busy':
      return 'Trakt asked for a pause. Comments are back in a minute or two.'
    case 'down':
      return 'Trakt did not answer. Try again in a moment.'
  }
  if (page.problem) return 'Comments are not available right now.'
  if (!page.known) return 'Trakt has no page for this episode, so there are no comments to show.'
  if (page.comments.length === 0) return 'Nobody has written about this episode at Trakt yet.'
  return null
}

/** Pages of one list joined: a comment Trakt moved onto the next page meanwhile is listed once. */
export function joined(first: Comment[], more: Comment[]): Comment[] {
  const seen = new Set<number>()
  return [...first, ...more].filter((c) => !seen.has(c.id) && !!seen.add(c.id))
}

/**
 * "5 years ago", the way a comment section says when: the unit that fits, whole and
 * rounded down. [commentDate] has the day itself (shown when the pointer rests on this).
 */
export function ago(iso: string, now: number = Date.now()): string {
  const then = new Date(iso).getTime()
  if (Number.isNaN(then)) return ''
  const s = Math.floor((now - then) / 1000) // (a clock that is ahead: under a minute, "just now")
  const say = (n: number, unit: string) => `${n} ${unit}${n === 1 ? '' : 's'} ago`
  if (s < 60) return 'just now'
  if (s < 3600) return say(Math.floor(s / 60), 'minute')
  if (s < 86400) return say(Math.floor(s / 3600), 'hour')
  const days = Math.floor(s / 86400)
  if (days < 7) return say(days, 'day')
  if (days < 30) return say(Math.floor(days / 7), 'week')
  if (days < 365) return say(Math.floor(days / 30), 'month')
  return say(Math.floor(days / 365), 'year')
}

/** "41", "1.2K", "320K", "4.8M": a count as short as a comment section shows it. */
export function compactCount(n: number): string {
  if (n < 1000) return String(Math.max(0, Math.floor(n)))
  const short = (v: number, unit: string) => (v < 10 ? (Math.floor(v * 10) / 10).toString().replace(/\.0$/, '') : String(Math.floor(v))) + unit
  return n < 1_000_000 ? short(n / 1000, 'K') : short(n / 1_000_000, 'M')
}

/**
 * The circle that stands for a writer (the server sends no pictures of Trakt's users): the
 * first letter or digit of the name, on a colour that is always the same for that name.
 */
export function avatarOf(name: string): { letter: string; hue: number } {
  const first = Array.from(name).find((ch) => /[\p{L}\p{N}]/u.test(ch)) ?? '?'
  let h = 0
  for (const ch of name) h = (h * 31 + (ch.codePointAt(0) ?? 0)) % 360
  return { letter: first.toUpperCase(), hue: h }
}

/** "25 Jan 2019": the day itself, for when "5 years ago" is not enough. */
export function commentDate(iso: string): string {
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  return d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' })
}
