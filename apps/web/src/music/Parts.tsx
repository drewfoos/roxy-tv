// What the music pages and the player bar are built from: covers, the song list, the
// tiles for songs, albums, artists and playlists, and the favourite mark.
import { Fragment, useEffect, useState, useSyncExternalStore, type CSSProperties, type ReactNode } from 'react'
import { Link } from 'react-router'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { useGrowing } from '../hooks/useGrowing'
import { useAhead } from './ahead'
import { clock, music, onRowsSeen, qualityLabel, qualityMark, tick, type FavoriteKind, type MusicAlbum, type MusicArtist, type MusicPlaylist, type MusicTrack } from '../api/music'
import { session } from '../api/session'
import { IconAlbum, IconDrag, IconHeart, IconHeartOutline, IconMusicNote, IconPause, IconPerson, IconPlay, IconPlaylist } from '../components/Icons'
import { MoreButton, SongsMenu, useMenu, type MenuItem } from './Menus'
import { player, type PlayedFrom, type PlayerState } from './player'
import { useReorder } from './Reorder'
import { toast } from './toast'
import { saveOrSay } from '../app/saving'
import { useCurrentTrackId, usePlayerPart, usePlaying, usePlayingFrom } from './usePlayer'

// ---- favourites ----

// A favourite mark is shown in many places at once (a row, the bar, the queue). What the
// person just pressed is kept here and wins over what a list was loaded with, so every
// one of them changes together and at once.
//
// It wins until the server says otherwise in an answer that was asked for after the
// press was saved: then the server's word is the later one (the mark was changed on
// another device), and it is kept here in the pressed word's place, so that the places
// drawn from older lists follow it too. A pressed mark won for the rest of the visit: a
// like taken back on the phone stayed a like here whatever was read.
// saved: when the server had it (tick); null while it is being told. saving: the press is
// on its way to the server: shown as under way, never as done (app/saving.ts).
type Mark = { on: boolean; saved: number | null; saving?: boolean }
const marks = new Map<string, Mark>()
const markListeners = new Set<() => void>()
let markVersion = 0
// They are a profile's: gone when the profile is another (or nobody is signed in). Not at
// every change of the session: it also changes when the server says something new about
// the same person (an owner's flag, whether comments are on), and each such change threw
// away what had just been pressed, with every heart falling back to its list's old word.
let marksOf = session.get()?.profileId ?? null
session.subscribe(() => {
  const now = session.get()?.profileId ?? null
  if (now === marksOf) return
  marksOf = now
  if (!marks.size) return
  marks.clear()
  markVersion++
  markListeners.forEach((l) => l())
})

onRowsSeen((asked, kind, rows) => {
  if (!marks.size) return
  let changed = false
  for (const row of rows) {
    const mark = marks.get(kind + ':' + row.id)
    if (!mark || mark.saved == null || asked < mark.saved) continue // asked before the press was saved: the older word
    if (mark.on !== row.favorite) changed = true
    mark.on = row.favorite
  }
  if (!changed) return
  markVersion++
  markListeners.forEach((l) => l())
})

function subscribeMarks(l: () => void) {
  markListeners.add(l)
  return () => {
    markListeners.delete(l)
  }
}

const FAVORITE_NOUN: Record<FavoriteKind, string> = { track: 'song', album: 'album', artist: 'artist' }

/**
 * Whether something is a favourite: what was pressed here since, else what the server
 * said; and whether a press of it is still on its way to the server (then the first is
 * what was asked for, not yet what is saved). A press is put back, and said, when the
 * server does not take it; one under way is answered before another is taken.
 */
export function useFavorite(kind: FavoriteKind, id: string, loaded: boolean): [boolean, () => void, boolean] {
  useSyncExternalStore(subscribeMarks, () => markVersion)
  const key = kind + ':' + id
  const mark = marks.get(key)
  const on = mark?.on ?? loaded
  const saving = mark?.saving === true
  const toggle = () => {
    if (marks.get(key)?.saving) return
    const before = marks.get(key)
    const mine: Mark = { on: !on, saved: null, saving: true }
    marks.set(key, mine)
    markVersion++
    markListeners.forEach((l) => l())
    const change = { what: `The ${FAVORITE_NOUN[kind] ?? 'song'}`, done: mine.on ? 'added to your likes' : 'taken out of your likes' }
    void saveOrSay(change, () => music.favorite(kind, id, mine.on)).then((ok) => {
      // (Gone meanwhile with the profile it was pressed for: nothing of it is shown.)
      if (marks.get(key) !== mine) return
      if (ok) {
        mine.saved = tick()
        mine.saving = false
      } else if (before) marks.set(key, { ...before, saving: false })
      else marks.set(key, { on, saved: tick() })
      markVersion++
      markListeners.forEach((l) => l())
    })
  }
  return [on, toggle, saving]
}

