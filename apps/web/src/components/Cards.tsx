import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { Link, useNavigate } from 'react-router'
import { api } from '../api/client'
import { tmdbSized, tmdbWidth } from '../api/tmdbSizes'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { audioBadge, episodeCode, episodeNumber, isEpisode, isMovie, isSeries, minutesLabel, progressFraction, ratingCountLabel, runtimeLabel, starScore, timeLeftLabel, yearOf } from '../api/items'
import type { Item } from '../api/types'
import { saveOrSay } from '../app/saving'
import { IconBookmark, IconBookmarkOutline, IconCalendar, IconCheckCircle, IconChevronLeft, IconChevronRight, IconClose, IconMore, IconPlay, IconReplay, WitchHat } from './Icons'

/** Where a card goes: a show to its page, a film to its page, an episode straight to the player. */
export function itemPath(it: Item): string {
  if (isSeries(it)) return `/series/${it.id}`
  if (isMovie(it)) return `/movie/${it.id}`
  if (isEpisode(it)) return `/watch/${it.id}`
  if (it.seriesId) return `/series/${it.seriesId}`
  return '/'
}

/**
 * Where Play goes for a library title: a film or an episode straight to the player; a
 * show to the episode it is up to (asked for when pressed, not on hover), or its page when
 * nothing in it plays. The hover panels' Play buttons used to open the title's page.
 */
export async function playPath(id: string, type: string): Promise<string> {
  if (type === 'series') {
    try {
      const next = await api.next(id) // the server works it out: no need for every episode here
      if (next) return `/watch/${next.id}`
    } catch {
      /* the show's page instead */
    }
    return `/series/${id}`
  }
  return `/watch/${id}`
}

/** A Play button for a library title (see playPath). */
export function PlayButton({ id, type, className, children }: { id: string; type: string; className: string; children: ReactNode }) {
  const nav = useNavigate()
  const [busy, setBusy] = useState(false)
  return (
    <button
      type="button"
      className={className}
      aria-label="Play"
      title="Play"
      disabled={busy}
      onClick={async () => {
        setBusy(true)
        try {
          nav(await playPath(id, type))
        } catch {
          // playPath falls back by itself; anything else still lands on the title's page.
          nav(type === 'movie' ? `/movie/${id}` : `/series/${id}`)
        } finally {
          setBusy(false)
        }
      }}
    >
      {children}
    </button>
  )
}

/**
 * Art with the designed fallback: a gradient tinted per title, a faint hat and the name,
 * so a row of posterless titles is not a row of grey boxes.
 */
export function Art({ url: given, pick, hint = 320, snap, title }: { url?: string | null; pick?: (widthPx: number) => string | null; hint?: number; snap?: (px: number) => number; title: string }) {
  const [failed, setFailed] = useState(false)
  // With `pick` the picture is asked for at the width of the box Art fills (its parent),
  // measured before it is painted (useDrawnWidth); `hint` (CSS pixels) where nothing is laid out.
  const [box, w] = useDrawnWidth<HTMLElement>(hint, { snap })
  const inBox = useCallback((el: HTMLElement | null) => box(el?.parentElement ?? null), [box])
  const url = pick ? (w == null ? null : pick(w)) : (given ?? null)
  useEffect(() => setFailed(false), [url])
  const hue = useMemo(() => {
    let h = 0
    for (const c of title.toLowerCase()) h = (h * 31 + c.charCodeAt(0)) >>> 0
    return 200 + (h % 70)
  }, [title])
  if (!url || failed) {
    return (
      <div className="art-fallback" ref={pick ? inBox : undefined} style={{ background: `linear-gradient(to bottom, hsl(${hue} 55% 30%), hsl(${hue} 45% 11%))`, fontSize: 13 }}>
        <div>
          <WitchHat size={40} />
          <div>{title.replace(/([-_.])(?=\S)/g, '$1​')}</div>
        </div>
      </div>
    )
  }
  return <img className="card__img" ref={pick ? inBox : undefined} src={url} alt="" loading="lazy" onError={() => setFailed(true)} />
}

/**
 * A plain picture sized by the stylesheet, asked for at the width it is drawn: a TMDB
 * address at TMDB's size for it (a request's 64 px poster came as a 500 px one), any other
 * as it is. Nothing is asked for until it is measured (before it is painted).
 */
export function SizedImg({ src, hint, className, lazy = true }: { src: string | null | undefined; hint: number; className?: string; lazy?: boolean }) {
  const [box, w] = useDrawnWidth<HTMLImageElement>(hint, { snap: tmdbWidth })
  const url = tmdbSized(src, w)
  return <img ref={box} className={className} src={url ?? undefined} alt="" loading={lazy ? 'lazy' : undefined} />
}

export function ProgressBar({ item }: { item: Item }) {
  const f = progressFraction(item)
  if (f == null || isWatched(item)) return null
  return (
    <div className="progress">
      <i style={{ width: `${f * 100}%` }} />
    </div>
  )
}

