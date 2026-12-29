import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { manga, type MangaContinue, type MangaSeries, type MangaVolume } from '../api/manga'
import { Art } from '../components/Cards'
import { IconBook, IconBookmark, IconCheck } from '../components/Icons'
import { FloatingMenu, MenuItems, MoreButton, useMenu, type MenuItem } from '../music/Menus'
import { volumeFacts, volumeFraction } from './layout'

const plural = (n: number, one: string) => `${n} ${n === 1 ? one : one + 's'}`

/** A cover that lifts under the mouse, with what is on it, and the two lines under it. */
function Tile({ to, cover, title, name, sub, marks, book = false, menu }: { to: string; cover?: string; title: string; name: ReactNode; sub: ReactNode; marks?: ReactNode; book?: boolean; menu?: MenuItem[] }) {
  const m = useMenu()
  return (
    <div className={'mgtile' + (m.at ? ' mgtile--open' : '')} onContextMenu={menu ? m.context : undefined}>
      <div className="mgtile__art card__art">
        <Link to={to} className="mgtile__hit" aria-label={title} draggable={false}>
          <Art title={title} hint={220} pick={(w) => manga.artUrl(cover, w)} />
          <span className="mgtile__shade" />
          {marks}
          {book && (
            <span className="mgtile__read" aria-hidden="true">
              <IconBook size={24} />
            </span>
          )}
        </Link>
        {menu && <MoreButton className="mgtile__more" label={`More for ${title}`} onClick={m.toggle} open={!!m.at} />}
      </div>
      <Link to={to} className="mgtile__name" title={title} tabIndex={-1}>
        {name}
      </Link>
      <div className="mgtile__sub">{sub}</div>
      {menu && m.at && (
        <FloatingMenu at={m.at} onClose={m.close}>
          <MenuItems items={menu} onClose={m.close} />
        </FloatingMenu>
      )}
    </div>
  )
}

const Bar = ({ part }: { part: number | null }) =>
  part == null ? null : (
    <span className="progress">
      <i style={{ width: `${part * 100}%` }} />
    </span>
  )

export function SeriesTile({ series }: { series: MangaSeries }) {
  const all = series.volumes > 0 && series.read >= series.volumes
  return (
    <Tile
      to={`/manga/series/${series.id}`}
      cover={series.cover}
      title={series.title}
      name={series.title}
      sub={all ? 'All read' : series.read > 0 ? `${series.read} of ${plural(series.volumes, 'volume')} read` : [series.year, plural(series.volumes, 'volume')].filter(Boolean).join(' · ')}
      marks={
        series.favorite && (
          <span className="card__saved">
            <IconBookmark size={14} />
          </span>
        )
      }
    />
  )
}

/** A volume to go on with: its cover, how far into it, and where. */
export function ContinueTile({ entry }: { entry: MangaContinue }) {
  const { series, volume, next } = entry
  return (
    <Tile
      to={`/manga/read/${volume.id}`}
      cover={volume.strip ? (series.cover ?? volume.cover) : volume.cover}
      title={`${series.title}, ${volume.name}`}
      name={series.title}
      book
      sub={next ? `${volume.name} · Next up` : `${volume.name} · ${(volume.progress?.page ?? 0) + 1} / ${volume.pages}`}
      marks={<Bar part={next ? null : ((volume.progress?.page ?? 0) + 1) / volume.pages} />}
    />
  )
}

/** A volume on its series' page. `onMark`: marks it, or it and all before it. */
export function VolumeTile({ volume, onMark }: { volume: MangaVolume; onMark: (upTo: boolean, read: boolean) => Promise<unknown> }) {
  const [busy, setBusy] = useState(false)
  const read = !!volume.progress?.finished
  const mark = async (upTo: boolean, to: boolean) => {
    if (busy) return
    setBusy(true)
    await onMark(upTo, to)
    setBusy(false)
  }
  const title = volume.title && volume.title !== volume.name ? `${volume.name}: ${volume.title}` : volume.name
  return (
    <div className={busy ? 'mgbusy' : undefined} aria-busy={busy || undefined}>
      <Tile
        to={`/manga/read/${volume.id}`}
        cover={volume.cover}
        title={title}
        name={title}
        book
        sub={read ? 'Read' : volumeFacts(volume)}
        marks={
          <>
            <Bar part={volumeFraction(volume)} />
            {read && (
              <span className="mgtile__done" title="Read">
                <IconCheck size={16} />
              </span>
            )}
          </>
        }
        menu={[
          { label: read ? 'Mark as not read' : 'Mark as read', onSelect: () => void mark(false, !read) },
          ...(!read && volume.progress ? [{ label: 'Forget my place', onSelect: () => void mark(false, false) }] : []),
          { label: 'Mark all up to here as read', onSelect: () => void mark(true, true) },
        ]}
      />
    </div>
  )
}
