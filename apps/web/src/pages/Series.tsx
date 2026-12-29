import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { api } from '../api/client'
import { audioBadge, episodeCode, isPlayable, playLabel, runtimeLabel, sortEpisodes, timeLeftLabel } from '../api/items'
import type { Item } from '../api/types'
import { useAsync, useReloadOnFocus } from '../hooks/useAsync'
import { useTitlePage } from '../hooks/useTitlePage'
import { Art, CardMenu, ProgressBar, Row, SaveButton, TitleCard, isWatched, useWatchedState, withPlayed } from '../components/Cards'
import { IconExpand, IconGrid, IconPageStrip, IconPlay, IconReplay } from '../components/Icons'
import { CastRow } from '../components/CastRow'
import { AboutTitle, TitleBanner, TitleSkeleton } from '../components/TitlePage'
import { LoadError } from '../components/Connection'
import { TopBar } from '../components/TopBar'
import { Footer } from '../components/Footer'
import { ExtrasRow } from '../components/Extras'
import { MoreLikeThis } from '../components/MoreLikeThis'
import { entryCompleteness, entryRows, openingIndex, plainEntries, rowNumber, sectionEntries, type SeasonEntry } from '../api/sections'

/** What an entry of the season list takes its rows from: a film, or a season. */
const sourceOf = (e: SeasonEntry | undefined) => e?.movie?.id ?? e?.seasonId

/**
 * A series: the title page's frame, then its episodes as a row of cards that opens at the
 * one to watch next (or as a grid; the phone's list), the season picker beside their
 * heading, what is like it, its extras, and everything about it. Play picks the
 * episode to start the way the phone does.
 */
