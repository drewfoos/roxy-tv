// What the pages of music Discover are built from: the tile of a suggested song with
// its Get and its states, the tiles of a suggested album and artist, their menu, and a
// list of songs for an artist's and an album's page. A suggestion is not a row of the
// library (no heart, nothing to play) until it arrives: then it is drawn as the
// library's own song.
import { Fragment, useState, type MouseEvent as ReactMouseEvent, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router'
import { clock } from '../api/music'
import { discover, discoverLink, underWay, type DiscoverCard, type DiscoverGet } from '../api/musicDiscover'
import { IconAdd, IconAlert, IconCheck, IconClock, IconPause, IconPlay } from '../components/Icons'
import { failedWords, gets, useGet } from './gets'
import { hides } from './hidden'
import { FloatingMenu, MenuItems, MoreButton, SongsMenu, useMenu, type MenuAt, type MenuItem } from './Menus'
import { Cover, HeartButton, TrackTile } from './Parts'
import { player } from './player'
import { useCurrentTrackId, usePlaying } from './usePlayer'

/** A suggestion's picture: the server's own copy of what the source named. */
export function DiscoverCover({ art, size, round = false, kind = 'track', className = '' }: { art?: string; size: number; round?: boolean; kind?: 'track' | 'album' | 'artist'; className?: string }) {
  return <Cover art={art} size={size} round={round} kind={kind} className={className} address={discover.artUrl} />
}

/** When the source tries again, as a time of day (with the day when it is not today). */
export function retryWhen(at: string | undefined, now = new Date()): string {
  const d = at ? new Date(at) : null
  if (!d || Number.isNaN(d.getTime())) return ''
  const time = d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })
  return d.toDateString() === now.toDateString() ? time : `${d.toLocaleDateString(undefined, { weekday: 'short' })} ${time}`
}

/** How a get stands, in a few words (what its mark says to who cannot see it). */
export function getWords(get: DiscoverGet): string {
  switch (get.state) {
    case 'queued':
      return 'Waiting to be fetched'
    case 'fetching':
      return get.progress ? `Being fetched: ${Math.round(get.progress * 100)}%` : 'Being fetched'
    case 'later': {
      const when = retryWhen(get.retryAt)
      return when ? `Held back: tried again at ${when}` : 'Held back: tried again later'
    }
    case 'failed':
      return failedWords(get) || 'It could not be fetched'
    default:
      return 'In your library'
  }
}

/** The artists of a card, each a link to their page at the source where it has one. */
export function CardArtists({ card }: { card: DiscoverCard }) {
  const artists = card.artists ?? []
  return (
    <>
      {artists.map((a, i) => (
        <Fragment key={i}>
          {i > 0 && ', '}
          {a.ref ? (
            <Link to={discoverLink('artist', a.ref)} onClick={(e) => e.stopPropagation()}>
              {a.name}
            </Link>
          ) : (
            a.name
          )}
        </Fragment>
      ))}
    </>
  )
}

/** Where a press opens a menu: at the pointer, or under what was pressed when the keyboard pressed it. */
function menuAt(e: ReactMouseEvent): MenuAt {
  if (e.clientX || e.clientY) return { x: e.clientX, y: e.clientY }
  const box = (e.currentTarget as HTMLElement).getBoundingClientRect()
  return { x: box.left + box.width / 2, y: box.top + box.height / 2 }
}

/** The mark "in your library" over a picture's corner. */
const HasMark = () => (
  <span className="mdisc__has" role="img" aria-label="In your library" title="In your library">
    <IconCheck size={16} />
  </span>
)

/**
 * The menu of a suggested song: get it (or stop getting it, or try again), go to its
 * artist and album at the source, more like it, not interested.
 */
