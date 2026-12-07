import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { api } from '../api/client'
import { SORT_LABELS, ago, avatarOf, commentDate, compactCount, emptyLine, joined, type Comment, type CommentSort, type CommentsPage } from '../api/comments'
import { isEpisode } from '../api/items'
import type { Item } from '../api/types'
import { useSession } from '../app/useSession'

/**
 * What people wrote about an episode at Trakt, under the player. Only an episode has the
 * section, and only on a server that shows comments (the login's `comments`, from
 * /v1/auth/me): elsewhere there is nothing, not a heading that comes and goes.
 */
export function Comments({ item }: { item: Item }) {
  const s = useSession()
  if (!s?.comments || !isEpisode(item)) return null
  return <EpisodeComments itemId={item.id} admin={!!s.isAdmin} />
}

/**
 * Laid out the way the comment section people know best is (YouTube's, measured): a
 * count and an order at the top, then each comment as a circle for its writer, a line of
 * name and "5 years ago", the text (four lines, then "Read more"), its likes, and a
 * toggle that opens and closes its replies.
 *
 * Nothing is asked until the section comes into view: the server tells Trakt which
 * episode it is when it asks, and a viewer who never scrolls down has asked for nothing.
 * Spoilers stay covered (and are not in the page at all) until they are uncovered; a
 * comment's text is shown as text.
 */
function EpisodeComments({ itemId, admin }: { itemId: string; admin: boolean }) {
  const [sort, setSort] = useState<CommentSort>('likes')
  const [first, setFirst] = useState<CommentsPage | null>(null)
  const [more, setMore] = useState<Comment[]>([])
  const [page, setPage] = useState(1)
  const [busy, setBusy] = useState(false)
  const [failed, setFailed] = useState(false)
  const [seen, setSeen] = useState(false)
  const box = useRef<HTMLElement | null>(null)
  // The answer in hand belongs to this ask: a slower, older one is dropped.
  const ask = useRef(0)

  useEffect(() => {
    if (seen) return
    const el = box.current
    if (!el || typeof IntersectionObserver === 'undefined') {
      setSeen(true)
      return
    }
    const io = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting)) setSeen(true)
    }, { rootMargin: '200px' })
    io.observe(el)
    return () => io.disconnect()
  }, [seen])

  const load = useCallback(async (which: CommentSort, n: number) => {
    const mine = ++ask.current
    setBusy(true)
    setFailed(false)
    try {
      const got = await api.comments(itemId, which, n)
      if (mine !== ask.current) return
      if (n === 1) {
        setFirst(got)
        setMore([])
      } else setMore((m) => [...m, ...got.comments])
      setPage(n)
    } catch {
      if (mine === ask.current) setFailed(true)
    } finally {
      if (mine === ask.current) setBusy(false)
    }
  }, [itemId])

  useEffect(() => {
    if (seen) void load(sort, 1)
  }, [seen, sort, load])

  const all = first ? joined(first.comments, more) : []
  const line = first ? emptyLine(first, admin) : null
  // The key was taken away since this login last asked: there is nothing to show.
  if (first && !first.enabled) return null

  return (
    <section className="comments" aria-label="Comments" ref={box}>
      <header className="comments__head">
        <h2 className="comments__title">{first && first.total > 0 ? `${first.total.toLocaleString()} ${first.total === 1 ? 'Comment' : 'Comments'}` : 'Comments'}</h2>
        {first?.enabled && all.length > 1 && (
          <label className="comments__sortby">
            <IconSort />
            <span>Sort by</span>
            <select className="comments__sort" aria-label="Order of the comments" value={sort} onChange={(e) => setSort(e.target.value as CommentSort)}>
              {(first.sorts ?? ['likes', 'newest']).map((s) => (
                <option key={s} value={s}>
                  {SORT_LABELS[s] ?? s}
                </option>
              ))}
            </select>
          </label>
        )}
        {first?.url && (
          <a className="comments__from" href={first.url} target="_blank" rel="noopener noreferrer">
            from Trakt
          </a>
        )}
      </header>
      {!first && !failed && <p className="comments__line">{seen ? 'Loading…' : ''}</p>}
      {failed && (
        <p className="comments__line">
          The comments could not be loaded.{' '}
          <button className="link" onClick={() => void load(sort, first ? page : 1)}>
            Try again
          </button>
        </p>
      )}
      {line && <p className="comments__line">{line}</p>}
      {all.length > 0 && (
        <ol className="comments__list">
          {all.map((c) => (
            <CommentRow key={c.id} comment={c} />
          ))}
        </ol>
      )}
      {first && page < first.pages && (
        <button className="comments__more" disabled={busy} onClick={() => void load(sort, page + 1)}>
          <IconChevron />
          {busy ? 'Loading…' : 'Show more comments'}
        </button>
      )}
    </section>
  )
}

