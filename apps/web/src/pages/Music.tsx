// The Music pages: the library (home, songs, artists, albums, playlists, liked), an
// artist, an album, a playlist. Songs come first: most libraries are single songs, so a
// song is listed by itself and an album appears once two of its songs are there.
import { createContext, Suspense, useCallback, useContext, useEffect, useMemo, useRef, useState, type ComponentType, type CSSProperties, type ReactNode } from 'react'
import { Link, Navigate, useNavigate, useNavigationType, useParams, useSearchParams } from 'react-router'
import { clock, longDuration, music, type AlbumSort, type ArtistSort, type MusicAlbum, type MusicArtist, type MusicGenre, type MusicHome, type MusicMix, type MusicTrack, type PlaylistEntry, type SortDir, type TrackSort, type TracksQuery } from '../api/music'
import { ApiError } from '../api/client'
import { ConfirmButton } from '../components/Form'
import { useAsync, usePoll, type AsyncState } from '../hooks/useAsync'
import { useSession } from '../app/useSession'
import { lazyPage } from '../app/lazyPage'
import { TopBar } from '../components/TopBar'
import { Footer } from '../components/Footer'
import { Row } from '../components/Cards'
import { LoadError, Said } from '../components/Connection'
import { ReadAs } from '../components/ReadAs'
import { NOT_SAVED_MS, whyNotSaved } from '../app/saving'
import { IconAdd, IconAlbum, IconClose, IconGrid, IconHeart, IconList, IconMusicNote, IconPause, IconPlay, IconPlaylist, IconSearch, IconShuffle } from '../components/Icons'
import { playlistsChanged, usePlaylistsVersion } from '../music/changes'
import { MoreButton, NameDialog, SongsMenu, useMenu } from '../music/Menus'
import { AlbumTile, ArtistTile, Cover, Empty, HeartButton, ListSkeleton, PlaylistCover, PlaylistTile, TileSkeleton, TrackList, TrackTile } from '../music/Parts'
import { openNowPlaying, ownAddress } from '../music/links'
import { player, restorePlayer, type PlayedFrom } from '../music/player'
import { usePlayingFrom } from '../music/usePlayer'
import { toast } from '../music/toast'
import { tabStripKeys } from '../music/tabs'
import { ArtWall, picturesOf, WALL_LEAST } from '../music/ArtWall'
import { CoverWall, genrePictures, GenreTile, MixCover, MixTile, RankTile } from '../music/MixTiles'
import { Stage, StageSkeleton, useCurrentTrack } from '../music/Stage'
import { useTint } from '../music/tint'
import { Sleeve } from '../music/Vinyl'
import '../styles/music.css'
import '../styles/musicpages.css'
import { closeWrapped, wrappedClosed, wrappedInSeason, wrappedYearOf } from '../music/wrapped'

// Music Discover (songs the library does not have, from the music source the owner set
// up) is loaded when its tab is first opened, or a search is made: most visits need neither.
const DiscoverTab = lazyPage(() => import('./MusicDiscover'), (m) => m.DiscoverTab)
const NotInLibrary = lazyPage(() => import('./MusicDiscover'), (m) => m.NotInLibrary as ComponentType<object>) as ComponentType<{ query: string; onHere: (of: string, songs: MusicTrack[]) => void }>

type Tab = 'home' | 'discover' | 'songs' | 'artists' | 'albums' | 'genres' | 'playlists' | 'liked'
/** The Discover tab, there only when the server says a music source is set up and answers. */
const DISCOVER_TAB: { id: Tab; label: string } = { id: 'discover', label: 'Discover' }
const TABS: { id: Tab; label: string }[] = [
  { id: 'home', label: 'Home' },
  { id: 'songs', label: 'Songs' },
  { id: 'artists', label: 'Artists' },
  { id: 'albums', label: 'Albums' },
  { id: 'genres', label: 'Genres' },
  { id: 'playlists', label: 'Playlists' },
  { id: 'liked', label: 'Liked' },
]

const plural = (n: number, one: string, many = one + 's') => `${n.toLocaleString()} ${n === 1 ? one : many}`

// "Explore" shows the same pick for as long as the page is open: a new one at every
// refresh of the list behind it would shuffle the tiles under the pointer. The server
// draws the pick (sort=random), and the same seed is the same pick.
export const visitSeed = Math.floor(Math.random() * 2 ** 31)

/**
 * A read whose "not there" (the server's 404) is an answer, `{ found: null }`, and not a
 * failure. A page that was shown once is kept and read again when it is come back to; a
 * failure keeps what is kept on screen (right, for a server that is away), and "it is gone"
 * was treated as one: an album or playlist deleted meanwhile went on being shown.
 */
function orGone<T>(read: Promise<T>): Promise<{ found: T | null }> {
  return read.then(
    (found) => ({ found }),
    (e) => {
      if (e instanceof ApiError && e.status === 404) return { found: null }
      throw e
    },
  )
}

/** What a page shows for something that is not in the library (any more). */
function Gone({ what }: { what: string }) {
  return (
    <Empty icon={<IconMusicNote size={44} />} title={`This ${what} is not in the library`} action={<Link className="btn btn--grey" to="/music">To the music</Link>}>
      It may have been removed, or its files moved, since this address was kept.
    </Empty>
  )
}

/** How often an empty library that is being read is asked about again. */
const SCAN_POLL_MS = 3000

/** How many tiles the home's rows of albums and artists hold, and its row of genres. */
const HOME_ROW = 24
const HOME_GENRES = 12

/** The genres, the one with the most songs first. */
const genresByCount = (list: MusicGenre[] | null) => [...(list ?? [])].sort((a, b) => b.trackCount - a.trackCount || a.name.localeCompare(b.name))

/** Says which cover the page is lit by, for as long as whoever says it is there. */
const PageLight = createContext<(art: string | undefined) => void>(() => {})
function useLight(art: string | undefined) {
  const light = useContext(PageLight)
  useEffect(() => {
    light(art)
    return () => light(undefined)
  }, [light, art])
}

/**
 * A music page. It takes its colours from a cover (`art`, or what a part of it says with
 * useLight): the light at its top, and the bright one on what is pressed or on.
 */
function Page({ children, art }: { children: ReactNode; art?: string }) {
  const [said, setSaid] = useState<string | undefined>()
  const tint = useTint(said ?? art)
  const style = tint ? ({ '--one': tint.one, '--two': tint.two, '--live': tint.live } as CSSProperties) : undefined
  return (
    <div className={'page page--tab page--phone page--fill page--music' + (tint ? ' page--lit' : '')} style={style}>
      <TopBar phone="tab" />
      <div className="mair" aria-hidden="true" />
      <div className="music">
        <PageLight.Provider value={setSaid}>{children}</PageLight.Provider>
      </div>
      <Footer />
    </div>
  )
}

