import { useMemo } from 'react'
import { Link, useSearchParams } from 'react-router'
import { manga, type MangaContinue, type MangaRun, type MangaSeries } from '../api/manga'
import { useSession } from '../app/useSession'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { useAsync, useReloadOnFocus, type AsyncState } from '../hooks/useAsync'
import { Art, Row } from '../components/Cards'
import { LoadError } from '../components/Connection'
import { Footer } from '../components/Footer'
import { IconBook, IconClose, IconSearch } from '../components/Icons'
import { GridSkeleton } from '../components/Skeleton'
import { TopBar } from '../components/TopBar'
import { Empty } from '../music/Parts'
import { Ink } from '../manga/Ink'
import { useLook } from '../manga/look'
import { Shelf } from '../manga/Shelf'
import { ContinueTile, SeriesTile, ShelfSwitch } from '../manga/Tiles'
import { bannerShape } from '../manga/banner'
import { afterPlaces } from '../manga/place'
import '../styles/music.css'
import '../styles/manga.css'

const SORTS = [
  { id: 'title', label: 'A–Z' },
  { id: 'read', label: 'Last read' },
  { id: 'added', label: 'Newest here' },
  { id: 'score', label: 'Best rated' },
  { id: 'year', label: 'Year' },
] as const
type Sort = (typeof SORTS)[number]['id']

export function sorted(all: MangaSeries[], by: Sort): MangaSeries[] {
  const list = [...all] // (comes by title: what is equal stays so)
  const desc = (of: (s: MangaSeries) => number | string) => list.sort((a, b) => (of(b) > of(a) ? 1 : of(b) < of(a) ? -1 : 0))
  if (by === 'read') return desc((s) => s.readAt ?? '')
  if (by === 'added') return desc((s) => s.addedAt)
  if (by === 'score') return desc((s) => s.score ?? 0)
  if (by === 'year') return desc((s) => s.year ?? 0)
  return list
}

const plain = (s: string) =>
  s
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()

/** Every word typed is in the title, its other title, an author's name or a genre. */
export function found(all: MangaSeries[], typed: string): MangaSeries[] {
  const words = plain(typed).split(/\s+/).filter(Boolean)
  if (!words.length) return all
  return all.filter((s) => {
    const text = plain([s.title, s.otherTitle, ...s.authors.map((a) => a.name), ...s.genres].join(' '))
    return words.every((w) => text.includes(w))
  })
}

/** What the page opens with: what is being read, else the best of the library to begin. */
export function featured(home: { continue: MangaContinue[]; series: MangaSeries[] }): { series: MangaSeries; entry?: MangaContinue } | null {
  if (home.continue.length) return { series: home.continue[0].series, entry: home.continue[0] }
  const best = sorted(home.series.filter((s) => s.banner), 'score')[0] ?? home.series[0]
  return best ? { series: best } : null
}

/** /manga: what is being read, then the whole library. */
export function Manga() {
  const s = useSession()
  const l = useLook()
  const [params, setParams] = useSearchParams()
  const { data, error, loading, reload } = useAsync('manga-home', () => afterPlaces(manga.home))
  useReloadOnFocus(reload)
  // Asked for beside the page's own answer, not after it.
  const shelf = useAsync(l.shelf ? 'manga-shelf' : null, () => afterPlaces(manga.shelf))
  useReloadOnFocus(shelf.reload)
  const typed = params.get('q') ?? ''
  const sort = (SORTS.find((x) => x.id === params.get('sort'))?.id ?? 'title') as Sort
  const change = (key: string, value: string) => {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next, { replace: true })
  }
  const all = useMemo(() => data?.series ?? [], [data])
  const shown = useMemo(() => sorted(found(all, typed), sort), [all, typed, sort])
  const top = data ? featured(data) : null
  const saved = all.filter((x) => x.favorite)
  return (
    <div className="page page--tab page--phone mg">
      <TopBar phone="tab" />
      {loading && !data ? (
        <>
          <div className="mghero mghero--wait bone" />
          <div className="mggap" />
          <GridSkeleton />
        </>
      ) : !data ? (
        <LoadError error={error} title="Your manga couldn't be loaded" onRetry={() => reload()} />
      ) : all.length === 0 ? (
        <Empty
          icon={<IconBook size={52} />}
          title="No manga yet"
          action={
            s?.isAdmin && (
              <Link to="/account/library" className="btn btn--brand">
                Add a manga folder
              </Link>
            )
          }
        >
          Volumes (.cbz, .cbr) in a manga folder show up here, a folder for each series.
        </Empty>
      ) : (
        <>
          {top && !typed && <Hero series={top.series} entry={top.entry} />}
          {!typed && data.continue.length > 1 && (
            <Row title="Also reading">
              {data.continue.slice(1).map((c) => (
                <ContinueTile key={c.series.id} entry={c} />
              ))}
            </Row>
          )}
          {!typed && saved.length > 0 && saved.length < all.length && (
            <Row title="Saved">
              {saved.map((x) => (
                <SeriesTile key={x.id} series={x} />
              ))}
            </Row>
          )}
          <div className="mghead">
            <h2>{typed ? 'Found' : 'All manga'}</h2>
            <span className="mghead__count">{shown.length}</span>
            <span className="mghead__spacer" />
            <label className="mgfind">
              <IconSearch size={20} />
              <input value={typed} onChange={(e) => change('q', e.target.value)} placeholder="Title, author, genre" aria-label="Search your manga" />
              {typed && (
                <button type="button" onClick={() => change('q', '')} aria-label="Clear the search">
                  <IconClose size={18} />
                </button>
              )}
            </label>
            <select className="mgsort" value={sort} onChange={(e) => change('sort', e.target.value === 'title' ? '' : e.target.value)} aria-label="Order">
              {SORTS.map((x) => (
                <option key={x.id} value={x.id}>
                  {x.label}
                </option>
              ))}
            </select>
            <ShelfSwitch />
          </div>
          {shown.length && l.shelf ? (
            <Wall series={shown} shelf={shelf} />
          ) : shown.length ? (
            <div className="grid mggrid">
              {shown.map((x) => (
                <SeriesTile key={x.id} series={x} />
              ))}
            </div>
          ) : (
            <Empty icon={<IconSearch size={48} />} title={`Nothing called "${typed}"`} small>
              Search looks through titles, authors and genres.
            </Empty>
          )}
        </>
      )}
      <Footer />
    </div>
  )
}

