import { Link } from 'react-router'
import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { music, type MusicTrack } from '../api/music'
import { IconChevronLeft, IconChevronRight, IconPause, IconPlay } from '../components/Icons'
import { useBeat } from './beat'
import { Crate } from './Crate'
import { goesRound, indexAt } from './cratePlaces'
import { MoreButton, SongsMenu, useMenu } from './Menus'
import { ArtistLinks, HeartButton } from './Parts'
import { player } from './player'
import { usePlayerPart, usePlaying } from './usePlayer'

/** The song that plays (or is paused), as the queue holds it. */
export function useCurrentTrack(): MusicTrack | null {
  return usePlayerPart((s) => (s.queue.index >= 0 ? (s.queue.tracks[s.queue.index] ?? null) : null))
}

/**
 * The songs of the stage: those handed to it, a song once, and before them the one that
 * plays when it is not one of them.
 */
export function stageSongs(songs: MusicTrack[], current: MusicTrack | null): MusicTrack[] {
  const seen = new Set<string>()
  const once = songs.filter((t) => !seen.has(t.id) && seen.add(t.id))
  return current && !seen.has(current.id) ? [current, ...once] : once
}

/**
 * The top of the music's Home: a crate of the songs last listened to (`title` says what they
 * are), the one looked at named beside it. It goes to the song that plays when that changes.
 * `onLook` is told which song is looked at: the page takes its colours.
 */
export function Stage({ songs, title, onLook, children, below }: { songs: MusicTrack[]; title: string; onLook: (t: MusicTrack) => void; children?: ReactNode; /** What stands under its buttons. */ below?: ReactNode }) {
  const current = useCurrentTrack()
  const playing = usePlaying()
  const list = useMemo(() => stageSongs(songs, current), [songs, current])
  const [look, setLook] = useState<string | null>(null)
  useEffect(() => {
    if (current) setLook(current.id)
  }, [current?.id]) // eslint-disable-line react-hooks/exhaustive-deps
  const at = Math.max(0, list.findIndex((t) => t.id === look))
  const t = list[at]
  const told = useRef(onLook)
  told.current = onLook
  useEffect(() => {
    if (t) told.current(t)
  }, [t?.id]) // eslint-disable-line react-hooks/exhaustive-deps
  const glow = useRef<HTMLDivElement>(null)
  const isCurrent = !!t && current?.id === t.id
  const isPlaying = isCurrent && playing
  useBeat(glow, isPlaying)
  const menu = useMenu()
  if (!t) return null
  const go = (i: number) => setLook(list[indexAt(i, list.length)].id)
  const play = () => (isCurrent ? player.toggle() : player.playTracks(list, at, { shuffle: false }))
  const back = music.artUrl(t.art, 160)
  const facts = [t.album && t.album !== t.title ? t.album : null, t.year || null, t.playCount > 0 ? `played ${t.playCount.toLocaleString()} ${t.playCount === 1 ? 'time' : 'times'}` : null].filter(Boolean)
  return (
    <section className="mstage" aria-label={title}>
      <div className="mstage__glow" ref={glow} aria-hidden="true">
        {back && <img key={t.id} src={back} alt="" decoding="async" draggable={false} />}
      </div>
      <div className="mstage__in">
        <div className="mstage__words">
          <div className="mstage__song" key={t.id}>
            <p className={'mstage__say' + (isPlaying ? ' mstage__say--on' : '')}>{isPlaying ? 'Playing now' : isCurrent ? 'Paused' : title}</p>
            <h2 className={'mstage__title' + (t.title.length > 34 ? ' mstage__title--long' : '')} title={t.title}>
              {t.title}
            </h2>
            <p className="mstage__by">
              <ArtistLinks track={t} />
            </p>
            {facts.length > 0 && (
              <p className="mstage__facts">
                {t.album && t.album !== t.title && t.albumId ? <Link to={'/music/album/' + t.albumId}>{t.album}</Link> : facts[0]}
                {facts.slice(1).map((f) => ' · ' + f)}
              </p>
            )}
          </div>
          <div className="mstage__do">
            <button type="button" className="btn btn--brand" onClick={play}>
              {isPlaying ? <IconPause size={22} /> : <IconPlay size={22} />} {isPlaying ? 'Pause' : 'Play'}
            </button>
            {children}
            <HeartButton kind="track" id={t.id} loaded={t.favorite} size={24} />
            <MoreButton label={'More for ' + t.title} open={!!menu.at} onClick={menu.toggle} />
            {menu.at && <SongsMenu at={menu.at} onClose={menu.close} tracks={async () => [t]} single={t} />}
          </div>
          {below}
        </div>
        <Crate tracks={list} at={at} onAt={go} onPlay={play} playingId={isPlaying ? t.id : null} label={title} />
        {list.length > 1 && (
          <div className="mstage__step">
            <button type="button" className="micon" onClick={() => go(at - 1)} disabled={at === 0 && !goesRound(list.length)} aria-label="The record before">
              <IconChevronLeft size={26} />
            </button>
            <span>
              <b>{at + 1}</b> / {list.length}
            </span>
            <button type="button" className="micon" onClick={() => go(at + 1)} disabled={at === list.length - 1 && !goesRound(list.length)} aria-label="The next record">
              <IconChevronRight size={26} />
            </button>
          </div>
        )}
      </div>
    </section>
  )
}

/** The stage before its songs have come: as tall, so that nothing moves when they do. */
export function StageSkeleton() {
  return (
    <div className="mstage" aria-hidden="true">
      <div className="mstage__in">
        <div className="mstage__words mstage__words--bone">
          <div className="bone" style={{ width: '70%', height: 52 }} />
          <div className="bone" style={{ width: '38%', height: 22 }} />
          <div className="bone" style={{ width: '52%', height: 48, borderRadius: 24 }} />
        </div>
        <div className="mcrate">
          <div className="mcrate__in">
            <div className="mrec bone" />
          </div>
        </div>
        <div className="mstage__step" style={{ height: 36 }} />
      </div>
    </div>
  )
}
