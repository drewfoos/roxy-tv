import { useMemo, useState } from 'react'
import { Link, useParams } from 'react-router'
import { manga, type MangaEdition, type MangaSeriesPage, type MangaVolume } from '../api/manga'
import { saveOrSay } from '../app/saving'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { useAsync, useReloadOnFocus } from '../hooks/useAsync'
import { Art } from '../components/Cards'
import { LoadError } from '../components/Connection'
import { Footer } from '../components/Footer'
import { IconBook, IconBookmark, IconBookmarkOutline, IconExpand, IconPlay } from '../components/Icons'
import { PhoneTitleHeader } from '../components/PhoneChrome'
import { Spinner } from '../components/Skeleton'
import { TopBar } from '../components/TopBar'
import { FloatingMenu, MenuItems, MoreButton, useMenu } from '../music/Menus'
import { bannerShape } from '../manga/banner'
import { afterPlaces } from '../manga/place'
import { fly } from '../manga/fly'
import { Ink } from '../manga/Ink'
import { useLook } from '../manga/look'
import { Shelf } from '../manga/Shelf'
import { ShelfSwitch, VolumeTile, volumeMenu } from '../manga/Tiles'
import { startPage } from '../manga/layout'
import '../styles/music.css'
import '../styles/manga.css'

/** The edition a series opens on: the one chosen, else the one being read, else the main one. */
export function openEdition(page: MangaSeriesPage): MangaEdition | undefined {
  const real = page.editions.filter((e) => e.kind !== 'extra')
  const list = real.length ? real : page.editions
  return list.find((e) => e.id === page.choices.editionId) ?? list.find((e) => e.id === page.continue?.volume.editionId) ?? list[0]
}

/** What the big button does: goes on, begins, or begins again once all of it is read. */
export function readNext(page: MangaSeriesPage, edition: MangaEdition | undefined): { volume: MangaVolume; label: string } | null {
  const on = page.continue
  // Only within the edition that is open: the button beside another edition's volumes is about those.
  if (on && (on.volume.editionId === edition?.id || !edition)) return { volume: on.volume, label: on.next || startPage(on.volume) === 0 ? `Read ${on.volume.name}` : `Continue ${on.volume.name}` }
  const volumes = edition?.volumes ?? []
  const first = volumes.find((v) => !v.progress?.finished)
  if (first) return { volume: first, label: first === volumes[0] ? 'Start reading' : `Read ${first.name}` }
  return volumes[0] ? { volume: volumes[0], label: 'Read it again' } : null
}