/** /music: the library, by tab; a search across all of it replaces the tabs while there is one. */
export function Music() {
  const [params, setParams] = useSearchParams()
  const discover = !!useSession()?.musicDiscover
  const tabs = useMemo(() => (discover ? [TABS[0], DISCOVER_TAB, ...TABS.slice(1)] : TABS), [discover])
  const tab = (tabs.find((t) => t.id === params.get('tab'))?.id ?? 'home') as Tab
  const query = params.get('q') ?? ''
  const [typed, setTyped] = useState(query)
  // The box takes the address's search when the address changed by other means (Back, a
  // link). Its own search coming back, a moment after it was typed, is not news to it:
  // taken up again, it overwrote the letter typed as it landed.
  const sent = useRef(query)
  useEffect(() => {
    if (query === sent.current) return
    sent.current = query
    setTyped(query)
  }, [query])
  // The address as it is now, also for what was set going a moment ago (the search's wait).
  const now = useRef({ params, setParams })
  now.current = { params, setParams }
  const change = (set: (p: URLSearchParams) => void) => {
    const next = new URLSearchParams(now.current.params)
    set(next)
    now.current.setParams(next, { replace: true })
  }
  // The search follows the typing, a moment behind it.
  useEffect(() => {
    if (typed.trim() === query) return
    const t = setTimeout(() => {
      sent.current = typed.trim()
      // Into the address as it is when the moment is over, not as it was when the key
      // was pressed (change() goes by the address of now): a tab pressed within that
      // moment was dropped from the address again.
      change((p) => (typed.trim() ? p.set('q', typed.trim()) : p.delete('q')))
    }, 250)
    return () => clearTimeout(t)
  }, [typed]) // eslint-disable-line react-hooks/exhaustive-deps
  const home = useAsync('music-home', () => music.home())
  const empty = home.data != null && home.data.counts.tracks === 0
  // The first screen's rows are what was listened to and what came in: read again each
  // time the Home tab is come back to (the page stays while the tabs change, and the rows
  // were those of when it was opened), and every few seconds while an empty library is
  // being read from the folders ("songs appear here as they are read").
  const opened = useRef(true)
  useEffect(() => {
    if (opened.current) {
      opened.current = false
      return
    }
    if (tab === 'home') void home.reload(true)
  }, [tab]) // eslint-disable-line react-hooks/exhaustive-deps
  usePoll(home.reload, empty && home.data?.scanning ? SCAN_POLL_MS : 0)
  // On a narrow screen the tabs are a strip that is moved sideways: the tab that is open
  // is brought into it (opened by a link, "Genres" was past the strip's edge). The strip's
  // own place is set; nothing else on the page is moved for it.
  const strip = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const bar = strip.current
    const on = bar?.querySelector<HTMLElement>('.on')
    if (!bar || !on) return
    const to = tabStripScroll(bar.scrollLeft, bar.clientWidth, on.offsetLeft, on.offsetWidth)
    if (to !== bar.scrollLeft) bar.scrollLeft = to
  }, [tab, empty, query])
  // A tab opens as itself: the order, the direction and the genre chosen in another are
  // that tab's (carried along, the artists were asked for in the songs' order, and
  // "Genres" led back into the genre left open).
  const openTab = (id: string) =>
    change((p) => {
      if (id === 'home') p.delete('tab')
      else p.set('tab', id)
      for (const own of ['sort', 'dir', 'genre']) p.delete(own)
    })

  // Lit by the song that plays, else by the last one that did (Home: by the one looked at, HomeTab).
  const current = useCurrentTrack()
  const search = !empty && (
    <label className="music__search">
      <IconSearch size={20} />
      <input value={typed} onChange={(e) => setTyped(e.target.value)} placeholder="Search songs, artists, albums" aria-label="Search music" />
      {typed && (
        <button type="button" onClick={() => setTyped('')} aria-label="Clear the search">
          <IconClose size={18} />
        </button>
      )}
    </label>
  )
  return (
    <Page art={current?.art ?? home.data?.recentlyPlayed?.[0]?.art}>
      <h1 className="music__h1">Music</h1>
      {empty ? (
        <NoMusic scanning={!!home.data?.scanning} />
      ) : query ? (
        <>
          {/* Where the tabs are, and as tall: what is found does not jump up under the heading as the first letter is typed. */}
          <div className="mtop music__pad">
            <div className="mfound">
              <span>
                Results for <b>“{query}”</b>
              </span>
              <button type="button" className="link link-brand" onClick={() => setTyped('')}>
                Back to the library
              </button>
            </div>
            {search}
          </div>
          <SearchResults query={query} />
        </>
      ) : (
        <>
          <div className="mtop music__pad">
            <div className="mtabs" role="tablist" aria-label="The library" ref={strip} onKeyDown={(e) => tabStripKeys(e, (i) => openTab(tabs[i].id))}>
              {tabs.map((t) => (
                <button
                  key={t.id}
                  role="tab"
                  id={'music-tab-' + t.id}
                  aria-controls="music-tabpanel"
                  aria-selected={tab === t.id}
                  tabIndex={tab === t.id ? 0 : -1}
                  className={tab === t.id ? 'on' : ''}
                  onClick={() => openTab(t.id)}
                >
                  {t.label}
                </button>
              ))}
            </div>
            {search}
          </div>
          <div className="music__tab" key={tab} role="tabpanel" id="music-tabpanel" aria-labelledby={'music-tab-' + tab}>
            {tab === 'home' && <HomeTab home={home} />}
            {tab === 'discover' && (
              <Suspense
                fallback={
                  <div className="music__pad">
                    <TileSkeleton count={12} />
                  </div>
                }
              >
                <DiscoverTab />
              </Suspense>
            )}
            {tab === 'songs' && <SongsTab />}
            {tab === 'artists' && <ArtistsTab />}
            {tab === 'albums' && <AlbumsTab />}
            {tab === 'genres' && <GenresTab />}
            {tab === 'playlists' && <PlaylistsTab />}
            {tab === 'liked' && <LikedTab />}
          </div>
        </>
      )}
    </Page>
  )
}

function NoMusic({ scanning }: { scanning: boolean }) {
  const s = useSession()
  if (scanning)
    return (
      <Empty icon={<IconMusicNote size={44} />} title="Reading the music folder…">
        Songs appear here as they are read.
      </Empty>
    )
  return (
    <Empty
      icon={<IconMusicNote size={44} />}
      title="No music yet"
      action={
        s?.isAdmin ? (
          <Link to="/account/library" className="btn btn--brand">
            <IconAdd size={20} /> Add a music folder
          </Link>
        ) : undefined
      }
    >
      {s?.isAdmin ? 'Point Roxy at a folder of songs: they are read from their tags, wherever they sit in it.' : 'This server has no music folder yet.'}
    </Empty>
  )
}

/** Every song, to play all of it at once. The library's size is known; lists are capped at 1000 a request. */
const allTracks = (query: TracksQuery = {}): Promise<MusicTrack[]> => music.allTracks(query)

/** The sorts that run from the newest, the most or the latest by themselves (the server's own way round); the others run from A, or from the shortest. */
const DOWN_FIRST = new Set<string>(['added', 'plays', 'recent', 'favorited', 'year', 'tracks', 'albums'])

/** Which way a sort runs when nothing turns it around. */
export function ownWay(sort: string): SortDir {
  return DOWN_FIRST.has(sort) ? 'desc' : 'asc'
}

/**
 * A list's order, kept in the address: what it goes by (`sort`) and, when it was turned
 * around, which way (`dir`). Another sort starts its own way round again.
 */
function useOrder<S extends string>(sorts: readonly { id: S; label: string }[], first: S) {
  const [params, setParams] = useSearchParams()
  const sort = (sorts.find((x) => x.id === params.get('sort'))?.id ?? first) as S
  const asked = params.get('dir')
  const dir: SortDir | undefined = asked === 'asc' || asked === 'desc' ? asked : undefined
  const way = dir ?? ownWay(sort)
  const change = (set: (p: URLSearchParams) => void) => {
    const next = new URLSearchParams(params)
    set(next)
    setParams(next, { replace: true })
  }
  return {
    sort,
    /** What to ask the server for: nothing when the sort runs its own way. */
    dir: dir && dir !== ownWay(sort) ? dir : undefined,
    way,
    setSort: (to: S) =>
      change((p) => {
        if (to === first) p.delete('sort')
        else p.set('sort', to)
        p.delete('dir')
      }),
    turn: () =>
      change((p) => {
        const to: SortDir = way === 'asc' ? 'desc' : 'asc'
        if (to === ownWay(sort)) p.delete('dir')
        else p.set('dir', to)
      }),
  }
}

