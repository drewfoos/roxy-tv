import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Link } from 'react-router'
import { manga, type MangaVolume } from '../api/manga'
import { px } from '../api/imageWidths'
import { IconCheck } from '../components/Icons'
import { FloatingMenu, MenuItems, useMenu, type MenuItem } from '../music/Menus'
import { fly } from './fly'
import { volumeFacts, volumeFraction } from './layout'
import { boards, thickness, type Run } from './boards'

const GAP = 2
const BETWEEN = 26

/**
 * Books on boards, their backs to the room: as thick as they have pages, each back a
 * slice of its cover. The one under the pointer (or with the focus) comes out and turns
 * its cover; a finger brings it out with one tap and opens it with the next.
 */
export function Shelf({ runs, label, menuOf }: { runs: Run[]; label?: string; menuOf?: (v: MangaVolume) => MenuItem[] }) {
  const box = useRef<HTMLDivElement>(null)
  const [room, setRoom] = useState(0)
  const [out, setOut] = useState<string | null>(null)
  useLayoutEffect(() => {
    const el = box.current
    if (!el) return
    const measure = () => setRoom(el.clientWidth || 1200)
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])
  const high = room && room < 560 ? 176 : 240
  const wide = Math.round(high * 0.68)
  const rows = useMemo(() => (room ? boards(runs, room, high, wide, GAP, BETWEEN) : []), [runs, room, high, wide])
  // A press anywhere else puts the book back.
  useEffect(() => {
    if (!out) return
    const away = (e: PointerEvent) => !(e.target as Element).closest?.('.mgbook') && setOut(null)
    window.addEventListener('pointerdown', away)
    return () => window.removeEventListener('pointerdown', away)
  }, [out])
  return (
    <div className="mgshelf" ref={box} style={{ '--h': `${high}px`, '--w': `${wide}px` } as React.CSSProperties}>
      {rows.map((row, i) => (
        <div className="mgboard" key={i}>
          <div className="mgboard__books" role="list">
            {row.runs.map(({ run, books }) => (
              <div className="mgrun" key={run.key}>
                <div className="mgrun__books">
                  {books.map((v) => (
                    <Book key={v.id} volume={v} series={run.title ?? label} t={thickness(v, high)} out={out === v.id} onOut={(on) => setOut((was) => (on ? v.id : was === v.id ? null : was))} menu={menuOf?.(v)} />
                  ))}
                </div>
                {run.title && (
                  <Link className="mgplate" to={run.to ?? '#'} title={run.title}>
                    {run.title}
                  </Link>
                )}
              </div>
            ))}
          </div>
        </div>
      ))}
    </div>
  )
}

function Book({ volume, series, t, out, onOut, menu }: { volume: MangaVolume; series?: string; t: number; out: boolean; onOut: (on: boolean) => void; menu?: MenuItem[] }) {
  const m = useMenu()
  const cover = useRef<HTMLSpanElement>(null)
  const touched = useRef(false)
  // The cover is fetched when the book first comes out: its back needs a small copy only.
  const [seen, setSeen] = useState(false)
  if (out && !seen) setSeen(true)
  const read = !!volume.progress?.finished
  const part = volumeFraction(volume)
  const name = volume.title && volume.title !== volume.name ? `${volume.name}: ${volume.title}` : volume.name
  const facts = read ? 'Read' : volumeFacts(volume)
  return (
    <div
      role="listitem"
      className={'mgbook' + (out || m.at ? ' mgbook--out' : '') + (read ? ' mgbook--read' : '')}
      style={{ '--t': `${t}px` } as React.CSSProperties}
      onPointerEnter={(e) => e.pointerType === 'mouse' && onOut(true)}
      onPointerLeave={(e) => e.pointerType === 'mouse' && onOut(false)}
      onContextMenu={menu ? m.context : undefined}
    >
      <Link
        to={`/manga/read/${volume.id}`}
        className="mgbook__hit"
        aria-label={`${series ? series + ', ' : ''}${name}, ${facts}`}
        draggable={false}
        onPointerDown={(e) => {
          touched.current = e.pointerType !== 'mouse'
        }}
        onFocus={(e) => e.currentTarget.matches(':focus-visible') && onOut(true)}
        onBlur={() => onOut(false)}
        onClick={(e) => {
          if (e.ctrlKey || e.metaKey || e.shiftKey) return
          // A key opens it as it is; a finger first has a look.
          if (e.detail && touched.current && !out) {
            e.preventDefault()
            onOut(true)
            return
          }
          fly(cover.current)
        }}
      >
        <span className="mgbook__body">
          <span className="mgbook__cover" ref={cover}>
            {seen && volume.cover && <img src={manga.artUrl(volume.cover, px(220)) ?? undefined} alt="" draggable={false} />}
          </span>
          <span className="mgbook__top" />
          <span className="mgbook__back">
            {volume.cover && <img src={manga.artUrl(volume.cover, px(110)) ?? undefined} alt="" loading="lazy" draggable={false} />}
            <span className="mgbook__title">{volume.number == null ? volume.title || volume.name : series}</span>
            <b className="mgbook__no">{volume.number ?? '•'}</b>
            {read && (
              <span className="mgbook__done">
                <IconCheck size={12} />
              </span>
            )}
          </span>
          {part != null && <span className="mgbook__ribbon" style={{ '--part': part } as React.CSSProperties} />}
        </span>
      </Link>
      <span className="mgbook__tip" aria-hidden="true">
        <b>{name}</b>
        {facts}
      </span>
      {menu && m.at && (
        <FloatingMenu at={m.at} onClose={m.close}>
          <MenuItems items={menu} onClose={m.close} />
        </FloatingMenu>
      )}
    </div>
  )
}
