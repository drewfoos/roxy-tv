import { useLayoutEffect, useRef } from 'react'
import type { MediaStream } from '../api/types'
import { IconCheckCircle } from '../components/Icons'
import type { ChapterMark } from './chapters'
import { fmt, trackLabel } from './format'
import { delayLabel } from './subOffset'
import { resolutionLabel, type QualityStep } from './stream'

/** Quality choices (Crunchyroll's gear): the file itself, or a server H.264 encode at a height. */
export type Quality = 'original' | QualityStep

/**
 * Audio and Subtitles/CC side by side; "None" turns subtitles off. Under the subtitles,
 * while one is shown, its timing: a tenth of a second earlier or later a press
 * ([onSubDelay] with -1 or 1), back to none by the figure (null).
 */
export function TracksPanel({ audioTracks, audioIndex, onAudio, subTracks, subIndex, subsOn, onSub, subDelay = 0, onSubDelay }: {
  audioTracks: MediaStream[]
  audioIndex: number | null
  onAudio: (index: number) => void
  subTracks: MediaStream[]
  subIndex: number | null
  subsOn: boolean
  onSub: (index: number | null) => void
  subDelay?: number
  onSubDelay?: (steps: -1 | 1 | null) => void
}) {
  return (
    <div className="panel panel--tracks">
      <div className="panel__col">
        <div className="panel__head">Audio</div>
        <div className="panel__list">
          {audioTracks.map((t) => (
            <button key={t.index} className={'panel__row' + (t.index === audioIndex ? ' panel__row--on' : '')} onClick={() => onAudio(t.index)}>
              <span>{trackLabel(t)}</span>
              {t.index === audioIndex && <IconCheckCircle size={22} />}
            </button>
          ))}
        </div>
      </div>
      <div className="panel__col">
        <div className="panel__head">Subtitles/CC</div>
        <div className="panel__list">
          {subTracks.map((t) => (
            <button key={t.index} className={'panel__row' + (subsOn && t.index === subIndex ? ' panel__row--on' : '')} onClick={() => onSub(t.index)}>
              <span>{trackLabel(t)}</span>
              {subsOn && t.index === subIndex && <IconCheckCircle size={22} />}
            </button>
          ))}
          <button className={'panel__row' + (!subsOn ? ' panel__row--on' : '')} onClick={() => onSub(null)}>
            <span>None</span>
            {!subsOn && <IconCheckCircle size={22} />}
          </button>
        </div>
        {subsOn && subIndex != null && onSubDelay && (
          <div className="panel__delay">
            <span className="panel__delay-name">Timing</span>
            <button onClick={() => onSubDelay(-1)} aria-label="Subtitles earlier" title="Earlier (Z)">
              −
            </button>
            <button className="panel__delay-value" onClick={() => onSubDelay(null)} disabled={subDelay === 0} aria-label={`Subtitle timing ${delayLabel(subDelay)}: back to none`} title="Back to none">
              {delayLabel(subDelay)}
            </button>
            <button onClick={() => onSubDelay(1)} aria-label="Subtitles later" title="Later (X)">
              +
            </button>
          </div>
        )}
      </div>
    </div>
  )
}

/**
 * The file's chapters, each with where it starts; the one that plays ([current], -1 for none
 * yet) is marked, and in view when the list opens.
 */
export function ChaptersPanel({ chapters, current, onChapter }: { chapters: ChapterMark[]; current: number; onChapter: (chapter: ChapterMark) => void }) {
  const list = useRef<HTMLDivElement>(null)
  // Once, as it opens: the list's own scrolling (scrollIntoView moves the page with it).
  const opensAt = useRef(current)
  useLayoutEffect(() => {
    const box = list.current
    const row = box?.children[opensAt.current] as HTMLElement | undefined
    if (box && row) box.scrollTop = row.offsetTop - box.offsetTop - (box.clientHeight - row.offsetHeight) / 2
  }, [])
  return (
    <div className="panel panel--chapters">
      <div className="panel__head">Chapters</div>
      <div className="panel__list" ref={list}>
        {chapters.map((c, i) => (
          <button key={i} className={'panel__row' + (i === current ? ' panel__row--on' : '')} aria-current={i === current ? 'true' : undefined} onClick={() => onChapter(c)}>
            <span className="panel__chapter">{c.name}</span>
            <span className="panel__at">{fmt(c.start)}</span>
          </button>
        ))}
      </div>
    </div>
  )
}

/** Playback speed choices. */
export function SpeedPanel({ speeds, rate, onRate }: { speeds: number[]; rate: number; onRate: (rate: number) => void }) {
  return (
    <div className="panel">
      <div className="panel__head">Playback Speed</div>
      <div className="panel__list">
        {speeds.map((s) => (
          <button key={s} className={'panel__row' + (s === rate ? ' panel__row--on' : '')} onClick={() => onRate(s)}>
            <span>{s}x</span>
            {s === rate && <IconCheckCircle size={22} />}
          </button>
        ))}
      </div>
    </div>
  )
}

/** The line under a quality: what picking it does. [standIn]: the row that plays in place of a file this browser cannot play. */
export function qualityHint(q: Quality, standIn = false): string {
  if (q === 'original') return 'The file as it is, nothing re-encoded.'
  if (standIn) return 'Converted by the server: this browser cannot play the file itself.'
  if (q > 1080) return 'A smaller picture, made by the server as it plays.'
  return q === 480 ? 'Uses the least data. Good for slower connections.' : 'Uses less data at a standard quality.'
}

/** The gear: Autoplay Next, then the quality choices with what each costs. [srcHeight]: the file's classHeight. */
export function SettingsPanel({ autoplay, onAutoplay, qualities, quality, srcHeight, onQuality, playable = true }: {
  autoplay: boolean
  onAutoplay: () => void
  qualities: Quality[]
  quality: Quality
  srcHeight: number
  onQuality: (q: Quality) => void
  /** False when the browser cannot play the file itself: the first row is then its stand-in. */
  playable?: boolean
}) {
  return (
    <div className="panel panel--settings">
      <div className="panel__head">Settings</div>
      <button className="panel__row panel__row--toggle" onClick={onAutoplay}>
        <span>Autoplay Next</span>
        <span className={'toggle' + (autoplay ? ' toggle--on' : '')} aria-hidden="true">
          <i />
        </span>
      </button>
      <div className="panel__head">Quality</div>
      <div className="panel__list">
        {qualities.map((q) => (
          <button key={q} className={'panel__row panel__row--tall' + (q === quality ? ' panel__row--on' : '')} onClick={() => onQuality(q)}>
            <span>
              <b>{q === 'original' ? (srcHeight ? `${resolutionLabel(srcHeight)} (Original)` : 'Original') : resolutionLabel(q)}</b>
              <small>{qualityHint(q, !playable && q === qualities[0])}</small>
            </span>
            {q === quality && <IconCheckCircle size={22} />}
          </button>
        ))}
      </div>
    </div>
  )
}