export function SongCardMenu({ card, get, canGet, at, onClose }: { card: DiscoverCard; get: DiscoverGet | undefined; canGet: boolean; at: MenuAt; onClose: () => void }) {
  const nav = useNavigate()
  const items: MenuItem[] = []
  if (get && underWay(get.state)) items.push({ label: get.state === 'later' ? 'Stop waiting for it' : 'Stop getting it', onSelect: () => void gets.giveUp(get) })
  else if (canGet) items.push({ label: get?.state === 'failed' ? 'Try again' : 'Get', onSelect: () => void gets.ask(card) })
  if (get?.state === 'failed') items.push({ label: 'Dismiss', onSelect: () => void gets.giveUp(get) })
  const artist = card.artists?.find((a) => a.ref)
  const album = card.album?.ref
  const places: MenuItem[] = []
  if (artist?.ref) places.push({ label: 'Go to artist', onSelect: () => nav(discoverLink('artist', artist.ref!)) })
  if (album) places.push({ label: 'Go to album', onSelect: () => nav(discoverLink('album', album)) })
  places.push({ label: 'More like this', onSelect: () => nav(discoverLink('like', card.ref)) })
  if (items.length) items.push('divider')
  items.push(...places, 'divider', { label: 'Not interested', onSelect: () => void hides.hide(card) })
  return (
    <FloatingMenu at={at} onClose={onClose}>
      <MenuItems items={items} onClose={onClose} />
    </FloatingMenu>
  )
}

/** The state of a card's get as the mark over its picture: a clock while it waits, a ring while it is fetched. */
function GetMark({ get }: { get: DiscoverGet }) {
  const words = getWords(get)
  if (get.state === 'fetching')
    return (
      <span className="mdisc__state mdisc__state--ring" role="img" aria-label={words} title={words}>
        <span className="spinner spinner--small spinner--inherit" />
      </span>
    )
  return (
    <span className={'mdisc__state' + (get.state === 'later' ? ' mdisc__state--later' : '')} role="img" aria-label={words} title={words}>
      <IconClock size={22} />
    </span>
  )
}

/** The round Get on a card: asks for the song, and is busy until the server has said so. */
function GetButton({ card, again = false, className = 'mdisc__get' }: { card: DiscoverCard; again?: boolean; className?: string }) {
  const [busy, setBusy] = useState(false)
  const label = (again ? 'Try again: ' : 'Get ') + card.title
  return (
    <button
      type="button"
      className={className}
      aria-label={label}
      title={again ? 'Try again' : 'Get'}
      aria-busy={busy}
      disabled={busy}
      onClick={async (e) => {
        e.stopPropagation()
        setBusy(true)
        try {
          await gets.ask(card)
        } finally {
          setBusy(false)
        }
      }}
    >
      <IconAdd size={24} />
    </button>
  )
}

/**
 * A suggested song as a square tile. Its picture opens its menu; the plus gets it. Then
 * it shows a clock while the source has it waiting, a ring while it is fetched, and once
 * it arrived it is the library's own tile (with the mark "in your library"), which plays.
 */
export function DiscoverSongTile({ card, canGet }: { card: DiscoverCard; canGet: boolean }) {
  const get = useGet(card)
  const menu = useMenu()
  const [at, setAt] = useState<MenuAt | null>(null)
  const open = at ?? menu.at
  const close = () => {
    setAt(null)
    menu.close()
  }
  const track = get?.track ?? card.track
  if (track && (!get || get.state === 'done' || get.state === 'found')) return <TrackTile track={track} list={[track]} index={0} badge={<HasMark />} />
  const failed = get?.state === 'failed'
  const waits = !!get && underWay(get.state)
  return (
    <div className={'mtile mdisc' + (open ? ' mtile--open' : '') + (get ? ' mdisc--' + get.state : '')} onContextMenu={menu.context} data-ref={card.ref}>
      <div className="mtile__art">
        <button type="button" className="mtile__hit" onClick={(e) => (open ? close() : setAt(menuAt(e)))} aria-label={'More for ' + card.title} aria-haspopup="menu" aria-expanded={!!open}>
          <DiscoverCover art={card.art} size={240} />
        </button>
        {waits && get ? <GetMark get={get} /> : canGet ? <GetButton card={card} again={failed} /> : null}
        {failed && get && (
          <span className="mdisc__failed" role="img" aria-label={getWords(get)} title={getWords(get)}>
            <IconAlert size={18} />
          </span>
        )}
        <MoreButton label={'More for ' + card.title} open={!!menu.at} onClick={menu.toggle} className="mtile__more" />
      </div>
      <div className="mtile__name" title={card.title}>
        {card.title}
      </div>
      <div className="mtile__sub">
        <CardArtists card={card} />
      </div>
      <SongWhy card={card} get={get} />
      {open && <SongCardMenu card={card} get={get} canGet={canGet} at={open} onClose={close} />}
    </div>
  )
}