export function HeartButton({ kind, id, loaded, size = 20, className = '' }: { kind: FavoriteKind; id: string; loaded: boolean; size?: number; className?: string }) {
  const [on, toggle, saving] = useFavorite(kind, id, loaded)
  // While a press is on its way the heart shows what was asked for, faded and pulsing:
  // under way, not done. What it says it is (pressed or not) is what is saved.
  const label = saving ? (on ? 'Adding to liked…' : 'Removing from liked…') : on ? 'Remove from liked' : 'Add to liked'
  return (
    <button
      type="button"
      className={'mheart' + (on ? ' mheart--on' : '') + (saving ? ' mheart--saving' : '') + (className ? ' ' + className : '')}
      onClick={(e) => {
        e.stopPropagation()
        toggle()
      }}
      aria-pressed={saving ? !on : on}
      aria-busy={saving || undefined}
      aria-label={label}
      title={label}
    >
      {on ? <IconHeart size={size} /> : <IconHeartOutline size={size} />}
    </button>
  )
}

// ---- pictures ----

/**
 * A cover: square, the picture cropped to fill it (a video still used as a cover is
 * wider than it is tall). Without a picture, or while it loads, a note (or a person, a
 * disc) on the placeholder colour.
 */
export function Cover({
  art,
  size,
  round = false,
  kind = 'track',
  className = '',
  address = music.artUrl,
}: {
  art?: string
  size: number
  round?: boolean
  kind?: 'track' | 'album' | 'artist' | 'playlist'
  className?: string
  /** Where a picture of that name is, at a width: the library's covers, unless it is another kind of picture (a suggestion's). */
  address?: (art: string | undefined, widthPx?: number) => string | null
}) {
  // At the width the cover is drawn (a tile's grows with its column; `size` stands in where nothing is laid out).
  const [box, w] = useDrawnWidth<HTMLSpanElement>(size)
  const url = w == null ? null : address(art, w)
  const [broken, setBroken] = useState(false)
  useEffect(() => setBroken(false), [url])
  const Icon = kind === 'artist' ? IconPerson : kind === 'album' ? IconAlbum : kind === 'playlist' ? IconPlaylist : IconMusicNote
  return (
    <span ref={box} className={'mcover' + (round ? ' mcover--round' : '') + (className ? ' ' + className : '')}>
      <Icon size={Math.max(16, Math.round(size * 0.4))} />
      {url && !broken && <img src={url} alt="" loading="lazy" decoding="async" draggable={false} onError={() => setBroken(true)} />}
    </span>
  )
}

/** A playlist's cover: the pictures of its first songs, four in a square when it has four. */
export function PlaylistCover({ art, size, className = '' }: { art: string[]; size: number; className?: string }) {
  if (art.length < 4) return <Cover art={art[0]} size={size} kind="playlist" className={className} />
  return <FourCovers art={art} size={size} className={className} />
}

/** Four pictures in a square, each half the width the square is drawn at. */
function FourCovers({ art, size, className }: { art: string[]; size: number; className: string }) {
  const [box, w] = useDrawnWidth<HTMLSpanElement>(size)
  return (
    <span ref={box} className={'mcover mcover--four' + (className ? ' ' + className : '')}>
      {w != null && art.slice(0, 4).map((hash, i) => <img key={i} src={music.artUrl(hash, w / 2) ?? undefined} alt="" loading="lazy" decoding="async" draggable={false} />)}
    </span>
  )
}

/** The artists a song credits, each a link to that artist's page. */
export function ArtistLinks({ track }: { track: MusicTrack }) {
  const artists = track.artists?.length ? track.artists : [{ id: track.artistId, name: track.artist }]
  return (
    <>
      {artists.map((a, i) => (
        <Fragment key={a.id}>
          {i > 0 && ', '}
          <Link to={'/music/artist/' + a.id} onClick={(e) => e.stopPropagation()}>
            {a.name}
          </Link>
        </Fragment>
      ))}
    </>
  )
}