/**
 * Title card (Crunchyroll's): 2:3 poster with a folded corner when saved, the name, then
 * "Sub | Dub". With a mouse, resting on it for a moment slides a dark panel over the
 * card (theirs: #151515 with an 8 px ring) with the name, the rating, then "3 Seasons"
 * and "36 Episodes" each on a line of its own in bold grey, six lines of synopsis, the poster showing faintly through, and Play / Save at the foot.
 * There is no three-dot menu on a mouse; the phone keeps its own.
 */
export function TitleCard({ item, width = 260, sub: subLine }: { item: Item; width?: number; sub?: string }) {
  const sub = subLine ?? audioBadge(item) ??[yearOf(item), isMovie(item) ? 'Movie' : null].filter(Boolean).join('  ·  ')
  const { on: hover, enter, leave } = useHoverPanel()
  // The poster at the width the card is drawn (its hover panel shows the same one).
  const [box, w] = useDrawnWidth<HTMLAnchorElement>(width)
  const poster = w == null ? null : api.imageUrl(item, 'poster', w)
  const rating = starScore(item.communityRating)
  // Under the rating, one to a line (theirs): "2 Seasons", "24 Episodes"; a film's length.
  const facts = isMovie(item)
    ? [runtimeLabel(item)]
    : [item.seasonCount ? (item.seasonCount === 1 ? '1 Season' : `${item.seasonCount} Seasons`) : null, item.episodeCount ? (item.episodeCount === 1 ? '1 Episode' : `${item.episodeCount} Episodes`) : null]
  return (
    <div className="card" onMouseEnter={enter} onMouseLeave={leave}>
      <Link ref={box} to={itemPath(item)} className="card__art">
        <Art url={poster} title={item.title} />
        {item.userData?.isFavorite && (
          <span className="card__saved">
            <IconBookmark size={14} />
          </span>
        )}
      </Link>
      <Link to={itemPath(item)} className="card__name" title={item.title}>
        {item.title}
      </Link>
      <div className="card__sub">
        <span>{sub}</span>
        <span className="phone-only">
          <CardMenu item={item} />
        </span>
      </div>
      {hover && (
        <div className="card__hover card__hover--title">
          {poster && <img className="card__hover-art" src={poster} alt="" />}
          <Link to={itemPath(item)} className="card__hover-body">
            <h3>{item.title}</h3>
            {rating && (
              <div className="card__hover-rating">
                {rating} <span aria-hidden="true">★</span>
                {ratingCountLabel(item.ratingCount)}
              </div>
            )}
            {facts.some(Boolean) && (
              <div className="card__hover-facts">
                {facts.filter(Boolean).map((f) => (
                  <span key={f}>{f}</span>
                ))}
              </div>
            )}
            {item.overview && <p>{item.overview}</p>}
          </Link>
          <div className="card__hover-actions">
            <PlayButton id={item.id} type={isMovie(item) ? 'movie' : 'series'} className="card__hover-btn">
              <IconPlay size={24} />
            </PlayButton>
            <SaveButton item={item} />
          </div>
        </div>
      )}
    </div>
  )
}

/** Poster alone (grids). */
export function PosterTile({ item, width = 200 }: { item: Item; width?: number }) {
  const [box, w] = useDrawnWidth<HTMLDivElement>(width)
  return (
    <Link to={itemPath(item)} className="card" title={item.title}>
      <div className="card__art" ref={box}>
        <Art url={w == null ? null : api.imageUrl(item, 'poster', w)} title={item.title} />
      </div>
    </Link>
  )
}

/**
 * 16:9 still with a play ring, badge, progress; caption = show, then "S1 E5  Title". With
 * a mouse, resting on it slides the same dark panel as the title cards over it: the show,
 * "E2 — Title", the air date, the synopsis, then "Continue E2" and the three-dot menu.
 */
/**
 * Continue Watching's card (Crunchyroll's): the still with a play mark in the middle, what
 * is left in a tag at its bottom-right and the bar along its bottom edge; then the show in
 * small capitals, "S1 E2 - Title", Sub | Dub and the menu. From 601 px these sit under the
 * still and resting the mouse on it slides the episode panel over it; on the phone layout
 * they sit at the still's right, in a list of two, and the mouse lifts the card onto a
 * dark ground with "Continue E2" under the title instead (.ctile in the stylesheet).
 */