/** /manga/series/:id: what it is about, and its volumes by edition. */
export function MangaSeriesView() {
  const { id = '' } = useParams()
  const { data, error, loading, reload } = useAsync(`manga-series:${id}`, () => afterPlaces(() => manga.series(id)), [id])
  useReloadOnFocus(reload)
  // Picked here: shown at once, whatever becomes of keeping it.
  const [picked, setPicked] = useState<string | null>(null)
  const [newest, setNewest] = useState(false)
  const l = useLook()
  if (loading && !data)
    return (
      <div className="page mg">
        <TopBar />
        <Spinner />
      </div>
    )
  if (!data)
    return (
      <div className="page mg">
        <TopBar />
        <LoadError error={error} title="This series couldn't be loaded" onRetry={() => reload()} />
      </div>
    )
  const editions = data.editions.filter((e) => e.kind !== 'extra')
  const extras = data.editions.filter((e) => e.kind === 'extra')
  const edition = data.editions.find((e) => e.id === picked) ?? openEdition(data)
  const volumes = edition ? (newest ? [...edition.volumes].reverse() : edition.volumes) : []
  const pick = (e: MangaEdition) => {
    setPicked(e.id)
    void saveOrSay({ what: `The edition of "${data.series.title}"`, done: 'saved' }, () => manga.choose(id, { editionId: e.id }))
  }
  const mark = async (list: MangaVolume[], read: boolean) => {
    const ok = await saveOrSay({ what: list.length === 1 ? `"${list[0].name}"` : `${list.length} volumes`, done: read ? 'marked as read' : 'marked as not read' }, () => manga.mark(list.map((v) => v.id), read))
    if (ok) await reload(true)
  }
  const markIn = (e: MangaEdition) => (v: MangaVolume) => (upTo: boolean, read: boolean) => mark(upTo ? e.volumes.slice(0, e.volumes.indexOf(v) + 1) : [v], read)
  return (
    <div className="page page--phone mg">
      <TopBar phone="title" />
      <Head data={data} edition={edition} onMark={mark} onChanged={() => reload(true)} />
      <div className="mghead mghead--volumes">
        {editions.length > 1 ? (
          <div className="mgeds" role="group" aria-label="Edition">
            {editions.map((e) => (
              <button key={e.id} type="button" className={'mged' + (e === edition ? ' mged--on' : '')} aria-pressed={e === edition} onClick={() => pick(e)}>
                {e.name} <i>{e.volumes.length}</i>
              </button>
            ))}
          </div>
        ) : (
          <>
            <h2>{editions.length ? 'Volumes' : (edition?.name ?? '')}</h2>
            <span className="mghead__count">{volumes.length}</span>
          </>
        )}
        <span className="mghead__spacer" />
        {volumes.length > 1 && (
          <button type="button" className="seasonrow__tool" onClick={() => setNewest((n) => !n)}>
            <IconExpand size={18} style={{ transform: newest ? 'rotate(180deg)' : undefined }} /> {newest ? 'Newest' : 'Oldest'}
          </button>
        )}
        <ShelfSwitch />
      </div>
      {edition && <Volumes key={edition.id} name={data.series.title} edition={edition} volumes={volumes} shelf={l.shelf} onMark={markIn(edition)} />}
      {editions.length > 0 &&
        extras.map((e) => (
          <section key={e.id}>
            <div className="mghead">
              <h2>{e.name}</h2>
              <span className="mghead__count">{e.volumes.length}</span>
            </div>
            <Volumes name={data.series.title} edition={e} volumes={e.volumes} shelf={l.shelf} onMark={markIn(e)} />
          </section>
        ))}
      <Footer />
    </div>
  )
}

function Volumes({ name, edition, volumes, shelf, onMark }: { name: string; edition: MangaEdition; volumes: MangaVolume[]; shelf: boolean; onMark: (v: MangaVolume) => (upTo: boolean, read: boolean) => Promise<void> }) {
  const [busy, setBusy] = useState(false)
  const runs = useMemo(() => [{ key: 'all', volumes, backs: edition.backs, of: edition.volumes }], [volumes, edition])
  if (!shelf)
    return (
      <div className="grid mggrid">
        {volumes.map((v) => (
          <VolumeTile key={v.id} volume={v} onMark={onMark(v)} />
        ))}
      </div>
    )
  const mark = (v: MangaVolume) => async (upTo: boolean, read: boolean) => {
    if (busy) return
    setBusy(true)
    await onMark(v)(upTo, read)
    setBusy(false)
  }
  return (
    <div className={busy ? 'mgbusy' : undefined}>
      <Shelf runs={runs} label={name} menuOf={(v) => volumeMenu(v, (upTo, read) => void mark(v)(upTo, read))} />
    </div>
  )
}

