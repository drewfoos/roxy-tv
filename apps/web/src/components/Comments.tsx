import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../api/client'
import { SORT_LABELS, commentDate, emptyLine, joined, type Comment, type CommentSort, type CommentsPage } from '../api/comments'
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
        <h2 className="comments__title">
          Comments{first && first.total > 0 && <span className="comments__count">{first.total}</span>}
        </h2>
        {first?.enabled && all.length > 1 && (
          <select className="comments__sort" aria-label="Order of the comments" value={sort} onChange={(e) => setSort(e.target.value as CommentSort)}>
            {(first.sorts ?? ['likes', 'newest']).map((s) => (
              <option key={s} value={s}>
                {SORT_LABELS[s] ?? s}
              </option>
            ))}
          </select>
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
        <button className="btn btn--grey comments__more" disabled={busy} onClick={() => void load(sort, page + 1)}>
          {busy ? 'Loading…' : 'Show more comments'}
        </button>
      )}
    </section>
  )
}

function CommentRow({ comment: c }: { comment: Comment }) {
  const [open, setOpen] = useState(!c.spoiler)
  const [replies, setReplies] = useState<Comment[] | null>(null)
  const [state, setState] = useState<'idle' | 'loading' | 'failed'>('idle')
  const showReplies = async () => {
    setState('loading')
    try {
      setReplies((await api.commentReplies(c.id)).comments)
      setState('idle')
    } catch {
      setState('failed')
    }
  }
  return (
    <li className="comment">
      <div className="comment__who">
        <b>{c.user}</b>
        <span>{commentDate(c.createdAt)}</span>
        {c.rating ? <span>rated it {c.rating}/10</span> : null}
        {c.review ? <span>review</span> : null}
      </div>
      {open ? (
        <p className="comment__text">
          {c.parts.map((p, i) => (p.spoiler ? <Covered key={i} text={p.text} /> : <span key={i}>{p.text}</span>))}
        </p>
      ) : (
        <button className="comment__cover" onClick={() => setOpen(true)}>
          This comment has spoilers. Show it
        </button>
      )}
      <div className="comment__foot">
        {c.likes > 0 && <span>{c.likes === 1 ? '1 like' : `${c.likes} likes`}</span>}
        {c.replies > 0 && replies === null && (
          <button className="link" disabled={state === 'loading'} onClick={() => void showReplies()}>
            {state === 'loading' ? 'Loading…' : state === 'failed' ? 'Replies could not be loaded. Try again' : c.replies === 1 ? '1 reply' : `${c.replies} replies`}
          </button>
        )}
      </div>
      {replies && replies.length > 0 && (
        <ol className="comments__list comments__list--replies">
          {replies.map((r) => (
            <CommentRow key={r.id} comment={r} />
          ))}
        </ol>
      )}
    </li>
  )
}

/** A stretch of text that stays out of the page until the reader asks for it. */
function Covered({ text }: { text: string }) {
  const [open, setOpen] = useState(false)
  if (open) return <span className="comment__spoiled">{text}</span>
  return (
    <button className="comment__spoiler" onClick={() => setOpen(true)} aria-label="Show the spoiler">
      spoiler
    </button>
  )
}