export function ContinueTile({ item, width = 420, onRemove, leaving = false }: { item: Item; width?: number; onRemove?: () => void; leaving?: boolean }) {
  const movie = isMovie(item)
  const [box, w] = useDrawnWidth<HTMLAnchorElement>(width)
  const url = stillOf(item, w)
  const [played, setPlayed] = useWatchedState(item)
  const shown = useMemo(() => withPlayed(item, played), [item, played])
  const left = minutesLabel(shown)
  const name = movie ? item.title : (item.seriesTitle ?? item.title)
  const hover = useHoverPanel()
  const [menuOpen, setMenuOpen] = useState(false)
  return (
    // leaving: "Remove from Continue Watching" is on its way to the server. The card stays,
    // faded, until the server has said yes (app/saving.ts): gone at the press, it came back
    // without a word when the server refused.
    <div className={'card ctile' + (leaving ? ' card--leaving' : '')} aria-busy={leaving || undefined} onMouseEnter={hover.enter} onMouseLeave={hover.leave}>
      <Link ref={box} to={itemPath(item)} className="card__art card__art--thumb ctile__art">
        <Art url={url} title="" />
        <span className="ctile__center">
          <IconPlay size={44} />
        </span>
        {left && <span className="ctile__badge">{left}</span>}
        <ProgressBar item={shown} />
      </Link>
      <div className="ctile__cap">
        <span className="ctile__series">{movie ? (yearOf(item) ?? 'Movie') : name}</span>
        <Link to={itemPath(item)} className="ctile__title" title={item.title}>
          {continueTitle(item)}
        </Link>
        <div className="ctile__tags">{audioBadge(item)}</div>
      </div>
      <Link to={itemPath(item)} className="ctile__cta" tabIndex={-1} aria-hidden="true">
        <IconPlay size={24} /> <span>{playCta(item, shown)}</span>
      </Link>
      <span className="ctile__menu">
        <CardMenu item={item} played={played} onPlayedChange={setPlayed} onOpenChange={setMenuOpen} onRemoveFromContinue={onRemove} removing={leaving} />
      </span>
      {(hover.on || menuOpen) && <EpisodeHover item={item} shown={shown} played={played} onPlayedChange={setPlayed} onMenuOpenChange={setMenuOpen} onRemoveFromContinue={onRemove} removing={leaving} />}
    </div>
  )
}

/** "S1 E2 - If I Had One More Chance" under a Continue Watching still; a film's own name. */
export function continueTitle(item: Item): string {
  if (isMovie(item)) return item.title
  return [episodeCode(item), item.title].filter(Boolean).join(' - ')
}

/** A 16:9 card's picture at `w` device pixels: an episode's still, a film's backdrop (or poster). */
export function stillOf(item: Item, w: number | null): string | null {
  if (w == null) return null
  return isMovie(item) ? (api.imageUrl(item, 'backdrop', w) ?? api.imageUrl(item, 'poster', w)) : api.imageUrl(item, 'thumb', w)
}

export function ThumbTile({ item, width = 320 }: { item: Item; width?: number }) {
  const movie = isMovie(item)
  const [box, w] = useDrawnWidth<HTMLAnchorElement>(width)
  const url = stillOf(item, w)
  const badge = audioBadge(item)
  const [played, setPlayed] = useWatchedState(item)
  const shown = useMemo(() => withPlayed(item, played), [item, played])
  const left = timeLeftLabel(shown)
  const watched = isWatched(shown)
  const hover = useHoverPanel()
  // The panel stays while its menu is open (the menu floats outside the card).
  const [menuOpen, setMenuOpen] = useState(false)
  const name = movie ? item.title : (item.seriesTitle ?? item.title)
  return (
    <div className="card" onMouseEnter={hover.enter} onMouseLeave={hover.leave}>
      <Link ref={box} to={itemPath(item)} className="card__art card__art--thumb">
        <Art url={url} title={episodeCode(item) || item.title} />
        {watched ? (
          <div className="watched-overlay">
            <IconReplay size={48} />
          </div>
        ) : (
          <div className="play-ring">
            <IconPlay size={28} />
          </div>
        )}
        {badge && <span className="badge badge--tl">{badge}</span>}
        {watched ? <span className="badge badge--br">Watched</span> : left ? <span className="badge badge--br">{left}</span> : null}
        <ProgressBar item={shown} />
      </Link>
      <div className="card__name">{name}</div>
      <div className="card__sub">
        <span>{movie ? [yearOf(item), 'Movie'].filter(Boolean).join('  ·  ') : [episodeCode(item), item.title].filter(Boolean).join('  ')}</span>
        <span className="phone-only">
          <CardMenu item={item} played={played} onPlayedChange={setPlayed} />
        </span>
      </div>
      {(hover.on || menuOpen) && <EpisodeHover item={item} shown={shown} played={played} onPlayedChange={setPlayed} onMenuOpenChange={setMenuOpen} />}
    </div>
  )
}

/** "Continue S1 E2", "Play S1 E2" or "Watch again S1 E2" (no number for a film); `shown` is the item as the card draws it. */
export function playCta(item: Item, shown: Item): string {
  const resuming = (shown.userData?.positionMs ?? 0) > 0
  return [resuming ? 'Continue' : isWatched(shown) ? 'Watch again' : 'Play', isMovie(item) ? null : episodeNumber(item)].filter(Boolean).join(' ')
}

/**
 * The dark panel that slides over an episode's (or a film's) still under the mouse: the
 * show, "S1 E2 — Title", the air date, the synopsis, then "Continue S1 E2" and the three-dot
 * menu. `shown` is the item as the card draws it (its own copy of watched).
 */
