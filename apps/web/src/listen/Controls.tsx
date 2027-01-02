// The player's controls, as the bar and the page of what is playing have them: the line
// with its chapters, ten seconds back, play, thirty on, the speed, the sleep timer.
import { useEffect, useState } from 'react'
import type { ListenItemPage } from '../api/listen'
import { IconAdd, IconForward30, IconList, IconMoon, IconPause, IconPlay, IconReplay10, IconVolume, IconVolumeOff } from '../components/Icons'
import { FloatingMenu, useMenu } from '../music/Menus'
import { Slider } from '../music/Slider'
import { toast } from '../music/toast'
import { AHEAD_MS, BACK_MS, chapterIn, listenPlayer, SPEEDS, usualSpeed, type ListenState, type Sleep } from './player'
import { clock, speedText } from './text'
import { useListenProgress } from './useListen'

/** Above this many, marks on a line are a smear. */
const MARKS = 80

/** The line it is moved on, with a gap where a chapter begins, and the time on both sides. */
export function SeekLine({ item, speed }: { item: ListenItemPage; speed: number }) {
  const { positionMs, lengthMs } = useListenProgress()
  const [at, setAt] = useState<number | null>(null)
  const shown = at ?? positionMs
  const marks = item.chapters.length > 1 && item.chapters.length <= MARKS && lengthMs > 0 ? item.chapters.filter((c) => c.startMs > 0 && c.startMs < lengthMs) : []
  const chapter = at != null ? item.chapters[chapterIn(item, at)]?.title : undefined
  // (What is left, at the speed it is heard at: that is how long it will take.)
  const left = Math.max(0, lengthMs - shown) / speed
  return (
    <div className="lseek">
      <span className="lseek__time">{clock(shown)}</span>
      <div className="lseek__line">
        {at != null && lengthMs > 0 && (
          <span className="lseek__tip" style={{ left: `${(at / lengthMs) * 100}%` }}>
            {clock(at)}
            {chapter && <i>{chapter}</i>}
          </span>
        )}
        <Slider value={positionMs} max={lengthMs} onChange={setAt} onCommit={(v) => (setAt(null), listenPlayer.seek(v))} label="Where it is" text={`${clock(shown)} of ${clock(lengthMs)}`} step={BACK_MS}>
          {marks.map((c, i) => (
            <span key={i} className="lseek__mark" style={{ left: `${(c.startMs / lengthMs) * 100}%` }} />
          ))}
        </Slider>
      </div>
      <span className="lseek__time lseek__time--left">{lengthMs > 0 ? '-' + clock(left) : ''}</span>
    </div>
  )
}

export function Buttons({ state, large = false }: { state: ListenState; large?: boolean }) {
  return (
    <div className={'lbtns' + (large ? ' lbtns--large' : '')}>
      <button type="button" className="lbtn lbtn--back" onClick={() => listenPlayer.skip(-BACK_MS)} aria-label="Back 10 seconds" title="Back 10 seconds">
        <IconReplay10 size={large ? 38 : 28} />
      </button>
      <button type="button" className="mbar__play" onClick={() => listenPlayer.toggle()} aria-label={state.playing ? 'Pause' : 'Play'} title={state.playing ? 'Pause' : 'Play'} aria-busy={state.waiting || undefined}>
        {state.playing ? <IconPause size={large ? 34 : 26} /> : <IconPlay size={large ? 34 : 26} />}
      </button>
      <button type="button" className="lbtn" onClick={() => listenPlayer.skip(AHEAD_MS)} aria-label="Forward 30 seconds" title="Forward 30 seconds">
        <IconForward30 size={large ? 38 : 28} />
      </button>
    </div>
  )
}

/** How fast it is heard: the usual ones to press, and a twentieth more or less. */
export function SpeedButton({ state }: { state: ListenState }) {
  const menu = useMenu()
  const item = state.item
  const usual = usualSpeed()
  return (
    <>
      <button type="button" className={'lbtn lbtn--speed' + (state.speed !== 1 ? ' lbtn--on' : '')} onClick={menu.toggle} aria-label={`Speed: ${speedText(state.speed)}`} title="Speed" aria-haspopup="dialog" aria-expanded={!!menu.at}>
        {speedText(state.speed)}
      </button>
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close} wide>
          <div className="lspeed">
            <div className="lspeed__now">
              <button type="button" onClick={() => listenPlayer.setSpeed(state.speed - 0.05)} disabled={state.speed <= 0.5} aria-label="Slower">
                <span aria-hidden="true">−</span>
              </button>
              <b aria-live="polite">{speedText(state.speed)}</b>
              <button type="button" onClick={() => listenPlayer.setSpeed(state.speed + 0.05)} disabled={state.speed >= 3.5} aria-label="Faster">
                <IconAdd size={22} />
              </button>
            </div>
            <div className="lspeed__all">
              {SPEEDS.map((s) => (
                <button key={s} type="button" className={s === state.speed ? 'on' : ''} aria-pressed={s === state.speed} onClick={() => listenPlayer.setSpeed(s)}>
                  {speedText(s)}
                </button>
              ))}
            </div>
            <p className="lspeed__say">
              For {item?.kind === 'book' ? 'this book' : (item?.showTitle ?? 'this podcast')}.{' '}
              {state.speed !== usual ? (
                <button
                  type="button"
                  className="link-brand"
                  onClick={() => {
                    listenPlayer.setUsualSpeed(state.speed)
                    menu.close()
                    toast.show(`${speedText(state.speed)} is your usual speed on this device`)
                  }}
                >
                  Make it my usual speed
                </button>
              ) : (
                'Your usual speed on this device.'
              )}
            </p>
          </div>
        </FloatingMenu>
      )}
    </>
  )
}

