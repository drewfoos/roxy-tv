// The hat on a phone, as in the app: Roxy's kinds of media are its sides, and the hat at
// the top left opens the list of them. Only what this server has is in it.
import { useEffect, useRef, useState } from 'react'
import { Link, useLocation } from 'react-router'
import { useHasManga } from '../manga/useHasManga'
import { useHasMusic } from '../music/MusicBarHost'
import { IconBook, IconCheck, IconExpand, IconMovie, IconMusicNote, IconPodcast, WitchHat } from './Icons'

export function SideHat({ size = 32, className = '' }: { size?: number; className?: string }) {
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const button = useRef<HTMLButtonElement>(null)
  const { pathname } = useLocation()
  const hasMusic = useHasMusic()
  const hasManga = useHasManga()
  const sides = [
    { to: '/', label: 'Shows & Movies', icon: <IconMovie size={22} /> },
    ...(hasMusic ? [{ to: '/music', label: 'Music', icon: <IconMusicNote size={22} /> }] : []),
    ...(hasManga ? [{ to: '/manga', label: 'Manga', icon: <IconBook size={22} /> }] : []),
    { to: '/podcasts', label: 'Podcasts & Audiobooks', icon: <IconPodcast size={22} /> },
  ]
  const on = sides.find((s) => s.to !== '/' && (pathname === s.to || pathname.startsWith(s.to + '/'))) ?? sides[0]
  useEffect(() => {
    if (!open) return
    box.current?.querySelector<HTMLElement>('.sidehat__list a')?.focus({ preventScroll: true })
    const away = (e: Event) => {
      if (!box.current?.contains(e.target as Node)) setOpen(false)
    }
    const key = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.stopPropagation()
      setOpen(false)
      button.current?.focus({ preventScroll: true })
    }
    document.addEventListener('pointerdown', away, true)
    document.addEventListener('focusin', away)
    document.addEventListener('keydown', key, true)
    return () => {
      document.removeEventListener('pointerdown', away, true)
      document.removeEventListener('focusin', away)
      document.removeEventListener('keydown', key, true)
    }
  }, [open])
  return (
    <div className={'sidehat phone-only' + (className ? ' ' + className : '')} ref={box}>
      <button type="button" ref={button} className="sidehat__hat" aria-label={`${on.label}. Switch to another part of Roxy`} aria-expanded={open} onClick={() => setOpen(!open)}>
        <WitchHat size={size} />
        <IconExpand size={22} className="sidehat__arrow" />
      </button>
      {open && (
        <nav className="sidehat__list" aria-label="Parts of Roxy">
          {sides.map((s) => (
            <Link key={s.to} to={s.to} aria-current={s === on ? 'true' : undefined} onClick={() => setOpen(false)}>
              {s.icon}
              <span>{s.label}</span>
              {s === on && <IconCheck size={20} />}
            </Link>
          ))}
        </nav>
      )}
    </div>
  )
}