function EpisodeHover({ item, shown, played, onPlayedChange, onMenuOpenChange, onRemoveFromContinue, removing }: { item: Item; shown: Item; played: boolean; onPlayedChange: (v: boolean) => void; onMenuOpenChange: (open: boolean) => void; onRemoveFromContinue?: () => void; removing?: boolean }) {
  const movie = isMovie(item)
  const name = movie ? item.title : (item.seriesTitle ?? item.title)
  const epNo = movie ? null : episodeNumber(item)
  const epLine = movie ? null : [epNo, item.title].filter(Boolean).join(' — ')
  const date = formatAirDate(item.airDate ?? item.premiered)
  const cta = playCta(item, shown)
  return (
    <div className="card__hover card__hover--thumb">
      <Link to={itemPath(item)} className="card__hover-body">
        <h3>{name}</h3>
        {epLine && <div className="card__hover-ep">{epLine}</div>}
        {date && (
          <div className="card__hover-meta card__hover-date">
            <IconCalendar size={16} /> {date}
          </div>
        )}
        {item.overview && <p>{item.overview}</p>}
      </Link>
      <div className="card__hover-actions card__hover-actions--split">
        <Link to={itemPath(item)} className="card__hover-cta">
          <IconPlay size={22} /> {cta}
        </Link>
        <CardMenu item={item} played={played} onPlayedChange={onPlayedChange} onOpenChange={onMenuOpenChange} onRemoveFromContinue={onRemoveFromContinue} removing={removing} />
      </div>
    </div>
  )
}

/** The mouse-only hover panel's on / off, with the title cards' short delay. */
export function useHoverPanel() {
  const [on, setOn] = useState(false)
  const timer = useRef<number | null>(null)
  useEffect(() => () => {
    if (timer.current) window.clearTimeout(timer.current)
  }, [])
  return {
    on,
    enter: () => {
      if (!window.matchMedia('(hover: hover)').matches) return
      timer.current = window.setTimeout(() => setOn(true), 40) // theirs is near-instant
    },
    leave: () => {
      if (timer.current) window.clearTimeout(timer.current)
      timer.current = null
      setOn(false)
    },
  }
}

/** "Oct 30, 2026"; a bare "2026-10-30" is that calendar day, not UTC midnight (a day early here). */
export function formatAirDate(v?: string | null): string | null {
  if (!v) return null
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(v)
  const d = m ? new Date(+m[1], +m[2] - 1, +m[3]) : new Date(v)
  return isNaN(d.getTime()) ? null : d.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' })
}

/** The item as it looks once marked watched / unwatched (the server resets the position too). */
export function withPlayed(item: Item, played: boolean): Item {
  if (played === isWatched(item)) return item
  return { ...item, userData: { ...(item.userData ?? { positionMs: 0, playCount: 0, played: false, isFavorite: false }), played, positionMs: 0 } }
}

/**
 * Watched with nothing to resume: the dimmed still, the replay disc and "Watched". A
 * watched episode with a position again is a rewatch under way, so it shows as in
 * progress (the bar and "Nm left"), the same rule as the apps' Item.isWatched.
 */
export function isWatched(item: Item): boolean {
  return !!item.userData?.played && (item.userData?.positionMs ?? 0) <= 0
}

/**
 * A card's own copy of "watched", so the menu can flip it at once. It starts from
 * isWatched (a rewatch under way is in progress, so the menu offers "Mark as watched")
 * and follows the item when a reload brings newer watch state for the same card.
 */
export function useWatchedState(item: Item): [boolean, (v: boolean) => void] {
  const [watched, setWatched] = useState(isWatched(item))
  const played = !!item.userData?.played
  const positionMs = item.userData?.positionMs ?? 0
  useEffect(() => setWatched(isWatched(item)), [played, positionMs]) // eslint-disable-line react-hooks/exhaustive-deps
  return [watched, setWatched]
}

/**
 * The three-dot menu: Watch now, Watchlist, Mark as watched. A card that draws the
 * watched state passes `played` and `onPlayedChange` so it redraws with the menu.
 * Continue Watching's cards pass `onRemoveFromContinue`, which adds "Remove from
 * Continue Watching" (the page tells the server, and takes the card away once it has
 * said yes; `removing` while it has not).
 * A change made here (the Watchlist, watched) shows only once the server has taken it:
 * meanwhile its entry says it is under way and the dots turn; refused or unanswered, it
 * is said and nothing changes (app/saving.ts).
 * The menu floats over the page (a portal): inside a row it would be cut off by the
 * row's sideways scroll, and it used to turn the row into a vertical scroller instead.
 */