// ---- the song list ----

/** The bars that move beside the song that is playing. */
export function Equalizer({ moving }: { moving: boolean }) {
  return (
    <span className={'meq' + (moving ? ' meq--on' : '')} aria-hidden="true">
      <i />
      <i />
      <i />
    </span>
  )
}

export interface TrackListProps {
  tracks: MusicTrack[]
  /** "index": 1, 2, 3 down the list; "track": the song's number on its album. */
  numbers?: 'index' | 'track'
  /** Leave the album column out (an album's own page). */
  hideAlbum?: boolean
  /** Leave the picture out (an album's own page: every row would show the same one). */
  hideCover?: boolean
  /** Leave out the line of artists under a title when it only repeats this name (an album's own artist). */
  hideArtist?: string
  /** Show how many times each song was played. */
  plays?: boolean
  /** The names of the columns over the list. */
  header?: boolean
  /** Rows can be dragged to another place: told where one was dropped. */
  onMove?: (from: number, to: number) => void
  /** More entries for a row's menu ("Remove from playlist"). */
  rowMenu?: (track: MusicTrack, index: number) => MenuItem[]
  /** A row's key when a song can be in the list twice (a playlist's entry id). */
  rowKey?: (track: MusicTrack, index: number) => string | number
  /** The album, artist or playlist whose own list this is: a row pressed here plays it. */
  from?: PlayedFrom
  /** Draw only the first so many; a press still plays the whole list. */
  show?: number
}

/** The day a song came into the library, as a short date ("Nov 24, 2026"); nothing for a date that cannot be read. */
export function addedDay(at: string | undefined): string {
  const d = at ? new Date(at) : null
  return d && !Number.isNaN(d.getTime()) ? d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) : ''
}

/**
 * Which row of a list is the one playing (-1: none of them). A song can be in a list
 * twice (a playlist): when the list is what plays, in its own order, it is the row the
 * queue is at; otherwise the first row of that song. One row, never two: both were marked,
 * and a press on the other one paused the music instead of going there.
 */
export function playingRow(tracks: MusicTrack[], state: PlayerState, from?: PlayedFrom): number {
  const q = state.queue
  const now = q.tracks[q.index]
  if (!now) return -1
  const own = !!from && state.from?.kind === from.kind && state.from.id === from.id
  if (own && !state.shuffle && q.tracks.length === tracks.length && tracks[q.index]?.id === now.id) return q.index
  return tracks.findIndex((t) => t.id === now.id)
}

/**
 * Songs as rows. A press on a row plays the list from that song; the names of its
 * artists and its album are links; the heart and the menu (the ⋮, or the right mouse
 * button anywhere on the row) act on that one song.
 */