const SLEEPS = [5, 10, 15, 30, 45, 60]

/** Stops it by itself: after some minutes, at the end of the chapter, at its end. */
export function SleepButton({ state }: { state: ListenState }) {
  const menu = useMenu()
  const s = state.sleep
  const left = useLeft(s)
  const says = s == null ? 'Sleep timer' : s.kind === 'time' ? `Stops in ${left}` : s.kind === 'chapter' ? 'Stops at the end of this chapter' : 'Stops at the end'
  const set = (sleep: Sleep | null) => {
    listenPlayer.setSleep(sleep)
    menu.close()
  }
  const chapters = (state.item?.chapters.length ?? 0) > 1
  return (
    <>
      <button type="button" className={'lbtn lbtn--sleep' + (s ? ' lbtn--on' : '')} onClick={menu.toggle} aria-label={says} title={says} aria-haspopup="menu" aria-expanded={!!menu.at}>
        <IconMoon size={22} />
        {s && <span>{s.kind === 'time' ? left : s.kind === 'chapter' ? 'Chapter' : 'End'}</span>}
      </button>
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close}>
          <div className="mmenu__note">{s ? says + '.' : 'Stop playing after'}</div>
          {s && (
            <button type="button" role="menuitem" onClick={() => set(null)}>
              Turn the timer off
            </button>
          )}
          {s?.kind === 'time' && (
            <button type="button" role="menuitem" onClick={() => set({ kind: 'time', until: s.until + 5 * 60_000 })}>
              5 minutes more
            </button>
          )}
          {s && <div className="mmenu__line" role="separator" />}
          {SLEEPS.map((m) => (
            <button key={m} type="button" role="menuitem" onClick={() => set({ kind: 'time', until: Date.now() + m * 60_000 })}>
              {m} minutes
            </button>
          ))}
          {chapters && (
            <button type="button" role="menuitem" onClick={() => set({ kind: 'chapter' })}>
              The end of this chapter
            </button>
          )}
          <button type="button" role="menuitem" onClick={() => set({ kind: 'end' })}>
            The end of {state.item?.kind === 'book' ? 'the book' : 'this episode'}
          </button>
        </FloatingMenu>
      )}
    </>
  )
}

/** What the timer has left, each second. */
function useLeft(s: Sleep | null): string {
  const [, again] = useState(0)
  const until = s?.kind === 'time' ? s.until : 0
  useEffect(() => {
    if (!until) return
    const t = setInterval(() => again((n) => n + 1), 1000)
    return () => clearInterval(t)
  }, [until])
  return until ? clock(Math.max(0, until - Date.now()) + 999) : ''
}

/** Its chapters, from the bar: where it is now, and a press to go. */
export function ChaptersButton({ item }: { item: ListenItemPage }) {
  const menu = useMenu()
  if (item.chapters.length < 2) return null
  return (
    <>
      <button type="button" className="micon" onClick={menu.toggle} aria-label="Chapters" title="Chapters" aria-haspopup="menu" aria-expanded={!!menu.at}>
        <IconList size={22} />
      </button>
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close} wide>
          <Chapters item={item} onGo={menu.close} menu />
        </FloatingMenu>
      )}
    </>
  )
}

/** The chapters of what is in the player, the one it is in marked. */
export function Chapters({ item, onGo, menu = false }: { item: ListenItemPage; onGo?: () => void; menu?: boolean }) {
  const { positionMs, lengthMs } = useListenProgress()
  return <ChapterList item={item} now={chapterIn(item, positionMs)} lengthMs={lengthMs} menu={menu} onPick={(ms) => (listenPlayer.play(item.id, ms), onGo?.())} />
}

export function ChapterList({ item, now, lengthMs, onPick, menu = false }: { item: Pick<ListenItemPage, 'chapters'>; now: number; lengthMs: number; onPick: (ms: number) => void; menu?: boolean }) {
  return (
    <ol className={'lchap' + (menu ? ' lchap--menu' : '')}>
      {item.chapters.map((c, i) => {
        const long = (item.chapters[i + 1]?.startMs ?? lengthMs) - c.startMs
        return (
          <li key={i}>
            <button type="button" role={menu ? 'menuitem' : undefined} className={i === now ? 'on' : ''} aria-current={i === now || undefined} onClick={() => onPick(c.startMs)}>
              <span className="lchap__n">{i + 1}</span>
              <span className="lchap__name">{c.title || `Chapter ${i + 1}`}</span>
              <span className="lchap__long">{long > 0 ? clock(long) : ''}</span>
            </button>
          </li>
        )
      })}
    </ol>
  )
}

export function VolumeLine({ state }: { state: ListenState }) {
  const silent = state.muted || state.volume === 0
  return (
    <div className="mbar__volume">
      <button type="button" className="micon" onClick={() => listenPlayer.toggleMute()} aria-label={silent ? 'Sound on' : 'Mute'} title={silent ? 'Sound on' : 'Mute'}>
        {silent ? <IconVolumeOff size={20} /> : <IconVolume size={20} />}
      </button>
      <Slider className="mslider--volume" value={silent ? 0 : state.volume} max={1} onChange={(v) => v != null && listenPlayer.setVolume(v)} onCommit={(v) => listenPlayer.setVolume(v)} label="Volume" text={`${Math.round((silent ? 0 : state.volume) * 100)}%`} step={0.05} />
    </div>
  )
}