export function CardMenu({ item, played, onPlayedChange, onOpenChange, onRemoveFromContinue, removing = false }: { item: Item; played?: boolean; onPlayedChange?: (played: boolean) => void; onOpenChange?: (open: boolean) => void; onRemoveFromContinue?: () => void; removing?: boolean }) {
  const [open, setOpenState] = useState(false)
  const [pos, setPos] = useState<{ top?: number; bottom?: number; right: number } | null>(null)
  const btn = useRef<HTMLButtonElement>(null)
  const menu = useRef<HTMLDivElement>(null)
  const setOpen = (v: boolean | ((o: boolean) => boolean)) => {
    setOpenState((o) => {
      const next = typeof v === 'function' ? v(o) : v
      if (next && btn.current) {
        // Below the dots, or above them when there is no room underneath.
        const r = btn.current.getBoundingClientRect()
        const right = Math.max(8, window.innerWidth - r.right)
        setPos(r.bottom + 190 > window.innerHeight ? { bottom: window.innerHeight - r.top + 4, right } : { top: r.bottom + 4, right })
      }
      if (next !== o) onOpenChange?.(next)
      return next
    })
  }
  const [saved, setSaved] = useState<boolean | null>(isEpisode(item) ? null : (item.userData?.isFavorite ?? false))
  const [ownWatched, setOwnWatched] = useWatchedState(item)
  const watched = played ?? ownWatched
  const setWatched = (v: boolean) => {
    setOwnWatched(v)
    onPlayedChange?.(v)
  }
  const ref = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    const close = (e: MouseEvent) => {
      const t = e.target as Node
      if (!ref.current?.contains(t) && !menu.current?.contains(t)) setOpen(false)
    }
    // A fixed menu would drift away from its card: close it when anything scrolls.
    const gone = () => setOpen(false)
    document.addEventListener('mousedown', close)
    window.addEventListener('scroll', gone, true)
    window.addEventListener('resize', gone)
    return () => {
      document.removeEventListener('mousedown', close)
      window.removeEventListener('scroll', gone, true)
      window.removeEventListener('resize', gone)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open])
  // The Watchlist holds shows and films, and the server takes nothing else on it: an
  // episode's entry saves its show, and a card that has no title to save (an episode
  // without its show, anything else) does not offer it.
  const target = isEpisode(item) ? (item.seriesId ?? null) : isSeries(item) || isMovie(item) ? item.id : null
  // A title's own Watchlist flag follows fresh data. An episode's menu saves its show,
  // whose flag the card doesn't carry: look it up each time the menu opens (it used to
  // stay unknown, so the menu always said "Add" and could never remove the show).
  useEffect(() => {
    if (!isEpisode(item)) setSaved(item.userData?.isFavorite ?? false)
  }, [item.id, item.userData?.isFavorite]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    if (!open || !isEpisode(item) || !target) return
    let live = true
    api.item(target).then((s) => { if (live) setSaved(s.userData?.isFavorite ?? false) }).catch(() => {})
    return () => { live = false }
  }, [open, target]) // eslint-disable-line react-hooks/exhaustive-deps
  // The change asked for here that the server has not answered yet (one at a time).
  const [saving, setSaving] = useState<'watchlist' | 'watched' | null>(null)
  const busy = saving != null || removing
  const toggleSave = async () => {
    if (!target || saving) return
    const want = !(saved ?? false)
    const name = isEpisode(item) ? (item.seriesTitle ?? 'The show') : item.title
    setSaving('watchlist')
    const ok = await saveOrSay({ what: `"${name}"`, done: want ? 'added to your Watchlist' : 'taken off your Watchlist' }, () => api.setFavorite(target, want))
    setSaving(null)
    if (ok) setSaved(want)
  }
  const toggleWatched = async () => {
    if (saving) return
    const want = !watched
    setSaving('watched')
    const ok = await saveOrSay({ what: `"${item.title}"`, done: want ? 'marked as watched' : 'marked as unwatched' }, () => api.setPlayed(item.id, want))
    setSaving(null)
    if (ok) setWatched(want)
  }
  return (
    <div ref={ref} style={{ position: 'relative' }} className="card__menu">
      <button ref={btn} className="icon-btn" onClick={() => setOpen((o) => !o)} aria-label="More" aria-expanded={open} aria-busy={busy || undefined} title={busy ? 'Saving…' : undefined}>
        {busy ? <span className="spinner spinner--small spinner--inherit" /> : <IconMore size={20} />}
      </button>
      {open && pos && createPortal(
        <div ref={menu} className="menu menu--float" style={pos} onClick={() => setOpen(false)}>
          {/* A link styled as a menu row: a button inside a link is invalid HTML and is
              announced (and focused) twice. */}
          <Link to={itemPath(item)} className="menu__item">
            <IconPlay size={20} /> Watch now
          </Link>
          {target && (
            <button onClick={toggleSave} disabled={saving === 'watchlist'}>
              {saved ? <IconBookmark size={20} /> : <IconBookmarkOutline size={20} />} {saving === 'watchlist' ? (saved ? 'Removing from Watchlist…' : 'Adding to Watchlist…') : saved ? 'Remove from Watchlist' : 'Add to Watchlist'}
            </button>
          )}
          {(isEpisode(item) || isMovie(item)) && (
            <button onClick={toggleWatched} disabled={saving === 'watched'}>
              <IconCheckCircle size={20} /> {saving === 'watched' ? (watched ? 'Marking as unwatched…' : 'Marking as watched…') : watched ? 'Mark as unwatched' : 'Mark as watched'}
            </button>
          )}
          {onRemoveFromContinue && (
            <button onClick={onRemoveFromContinue} disabled={removing}>
              <IconClose size={20} /> {removing ? 'Removing from Continue Watching…' : 'Remove from Continue Watching'}
            </button>
          )}
        </div>,
        document.body,
      )}
    </div>
  )
}