/** What a list is sorted by, and a button that turns it around (its arrow shows which way it runs now). */
function OrderControls<S extends string>({ sorts, order, what }: { sorts: readonly { id: S; label: string }[]; order: ReturnType<typeof useOrder<S>>; what: string }) {
  const down = order.way === 'desc'
  return (
    <>
      <select className="music__sort" value={order.sort} onChange={(e) => order.setSort(e.target.value as S)} aria-label={`Sort the ${what} by`}>
        {sorts.map((x) => (
          <option key={x.id} value={x.id}>
            {x.label}
          </option>
        ))}
      </select>
      <button
        type="button"
        className={'music__dir' + (down ? ' music__dir--down' : '')}
        onClick={order.turn}
        aria-label={down ? 'Descending: turn the order around' : 'Ascending: turn the order around'}
        title={down ? 'Descending' : 'Ascending'}
      >
        <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
          <path d="M12 5v14M6 11l6-6 6 6" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </button>
    </>
  )
}

/** A button that goes to another tab of the library (from an empty one). */
function TabButton({ tab, children }: { tab: Tab; children: ReactNode }) {
  const [, setParams] = useSearchParams()
  return (
    <button className="btn btn--brand" onClick={() => setParams({ tab }, { replace: true })}>
      {children}
    </button>
  )
}

function ShuffleAll({ label = 'Shuffle all', grey = false }: { label?: string; grey?: boolean }) {
  const [busy, setBusy] = useState(false)
  const go = async () => {
    setBusy(true)
    try {
      const tracks = await allTracks()
      if (tracks.length)
        player.playTracks(tracks, Math.floor(Math.random() * tracks.length), {
          shuffle: true,
        })
    } catch {
      toast.show('The songs could not be read from the server')
    } finally {
      setBusy(false)
    }
  }
  return (
    <button className={'btn ' + (grey ? 'btn--grey' : 'btn--brand')} onClick={go} disabled={busy} aria-busy={busy}>
      <IconShuffle size={20} /> {label}
    </button>
  )
}

function HomeTab({ home }: { home: AsyncState<MusicHome> }) {
  const [, setParams] = useSearchParams()
  // Roxy Wrapped's card: in its season only, and put away for the year by its X (per profile).
  const profileId = useSession()?.profileId
  const today = new Date()
  const wrapYear = wrappedYearOf(today)
  const [wrapClosedFor, setWrapClosedFor] = useState<string | null>(null)
  const wrapShown = wrappedInSeason(today) && wrapClosedFor !== `${profileId}:${wrapYear}` && !wrappedClosed(profileId, wrapYear)
  const changes = usePlaylistsVersion()
  const lists = useAsync('music-playlists', () => music.playlists(), [changes])
  // Asked of the server as what the rows show, not picked here out of every album and
  // artist there is: some albums at random (the same ones for the whole visit), and the
  // artists with the most songs.
  const albums = useAsync('music-explore', () => music.albums({ sort: 'random', seed: visitSeed, limit: HOME_ROW }))
  const artists = useAsync('music-top-artists', () => music.artists({ sort: 'tracks', limit: HOME_ROW }))
  const mixes = useAsync('music-mixes', () => music.mixes())
  const genres = useAsync('music-genres', () => music.genres())
  const byCount = useMemo(() => genresByCount(genres.data).slice(0, HOME_GENRES), [genres.data])
  const pictures = useMemo(() => genrePictures(byCount), [byCount])
  // The stage: what was listened to, or (nothing yet) the songs that came in last.
  const heard = home.data?.recentlyPlayed
  const came = home.data?.recentlyAdded
  const staged = useMemo(() => (heard?.length ? heard : (came ?? []).flatMap((e) => (e.track ? [e.track] : []))), [heard, came])
  const [look, setLook] = useState<MusicTrack | null>(null)
  useLight(look?.art)
  const explore = albums.data?.albums ?? []
  const top = artists.data?.artists ?? []
  if (home.loading && !home.data)
    return (
      <>
        <StageSkeleton />
        <div className="music__pad">
          <TileSkeleton count={12} />
        </div>
      </>
    )
  if (home.error && !home.data) return <LoadError error={home.error} onRetry={() => home.reload()} />
  const d = home.data
  if (!d) return null
  const added = d.recentlyAdded ?? []
  const most = (d.mostPlayed ?? []).slice(0, 10)
  const playlists = lists.data?.playlists ?? []
  // A press on a lone song among "recently added" plays the lone songs from there on.
  const addedSongs = added.flatMap((e) => (e.track ? [e.track] : []))
  const more = (tab: Tab, sort?: string) => (
    <button className="link link-brand" onClick={() => setParams(sort ? { tab, sort } : { tab }, { replace: true })}>
      See all
    </button>
  )
  return (
    <>
      <Stage songs={staged} title={heard?.length ? 'Jump back in' : 'New in your library'} onLook={setLook}>
        <ShuffleAll grey />
      </Stage>
      {/* What there is, and Wrapped's card in its season: at its right on a wide window, over it on a narrow one. */}
      <div className="music__pad music__first">
        <div className="music__actions">
          {!staged.length && <ShuffleAll />}
          <span className="music__count">
            <b>{d.counts.tracks.toLocaleString()}</b> {d.counts.tracks === 1 ? 'song' : 'songs'}
          </span>
          <span className="music__count">
            <b>{d.counts.artists.toLocaleString()}</b> {d.counts.artists === 1 ? 'artist' : 'artists'}
          </span>
          <span className="music__count">
            <b>{d.counts.albums.toLocaleString()}</b> {d.counts.albums === 1 ? 'album' : 'albums'}
          </span>
        </div>
        {wrapShown && (
          <div className="wr-wrap">
            <Link to="/music/wrapped" className="wr-card" data-testid="wrapped-card">
              <span>
                <small>ROXY WRAPPED</small>
                <b>Your {wrapYear} in music</b>
              </span>
              <span aria-hidden="true">✦</span>
            </Link>
            <button
              type="button"
              className="wr-close"
              data-testid="wrapped-close"
              aria-label={`Hide Roxy Wrapped for ${wrapYear}`}
              title="Hide until next year"
              onClick={() => {
                closeWrapped(profileId, wrapYear)
                setWrapClosedFor(`${profileId}:${wrapYear}`)
              }}
            >
              <IconClose />
            </button>
          </div>
        )}
      </div>
      {mixes.loading && !mixes.data ? (
        <Row title="Made for you" squares>
          {Array.from({ length: HOME_ROW }, (_, i) => (
            <div key={i} className="mtile" aria-hidden="true">
              <div className="mtile__art bone" style={{ aspectRatio: '1 / 1' }} />
              <div className="bone bone--line" style={{ width: '70%', marginTop: 12 }} />
              <div className="bone bone--line" style={{ width: '50%', marginTop: 8 }} />
            </div>
          ))}
        </Row>
      ) : (
        !!mixes.data?.length && (
          <Row title="Made for you" squares>
            {mixes.data.map((m) => (
              <MixTile key={m.id} mix={m} />
            ))}
          </Row>
        )
      )}
      {added.length > 0 && (
        <Row title="Recently added" squares more={more('songs', 'added')}>
          {added.map((e) =>
            e.album ? (
              <AlbumTile key={'a' + e.album.id} album={e.album} />
            ) : e.track ? (
              <TrackTile key={e.track.id} track={e.track} list={addedSongs} index={addedSongs.indexOf(e.track)} />
            ) : null,
          )}
        </Row>
      )}
      {most.length > 0 && (
        <Row title="Your most played" squares more={more('songs', 'plays')}>
          {most.map((t, i) => (
            <RankTile key={t.id} track={t} list={most} index={i} />
          ))}
        </Row>
      )}
      {playlists.length > 0 && (
        <Row title="Your playlists" squares more={more('playlists')}>
          {playlists.map((p) => (
            <PlaylistTile key={p.id} playlist={p} />
          ))}
        </Row>
      )}
      {explore.length > 0 && (
        <Row title="Explore your albums" squares more={more('albums')}>
          {explore.map((a) => (
            <AlbumTile key={a.id} album={a} />
          ))}
        </Row>
      )}
      {top.length > 0 && (
        <Row title="Top artists" squares more={more('artists')}>
          {top.map((a) => (
            <ArtistTile key={a.id} artist={a} />
          ))}
        </Row>
      )}
      {byCount.length > 0 && (
        <Row title="Genres" thumbs more={more('genres')}>
          {byCount.map((g, i) => (
            <GenreTile key={g.name} genre={g} art={pictures[i]} to={genreLink(g.name)} />
          ))}
        </Row>
      )}
    </>
  )
}