export function TrackList({ tracks, numbers = 'index', hideAlbum = false, hideCover = false, hideArtist, plays = false, header = false, onMove, rowMenu, rowKey, from, show }: TrackListProps) {
  // What a list goes by, and nothing else of the player (not its volume, not its time).
  const playing = usePlaying()
  const currentRow = usePlayerPart((s) => playingRow(tracks, s, from))
  const discs = new Set(tracks.map((t) => t.disc ?? 0)).size
  // The line of column names is a row to look at, not one of the rows that move.
  const reorder = useReorder(tracks.length, onMove ?? (() => undefined), '.trow:not(.trow--head)')
  const keyOf = (t: MusicTrack, i: number) => (rowKey ? rowKey(t, i) : t.id)
  // An open menu is a row's own: it is remembered by the row (its key), not by where the
  // row stood. A list is drawn from what was kept and again when the server has answered;
  // with one row more above it, the menu of "Song b" was the menu of "Song a".
  const [menu, setMenu] = useState<{ key: string | number; at: { x: number; y: number; box?: DOMRect } } | null>(null)
  const cls = 'tlist' + (hideAlbum ? ' tlist--noalbum' : '') + (hideCover ? ' tlist--nocover' : '') + (onMove ? ' tlist--move' : '') + (reorder.dragging != null ? ' tlist--dragging' : '')
  const menuIndex = menu ? tracks.findIndex((t, i) => keyOf(t, i) === menu.key) : -1
  const menuTrack = menuIndex >= 0 ? tracks[menuIndex] : null
  // Its row is gone from the list: so is the menu.
  useEffect(() => {
    if (menu && menuIndex < 0) setMenu(null)
  }, [menu, menuIndex])
  // (A list whose rows are moved by hand is drawn whole: a row is carried past any of them.)
  const drawn = show ? tracks.slice(0, show) : tracks
  const grow = useGrowing(tracks, onMove ? 0 : drawn.length, 40)
  return (
    <div className={cls} role="list" ref={reorder.listRef}>
      {header && (
        <div className="trow trow--head" aria-hidden="true">
          {onMove && <span />}
          <span className="trow__n">#</span>
          {!hideCover && <span />}
          <span>Title</span>
          {!hideAlbum && <span className="trow__album">Album</span>}
          {!hideAlbum && <span className="trow__year">Year</span>}
          {!hideAlbum && <span className="trow__added">Added</span>}
          <span className="trow__plays">Plays</span>
          <span className="trow__mark" />
          <span />
          <span className="trow__time">Time</span>
          <span />
        </div>
      )}
      {(onMove ? drawn : drawn.slice(0, grow.shown)).map((t, i) => {
        const current = i === currentRow
        const newDisc = numbers === 'track' && discs > 1 && (i === 0 || (tracks[i - 1].disc ?? 0) !== (t.disc ?? 0))
        const open = menuIndex === i
        return (
          <Fragment key={keyOf(t, i)}>
            {newDisc && <div className="tlist__disc">Disc {t.disc || 1}</div>}
            <div
              role="listitem"
              className={'trow' + (current ? ' trow--current' : '') + (open ? ' trow--open' : '') + reorder.rowClass(i)}
              aria-current={current ? 'true' : undefined}
              onClick={() => (current ? player.toggle() : player.playTracks(tracks, i, { shuffle: false, from }))}
              onContextMenu={(e) => {
                e.preventDefault()
                setMenu({ key: keyOf(t, i), at: { x: e.clientX, y: e.clientY } })
              }}
            >
              {onMove && (
                <button type="button" className="trow__grip" data-reorder-handle aria-label={'Move ' + t.title} title="Drag to move" {...reorder.handle(i)}>
                  <IconDrag size={18} />
                </button>
              )}
              {/* The row's own press, as something the keyboard reaches: a press here is the row's (it rises to it). */}
              <button type="button" className="trow__n" aria-label={(current && playing ? 'Pause ' : 'Play ') + t.title}>
                {current ? <Equalizer moving={playing} /> : <span className="trow__num">{numbers === 'track' ? t.track || i + 1 : i + 1}</span>}
                <span className="trow__play">{current && playing ? <IconPause size={20} /> : <IconPlay size={20} />}</span>
              </button>
              {!hideCover && <Cover art={t.art} size={40} />}
              <span className="trow__main">
                <span className="trow__title">{t.title}</span>
                {!(hideArtist && t.artist === hideArtist) && (
                  <span className="trow__artist">
                    <ArtistLinks track={t} />
                  </span>
                )}
              </span>
              {!hideAlbum && (
                <span className="trow__album">
                  {t.albumId && t.album ? (
                    <Link to={'/music/album/' + t.albumId} onClick={(e) => e.stopPropagation()}>
                      {t.album}
                    </Link>
                  ) : null}
                </span>
              )}
              {!hideAlbum && <span className="trow__year">{t.year || ''}</span>}
              {!hideAlbum && <span className="trow__added">{addedDay(t.addedAt)}</span>}
              <span className="trow__plays">{t.playCount > 0 ? t.playCount : ''}</span>
              <span className="trow__mark" title={qualityLabel(t)}>
                {plays && t.playCount > 0 ? (
                  <>
                    {/* Where a wide window has a column for the plays, the mark is the mark again (music.css). */}
                    <span className="trow__markplays">{`${t.playCount} ${t.playCount === 1 ? 'play' : 'plays'}`}</span>
                    <span className="trow__markq">{qualityMark(t)}</span>
                  </>
                ) : (
                  qualityMark(t)
                )}
              </span>
              <HeartButton kind="track" id={t.id} loaded={t.favorite} size={18} className="trow__heart" />
              <span className="trow__time">{clock(t.durationMs)}</span>
              <span className="trow__menu" onClick={(e) => e.stopPropagation()}>
                <MoreButton
                  label={'More for ' + t.title}
                  open={open}
                  onClick={(e) => {
                    const box = e.currentTarget.getBoundingClientRect()
                    setMenu(open ? null : { key: keyOf(t, i), at: { x: box.right, y: box.bottom, box } })
                  }}
                />
              </span>
            </div>
          </Fragment>
        )
      })}
      {grow.rest}
      {menu && menuTrack && <SongsMenu at={menu.at} onClose={() => setMenu(null)} tracks={async () => [menuTrack]} single={menuTrack} extra={rowMenu?.(menuTrack, menuIndex)} />}
    </div>
  )
}

