// The player bar along the bottom of every page while there is a queue, with what opens
// from it: the queue (a drawer at the right), "now playing" (the cover large, with the
// lyrics or the visualizer beside it) and how the sound is played. Three parts, as music
// players lay them out: the song at the left, the controls over the seek line in the
// middle, the rest at the right.
//
// "Now playing" takes the bar's place while it is open, as the phone's open player does
// (Drew 2026-12-20): it has the controls of its own (the song's shape to seek on, the
// transport, the volume, the sound settings) and a Queue button of its own. There is one
// queue: the bar's button opens it as a drawer beside the page, the big player's opens
// it over the big player, as the phone's queue rises over its player, and closing it
// there goes back to the big player. (The bar stayed under "now playing" with a seek line
// of its own beside the shape, and "now playing" had a queue of its own in a tab: two of
// each, one of them useless; the bar's Queue button closed the big player.)
import { memo, useEffect, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type PointerEvent as ReactPointerEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router'
import { clock, codecName, isHiRes, longDuration, music, qualityLabel, type MusicTrack } from '../api/music'
import { useAsync } from '../hooks/useAsync'
import { IconChevronRight, IconClose, IconDrag, IconExpand, IconLyrics, IconPause, IconPlay, IconPlaylistAdd, IconQueue, IconRepeat, IconRepeatOne, IconShuffle, IconSkipNext, IconSkipPrevious, IconSpectrum, IconTune, IconVolume, IconVolumeOff } from '../components/Icons'
import { FloatingMenu, MoreButton, NameDialog, SongsMenu, useKeyboardInside, type MenuAt } from './Menus'
import { ArtistLinks, Cover, Empty, Equalizer, HeartButton } from './Parts'
import { playlistsChanged } from './changes'
import { Said } from '../components/Connection'
import { claimMediaKeys, currentTrack, player, type PlayerState } from './player'
import { musicPrefs, QUALITIES, type Levelling } from './prefs'
import { entryKey, lyricIndexAt } from './queue'
import { tabStripKeys } from './tabs'
import { holdPointer } from './pointer'
import { useReorder } from './Reorder'
import { inAlbumRun, levelGain } from './stream'
import { toast } from './toast'
import { usePlayer, usePlayerPart, usePlaying, useProgress } from './usePlayer'
import { usePrefs } from './usePrefs'
import { addressLent, addressReturned, isSongPath, onOpenNowPlaying, songPath } from './links'
import { animates } from './motion'
import { VisualizerPanel } from './Visualizer'
import { eqFact, eqName, EqSettings } from './EqPanel'
import { WAVE_BARS, waveBars, wavePath } from './wave'
import '../styles/music.css'

/** Volume levelling's choices (Levelling: prefs.ts; the loudness of each: stream.ts). An album keeps its own balance in each. */
const LEVELLINGS: { id: Levelling; label: string; hint: string }[] = [
  { id: 'off', label: 'Off', hint: 'As each song was made' },
  { id: 'quiet', label: 'Quiet', hint: 'Even, a little quieter' },
  { id: 'on', label: 'Normal', hint: 'Even loudness' },
]

type Open = 'none' | 'queue' | 'now'
type NowTab = 'lyrics' | 'visualizer'

/** How long "now playing" and the queue take to leave (the length of their closing animation). */
export const LEAVE_MS = 240

/** What is said when a song begins: its name and who it is by. */
export function nowPlayingLine(track: { title: string; artist?: string }): string {
  return 'Now playing: ' + track.title + (track.artist ? ', by ' + track.artist : '')
}


/**
 * What is open, and what was open a moment ago and is still on its way out: a panel that
 * is closed stays drawn, leaving, until its closing animation is done.
 */
function usePanels(): { open: Open; leaving: Open; setOpen: (next: Open | ((o: Open) => Open)) => void } {
  const [panel, setPanel] = useState<{ open: Open; leaving: Open }>({ open: 'none', leaving: 'none' })
  const setOpen = (next: Open | ((o: Open) => Open)) =>
    setPanel((p) => {
      const to = typeof next === 'function' ? next(p.open) : next
      if (to === p.open) return p
      return { open: to, leaving: p.open !== 'none' && animates() ? p.open : 'none' }
    })
  useEffect(() => {
    if (panel.leaving === 'none') return
    const t = setTimeout(() => setPanel((p) => (p.leaving === 'none' ? p : { ...p, leaving: 'none' })), LEAVE_MS)
    return () => clearTimeout(t)
  }, [panel])
  return { open: panel.open, leaving: panel.leaving, setOpen }
}

/** How the song playing is sent, in the words on the bar ("Opus · 128 kbps" for a conversion). */
function streamLabel(track: MusicTrack, state: PlayerState): string {
  const c = state.stream?.converted
  if (!c) return qualityLabel(track)
  if (c.codec === 'flac') return 'FLAC · 16-bit'
  return `${codecName({ codec: c.codec, container: c.codec })} · ${c.kbps} kbps`
}

export function MusicBar() {
  const state = usePlayer()
  const track = currentTrack(state)
  const { open, leaving, setOpen } = usePanels()
  const [tab, setTab] = useState<NowTab>('lyrics')
  // The queue over the big player (its own Queue button), and on its way out. Closed with
  // "now playing": it is the big player's.
  const [sheet, setSheet] = useState<'none' | 'open' | 'leaving'>('none')
  const closeSheet = () => setSheet((v) => (v === 'open' ? (animates() ? 'leaving' : 'none') : v))
  useEffect(() => {
    if (sheet !== 'leaving') return
    const t = setTimeout(() => setSheet((v) => (v === 'leaving' ? 'none' : v)), LEAVE_MS)
    return () => clearTimeout(t)
  }, [sheet])
  useEffect(() => {
    if (open !== 'now') setSheet('none')
  }, [open])
  const [settings, setSettings] = useState<MenuAt | null>(null)
  const loc = useLocation()
  const navigate = useNavigate()
  useEffect(() => claimMediaKeys(), [])
  // "Now playing" opened from outside the bar (a song arrived at by its link): on the
  // lyrics when the song has some, as a press on the cover does.
  const lyricsNow = useRef(false)
  lyricsNow.current = !!track?.lyrics
  useEffect(
    () =>
      onOpenNowPlaying(() => {
        setTab(lyricsNow.current ? 'lyrics' : 'visualizer')
        setOpen('now')
      }),
    [], // eslint-disable-line react-hooks/exhaustive-deps
  )
  // While "now playing" is open the address bar holds the song's own address, and follows
  // the song as it changes: what is copied from there leads to the song, not to whatever
  // page lies under the player. Closed, the address is the page's again. (The address
  // alone is changed, with the browser's own call: the page under the player stays.)
  const under = useRef<string | null>(null)
  const songId = track?.id
  useEffect(() => {
    if (open === 'now' && songId) {
      if (under.current == null) under.current = window.location.pathname + window.location.search + window.location.hash
      const want = songPath(songId)
      if (window.location.pathname !== want) window.history.replaceState(window.history.state, '', want)
      if (!isSongPath(under.current)) addressLent(under.current)
      return
    }
    const was = under.current
    under.current = null
    if (was == null || !isSongPath(window.location.pathname)) return // never opened, or a link was followed: the address is another page's already
    // Arrived by a song's link: there is no page "under" it to go back to but the music home.
    if (isSongPath(was)) navigate('/music', { replace: true })
    else {
      window.history.replaceState(window.history.state, '', was)
      addressReturned()
    }
  }, [open, songId]) // eslint-disable-line react-hooks/exhaustive-deps
  // The address is lent to the browser's entry for the page. A link followed from "now
  // playing" (the artist's name, "Go to album") makes a new entry and leaves that one
  // behind: holding the song's address still, so Back led to the song's page, not to the
  // page that had been left, which was gone from the history. The entry is given its own
  // address back before anything new is put after it.
  useEffect(() => {
    if (open !== 'now') return
    const history = window.history
    const push = history.pushState
    history.pushState = function (...args: Parameters<History['pushState']>) {
      const was = under.current
      if (was != null && !isSongPath(was) && isSongPath(window.location.pathname)) {
        under.current = null
        history.replaceState(history.state, '', was)
        addressReturned()
      }
      return push.apply(history, args)
    }
    return () => {
      history.pushState = push
    }
  }, [open])
  // The bar going away with "now playing" open (the queue was cleared from inside it) is
  // a closing too: the address was left on the song that was no longer anywhere.
  useEffect(
    () => () => {
      const was = under.current
      under.current = null
      if (was == null || !isSongPath(window.location.pathname)) return
      if (isSongPath(was)) navigate('/music', { replace: true })
      else window.history.replaceState(window.history.state, '', was)
    },
    [], // eslint-disable-line react-hooks/exhaustive-deps
  )
  // And the page under it does not scroll: the wheel, a finger or the keyboard over the
  // lyrics or the picture moved the page behind them.
  useEffect(() => {
    if (open !== 'now') return
    const root = document.documentElement
    // The room the page's scrollbar takes is measured before it goes (music.css gives it back as padding).
    root.style.setProperty('--music-sbw', Math.max(0, window.innerWidth - root.clientWidth) + 'px')
    root.classList.add('music-now')
    return () => {
      root.classList.remove('music-now')
      root.style.removeProperty('--music-sbw')
    }
  }, [open])
  // Going to another page closes "now playing" (a link in it was followed); the queue
  // drawer stays, like the bar. Only a change of page: the bar coming into being is none
  // (a song's link opens "now playing" as the bar first appears, for somebody who had no
  // queue, and this closed it again at once).
  // (By the location itself, not its path: a link to the page that is already under the
  // player, the album's name on the album's own page, changes no path, and looked dead.)
  const pageWas = useRef(loc.key)
  useEffect(() => {
    if (pageWas.current === loc.key) return
    pageWas.current = loc.key
    setOpen((o) => (o === 'now' ? 'none' : o))
  }, [loc.key]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      // Escape over the big player's queue closes the queue: back to the big player.
      if (e.key === 'Escape' && open === 'now' && sheet === 'open') closeSheet()
      else if (e.key === 'Escape' && open !== 'none') setOpen('none')
      // Space plays and pauses on the music pages (and with the player open), unless
      // something that takes typing or pressing has the keyboard.
      if (e.key !== ' ' || e.repeat || !(open !== 'none' || loc.pathname.startsWith('/music'))) return
      const t = e.target as HTMLElement | null
      if (t?.closest('input, textarea, select, button, a, [contenteditable], [role="slider"], [role="tab"], [role="menu"], [role="dialog"] form')) return
      e.preventDefault()
      player.toggle()
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [open, loc.pathname, sheet]) // eslint-disable-line react-hooks/exhaustive-deps
  if (!track) return null
  const showNow = (t: NowTab) => {
    setTab(t)
    setOpen((o) => (o === 'now' && tab === t ? 'none' : 'now'))
  }
  const first: NowTab = track.lyrics ? 'lyrics' : 'visualizer'
  const repeatLabel = repeatSays(state.repeat)
  return (
    <>
      {/* Said to a screen reader when the song changes (beside the bar: it is under "now playing" while that is open). */}
      <div className="msr" role="status" aria-live="polite">
        {nowPlayingLine(track)}
      </div>
      {(open === 'now' || leaving === 'now') && (
        <NowPlaying
          track={track}
          state={state}
          tab={tab}
          onTab={setTab}
          onClose={() => setOpen('none')}
          closing={open !== 'now'}
          onSettings={(box) => setSettings((s) => (s ? null : { x: 0, y: 0, box }))}
          settingsOpen={!!settings}
          queue={open === 'now' ? sheet : 'none'}
          onQueue={() => setSheet((v) => (v === 'open' ? (animates() ? 'leaving' : 'none') : 'open'))}
          onQueueClose={closeSheet}
        />
      )}
      {(open === 'queue' || leaving === 'queue') && <QueueDrawer onClose={() => setOpen('none')} closing={open !== 'queue'} />}
      {/* Under "now playing" while it is open, which has the controls of its own: nothing of it takes the keyboard or is read then. */}
      <div className={'mbar' + (open === 'now' ? ' mbar--now' : '')} role="region" aria-label="Music player" inert={open === 'now' || undefined} aria-hidden={open === 'now' || undefined}>
        <div className="mbar__song">
          {/* The cover opens "now playing" and, whatever tab that is on, closes it: its arrow points the way it will go. */}
          <button type="button" className="mbar__cover" onClick={() => (open === 'now' ? setOpen('none') : showNow(first))} aria-label={open === 'now' ? 'Close now playing' : 'Now playing'} title={open === 'now' ? 'Close' : 'Now playing'} aria-expanded={open === 'now'}>
            <Cover art={track.art} size={60} />
            <span className="mbar__grow">
              <IconExpand size={22} />
            </span>
          </button>
          {/* On a narrow screen the names are one thing to press (their links are off there): "now playing". */}
          <div className="mbar__names" onClick={(e) => (e.target as HTMLElement).closest('a') == null && window.matchMedia?.('(max-width: 860px)').matches && showNow(first)}>
            <div className="mbar__title" title={track.title}>
              {track.title}
            </div>
            <div className="mbar__artist">
              <ArtistLinks track={track} />
            </div>
            {track.albumId && track.album && (
              <div className="mbar__album">
                <Link to={'/music/album/' + track.albumId}>{track.album}</Link>
              </div>
            )}
          </div>
          <HeartButton kind="track" id={track.id} loaded={track.favorite} className="mbar__like" />
        </div>

        <div className="mbar__middle">
          <Transport state={state} repeatLabel={repeatLabel} />
          <SeekLine />
        </div>

        <div className="mbar__rest">
          <button
            type="button"
            className={'mbar__quality' + (isHiRes(track) && !state.stream?.converted ? ' mbar__quality--hires' : '')}
            onClick={(e) => {
              const box = e.currentTarget.getBoundingClientRect()
              setSettings((s) => (s ? null : { x: box.right, y: box.top, box }))
            }}
            title="How this song is played"
            aria-haspopup="dialog"
            aria-expanded={!!settings}
          >
            {streamLabel(track, state)}
          </button>
          <button
            type="button"
            className="micon mbar__settings"
            onClick={(e) => {
              // Read now: by the time the change is worked out the press is over and has no button any more
              // (the second opening threw, and took the bar and the page with it).
              const box = e.currentTarget.getBoundingClientRect()
              setSettings((s) => (s ? null : { x: 0, y: 0, box }))
            }}
            aria-label="Playback settings"
            title="Playback settings"
            aria-expanded={!!settings}
          >
            <IconTune size={20} />
          </button>
          {track.lyrics && (
            <button type="button" className={'micon' + (open === 'now' && tab === 'lyrics' ? ' micon--on' : '')} onClick={() => showNow('lyrics')} aria-label="Lyrics" title="Lyrics" aria-pressed={open === 'now' && tab === 'lyrics'}>
              <IconLyrics size={20} />
            </button>
          )}
          <button type="button" className={'micon mbar__viz' + (open === 'now' && tab === 'visualizer' ? ' micon--on' : '')} onClick={() => showNow('visualizer')} aria-label="Visualizer" title="Visualizer" aria-pressed={open === 'now' && tab === 'visualizer'}>
            <IconSpectrum size={20} />
          </button>
          <button type="button" className={'micon' + (open === 'queue' ? ' micon--on' : '')} onClick={() => setOpen((o) => (o === 'queue' ? 'none' : 'queue'))} aria-label="Queue" title="Queue" aria-expanded={open === 'queue'}>
            <IconQueue size={22} />
          </button>
          <Volume />
          <button type="button" className="micon mbar__close" onClick={() => toast.show('Music stopped', undefined, { label: 'Undo', onSelect: player.close() })} aria-label="Stop and close the player" title="Stop and close the player">
            <IconClose size={20} />
          </button>
        </div>
        {state.error && (
          <div className="mbar__error" role="alert">
            {state.error}
            <button type="button" onClick={() => player.dismissError()} aria-label="Dismiss">
              <IconClose size={16} />
            </button>
          </div>
        )}
      </div>
      {settings && <PlaybackSettings at={settings} track={track} state={state} onClose={() => setSettings(null)} />}
    </>
  )
}

/** Shuffle, previous, play or pause, next, repeat. */
/**
 * What repeat is set to, in words. The button's name was what a press would do next
 * ("Repeat one" while everything repeated), and what it was set to was a colour and an
 * icon: nothing a screen reader says.
 */
export const repeatSays = (repeat: PlayerState['repeat']) => (repeat === 'off' ? 'Repeat: off' : repeat === 'all' ? 'Repeat: all songs' : 'Repeat: this song')

function Transport({ state, repeatLabel, large = false }: { state: PlayerState; repeatLabel: string; large?: boolean }) {
  const big = large ? 34 : 26
  return (
    <div className={'mbar__buttons' + (large ? ' mbar__buttons--large' : '')}>
      <button type="button" className={'micon' + (state.shuffle ? ' micon--on' : '')} onClick={() => player.setShuffle(!state.shuffle)} aria-pressed={state.shuffle} aria-label="Shuffle" title="Shuffle">
        <IconShuffle size={large ? 24 : 20} />
      </button>
      <button type="button" className="micon" onClick={() => player.previous()} aria-label="Previous" title="Previous">
        <IconSkipPrevious size={big} />
      </button>
      <button type="button" className="mbar__play" onClick={() => player.toggle()} aria-label={state.playing ? 'Pause' : 'Play'} title={state.playing ? 'Pause' : 'Play'} aria-busy={state.waiting}>
        {state.playing ? <IconPause size={big} /> : <IconPlay size={big} />}
      </button>
      <button type="button" className="micon" onClick={() => player.next()} aria-label="Next" title="Next">
        <IconSkipNext size={big} />
      </button>
      <button type="button" className={'micon' + (state.repeat !== 'off' ? ' micon--on' : '')} onClick={() => player.cycleRepeat()} aria-label={repeatLabel} title={repeatLabel}>
        {state.repeat === 'one' ? <IconRepeatOne size={large ? 24 : 20} /> : <IconRepeat size={large ? 24 : 20} />}
      </button>
    </div>
  )
}

/** A slider drawn as a line: dragged or pressed with the pointer, moved with the arrow keys. */
function Slider({ value, max, onChange, onCommit, label, text, step, className = '', wave }: { wave?: string; value: number; max: number; onChange?: (v: number | null) => void; onCommit: (v: number) => void; label: string; text: string; step: number; className?: string }) {
  const ref = useRef<HTMLDivElement>(null)
  const [drag, setDrag] = useState<number | null>(null)
  const shown = drag ?? value
  const at = (e: ReactPointerEvent) => {
    const box = ref.current!.getBoundingClientRect()
    return Math.max(0, Math.min(1, (e.clientX - box.left) / Math.max(1, box.width))) * max
  }
  const down = (e: ReactPointerEvent) => {
    // The main button only: a right-click on the line moved the song there, and where the
    // menu it opens takes the release, the line went on following the pointer.
    if (!(max > 0) || e.button > 0) return
    holdPointer(ref.current!, e.pointerId)
    const v = at(e)
    setDrag(v)
    onChange?.(v)
  }
  const move = (e: ReactPointerEvent) => {
    if (drag == null) return
    const v = at(e)
    setDrag(v)
    onChange?.(v)
  }
  const up = (e: ReactPointerEvent) => {
    if (drag == null) return
    const v = at(e)
    setDrag(null)
    onCommit(v)
  }
  const key = (e: ReactKeyboardEvent) => {
    // The keys of a slider: the arrows a step, Page Up and Down a tenth of the line,
    // Home and End its ends.
    const by = e.key === 'ArrowRight' || e.key === 'ArrowUp' ? step : e.key === 'ArrowLeft' || e.key === 'ArrowDown' ? -step : e.key === 'PageUp' ? max / 10 : e.key === 'PageDown' ? -max / 10 : 0
    const to = e.key === 'Home' ? 0 : e.key === 'End' ? max : by ? value + by : null
    if (to == null) return
    e.preventDefault()
    onCommit(Math.max(0, Math.min(max, to)))
  }
  const pct = max > 0 ? Math.max(0, Math.min(100, (shown / max) * 100)) : 0
  return (
    <div
      ref={ref}
      className={'mslider' + (wave != null ? ' mslider--wave' : '') + (drag != null ? ' mslider--drag' : '') + (className ? ' ' + className : '')}
      role="slider"
      tabIndex={0}
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={Math.round(max)}
      aria-valuenow={Math.round(shown)}
      aria-valuetext={text}
      onPointerDown={down}
      onPointerMove={move}
      onPointerUp={up}
      onPointerCancel={() => {
        setDrag(null)
        onChange?.(null)
      }}
      onKeyDown={key}
    >
      {wave != null ? (
        // The song's own shape in place of the line: all of it dim, and over that the
        // part that has played, cut off where the song is.
        <div className="mwave" aria-hidden="true">
          <svg viewBox={`0 0 ${WAVE_VIEW} 100`} preserveAspectRatio="none">
            <path d={wave} />
          </svg>
          <svg className="mwave__done" viewBox={`0 0 ${WAVE_VIEW} 100`} preserveAspectRatio="none" style={{ clipPath: `inset(0 ${(100 - pct).toFixed(2)}% 0 0)` }}>
            <path d={wave} />
          </svg>
        </div>
      ) : (
        <>
          <div className="mslider__line">
            <div className="mslider__fill" style={{ width: pct + '%' }} />
          </div>
          <div className="mslider__thumb" style={{ left: pct + '%' }} />
        </>
      )}
    </div>
  )
}

/** How wide the shape's drawing is, in its own units: a unit a bar. */
const WAVE_VIEW = WAVE_BARS

/**
 * How large a picture "now playing" asks for as its cover: the cover grows with the
 * window (the steps of --now in music.css), and a picture for a 560 px cover is soft at
 * twice that.
 */
export function nowCoverSize(width = window.innerWidth, height = window.innerHeight): number {
  if (width >= 3200 && height >= 1800) return 1200
  if (width >= 2160 && height >= 1200) return 840
  if (width >= 1720 && height >= 950) return 640
  return 520
}

/** How many times its drawn size "now playing" is in a window (the steps of --now in music.css). */
export function nowScale(width = window.innerWidth, height = window.innerHeight): number {
  if (width >= 3200 && height >= 1800) return 2.1
  if (width >= 2160 && height >= 1200) return 1.5
  if (width >= 1720 && height >= 950) return 1.15
  return 1
}

// Songs' shapes already read, by song (the last few): closing and opening "now playing"
// does not ask again.
const shapes = new Map<string, number[]>()
const SHAPES_KEPT = 40

/**
 * A song's shape as the path the seek line draws (undefined where the line is to stay
 * plain): asked of the server once a song, and until it is there, or where the file
 * gives none, a row of low bars that holds the shape's place at its size.
 */
function useWave(id: string, on: boolean): string | undefined {
  const [read, setRead] = useState<{ id: string; levels: number[] } | null>(() => (shapes.has(id) ? { id, levels: shapes.get(id)! } : null))
  useEffect(() => {
    if (!on) return
    const kept = shapes.get(id)
    if (kept) return setRead({ id, levels: kept })
    let gone = false
    music.waveform(id).then(
      (levels) => {
        shapes.set(id, levels)
        if (shapes.size > SHAPES_KEPT) shapes.delete(shapes.keys().next().value!)
        if (!gone) setRead({ id, levels })
      },
      () => {}, // none for this file: the low bars stay
    )
    return () => {
      gone = true
    }
  }, [id, on])
  // Another song's shape is never shown for this one.
  const levels = read?.id === id ? read.levels : null
  return useMemo(() => (on ? wavePath(waveBars(levels)) : undefined), [on, levels])
}

/** For tests: as a page that has read no shape yet. */
export function forgetShapes() {
  shapes.clear()
}

/** The time gone, the line to seek on (the song's shape, with wave), the song's length. */
function SeekLine({ wave }: { wave?: string }) {
  const { position, duration } = useProgress()
  // While the line is dragged the time at its left follows the pointer; the song is
  // moved once, when the pointer is let go.
  const [drag, setDrag] = useState<number | null>(null)
  const shown = drag ?? position
  return (
    <div className="mbar__seek">
      <span className="mbar__time">{clock(shown * 1000)}</span>
      <Slider
        value={position}
        max={duration}
        step={5}
        label="Seek"
        text={`${clock(shown * 1000)} of ${clock(duration * 1000)}`}
        wave={wave}
        onChange={setDrag}
        onCommit={(v) => {
          setDrag(null)
          player.seek(v)
        }}
      />
      <span className="mbar__time">{clock(duration * 1000)}</span>
    </div>
  )
}

function Volume() {
  const { volume, muted } = usePlayer()
  const shown = muted ? 0 : volume
  return (
    <div className="mbar__volume">
      <button type="button" className="micon" onClick={() => player.toggleMute()} aria-label={muted ? 'Unmute' : 'Mute'} title={muted ? 'Unmute' : 'Mute'}>
        {shown === 0 ? <IconVolumeOff size={20} /> : <IconVolume size={20} />}
      </button>
      <Slider value={shown * 100} max={100} step={5} label="Volume" text={Math.round(shown * 100) + '%'} onChange={(v) => v != null && player.setVolume(v / 100)} onCommit={(v) => player.setVolume(v / 100)} className="mslider--volume" />
    </div>
  )
}

// ---- how the sound is played ----

const kHz = (rate: number) => (Number.isInteger(rate / 1000) ? String(rate / 1000) : (rate / 1000).toFixed(1)) + ' kHz'

/** The settings of the sound, and what is happening to the song that plays. */
function PlaybackSettings({ at, track, state, onClose }: { at: MenuAt; track: MusicTrack; state: PlayerState; onClose: () => void }) {
  const prefs = usePrefs()
  const out = player.outputRate()
  const gain = levelGain(track, prefs.levelling, inAlbumRun(state.queue, state.queue.index))
  const joins = player.joins()
  const memory = player.memory()
  const converted = state.stream?.converted
  // The equalizer has a page of its own in here (it would make this one too tall).
  const [page, setPage] = useState<'main' | 'eq'>('main')
  if (page === 'eq')
    return (
      <FloatingMenu at={at} onClose={onClose} wide>
        <div className="mset" role="dialog" aria-label="Equalizer">
          <EqSettings rate={out} active={player.eqActive()} onBack={() => setPage('main')} />
        </div>
      </FloatingMenu>
    )
  const eqOn = prefs.eq.on && prefs.eq.filters.length > 0
  return (
    <FloatingMenu at={at} onClose={onClose} wide>
      <div className="mset" role="dialog" aria-label="Playback settings">
        <h3>Streaming quality</h3>
        <div className="mset__options" role="radiogroup" aria-label="Streaming quality">
          {QUALITIES.map((q) => (
            <button key={q.id} type="button" role="radio" aria-checked={prefs.quality === q.id} className={prefs.quality === q.id ? 'on' : ''} onClick={() => musicPrefs.set({ quality: q.id })}>
              <b>{q.label}</b>
              <span>{q.hint}</span>
            </button>
          ))}
        </div>
        <h3>Volume levelling</h3>
        <div className="mset__options" role="radiogroup" aria-label="Volume levelling">
          {LEVELLINGS.map((l) => (
            <button key={l.id} type="button" role="radio" aria-checked={prefs.levelling === l.id} className={prefs.levelling === l.id ? 'on' : ''} onClick={() => musicPrefs.set({ levelling: l.id })}>
              <b>{l.label}</b>
              <span>{l.hint}</span>
            </button>
          ))}
        </div>
        <label className="mset__switch">
          <span>
            <b>Gapless albums</b>
            <small>Songs that run into each other on an album are joined without a gap.</small>
          </span>
          <input type="checkbox" checked={prefs.gapless} onChange={(e) => musicPrefs.set({ gapless: e.target.checked })} />
        </label>
        <label className="mset__switch">
          <span>
            <b>Waveform</b>
            <small>In "now playing", the line to seek on is drawn as the song's own shape.</small>
          </span>
          <input type="checkbox" checked={prefs.waveform} onChange={(e) => musicPrefs.set({ waveform: e.target.checked })} />
        </label>
        <button type="button" className="mset__go" onClick={() => setPage('eq')}>
          <span>
            <b>Equalizer</b>
            <small>{eqOn ? eqName(prefs.eq) : 'Off. Corrects what a pair of headphones does to the sound.'}</small>
          </span>
          <span aria-hidden="true">›</span>
        </button>
        <h3>This song</h3>
        <dl className="mset__facts">
          <dt>File</dt>
          <dd>{qualityLabel(track)}</dd>
          <dt>Sent as</dt>
          <dd>{converted ? (converted.codec === 'flac' ? 'FLAC, 16-bit (converted)' : `${codecName({ codec: converted.codec, container: converted.codec })}, ${converted.kbps} kbit/s (converted${state.stream?.lighter ? ': slow connection' : ''})`) : 'The file itself'}</dd>
          {out != null && (
            <>
              <dt>Output</dt>
              <dd>
                {kHz(out)}
                {(track.sampleRate ?? 0) > out && !converted && <small>This song is {kHz(track.sampleRate!)}. Your system's sound output is set lower, so it is converted on the way out.</small>}
              </dd>
            </>
          )}
          <dt>Equalizer</dt>
          <dd>{eqFact(prefs.eq, player.eqActive())}</dd>
          <dt>Levelling</dt>
          <dd>{prefs.levelling === 'off' ? 'Off' : track.loudness == null && track.gainTrack == null ? 'Not measured yet' : `${gain > 0 ? '+' : ''}${gain.toFixed(1)} dB`}</dd>
          {memory.songs > 0 && (
            <>
              <dt>In memory</dt>
              <dd>
                {memory.songs === 1 ? 'One song' : `${memory.songs} songs`}, {Math.round(memory.bytes / (1024 * 1024))} MB
                <small>Decoded so that this album's songs join without a gap. A song is let go when it is no longer playing or next.</small>
              </dd>
            </>
          )}
          {joins.exactJoins + joins.clockJoins + joins.plainJoins > 0 && (
            <>
              <dt>Joins</dt>
              <dd>
                {joins.exactJoins} exact, {joins.clockJoins} timed, {joins.plainJoins} plain
              </dd>
            </>
          )}
        </dl>
      </div>
    </FloatingMenu>
  )
}

// ---- the queue ----

function QueueList({ scale = 1 }: { scale?: number }) {
  // The queue and whether it plays: nothing else of the player draws the list again.
  const { tracks, index } = usePlayerPart((s) => s.queue)
  const playing = usePlaying()
  const box = useRef<HTMLDivElement | null>(null)
  const reorder = useReorder(tracks.length, (from, to) => player.move(from, to), '.qrow')
  // An open menu is one entry's: remembered with the song it was opened on, and closed
  // when that place of the queue holds something else (an entry moved or taken out).
  const [menu, setMenu] = useState<{ index: number; track: MusicTrack; at: MenuAt } | null>(null)
  const [saving, setSaving] = useState(false)
  // Opened on the song that is playing, not at the top of a long queue.
  // (The list's own scroll and nothing else: scrollIntoView also moves whatever else can
  // scroll around the list, and "now playing" can, by the 60 px its blurred backdrop
  // reaches past it: on a phone the song over the queue slid out of the top.)
  useLayoutEffect(() => {
    const list = box.current
    const row = list?.querySelector<HTMLElement>('.qrow--current')
    if (!list || !row) return
    const at = row.getBoundingClientRect()
    list.scrollTop += at.top - list.getBoundingClientRect().top - (list.clientHeight - at.height) / 2
  }, [])
  const left = tracks.slice(index + 1).reduce((ms, t) => ms + t.durationMs, 0)
  const menuTrack = menu && tracks[menu.index] === menu.track ? menu.track : null
  useEffect(() => {
    if (menu && !menuTrack) setMenu(null)
  }, [menu, menuTrack])
  return (
    <>
      <div className="mqueue__head">
        <b>Queue</b>
        <span>
          {tracks.length} {tracks.length === 1 ? 'song' : 'songs'}
          {left > 0 && ` · ${longDuration(left)} left`}
        </span>
        <button type="button" className="micon" onClick={() => setSaving(true)} aria-label="Save the queue as a playlist" title="Save as playlist">
          <IconPlaylistAdd size={20} />
        </button>
        <button type="button" className="link-brand" onClick={() => player.clear()}>
          Clear
        </button>
      </div>
      <div
        className={'mqueue__list' + (reorder.dragging != null ? ' mqueue__list--dragging' : '')}
        ref={(el) => {
          box.current = el
          reorder.listRef(el)
        }}
      >
        {tracks.map((t, i) => (
          <div
            key={entryKey(t)}
            className={'qrow' + (i === index ? ' qrow--current' : '') + (i < index ? ' qrow--played' : '') + (menu?.index === i ? ' qrow--open' : '') + reorder.rowClass(i)}
            onClick={() => (i === index ? player.toggle() : player.jump(i))}
            aria-current={i === index ? 'true' : undefined}
            onContextMenu={(e) => {
              e.preventDefault()
              setMenu({ index: i, track: t, at: { x: e.clientX, y: e.clientY } })
            }}
          >
            <button type="button" className="qrow__grip" data-reorder-handle aria-label={'Move ' + t.title} title="Drag to move" {...reorder.handle(i)}>
              <IconDrag size={18} />
            </button>
            {/* The row's own press, for the keyboard (as a song list's number is): a row
                is no button, and its song could be moved and removed with the keys, and
                not played. */}
            <button type="button" className="qrow__art" aria-label={(i === index && playing ? 'Pause ' : 'Play ') + t.title}>
              <Cover art={t.art} size={Math.round(40 * scale)} />
              {i === index && (
                <span className="qrow__eq">
                  <Equalizer moving={playing} />
                </span>
              )}
            </button>
            <span className="qrow__main">
              <span className="qrow__title">{t.title}</span>
              <span className="qrow__artist">{t.artist}</span>
            </span>
            <span className="qrow__time">{clock(t.durationMs)}</span>
            <span className="qrow__menu" onClick={(e) => e.stopPropagation()}>
              <MoreButton
                label={'More for ' + t.title}
                open={menu?.index === i}
                onClick={(e) => {
                  const b = e.currentTarget.getBoundingClientRect()
                  setMenu(menu?.index === i ? null : { index: i, track: t, at: { x: b.right, y: b.bottom, box: b } })
                }}
              />
            </span>
          </div>
        ))}
      </div>
      {menu && menuTrack && (
        <SongsMenu
          at={menu.at}
          onClose={() => setMenu(null)}
          tracks={async () => [menuTrack]}
          single={menuTrack}
          extra={[
            ...(menu.index > index + 1 ? [{ label: 'Move to next', onSelect: () => player.move(menu.index, index + 1) }] : []),
            ...(menu.index < tracks.length - 1 ? [{ label: 'Move to the end', onSelect: () => player.move(menu.index, tracks.length - 1) }] : []),
            { label: 'Remove from the queue', onSelect: () => player.remove(menu.index), danger: true },
          ]}
        />
      )}
      {saving && (
        <NameDialog
          title="Save the queue as a playlist"
          action="Save"
          onClose={() => setSaving(false)}
          onSubmit={async (name) => {
            const made = await music.createPlaylist(name, tracks.map((t) => t.id))
            playlistsChanged()
            toast.show(`Saved as ${made.name}`)
          }}
        />
      )}
    </>
  )
}

function QueueDrawer({ onClose, closing = false }: { onClose: () => void; closing?: boolean }) {
  // Beside the page, not over all of it: the keyboard goes in and comes back, and is not held.
  const drawer = useRef<HTMLElement>(null)
  useKeyboardInside(drawer, { open: !closing })
  return (
    <aside ref={drawer} className={'mqueue' + (closing ? ' mqueue--closing' : '')} aria-label="Queue" aria-hidden={closing || undefined}>
      <button type="button" className="micon mqueue__close" onClick={onClose} aria-label="Close the queue">
        <IconClose size={20} />
      </button>
      <QueueList />
    </aside>
  )
}

// ---- now playing ----

function NowPlaying({
  track,
  state,
  tab,
  onTab,
  onClose,
  closing = false,
  onSettings,
  settingsOpen = false,
  queue = 'none',
  onQueue,
  onQueueClose,
}: {
  track: MusicTrack
  state: PlayerState
  tab: NowTab
  onTab: (t: NowTab) => void
  onClose: () => void
  closing?: boolean
  onSettings?: (box: DOMRect) => void
  settingsOpen?: boolean
  /** The queue over the big player: open, on its way out, or not there. */
  queue?: 'none' | 'open' | 'leaving'
  onQueue?: () => void
  onQueueClose?: () => void
}) {
  const art = music.artUrl(track.art, 640)
  const [menu, setMenu] = useState<MenuAt | null>(null)
  const repeatLabel = repeatSays(state.repeat)
  // The line to seek on drawn as the song's shape (a setting of this browser's).
  const shaped = usePrefs().waveform
  const wave = useWave(track.id, shaped)
  // The visualizer taking the whole of "now playing", the song a line under it.
  const [wide, setWide] = useState(false)
  const tabs: [NowTab, string, typeof IconLyrics][] = [
    ['lyrics', 'Lyrics', IconLyrics],
    ['visualizer', 'Visualizer', IconSpectrum],
  ]
  const filled = wide && tab === 'visualizer'
  // It lies over the whole page: the keyboard is in it while it is open.
  const panel = useRef<HTMLDivElement>(null)
  useKeyboardInside(panel, { open: !closing, hold: true })
  // The queue over it takes the keyboard while it is open (what lies under it is inert),
  // and gives it back to the Queue button when it closes.
  const sheetOpen = queue === 'open'
  const queueButton = useRef<HTMLButtonElement>(null)
  const sheetClose = useRef<HTMLButtonElement>(null)
  const sheetWas = useRef(false)
  useEffect(() => {
    if (sheetOpen) sheetClose.current?.focus({ preventScroll: true })
    else if (sheetWas.current) queueButton.current?.focus({ preventScroll: true })
    sheetWas.current = sheetOpen
  }, [sheetOpen])
  return (
    <div ref={panel} className={'mnow' + (closing ? ' mnow--closing' : '') + (filled ? ' mnow--wide' : '')} role="dialog" aria-label="Now playing" aria-hidden={closing || undefined}>
      {art && <div className="mnow__back" key={art} style={{ backgroundImage: `url("${art}")` }} />}
      <div className="mnow__shade" />
      <button type="button" className="micon mnow__close" onClick={onClose} aria-label="Close" inert={sheetOpen || undefined}>
        <IconClose size={26} />
      </button>
      <div className="mnow__body" inert={sheetOpen || undefined}>
        <div className={'mnow__song' + (shaped ? ' mnow__song--wave' : '')}>
          <Cover art={track.art} size={nowCoverSize()} className="mnow__cover" key={track.art ?? track.id} />
          <div className="mnow__title">{track.title}</div>
          <div className="mnow__artist">
            <ArtistLinks track={track} />
          </div>
          {track.albumId && track.album && (
            <div className="mnow__album">
              <Link to={'/music/album/' + track.albumId}>{track.album}</Link>
              {track.year ? ` · ${track.year}` : ''}
            </div>
          )}
          <div className="mnow__facts">
            <span className={'mbar__quality' + (isHiRes(track) && !state.stream?.converted ? ' mbar__quality--hires' : '')}>{streamLabel(track, state)}</span>
            <HeartButton kind="track" id={track.id} loaded={track.favorite} />
            <MoreButton label={'More for ' + track.title} open={!!menu} onClick={(e) => setMenu(menu ? null : { x: 0, y: 0, box: e.currentTarget.getBoundingClientRect() })} />
          </div>
          {/* The bar's place is this one's while it is open: the controls are its own. The
              song's shape is the one line to seek on (the plain line where the shape is
              turned off); the bar's line was a second one under it. */}
          <div className="mnow__controls">
            <SeekLine wave={wave} />
            <Transport state={state} repeatLabel={repeatLabel} large />
            <div className="mnow__tools">
              <Volume />
              {onSettings && (
                <button type="button" className="micon" onClick={(e) => onSettings(e.currentTarget.getBoundingClientRect())} aria-label="Playback settings" title="Playback settings" aria-expanded={settingsOpen}>
                  <IconTune size={22} />
                </button>
              )}
              {onQueue && (
                <button ref={queueButton} type="button" className={'micon' + (sheetOpen ? ' micon--on' : '')} onClick={onQueue} aria-label="Queue" title="Queue" aria-expanded={sheetOpen}>
                  <IconQueue size={22} />
                </button>
              )}
            </div>
            {state.error && (
              <div className="mbar__error mnow__error" role="alert">
                {state.error}
                <button type="button" onClick={() => player.dismissError()} aria-label="Dismiss">
                  <IconClose size={16} />
                </button>
              </div>
            )}
          </div>
        </div>
        <div className="mnow__side">
          {/* What is beside the song fills its panel; it is chosen from a few icons in the panel's corner. */}
          <div className="mnow__panel" key={tab} role="tabpanel" id="mnow-tabpanel" aria-labelledby={'mnow-tab-' + tab}>
            {tab === 'lyrics' && <LyricsView track={track} />}
            {tab === 'visualizer' && <VisualizerPanel wide={wide} onWide={setWide} caption={filled ? `${track.title} · ${track.artist}` : undefined} />}
          </div>
          <div className="mnow__switch" role="tablist" aria-label="Beside the song" onKeyDown={(e) => tabStripKeys(e, (i) => onTab(tabs[i][0]))}>
            {tabs.map(([id, label, Icon]) => (
              <button key={id} type="button" role="tab" id={'mnow-tab-' + id} aria-controls="mnow-tabpanel" aria-selected={tab === id} tabIndex={tab === id ? 0 : -1} aria-label={label} title={label} className={tab === id ? 'on' : ''} onClick={() => onTab(id)}>
                <Icon size={22} />
              </button>
            ))}
          </div>
        </div>
      </div>
      {/* The queue, risen over the big player (the same queue as the bar's drawer). */}
      {queue !== 'none' && (
        <section className={'mnow__sheet' + (queue === 'leaving' ? ' mnow__sheet--closing' : '')} aria-label="Queue" aria-hidden={queue === 'leaving' || undefined}>
          <button ref={sheetClose} type="button" className="micon mnow__sheetclose" onClick={onQueueClose} aria-label="Close the queue" title="Back to the player">
            <IconChevronRight size={28} />
          </button>
          <div className="mnow__queue">
            <QueueList scale={nowScale()} />
          </div>
        </section>
      )}
      {menu && <SongsMenu at={menu} onClose={() => setMenu(null)} tracks={async () => [track]} single={track} />}
    </div>
  )
}

/**
 * One line of the words. Kept apart and remembered: the view is drawn again several
 * times a second while a song plays, and only the line being sung and the one before it
 * change between two of those; every line was made anew each time, which for long
 * lyrics is thousands of elements a draw. `on`: the line being sung.
 */
/** How often a line of lyrics has been drawn (for the test that it is not drawn for nothing). */
export const lyricDraws = { count: 0 }

const LyricLine = memo(function LyricLine({ index, ms, text, synced, on }: { index: number; ms: number; text: string; synced: boolean; on: boolean }) {
  lyricDraws.count++
  if (!synced) return <p className="mlyrics__line">{text || ' '}</p>
  return (
    <button type="button" data-line={index} className={'mlyrics__line' + (on ? ' on' : '')} aria-current={on ? 'true' : undefined} onClick={() => player.seek(ms / 1000)}>
      {text || '♪'}
    </button>
  )
})

/**
 * A song's words. Synced lyrics follow the song: the line being sung is bright and kept
 * in the middle, and a press on a line goes to it. Scrolling by hand is left alone for a
 * few seconds before the view follows the song again.
 */
function LyricsView({ track }: { track: MusicTrack }) {
  const lyrics = useAsync(track.lyrics ? 'music-lyrics:' + track.id : null, () => music.lyrics(track.id), [track.id], 300_000)
  const { position } = useProgress()
  const box = useRef<HTMLDivElement>(null)
  const handsOff = useRef(0)
  const lines = lyrics.data?.lines ?? []
  const synced = !!lyrics.data?.synced
  // A line lights up a moment before it is sung, as the eye reads ahead of the ear.
  const active = synced ? lyricIndexAt(lines, position * 1000 + 250) : -1
  useEffect(() => {
    const el = box.current
    if (!el || active < 0 || Date.now() < handsOff.current) return
    const line = el.querySelector<HTMLElement>(`[data-line="${active}"]`)
    if (!line) return
    el.scrollTo({ top: line.offsetTop - el.clientHeight / 2 + line.clientHeight / 2, behavior: animates() ? 'smooth' : 'auto' })
  }, [active])
  // Another song: from the top. (Not when the view is only drawn again for the same song,
  // coming back from the queue or opening "now playing" again: it went to the line being
  // sung, and then here to the top, where it stayed until the next line began.)
  const shown = useRef(track.id)
  useEffect(() => {
    if (shown.current === track.id) return
    shown.current = track.id
    box.current?.scrollTo({ top: 0 })
    handsOff.current = 0
  }, [track.id])
  const touched = () => {
    handsOff.current = Date.now() + 4000
  }
  if (!track.lyrics)
    return (
      <div className="mlyrics mlyrics--none">
        <Empty small icon={<IconLyrics size={30} />} title="No lyrics for this song">
          A file named like the song, ending in .lrc or .txt, beside it in the music folder gives it some.
        </Empty>
      </div>
    )
  if (lyrics.loading && !lyrics.data) return <div className="mlyrics mlyrics--none" aria-busy="true" />
  // Not read: why (the server's words and reference), and a way to ask again; it said only
  // "could not be read" until the song changed (audit 2026-12-20 WP-18).
  if (!lines.length && lyrics.error)
    return (
      <div className="mlyrics mlyrics--none" role="alert">
        <p>
          The lyrics could not be read. <Said text={lyrics.error} />
        </p>
        <button type="button" className="btn btn--ghost" onClick={() => void lyrics.reload()}>
          Try again
        </button>
      </div>
    )
  if (!lines.length) return <div className="mlyrics mlyrics--none">No lyrics for this song.</div>
  return (
    <div className={'mlyrics' + (synced ? ' mlyrics--synced' : '')} ref={box} onWheel={touched} onTouchMove={touched}>
      {lines.map((l, i) => (
        <LyricLine key={i} index={i} ms={l.ms} text={l.text} synced={synced} on={synced && i === active} />
      ))}
      {lyrics.data?.cut && <p className="mlyrics__from">The lyrics go on: only the start is shown.</p>}
      {/* Not the song's own: said, with where they are from. */}
      {lyrics.data?.source === 'online' && <p className="mlyrics__from">Lyrics from lrclib.net</p>}
    </div>
  )
}