const SORTS: { id: TrackSort; label: string }[] = [
  { id: 'title', label: 'Title' },
  { id: 'artist', label: 'Artist' },
  { id: 'album', label: 'Album' },
  { id: 'added', label: 'Date added' },
  { id: 'plays', label: 'Plays' },
  { id: 'year', label: 'Year' },
  { id: 'duration', label: 'Length' },
]

const ARTIST_SORTS: { id: ArtistSort; label: string }[] = [
  { id: 'name', label: 'Name' },
  { id: 'plays', label: 'Plays' },
  { id: 'recent', label: 'Last played' },
  { id: 'tracks', label: 'Songs' },
]

const ALBUM_SORTS: { id: AlbumSort; label: string }[] = [
  { id: 'artist', label: 'Artist' },
  { id: 'title', label: 'Title' },
  { id: 'added', label: 'Date added' },
  { id: 'year', label: 'Year' },
  { id: 'plays', label: 'Plays' },
  { id: 'recent', label: 'Last played' },
]

/**
 * Play and Shuffle over a list. On an album's, an artist's or a playlist's own page
 * (`from`), Play is Pause while that is what plays, and goes on with it when it is
 * paused: as its tile does, it does not start it again from the top.
 */
function PlayButtons({ tracks, count, children, from }: { tracks: MusicTrack[]; count?: string; children?: ReactNode; from?: PlayedFrom }) {
  const { current, playing } = usePlayingFrom(from)
  return (
    <div className="music__bar">
      <button className="btn btn--brand" onClick={() => (current ? player.toggle() : player.playTracks(tracks, 0, { shuffle: false, from }))} disabled={!tracks.length}>
        {playing ? (
          <>
            <IconPause size={20} /> Pause
          </>
        ) : (
          <>
            <IconPlay size={20} /> Play
          </>
        )}
      </button>
      <button
        className="btn btn--grey"
        onClick={() =>
          tracks.length &&
          player.playTracks(tracks, Math.floor(Math.random() * tracks.length), {
            shuffle: true,
            from,
          })
        }
        disabled={!tracks.length}
      >
        <IconShuffle size={20} /> Shuffle
      </button>
      {children}
      {count && <span className="music__count">{count}</span>}
    </div>
  )
}

/** How this browser shows the songs: as a list, or as a wall of their covers. */
const SONGS_VIEW = 'roxy.songs'

function SongsTab() {
  const order = useOrder(SORTS, 'title')
  const { sort, dir } = order
  const songs = useAsync(`music-songs:${sort}:${dir ?? ''}`, () => allTracks({ sort, dir }), [sort, dir])
  const tracks = songs.data ?? []
  const [wall, setWall] = useState(() => localStorage.getItem(SONGS_VIEW) === 'wall')
  const look = (to: boolean) => {
    setWall(to)
    localStorage.setItem(SONGS_VIEW, to ? 'wall' : 'list')
  }
  const loading = songs.loading && !songs.data
  const failed = !!songs.error && !songs.data
  // The bar with the order's controls stays while the order asked for loads: taken away
  // with the list, the control that was just used was gone from under the keyboard.
  return (
    <div className="music__pad">
      <PlayButtons tracks={tracks} count={loading || failed ? undefined : plural(tracks.length, 'song')}>
        <span className="music__spacer" />
        <div className="mview" role="group" aria-label="Show the songs as">
          <button type="button" className={wall ? '' : 'mview--on'} onClick={() => look(false)} aria-pressed={!wall} aria-label="A list" title="List">
            <IconList size={20} />
          </button>
          <button type="button" className={wall ? 'mview--on' : ''} onClick={() => look(true)} aria-pressed={wall} aria-label="A wall of covers" title="Covers">
            <IconGrid size={18} />
          </button>
        </div>
        <OrderControls sorts={SORTS} order={order} what="songs" />
      </PlayButtons>
      {loading ? <ListSkeleton /> : failed ? <LoadError error={songs.error} onRetry={() => songs.reload()} /> : wall ? <CoverWall tracks={tracks} /> : <TrackList tracks={tracks} plays={sort === 'plays'} header />}
    </div>
  )
}

function ArtistsTab() {
  const order = useOrder(ARTIST_SORTS, 'name')
  const { sort, dir } = order
  const artists = useAsync(`music-artists:${sort}:${dir ?? ''}`, () => music.allArtists({ sort, dir }), [sort, dir])
  const loading = artists.loading && !artists.data
  const failed = !!artists.error && !artists.data
  const list = artists.data ?? []
  return (
    <div className="music__pad">
      <div className="music__bar">
        <span className="music__count">{loading || failed ? '' : plural(list.length, 'artist')}</span>
        <span className="music__spacer" />
        <OrderControls sorts={ARTIST_SORTS} order={order} what="artists" />
      </div>
      {loading ? (
        <TileSkeleton round />
      ) : failed ? (
        <LoadError error={artists.error} onRetry={() => artists.reload()} />
      ) : (
        <div className="mgrid">
          {list.map((a) => (
            <ArtistTile key={a.id} artist={a} />
          ))}
        </div>
      )}
    </div>
  )
}

function AlbumsTab() {
  const order = useOrder(ALBUM_SORTS, 'artist')
  const { sort, dir } = order
  const albums = useAsync(`music-albums:${sort}:${dir ?? ''}`, () => music.allAlbums({ sort, dir }), [sort, dir])
  const loading = albums.loading && !albums.data
  const failed = !!albums.error && !albums.data
  const list = albums.data ?? []
  if (!loading && !failed && !list.length)
    return (
      <Empty icon={<IconAlbum size={44} />} title="No albums yet" action={<TabButton tab="songs">See the songs</TabButton>}>
        An album is listed once two of its songs are in the library. Single songs are under Songs.
      </Empty>
    )
  return (
    <div className="music__pad">
      <div className="music__bar">
        <span className="music__count">{loading || failed ? '' : plural(list.length, 'album')}</span>
        <span className="music__spacer" />
        <OrderControls sorts={ALBUM_SORTS} order={order} what="albums" />
      </div>
      {loading ? (
        <TileSkeleton />
      ) : failed ? (
        <LoadError error={albums.error} onRetry={() => albums.reload()} />
      ) : (
        <div className="mgrid">
          {list.map((a) => (
            <AlbumTile key={a.id} album={a} />
          ))}
        </div>
      )}
    </div>
  )
}

