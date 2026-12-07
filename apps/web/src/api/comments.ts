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

/** "25 Jan 2019": comments are years old as often as hours, so the day says more than "ago". */
export function commentDate(iso: string): string {
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  return d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' })
}