function Head({ data, edition, onMark, onChanged }: { data: MangaSeriesPage; edition?: MangaEdition; onMark: (list: MangaVolume[], read: boolean) => Promise<void>; onChanged: () => void }) {
  const { series, anime } = data
  const [box, w] = useDrawnWidth<HTMLDivElement>(1800, { aspect: bannerShape(series) })
  const back = w == null ? null : manga.artUrl(series.banner ?? series.cover, w)
  const next = readNext(data, edition)
  const menu = useMenu()
  const [whole, setWhole] = useState(false)
  const long = (series.overview ?? '').length > 340
  const volumes = edition?.volumes ?? []
  const read = volumes.filter((v) => v.progress?.finished).length
  const people = series.authors.map((a) => a.name).join(', ')
  const items = [
    ...(read < volumes.length ? [{ label: 'Mark all as read', onSelect: () => void onMark(volumes, true) }] : []),
    ...(volumes.some((v) => v.progress) ? [{ label: 'Mark all as not read', onSelect: () => void onMark(volumes, false) }] : []),
  ]
  return (
    <section className={'mgtop' + (series.banner ? ' mgtop--banner' : ' mgtop--soft')} style={{ '--tint': series.color || '#1b5fa8' } as React.CSSProperties}>
      <PhoneTitleHeader title={series.title} />
      <div className="mgtop__back">
        <div className="mgtop__art" ref={box}>
          {back && (series.banner ? <Ink src={back} color={series.color} /> : <img src={back} alt="" />)}
        </div>
      </div>
      <div className="mgtop__in">
        <div className="mgtop__cover">
          <Art title={series.title} hint={260} pick={(px) => manga.artUrl(series.cover ?? volumes[0]?.cover, px)} />
        </div>
        <div className="mgtop__words">
          <h1>{series.title}</h1>
          {series.otherTitle && <p className="mgtop__other">{series.otherTitle}</p>}
          <p className="mgtop__facts">
            {series.score ? <b>★ {series.score.toFixed(1)}</b> : null}
            {[series.year, series.status].filter(Boolean).map((f) => (
              <span key={String(f)}>{f}</span>
            ))}
            {people && <span className="mgtop__people">{people}</span>}
          </p>
          <div className="mgtop__do">
            {next && (
              <Link to={`/manga/read/${next.volume.id}`} className="btn btn--brand" onClick={(e) => !e.ctrlKey && !e.metaKey && !e.shiftKey && fly(document.querySelector('.mgtop__cover'))}>
                <IconBook size={20} /> {next.label}
              </Link>
            )}
            <SaveSeries data={data} onChanged={onChanged} />
            {items.length > 0 && <MoreButton label={`More for ${series.title}`} onClick={menu.toggle} open={!!menu.at} />}
            {menu.at && (
              <FloatingMenu at={menu.at} onClose={menu.close}>
                <MenuItems items={items} onClose={menu.close} />
              </FloatingMenu>
            )}
          </div>
          {volumes.length > 0 && read > 0 && (
            <div className="mgtop__read">
              <span className="mghero__bar">
                <i style={{ width: `${(read / volumes.length) * 100}%` }} />
              </span>
              {read === volumes.length ? 'All read' : `${read} of ${volumes.length} read`}
            </div>
          )}
          {series.overview && (
            <div>
              <p className={'mgtop__about' + (whole || !long ? '' : ' mgtop__about--cut')}>{series.overview}</p>
              {long && (
                <button type="button" className="link" onClick={() => setWhole((x) => !x)}>
                  {whole ? 'Fewer details' : 'More details'}
                </button>
              )}
            </div>
          )}
          {series.genres.length > 0 && (
            <div className="mgtop__genres">
              {series.genres.map((g) => (
                <Link key={g} to={`/manga?q=${encodeURIComponent(g)}`}>
                  {g}
                </Link>
              ))}
            </div>
          )}
          {anime.length > 0 && (
            <div className="mgtop__anime">
              <span>Watch the anime</span>
              {anime.map((a) => (
                <Link key={a.id} to={`/${a.type}/${a.id}`}>
                  <IconPlay size={18} /> {a.title}
                </Link>
              ))}
            </div>
          )}
        </div>
      </div>
    </section>
  )
}

/** The round bookmark: the series is among one's own (as SaveButton does for a show). */
function SaveSeries({ data, onChanged }: { data: MangaSeriesPage; onChanged: () => void }) {
  const { series } = data
  const [saving, setSaving] = useState(false)
  const on = series.favorite
  const press = async () => {
    if (saving) return
    setSaving(true)
    const ok = await saveOrSay({ what: `"${series.title}"`, done: on ? 'taken off your saved manga' : 'saved' }, () => manga.choose(series.id, { favorite: !on }))
    if (ok) await onChanged()
    setSaving(false)
  }
  const shown = saving ? !on : on
  return (
    <button type="button" className={'save-btn' + (saving ? ' save-btn--saving' : '')} onClick={() => void press()} aria-pressed={on} aria-busy={saving || undefined} aria-label={on ? 'Remove from saved' : 'Save'} title={on ? 'Saved' : 'Save'}>
      {shown ? <IconBookmark /> : <IconBookmarkOutline />}
    </button>
  )
}
