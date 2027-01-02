import { useEffect, useRef } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { listen, type ListenItemPage } from '../api/listen'
import { saveOrSay } from '../app/saving'
import { LoadError } from '../components/Connection'
import { Footer } from '../components/Footer'
import { ConfirmButton } from '../components/Form'
import { IconCheck, IconDownload, IconOut, IconPlay, IconPlaylistAdd, IconReplay } from '../components/Icons'
import { Spinner } from '../components/Skeleton'
import { TopBar } from '../components/TopBar'
import { useAsync, useReloadOnFocus } from '../hooks/useAsync'
import { download, markPlayed } from '../listen/actions'
import { BackTo } from '../listen/BackTo'
import { Buttons, ChapterList, SeekLine, SleepButton, SpeedButton, VolumeLine } from '../listen/Controls'
import { addNext, removeNext, useNext } from '../listen/next'
import { ListenCover, Notes } from '../listen/Parts'
import { chapterIn, listenChanges, listenPlayer } from '../listen/player'
import { begun, byOf, dayOf, howLong, lasts, leftOf, numberOf, shareOf, showPath } from '../listen/text'
import { useIsOn, useListenChanges, useListenPlayer, useListenProgress } from '../listen/useListen'
import { useTintOf } from '../music/tint'
import '../styles/music.css'
import '../styles/listen.css'

/** /podcasts/item/:id: an episode or a book; while it is in the player, the player at its full size. */
export function ListenItem() {
  const { id = '' } = useParams()
  const { data, error, loading, reload } = useAsync('listen-item-' + id, () => listen.item(id))
  useReloadOnFocus(reload)
  useListenChanges(reload)
  return (
    <div className="page page--phone lp">
      <TopBar phone="tab" />
      {data ? <ItemOf key={id} page={data} /> : loading ? <Spinner /> : <LoadError error={error} title="This couldn't be loaded" onRetry={() => reload()} />}
      <Footer />
    </div>
  )
}

function ItemOf({ page }: { page: ListenItemPage }) {
  const on = useIsOn(page.id) !== 'no'
  const state = useListenPlayer()
  const here = on && state.item?.id === page.id
  // (What is in the player knows more: how long its copy is, and the chapters in it.)
  const item = here && state.item ? { ...page, lengthMs: state.item.lengthMs, measured: state.item.measured, chapters: state.item.chapters.length ? state.item.chapters : page.chapters } : page
  const tint = useTintOf(listen.artUrl(page.image, 160))
  const book = page.kind === 'book'
  const facts = [numberOf(page), dayOf(page.publishedAt), page.year ? String(page.year) : '', item.lengthMs ? lasts(item.lengthMs) : ''].filter(Boolean)
  const long = item.chapters.length > 1
  return (
    <div className="lshow" style={tint ? ({ '--one': tint.one, '--two': tint.two } as React.CSSProperties) : undefined}>
      <div className="lshow__light" aria-hidden="true" />
      <BackTo />
      <header className={'lshow__head litem' + (here ? ' litem--on' : '')}>
        <ListenCover image={page.image} title={byOf(page) || page.title} hint={360} className="lshow__cover" />
        <div className="lshow__words">
          {page.showId ? (
            <Link to={showPath(page.showId)} className="lshow__over">
              {page.showTitle}
            </Link>
          ) : (
            <span className="lshow__over">{page.series ? `${page.series}${page.seriesPart ? `, book ${page.seriesPart}` : ''}` : 'Audiobook'}</span>
          )}
          <h1>{page.title}</h1>
          {book && (page.author || page.reader) && (
            <p className="lshow__by">
              {page.author}
              {page.reader && <span>{page.author ? ' · ' : ''}Read by {page.reader}</span>}
            </p>
          )}
          <p className="lshow__facts">{facts.join(' · ')}</p>
          {here ? <Playing /> : <Begin item={page} />}
          <Actions page={page} />
        </div>
      </header>
      <div className={'litem__rest' + (long && page.notes.length ? ' litem__rest--two' : '')}>
        {long && (
          <section>
            <h2>
              {book ? 'Chapters' : 'In this episode'} <span>{item.chapters.length}</span>
            </h2>
            <ChaptersOf item={item} here={here} />
          </section>
        )}
        {page.notes.length > 0 && (
          <section>
            <h2>{book ? 'About the book' : 'Notes'}</h2>
            <Notes blocks={page.notes} onTime={(ms) => listenPlayer.play(page.id, ms)} />
          </section>
        )}
      </div>
    </div>
  )
}