/**
 * Where a strip of tabs `width` wide that stands at `at` has to stand so that the open
 * tab (from `left`, `tabWidth` wide, in the strip's own measure) is whole inside it, with
 * a little of its neighbour showing: where it is when the tab is in view already.
 */
export function tabStripScroll(at: number, width: number, left: number, tabWidth: number, margin = 24): number {
  if (left - margin < at) return Math.max(0, left - margin)
  if (left + tabWidth + margin > at + width) return left + tabWidth + margin - width
  return at
}

/** The address of a genre's own list, inside the library's Genres tab. */
export const genreLink = (name: string) => '/music?tab=genres&genre=' + encodeURIComponent(name)

/**
 * Genres: every genre the songs' tags name, the one with the most songs first; one of
 * them opened shows its albums and its songs.
 */
function GenresTab() {
  const [params, setParams] = useSearchParams()
  const picked = params.get('genre')
  const set = (genre: string | null) => {
    const next = new URLSearchParams(params)
    if (genre) next.set('genre', genre)
    else next.delete('genre')
    setParams(next)
  }
  return picked ? <GenreView name={picked} onBack={() => set(null)} /> : <GenreList />
}

/** How many genres are tiles; the ones of fewer songs after them are names (a tag most libraries have a hundred of). */
const GENRE_TILES = 24

function GenreList() {
  const genres = useAsync('music-genres', () => music.genres())
  const list = useMemo(() => genresByCount(genres.data), [genres.data])
  const tiles = list.slice(0, GENRE_TILES)
  const pictures = useMemo(() => genrePictures(list.slice(0, GENRE_TILES)), [list])
  if (genres.loading && !genres.data)
    return (
      <div className="music__pad">
        <ListSkeleton />
      </div>
    )
  if (genres.error && !genres.data) return <LoadError error={genres.error} onRetry={() => genres.reload()} />
  if (!list.length)
    return (
      <Empty icon={<IconMusicNote size={44} />} title="No genres yet" action={<TabButton tab="songs">See the songs</TabButton>}>
        Genres come from the songs’ own tags, and none of the songs here names one.
      </Empty>
    )
  return (
    <div className="music__pad">
      <div className="music__bar">
        <span className="music__count">{plural(list.length, 'genre')}</span>
      </div>
      <div className="mgenres">
        {tiles.map((g, i) => (
          <GenreTile key={g.name} genre={g} art={pictures[i]} to={genreLink(g.name)} />
        ))}
      </div>
      {list.length > GENRE_TILES && (
        <div className="mgenres__more">
          {list.slice(GENRE_TILES).map((g) => (
            <Link key={g.name} to={genreLink(g.name)} className="mchip">
              {g.name} <span>{g.trackCount.toLocaleString()}</span>
            </Link>
          ))}
        </div>
      )}
    </div>
  )
}

function GenreView({ name, onBack }: { name: string; onBack: () => void }) {
  const page = useAsync('music-genre:' + name, async () => {
    const [tracks, albums] = await Promise.all([allTracks({ genre: name, sort: 'artist' }), music.allAlbums({ genre: name, sort: 'year' })])
    return { tracks, albums }
  }, [name])
  const d = page.data
  useLight(d?.tracks.find((t) => t.art)?.art)
  const head = (
    <div className="mgenrehead">
      <button type="button" className="link link-brand" onClick={onBack}>
        All genres
      </button>
      <h2>{name}</h2>
    </div>
  )
  if (page.loading && !d)
    return (
      <div className="music__pad">
        {head}
        <ListSkeleton />
      </div>
    )
  if (!d)
    return (
      <div className="music__pad">
        {head}
        <LoadError error={page.error} onRetry={() => page.reload()} />
      </div>
    )
  return (
    <>
      <div className="music__pad">
        {head}
        {d.tracks.length > 0 ? (
          <PlayButtons tracks={d.tracks} count={plural(d.tracks.length, 'song')} />
        ) : (
          <p className="music__count">No song in the library is of this genre any more.</p>
        )}
      </div>
      {d.albums.length > 0 && (
        <Row title="Albums" squares>
          {d.albums.map((a) => (
            <AlbumTile key={a.id} album={a} />
          ))}
        </Row>
      )}
      {d.tracks.length > 0 && (
        <div className="music__pad">
          <TrackList tracks={d.tracks} header />
        </div>
      )}
    </>
  )
}

function PlaylistsTab() {
  const changes = usePlaylistsVersion()
  const lists = useAsync('music-playlists', () => music.playlists(), [changes])
  const mixes = useAsync('music-mixes', () => music.mixes())
  const [naming, setNaming] = useState(false)
  const nav = useNavigate()
  if (lists.loading && !lists.data)
    return (
      <div className="music__pad">
        <TileSkeleton count={6} />
      </div>
    )
  if (lists.error && !lists.data) return <LoadError error={lists.error} onRetry={() => lists.reload()} />
  const list = lists.data?.playlists ?? []
  const make = (
    <button className="btn btn--brand" onClick={() => setNaming(true)}>
      <IconAdd size={20} /> New playlist
    </button>
  )
  return (
    <div className="music__pad">
      {list.length ? (
        <>
          <div className="music__bar">
            {make}
            <span className="music__count">{plural(list.length, 'playlist')}</span>
          </div>
          <div className="mgrid">
            {list.map((p) => (
              <PlaylistTile key={p.id} playlist={p} />
            ))}
          </div>
        </>
      ) : (
        <Empty icon={<IconPlaylist size={44} />} title="No playlists yet" action={make}>
          Make one here, or from the three dots on any song, album or the queue: “Add to playlist”.
        </Empty>
      )}
      {!!mixes.data?.length && (
        <section className="mbelow">
          <div className="msection__head">
            <h2>Made for you</h2>
            <span className="music__count">New every day</span>
          </div>
          <div className="mgrid">
            {mixes.data.map((m) => (
              <MixTile key={m.id} mix={m} />
            ))}
          </div>
        </section>
      )}
      {naming && (
        <NameDialog
          title="New playlist"
          action="Create"
          onClose={() => setNaming(false)}
          onSubmit={async (name) => {
            const made = await music.createPlaylist(name)
            playlistsChanged()
            nav('/music/playlist/' + made.id)
          }}
        />
      )}
    </div>
  )
}

function LikedTab() {
  const liked = useAsync('music-liked', () => allTracks({ favorite: true, sort: 'favorited' }))
  if (liked.loading && !liked.data)
    return (
      <div className="music__pad">
        <ListSkeleton />
      </div>
    )
  if (liked.error && !liked.data) return <LoadError error={liked.error} onRetry={() => liked.reload()} />
  const tracks = liked.data ?? []
  if (!tracks.length)
    return (
      <Empty icon={<IconHeart size={44} />} title="No liked songs yet" action={<TabButton tab="songs">Find some to like</TabButton>}>
        The heart on a song keeps it here, the newest first.
      </Empty>
    )
  return (
    <LikedSongs tracks={tracks} />
  )
}

