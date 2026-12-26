// Music Discover: songs, albums and artists the library does not have, suggested by the
// music source the server's owner set up, and the getting of one song at a time
// (docs/api/music-discover.md). The Discover tab of the music page, the section "Not in
// your library" under a search, and the pages of an artist, an album and "more like
// this" at the source. All of it is there only when the server says a source is set up.
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { tick, type MusicTrack } from '../api/music'
import { discover, underWay, type DiscoverCard, type DiscoverFound, type DiscoverGet, type DiscoverPage, type DiscoverSource } from '../api/musicDiscover'
import { Row } from '../components/Cards'
import { LoadError } from '../components/Connection'
import { Footer } from '../components/Footer'
import { IconExplore, IconMusicNote } from '../components/Icons'
import { TopBar } from '../components/TopBar'
import { useAsync, usePoll } from '../hooks/useAsync'
import { CardArtists, DiscoverCover, DiscoverSongList, DiscoverTile, getWords } from '../music/DiscoverParts'
import { gets, useGetLimits } from '../music/gets'
import { hides, useHiddenVersion } from '../music/hidden'
import { Empty, ListSkeleton, TileSkeleton } from '../music/Parts'
import '../styles/music.css'

/** How often the rows are asked for again while the server says it is still making them. */
export const ROWS_POLL_MS = 2000
/** How long the words searched for must stand before the source is asked about them. */
export const SEARCH_WAIT_MS = 600

const DISCOVER = '/music?tab=discover'
const plural = (n: number, one: string, many = one + 's') => `${n.toLocaleString()} ${n === 1 ? one : many}`

function Page({ children }: { children: ReactNode }) {
  return (
    <div className="page page--tab page--phone page--fill">
      <TopBar phone="tab" />
      <div className="music">{children}</div>
      <Footer />
    </div>
  )
}

/** The rows, with the profile's gets handed to the store that every card reads them from. */
function readRows(): Promise<DiscoverPage> {
  const asked = tick()
  return discover.rows().then((page) => {
    gets.seen(page.gets, page.limits, asked)
    return page
  })
}

/** Why the source gave nothing when it was last asked, for whoever looks at its old rows. */
function sourceWords(source: DiscoverSource): string | null {
  switch (source.problem) {
    case 'away':
      return 'The music source is not answering. These are its suggestions from before.'
    case 'key':
      return 'The music source refuses this server’s key. These are its suggestions from before.'
    case 'later':
      return 'The music source is holding back for now. These are its suggestions from before.'
  }
  return null
}

const shown = (cards: DiscoverCard[]) => cards.filter((c) => !hides.has(c))

/** The gets that are under way or failed, each with what can be done about it. */
function GetsStrip() {
  const list = useSyncExternalStore(gets.subscribe, gets.list, gets.list)
  const limits = useGetLimits()
  const open = list.filter((g) => underWay(g.state) || g.state === 'failed')
  if (!open.length) return null
  const again = (g: DiscoverGet): DiscoverCard => ({ kind: 'song', ref: g.ref, key: g.key, title: g.title, artists: g.artist ? [{ name: g.artist }] : [], album: g.album ? { title: g.album } : undefined, seconds: g.seconds, art: g.art })
  return (
    <section className="msection music__pad mdgets" aria-label="The songs asked for">
      <div className="msection__head">
        <h2>{open.some((g) => underWay(g.state)) ? 'Being fetched' : 'Could not be fetched'}</h2>
        {limits && (
          <span className="music__count">
            {limits.underWay} of {limits.atOnce} at once · {limits.today} of {limits.perDay} today
          </span>
        )}
      </div>
      <div className="mdlist" role="list">
        {open.map((g) => (
          <div key={g.id} role="listitem" className={'mdrow mdrow--get mdrow--' + g.state}>
            <DiscoverCover art={g.art} size={40} />
            <span className="mdrow__main">
              <span className="mdrow__title">{g.title}</span>
              <span className="mdrow__artist">{g.artist}</span>
            </span>
            <span className={'mdrow__state' + (g.state === 'failed' ? ' mdrow__state--failed' : '')}>{getWords(g)}</span>
            {g.state === 'failed' ? (
              <button type="button" className="mdrow__get" onClick={() => void gets.ask(again(g))}>
                Try again
              </button>
            ) : (
              <span />
            )}
            <button type="button" className="mdrow__get mdrow__get--quiet" onClick={() => void gets.giveUp(g)} aria-label={(g.state === 'failed' ? 'Dismiss ' : 'Stop getting ') + g.title}>
              {g.state === 'failed' ? 'Dismiss' : 'Stop'}
            </button>
          </div>
        ))}
      </div>
    </section>
  )
}