export function Series() {
  const { id = '' } = useParams()
  const nav = useNavigate()
  const { page, error, loading, fresh, reload, similar, similarFailed, retrySimilar, details, setOnScreen } = useTitlePage(id)
  // The season list in release order: the seasons, the specials between them ("OVAs") and
  // the franchise's films, as entries of their own.
  const seasons: SeasonEntry[] = useMemo(() => sectionEntries(page?.sections, page?.seasons ?? []) ?? plainEntries(page?.seasons ?? []), [page])
  // The entry the page opens on is the server's: the one that holds what Play plays. Once
  // it has answered it stays (an episode watched in another tab does not turn the page).
  const [opened, setOpened] = useState<{ id: string; key?: string } | null>(null)
  const opensOn = Math.max(0, openingIndex(seasons, page?.next ?? null, page?.episodes?.parent))
  useEffect(() => {
    if (fresh && page && opened?.id !== id) setOpened({ id, key: seasons[opensOn]?.key })
  }, [fresh, page, id, opened, seasons, opensOn])
  // The picked entry belongs to its show: another show starts on its own from its first
  // render. Held by the entry's key (stable across a list read again, see sectionKey), with
  // its place as the fallback: a list that changed under the viewer keeps the same entry.
  const [picked, setPicked] = useState<{ id: string; key?: string; index: number } | null>(null)
  const mine = picked?.id === id ? picked : null
  const key = mine ? mine.key : opened?.id === id ? opened.key : undefined
  const byKey = key ? seasons.findIndex((s) => s.key === key) : -1
  const seasonIndex = byKey >= 0 ? byKey : mine ? Math.min(mine.index, Math.max(0, seasons.length - 1)) : opensOn
  const setSeasonIndex = (index: number) => setPicked({ id, key: seasons[index]?.key, index })
  const [newest, setNewest] = useState(false)
  const [view, setView] = useEpisodeView()
  const [allOf, setAllOf] = useState<string | null>(null) // (the list the phone shows whole)

  const season = page ? seasons[seasonIndex] : undefined
  const whole = page != null && seasons.length === 0
  const source = whole ? id : sourceOf(season)
  useEffect(() => setOnScreen(whole ? undefined : season?.seasonId))
  // The rows that came with the page, when they are this entry's and all of them; another
  // entry's are asked for. Entry keys are not unique across shows (a show's plain seasons
  // aside): the key names the show.
  const came = page?.episodes && page.episodes.parent === source && page.episodes.items.length >= page.episodes.total ? page.episodes : null
  const epsKey = !page || came || !source ? null : whole ? `episodes:${id}:whole` : `episodes:${id}:${season!.key}`
  const { data: asked, loading: epsLoading, error: epsError, reload: reloadEpisodes } = useAsync(
    epsKey,
    () =>
      // A film of the franchise: its one row (with its file, to play).
      season?.movie && !whole
        ? api.item(season.movie.id).then((it) => ({ items: [it] }))
        : api.allItems({ type: 'episode', parent: source!, recursive: whole, includeSources: true, sort: 'index' }),
    [epsKey],
  )
  const epsRes: { items: Item[]; total?: number; complete?: boolean } | null = came ?? asked
  const episodes = useMemo(() => {
    const items = epsRes?.items ?? []
    if (season?.movie && !whole) return items
    // A group of specials: its own episodes, in its order.
    return season?.ids && !whole ? entryRows(season, items) : sortEpisodes(items)
  }, [epsRes, season, whole])
  const shown = useMemo(() => (newest ? episodes.slice().reverse() : episodes), [episodes, newest])
  // Part of the list did not load (the read was cut short, or a group of specials is missing
  // one it names): the page says so instead of a partial list passing for the whole. The
  // page is read again too, since it names a group's episodes.
  const retryEpisodes = () => {
    if (season?.ids) void reload(true)
    void reloadEpisodes()
  }
  const completeness = entryCompleteness(season?.movie || whole ? undefined : season, episodes, epsRes ?? undefined)

  // Back from another tab (watched there): the show, its episodes and what Play plays.
  useReloadOnFocus(reload, reloadEpisodes)

  if (loading && !page) return <TitleSkeleton kind="series" />
  if (!page) return <div className="page"><TopBar /><LoadError error={error ?? 'Not found'} onRetry={() => reload()} /></div>

  const series = page.item
  // Play looks across every season, like the apps, not just the one picked here.
  const next = page.next ?? null
  const seasonCount = series.seasonCount ?? seasons.filter((s) => !s.ids && !s.movie).length
  const badge = audioBadge(series) ?? audioBadge(episodes.find(isPlayable))
  const extra = seasonCount > 0 ? (seasonCount === 1 ? '1 Season' : `${seasonCount} Seasons`) : null
  const related = (page.related ?? []).map((r) => r.item).filter((x): x is Item => !!x && !seasons.some((s) => s.movie?.id === x.id))
  const at = shown.findIndex((e) => e.id === next?.id)
  // The phone's list shows a few from the next one on, and all of them when asked: a long
  // season would leave everything under it out of reach.
  const listKey = `${id}:${season?.key ?? ''}:${newest}`
  const few = shown.length > PHONE_FEW + 2 && allOf !== listKey
  const from = Math.min(Math.max(0, at), shown.length - PHONE_FEW)
  const cards = shown.map((ep, i) => <EpisodeCard key={ep.id} ep={ep} number={whole ? undefined : rowNumber(season, episodes, ep)} away={few && (i < from || i >= from + PHONE_FEW)} />)

  return (
    <div className="page page--phone page--title">
      <TopBar phone="title" />
      <TitleBanner
        kind="series"
        item={series}
        badge={badge}
        extra={extra}
        playing={next}
        actions={
          <>
            <button className="btn btn--brand" disabled={!next} onClick={() => next && nav(`/watch/${next.id}`)}>
              <IconPlay size={26} /> {playLabel(next)}
            </button>
            <SaveButton words item={series} onChanged={() => reload(true)} />
          </>
        }
      />
      <section className="eps">
        <div className="eps__head">
          <h2 className="row__title">Episodes</h2>
          {seasons.length > 0 && <SeasonSelect seasons={seasons} counts={page.counts ?? {}} index={seasonIndex} onSelect={setSeasonIndex} />}
          <div className="eps__tools">
            <button className="eps__tool" onClick={() => setNewest((n) => !n)} title={newest ? 'Newest first' : 'Oldest first'}>
              <IconExpand size={18} style={{ transform: newest ? 'rotate(180deg)' : undefined }} /> {newest ? 'Newest' : 'Oldest'}
            </button>
            <button className="eps__tool eps__tool--icon desk-only" onClick={() => setView(view === 'row' ? 'grid' : 'row')} aria-label={view === 'row' ? 'Show all as a grid' : 'Show as a row'} title={view === 'row' ? 'Show all as a grid' : 'Show as a row'}>
              {view === 'row' ? <IconGrid size={22} /> : <IconPageStrip size={22} style={{ transform: 'rotate(90deg)' }} />}
            </button>
          </div>
        </div>
        {/* Three states: loaded; part loaded (the list says how much, Try again reads it
            again); failed (Try again). Try again reads this list, not the whole page. */}
        {!epsLoading && epsRes && !epsError && !completeness.complete && (
          <div className="notice notice--action title__notice">
            <span>Some episodes could not be loaded ({episodes.length} of {completeness.expected}).</span>
            <button className="btn btn--grey" onClick={retryEpisodes}>Try again</button>
          </div>
        )}
        {!epsLoading && epsError && (
          <div className="notice notice--error notice--action title__notice">
            <span>{epsRes ? 'Could not refresh the episodes; showing the last ones loaded.' : "Couldn't load the episodes."}</span>
            <button className="btn btn--grey" onClick={retryEpisodes}>Try again</button>
          </div>
        )}
        {epsLoading && !epsRes ? (
          <div className="eps__grid" data-pending="episodes">
            {Array.from({ length: 6 }).map((_, i) => (
              <div key={i} className="ep">
                <div className="bone" style={{ aspectRatio: '16 / 9', borderRadius: 12 }} />
              </div>
            ))}
          </div>
        ) : episodes.length === 0 ? (
          !epsError && <div className="empty">{whole ? 'No episodes in the library yet.' : 'No episodes in this season.'}</div>
        ) : view === 'grid' ? (
          <div className="eps__grid">{cards}</div>
        ) : (
          // A row of its own for each season and order: each opens at its own place.
          <Row key={listKey} title="" startAt={at}>
            {cards}
          </Row>
        )}
        {few && (
          <button className="eps__all phone-only" onClick={() => setAllOf(listKey)}>
            All {shown.length} episodes
          </button>
        )}
      </section>
      <CastRow key={id} details={details ?? null} />
      <MoreLikeThis items={similar} failed={similarFailed} onRetry={retrySimilar} />
      {related.length > 0 && (
        <Row title="Related">
          {related.map((it) => (
            <TitleCard key={it.id} item={it} />
          ))}
        </Row>
      )}
      <ExtrasRow items={page.extras ?? []} />
      <AboutTitle item={series} details={details} />
      <Footer />
    </div>
  )
}

