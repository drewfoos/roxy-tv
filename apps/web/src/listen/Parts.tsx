// The pieces the podcast and audiobook pages are made of: a cover, the round play button
// with how far it is around it, an episode's row, the tiles, and a podcast's notes.
import { memo, useState, type HTMLAttributes, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router'
import { listen, type FoundBook, type FoundShow, type ListenBlock, type ListenItem, type ListenShow } from '../api/listen'
import { Art } from '../components/Cards'
import { errorText } from '../components/Form'
import { IconAdd, IconCheck, IconDrag, IconPause, IconPlay, IconPlaylistAdd } from '../components/Icons'
import { FloatingMenu, MenuItems, MoreButton, useMenu, type MenuItem } from '../music/Menus'
import { toast } from '../music/toast'
import { download, follow, markPlayed } from './actions'
import { addNext, removeNext, useNext } from './next'
import { listenChanges, listenPlayer } from './player'
import { begun, byOf, clock, dayOf, howLong, itemPath, lasts, numberOf, shareOf, showPath } from './text'
import { useIsOn, usePlaceOn } from './useListen'

/** A cover, asked for at the width it is drawn; its name on a colour of its own without one. */
export function ListenCover({ image, title, hint, className = '' }: { image?: string; title: string; hint: number; className?: string }) {
  return (
    <span className={'lcover' + (className ? ' ' + className : '')}>
      <Art title={title} hint={hint} pick={(px) => listen.artUrl(image, px)} />
    </span>
  )
}

/** Play or pause one item, with how much of it was heard as a ring around the button. */
export function PlayRing({ item, size = 40, className = '' }: { item: ListenItem; size?: number; className?: string }) {
  const on = useIsOn(item.id)
  const at = usePlaceOn(item.id)
  const share = at == null ? (item.place?.finished ? 0 : shareOf(item)) : shareOf(item, at)
  const sounds = on === 'playing' || on === 'waiting'
  const r = 18
  const round = 2 * Math.PI * r
  return (
    <button
      type="button"
      className={'lring' + (on !== 'no' ? ' lring--on' : '') + (className ? ' ' + className : '')}
      style={{ width: size, height: size }}
      aria-label={(sounds ? 'Pause ' : 'Play ') + item.title}
      aria-busy={on === 'opening' || on === 'waiting' || undefined}
      onClick={(e) => {
        e.preventDefault()
        e.stopPropagation()
        if (sounds) listenPlayer.pause()
        else listenPlayer.play(item.id)
      }}
    >
      <svg className="lring__line" viewBox="0 0 40 40" aria-hidden="true">
        <circle cx="20" cy="20" r={r} />
        {share > 0 && <circle className="lring__done" cx="20" cy="20" r={r} strokeDasharray={`${(round * share).toFixed(1)} ${round.toFixed(1)}`} />}
      </svg>
      {sounds ? <IconPause size={size * 0.5} /> : <IconPlay size={size * 0.5} />}
    </button>
  )
}

/** What can be done with an item, as a menu's entries. `here`: on its own page (or its show's), which needs no link to itself. */
export function useItemMenu(item: ListenItem, { ofShow = false }: { ofShow?: boolean } = {}): MenuItem[] {
  const nav = useNavigate()
  const next = useNext()
  const lined = next?.some((x) => x.id === item.id) ?? false
  const played = !!item.place?.finished
  const entries: MenuItem[] = [{ label: 'Play next', onSelect: () => void addNext(item, true) }]
  entries.push(lined ? { label: 'Take out of Up next', onSelect: () => void removeNext(item) } : { label: 'Add to Up next', onSelect: () => void addNext(item) })
  entries.push('divider')
  entries.push({ label: played ? 'Mark as not played' : 'Mark as played', onSelect: () => void markPlayed(item, !played) })
  if (begun(item)) entries.push({ label: 'Start over', onSelect: () => listenPlayer.play(item.id, 0) })
  if (item.kind === 'episode') entries.push({ label: 'Download', onSelect: () => void download(item.id) })
  if (item.showId && !ofShow) entries.push('divider', { label: 'Go to the podcast', onSelect: () => void nav(showPath(item.showId!)) })
  return entries
}

/** One episode (or book) on a line. */
export const ItemRow = memo(function ItemRow({ item, ofShow = false, handle, carried = '', act }: { item: ListenItem; /** On its show's own page: without the cover and the show's name. */ ofShow?: boolean; /** What carries it, in a list that is put in order by hand. */ handle?: HTMLAttributes<HTMLElement>; /** ... and how it looks while one is (Reorder's rowClass). */ carried?: string; /** In place of "add to Up next". */ act?: ReactNode }) {
  const menu = useMenu()
  const on = useIsOn(item.id)
  const at = usePlaceOn(item.id)
  const played = !!item.place?.finished && on === 'no'
  const by = ofShow ? '' : byOf(item)
  const number = numberOf(item)
  const facts = [dayOf(item.publishedAt), howLong(item, at ?? undefined)].filter(Boolean).join(' · ')
  return (
    <div className={'lep' + (on !== 'no' ? ' lep--on' : '') + (played ? ' lep--played' : '') + (ofShow ? ' lep--plain' : '') + (handle ? ' lep--carried' : '') + carried + (menu.at ? ' lep--open' : '')} onContextMenu={menu.context}>
      {handle && (
        <button type="button" className="lep__handle" aria-label={`Move ${item.title}`} title="Drag to put in order" {...handle}>
          <IconDrag size={20} />
        </button>
      )}
      {!ofShow && (
        <Link to={itemPath(item.id)} className="lep__cover" tabIndex={-1} aria-hidden="true" draggable={false}>
          <ListenCover image={item.image} title={byOf(item) || item.title} hint={60} />
        </Link>
      )}
      <div className="lep__words">
        <Link to={itemPath(item.id)} className="lep__title" draggable={false}>
          {item.title}
        </Link>
        <span className="lep__facts">
          {played && <IconCheck size={14} />}
          {by && <span className="lep__of">{by}</span>}
          {by && (number || facts) && <span className={facts ? '' : 'lep__no'}>·</span>}
          {number && <span className={by ? 'lep__no' : ''}>{number}</span>}
          {number && facts && <span className={by ? 'lep__no' : ''}>·</span>}
          {facts && <span>{facts}</span>}
        </span>
      </div>
      {act ?? <LineUp item={item} />}
      <PlayRing item={item} />
      <MoreButton label={`More for ${item.title}`} onClick={menu.toggle} open={!!menu.at} className="lep__more" />
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close}>
          <ItemMenu item={item} ofShow={ofShow} onClose={menu.close} />
        </FloatingMenu>
      )}
    </div>
  )
})