/** The Discover tab of the music page: the profile's rows. */
export function DiscoverTab() {
  const page = useAsync('music-discover', readRows)
  const d = page.data
  // The server never keeps a request waiting for the source: while it is still making
  // rows it says so, and is asked again.
  usePoll(page.reload, d?.making ? ROWS_POLL_MS : 0)
  // Something was hidden (or shown again): the rows are read again, filled up from what is left.
  const hidden = useHiddenVersion()
  const first = useRef(true)
  useEffect(() => {
    if (first.current) {
      first.current = false
      return
    }
    void page.reload(true)
  }, [hidden]) // eslint-disable-line react-hooks/exhaustive-deps
  if (page.loading && !d)
    return (
      <div className="music__pad">
        <TileSkeleton count={12} />
      </div>
    )
  if (!d) return <LoadError error={page.error} onRetry={() => page.reload()} title="Discover could not be opened" />
  const rows = d.rows.map((r) => ({ ...r, items: shown(r.items) })).filter((r) => r.items.length > 0)
  const problem = sourceWords(d.source)
  return (
    <>
      {problem && (
        <p className="mdisc__note music__pad" role="status">
          {problem}
        </p>
      )}
      <GetsStrip />
      {rows.map((r) => (
        <Row key={r.key} title={r.title} squares>
          {r.items.map((c) => (
            <DiscoverTile key={c.kind + ':' + c.key} card={c} canGet={d.source.canGet} />
          ))}
        </Row>
      ))}
      {rows.length === 0 &&
        (d.making ? (
          <div className="music__pad" aria-busy="true">
            <p className="mdisc__note">Looking for songs you do not have yet…</p>
            <TileSkeleton count={12} />
          </div>
        ) : (
          <Empty icon={<IconExplore size={44} />} title="Nothing to suggest yet">
            Suggestions are made from what you listen to: play some songs, like a few, or bring in a listening history under Account.
          </Empty>
        ))}
    </>
  )
}

const NOTHING: DiscoverFound = { songs: [], albums: [], artists: [] }
const NONE_HERE: MusicTrack[] = []
/** Said where the source's results would be when it could not be asked (WG-14). */
export const SOURCE_SEARCH_FAILED = "Couldn't search outside your library right now."

/**
 * A search of the source that failed: nothing found, and a line that says so when it was
 * the source (or the server) that failed, not a source that is not set up. The search fell
 * quietly to "nothing" and looked like a source that has none of it (audit 2026-12-20 WG-14).
 */
const searchFailed = (e: unknown): DiscoverFound & { failed?: boolean } => {
  const err = e as { status?: number; code?: string } | null
  if (err?.status === 0) throw e // no answer: asked again when the server is back
  if (err?.code === 'no_source' || err?.code === 'source_cannot') return NOTHING
  return { ...NOTHING, failed: true }
}

/** A value that follows another one a moment behind it. */
function useSettled<T>(value: T, ms: number): T {
  const [settled, setSettled] = useState(value)
  useEffect(() => {
    if (value === settled) return
    const t = setTimeout(() => setSettled(value), ms)
    return () => clearTimeout(t)
  }, [value, settled, ms])
  return settled
}

/**
 * Under the results of a search in the library: what the source finds that the library
 * lacks. A side load: a source that fails shows nothing here (the library's own results
 * stand), and one that cannot search is not asked.
 */