function CommentRow({ comment: c, reply = false }: { comment: Comment; reply?: boolean }) {
  const [shown, setShown] = useState(!c.spoiler)
  const [replies, setReplies] = useState<Comment[] | null>(null)
  const [open, setOpen] = useState(false)
  const [state, setState] = useState<'idle' | 'loading' | 'failed'>('idle')
  // Opening asks once; after that the toggle only shows and hides what was read.
  const toggleReplies = async () => {
    if (open) return setOpen(false)
    if (replies) return setOpen(true)
    setState('loading')
    try {
      setReplies((await api.commentReplies(c.id)).comments)
      setOpen(true)
      setState('idle')
    } catch {
      setState('failed')
    }
  }
  const who = avatarOf(c.user)
  const when = ago(c.createdAt)
  const count = c.replies === 1 ? '1 reply' : `${compactCount(c.replies)} replies`
  return (
    <li className={'comment' + (reply ? ' comment--reply' : '')}>
      <span className="comment__avatar" style={{ background: `hsl(${who.hue} 42% 36%)` }} aria-hidden="true">
        {who.letter}
      </span>
      <div className="comment__main">
        <div className="comment__who">
          <b>{c.user}</b>
          {when && <time dateTime={c.createdAt} title={commentDate(c.createdAt)}>{when}</time>}
          {c.rating ? <span className="comment__fact">rated it {c.rating}/10</span> : null}
          {c.review ? <span className="comment__fact">review</span> : null}
        </div>
        {shown ? (
          <ClampedText parts={c.parts} />
        ) : (
          <button className="comment__cover" onClick={() => setShown(true)}>
            This comment has spoilers. Show it
          </button>
        )}
        <div className="comment__foot">
          <span className="comment__likes" title={c.likes === 1 ? '1 like' : `${c.likes.toLocaleString()} likes`}>
            <IconThumb />
            {c.likes > 0 && <span>{compactCount(c.likes)}</span>}
          </span>
        </div>
        {c.replies > 0 && (
          <button className="comment__replies" aria-expanded={open} disabled={state === 'loading'} onClick={() => void toggleReplies()}>
            <IconChevron up={open} />
            {state === 'loading' ? 'Loading…' : state === 'failed' ? 'Replies could not be loaded. Try again' : count}
          </button>
        )}
        {open && replies && replies.length > 0 && (
          <ol className="comments__list comments__list--replies">
            {replies.map((r) => (
              <CommentRow key={r.id} comment={r} reply />
            ))}
          </ol>
        )}
      </div>
    </li>
  )
}

/** How many lines of a comment show before "Read more" (the stylesheet's clamp is the same number). */
export const CLAMP_LINES = 4

/**
 * A comment's text: four lines, then "Read more", and "Show less" to fold it again. Whether
 * a text is longer than that is measured (it depends on the width it has), and measured
 * again when the width changes or a spoiler in it is uncovered.
 */
function ClampedText({ parts }: { parts: Comment['parts'] }) {
  const ref = useRef<HTMLParagraphElement | null>(null)
  const [long, setLong] = useState(false)
  const [open, setOpen] = useState(false)
  const [uncovered, setUncovered] = useState(0)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el || open) return
    const look = () => setLong(el.scrollHeight > el.clientHeight + 1)
    look()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(look)
    ro.observe(el)
    return () => ro.disconnect()
  }, [open, uncovered, parts])
  return (
    <>
      <p ref={ref} className={'comment__text' + (open ? '' : ' comment__text--clamped')}>
        {parts.map((p, i) => (p.spoiler ? <Covered key={i} text={p.text} onShown={() => setUncovered((n) => n + 1)} /> : <span key={i}>{p.text}</span>))}
      </p>
      {(long || open) && (
        <button className="comment__readmore" aria-expanded={open} onClick={() => setOpen((o) => !o)}>
          {open ? 'Show less' : 'Read more'}
        </button>
      )}
    </>
  )
}

/** A stretch of text that stays out of the page until the reader asks for it. */
function Covered({ text, onShown }: { text: string; onShown?: () => void }) {
  const [open, setOpen] = useState(false)
  if (open) return <span className="comment__spoiled">{text}</span>
  return (
    <button
      className="comment__spoiler"
      onClick={() => {
        setOpen(true)
        onShown?.()
      }}
      aria-label="Show the spoiler"
    >
      spoiler
    </button>
  )
}

const Svg = ({ children, size = 16 }: { children: ReactNode; size?: number }) => (
  <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    {children}
  </svg>
)
const IconThumb = () => (
  <Svg>
    <path d="M7 10v11H4a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1h3Zm0 0 4-7.5c1.6 0 2.7 1.4 2.3 3L12.5 9H19a2 2 0 0 1 2 2.4l-1.3 7A2 2 0 0 1 17.7 20H7" />
  </Svg>
)
const IconChevron = ({ up = false }: { up?: boolean }) => (
  <Svg size={18}>
    <path d={up ? 'm6 15 6-6 6 6' : 'm6 9 6 6 6-6'} />
  </Svg>
)
const IconSort = () => (
  <Svg size={18}>
    <path d="M4 7h16M4 12h11M4 17h6" />
  </Svg>
)