function LikedSongs({ tracks }: { tracks: MusicTrack[] }) {
  const pictures = picturesOf(tracks)
  useLight(pictures[0])
  const total = tracks.reduce((ms, t) => ms + t.durationMs, 0)
  return (
    <>
      <div className="mhero mhero--tab music__pad">
        <MixCover mix={{ id: 'liked', kind: 'repeat', name: '', note: '', trackCount: tracks.length, art: pictures.slice(0, 3) }} className="mhero__art mhero__art--liked" />
        <div className="mhero__text">
          <div className="mhero__kind">Yours</div>
          <h2 className="mhero__title">Liked songs</h2>
          <div className="mhero__facts">
            {plural(tracks.length, 'song')}, {total >= 3_600_000 ? longDuration(total) : clock(total)}
          </div>
          <PlayButtons tracks={tracks} />
        </div>
      </div>
      <div className="music__pad">
        <TrackList tracks={tracks} header />
      </div>
    </>
  )
}

/** What a search finds: in the library, and under it (where a music source is set up) what the library lacks. */
function SearchResults({ query }: { query: string }) {
  const discover = !!useSession()?.musicDiscover
  // The library's own songs that the source found for these words: it knows a song by more
  // than its name ("the opening of ..."), and they belong with the library's.
  const [here, setHere] = useState<{ of: string; songs: MusicTrack[] } | null>(null)
  const onHere = useCallback((of: string, songs: MusicTrack[]) => setHere({ of, songs }), [])
  return (
    <>
      <LibraryResults query={query} discover={discover} here={here?.of === query ? here.songs : null} />
      {discover && (
        <Suspense fallback={null}>
          <NotInLibrary query={query} onHere={onHere} />
        </Suspense>
      )}
    </>
  )
}

const NO_SONGS: MusicTrack[] = []

/** here: what the source found of the library's own, null while it is being asked. */
function LibraryResults({ query, discover, here }: { query: string; discover: boolean; here: MusicTrack[] | null }) {
  const found = useAsync('music-search:' + query, () => music.search(query), [query])
  const own = found.data?.tracks ?? NO_SONGS
  const tracks = useMemo(() => {
    const more = (here ?? NO_SONGS).filter((t) => !own.some((o) => o.id === t.id))
    return more.length ? [...own, ...more] : own
  }, [own, here])
  if (found.loading && !found.data)
    return (
      <div className="music__pad">
        <ListSkeleton count={6} />
      </div>
    )
  if (found.error && !found.data) return <LoadError error={found.error} onRetry={() => found.reload()} />
  const d = found.data
  const none = !d || tracks.length + d.albums.length + d.artists.length === 0
  // Not said before the source was asked: it may know one of the library's own by it.
  if (none && discover && here == null)
    return (
      <div className="music__pad">
        <ListSkeleton count={2} />
      </div>
    )
  if (none)
    return (
      <Empty icon={<IconSearch size={44} />} title={discover ? `Nothing in your library for “${query}”` : `Nothing found for “${query}”`} small={discover}>
        Try fewer words, or another spelling.
      </Empty>
    )
  return (
    <>
      <ReadAs corrected={d.corrected} className="music__pad" />
      {d.artists.length > 0 && (
        <Row title="Artists" squares>
          {d.artists.map((a) => (
            <ArtistTile key={a.id} artist={a} />
          ))}
        </Row>
      )}
      {d.albums.length > 0 && (
        <Row title="Albums" squares>
          {d.albums.map((a) => (
            <AlbumTile key={a.id} album={a} />
          ))}
        </Row>
      )}
      {tracks.length > 0 && (
        <section className="msection music__pad">
          <div className="msection__head">
            <h2>Songs</h2>
          </div>
          <TrackList tracks={tracks} header />
        </section>
      )}
    </>
  )
}

/** The ⋮ beside a page's Play and Shuffle: the whole of it next, at the end of the queue, into a playlist. */
function PageMenu({ tracks, label, from }: { tracks: MusicTrack[]; label: string; from?: PlayedFrom }) {
  const menu = useMenu()
  return (
    <>
      <MoreButton label={'More for ' + label} open={!!menu.at} onClick={menu.toggle} />
      {/* (what the page is of: an album's or a playlist's menu can save it as files) */}
      {menu.at && <SongsMenu at={menu.at} onClose={menu.close} tracks={async () => tracks} from={from} />}
    </>
  )
}

/** /music/artist/:id: every song the artist is on, then their albums. */
export function MusicArtistPage() {
  const { id = '' } = useParams()
  const page = useAsync('music-artist:' + id, () => orGone(music.artist(id)), [id])
  const d = page.data?.found ?? null
  // Songs the artist leads first, then the ones they are a guest on; within each, the
  // most played, then by title (the server's order).
  const tracks = useMemo(() => {
    if (!d) return []
    return [...d.tracks.filter((t) => t.artistId === d.artist.id), ...d.tracks.filter((t) => t.artistId !== d.artist.id)]
  }, [d])
  if (page.loading && !d)
    return (
      <Page>
        <div className="music__pad">
          <ListSkeleton />
        </div>
      </Page>
    )
  if (!d)
    return (
      <Page>
        {page.data ? <Gone what="artist" /> : <LoadError error={page.error} onRetry={() => page.reload()} title="This artist could not be opened" />}
      </Page>
    )
  return <ArtistPage key={d.artist.id} artist={d.artist} albums={d.albums} tracks={tracks} />
}

/** How many of an artist's songs are on the page before "Show all". */
const ARTIST_SONGS = 10

function ArtistPage({ artist: a, albums, tracks }: { artist: MusicArtist; albums: MusicAlbum[]; tracks: MusicTrack[] }) {
  const from: PlayedFrom = { kind: 'artist', id: a.id }
  const [all, setAll] = useState(false)
  // Their own covers: the albums', then the songs' (a guest's song has another's cover).
  const pictures = useMemo(() => picturesOf([...albums, ...tracks.filter((t) => t.artistId === a.id), ...tracks]), [albums, tracks, a.id])
  const plays = tracks.reduce((n, t) => n + t.playCount, 0)
  const near = useAsync('music-near:' + a.id, () => music.radio({ artist: a.id }), [a.id])
  // Other people's songs, one each: who to go to from here.
  const others = useMemo(() => {
    const seen = new Set<string>()
    return (near.data?.tracks ?? []).filter((t) => t.artistId !== a.id && !(t.artists ?? []).some((x) => x.id === a.id) && !seen.has(t.artistId) && seen.add(t.artistId)).slice(0, 14)
  }, [near.data, a.id])
  const long = tracks.length > ARTIST_SONGS + 5
  return (
    <Page art={a.art ?? pictures[0]}>
      <div className={'mhero mhero--artist music__pad' + (pictures.length >= WALL_LEAST ? ' mhero--wall' : '')}>
        {pictures.length >= WALL_LEAST && <ArtWall pictures={pictures} />}
        <Cover art={a.art} size={232} round kind="artist" className="mhero__art mhero__art--round" />
        <div className="mhero__text">
          <div className="mhero__kind">Artist</div>
          <h1 className="mhero__title">{a.name}</h1>
          <div className="mhero__facts">
            {plural(a.trackCount, 'song')}
            {a.albumCount > 0 && ` · ${plural(a.albumCount, 'album')}`}
            {plays > 0 && ` · ${plural(plays, 'play')}`}
          </div>
          <PlayButtons tracks={tracks} from={from}>
            <HeartButton kind="artist" id={a.id} loaded={a.favorite} size={24} />
            <PageMenu tracks={tracks} label={a.name} from={from} />
          </PlayButtons>
        </div>
      </div>
      <section className="msection music__pad">
        <div className="msection__head">
          <h2>{long && !all ? 'Top songs' : 'Songs'}</h2>
        </div>
        <TrackList tracks={tracks} header from={from} show={long && !all ? ARTIST_SONGS : undefined} />
        {long && !all && (
          <button type="button" className="btn btn--grey mshowall" onClick={() => setAll(true)}>
            Show all {tracks.length.toLocaleString()} songs
          </button>
        )}
      </section>
      {albums.length > 0 && (
        <Row title="Albums" squares>
          {albums.map((al) => (
            <AlbumTile key={al.id} album={al} sub={albumLine(al)} />
          ))}
        </Row>
      )}
      {others.length > 2 && (
        <Row title="Goes well with" squares>
          {others.map((t, i) => (
            <TrackTile key={t.id} track={t} list={others} index={i} />
          ))}
        </Row>
      )}
    </Page>
  )
}