export function NotInLibrary({ query, onHere }: { query: string; onHere?: (of: string, songs: MusicTrack[]) => void }) {
  // The source is asked once the words stand, not at every letter.
  const asked = useSettled(query, SEARCH_WAIT_MS)
  const wanted = asked.trim().length >= 2 ? asked.trim() : null
  const found = useAsync<DiscoverFound & { failed?: boolean }>(wanted ? 'music-discover-search:' + wanted : null, () => discover.search(wanted ?? '').catch(searchFailed), [wanted])
  useHiddenVersion()
  useEffect(() => gets.want(), [])
  const d = wanted && asked === query ? found.data : null
  const waiting = query.trim().length >= 2 && (asked !== query || (found.loading && !found.data))
  // The library's own songs among them go to the library's results: none, once the source
  // was asked and says nothing of them, or could not be asked.
  const here = waiting ? null : (d?.here ?? NONE_HERE)
  useEffect(() => {
    if (here) onHere?.(query, here)
  }, [here, query, onHere])
  const songs = shown(d?.songs ?? [])
  const albums = shown(d?.albums ?? [])
  const artists = shown(d?.artists ?? [])
  const can = d?.canGet !== false
  const failed = !!d?.failed
  if (!waiting && !failed && songs.length + albums.length + artists.length === 0) return null
  return (
    <div className="mdfound" data-testid="not-in-library">
      <div className="mdfound__head music__pad">
        <h2>Not in your library</h2>
        {waiting && <span className="spinner spinner--small" role="status" aria-label="Asking the music source" />}
      </div>
      {failed && !waiting && (
        <p className="mdfound__failed music__pad" role="status">
          {SOURCE_SEARCH_FAILED}
        </p>
      )}
      {songs.length > 0 && (
        <Row title="Songs" squares>
          {songs.map((c) => (
            <DiscoverTile key={c.key} card={c} canGet={can} />
          ))}
        </Row>
      )}
      {albums.length > 0 && (
        <Row title="Albums and singles" squares>
          {albums.map((c) => (
            <DiscoverTile key={c.key} card={c} canGet={can} />
          ))}
        </Row>
      )}
      {artists.length > 0 && (
        <Row title="Artists" squares>
          {artists.map((c) => (
            <DiscoverTile key={c.key} card={c} canGet={can} />
          ))}
        </Row>
      )}
    </div>
  )
}

/** The way back to the rows, over a page at the source. */
const BackToDiscover = () => (
  <div className="mdback music__pad">
    <Link className="link link-brand" to={DISCOVER}>
      Discover
    </Link>
  </div>
)

/** What a page shows while it loads, and when it could not be opened. */
function PageState({ loading, error, onRetry, title }: { loading: boolean; error: string | null; onRetry: () => void; title: string }) {
  return (
    <Page>
      <BackToDiscover />
      {loading ? (
        <div className="music__pad">
          <ListSkeleton />
        </div>
      ) : (
        <LoadError error={error} onRetry={onRetry} title={title} />
      )}
    </Page>
  )
}

