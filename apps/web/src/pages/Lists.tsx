import { useRef } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api, px } from '../api/client'
import { audioBadge, isMovie, yearOf } from '../api/items'
import type { Item } from '../api/types'
import { useAsync } from '../hooks/useAsync'
import { useCellWidth } from '../hooks/useCellWidth'
import { TopBar } from '../components/TopBar'
import { Footer } from '../components/Footer'
import { Art, PosterTile, ThumbTile, itemPath } from '../components/Cards'
import { TabSearchLink } from '../components/PhoneChrome'
import { IconBookmark } from '../components/Icons'
import { GridSkeleton } from '../components/Skeleton'
import { LoadError } from '../components/Connection'

/**
 * My Lists, laid out like Crunchyroll's: the bookmark and title centred, WATCHLIST |
 * HISTORY tabs centred under it, then a centred four-wide grid of wide cards.
 */
export function Lists() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'history' ? 'history' : 'watchlist'
  const pick = (t: 'watchlist' | 'history') => {
    const next = new URLSearchParams(params)
    if (t === 'history') next.set('tab', 'history')
    else next.delete('tab')
    setParams(next, { replace: true })
  }
  return (
    <div className="page page--tab page--phone">
      <TopBar phone="tab" />
      <div className="lists">
        <h1 className="lists__title">
          <IconBookmark size={30} className="desk-only" /> My Lists
          <TabSearchLink />
        </h1>
        <div className="lists__tabs">
          <button className={tab === 'watchlist' ? 'on' : ''} onClick={() => pick('watchlist')}>
            Watchlist
          </button>
          <button className={tab === 'history' ? 'on' : ''} onClick={() => pick('history')}>
            History
          </button>
        </div>
        {tab === 'watchlist' ? <Watchlist /> : <History />}
      </div>
      <Footer />
    </div>
  )
}

function Watchlist() {
  const { data, error, loading, reload } = useAsync('watchlist', () => api.favorites())
  // Each card's picture at the width the card is drawn (the grid's columns stretch).
  const grid = useRef<HTMLDivElement>(null)
  const cell = useCellWidth(grid, 320, data)
  if (loading && !data) return <GridSkeleton thumbs count={8} />
  if (error && !data) return <LoadError error={error} onRetry={() => reload()} />
  const items = data?.items ?? []
  if (!items.length) return <div className="empty">Titles you save with the bookmark on their page show up here.</div>
  return (
    <>
      <div className="lists__head">
        <h2>Recent Activity</h2>
      </div>
      <div className="lists__grid" ref={grid}>
        {items.map((it) => (
          <div key={it.id} className="lists__one">
            <div className="desk-only">
              <WideCard item={it} width={cell} />
            </div>
            <div className="phone-only">
              <PosterTile item={it} width={cell} />
            </div>
          </div>
        ))}
      </div>
    </>
  )
}

function History() {
  const { data, error, loading, reload } = useAsync('history', () => api.history(200))
  const grid = useRef<HTMLDivElement>(null)
  const cell = useCellWidth(grid, 320, data)
  if (loading && !data) return <GridSkeleton thumbs count={8} />
  if (error && !data) return <LoadError error={error} onRetry={() => reload()} />
  const items = data?.items ?? []
  if (!items.length) return <div className="empty">Episodes and movies you watch show up here, newest first.</div>
  return (
    <>
      <div className="lists__head">
        <h2>Recently watched</h2>
      </div>
      <div className="lists__grid" ref={grid}>
        {items.map((it) => (
          <ThumbTile key={it.id} item={it} width={cell} />
        ))}
      </div>
    </>
  )
}

/** A saved title as a wide card: backdrop, name, "2023 · Anime", "Sub | Dub". */
function WideCard({ item, width }: { item: Item; width: number }) {
  const url = api.imageUrl(item, 'backdrop', px(width)) ?? api.imageUrl(item, 'thumb', px(width)) ?? api.imageUrl(item, 'poster', px(width))
  return (
    <div className="card">
      <Link to={itemPath(item)} className="card__art card__art--thumb">
        <Art url={url} title={item.title} />
      </Link>
      <Link to={itemPath(item)} className="card__name">
        {item.title}
      </Link>
      <div className="card__sub">
        <span>{[yearOf(item), isMovie(item) ? 'Movie' : item.isAnime ? 'Anime' : 'Series'].filter(Boolean).join(' · ')}</span>
      </div>
      <div className="card__sub">
        <span>{audioBadge(item) ?? ''}</span>
      </div>
    </div>
  )
}