/** How many episodes the phone's list shows before it is asked for all of them. */
const PHONE_FEW = 6

const VIEW_KEY = 'roxy.episodes'
type EpisodeView = 'row' | 'grid'

/** How this browser shows a season's episodes: a row, or all of them at once. */
function useEpisodeView(): [EpisodeView, (v: EpisodeView) => void] {
  const [view, setView] = useState<EpisodeView>(() => {
    try {
      return localStorage.getItem(VIEW_KEY) === 'grid' ? 'grid' : 'row'
    } catch {
      return 'row'
    }
  })
  return [
    view,
    (v) => {
      setView(v)
      try {
        localStorage.setItem(VIEW_KEY, v)
      } catch {
        /* storage blocked: for this visit then */
      }
    },
  ]
}

function seasonName(s: SeasonEntry): string {
  return s.title
}

/**
 * The season picker: a pill with the season's name beside the heading; pressing it drops a
 * panel of rows, each the season's name (cut with an ellipsis) and its episode count at the
 * right, the current one in white.
 */
function SeasonSelect({ seasons, counts, index, onSelect }: { seasons: SeasonEntry[]; counts: Record<string, number>; index: number; onSelect: (i: number) => void }) {
  const [open, setOpen] = useState(false)
  const ref = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    const close = (e: MouseEvent) => {
      if (!ref.current?.contains(e.target as Node)) setOpen(false)
    }
    const key = (e: KeyboardEvent) => e.key === 'Escape' && setOpen(false)
    document.addEventListener('mousedown', close)
    document.addEventListener('keydown', key)
    return () => {
      document.removeEventListener('mousedown', close)
      document.removeEventListener('keydown', key)
    }
  }, [open])
  const current = seasons[index]
  return (
    <div ref={ref} className="seasonsel">
      <button className="seasonsel__btn" onClick={() => setOpen((o) => !o)} aria-haspopup="listbox" aria-expanded={open} aria-label="Seasons">
        <span>{current ? seasonName(current) : ''}</span>
        <IconExpand size={18} />
      </button>
      {open && (
        <div className="seasonsel__menu" role="listbox">
          {seasons.map((s, i) => {
            const n = s.count ?? (s.ids ? s.ids.length : s.seasonId ? counts[s.seasonId] : undefined)
            return (
              <button
                key={s.key}
                role="option"
                aria-selected={i === index}
                className={'seasonsel__row' + (i === index ? ' seasonsel__row--on' : '')}
                onClick={() => {
                  onSelect(i)
                  setOpen(false)
                }}
              >
                <span className="seasonsel__name">{seasonName(s)}</span>
                {s.label ? <span className="seasonsel__count">{s.label}</span> : n != null && <span className="seasonsel__count">{n === 1 ? '1 Episode' : `${n} Episodes`}</span>}
              </button>
            )
          })}
        </div>
      )}
    </div>
  )
}