/**
 * Click and drag a row sideways with the mouse (touch and trackpads scroll natively).
 * A press that moves less than a few pixels is still a click; a real drag swallows the
 * click that follows, so letting go over a card doesn't open it. Snapping is off while
 * dragging (it fights the pointer). On release the row glides to a card, carried on by
 * the drag's speed, and snapping comes back only once it has stopped there; turning it
 * straight back on made the row jump to the nearest card.
 */
function useDragScroll(track: { current: HTMLDivElement | null }) {
  useEffect(() => {
    const el = track.current
    if (!el) return
    let startX = 0
    let startLeft = 0
    let dragging = false
    let pressed = false
    let settle = 0
    // The last moves, for the release speed (px per ms; positive = scrolling right).
    let samples: { t: number; left: number }[] = []
    const move = (e: PointerEvent) => {
      if (!pressed) return
      // Released outside the window (no pointerup reached us): the first move back in has
      // no button held. End the drag there instead of following a mouse nobody holds.
      if ((e.buttons & 1) === 0) {
        up(null) // when it was let go is unknown: no coasting, just the nearest card
        return
      }
      const dx = e.clientX - startX
      if (!dragging && Math.abs(dx) < 6) return
      if (!dragging) {
        dragging = true
        window.clearTimeout(settle)
        el.classList.add('row__track--dragging', 'row__track--free')
      }
      el.scrollLeft = startLeft - dx
      const now = performance.now()
      samples.push({ t: now, left: el.scrollLeft })
      samples = samples.filter((p) => now - p.t < 100)
    }
    // Where a card starts, as a scroll position (cards snap to the gutter, scroll-padding).
    const stops = () => {
      const pad = parseFloat(getComputedStyle(el).scrollPaddingLeft) || 0
      const base = el.getBoundingClientRect().left + pad - el.scrollLeft
      const max = el.scrollWidth - el.clientWidth
      return Array.from(el.children).map((c) => Math.min(max, Math.max(0, (c as HTMLElement).getBoundingClientRect().left - base)))
    }
    const glide = (coast: boolean) => {
      const now = performance.now()
      const recent = samples.filter((p) => now - p.t < 100)
      const v = coast && recent.length > 1 ? (recent[recent.length - 1].left - recent[0].left) / Math.max(1, recent[recent.length - 1].t - recent[0].t) : 0
      // Carry on as if the row coasted for ~250 ms (at most a screen's width: a hard flick
      // flung it the whole row), then stop at the nearest card.
      const aim = el.scrollLeft + Math.max(-el.clientWidth, Math.min(el.clientWidth, v * 250))
      const all = stops()
      const target = all.length ? all.reduce((a, b) => (Math.abs(b - aim) < Math.abs(a - aim) ? b : a)) : el.scrollLeft
      el.scrollTo({ left: target, behavior: 'smooth' })
      const done = () => {
        window.clearTimeout(settle)
        el.removeEventListener('scrollend', done)
        if (gliding === done) gliding = null
        // A new press during the glide owns snapping now: turning it back on here made the
        // row jump to a card under the next drag.
        if (!pressed) el.classList.remove('row__track--free')
      }
      gliding = done
      el.addEventListener('scrollend', done, { once: true })
      settle = window.setTimeout(done, 700) // browsers without scrollend, or no scroll needed
    }
    // The glide in flight, so a new press can call it off.
    let gliding: (() => void) | null = null
    // ev: the release itself (pointerup), or null when the drag ends without one (released
    // outside the window, pointer or window lost): then the row only settles on a card.
    const up = (ev: Event | null) => {
      window.removeEventListener('pointermove', move)
      window.removeEventListener('pointerup', up)
      window.removeEventListener('pointercancel', up)
      window.removeEventListener('blur', up)
      if (!pressed) return
      pressed = false
      if (!dragging) return
      // Swallow the click this release produces, then let snapping settle on a card.
      const swallow = (ev: MouseEvent) => {
        ev.preventDefault()
        ev.stopPropagation()
      }
      el.addEventListener('click', swallow, { capture: true, once: true })
      window.setTimeout(() => el.removeEventListener('click', swallow, { capture: true }), 0)
      el.classList.remove('row__track--dragging')
      dragging = false
      glide(ev?.type === 'pointerup')
    }
    const down = (e: PointerEvent) => {
      if (e.pointerType !== 'mouse' || e.button !== 0) return
      // The three-dot button and its menu keep their own clicks.
      if ((e.target as HTMLElement).closest('.card__menu, .menu')) return
      // A press stops a glide still running (where it is now is where the drag starts).
      if (gliding) {
        const g = gliding
        gliding = null
        el.removeEventListener('scrollend', g)
        window.clearTimeout(settle)
        el.scrollTo({ left: el.scrollLeft })
      }
      pressed = true
      startX = e.clientX
      startLeft = el.scrollLeft
      samples = [{ t: performance.now(), left: el.scrollLeft }]
      window.addEventListener('pointermove', move)
      window.addEventListener('pointerup', up)
      // Lost the pointer (a system gesture, an alert) or the window: the drag ends there.
      window.addEventListener('pointercancel', up)
      window.addEventListener('blur', up)
    }
    // Links and images would start the browser's own drag-and-drop instead.
    const noNativeDrag = (e: DragEvent) => e.preventDefault()
    el.addEventListener('pointerdown', down)
    el.addEventListener('dragstart', noNativeDrag)
    return () => {
      window.clearTimeout(settle)
      el.removeEventListener('pointerdown', down)
      el.removeEventListener('dragstart', noNativeDrag)
      window.removeEventListener('pointermove', move)
      window.removeEventListener('pointerup', up)
      window.removeEventListener('pointercancel', up)
      window.removeEventListener('blur', up)
    }
  }, [track])
}

