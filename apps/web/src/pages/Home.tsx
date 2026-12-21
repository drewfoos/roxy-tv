import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import { isEpisode, isMovie, isSeries } from '../api/items'
import type { HomeRow, Item } from '../api/types'
import { useAsync, useReloadOnFocus } from '../hooks/useAsync'
import { saveOrSay } from '../app/saving'
import { TopBar } from '../components/TopBar'
import { Footer } from '../components/Footer'
import { Hero, type HeroPick } from '../components/Hero'
import { ContinueTile, Row, ThumbTile, TitleCard } from '../components/Cards'
import { RowSkeleton, Spinner } from '../components/Skeleton'
import { LoadError } from '../components/Connection'
import { IconChevronRight, WitchHat } from '../components/Icons'

const MAX_HEROES = 6

/**
 * Carousel picks (the phone's rule): what you are in the middle of first, one slide per
 * show, then the newest arrivals, then the library's series. Episodes resolve to their
 * series for the art and logo; the episode stays what Play starts.
 */
type Pick = { item: Item; continuing: boolean }

function heroPicks(rows: HomeRow[]): Pick[] {
  const picks = new Map<string, Pick>()
  for (const key of ['continue', 'recentEpisodes', 'recentMovies', 'series']) {
    for (const it of rows.find((r) => r.key === key)?.items ?? []) {
      if (picks.size >= MAX_HEROES) break
      const k = isEpisode(it) ? (it.seriesId ?? it.id) : it.id
      if (!picks.has(k)) picks.set(k, { item: it, continuing: key === 'continue' })
    }
  }
  return Array.from(picks.values())
}

/**
 * Which slides the rows ask for. Home is read again each time the tab gets focus (what
 * was watched elsewhere), and every read used to look the slides up again, two calls a
 * slide, for the same slides nearly every time: they are looked up again only when this
 * changes. Watching an episode changes it (the show's entry in Continue Watching moves
 * on), so a slide's Play does not go stale.
 */
export function heroPicksKey(rows: HomeRow[]): string {
  return heroPicks(rows)
    .map((p) => `${p.item.id}${p.continuing ? '+' : ''}`)
    .join(',')
}

async function resolveHeroes(rows: HomeRow[]): Promise<HeroPick[]> {
  const out = await Promise.all(
    heroPicks(rows).map(async ({ item, continuing }): Promise<HeroPick | null> => {
      if (!isEpisode(item)) return { title: item, play: item }
      if (!item.seriesId) return null
      try {
        const title = await api.item(item.seriesId)
        // A newly added episode is just what arrived last (a season's E12): Play starts
        // where the title page's Play would, the show's next episode.
        let play = item
        if (!continuing) {
          play = (await api.next(item.seriesId).catch(() => null)) ?? item
        }
        return { title, play }
      } catch {
        return null
      }
    }),
  )
  return out.filter((h): h is HeroPick => h != null)
}

export function Home() {
  const { data, error, loading, reload } = useAsync('home', () => api.home())
  const [heroes, setHeroes] = useState<HeroPick[]>([])
  // Cards asked off Continue Watching here: faded while the server has not answered
  // (`leaving`), then gone (`removed`) until Home has been read again. Refused or not
  // answered, the card is as it was and a note says so (app/saving.ts). The card used to
  // go at the press and come back without a word.
  const [leaving, setLeaving] = useState<ReadonlySet<string>>(new Set())
  const [removed, setRemoved] = useState<ReadonlySet<string>>(new Set())
  const without = (id: string) => (r: ReadonlySet<string>) => {
    const left = new Set(r)
    left.delete(id)
    return left
  }
  const removeFromContinue = async (it: Item) => {
    if (leaving.has(it.id)) return
    setLeaving((r) => new Set(r).add(it.id))
    const ok = await saveOrSay({ what: `"${it.seriesTitle ?? it.title}"`, done: 'removed from Continue Watching' }, () => api.removeFromContinue(it.id))
    setLeaving(without(it.id))
    if (!ok) return
    setRemoved((r) => new Set(r).add(it.id))
    await reload()
    setRemoved(without(it.id))
  }

  const picksKey = data ? heroPicksKey(data.rows) : null
  const rowsRef = useRef<HomeRow[]>([])
  rowsRef.current = data?.rows ?? []
  useEffect(() => {
    if (picksKey == null) return
    let live = true
    resolveHeroes(rowsRef.current).then((h) => live && setHeroes(h))
    return () => {
      live = false
    }
  }, [picksKey])

  useReloadOnFocus(reload)

  const rows = (data?.rows ?? []).filter((r) => r.items.length)
  const empty = data && rows.length === 0

  const recent = [...(rows.find((r) => r.key === 'series')?.items ?? []), ...(rows.find((r) => r.key === 'recentMovies')?.items ?? [])]
    .sort((a, b) => (b.dateCreated ?? '').localeCompare(a.dateCreated ?? ''))
    .slice(0, 20)
  const contRow = rows.find((r) => r.key === 'continue')
  const contItems = contRow?.items.filter((it) => !removed.has(it.id)) ?? []
  const cont = contItems.length ? contRow : undefined
  const series = rows.find((r) => r.key === 'series')
  const movies = rows.find((r) => r.key === 'movies')

  return (
    <div className="page page--phone">
      <TopBar phone="home" />
      {loading && !data ? (
        <Spinner />
      ) : error && !data ? (
        <LoadError title="Could not load the library" error={error} onRetry={() => reload()} />
      ) : empty ? (
        <div className="empty" style={{ paddingTop: 160 }}>
          <WitchHat size={72} />
          <div style={{ fontSize: 22, fontWeight: 700, color: 'var(--fg)', marginTop: 20 }}>Nothing to watch yet</div>
          <div style={{ marginTop: 8 }}>
            The server has no shows or movies yet. <Link className="link" to="/discover">Request some in Discover</Link>; they show up here once they're in.
          </div>
        </div>
      ) : (
        <>
          <Hero heroes={heroes} />
          {recent.length > 0 && (
            <Row title="Recently added">
              {recent.map((it) => (isEpisode(it) ? <ThumbTile key={it.id} item={it} /> : <TitleCard key={it.id} item={it} />))}
            </Row>
          )}
          {cont && (
            <Row title="Continue Watching" thumbs more={<Link className="link" to="/lists?tab=history">View history <IconChevronRight size={20} /></Link>}>
              {contItems.map((it) => (
                <ContinueTile key={it.id} item={it} width={420} onRemove={() => void removeFromContinue(it)} leaving={leaving.has(it.id)} />
              ))}
            </Row>
          )}
          {series && (
            <Row title="Series" more={<Link className="link" to="/browse">See all <IconChevronRight size={20} /></Link>}>
              {series.items.map((it) => (
                <TitleCard key={it.id} item={it} />
              ))}
            </Row>
          )}
          {movies && (
            <Row title="Movies" more={<Link className="link" to="/browse?type=movie">See all <IconChevronRight size={20} /></Link>}>
              {movies.items.map((it) => (
                <TitleCard key={it.id} item={it} />
              ))}
            </Row>
          )}
          {rows.filter((r) => !['continue', 'series', 'movies', 'recentMovies', 'recentEpisodes'].includes(r.key)).map((r) => (
            <Row key={r.key} title={r.title || r.key}>
              {r.items.map((it) => (isSeries(it) || isMovie(it) ? <TitleCard key={it.id} item={it} /> : <ThumbTile key={it.id} item={it} />))}
            </Row>
          ))}
          {loading && <RowSkeleton />}
        </>
      )}
      <Footer />
    </div>
  )
}