/** The quiet line under a song: why it is suggested, or how its get stands. */
function SongWhy({ card, get }: { card: DiscoverCard; get: DiscoverGet | undefined }) {
  if (get?.state === 'failed') return <div className="mdisc__why mdisc__why--failed">{getWords(get)}</div>
  if (get && underWay(get.state)) return <div className="mdisc__why mdisc__why--on">{getWords(get)}</div>
  return card.why ? <div className="mdisc__why">{card.why}</div> : null
}

/** A small menu for a card that only leads somewhere: where to, and not interested. */
function PlaceMenu({ card, at, onClose, extra = [] }: { card: DiscoverCard; at: MenuAt; onClose: () => void; extra?: MenuItem[] }) {
  const items: MenuItem[] = [...extra]
  if (items.length) items.push('divider')
  items.push({ label: 'Not interested', onSelect: () => void hides.hide(card) })
  return (
    <FloatingMenu at={at} onClose={onClose}>
      <MenuItems items={items} onClose={onClose} />
    </FloatingMenu>
  )
}

const releaseWord = (card: DiscoverCard) => (card.release === 'single' ? 'Single' : card.release === 'ep' ? 'EP' : 'Album')

/** A suggested album (or single, or EP): opens its page, where each song has its own Get. */
export function DiscoverAlbumTile({ card }: { card: DiscoverCard }) {
  const menu = useMenu()
  const nav = useNavigate()
  const to = discoverLink('album', card.ref)
  const artist = card.artists?.find((a) => a.ref)
  const facts = [releaseWord(card), card.year || ''].filter(Boolean).join(' · ')
  return (
    <div className={'mtile mdisc' + (menu.at ? ' mtile--open' : '')} onContextMenu={menu.context} data-ref={card.ref}>
      <div className="mtile__art">
        <Link to={to} className="mtile__hit" aria-label={card.title}>
          <DiscoverCover art={card.art} size={240} kind="album" />
        </Link>
        {card.inLibrary && <HasMark />}
        <MoreButton label={'More for ' + card.title} open={!!menu.at} onClick={menu.toggle} className="mtile__more" />
      </div>
      <Link to={to} className="mtile__name" title={card.title}>
        {card.title}
      </Link>
      <div className="mtile__sub">
        <CardArtists card={card} />
      </div>
      <div className="mdisc__why">{card.why || facts}</div>
      {menu.at && (
        <PlaceMenu
          card={card}
          at={menu.at}
          onClose={menu.close}
          extra={[{ label: 'Go to album', onSelect: () => nav(to) }, ...(artist?.ref ? [{ label: 'Go to artist', onSelect: () => nav(discoverLink('artist', artist.ref!)) }] : [])]}
        />
      )}
    </div>
  )
}

/** A suggested artist: opens their page at the source. */
export function DiscoverArtistTile({ card }: { card: DiscoverCard }) {
  const menu = useMenu()
  const nav = useNavigate()
  const to = discoverLink('artist', card.ref)
  return (
    <div className={'mtile mtile--artist mdisc' + (menu.at ? ' mtile--open' : '')} onContextMenu={menu.context} data-ref={card.ref}>
      <div className="mtile__art">
        <Link to={to} className="mtile__hit" aria-label={card.title}>
          <DiscoverCover art={card.art} size={240} round kind="artist" />
        </Link>
        {card.inLibrary && <HasMark />}
        <MoreButton label={'More for ' + card.title} open={!!menu.at} onClick={menu.toggle} className="mtile__more" />
      </div>
      <Link to={to} className="mtile__name" title={card.title}>
        {card.title}
      </Link>
      <div className="mtile__sub">{card.inLibrary ? 'In your library' : card.why || 'Artist'}</div>
      {menu.at && <PlaceMenu card={card} at={menu.at} onClose={menu.close} extra={[{ label: 'Go to artist', onSelect: () => nav(to) }]} />}
    </div>
  )
}

/** The tile of a card, whatever it is of. */
export function DiscoverTile({ card, canGet }: { card: DiscoverCard; canGet: boolean }) {
  if (card.kind === 'album') return <DiscoverAlbumTile card={card} />
  if (card.kind === 'artist') return <DiscoverArtistTile card={card} />
  return <DiscoverSongTile card={card} canGet={canGet} />
}

// ---- songs as rows (an artist's top songs, an album's songs) ----

/**
 * One song of a page at the source, as a row. A song the library has (or that arrived)
 * is the library's: a press plays it, and it has its heart and its own menu. Any other
 * has a Get of its own, and its states in its place.
 */