/**
 * Where an arrow takes a row: a page of whole cards. Next starts at the first card that
 * was not fully shown; previous ends with the card just before the first one shown, so no
 * card is skipped or shown twice (scrolling by 80 % of the width skipped one going back and
 * repeated one going on, depending on the width). Measured from `from` (where an earlier
 * click is still heading), so quick clicks each move a page.
 */
export function pageTarget(cards: { left: number; right: number }[], from: number, view: number, padL: number, padR: number, max: number, dir: 1 | -1): number {
  const clamp = (v: number) => Math.min(max, Math.max(0, v))
  if (!cards.length) return from
  const lo = from + padL - 1
  const hi = from + view - padR + 1
  const full = cards.map((c, i) => (c.left >= lo && c.right <= hi ? i : -1)).filter((i) => i >= 0)
  if (dir === 1) {
    const next = full.length ? full[full.length - 1] + 1 : cards.findIndex((c) => c.left > lo)
    if (next < 0 || next >= cards.length) return max
    return clamp(cards[next].left - padL)
  }
  const prev = (full.length ? full[0] : cards.findIndex((c) => c.right > lo)) - 1
  if (prev < 0) return 0
  // The smallest card start that still shows `prev` whole at the right edge.
  const need = cards[prev].right - view + padR
  const k = cards.findIndex((c) => c.left - padL >= need - 1)
  return clamp(k < 0 || k > prev ? cards[prev].left - padL : cards[k].left - padL)
}

/**
 * The scroll position (a card start) that shows card i whole, moving as little as
 * possible: unchanged when it already is, its start when it is cut off on the left, the
 * smallest card start that still shows it at the right edge when cut off on the right.
 */
export function showWhole(cards: { left: number; right: number }[], i: number, from: number, view: number, padL: number, padR: number, max: number): number {
  const clamp = (v: number) => Math.min(max, Math.max(0, v))
  const c = cards[i]
  if (!c) return from
  if (c.left >= from + padL - 1 && c.right <= from + view - padR + 1) return from
  if (c.left < from + padL) return clamp(c.left - padL)
  const need = c.right - view + padR
  const k = cards.findIndex((x) => x.left - padL >= need - 1)
  return clamp(k < 0 || k > i ? c.left - padL : cards[k].left - padL)
}

/** A row's cards as scroll positions, its paddings and its scroll range (for pageTarget / showWhole). */
function rowGeometry(el: HTMLElement) {
  const cs = getComputedStyle(el)
  const base = el.getBoundingClientRect().left - el.scrollLeft
  return {
    cards: Array.from(el.children).map((c) => {
      const r = (c as HTMLElement).getBoundingClientRect()
      return { left: r.left - base, right: r.right - base }
    }),
    padL: parseFloat(cs.scrollPaddingLeft) || 0,
    padR: parseFloat(cs.scrollPaddingRight) || 0,
    view: el.clientWidth,
    max: el.scrollWidth - el.clientWidth,
  }
}