/** Not in the player: where it was left, and the button to go on. */
function Begin({ item }: { item: ListenItemPage }) {
  const on = useIsOn(item.id)
  const going = begun(item)
  const left = leftOf(item)
  return (
    <div className="lbegin">
      <button type="button" className="btn btn--white lbegin__play" aria-busy={on === 'opening' || undefined} onClick={() => listenPlayer.play(item.id)}>
        <IconPlay size={24} /> {going ? 'Continue' : item.place?.finished ? 'Play again' : 'Play'}
      </button>
      {going && (
        <div className="lhero__at">
          <b>{left != null ? howLong(item) : ''}</b>
          <span className="lhero__bar">
            <i style={{ width: `${shareOf(item) * 100}%` }} />
          </span>
        </div>
      )}
      {item.place?.finished && (
        <span className="lbegin__done">
          <IconCheck size={18} /> Played
        </span>
      )}
    </div>
  )
}

/** The whole player. While it is in sight on a phone the bar at the foot, which has the same buttons, steps aside. */
function Playing() {
  const state = useListenPlayer()
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const el = box.current
    if (!el || typeof IntersectionObserver === 'undefined') return
    const seen = new IntersectionObserver((es) => document.body.classList.toggle('lnow-seen', es[es.length - 1].isIntersecting), { threshold: 0.6 })
    seen.observe(el)
    return () => {
      seen.disconnect()
      document.body.classList.remove('lnow-seen')
    }
  }, [])
  if (!state.item) return null
  return (
    <div ref={box} className="lnow">
      <SeekLine item={state.item} speed={state.speed} />
      <div className="lnow__row">
        <div className="lnow__side">
          <SpeedButton state={state} />
          <SleepButton state={state} />
        </div>
        <Buttons state={state} large />
        <div className="lnow__side lnow__side--end">
          <VolumeLine state={state} />
        </div>
      </div>
      {state.error && (
        <p className="lnow__error" role="alert">
          {state.error}
        </p>
      )}
    </div>
  )
}

function Actions({ page }: { page: ListenItemPage }) {
  const nav = useNavigate()
  const lined = useNext()?.some((x) => x.id === page.id) ?? false
  const played = !!page.place?.finished
  return (
    <div className="lacts">
      <button type="button" className={'lact' + (lined ? ' lact--on' : '')} aria-pressed={lined} onClick={() => void (lined ? removeNext(page) : addNext(page))}>
        {lined ? <IconCheck size={20} /> : <IconPlaylistAdd size={22} />} Up next
      </button>
      <button type="button" className="lact" onClick={() => void markPlayed(page, !played)}>
        {played ? <IconReplay size={20} /> : <IconCheck size={20} />} {played ? 'Mark as not played' : 'Mark as played'}
      </button>
      {page.files.length === 1 && (
        <button type="button" className="lact" onClick={() => void download(page.files[0].id)}>
          <IconDownload size={20} /> Download
        </button>
      )}
      {page.link && (
        <a className="lact" href={page.link} target="_blank" rel="noopener noreferrer">
          <IconOut size={18} /> Website
        </a>
      )}
      {page.free && (
        <ConfirmButton
          label="Remove"
          confirm="Press again to remove it"
          takesBack
          kind="grey"
          onConfirm={async () => {
            listenPlayer.marked(page.id)
            if (!(await saveOrSay({ what: `"${page.title}"`, done: 'removed' }, () => listen.removeBook(page.id)))) return
            listenChanges.tell()
            await nav('/podcasts', { replace: true })
          }}
        />
      )}
    </div>
  )
}

function ChaptersOf({ item, here }: { item: ListenItemPage; here: boolean }) {
  return here ? <Live item={item} /> : <ChapterList item={item} now={begun(item) ? chapterIn(item, item.place!.positionMs) : -1} lengthMs={item.lengthMs ?? 0} onPick={(ms) => listenPlayer.play(item.id, ms)} />
}
function Live({ item }: { item: ListenItemPage }) {
  const { positionMs, lengthMs } = useListenProgress()
  return <ChapterList item={item} now={chapterIn(item, positionMs)} lengthMs={lengthMs} onPick={(ms) => listenPlayer.play(item.id, ms)} />
}