/** The whole library as books: every volume, a series beside the next, in the order chosen. */
function Wall({ series, shelf }: { series: MangaSeries[]; shelf: AsyncState<{ series: MangaRun[] }> }) {
  const { data, error, loading, reload } = shelf
  const runs = useMemo(() => {
    const books = new Map((data?.series ?? []).map((r) => [r.id, r]))
    return series.map((x) => ({ key: x.id, title: x.title, to: `/manga/series/${x.id}`, volumes: books.get(x.id)?.volumes ?? [], backs: books.get(x.id)?.backs })).filter((r) => r.volumes.length)
  }, [data, series])
  if (loading && !data) return <GridSkeleton />
  if (!data) return <LoadError error={error} title="Your shelf couldn't be loaded" onRetry={() => reload()} />
  return <Shelf runs={runs} />
}

function Hero({ series, entry }: { series: MangaSeries; entry?: MangaContinue }) {
  const [box, w] = useDrawnWidth<HTMLDivElement>(1800, { aspect: bannerShape(series) })
  const back = w == null ? null : manga.artUrl(series.banner ?? series.cover, w)
  const volume = entry?.volume
  const page = volume?.progress?.page ?? 0
  const facts = [series.score ? `★ ${series.score.toFixed(1)}` : null, series.year, ...series.genres.slice(0, 3)].filter(Boolean)
  return (
    <section className={'mghero' + (series.banner ? ' mghero--banner' : ' mghero--soft')} style={{ '--tint': series.color || '#1b5fa8' } as React.CSSProperties}>
      <div className="mghero__art" ref={box}>
        {back && (series.banner ? <Ink src={back} color={series.color} /> : <img src={back} alt="" />)}
      </div>
      <Link className="mghero__all" to={`/manga/series/${series.id}`} tabIndex={-1} aria-hidden="true" draggable={false} />
      <div className="mghero__in">
        <div className="mghero__words">
          <span className="mghero__say">{entry ? (entry.next ? 'Next up' : 'Continue reading') : 'Start something'}</span>
          <h1>
            <Link to={`/manga/series/${series.id}`}>{series.title}</Link>
          </h1>
          <p className="mghero__facts">{facts.join(' · ')}</p>
          {volume && (
            <div className="mghero__at">
              <b>{volume.name}</b>
              <span>{entry.next ? `${volume.pages} pages` : `Page ${page + 1} of ${volume.pages}`}</span>
              {!entry.next && (
                <span className="mghero__bar">
                  <i style={{ width: `${((page + 1) / volume.pages) * 100}%` }} />
                </span>
              )}
            </div>
          )}
          <div className="mghero__do">
            {volume ? (
              <>
                <Link to={`/manga/read/${volume.id}`} className="btn btn--brand">
                  <IconBook size={20} /> {entry.next ? `Read ${volume.name}` : 'Continue'}
                </Link>
                <Link to={`/manga/series/${series.id}`} className="btn btn--outline">
                  All volumes
                </Link>
              </>
            ) : (
              <Link to={`/manga/series/${series.id}`} className="btn btn--brand">
                <IconBook size={20} /> Take a look
              </Link>
            )}
          </div>
        </div>
        <Link className="mghero__cover" to={volume ? `/manga/read/${volume.id}` : `/manga/series/${series.id}`} tabIndex={-1} aria-hidden="true">
          <Art title={series.title} hint={280} pick={(px) => manga.artUrl(series.cover ?? volume?.cover, px)} />
        </Link>
      </div>
    </section>
  )
}