export function ItemMenu({ item, ofShow, onClose }: { item: ListenItem; ofShow?: boolean; onClose: () => void }) {
  return <MenuItems items={useItemMenu(item, { ofShow })} onClose={onClose} />
}

/** In line, or not: one press either way. */
function LineUp({ item }: { item: ListenItem }) {
  const lined = useNext()?.some((x) => x.id === item.id) ?? false
  return (
    <button type="button" className={'micon lep__next' + (lined ? ' micon--on' : '')} aria-pressed={lined} aria-label={lined ? `Take ${item.title} out of Up next` : `Add ${item.title} to Up next`} title={lined ? 'In Up next' : 'Add to Up next'} onClick={() => void (lined ? removeNext(item) : addNext(item))}>
      {lined ? <IconCheck size={20} /> : <IconPlaylistAdd size={22} />}
    </button>
  )
}

/** Something begun, as a tile: its cover with Play on it, how far it is, what is left. */
export function BegunTile({ item }: { item: ListenItem }) {
  const at = usePlaceOn(item.id)
  const menu = useMenu()
  return (
    <div className="ltile" onContextMenu={menu.context}>
      <div className="ltile__art">
        <Link to={itemPath(item.id)} tabIndex={-1} aria-hidden="true" draggable={false}>
          <ListenCover image={item.image} title={byOf(item) || item.title} hint={200} />
        </Link>
        <span className="ltile__bar">
          <i style={{ width: `${shareOf(item, at ?? undefined) * 100}%` }} />
        </span>
        <PlayRing item={item} size={44} className="ltile__play" />
      </div>
      <Link to={itemPath(item.id)} className="ltile__name" draggable={false}>
        {item.title}
      </Link>
      <span className="ltile__sub">{[howLong(item, at ?? undefined), byOf(item)].filter(Boolean).join(' · ')}</span>
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close}>
          <ItemMenu item={item} onClose={menu.close} />
        </FloatingMenu>
      )}
    </div>
  )
}

/** A book on the shelf. */
export function BookTile({ book }: { book: ListenItem }) {
  return (
    <Link to={itemPath(book.id)} className="ltile ltile--link" draggable={false}>
      <div className="ltile__art">
        <ListenCover image={book.image} title={book.title} hint={200} />
        {book.place?.finished ? (
          <span className="ltile__done" title="Played">
            <IconCheck size={16} />
          </span>
        ) : (
          begun(book) && (
            <span className="ltile__bar">
              <i style={{ width: `${shareOf(book) * 100}%` }} />
            </span>
          )
        )}
      </div>
      <span className="ltile__name">{book.title}</span>
      <span className="ltile__sub">{(begun(book) ? [howLong(book), book.author] : [book.author, book.lengthMs ? lasts(book.lengthMs) : '']).filter(Boolean).join(' · ')}</span>
    </Link>
  )
}