const albumLine = (al: MusicAlbum) => [al.year || null, plural(al.trackCount, 'song')].filter(Boolean).join(' · ')

/** The page's cover with its record out, turning while the page is what plays. */
function PlayingSleeve({ art, from, children }: { art?: string; from: PlayedFrom; children: ReactNode }) {
  const { playing } = usePlayingFrom(from)
  return (
    <Sleeve art={art} playing={playing} className="mhero__art">
      {children}
    </Sleeve>
  )
}

/** /music/mix/:id: one of the runs of songs made for the profile today. */
export function MusicMixPage() {
  const { id = '' } = useParams()
  const page = useAsync('music-mix:' + id, () => orGone(music.mix(id)), [id])
  const d = page.data?.found ?? null
  if (page.loading && !d)
    return (
      <Page>
        <div className="music__pad">
          <ListSkeleton />
        </div>
      </Page>
    )
  if (!d)
    return (
      <Page>
        {page.data ? (
          <Empty icon={<IconMusicNote size={44} />} title="This mix is not made today" action={<Link className="btn btn--brand" to="/music">See today’s mixes</Link>}>
            Mixes follow what you listen to, and are made anew every day.
          </Empty>
        ) : (
          <LoadError error={page.error} onRetry={() => page.reload()} title="This mix could not be opened" />
        )}
      </Page>
    )
  return <MixPage mix={d.mix} tracks={d.tracks} />
}

function MixPage({ mix, tracks }: { mix: MusicMix; tracks: MusicTrack[] }) {
  const from: PlayedFrom = { kind: 'mix', id: mix.id }
  const total = tracks.reduce((ms, t) => ms + t.durationMs, 0)
  return (
    <Page art={mix.art[0]}>
      <div className="mpage">
        <div className="mhero music__pad">
          <MixCover mix={{ ...mix, name: '' }} className="mhero__art" />
          <div className="mhero__text">
            <div className="mhero__kind">Made for you today</div>
            <h1 className="mhero__title">{mix.name}</h1>
            <div className="mhero__facts">
              {mix.note} · {plural(tracks.length, 'song')}, {total >= 3_600_000 ? longDuration(total) : clock(total)}
            </div>
            <PlayButtons tracks={tracks} from={from}>
              <PageMenu tracks={tracks} label={mix.name} from={from} />
            </PlayButtons>
          </div>
        </div>
        <div className="mpage__main music__pad">
          <TrackList tracks={tracks} header from={from} />
        </div>
      </div>
    </Page>
  )
}

/** /music/album/:id: the album's songs in their order. */
export function MusicAlbumPage() {
  const { id = '' } = useParams()
  const page = useAsync('music-album:' + id, () => orGone(music.album(id)), [id])
  const d = page.data?.found ?? null
  if (page.loading && !d)
    return (
      <Page>
        <div className="music__pad">
          <ListSkeleton />
        </div>
      </Page>
    )
  if (!d)
    return (
      <Page>
        {page.data ? <Gone what="album" /> : <LoadError error={page.error} onRetry={() => page.reload()} title="This album could not be opened" />}
      </Page>
    )
  const al = d.album
  const total = d.tracks.reduce((ms, t) => ms + t.durationMs, 0)
  return (
    <Page art={al.art}>
      <div className="mpage">
        <div className="mhero mhero--record music__pad">
          <PlayingSleeve art={al.art} from={{ kind: 'album', id: al.id }}>
            <Cover art={al.art} size={300} kind="album" />
          </PlayingSleeve>
          <div className="mhero__text">
            <div className="mhero__kind">{d.tracks.length === 1 ? 'Single' : 'Album'}</div>
            <h1 className="mhero__title">{al.title}</h1>
            <div className="mhero__facts">
              <Link to={'/music/artist/' + al.artistId}>{al.artist}</Link>
              {al.year ? ` · ${al.year}` : ''} · {plural(d.tracks.length, 'song')}, {total >= 3_600_000 ? longDuration(total) : clock(total)}
            </div>
            {al.genres && al.genres.length > 0 && (
              <div className="mtags">
                {al.genres.slice(0, 6).map((g) => (
                  <Link key={g} className="mtag" to={genreLink(g)}>
                    {g}
                  </Link>
                ))}
              </div>
            )}
            <PlayButtons tracks={d.tracks} from={{ kind: 'album', id: al.id }}>
              <HeartButton kind="album" id={al.id} loaded={al.favorite} size={24} />
              <PageMenu tracks={d.tracks} label={al.title} from={{ kind: 'album', id: al.id }} />
            </PlayButtons>
          </div>
        </div>
        <div className="mpage__main music__pad">
          <TrackList tracks={d.tracks} numbers="track" hideAlbum hideCover hideArtist={al.artist} header from={{ kind: 'album', id: al.id }} />
        </div>
      </div>
    </Page>
  )
}

/**
 * /music/playlist/:id: a playlist's songs in its order. Rows are dragged to another
 * place; the order shown changes at once and the server is told behind it.
 */
/**
 * A song's own address (music/links.ts): what "Copy link" gives and what the address bar
 * shows while "now playing" is open. It is the music home with that song in "now
 * playing", ready to be played (a page may not start sound by itself). With something
 * else playing, the link does not take the player over: the song is put next.
 */
export function MusicSongPage() {
  // Come back to by Back or Forward: an entry of the browser's history that was left with
  // "now playing" open still holds the song's address (it was lent it, see music/links.ts),
  // and is another page's. That page is shown, and the entry has its address again. (It
  // was taken for a song's link: the page that had been there was gone from the history.)
  const own = ownAddress()
  if (own != null) return <Navigate to={own} replace />
  return <SongByItsLink />
}

function SongByItsLink() {
  const { id = '' } = useParams()
  const nav = useNavigate()
  const how = useNavigationType()
  // "Not in the library" is what the server says with a 404, and nothing else: a server
  // that was restarting, or a network that blinked as the tab was reloaded, said the same
  // here and the address was thrown away. Any other failure is waited out (the read is
  // made again when the server is back).
  const song = useAsync(
    'music-track:' + id,
    () =>
      music.track(id).then(
        (track): { track: MusicTrack | null } => ({ track }),
        (e) => {
          if (e instanceof ApiError && e.status === 404) return { track: null }
          throw e
        },
      ),
    [id],
  )
  const found = song.data?.track ?? undefined
  const missing = song.data != null && song.data.track === null
  useEffect(() => {
    if (missing) {
      toast.show('That song is not in the library')
      nav('/music', { replace: true })
      return
    }
    if (!found) return
    // The queue kept from the last visit comes back first (it is being read as the page
    // opens). A song that answered before it was put into an empty queue and saved over
    // the kept one: opening a song's link could cost the queue of the last visit.
    let left = false
    let wait: ReturnType<typeof setTimeout> | undefined
    const open = () => {
      if (left) return
      // The kept queue could not be read just now (the server answered with a failure, or
      // not at all): it is read again by itself, and the song waits for that. Put into the
      // empty queue meanwhile, the song was written down over the queue that was kept:
      // the very loss this waiting is for.
      if (!player.queueSettled()) {
        wait = setTimeout(open, 500)
        return
      }
      const state = player.get()
      const current = state.queue.tracks[state.queue.index]
      if (current?.id === found.id) return openNowPlaying()
      if (state.playing) {
        // Come back to by the browser's Back, with another song playing by now: nothing is
        // asked for. Arrived at by a link while something plays: the song is put next.
        if (how !== 'POP') {
          player.playNext([found])
          toast.show(`"${found.title}" plays next`)
        }
        nav('/music', { replace: true })
        return
      }
      player.cue(found)
      openNowPlaying()
    }
    void restorePlayer().then(open)
    return () => {
      left = true
      clearTimeout(wait)
    }
  }, [found?.id, missing]) // eslint-disable-line react-hooks/exhaustive-deps
  return <Music />
}

