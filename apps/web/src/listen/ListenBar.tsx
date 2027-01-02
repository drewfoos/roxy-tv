// The bar along the foot of every page while a podcast or a book is in the player. It is
// the music's bar in its measures (only one of the two is ever shown), with the buttons
// of something spoken. Its cover and its name lead to the page of what is playing, which
// has everything else: the chapters, the notes, what is next.
import { useEffect } from 'react'
import { Link, useLocation } from 'react-router'
import { Said } from '../components/Connection'
import { IconClose, IconReplay } from '../components/Icons'
import { toast } from '../music/toast'
import { Buttons, ChaptersButton, SeekLine, SleepButton, SpeedButton, VolumeLine } from './Controls'
import { ListenCover } from './Parts'
import { chapterIn, claimListenKeys, listenPlayer, releaseListenKeys } from './player'
import { byOf, itemPath } from './text'
import { useListenPlayer, useListenProgress } from './useListen'
import '../styles/music.css'
import '../styles/listen.css'

export function ListenBar() {
  const state = useListenPlayer()
  const loc = useLocation()
  const item = state.item
  useEffect(() => {
    claimListenKeys()
    return releaseListenKeys
  }, [])
  // Space plays and pauses on the podcast pages, unless what has the keyboard takes it;
  // the arrows go back and on there.
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (!loc.pathname.startsWith('/podcasts') || e.altKey || e.ctrlKey || e.metaKey) return
      const t = e.target as HTMLElement | null
      if (t?.closest('input, textarea, select, [contenteditable], [role="slider"], [role="tab"], [role="menu"], [role="dialog"]')) return
      if (e.key === ' ' && !e.repeat && !t?.closest('button, a')) {
        e.preventDefault()
        listenPlayer.toggle()
      } else if (e.key === 'ArrowLeft') listenPlayer.skip(-10_000)
      else if (e.key === 'ArrowRight') listenPlayer.skip(30_000)
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [loc.pathname])
  if (!item) return null
  return (
    <div className="mbar lbar" role="region" aria-label="Podcast player">
      <div className="mbar__song">
        <Link to={itemPath(item.id)} className="mbar__cover" aria-label="What is playing" title="What is playing" draggable={false}>
          <ListenCover image={item.image} title={byOf(item) || item.title} hint={60} />
        </Link>
        <Link to={itemPath(item.id)} className="lbar__names" draggable={false}>
          <span className="mbar__title" title={item.title}>
            {item.title}
          </span>
          <Under />
        </Link>
      </div>
      <div className="mbar__middle">
        <Buttons state={state} />
        <SeekLine item={item} speed={state.speed} />
      </div>
      <div className="mbar__rest">
        <SpeedButton state={state} />
        <SleepButton state={state} />
        <ChaptersButton item={item} />
        <VolumeLine state={state} />
        <button type="button" className="micon mbar__close" onClick={() => toast.show('Stopped. Your place is kept.', undefined, { label: 'Undo', onSelect: listenPlayer.close() })} aria-label="Stop and close the player" title="Stop and close the player">
          <IconClose size={20} />
        </button>
      </div>
      {state.error && (
        <div className="mbar__error" role="alert">
          <Said text={state.error} />
          <button type="button" className="lbar__again" onClick={() => listenPlayer.toggle()}>
            <IconReplay size={16} /> Try again
          </button>
          <button type="button" onClick={() => listenPlayer.dismissError()} aria-label="Dismiss">
            <IconClose size={16} />
          </button>
        </div>
      )}
    </div>
  )
}

/** Under its name: the chapter it is in, else whose it is. */
function Under() {
  const { item } = useListenPlayer()
  const { positionMs } = useListenProgress()
  const chapter = item && item.chapters.length > 1 ? item.chapters[chapterIn(item, positionMs)]?.title : ''
  return <span className="mbar__artist">{item ? [chapter, byOf(item)].filter(Boolean).join(' · ') : ''}</span>
}