/** A podcast that is here. */
export function ShowTile({ show }: { show: ListenShow }) {
  return (
    <Link to={showPath(show.id)} className="ltile ltile--link" draggable={false}>
      <div className="ltile__art">
        <ListenCover image={show.image} title={show.title} hint={200} />
        {!!show.new && (
          <span className="ltile__new" title={`${show.new} new`}>
            {show.new > 99 ? '99+' : show.new}
          </span>
        )}
      </div>
      <span className="ltile__name">{show.title}</span>
      <span className="ltile__sub">{show.trouble ? "Can't be read right now" : (show.author ?? '')}</span>
    </Link>
  )
}

/** A podcast found out there: a press looks at it, the round button follows it at once. */
export function FoundShowTile({ found, mine = false }: { found: FoundShow; /** It is followed already. */ mine?: boolean }) {
  const nav = useNavigate()
  const [busy, setBusy] = useState<'open' | 'follow' | null>(null)
  const [id, setId] = useState(found.showId)
  const [pressed, setPressed] = useState(false)
  const followed = pressed || mine
  const bring = async (what: 'open' | 'follow') => {
    if (busy) return
    setBusy(what)
    try {
      if (what === 'open') {
        const show = id ?? (await listen.addShow(found.feed, false)).id
        setId(show)
        await nav(showPath(show))
      } else if (id ? await follow({ id, title: found.title }, true) : true) {
        if (!id) {
          setId((await listen.addShow(found.feed)).id)
          toast.show(`Following ${found.title}`)
        }
        setPressed(true)
        listenChanges.tell()
      }
    } catch (e) {
      toast.show(errorText(e), 6000)
    } finally {
      setBusy(null)
    }
  }
  return (
    <div className={'ltile' + (busy === 'open' ? ' ltile--busy' : '')}>
      <div className="ltile__art">
        <button type="button" className="ltile__press" onClick={() => void bring('open')} aria-label={found.title} aria-busy={busy === 'open' || undefined}>
          <ListenCover image={found.image} title={found.title} hint={200} />
        </button>
        <button type="button" className={'ltile__get' + (followed ? ' ltile__get--done' : '')} disabled={followed} onClick={() => void bring('follow')} aria-label={followed ? `Following ${found.title}` : `Follow ${found.title}`} title={followed ? 'Following' : 'Follow'} aria-busy={busy === 'follow' || undefined}>
          {followed ? <IconCheck size={20} /> : <IconAdd size={22} />}
        </button>
      </div>
      <button type="button" className="ltile__name" onClick={() => void bring('open')} tabIndex={-1}>
        {found.title}
      </button>
      <span className="ltile__sub">{found.author || found.genre}</span>
    </div>
  )
}

/** A free audiobook: a press takes it in and opens it. */
export function FoundBookTile({ found }: { found: FoundBook }) {
  const nav = useNavigate()
  const [busy, setBusy] = useState(false)
  const open = async () => {
    if (busy) return
    setBusy(true)
    try {
      await nav(itemPath(found.bookId ?? (await listen.addBook(found.ref)).id))
    } catch (e) {
      toast.show(errorText(e), 6000)
    } finally {
      setBusy(false)
    }
  }
  return (
    <button type="button" className={'ltile ltile--link' + (busy ? ' ltile--busy' : '')} onClick={() => void open()} aria-busy={busy || undefined}>
      <span className="ltile__art">
        <ListenCover image={found.image} title={found.title} hint={200} />
        {found.bookId && (
          <span className="ltile__done" title="On your shelf">
            <IconCheck size={16} />
          </span>
        )}
      </span>
      <span className="ltile__name">{found.title}</span>
      <span className="ltile__sub">{[found.author, found.lengthMs ? lasts(found.lengthMs) : ''].filter(Boolean).join(' · ')}</span>
    </button>
  )
}

/** Notes as their paragraphs: what was a link is one, and a time in them goes there. */
export function Notes({ blocks, onTime }: { blocks: ListenBlock[]; onTime?: (ms: number) => void }) {
  return (
    <div className="lnotes">
      {blocks.map((b, i) => (
        <p key={i} className={'lnotes__' + b.kind}>
          {b.spans.map((s, j) => {
            if (s.atMs != null && onTime)
              return (
                <button key={j} type="button" className="lnotes__time" onClick={() => onTime(s.atMs!)} title={`Go to ${clock(s.atMs)}`}>
                  {s.text}
                </button>
              )
            // (The server sends web addresses only; nothing else is ever made a link here.)
            if (s.href && /^(https?|mailto):/i.test(s.href))
              return (
                <a key={j} href={s.href} target="_blank" rel="noopener noreferrer">
                  {s.text}
                </a>
              )
            return s.bold ? <b key={j}>{s.text}</b> : <span key={j}>{s.text}</span>
          })}
        </p>
      ))}
    </div>
  )
}