export function MusicPlaylistPage() {
  const { id = '' } = useParams()
  const nav = useNavigate()
  const changes = usePlaylistsVersion()
  const page = useAsync('music-playlist:' + id, () => orGone(music.playlist(id)), [id, changes])
  // The list as the person last arranged it, ahead of the server's answer.
  const [local, setLocal] = useState<PlaylistEntry[] | null>(null)
  const [renaming, setRenaming] = useState(false)
  // Changes are sent one after another, in the order they were made (two sent at once
  // could reach the server the other way round), and the page reads the list again only
  // when the last of them is done: an answer from between two changes would show the
  // first without the second for a moment.
  const chain = useRef<Promise<unknown>>(Promise.resolve())
  const waiting = useRef(0)
  // Changes the server did not take, and why: the list stays as the person arranged it,
  // with Try again (sends them again) and Undo (the server's list). A failed change
  // snapped the list back to the server's order with a 2.6 s "That change was not saved"
  // (audit 2026-12-20 WG-10).
  const [unsaved, setUnsaved] = useState<{ why: string; asks: Array<() => Promise<unknown>> } | null>(null)
  const unsavedNow = useRef(unsaved)
  unsavedNow.current = unsaved
  useEffect(() => {
    if (waiting.current === 0 && !unsavedNow.current) setLocal(null)
  }, [page.data])
  useEffect(() => {
    setLocal(null)
    setUnsaved(null)
  }, [id])
  const d = page.data?.found ?? null
  if (page.loading && !d)
    return (
      <Page>
        <div className="music__pad">
          <ListSkeleton />
        </div>
      </Page>
    )
  if (!d)
    return (
      <Page>
        {page.data ? <Gone what="playlist" /> : <LoadError error={page.error} onRetry={() => page.reload()} title="This playlist could not be opened" />}
      </Page>
    )
  const p = d.playlist
  const tracks = local ?? d.tracks
  const total = tracks.reduce((ms, t) => ms + t.durationMs, 0)
  const change = (next: PlaylistEntry[], ask: () => Promise<unknown>) => {
    setLocal(next)
    send([ask])
  }
  /** Sends changes in order after those already under way; those the server does not take are kept (see unsaved). */
  const send = (asks: Array<() => Promise<unknown>>) => {
    waiting.current++
    const failedAsks: Array<() => Promise<unknown>> = []
    let why = ''
    for (const ask of asks)
      chain.current = chain.current.then(ask).catch((e: unknown) => {
        failedAsks.push(ask)
        why = whyNotSaved(e)
      })
    chain.current = chain.current.then(() => {
      const left = [...(unsavedNow.current?.asks.filter((a) => !asks.includes(a)) ?? []), ...failedAsks]
      unsavedNow.current = left.length ? { why: why || (unsavedNow.current?.why ?? ''), asks: left } : null
      setUnsaved(unsavedNow.current)
      if (--waiting.current > 0) return
      // The lists of playlists show its count and cover; this page reads its own list.
      playlistsChanged()
    })
  }
  const undoUnsaved = () => {
    unsavedNow.current = null
    setUnsaved(null)
    setLocal(null)
    void page.reload(true)
  }
  const move = (from: number, to: number) => {
    const next = tracks.slice()
    const [moved] = next.splice(from, 1)
    next.splice(to, 0, moved)
    change(next, () =>
      music.orderPlaylist(
        p.id,
        next.map((t) => t.entryId),
      ),
    )
  }
  const remove = (index: number) => {
    const entry = tracks[index]
    change(
      tracks.filter((_, i) => i !== index),
      () => music.removeFromPlaylist(p.id, [entry.entryId]),
    )
  }
  return (
    <Page art={p.art[0]}>
      <div className="mpage">
        <div className="mhero music__pad">
          <PlaylistCover art={p.art} size={232} className="mhero__art" />
          <div className="mhero__text">
            <div className="mhero__kind">Playlist</div>
            <h1 className="mhero__title">{p.name}</h1>
            <div className="mhero__facts">
              {plural(tracks.length, 'song')}
              {total > 0 && `, ${total >= 3_600_000 ? longDuration(total) : clock(total)}`}
            </div>
            <PlayButtons tracks={tracks} from={{ kind: 'playlist', id: p.id }}>
              <PageMenu tracks={tracks} label={p.name} from={{ kind: 'playlist', id: p.id }} />
              <button className="btn btn--grey" onClick={() => setRenaming(true)}>
                Rename
              </button>
              {/* "Delete", then "Delete it for good" in its place: the second press does it, and a press elsewhere takes the question back. */}
              <ConfirmButton
                key={p.id}
                label="Delete"
                confirm="Delete it for good"
                working="Delete it for good"
                kind="grey"
                takesBack
                onConfirm={() =>
                  music
                    .deletePlaylist(p.id)
                    .then(() => {
                      playlistsChanged()
                      toast.show(`Deleted ${p.name}`)
                      nav('/music?tab=playlists', { replace: true })
                    })
                    .catch((e: unknown) => toast.show(`The playlist could not be deleted. ${whyNotSaved(e)}`, NOT_SAVED_MS))
                }
              />
            </PlayButtons>
          </div>
        </div>
        <div className="mpage__main music__pad">
          {unsaved && (
            <div className="mnotsaved" role="alert">
              <span>
                Your last change to this playlist wasn't saved. <Said text={unsaved.why} />
              </span>
              <button type="button" className="btn btn--grey" onClick={() => send(unsaved.asks)}>
                Try again
              </button>
              <button type="button" className="btn btn--ghost" onClick={undoUnsaved}>
                Undo
              </button>
            </div>
          )}
          {tracks.length ? (
            <TrackList
              tracks={tracks}
              header
              from={{ kind: 'playlist', id: p.id }}
              onMove={move}
              rowKey={(t) => (t as PlaylistEntry).entryId}
              rowMenu={(_, i) => [
                {
                  label: 'Remove from this playlist',
                  onSelect: () => remove(i),
                  danger: true,
                },
              ]}
            />
          ) : (
            <Empty
              icon={<IconPlaylist size={44} />}
              title="Nothing in this playlist yet"
              action={
                <Link to="/music?tab=songs" className="btn btn--brand">
                  Find songs to add
                </Link>
              }
            >
              The three dots on any song or album have “Add to playlist”.
            </Empty>
          )}
        </div>
      </div>
      {renaming && (
        <NameDialog
          title="Rename playlist"
          action="Save"
          initial={p.name}
          onClose={() => setRenaming(false)}
          onSubmit={async (name) => {
            await music.renamePlaylist(p.id, name)
            playlistsChanged()
          }}
        />
      )}
    </Page>
  )
}