// ---- tiles ----

/** A cover as the light under its tile (the stylesheet draws it under the pointer only, so it is fetched only there). */
const lightOf = (art: string | undefined): CSSProperties | undefined => {
  const url = music.artUrl(art, 160)
  return url ? ({ '--art': `url("${url}")` } as CSSProperties) : undefined
}

/** A song as a square tile: a press plays `list` from it. `badge`: a mark over its picture's corner. */
export function TrackTile({ track, list, index, badge, className = '' }: { track: MusicTrack; list: MusicTrack[]; index: number; badge?: ReactNode; className?: string }) {
  const currentId = useCurrentTrackId()
  const playing = usePlaying()
  const current = currentId === track.id
  const menu = useMenu()
  return (
    <div className={'mtile' + (current ? ' mtile--current' : '') + (menu.at ? ' mtile--open' : '') + (className ? ' ' + className : '')} onContextMenu={menu.context}>
      <div className="mtile__art" style={lightOf(track.art)}>
        <button type="button" className="mtile__hit" onClick={() => (current ? player.toggle() : player.playTracks(list, index, { shuffle: false }))} aria-label={(current && playing ? 'Pause ' : 'Play ') + track.title}>
          <Cover art={track.art} size={240} />
        </button>
        <span className="mtile__play" aria-hidden="true">
          {current && playing ? <IconPause size={26} /> : <IconPlay size={26} />}
        </span>
        <MoreButton label={'More for ' + track.title} open={!!menu.at} onClick={menu.toggle} className="mtile__more" />
        {badge}
      </div>
      <div className="mtile__name" title={track.title}>
        {track.title}
      </div>
      <div className="mtile__sub">
        <ArtistLinks track={track} />
      </div>
      {menu.at && <SongsMenu at={menu.at} onClose={menu.close} tracks={async () => [track]} single={track} />}
    </div>
  )
}

/** Plays what a tile stands for, fetched when its button is pressed. */
function useTilePlay(load: () => Promise<MusicTrack[]>, from: PlayedFrom) {
  const [busy, setBusy] = useState(false)
  const play = async () => {
    if (busy) return
    setBusy(true)
    try {
      const tracks = await load()
      if (tracks.length) player.playTracks(tracks, 0, { shuffle: false, from })
    } catch {
      toast.show('That could not be read from the server')
    } finally {
      setBusy(false)
    }
  }
  return { busy, play }
}

/**
 * A tile that opens a page, with a button on its picture that plays it and a menu. While
 * what it stands for is what was started (music/player.ts, PlayedFrom) the tile says so
 * as a song's tile does: its button stays in view, pauses and goes on, its name is in
 * the brand colour. (It only said so for songs: an album playing looked like any other
 * album, and its button started it again from the top.)
 */
export function PageTile({ to, name, sub, cover, load, round = false, label, from, art }: { /** The cover whose light is under it. */ art?: string; to: string; name: string; sub: ReactNode; cover: ReactNode; load: () => Promise<MusicTrack[]>; round?: boolean; label: string; from: PlayedFrom }) {
  const { busy, play } = useTilePlay(load, from)
  const { current, playing } = usePlayingFrom(from)
  const menu = useMenu()
  const ahead = useAhead(from)
  return (
    <div {...ahead} className={'mtile' + (round ? ' mtile--artist' : '') + (current ? ' mtile--current' : '') + (menu.at ? ' mtile--open' : '')} onContextMenu={menu.context}>
      <div className="mtile__art" style={lightOf(art)}>
        <Link to={to} className="mtile__hit" aria-label={name}>
          {cover}
        </Link>
        <button type="button" className="mtile__play mtile__play--button" onClick={() => (current ? player.toggle() : void play())} aria-label={(playing ? 'Pause ' : 'Play ') + label} aria-busy={busy}>
          {playing ? <IconPause size={26} /> : <IconPlay size={26} />}
        </button>
        <MoreButton label={'More for ' + label} open={!!menu.at} onClick={menu.toggle} className="mtile__more" />
      </div>
      <Link to={to} className="mtile__name" title={name}>
        {name}
      </Link>
      <div className="mtile__sub">{sub}</div>
      {menu.at && <SongsMenu at={menu.at} onClose={menu.close} tracks={load} play from={from} />}
    </div>
  )
}