function SongRow({ card, canGet, n }: { card: DiscoverCard; canGet: boolean; n: ReactNode }) {
  const get = useGet(card)
  const menu = useMenu()
  const currentId = useCurrentTrackId()
  const playing = usePlaying()
  const track = get?.track ?? card.track
  const has = !!track && (!get || get.state === 'done' || get.state === 'found')
  const time = track ? clock(track.durationMs) : card.seconds ? clock(card.seconds * 1000) : ''
  if (has && track) {
    const current = currentId === track.id
    return (
      <div
        role="listitem"
        className={'mdrow mdrow--has' + (current ? ' mdrow--current' : '') + (menu.at ? ' mdrow--open' : '')}
        onClick={() => (current ? player.toggle() : player.playTracks([track], 0, { shuffle: false }))}
        onContextMenu={menu.context}
      >
        <button type="button" className="mdrow__n" aria-label={(current && playing ? 'Pause ' : 'Play ') + track.title}>
          <span className="mdrow__num">{n}</span>
          <span className="mdrow__play">{current && playing ? <IconPause size={20} /> : <IconPlay size={20} />}</span>
        </button>
        <Cover art={track.art} size={40} />
        <span className="mdrow__main">
          <span className="mdrow__title">{track.title}</span>
          <span className="mdrow__artist">{track.artist}</span>
        </span>
        <span className="mdrow__state mdrow__state--has">
          <IconCheck size={16} /> In your library
        </span>
        <HeartButton kind="track" id={track.id} loaded={track.favorite} size={18} />
        <span className="mdrow__time">{time}</span>
        <span onClick={(e) => e.stopPropagation()}>
          <MoreButton label={'More for ' + track.title} open={!!menu.at} onClick={menu.toggle} />
        </span>
        {menu.at && <SongsMenu at={menu.at} onClose={menu.close} tracks={async () => [track]} single={track} />}
      </div>
    )
  }
  const waits = !!get && underWay(get.state)
  const failed = get?.state === 'failed'
  return (
    <div role="listitem" className={'mdrow' + (menu.at ? ' mdrow--open' : '') + (get ? ' mdrow--' + get.state : '')} onContextMenu={menu.context} data-ref={card.ref}>
      <span className="mdrow__n">
        <span className="mdrow__num mdrow__num--stays">{n}</span>
      </span>
      <DiscoverCover art={card.art} size={40} />
      <span className="mdrow__main">
        <span className="mdrow__title">{card.title}</span>
        <span className="mdrow__artist">
          <CardArtists card={card} />
        </span>
      </span>
      <span className={'mdrow__state' + (failed ? ' mdrow__state--failed' : '')}>
        {waits && get ? (
          <>
            {get.state === 'fetching' ? <span className="spinner spinner--small spinner--inherit" /> : <IconClock size={18} />} {getWords(get)}
          </>
        ) : failed && get ? (
          getWords(get)
        ) : null}
      </span>
      {!waits && canGet ? (
        <RowGet card={card} again={failed} />
      ) : (
        <span />
      )}
      <span className="mdrow__time">{time}</span>
      <MoreButton label={'More for ' + card.title} open={!!menu.at} onClick={menu.toggle} />
      {menu.at && <SongCardMenu card={card} get={get} canGet={canGet} at={menu.at} onClose={menu.close} />}
    </div>
  )
}

/** A row's Get, as a word. */
function RowGet({ card, again }: { card: DiscoverCard; again: boolean }) {
  const [busy, setBusy] = useState(false)
  return (
    <button
      type="button"
      className="mdrow__get"
      aria-label={(again ? 'Try again: ' : 'Get ') + card.title}
      aria-busy={busy}
      disabled={busy}
      onClick={async () => {
        setBusy(true)
        try {
          await gets.ask(card)
        } finally {
          setBusy(false)
        }
      }}
    >
      <IconAdd size={18} /> {again ? 'Try again' : 'Get'}
    </button>
  )
}

/** Songs of a page at the source, as rows. `numbers`: 1, 2, 3 down the list. */
export function DiscoverSongList({ cards, canGet }: { cards: DiscoverCard[]; canGet: boolean }) {
  return (
    <div className="mdlist" role="list">
      {cards.map((c, i) => (
        <SongRow key={c.ref + ':' + i} card={c} canGet={canGet} n={i + 1} />
      ))}
    </div>
  )
}