/** A titled horizontal row with hover arrows; the track snaps card to card; drag it with the mouse. */
/** `startAt`: the card it opens on, at its left edge (a season at the episode that is next). */
export function Row({ title, children, thumbs = false, squares = false, more, startAt = 0 }: { title: string; children: ReactNode; thumbs?: boolean; squares?: boolean; more?: ReactNode; startAt?: number }) {
  const track = useRef<HTMLDivElement>(null)
  // Crunchyroll's arrows: a bare chevron in each gutter, shown only where there is more to see.
  const [ends, setEnds] = useState({ left: false, right: false })
  // The chevron centres on the art, not the whole card: the arrow is as tall as the first still.
  const [artH, setArtH] = useState(0)
  useEffect(() => {
    const el = track.current
    if (!el) return
    const measure = () => {
      const max = el.scrollWidth - el.clientWidth
      setEnds({ left: el.scrollLeft > 4, right: el.scrollLeft < max - 4 })
      setArtH(el.querySelector('.card__art, .ep__art, .mtile__art')?.getBoundingClientRect().height ?? 0)
    }
    measure()
    el.addEventListener('scroll', measure, { passive: true })
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => {
      el.removeEventListener('scroll', measure)
      ro.disconnect()
    }
  }, [children])
  // Before it is painted, and once: from then on it stands where the viewer left it.
  useLayoutEffect(() => {
    const el = track.current
    if (!el || startAt <= 0) return
    const g = rowGeometry(el)
    const card = g.cards[Math.min(startAt, g.cards.length - 1)]
    if (card) el.scrollLeft = Math.min(g.max, card.left - g.padL)
  }, []) // eslint-disable-line react-hooks/exhaustive-deps
  // Where the last arrow click is taking the row (quick clicks page on from there).
  const aim = useRef<{ left: number; at: number } | null>(null)
  const scrollBy = (dir: 1 | -1) => {
    const el = track.current
    if (!el) return
    const g = rowGeometry(el)
    const a = aim.current
    const moving = a && performance.now() - a.at < 900 && Math.abs(el.scrollLeft - a.left) > 2
    const from = moving ? a.left : el.scrollLeft
    const left = pageTarget(g.cards, from, g.view, g.padL, g.padR, g.max, dir)
    aim.current = { left, at: performance.now() }
    el.scrollTo({ left, behavior: 'smooth' })
  }
  useDragScroll(track)
  // Tabbing to a card off screen: the browser brought the link only partly into view and
  // snapping could leave the card cut off. Show the whole card.
  useEffect(() => {
    const el = track.current
    if (!el) return
    const focus = (e: FocusEvent) => {
      const card = Array.from(el.children).findIndex((c) => c.contains(e.target as Node))
      if (card < 0) return
      requestAnimationFrame(() => {
        const g = rowGeometry(el)
        const left = showWhole(g.cards, card, el.scrollLeft, g.view, g.padL, g.padR, g.max)
        if (Math.abs(left - el.scrollLeft) > 1) el.scrollTo({ left, behavior: 'smooth' })
      })
    }
    el.addEventListener('focusin', focus)
    return () => el.removeEventListener('focusin', focus)
  }, [])
  return (
    <section className="row">
      {(title || more) && (
        <div className="row__head">
          <h2 className="row__title">{title}</h2>
          {more}
        </div>
      )}
      <div className="row__scroller" style={artH ? { ['--art-h' as string]: `${artH}px` } : undefined}>
        {ends.left && (
          <button className="row__arrow row__arrow--left" onClick={() => scrollBy(-1)} aria-label="Scroll previous">
            <IconChevronLeft size={40} />
          </button>
        )}
        <div ref={track} className={'row__track' + (thumbs ? ' row__track--thumbs' : '') + (squares ? ' row__track--squares' : '')}>
          {children}
        </div>
        {ends.right && (
          <button className="row__arrow row__arrow--right" onClick={() => scrollBy(1)} aria-label="Scroll next">
            <IconChevronRight size={40} />
          </button>
        )}
      </div>
    </section>
  )
}

/** The brand-blue round bookmark beside a Play pill. */
/** `words`: the title pages' button, which says "Watchlist" beside its bookmark. */
export function SaveButton({ item, onChanged, words = false }: { item: Item; onChanged?: (on: boolean) => void; words?: boolean }) {
  const [on, setOn] = useState(item.userData?.isFavorite ?? false)
  // The press on its way to the server: the bookmark shows what was asked for, faded and
  // pulsing, and says it is saved only once the server has said yes (app/saving.ts).
  const [saving, setSaving] = useState(false)
  useEffect(() => setOn(item.userData?.isFavorite ?? false), [item.id, item.userData?.isFavorite])
  const toggle = async () => {
    if (saving) return
    const want = !on
    setSaving(true)
    const ok = await saveOrSay({ what: `"${item.title}"`, done: want ? 'added to your Watchlist' : 'taken off your Watchlist' }, () => api.setFavorite(item.id, want))
    setSaving(false)
    if (!ok) return
    setOn(want)
    onChanged?.(want)
  }
  const shown = saving ? !on : on
  const label = saving ? (shown ? 'Adding to Watchlist…' : 'Removing from Watchlist…') : on ? 'Remove from Watchlist' : 'Add to Watchlist'
  return (
    <button className={(words ? 'btn btn--grey' : 'save-btn') + (saving ? ' save-btn--saving' : '')} onClick={toggle} aria-label={label} aria-busy={saving || undefined} title={saving ? label : on ? 'Saved' : 'Save'}>
      {shown ? <IconBookmark /> : <IconBookmarkOutline />}
      {words && 'Watchlist'}
    </button>
  )
}