export const albumTracks = (id: string) => () => music.album(id).then((r) => r.tracks)
export const artistTracks = (id: string) => () => music.artist(id).then((r) => r.tracks)
export const playlistTracks = (id: string) => () => music.playlist(id).then((r) => r.tracks)

export function AlbumTile({ album, sub }: { album: MusicAlbum; sub?: ReactNode }) {
  return (
    <PageTile
      to={'/music/album/' + album.id}
      name={album.title}
      label={album.title}
      art={album.art}
      cover={<Cover art={album.art} size={240} kind="album" />}
      load={albumTracks(album.id)}
      from={{ kind: 'album', id: album.id }}
      sub={sub ?? <Link to={'/music/artist/' + album.artistId}>{album.artist}</Link>}
    />
  )
}

export function ArtistTile({ artist }: { artist: MusicArtist }) {
  return (
    <PageTile
      round
      to={'/music/artist/' + artist.id}
      name={artist.name}
      label={artist.name}
      art={artist.art}
      cover={<Cover art={artist.art} size={240} round kind="artist" />}
      load={artistTracks(artist.id)}
      from={{ kind: 'artist', id: artist.id }}
      sub={`${artist.trackCount} ${artist.trackCount === 1 ? 'song' : 'songs'}`}
    />
  )
}

export function PlaylistTile({ playlist }: { playlist: MusicPlaylist }) {
  return (
    <PageTile
      to={'/music/playlist/' + playlist.id}
      name={playlist.name}
      label={playlist.name}
      art={playlist.art[0]}
      cover={<PlaylistCover art={playlist.art} size={240} />}
      load={playlistTracks(playlist.id)}
      from={{ kind: 'playlist', id: playlist.id }}
      sub={`${playlist.trackCount} ${playlist.trackCount === 1 ? 'song' : 'songs'}`}
    />
  )
}

/**
 * A page (or a panel) with nothing in it yet: what would be here, drawn large and quietly
 * alive, what to do about it in a line, and the button that does it where there is one.
 */
export function Empty({ icon, title, children, action, small = false }: { icon: ReactNode; title: string; children?: ReactNode; action?: ReactNode; small?: boolean }) {
  return (
    <div className={'mempty' + (small ? ' mempty--small' : '')}>
      <div className="mempty__art" aria-hidden="true">
        <span className="mempty__ring" />
        <span className="mempty__ring" />
        <span className="mempty__ring" />
        <span className="mempty__icon">{icon}</span>
      </div>
      <b className="mempty__title">{title}</b>
      {children && <p className="mempty__text">{children}</p>}
      {action && <div className="mempty__action">{action}</div>}
    </div>
  )
}

/** Tiles the shape of the ones to come, while a page loads. */
export function TileSkeleton({ count = 12, round = false }: { count?: number; round?: boolean }) {
  return (
    <div className="mgrid" aria-hidden="true">
      {Array.from({ length: count }).map((_, i) => (
        <div key={i} className="mtile">
          <div className="bone" style={{ aspectRatio: '1 / 1', borderRadius: round ? '50%' : 6 }} />
          <div className="bone bone--line" style={{ width: '70%', marginTop: 12 }} />
        </div>
      ))}
    </div>
  )
}

/** Rows the shape of songs, while a list loads. */
export function ListSkeleton({ count = 10 }: { count?: number }) {
  return (
    <div className="tlist" aria-hidden="true">
      {Array.from({ length: count }).map((_, i) => (
        <div key={i} className="trow trow--bone">
          <span className="trow__n" />
          <span className="bone" style={{ width: 40, height: 40 }} />
          <span className="trow__main">
            <span className="bone bone--line" style={{ width: `${40 + ((i * 17) % 35)}%` }} />
          </span>
        </div>
      ))}
    </div>
  )
}