/** /music/discover/artist?ref=: an artist at the source: their top songs, their albums and singles, artists like them. */
export function MusicDiscoverArtistPage() {
  const [params] = useSearchParams()
  const ref = params.get('ref') ?? ''
  const page = useAsync('music-discover-artist:' + ref, () => discover.artist(ref), [ref])
  useHiddenVersion()
  useEffect(() => gets.want(), [])
  const d = page.data
  if (!d) return <PageState loading={page.loading} error={page.error} onRetry={() => page.reload()} title="This artist could not be opened" />
  const a = d.artist
  const can = d.canGet !== false
  return (
    <Page>
      <BackToDiscover />
      <div className="mhero music__pad">
        <DiscoverCover art={a.art} size={232} round kind="artist" className="mhero__art mhero__art--round" />
        <div className="mhero__text">
          <div className="mhero__kind">Artist</div>
          <h1 className="mhero__title">{a.title}</h1>
          <div className="mhero__facts">{a.inLibrary ? 'Some of their songs are in your library' : 'Not in your library'}</div>
        </div>
      </div>
      {d.songs.length > 0 && (
        <section className="msection music__pad">
          <div className="msection__head">
            <h2>Top songs</h2>
          </div>
          <DiscoverSongList cards={d.songs} canGet={can} />
        </section>
      )}
      {d.singles.length > 0 && (
        <Row title="Singles and EPs" squares>
          {d.singles.map((c, i) => (
            <DiscoverTile key={c.ref + i} card={c} canGet={can} />
          ))}
        </Row>
      )}
      {d.albums.length > 0 && (
        <Row title="Albums" squares>
          {d.albums.map((c, i) => (
            <DiscoverTile key={c.ref + i} card={c} canGet={can} />
          ))}
        </Row>
      )}
      {shown(d.similar).length > 0 && (
        <Row title={'Artists like ' + a.title} squares>
          {shown(d.similar).map((c) => (
            <DiscoverTile key={c.key} card={c} canGet={can} />
          ))}
        </Row>
      )}
      {d.songs.length + d.singles.length + d.albums.length + d.similar.length === 0 && (
        <Empty icon={<IconMusicNote size={44} />} title="The music source has nothing of this artist" small />
      )}
    </Page>
  )
}

/** /music/discover/album?ref=: an album at the source: its songs in their order, each with its own Get. */
export function MusicDiscoverAlbumPage() {
  const [params] = useSearchParams()
  const ref = params.get('ref') ?? ''
  const page = useAsync('music-discover-album:' + ref, () => discover.album(ref), [ref])
  useEffect(() => gets.want(), [])
  const d = page.data
  if (!d) return <PageState loading={page.loading} error={page.error} onRetry={() => page.reload()} title="This album could not be opened" />
  const al = d.album
  const kind = al.release === 'single' ? 'Single' : al.release === 'ep' ? 'EP' : 'Album'
  const has = d.songs.filter((c) => c.track).length
  return (
    <Page>
      <BackToDiscover />
      <div className="mpage">
        <div className="mhero music__pad">
          <DiscoverCover art={al.art} size={232} kind="album" className="mhero__art" />
          <div className="mhero__text">
            <div className="mhero__kind">{kind}</div>
            <h1 className="mhero__title">{al.title}</h1>
            <div className="mhero__facts">
              <CardArtists card={al} />
              {al.year ? ` · ${al.year}` : ''} · {plural(d.songs.length, 'song')}
              {has > 0 && `, ${has} in your library`}
            </div>
            <p className="mdisc__note">Songs are fetched one at a time: each has its own Get.</p>
          </div>
        </div>
        <div className="mpage__main music__pad">
          <DiscoverSongList cards={d.songs} canGet={d.canGet !== false} />
        </div>
      </div>
    </Page>
  )
}

/** /music/discover/like?ref=: the songs like a suggested song that the library lacks. */
export function MusicDiscoverLikePage() {
  const [params] = useSearchParams()
  const ref = params.get('ref') ?? ''
  const page = useAsync('music-discover-like:' + ref, () => discover.similar(ref), [ref])
  useHiddenVersion()
  useEffect(() => gets.want(), [])
  const d = page.data
  if (!d) return <PageState loading={page.loading} error={page.error} onRetry={() => page.reload()} title="The songs like this one could not be read" />
  const items = shown(d.items)
  return (
    <Page>
      <BackToDiscover />
      <div className="music__head music__pad">
        <h1>More like {d.song.title}</h1>
      </div>
      {items.length ? (
        <div className="music__pad">
          <div className="mgrid">
            {items.map((c) => (
              <DiscoverTile key={c.key} card={c} canGet={d.canGet !== false} />
            ))}
          </div>
        </div>
      ) : (
        <Empty icon={<IconMusicNote size={44} />} title="Nothing more like it that you do not have">
          The music source knows no songs like this one that are not in your library already.
        </Empty>
      )}
    </Page>
  )
}