/**
 * An episode's card: a 16:9 still with a play ring, or dimmed with a replay arrow and a
 * "Watched" pill, "23m left" and the progress bar; under it "1. Title" with the menu, the
 * languages it can be heard in ("Dub | Sub") and what happens in it. `away`: not on the phone's short list. Marking it watched from the menu redraws the card at once.
 */
export function EpisodeCard({ ep: given, number, away = false }: { ep: Item; number?: number | null; away?: boolean }) {
  const [played, setPlayed] = useWatchedState(given)
  const ep = useMemo(() => withPlayed(given, played), [given, played])
  const playable = isPlayable(ep)
  const watched = isWatched(ep)
  const length = timeLeftLabel(ep) ?? runtimeLabel(ep)
  // The caller's number when it has one (a group of specials numbers by place; a film, none).
  const n = number !== undefined ? number : (ep.indexAired ?? ep.indexAbsolute)
  const inside = (
    <>
      <div className="ep__art">
        {/* A film's row (a film entry of the season list) has no still: its backdrop, else its poster. */}
        <Art pick={(w) => api.imageUrl(ep, 'thumb', w) ?? api.imageUrl(ep, 'backdrop', w) ?? api.imageUrl(ep, 'poster', w)} hint={420} title={episodeCode(ep) || ep.title} />
        {playable &&
          (watched ? (
            <div className="watched-overlay">
              <IconReplay size={48} />
            </div>
          ) : (
            <div className="play-ring">
              <IconPlay size={28} />
            </div>
          ))}
        {watched ? <span className="badge badge--br">Watched</span> : length ? <span className="badge badge--br">{length}</span> : null}
        {!playable && <span className="badge badge--tl">{ep.availability === 'unaired' ? 'Not out yet' : 'Missing'}</span>}
        <ProgressBar item={ep} />
      </div>
      <div className="ep__words">
        {/* One line, so a row's cards line up; the whole name is told on resting there. */}
        <div className="ep__name" title={ep.title}>{n != null ? `${n}. ${ep.title}` : ep.title}</div>
        {/* This episode's own sound: a show can have a dub for some of its episodes only. */}
        <div className="ep__lang">{audioBadge(ep)}</div>
      </div>
      {ep.overview && <p className="ep__about">{ep.overview}</p>}
    </>
  )
  return (
    <div className={'ep' + (playable ? '' : ' ep--unavailable') + (away ? ' ep--away' : '')}>
      {playable ? <Link to={`/watch/${ep.id}`}>{inside}</Link> : inside}
      {playable && <CardMenu item={ep} played={played} onPlayedChange={setPlayed} />}
    </div>
  )
}
