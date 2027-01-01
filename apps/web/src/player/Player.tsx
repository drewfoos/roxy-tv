import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { flushSync } from 'react-dom'
import { api } from '../api/client'
import { connection } from '../api/connection'
import { ageLabel, pickAudio, pickForcedSubtitle, pickSignsSubtitle, pickSubtitle, primarySource, soundLike } from '../api/items'
import { lang3, prefs } from '../api/prefs'
import { pictureShape } from './shape'
import { SUBTITLES_OFF, type Item, type MediaSegment, type MediaStream, type TrickplayManifest } from '../api/types'
import { IconChevronRight, IconFullscreen, IconPause, IconPlay, IconSettings, IconSkipNext, IconSubtitles, IconVolume, IconVolumeOff, IconForward10, IconReplay10 } from '../components/Icons'
import { fmt } from './format'
import { ChangeOver, LEAD_SEC, leadSec } from './changeOver'
import { atHome, AutoUp, choices, firstChoice, lineKnown, noteLine, Pace, SlowLink, stepDown, Trial, TRY_LEAD_SEC, type Choice } from './autoQuality'
import { classHeight, fileKbps, played, qualityRows, sameStream, standIn, streamKbps, type Conversion, type QualityChoice } from './quality'
import { chooseStream, decodeErrorIsCut, isMatroska, MAX_REOPENS, MOVED_SEC, opensAsIs, prefersMp4, ReopenBudget, resumeFrom, seeksWithin, StreamClock, streamEnded, readTo, type Mode } from './stream'
import { canPlayVideo } from './canPlay'
import { chapterAt, chaptersOf, chapterStep, type ChapterMark } from './chapters'
import { ChaptersPanel, SettingsPanel, SpeedPanel, TracksPanel } from './PlayerPanels'
import { SeekBar } from './SeekBar'
import { createSubtitleRenderer, type SubtitleRenderer } from './subtitles'
import { clampDelay, delayLabel, savedSubDelay, saveSubDelay, SUB_DELAY_STEP } from './subOffset'
import { usePlayerKeys } from './usePlayerKeys'
import { placeNotSaved, placeSaves } from './placeSaves'
import { BUSY_CODES, BUSY_WAIT_SEC, lookAtStream } from './look'
import { Said } from '../components/Connection'

/** How long a remux load waits for the stream's zero (see load) before playing without it. */
export const REMUX_ZERO_WAIT_MS = 1000
/** Where a remux begins is asked for again this long after the question was lost, this often. */
const REMUX_ZERO_AGAIN_MS = 3000
const REMUX_ZERO_TRIES = 10

export interface PlayerProps {
  item: Item
  /** The series, for the age rating and advisories shown at the start. */
  series?: Item | null
  next?: Item | null
  onNext?: () => void
  onEnded?: () => void
  /** The file that plays is gone from the server, or another one by now: asks for the item again. True: it has another file, and the item given next is of that one. */
  onOtherFile?: () => Promise<boolean>
}

const REPORT_EVERY_MS = 10_000
export const HIDE_AFTER_MS = 3000
const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 2]
/** Between two looks at how the film comes in, and how long after an opening or a seek they say nothing yet. */
const LINE_LOOK_MS = 500
/** What it brings where it is too slow is told from its last seconds: it was faster before. */
const LATELY_MS = 3_000
const LINE_SETTLE_MS = 5_000
/** With less of the film read ahead than this it does not play without trouble (Auto); with less than the other, nothing else is tried beside it. */
const EASY_AHEAD_SEC = 5
/**
 * Or the browser stopped reading in this time, because it has all it wants for now. Chrome
 * says of a conversion that 2.4 s of it are here, however much it has; and once it has its
 * fill it reads a little every eight seconds.
 */
const FULL_SAYS_MS = 10_000
const LEAST_AHEAD_SEC = 2
/** Another quality this near the film's end begins where the viewer is, not ahead of it. */
const LAST_SEC = 15
/** Keyframes are at most this far apart in most files: how much further ahead a copied picture is asked for when the first answer was too near. */
const GOP_SEC = 12

/** Takes a video's stream from it: its connection closes now, not when the browser gets to it. */
function empty(v: HTMLVideoElement): void {
  v.pause()
  v.removeAttribute('src')
  v.load()
}


/**
 * The audio and subtitle tracks an item starts with: the choice saved on this title, else
 * the profile's preferences (audio language; subtitles off, only with foreign audio, signs
 * and songs only with a dub, or always). A saved SUBTITLES_OFF means the viewer turned them off on this title: they stay
 * off, and the track C would turn on is the preferred one. Worked out again for every
 * item: the Watch page keeps one Player across episodes (so fullscreen survives Autoplay
 * Next), and the next episode must not inherit the last one's tracks.
 *
 * `heard`: the sound of this title's file until now, when it goes on in another one of it
 * (see otherFile): it stays in that language, whatever is saved by the old file's numbers.
 */
function initialTracks(item: Item, source: ReturnType<typeof primarySource>, audioTracks: MediaStream[], subTracks: MediaStream[], heard: MediaStream | null = null) {
  const p = prefs.get()
  const saved = item.userData?.audioIndex
  // A saved track this player cannot use (a picture-based PGS subtitle: only text tracks
  // are listed here) counts as no choice: the profile decides, and nothing is saved back
  // (see ownTracks), so the other device keeps it.
  const savedAudio = saved != null && audioTracks.some((t) => t.index === saved) ? saved : null
  const goesOn = heard && soundLike(heard, audioTracks)
  const audio = goesOn?.index ?? savedAudio ?? pickAudio(audioTracks, p.audioLang)?.index ?? null
  const rawSub = item.userData?.subtitleIndex
  const savedSub = rawSub === SUBTITLES_OFF || (rawSub != null && subTracks.some((t) => t.index === rawSub)) ? rawSub : null
  // Nothing in the viewer's language (nor untagged): subtitles start off, and C turns on
  // the best there is in another language, asked for.
  const auto = pickSubtitle(source, p.subLang)
  let sub = savedSub != null && savedSub !== SUBTITLES_OFF ? savedSub : ((auto ?? pickSubtitle(source, p.subLang, true))?.index ?? null)
  let subsOn = true
  if (savedSub === SUBTITLES_OFF) subsOn = false
  else if (savedSub == null && !auto) subsOn = false
  else if (savedSub == null) {
    const a = audioTracks.find((t) => t.index === audio)
    const heard = lang3(a?.language)
    if (p.subMode === 'none') subsOn = false
    else if (p.subMode === 'foreign' && (!a || heard === lang3(p.subLang))) {
      // Audio in the language the viewer reads (the app's and the signs mode's "your
      // language"; this compared with the audio preference, so Japanese audio preferred by
      // an English reader went unsubtitled): its forced track, or nothing. It was nothing
      // always, so a film's lines in an alien language went untranslated.
      const forced = a ? pickForcedSubtitle(source, p.subLang) : null
      if (forced) sub = forced.index
      else subsOn = false
    } else if (p.subMode === 'signs' && heard && heard === lang3(p.subLang)) {
      // A dub: the audio is in the language the viewer reads (as the Android app tells
      // one). Its signs & songs track, or nothing; the dialogue track stays the one C
      // turns on. This mode used to play like 'full'.
      const signs = pickSignsSubtitle(source, p.subLang)
      if (signs) sub = signs.index
      else subsOn = false
    }
  }
  return { audio, sub, subsOn, ownAudio: savedAudio != null, ownSub: savedSub != null }
}

/**
 * The volume saved in this browser, 0..1; full when there is none or it cannot be read.
 * Storage can be blocked (the read itself throws) and can hold anything: read in the first
 * render, a throw here took the whole player down, and so did a value the element refuses
 * (outside 0..1, or not a number).
 */
function savedVolume(): number {
  try {
    const raw = localStorage.getItem('roxy.volume')
    const n = raw == null || raw.trim() === '' ? 1 : Number(raw)
    return Number.isFinite(n) ? Math.min(1, Math.max(0, n)) : 1
  } catch {
    return 1
  }
}

/** Names a segment within its source, for remembering that auto-skip has jumped over it. */
const segKey = (s: MediaSegment) => `${s.type}:${s.startMs}`

const SUBS_FAILED = "Subtitles couldn't be loaded."

function errorText(e: unknown): string {
  return e instanceof Error ? e.message : String(e)
}

export const TOKEN_EXPIRED = 'The playback link expired. Reload the page to keep watching.'
/** Said when a stream stopped sending again and again while the server still answers (see STALL_MS). */
export const STOPPED_SENDING = 'The server stopped sending this video.'

/**
 * How long the player waits on a stream that has stopped sending while it is meant to play
 * before it asks the server and opens the stream again where it was (counted as a cut, see
 * ReopenBudget). A hung server or disk, or a link that drops packets without closing, left
 * the spinner over a frozen picture for as long as one cared to look (audit 2026-12-20 WP-2).
 */
export const STALL_MS = 15_000
/** Said while the player waits for a server that does not answer (as the apps say it). */
export const WAITING_FOR_SERVER = "Can't reach Roxy. Playback goes on by itself when it's back."

/**
 * Times in a row a load the server refused for now (every conversion place taken, too
 * many requests) or did not answer while it answers its health check is asked for again
 * by itself, after the wait the server named, before the player says so (with Try again).
 * Said at once, "the server could not prepare a stream this browser can play" blamed the
 * browser for a busy server, and nothing ever asked again (audit 2026-12-20 WP-4, WP-5).
 */
export const QUIET_TRIES = 2
/** The wait before a load that got no answer from a server that answers is asked again. */
export const NO_ANSWER_WAIT_SEC = 3
/** Said when the file in the library's place is another one than the player opened. */
export const FILE_REPLACED = 'This file was replaced on the server. Try again to play the new copy from where you were.'

/**
 * The file went while it played: how long the player looks for the one that takes its place,
 * in ms between the looks (the app's NEW_FILE_LOOKS_MS). An import takes the old file away
 * before the library has the new one.
 */
export const NEW_FILE_LOOKS_MS = [0, 1_500, 2_500, 4_000, 5_000]
/**
 * With the final words on screen it is still looked for, this often: the library reads a
 * changed folder once it has been still for half a minute (watchQuiet in the server's
 * library/watch.go), and only an import by the TV or movie manager is told to it at once.
 */
export const NEW_FILE_LATER_MS = [5_000, 5_000, 5_000, 5_000, 5_000, 5_000, 5_000, 5_000]
export const LOOKING_FOR_NEW_FILE = 'This video was changed on the server. Looking for the new file\u2026'
export const IN_THE_NEW_FILE = 'This video was replaced on the server. Playing the new file.'

/** What kind of error the player shows: over when the server is back (net), never to be tried again (final), or another. */
type ErrorKind = 'net' | 'final' | 'other'

/**
 * Roxy's player, laid out like Crunchyroll's: a seek bar across the top of the controls
 * with a round thumb and trickplay previews on hover; left: back 10 s, play / pause,
 * forward 10 s, volume, time; right: next episode, subtitles on / off, speed, settings
 * (audio and subtitle tracks), fullscreen. The controls hide while playing until the
 * mouse moves. Keyboard: space, J / L (10 s), arrows, F, M, C, Z / X (subtitle timing), N.
 *
 * Playback is the browser's own decoder from /v1/stream when the chosen audio track is
 * one it can decode; otherwise, or when another track is picked, the server remuxes
 * (video copied, that one track) and the clock restarts at zero: a transcode's zero is the
 * start point, a remux's the keyframe before it (the server says which), and the player
 * adds it back. Subtitles are jassub over either stream.
 */
export function Player({ item, series, next, onNext, onEnded, onOtherFile }: PlayerProps) {
  const source = primarySource(item)
  const sourceId = source?.id ?? ''
  const duration = (source?.durationMs ?? item.runtimeMs ?? 0) / 1000
  const audioTracks = useMemo(() => (source?.streams ?? []).filter((s) => s.type === 'audio' && !s.isExternal), [source])
  const subTracks = useMemo(() => (source?.streams ?? []).filter((s) => s.type === 'subtitle' && s.isTextFormat), [source])

  const videoRef = useRef<HTMLVideoElement>(null)
  // The page's videos by number: the one on the screen (videoRef), and while the quality
  // changes the one with the new stream behind it (see changeOver). Each is a new element.
  const [screens, setScreens] = useState({ front: 0, all: [0] })
  const frontRef = useRef(0)
  const lastScreen = useRef(0)
  const elements = useRef(new Map<number, HTMLVideoElement>())
  /** The video on the screen, kept past React's clearing of videoRef when the player goes. */
  const onScreen = useRef<HTMLVideoElement | null>(null)
  const holdScreen = (id: number, el: HTMLVideoElement | null) => {
    if (el) elements.current.set(id, el)
    else elements.current.delete(id)
    if (id !== frontRef.current) return
    videoRef.current = el
    if (el) onScreen.current = el
  }
  /** The conversion the stream on the screen is (null: the file's own picture). What was chosen may be on its way still. */
  const made = useRef<Conversion | null>(null)
  /** The new stream behind the picture (see changeOver), and the number of the change it is for. */
  const coming = useRef<{ id: number; el: HTMLVideoElement; over: ChangeOver; look: () => void; tried: boolean } | null>(null)
  const change = useRef(0)
  /** What the last stream took from being asked for to playing, in ms (null: not known), and when the one on its way was asked for. */
  const took = useRef<number | null>(null)
  const askedAt = useRef<number | null>(null)
  /** Said while the quality changes: the picture says nothing of it until it has. */
  const [changing, setChanging] = useState<string | null>(null)
  /** Gives up a change of quality under way. True when the film stood waiting for it. */
  const dropComing = useCallback((): boolean => {
    change.current++
    const c = coming.current
    if (!c) return false
    coming.current = null
    c.over.stop()
    empty(c.el)
    setScreens((s) => ({ ...s, all: s.all.filter((id) => id !== c.id) }))
    setChanging(null)
    return c.over.held
  }, [])
  const boxRef = useRef<HTMLDivElement>(null)
  const subsRef = useRef<SubtitleRenderer | null>(null)
  const tokenRef = useRef<string>('')
  const modeRef = useRef<Mode>({ kind: 'direct' })
  const reopens = useRef(new ReopenBudget()) // stream reopenings in a row (see ReopenBudget)
  // Where the last decode error taken for a cut stopped a stream (absolute seconds; see
  // decodeErrorIsCut): one again at the same place is the file's picture, not a cut.
  const lastDecodeCut = useRef<number | null>(null)
  // The player stays mounted from one episode to the next: each title starts afresh.
  useEffect(() => {
    reopens.current.reset()
    lastDecodeCut.current = null
  }, [source?.id])
  // How far the element really played (its own clock), and its last reading: a server
  // stream that runs out makes Chrome move the playhead to the header's duration (with
  // buffered stretched to match), so only the readings before that jump say where the
  // stream got to.
  const clock = useRef(new StreamClock())
  const lastReport = useRef(0)
  // The last position read from a live <video>. On exit React clears videoRef before the
  // effects' cleanups run, so the final report (and the pause the removal fires) would
  // read 0 and wipe the saved position; they use this instead.
  const lastAbs = useRef(0)
  // The intros and outros auto-skip has jumped over in this source (see segKey). A remux
  // opens at the keyframe before the point asked for, so the stream a skip opens starts a
  // few seconds inside the segment: without this it was skipped again, stream after stream.
  const skipped = useRef(new Set<string>())
  const seekReport = useRef<number | null>(null)
  useEffect(() => () => { if (seekReport.current) window.clearTimeout(seekReport.current) }, [])
  // When the position last moved, or the tracks were changed (performance.now): a report's
  // age. A tab left paused that reports on leaving is then older than a finish elsewhere.
  const lastMoved = useRef({ pos: -1, at: 0, tracks: '' })
  const hideTimer = useRef<number | null>(null)
  useEffect(() => () => { if (hideTimer.current) window.clearTimeout(hideTimer.current) }, [])
  // Each load() takes a number; one that wakes from an await to find a newer number stops
  // there. A seek, a track or quality change, or the next episode can start a load while an
  // older one is still waiting (on the token, the metadata, play()), and the older one used
  // to go on and seek or flag the newer stream.
  const loadGen = useRef(0)
  // The viewer means the video to play: what the button says, and what Play and Pause
  // change. Not asked of the element, which between two streams stands still whatever is
  // meant: Pause pressed while a stream opened was forgotten and the video started, and a
  // seek made while the last one still waited left it stopped (audit 2026-12-20 WP-3).
  const meantToPlay = useRef(true)
  const means = useCallback((play: boolean) => {
    meantToPlay.current = play
    setPlaying(play)
  }, [])
  /** A load is on its way to its stream: the element has the last one still, or none. */
  const asking = useRef(false)
  /** The stream asked for has shown nothing yet: the spinner turns, paused or not. */
  const awaiting = useRef(true)
  // True once this item's first load has put the stream at its start position. Until then
  // nothing is reported: a timeupdate or pause before the start seek would save a position
  // the viewer never reached over the one they left.
  const started = useRef(false)
  // Whether the audio / subtitle choice is this player's to save: the saved one was usable
  // here, or the viewer picked one here. Otherwise the reports leave the saved choice alone
  // (a PGS track picked on the TV is not listed here, and the web's own pick used to
  // overwrite it at the first report).
  const ownTracks = useRef({ audio: false, sub: false })
  // The last report sent (item, position, tracks): the same report again is not sent (the
  // end of an episode was reported by 'ended' and again by the change to the next item).
  const lastSent = useRef('')
  // What the player was doing at the last report (playing | paused | stopped).
  const lastState = useRef('')

  const [error, setErrorState] = useState<string | null>(null)
  // Its kind (see ErrorKind), and the error itself for handlers made at mount.
  const [errorKind, setErrorKind] = useState<ErrorKind>('other')
  const errorNow = useRef<{ text: string; kind: ErrorKind } | null>(null)
  const setError = useCallback((text: string | null, kind: ErrorKind = 'other') => {
    errorNow.current = text ? { text, kind } : null
    setErrorState(text)
    setErrorKind(kind)
    if (!text) return
    dropComing()
    // It stands still, and Play is Try again (what the viewer means stands).
    asking.current = awaiting.current = false
    setPlaying(false)
    setWaiting(false)
  }, [dropComing])
  // Loads asked for again by themselves in a row (QUIET_TRIES), and the one waiting to be.
  const quietTries = useRef(0)
  const quietTimer = useRef<number | null>(null)
  const dropQuiet = () => {
    if (quietTimer.current != null) window.clearTimeout(quietTimer.current)
    quietTimer.current = null
  }
  useEffect(() => dropQuiet, [])
  // The server does not answer: the player waits for it, and goes on from where the stream
  // stopped when it does (the apps do the same). It used to give up at once, "Couldn't
  // reach the server", with nothing to try again by itself.
  const [away, setAway] = useState(false)
  // (Where it goes on is `opening`, and whether it plays `meantToPlay`: the viewer may
  // change both meanwhile.)
  const resumeWhenBack = useRef(false)
  // A media token lives a day: a tab left on a film for longer was told to reload the page.
  // A refused one is renewed once, here; a second refusal in a row is said.
  const tokenRenewed = useRef(false)
  // The box takes the picture's shape, so no black bands sit above and below it. Known at
  // once from the file's video track; the element corrects it when it knows better (a
  // picture with non-square pixels).
  const streamShape = useMemo(() => {
    const v = (source?.streams ?? []).find((s) => s.type === 'video')
    return pictureShape(v?.width, v?.height)
  }, [source])
  const [shape, setShape] = useState(streamShape)
  useEffect(() => {
    setShape(streamShape)
    const v = videoRef.current
    if (!v) return
    const seen = () => setShape(pictureShape(v.videoWidth, v.videoHeight) ?? streamShape)
    if (screens.front !== 0) seen() // (one that came up from behind has said its size already)
    v.addEventListener('resize', seen)
    return () => v.removeEventListener('resize', seen)
  }, [streamShape, sourceId, screens.front])
  const [playing, setPlaying] = useState(true)
  const [waiting, setWaiting] = useState(true)
  // Where this title goes on from (see resumeFrom): said from the first moment on.
  const startsAt = resumeFrom((item.userData?.positionMs ?? 0) / 1000, duration)
  const [current, setCurrent] = useState(startsAt)
  const [buffered, setBuffered] = useState(0)
  const [volume, setVolume] = useState(savedVolume)
  const [muted, setMuted] = useState(false)
  const sound = useRef({ volume, muted }) // read when a new video takes the old one's place
  sound.current = { volume, muted }
  const [rate, setRate] = useState(1)
  const rateRef = useRef(1) // read by a load when its stream is asked for
  const [visible, setVisible] = useState(true)
  const [menu, setMenu] = useState<'none' | 'chapters' | 'tracks' | 'quality' | 'speed'>('none')
  // Account > Preferences sets the defaults; the gear menu overrides them. What was chosen
  // is weighed against each file (`played`: a file that takes no more than that plays as it
  // is), but for a pick on the very episode it was made on, which is played as picked.
  // The file's size is named by its class (a 3840 x 1604 film is 4K, not "1604p").
  const srcVideo = source?.streams?.find((s) => s.type === 'video')
  const srcHeight = classHeight(srcVideo?.width, srcVideo?.height)
  const srcKbps = fileKbps(source)
  /** What was chosen, and on which item it was picked (null: it is Preferences'). */
  const [wish, setWish] = useState<{ quality: QualityChoice; on: string | null }>(() => ({ quality: prefs.get().quality, on: null }))
  /** What Auto plays of this item (null: the file itself), and when it tries something better. */
  const [autoPick, setAutoPick] = useState<Conversion | null>(null)
  const auto = useRef({ pick: autoPick, up: new AutoUp(false) })
  const autoTakes = (pick: Conversion | null) => {
    auto.current.pick = pick
    setAutoPick(pick)
  }
  const conversionOf = (w: typeof wish, ok: boolean, pick = auto.current.pick) =>
    w.quality === 'auto' ? (pick ?? (ok ? null : standIn(srcHeight))) : played(w.quality, w.on === null ? 'prefs' : w.on === item.id ? 'now' : 'before', ok, srcHeight, srcKbps)
  const [autoplay, setAutoplay] = useState(() => prefs.get().autoplay)
  useEffect(() => {
    autoplayRef.current = autoplay
    if (prefs.get().autoplay !== autoplay) prefs.set({ autoplay })
  }, [autoplay])
  const wishRef = useRef(wish)
  // Whether this browser plays the file's video as it is (asked before each file starts,
  // see canPlay). When it cannot, "the file itself" is played as a conversion.
  const [playable, setPlayable] = useState(true)
  const playableRef = useRef(true)
  /** Where the viewer last asked to be: where the last stream was asked to start, or the last seek (seconds into the file). */
  const askedStart = useRef(startsAt)
  // The viewer's place while no stream holds it: the element's own time is another one's
  // then. It is so from the change to a new title until its stream is asked for, for the
  // file itself until its header is in (the element says 0:00 until then: seconds on a slow
  // link), and from a stream's failure until the next one. Read from the element, the bar
  // went to the start with the intro's Skip button, another quality picked meanwhile began
  // the film again, a skip made at once on the next episode opened it where the last one
  // had been, and a seek made while the server was away was forgotten.
  const opening = useRef<number | null>(startsAt)
  /** The title that goes on in another file of its own with the item given next (see otherFile). */
  const movesTo = useRef<string | null>(null)
  /** The sound that title has in the file it had until now. */
  const heard = useRef<MediaStream | null>(null)
  const onOtherFileRef = useRef(onOtherFile)
  onOtherFileRef.current = onOtherFile
  const autoplayRef = useRef(true)
  const nextRef = useRef(next)
  nextRef.current = next
  const [skip, setSkip] = useState<MediaSegment | null>(null)
  const [advisory, setAdvisory] = useState(true)
  // A passing problem that leaves playback going, shown for a few seconds: "2 subtitle
  // fonts didn't load", or subtitles that failed to load at all.
  const [notice, setNotice] = useState<string | null>(null)
  const noticeTimer = useRef<number | null>(null)
  const showNotice = useCallback((text: string) => {
    setNotice(text)
    if (noticeTimer.current) clearTimeout(noticeTimer.current)
    noticeTimer.current = window.setTimeout(() => setNotice(null), 8000)
  }, [])
  const [trick, setTrick] = useState<TrickplayManifest | null>(null)
  // Set again for every new item in the start effect below (see initialTracks).
  const [audioIndex, setAudioIndex] = useState<number | null>(() => initialTracks(item, source, audioTracks, subTracks).audio)
  const audioIndexRef = useRef(audioIndex)
  audioIndexRef.current = audioIndex
  const [subIndex, setSubIndex] = useState<number | null>(() => initialTracks(item, source, audioTracks, subTracks).sub)
  const [subsOn, setSubsOn] = useState(() => initialTracks(item, source, audioTracks, subTracks).subsOn)
  // The viewer's subtitle delay on this title's shown track (see subOffset): kept in this
  // browser, read again when the track or the title changes. Read through the ref by keys
  // pressed faster than a render.
  const [subDelay, setSubDelay] = useState(0)
  const subDelayRef = useRef(0)
  // The item whose tracks the audio / subtitle state holds. The Player is reused: in the
  // commit that switches item the state is still the last item's, and the subtitle effect
  // waits for this item's. It is the only place subtitles are fetched: the start effect
  // fetched them too, in the same commit, megabytes of text and fonts beside the video.
  const [tracksOf, setTracksOf] = useState(item.id)
  /** The place the bar and the time say (in that same commit: where the new title starts). */
  const shown = tracksOf === item.id ? current : startsAt
  // The shown subtitle track's last load failed; counted up to load it again.
  const subsFailed = useRef(false)
  const [subsTry, setSubsTry] = useState(0)

  const absTime = useCallback(() => {
    const v = videoRef.current
    if (!v) return lastAbs.current
    if (opening.current !== null) return (lastAbs.current = opening.current)
    const m = modeRef.current
    // A server stream that ran out (or was given up as lost): Chrome has moved the
    // playhead to the header's duration, so the element's time is not where the viewer
    // is; the last normal reading is (StreamClock). Reported, the jumped time marked the
    // episode watched (on leaving the page, or on the change of item).
    const elem = m.kind === 'server' && !clock.current.pauseIsReal(v, true) && !v.seeking ? clock.current.playedTo : v.currentTime
    // One that has shown nothing yet: where it was asked to start. A remux begins at the
    // keyframe before that, and quick skips, each counted from there, went nowhere.
    const t = m.kind !== 'server' ? elem : elem === 0 ? Math.max(m.offset, askedStart.current) : m.offset + elem
    lastAbs.current = t
    return t
  }, [])

  // closing: the player is going away (the item changed, the page was left). The report
  // then says "stopped", so the admin's "Now playing" drops the session at once; any
  // other says playing or paused.
  const report = useCallback(
    (force = false, atSec?: number, closing = false) => {
      const now = Date.now()
      if (!started.current) return
      if (!force && now - lastReport.current < REPORT_EVERY_MS) return
      // Never report 0 (the apps don't either): a position of 0 is "nothing watched", and
      // the server would store it over the real one.
      const pos = atSec ?? absTime()
      const positionMs = Math.round(pos * 1000)
      if (positionMs <= 0) return
      lastReport.current = now
      // Subtitles off is saved as SUBTITLES_OFF; leaving it out (as this used to) kept the
      // last track saved, so they came back on next time. Left out on purpose while the
      // choice is not this player's (ownTracks).
      const own = ownTracks.current
      const sub = own.sub ? (subsOn ? (subIndex ?? undefined) : SUBTITLES_OFF) : undefined
      const audio = own.audio ? (audioIndex ?? undefined) : undefined
      const tracks = `${audio}/${sub}`
      const el = videoRef.current
      const state = closing ? 'stopped' : el && !el.paused && !el.ended ? 'playing' : 'paused'
      const sent = `${item.id}/${positionMs}/${tracks}`
      if (sent === lastSent.current) {
        // Nothing new to save (a second "finished" would count the episode twice): only
        // what the player is doing changed, and only "Now playing" wants that.
        if (state !== lastState.current) {
          lastState.current = state
          api.playState(item.id, state).catch(() => undefined)
        }
        return
      }
      lastSent.current = sent
      lastState.current = state
      const mono = performance.now()
      const lm = lastMoved.current
      if (Math.abs(pos - lm.pos) > MOVED_SEC || tracks !== lm.tracks) lastMoved.current = { pos, at: mono, tracks }
      const ageMs = Math.max(0, Math.round(mono - lastMoved.current.at))
      // Not taken, it is kept and sent again (placeSaves), and said below; it is also no
      // longer "the report sent", so the same place is reported again (at a pause, on close).
      void placeSaves
        .send({ itemId: item.id, title: item.title, positionMs, audio, sub, sourceId: sourceId || undefined, sourceSize: source?.size || undefined, durationMs: duration > 0 ? Math.round(duration * 1000) : undefined, state, reachedAt: Date.now() - ageMs })
        .then((ok) => {
          if (!ok && lastSent.current === sent) lastSent.current = ''
        })
    },
    [item.id, item.title, absTime, audioIndex, subIndex, subsOn, sourceId, source?.size, duration],
  )
  // The server not taking this title's reports (its disk full, its database failing, or
  // not answering them while it answers the rest): said for as long as it lasts, from the
  // second in a row (the first is tried again within seconds), and gone at the first one
  // taken. No answer at all is the server away, said already (the strip, WAITING_FOR_SERVER),
  // and those reports are sent when it is back. It used to be said nowhere (WP-1).
  const [placeTrouble, setPlaceTrouble] = useState<string | null>(null)
  const refusedInRow = useRef(0)
  const itemIdRef = useRef(item.id)
  itemIdRef.current = item.id
  useEffect(
    () =>
      placeSaves.listen((id, outcome) => {
        if (id !== itemIdRef.current) return
        if (outcome.taken) {
          refusedInRow.current = 0
          setPlaceTrouble(null)
          return
        }
        const e = outcome.error as { status?: number; name?: string } | null
        if (e?.status === 0 && e.name !== 'TimedOut') return
        if (++refusedInRow.current >= 2) setPlaceTrouble(placeNotSaved(outcome.error))
      }),
    [],
  )
  // The start effect's cleanup sends the final report when the item changes or the player
  // closes. It runs from the closure made at mount, whose report still holds the tracks the
  // item started with; reading the latest report through this ref saves the ones picked since.
  // Updated in an effect, not during render: React runs every effect cleanup before any new
  // effect, so on a change of item the cleanup still finds the last item's report here (one
  // set during render would already post the old position under the new item's id).
  const reportRef = useRef(report)
  useEffect(() => {
    reportRef.current = report
  }, [report])
  // Closing the tab or going to another site unmounts nothing, so without this the last
  // up to 10 s of watching were lost. The report is sent with keepalive, so it outlives
  // the page.
  useEffect(() => {
    const onHide = () => reportRef.current(true, undefined, true)
    window.addEventListener('pagehide', onHide)
    return () => window.removeEventListener('pagehide', onHide)
  }, [])

  /** Plays the stream the element has. (play() settles only once it plays: seconds, on a slow link.) */
  const startPlaying = useCallback(async () => {
    const v = videoRef.current
    if (!v) return
    const my = loadGen.current
    const refused = await v.play().then(() => false, () => true)
    // A newer load has taken over, or the stream could not load: it is meant to play still.
    if (my !== loadGen.current || (refused && v.error)) return
    // Or it was stopped to stand until another quality is there (see changeOver): nobody paused it.
    if (refused && (coming.current?.over.held || videoRef.current !== v)) return
    if (refused) {
      // The browser plays nothing by itself before a press, or a media key paused it.
      if (v.paused) means(false)
      if (!awaiting.current) setWaiting(false)
    } else if (awaiting.current) {
      awaiting.current = false
      setWaiting(false)
    }
  }, [means])

  /** What Auto begins this item with ([keep]: what plays stays where nothing is known of the line). */
  const autoBegins = (keep = false) => {
    const first = firstChoice(choices(playableRef.current, srcHeight, srcKbps), lineKnown(), atHome(window.location.hostname))
    auto.current.up = new AutoUp(first.guess)
    autoTakes(keep && first.guess ? made.current : first.conversion)
  }

  /** The sound track a stream carries when [audio] is picked, and how the server sends the picture with it. */
  const wayTo = (conversion: Conversion | null, audio: number | null) => {
    const chosen = audioTracks.find((t) => t.index === audio) ?? audioTracks[0]
    // Firefox and Safari: what the server makes comes as fragmented MP4, and a Matroska
    // file is remuxed for them rather than played as it is (see prefersMp4); a container
    // no browser opens (a TS recording, AVI, FLV) is remuxed for every one (opensAsIs).
    const mp4 = prefersMp4(navigator.userAgent)
    return { chosen, mp4, direct: chooseStream(conversion?.height ?? 'original', audioTracks, audio, opensAsIs(source?.container, mp4)) === 'direct' }
  }

  /** Decide direct play or remux for the chosen audio track, and load the stream at a position. */
  const load = useCallback(
    async (startSec: number, audio: number | null, resume = false) => {
      const my = ++loadGen.current
      const stale = () => my !== loadGen.current
      const v = videoRef.current
      if (!v || !source) return
      dropComing() // (this stream is the newer choice)
      if (resume) meantToPlay.current = true
      asking.current = awaiting.current = true
      setPlaying(meantToPlay.current)
      setWaiting(true)
      // From here on the place is the one asked for, until the stream is there to hold it.
      opening.current = askedStart.current = startSec
      setCurrent(startSec)
      setBuffered(startSec)
      if (!tokenRef.current) {
        const token = (await api.mediaToken(source.id)).token
        if (stale()) return // the item may have changed: its token must not be kept
        tokenRef.current = token
        startSec = opening.current ?? startSec // the viewer may have moved on meanwhile
      }
      const conversion = conversionOf(wishRef.current, playableRef.current)
      const { chosen, mp4, direct } = wayTo(conversion, audio)
      made.current = conversion
      const give = (src: string, at = 0) => {
        v.src = src
        askedAt.current = meantToPlay.current ? performance.now() : null
        subsRef.current?.clear() // (black from here until its first picture)
        // Where it starts, by the standard, set before its header is in. Said of every stream:
        // the element keeps what the last one was told if its header never came, and Firefox
        // then began this one as far on as it had data (a conversion picked while the file
        // opened: seconds lost, up to as much again as the viewer was in).
        v.currentTime = at
        // Its clock starts again now. Left until the browser said so ('loadstart'), a second
        // press in the same moment added the time played of the last stream to this one's start.
        clock.current.reset(v)
      }
      if (!direct) opening.current = null // (what the server makes begins where it was asked to: see absTime)
      if (conversion) {
        modeRef.current = { kind: 'server', audio: chosen?.index ?? null, offset: startSec }
        give(api.transcodeUrl(source.id, conversion, chosen?.index ?? null, startSec, tokenRef.current, mp4))
        subsRef.current?.setOffset(startSec)
      } else if (direct) {
        modeRef.current = { kind: 'direct' }
        // A Matroska file as a player reads it in one pass (see api.streamUrl).
        // (Its place is set again when the header is in, for a browser that drops it: see onHeader.)
        give(api.streamUrl(source.id, tokenRef.current, isMatroska(source.container)), startSec)
        subsRef.current?.setOffset(0)
        // (A header that is in already: no browser's, whose element knows nothing of a new file yet.)
        if (v.readyState >= 1) opening.current = null
      } else {
        // The video is copied, so the remux begins at the keyframe the seek lands on (up to
        // a GOP before startSec, often 10 s): that is the stream's zero, which the server
        // tells. Taken as startSec, subtitles ran that much early after every resume, seek
        // or reopening. Asked for while the stream opens.
        // The answer (one ffmpeg seek on the server, ~70 ms) is waited for while the stream
        // opens, for at most REMUX_ZERO_WAIT_MS: the browser needs longer than that for its
        // first frame anyway, so the clock and subtitles start right with no wait. Taking
        // startSec as the zero and correcting it later moved the time and subtitles back by
        // up to a GOP mid-play; waiting without a limit held every resume, seek and
        // reopening behind a slow answer (a throttled link queues it behind the video).
        // Only an answer slower than the limit is applied late, then logged.
        const audio = chosen?.index ?? null
        // Asked again when the question is lost (a bad link that lets the stream through): left
        // at startSec, the subtitles ran up to a GOP early for as long as the stream played.
        const askZero = async (tries = REMUX_ZERO_TRIES): Promise<number> => {
          const at = await api.remuxStart(source.id, startSec).catch(() => null)
          if (at !== null || tries <= 1 || stale()) return at ?? startSec
          await new Promise((r) => window.setTimeout(r, REMUX_ZERO_AGAIN_MS))
          return stale() ? startSec : askZero(tries - 1)
        }
        const zero = startSec > 0 ? askZero() : Promise.resolve(0)
        const setZero = (at: number) => {
          modeRef.current = { kind: 'server', audio, offset: at }
          subsRef.current?.setOffset(at)
        }
        setZero(startSec)
        give(api.remuxUrl(source.id, audio, startSec, tokenRef.current, mp4))
        if (startSec > 0) {
          const early = await Promise.race([zero, new Promise<null>((r) => window.setTimeout(() => r(null), REMUX_ZERO_WAIT_MS))])
          if (stale()) return
          if (early !== null) setZero(early)
          else void zero.then((at) => {
            if (stale() || at === startSec) return
            console.warn(`remux zero came late: ${at} s for a start at ${startSec} s (the clock moves back ${(startSec - at).toFixed(1)} s)`)
            setZero(at)
          })
        }
      }
      v.playbackRate = rateRef.current
      asking.current = false // (Play and Pause are the element's again)
      if (meantToPlay.current) await startPlaying()
      if (stale()) return
      started.current = true
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [source, audioTracks, startPlaying, dropComing],
  )

  /**
   * A load started by the viewer (a seek past the buffer, a track or quality change). It
   * can fail like the first one (the media token request, for one) and used to fail
   * silently, leaving a stopped player with no word why.
   */
  const reload = useCallback(
    (startSec: number, audio: number | null, resume = false) => {
      const my = loadGen.current + 1 // the number this load takes
      dropQuiet()
      setError(null) // a new try: an earlier failure's message no longer applies
      load(startSec, audio, resume).catch((e: unknown) => loadFailed(e, my))
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [load],
  )

  /**
   * A load that failed before its stream opened (the media token could not be had): the
   * server away is waited for; no answer from a server that answers, or a refusal that
   * passes (too many requests, Roxy busy), is asked again by itself after a moment; the
   * rest is said, in the table's words with its reference.
   */
  const loadFailed = (e: unknown, my: number) => {
    if (my !== loadGen.current) return
    void connection.check().then((up) => {
      if (my !== loadGen.current) return
      if (!up) return waitForServer()
      const err = e as { status?: number; code?: string; retryAfterSec?: number } | null
      if (err?.status === 0) return later(NO_ANSWER_WAIT_SEC, errorText(e), 'net')
      if (BUSY_CODES.has(err?.code ?? '')) return later(err?.retryAfterSec ?? BUSY_WAIT_SEC, errorText(e))
      setError(errorText(e))
    })
  }

  /**
   * Asks for the stream again after [waitSec], quietly (the spinner turns), up to
   * QUIET_TRIES times in a row; then [words] are said, with Try again. It opens where the
   * viewer is by then (see opening), with the sound picked by then, and plays if they mean
   * it to.
   */
  const later = (waitSec: number, words: string, kind: ErrorKind = 'other') => {
    dropQuiet()
    dropComing()
    if (quietTries.current >= QUIET_TRIES) {
      setError(words, kind)
      return
    }
    quietTries.current++
    setError(null)
    asking.current = awaiting.current = true
    setPlaying(meantToPlay.current)
    setWaiting(true)
    const my = loadGen.current
    quietTimer.current = window.setTimeout(() => {
      quietTimer.current = null
      if (my !== loadGen.current) return // the viewer moved on meanwhile
      reload(absTime(), audioIndexRef.current)
    }, Math.max(0.25, Math.min(waitSec, 30)) * 1000)
  }

  /**
   * The server does not answer: the player waits where the stream stopped (see opening) and
   * goes on from there by itself, playing if it was, once it answers again (the app's own
   * look at the server: quick at first, then every 15 s). A seek, another sound or quality,
   * Pause or Play meanwhile is what it goes on with.
   */
  const waitForServer = () => {
    dropComing()
    resumeWhenBack.current = true
    asking.current = awaiting.current = false
    setPlaying(meantToPlay.current)
    setWaiting(false)
    setError(null)
    setAway(true)
    if (connection.get() === 'ok') connection.failed()
  }
  useEffect(
    () =>
      connection.onBack(() => {
        if (!resumeWhenBack.current) {
          // An error that said the server could not be reached is over: the stream is
          // opened again by itself (it stayed beside the strip's "Back online": WP-4).
          if (errorNow.current?.kind === 'net') tryAgainRef.current(false)
          return
        }
        resumeWhenBack.current = false
        setAway(false)
        reopens.current.reset() // the cuts were the server's absence, not the stream's
        reload(absTime(), audioIndexRef.current)
      }),
    [reload],
  )

  /**
   * The player's error has a way on: the stream opened again where the viewer was, from a
   * fresh count of cuts (and a fresh media token when it was the token that failed). It
   * used to be words alone, some saying "Try again" with nothing to press; Play played an
   * element that had no stream.
   */
  const tryAgain = (pressed = true) => {
    reopens.current.reset()
    quietTries.current = 0
    tokenRenewed.current = false
    if (errorNow.current?.text === TOKEN_EXPIRED) tokenRef.current = ''
    reload(absTime(), audioIndexRef.current, pressed)
  }
  /**
   * The file is gone, or another one: the video goes on in the one that took its place,
   * where it is and paused or not as it is (see the start effect). Looked for after each of
   * [looks] ms; in vain, [otherwise] is what happens.
   */
  const otherFile = (looks: number[], otherwise: () => void) => {
    if (!onOtherFileRef.current) return otherwise()
    const my = loadGen.current
    asking.current = awaiting.current = true
    setWaiting(true)
    /** After each wait: is it there? 'moved': another title by now, or a seek that asks for itself. */
    const found = async (waits: number[], says: boolean): Promise<boolean | 'moved'> => {
      for (const ms of waits) {
        if (ms > 0) {
          if (says) showNotice(LOOKING_FOR_NEW_FILE)
          await new Promise((r) => window.setTimeout(r, ms))
        }
        if (my !== loadGen.current) return 'moved'
        movesTo.current = item.id
        heard.current = audioTracks.find((t) => t.index === audioIndexRef.current) ?? null
        if (await (onOtherFileRef.current?.() ?? Promise.resolve(false)).catch(() => false)) return true
        movesTo.current = null
        if (my !== loadGen.current) return 'moved'
      }
      return false
    }
    void (async () => {
      if (await found(looks, true)) return
      setNotice(null)
      otherwise()
      if (looks.length > 1) await found(NEW_FILE_LATER_MS, false)
    })()
  }
  const tryAgainRef = useRef(tryAgain)
  tryAgainRef.current = tryAgain

  const seekTo = useCallback(
    (t: number, auto = false) => {
      const v = videoRef.current
      if (!v) return
      t = Math.max(0, Math.min(duration || Infinity, t))
      // The viewer going back to before a segment gets it skipped again; back into it, they
      // asked to see it (the Skip button is there).
      if (!auto) for (const s of source?.segments ?? []) if (t * 1000 < s.startMs) skipped.current.delete(segKey(s))
      // Where the viewer is now, even before the stream gets there: leaving right after a
      // seek out of the buffer (the element still empty) saved the position before it.
      lastAbs.current = askedStart.current = t
      setCurrent(t)
      // Out of the opening or the end credits: their button goes now, not when the new place
      // plays (seconds on a slow link; pressed then, it went back to where they end).
      setSkip((s) => (s && t * 1000 >= s.startMs && t * 1000 < s.endMs ? s : null))
      // Saved once the seeking settles (one report after a run of skips), not at the next
      // 10 s tick: a crash or a killed tab right after a skip resumed from before it.
      if (seekReport.current) window.clearTimeout(seekReport.current)
      seekReport.current = window.setTimeout(() => reportRef.current(true), 1500)
      // The viewer moved: cuts before this no longer count as "in a row".
      reopens.current.reset()
      const m = modeRef.current
      if (opening.current !== null) {
        // No stream holds the place: the one on its way (or the one asked for when the
        // server is back) opens at the new one instead. After an error nothing is on its
        // way: it is tried again there.
        opening.current = t
        if (errorNow.current) reload(t, audioIndexRef.current)
        else if (m.kind === 'direct' && v.readyState === 0) v.currentTime = t
        return
      }
      // Another quality is on its way behind the picture: it is what plays from the new place.
      if (coming.current) return reload(t, audioIndexRef.current)
      const rel = m.kind === 'server' ? t - m.offset : t
      if (m.kind === 'direct' || seeksWithin(v, rel)) {
        v.currentTime = rel
        clock.current.reset(v) // (now, not once it has got there: a cut in between goes on from here)
      } else reload(t, audioIndexRef.current)
    },
    [duration, reload, source],
  )

  // ---- start: token, stream, subtitles, trickplay ----
  useEffect(() => {
    const v = videoRef.current
    if (!v || !source) return
    let live = true
    setError(null)
    setAdvisory(true)
    // The previous episode's seek previews: its tile size and sheet numbers must not be used
    // with this source's images while the new manifest loads (or at all, if it has none).
    setTrick(null)
    tokenRef.current = ''
    lastAbs.current = 0 // a new item: never carry the last one's position over
    lastMoved.current = { pos: -1, at: 0, tracks: '' }
    if (seekReport.current) window.clearTimeout(seekReport.current) // a seek in the last item is not this one's
    // The same title in another file (see otherFile): it goes on where it is, as it is.
    const goesOn = movesTo.current === item.id
    movesTo.current = null
    started.current = false
    // It plays by itself, whatever the last title did (a next episode was left paused once).
    means(!goesOn || meantToPlay.current)
    asking.current = awaiting.current = true
    setWaiting(true)
    resumeWhenBack.current = false
    setAway(false)
    // Where it goes on from: a watched episode with a position is a rewatch under way, and
    // resumed, as the apps do; from the start when the position is in the last seconds or
    // past this file's end. No stream holds it yet, and the element (and the mode) still
    // say where the last title was.
    const at = goesOn ? Math.min(opening.current ?? 0, duration || Infinity) : resumeFrom((item.userData?.positionMs ?? 0) / 1000, duration)
    opening.current = askedStart.current = at
    modeRef.current = { kind: 'direct' }
    setCurrent(at)
    setBuffered(0)
    quietTries.current = 0
    dropQuiet()
    tokenRenewed.current = false
    lastSent.current = ''
    refusedInRow.current = 0
    setPlaceTrouble(null)
    // The first report waits a full interval after the start, like every later one.
    lastReport.current = Date.now()
    setNotice(null)
    if (goesOn) showNotice(IN_THE_NEW_FILE)
    const subs = createSubtitleRenderer(v, (names) => {
      if (!live) return
      showNotice(`${names.length === 1 ? `The subtitle font ${names[0]} didn't` : `${names.length} subtitle fonts didn't`} load, so some signs may look wrong.`)
    })
    subsRef.current = subs
    // This item's own tracks, not the previous episode's (the Player is reused).
    const tracks = initialTracks(item, source, audioTracks, subTracks, goesOn ? heard.current : null)
    setAudioIndex(tracks.audio)
    setSubIndex(tracks.sub)
    setSubsOn(tracks.subsOn)
    setTracksOf(item.id)
    ownTracks.current = { audio: goesOn ? ownTracks.current.audio : tracks.ownAudio, sub: tracks.ownSub }
    skipped.current.clear()
    if (wishRef.current.on === null) {
      wishRef.current = { quality: prefs.get().quality, on: null }
      setWish(wishRef.current)
    }
    setSkip(null)
    // Asked first: a file this browser has no decoder for starts as a conversion, not as
    // "This file cannot be played in this browser".
    canPlayVideo(srcVideo).then((ok) => {
      if (!live) return
      playableRef.current = ok
      setPlayable(ok)
      autoBegins()
      // (From where the viewer went meanwhile, if anywhere.)
      const loading = load(absTime(), tracks.audio)
      const my = loadGen.current
      // Opened while the server was away (its media token could not be had): wait for it.
      loading.catch((e: unknown) => {
        if (live) loadFailed(e, my)
      })
    })
    api.trickplay(source.id).then((m) => live && setTrick(m)).catch(() => undefined)
    const t = setTimeout(() => live && setAdvisory(false), 7000)
    return () => {
      live = false
      loadGen.current++ // a load still in flight for this item stops at its next await
      clearTimeout(t)
      if (noticeTimer.current) clearTimeout(noticeTimer.current)
      reportRef.current(true, undefined, true)
      subs.destroy()
      subsRef.current = null
      dropComing()
      const last = onScreen.current ?? v // (another one than at the start, once the quality was changed)
      last.removeAttribute('src')
      last.load()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [item.id, sourceId, source?.size])

  // ---- video events ----
  useEffect(() => {
    const v = videoRef.current
    if (!v || !source) return
    // Auto-skip: the jump over an intro or outro the playhead is in (once per segment: where
    // the jump lands can still be inside it, see skipped). [earlyMs]: how far before a
    // segment counts as in it (the timer below fires a few ms either side of its start).
    const autoSkipped = (t: number, earlyMs = 0): boolean => {
      if (!prefs.get().autoSkip || v.paused || v.seeking) return false
      const ms = t * 1000
      const seg = (source.segments ?? []).find((s) => (s.type === 'intro' || s.type === 'outro') && ms >= s.startMs - earlyMs && ms < s.endMs - 1000)
      if (!seg || skipped.current.has(segKey(seg))) return false
      skipped.current.add(segKey(seg))
      setSkip(null)
      seekTo(seg.endMs / 1000, true)
      return true
    }
    // Checked at each time update only, up to a quarter of a second of an opening showed
    // before the jump (Chrome's updates are that far apart): a segment that starts within
    // the next second gets a timer, from where the playhead is and how fast it goes, set
    // again at each update and dropped on a pause, a seek or a change of speed.
    let skipTimer: number | null = null
    const dropSkipTimer = () => {
      if (skipTimer != null) window.clearTimeout(skipTimer)
      skipTimer = null
    }
    const armSkipTimer = (t: number) => {
      dropSkipTimer()
      if (!prefs.get().autoSkip || v.paused || v.seeking) return
      const ms = t * 1000
      const next = (source.segments ?? [])
        .filter((s) => (s.type === 'intro' || s.type === 'outro') && s.startMs > ms && !skipped.current.has(segKey(s)))
        .sort((a, b) => a.startMs - b.startMs)[0]
      if (!next) return
      const wait = (next.startMs - ms) / (v.playbackRate || 1)
      if (wait > 1000) return
      skipTimer = window.setTimeout(() => {
        skipTimer = null
        autoSkipped(absTime(), 50)
      }, wait)
    }
    const onTime = () => {
      const m = modeRef.current
      // A jump nobody asked for (no seek): a server stream that ran out. Neither shown nor
      // reported (it would mark the episode watched); 'ended' follows and reopens it.
      if (!clock.current.tick(v, m.kind === 'server')) return
      if (opening.current !== null) return // the element's time, not the viewer's place
      const t = absTime()
      reopens.current.progress(t) // real playback: far enough past a reopening, it recovered
      setCurrent(t)
      const off = m.kind === 'server' ? m.offset : 0
      if (v.buffered.length) setBuffered(off + v.buffered.end(v.buffered.length - 1))
      if (!v.paused) report()
      if (autoSkipped(t)) return
      const ms = t * 1000
      const seg = (source.segments ?? []).find((s) => (s.type === 'intro' || s.type === 'outro') && ms >= s.startMs && ms < s.endMs - 1000) ?? null
      const p = prefs.get()
      // The button stays for the window, or the whole segment when the window is 0.
      setSkip(seg && (p.skipWindowSec === 0 || ms < seg.startMs + p.skipWindowSec * 1000) ? seg : null)
      armSkipTimer(t)
    }
    const onPlay = () => {
      if (v.paused) return // paused again before the browser said it had been started
      means(true)
      // Playing again after a pause that was reported: said at once (the state alone, no
      // second report of the same position), or "Now playing" showed it paused until the
      // next timed report, up to ten seconds later.
      if (lastState.current === 'paused') {
        lastState.current = 'playing'
        api.playState(item.id, 'playing').catch(() => undefined)
      }
    }
    // ---- a stream that stopped sending (WP-2) ----
    let stallTimer: number | null = null
    /** The server is being asked about a stream that stands still. */
    let stuck = false
    const dropStall = () => {
      if (stallTimer != null) window.clearTimeout(stallTimer)
      stallTimer = null
      stuck = false
    }
    const watchStall = () => {
      dropStall()
      stallTimer = window.setTimeout(onStall, STALL_MS)
    }
    // Something came, if not enough to play yet: it has not stopped sending.
    const onProgress = () => {
      if (stallTimer != null || stuck) watchStall()
    }
    // The file's header is in: it goes to the place it was opened for (a browser may have
    // dropped it, set before this), and holds it from here on.
    const onHeader = () => {
      const to = opening.current
      if (to === null || modeRef.current.kind !== 'direct' || v.readyState < 1) return
      opening.current = null
      if (Math.abs(v.currentTime - to) > 0.01) v.currentTime = to
    }
    const onStall = () => {
      stallTimer = null
      if (v.paused && !awaiting.current) return
      stuck = true
      // Asked of the server, as a failure is: away, it is waited for; the token refused,
      // renewed; the file gone, said. Served, the stream is opened again where it was, as
      // a cut is, and said after a few in a row.
      askServer(() => {
        const at = absTime()
        if (reopens.current.used >= MAX_REOPENS) {
          opening.current = at
          report(true, at)
          return STOPPED_SENDING
        }
        reopens.current.reopened(at)
        reload(at, audioIndexRef.current)
        return null
      }, false, () => stuck)
    }
    // The spinner, and the watch on it, end with whatever ends the wait: playing, a pause,
    // a new stream, a failure. It was cleared only by playing, and stayed over a film that
    // had stopped (WP-3).
    const endWait = () => {
      dropStall()
      awaiting.current = false
      setWaiting(false)
    }
    // The stream before is gone; the next one's spinner may be up already, and it is watched
    // from when it is asked for (one that opens paused never says 'waiting').
    const onEmptied = () => {
      dropStall()
      if (!awaiting.current) setWaiting(false)
    }
    const onNewStream = () => {
      if (awaiting.current) watchStall()
    }
    // A picture is there, or all that a paused browser fetches for now. A stream that is to
    // play ends the wait when it plays.
    const onPicture = () => {
      awaiting.current = false
      if (v.paused && !meantToPlay.current) endWait()
    }
    const onPause = () => {
      if (!v.paused) return // started again before the browser said it had been paused
      askedAt.current = null // (what it takes from here on is the viewer's time)
      if (coming.current?.over.held) return // it stands until the new quality is there: nobody paused it
      if (!awaiting.current) endWait() // (nothing to show yet: it is still waited for)
      dropSkipTimer()
      // The viewer's: the button, the media keys, the system's controls. A stream that failed
      // pauses too, its error set, and so does one that ran out (see onEnd): they are meant
      // to go on.
      if (!v.error && !v.ended) means(false)
      // A server stream that ran out pauses at the header's duration before 'ended': not
      // where the viewer is (reported, it marked the episode watched).
      if (!clock.current.pauseIsReal(v, modeRef.current.kind === 'server')) return
      report(true)
    }
    const onWaiting = () => {
      setWaiting(true)
      if (!v.paused && stallTimer == null) watchStall()
    }
    const onPlaying = () => {
      endWait()
      if (askedAt.current !== null) took.current = performance.now() - askedAt.current
      askedAt.current = null
      tokenRenewed.current = false // the token in use works: a later refusal may be renewed again
      quietTries.current = 0 // and a later refusal is asked again quietly from a fresh count
      // A stream that had been given up went on by itself (a link that only lost packets for
      // a while): the wait is over, and so is what was said about it. It went back to where
      // it had stopped once the server was looked at again, up to 15 s later. Where the
      // viewer went meanwhile is gone to.
      const to = opening.current
      if (to === null || !(resumeWhenBack.current || quietTimer.current !== null || errorNow.current)) return
      resumeWhenBack.current = asking.current = false
      dropQuiet()
      setAway(false)
      setError(null)
      means(true)
      opening.current = null
      const m = modeRef.current
      const here = (m.kind === 'server' ? m.offset : 0) + v.currentTime
      if (Math.abs(to - here) > 1) seekTo(to)
    }
    // A server stream (transcode or remux) that ended or dropped well before the end of
    // the file is a lost connection, not the end: the server ends a stream nobody read for
    // a long time (a long pause), and restarts end them too. Reopened where it was, a few
    // times in a row; it used to count as the end of the episode (marked watched, on to
    // the next one with autoplay) or stop with "Try again".
    // 'end' (the real end), 'reopened', or 'lost': cut too often in a row. Lost is said and
    // saved where the stream got to, never taken for the end (that marked the episode
    // watched at the header's duration and moved on to the next one).
    // [ranOut]: it was playing, and the browser paused it at its end: it is to go on playing.
    // One that broke while the viewer had it paused stays so.
    const reconnect = (ranOut = false): 'end' | 'reopened' | 'lost' => {
      const m = modeRef.current
      // Where the stream really got to (StreamClock): the playhead and buffered both say
      // "the end" once Chrome has jumped there.
      const e = streamEnded(m, clock.current.playedTo, duration, reopens.current.used)
      if (e.kind === 'end' || m.kind !== 'server') return 'end'
      const at = clock.current.playedTo > 0 ? e.at : absTime() // (it showed nothing: where it was to start)
      if (e.kind === 'lost') {
        opening.current = askedStart.current = at
        meantToPlay.current ||= ranOut
        report(true, at)
        const my = loadGen.current
        // Cut again and again: by a server that went away (it is waited for), or not.
        void connection.check().then((up) => {
          if (my !== loadGen.current) return
          if (up) setError('The connection to the server keeps dropping. Try again.')
          else waitForServer()
        })
        return 'lost'
      }
      reopens.current.reopened(at)
      reload(at, audioIndexRef.current, ranOut) // (another sound may have been picked while the server was away)
      return 'reopened'
    }
    // The file's own picture failed in the browser (no decoder after all, or one that gave
    // up on it), played as it is or remuxed (its sound rewritten, the picture as it is):
    // once per file, go on as a conversion from where it was. A remux used to stop with
    // "The video could not be decoded", where the server's conversion carries on.
    const ownPicture = () => made.current === null
    const convertInstead = (): boolean => {
      if (!ownPicture() || !playableRef.current) return false
      playableRef.current = false
      setPlayable(false)
      autoBegins()
      // From where it was, or, when it never started, from where it was meant to.
      reload(absTime(), audioIndexRef.current)
      return true
    }
    // A picture that never comes: a browser with no decoder for a file's video but one for
    // its sound raises no error, it plays the sound over a black picture (a codec canPlay
    // did not know, or one the browser says it has and then drops). Once the stream has
    // data, a file with a video track whose element has no picture goes on as a conversion,
    // as a decode error does (once per file; a conversion is never second-guessed).
    const hasPicture = (source.streams ?? []).some((s) => s.type === 'video')
    let pictureLooked = false
    const lookForPicture = () => {
      if (pictureLooked || v.readyState < 2) return
      pictureLooked = true
      if (hasPicture && v.videoWidth === 0) convertInstead()
    }
    const newStream = () => {
      pictureLooked = false
    }
    /**
     * Something failed under the stream: the server is asked about the same file first. Away,
     * the player waits for it; the media token refused, a new one is asked for, once; the
     * file gone or refused, that is said; served, [served] decides (null: go on with that).
     * Once [still] says no (the stream went on meanwhile), the answer is of no use.
     */
    const askServer = (served: (length: number | null) => string | null, failedStream = false, still = () => true) => {
      const my = loadGen.current
      // The stream that failed, when it was the server's (a conversion or a remux refused:
      // its own answer says why); else the file itself, which says whether the server is
      // there and the file still is. Only the file was asked, so a busy conversion was
      // taken for one this browser could not play (WP-5), and a busy remux was converted
      // instead, a dearer job for a busy server (WP-6).
      const server = failedStream && modeRef.current.kind === 'server' && !!v.src
      // The stream is given up: it holds the viewer's place no longer.
      const gone = () => {
        opening.current ??= absTime()
      }
      const renew = () => {
        tokenRenewed.current = true
        tokenRef.current = '' // the load asks for a new one
        reload(absTime(), audioIndexRef.current)
      }
      lookAtStream(server ? v.src : api.streamUrl(source.id, tokenRef.current), server).then((look) => {
        if (my !== loadGen.current || !still()) return // a newer load replaced this stream meanwhile
        if (look.kind === 'away') {
          void connection.check().then((up) => {
            if (my !== loadGen.current || !still()) return
            gone()
            if (up) later(NO_ANSWER_WAIT_SEC, "Couldn't reach the server. Check the connection and try again.", 'net')
            else waitForServer()
          })
          return
        }
        gone()
        if (look.kind === 'expired') {
          // (Refused for another file under the old one's name: its tracks and length first.)
          if (look.replaced && !tokenRenewed.current) return otherFile([0], renew)
          if (tokenRenewed.current) return setError(TOKEN_EXPIRED)
          return renew()
        }
        if (look.kind === 'busy') return later(look.waitSec, look.words)
        if (look.kind === 'refused') {
          if (look.final) return otherFile(started.current ? NEW_FILE_LOOKS_MS : [0], () => setError(look.words, 'final'))
          return setError(look.words, 'other')
        }
        const text = served(look.length)
        if (text === FILE_REPLACED) return otherFile([0], () => setError(text))
        if (text) setError(text)
      })
    }
    // A decode error that is a stream cut in the middle of a fragment (decodeErrorIsCut):
    // reopened where it got to and counted like any other cut. Its place is where the stream
    // got to, or where it was meant to start when it had not got there yet (a remux starts
    // at the keyframe before: the same packet failing again is then still the same place).
    const cutMidFragment = (): boolean => {
      const m = modeRef.current
      if (m.kind !== 'server') return false
      const place = Math.max(m.offset + clock.current.playedTo, askedStart.current)
      if (!decodeErrorIsCut(m, clock.current.playedTo, place, lastDecodeCut.current)) return false
      lastDecodeCut.current = place
      return reconnect() !== 'end'
    }
    const onError = () => {
      endWait()
      const code = v.error?.code
      if (code === 2 && reconnect() !== 'end') return
      if (code === 3 && cutMidFragment()) return
      if (code === 3 && convertInstead()) return
      opening.current ??= absTime()
      if (code === 2 && modeRef.current.kind === 'direct') {
        // The file itself, cut off (the server went away, or the link's token ran out at a
        // seek): asked about, before giving up on it. Another size than the file opened is
        // another file in its place (replaced on the disk): said as such, and Try again
        // plays the new copy (it was "the connection dropped", WP-7).
        askServer((length) => (length != null && source.size && length !== source.size ? FILE_REPLACED : 'The connection to the server dropped while playing. Try again.'))
        return
      }
      if (code !== 4) {
        // (Never "Playback error 1": a number the browser gave says nothing to a person.)
        setError(code === 2 ? 'The connection to the server dropped while playing. Try again.' : code === 3 ? 'The video could not be decoded.' : code === 1 ? 'The video stopped loading. Try again.' : 'This browser could not play the video. Try again.')
        return
      }
      // Code 4 ("source not supported") is also what the browser reports when the URL
      // answers 404 (the file was deleted or replaced), 401 / 403 (the media token
      // expired) or nothing at all (the server is away): ask the server about the same
      // file before blaming the codec.
      const direct = modeRef.current.kind === 'direct'
      const own = ownPicture()
      askServer(() => {
        if (own && convertInstead()) return null
        return direct ? 'This file cannot be played in this browser (unsupported video or audio codec).' : 'The server could not prepare a stream this browser can play.'
      }, true)
    }
    const onEnd = () => {
      if (reconnect(true) !== 'end') return
      dropComing()
      // (With another to go on with nothing stops: the controls came up over the change to it.)
      if (!autoplayRef.current || !nextRef.current) means(false)
      report(true)
      if (autoplayRef.current) onEnded?.()
    }
    // A seek, or a new stream (its clock starts again at 0), is where playing goes on from.
    const onSeeked = () => clock.current.reset(v)
    const off = new AbortController()
    // (A video whose place another took has a few things to say still: they are not the film's.)
    const on = (type: string, fn: () => void) => v.addEventListener(type, () => { if (videoRef.current === v) fn() }, { signal: off.signal })
    on('seeked', onSeeked)
    on('loadstart', onSeeked)
    on('loadstart', newStream)
    on('loadeddata', lookForPicture)
    on('timeupdate', lookForPicture)
    on('seeking', dropSkipTimer)
    on('ratechange', dropSkipTimer)
    on('loadedmetadata', onHeader)
    on('timeupdate', onTime)
    on('play', onPlay)
    on('pause', onPause)
    on('waiting', onWaiting)
    on('playing', onPlaying)
    on('error', onError)
    on('ended', onEnd)
    on('emptied', onEmptied)
    on('loadstart', onNewStream)
    on('progress', onProgress)
    on('loadeddata', onPicture)
    on('suspend', onPicture)
    return () => {
      dropSkipTimer()
      dropStall()
      off.abort()
    }
  }, [source, absTime, report, onEnded, seekTo, reload, duration, srcHeight, screens.front, dropComing])

  // ---- volume, rate, fullscreen ----
  useEffect(() => {
    const v = videoRef.current
    if (!v) return
    v.volume = volume
    v.muted = muted
    try {
      localStorage.setItem('roxy.volume', String(volume))
    } catch {
      /* storage blocked or full: the volume lasts for this page */
    }
  }, [volume, muted, screens.front])
  useEffect(() => {
    const v = videoRef.current
    rateRef.current = rate
    if (v) v.playbackRate = rate
  }, [rate, screens.front])
  // ---- subtitles follow the picked track and the on / off switch ----
  useEffect(() => {
    const subs = subsRef.current
    if (!subs || !source || tracksOf !== item.id) return
    const track = subsOn ? (subTracks.find((s) => s.index === subIndex) ?? null) : null
    // The delay set on this track of this title, or none (another track starts at none).
    const delay = savedSubDelay(item.id, subIndex)
    subDelayRef.current = delay
    setSubDelay(delay)
    subs.setDelay(delay)
    subsFailed.current = false
    subs.setTrack(source.id, track).catch((e: unknown) => {
      if (subsRef.current !== subs) return
      // Loaded again when the server is back (they stayed off, the switch saying on: WP-15),
      // and the server's reference said when it was its own failure.
      subsFailed.current = true
      const ref = (e as { ref?: string } | null)?.ref
      showNotice(ref ? `${SUBS_FAILED} Reference ${ref}.` : SUBS_FAILED)
    })
  }, [subIndex, subsOn, source, subTracks, showNotice, tracksOf, item.id, subsTry])
  useEffect(() => connection.onBack(() => { if (subsFailed.current) setSubsTry((n) => n + 1) }), [])
  /** The viewer moves the shown subtitles by [by] seconds (later when above 0), or back to none (null). */
  const moveSubDelay = (by: number | null, say = false) => {
    if (!subsOn || subIndex == null) return
    const d = by == null ? 0 : clampDelay(subDelayRef.current + by)
    subDelayRef.current = d
    setSubDelay(d)
    subsRef.current?.setDelay(d)
    saveSubDelay(item.id, subIndex, d)
    if (say) showNotice(`Subtitle timing ${delayLabel(d)}`)
  }

  // ---- controls visibility ----
  const poke = useCallback(() => {
    setVisible(true)
    if (hideTimer.current) window.clearTimeout(hideTimer.current)
    hideTimer.current = window.setTimeout(() => {
      if (menu === 'none') setVisible(false)
    }, HIDE_AFTER_MS)
  }, [menu])
  useEffect(() => {
    if (!playing || menu !== 'none') setVisible(true)
    else poke()
  }, [playing, menu, poke])
  // The bar held still under a finger or a pointer: the controls stay, and go a while after it is let go.
  const [dragging, setDragging] = useState(false)
  const onDrag = useCallback((on: boolean) => {
    setDragging(on)
    poke()
  }, [poke])

  const togglePlay = useCallback(() => {
    const v = videoRef.current
    if (!v) return
    if (errorNow.current) {
      if (errorNow.current.kind !== 'final') tryAgainRef.current()
      return
    }
    if (meantToPlay.current) {
      means(false)
      if (!awaiting.current) setWaiting(false) // (one not started yet says nothing of a pause)
      v.pause()
    } else if (asking.current || resumeWhenBack.current || v.error) {
      means(true)
      if (resumeWhenBack.current) void connection.check() // looked at now, not at its next turn
    } else {
      means(true)
      void startPlaying()
    }
  }, [startPlaying, means])
  const toggleFullscreen = useCallback(() => {
    const box = boxRef.current
    if (!box) return
    if (document.fullscreenElement) void document.exitFullscreen()
    else void box.requestFullscreen().catch(() => undefined)
  }, [])

  // ---- chapters ----
  const chapters = useMemo(() => chaptersOf(source, duration), [source, duration])
  const chapter = chapterAt(chapters, shown)
  const goToChapter = (c: ChapterMark) => {
    setMenu('none')
    seekTo(c.start)
  }

  // ---- keyboard ----
  usePlayerKeys({
    togglePlay,
    seekBy: (sec) => seekTo(absTime() + sec),
    volumeBy: (d) => setVolume((x) => Math.min(1, Math.max(0, x + d))),
    toggleFullscreen,
    toggleMute: () => setMuted((m) => !m),
    toggleSubs: () => {
      ownTracks.current.sub = true
      setSubsOn((x) => !x)
    },
    subDelayBy: (sec) => moveSubDelay(sec, true),
    next: next && onNext ? onNext : null,
    chapter: chapters.length
      ? (by) => {
          const to = chapterStep(chapters, absTime(), by)
          if (to) goToChapter(to)
        }
      : null,
    closeMenu: () => setMenu('none'),
    poke,
  })


  const changeAudio = (idx: number) => {
    ownTracks.current.audio = true
    reopens.current.reset()
    setAudioIndex(idx)
    setMenu('none')
    if (!resumeWhenBack.current) reload(absTime(), idx) // (else it goes on with it when the server is back)
    lastReport.current = 0
  }
  /**
   * Another quality (or the file itself: null) without a break: its stream opens behind the
   * picture, from some seconds ahead, and takes its place when the film is there (ChangeOver).
   * With the film paused, or nothing left of the old stream to play on, it opens where the
   * viewer is and the picture stands meanwhile. What cannot be had so is opened as every
   * other stream is, with the picture gone until it comes.
   *
   * [by]: Auto's doing. On its way down that is said in words of its own. On its way up the
   * other stream is only tried: it takes its place if it comes in fast enough, and nothing is
   * seen or said of it if not. [brings]: seconds of the film a second that came in of what
   * plays, lately.
   */
  const changeOver = async (conversion: Conversion | null, audio: number | null, by?: 'down' | 'up', brings = 0): Promise<void> => {
    dropComing()
    const my = change.current
    const load = loadGen.current
    const stale = () => my !== change.current || load !== loadGen.current
    const old = videoRef.current
    if (!old || !source) return
    const { chosen, mp4, direct } = wayTo(conversion, audio)
    const from = absTime()
    // What the last one took says nothing of a line that got slow since: the lighter one gets as
    // long as the film lasts, with what half the line still brings of it meanwhile. (Of a
    // conversion Chrome does not tell how much more it has.)
    const left = (readTo(old, old.currentTime) - old.currentTime) / Math.max(rateRef.current - brings / 2, rateRef.current / 2) - 0.5
    const usual = leadSec(took.current)
    const ahead = by === 'up' ? TRY_LEAD_SEC : by !== 'down' ? usual : Math.min(LEAD_SEC, Math.max(left, modeRef.current.kind === 'direct' ? 1 : usual))
    const lead = ahead * rateRef.current
    const stands = old.paused || old.readyState < 3 || from + lead > duration - LAST_SEC
    if (by === 'up' && stands) return
    let at = stands ? from : from + lead
    if (!conversion) {
      // The file's own picture begins at a keyframe, so that is where they change places. A
      // copied one has no other beginning; and from the file itself everything since the
      // keyframe before the place is read first, up to ten seconds of the film (17 s of a
      // standing picture, on a line of 3 Mbit/s and a file of 4; no matter on a fast one).
      let zero: number | null = null
      for (const on of stands ? [] : direct && ahead < LEAD_SEC ? [lead] : [lead, lead + GOP_SEC]) {
        zero = await api.remuxStart(source.id, Math.min(from + on, duration - LAST_SEC)).catch(() => null)
        if (stale()) return
        if (zero !== null && zero >= absTime() + lead / 2) break
        zero = null
      }
      if (zero === null && !direct) return by === 'up' ? auto.current.up.failed() : reload(absTime(), audioIndexRef.current)
      at = zero ?? at
    }
    const mode: Mode = direct ? { kind: 'direct' } : { kind: 'server', audio: chosen?.index ?? null, offset: at }
    const id = ++lastScreen.current
    flushSync(() => {
      setScreens((s) => ({ front: s.front, all: [s.front, id] }))
      if (!by) setChanging(`Changing to ${conversion ? conversion.label : 'the original'}\u2026`)
    })
    const el = elements.current.get(id)
    if (!el || stale()) return
    const trial = new Trial()
    const start = direct ? at : 0
    const look = () => trial.look(performance.now(), readTo(el, start) - start, el.networkState === el.NETWORK_IDLE && el.readyState >= 3)
    el.addEventListener('progress', look)
    // (What plays shares the line with what is tried: both together are what it carries.)
    const played = { ms: performance.now(), end: readTo(old, old.currentTime), kbps: made.current ? streamKbps(made.current) : srcKbps }
    const noteTrial = (short: boolean) => {
      const takes = conversion ? streamKbps(conversion) : srcKbps
      if (trial.pace === null || takes <= 0 || (!short && !trial.tells)) return
      const beside = (Math.max(0, readTo(old, old.currentTime) - played.end) * 1000) / Math.max(1, performance.now() - played.ms)
      noteLine(trial.pace * takes + beside * played.kbps, short)
      if (short) measureAnew()
    }
    const over = new ChangeOver({
      front: old,
      back: el,
      at,
      start,
      place: absTime,
      tried: by === 'up' ? () => { look(); return trial.fastEnough } : undefined,
      meant: () => meantToPlay.current,
      onReady: (ms) => {
        took.current = ms
      },
      prepare: (b) => {
        b.volume = sound.current.volume
        b.muted = sound.current.muted
        b.playbackRate = rateRef.current
      },
      onHold: () => {
        // (Play and Pause say what is meant from here on, as while any stream opens.)
        asking.current = awaiting.current = true
        setWaiting(true)
      },
      onShow: () => {
        coming.current = null
        look()
        noteTrial(false)
        change.current++
        frontRef.current = id
        videoRef.current = onScreen.current = el
        modeRef.current = mode
        made.current = conversion
        if (by === 'up') {
          autoTakes(conversion)
          auto.current.up.had()
        }
        askedStart.current = at
        clock.current = new StreamClock()
        clock.current.reset(el)
        asking.current = awaiting.current = false
        tokenRenewed.current = false
        quietTries.current = 0
        subsRef.current?.setVideo(el, direct ? 0 : at)
        empty(old)
        flushSync(() => {
          setScreens({ front: id, all: [id] })
          setChanging(null)
          setWaiting(false)
        })
        if (!meantToPlay.current) el.pause()
      },
      onGiveUp: (why) => {
        if (by === 'up') {
          if (why === 'late' || why === 'dry') noteTrial(true)
          dropComing()
          auto.current.up.failed()
          return
        }
        if (why === 'dry') void changeOver(conversion, audioIndexRef.current, by)
        else reload(absTime(), audioIndexRef.current)
      },
    })
    coming.current = { id, el, over, look, tried: by === 'up' }
    el.src = conversion
      ? api.transcodeUrl(source.id, conversion, chosen?.index ?? null, at, tokenRef.current, mp4)
      : direct
        ? api.streamUrl(source.id, tokenRef.current, isMatroska(source.container))
        : api.remuxUrl(source.id, chosen?.index ?? null, at, tokenRef.current, mp4)
    if (direct) el.currentTime = at
    over.begin()
  }
  const changeQuality = (q: QualityChoice) => {
    wishRef.current = { quality: q, on: item.id }
    setWish(wishRef.current)
    if (q === 'auto') autoBegins(started.current)
    setMenu('none')
    reopens.current.reset() // a new stream the viewer asked for: a fresh start
    if (resumeWhenBack.current) return // (it goes on with it when the server is back)
    const v = videoRef.current
    const waits = !!coming.current?.over.held
    // A picture is up to play on, or to stand (the browser's own small window shows one video, and closes with it).
    const up = !!v && !errorNow.current && opening.current === null && started.current && (waits || (!asking.current && !awaiting.current)) && v.readyState >= 2 && !v.seeking && !v.ended && document.pictureInPictureElement !== v
    if (!up) return reload(absTime(), audioIndex)
    const to = conversionOf(wishRef.current, playableRef.current)
    if (!sameStream(to, made.current)) return void changeOver(to, audioIndex)
    // Back to what is on the screen: it plays on.
    dropComing()
    if (!waits) return
    asking.current = awaiting.current = false
    setWaiting(false)
    if (meantToPlay.current) void startPlaying()
  }

  // ---- what the line carries, and Auto (autoQuality.ts) ----
  /** How the stream on the screen comes in: [el] and [src] say which one that is. */
  const line = useRef({ pace: new Pace(), slow: new SlowLink(), el: null as HTMLVideoElement | null, src: '', of: '', settled: 0, full: -Infinity, at: -1, noted: 0 })
  /** What the line carries is seen anew: it was another one before, or is not what it was. */
  const measureAnew = () => {
    line.current.pace.begin()
    line.current.noted = 0
  }
  const lineBegins = (v: HTMLVideoElement, now: number) => {
    const l = line.current
    l.el = v
    l.src = v.src
    measureAnew()
    // (Opened again as it was: the stalls before still count.)
    const of = `${item.id} ${made.current?.id ?? 'file'}`
    if (of !== l.of) l.slow.reset()
    l.of = of
    l.full = -Infinity
    l.settled = now + LINE_SETTLE_MS
  }
  /** A look at it, twice a second, whatever was chosen: what is seen is what Auto begins the next film with. */
  const lookAtLine = () => {
    const v = videoRef.current
    const l = line.current
    if (!v || !source) return
    const now = performance.now()
    if (v !== l.el || v.src !== l.src) lineBegins(v, now)
    // (Firefox says it has enough to play on while it stands and gathers more.)
    const stands = v.readyState < 3 || v.currentTime === l.at
    l.at = v.paused ? -1 : v.currentTime
    if (errorNow.current || opening.current !== null || asking.current || resumeWhenBack.current || v.readyState === 0 || v.seeking || v.ended) {
      l.pace.rest()
      l.slow.notLooking(stands)
      l.settled = now + LINE_SETTLE_MS
      return
    }
    const rate = rateRef.current
    const end = readTo(v, v.currentTime)
    const ahead = (end - v.currentTime) / rate
    const c = coming.current
    if (c) {
      // (Two streams on the line: neither says what it carries.)
      l.pace.rest()
      l.slow.notLooking(stands)
      c.look()
      if (c.tried && ahead < LEAST_AHEAD_SEC && !v.paused) {
        dropComing()
        auto.current.up.failed()
      }
      return
    }
    l.pace.look(now, end)
    const takes = made.current ? streamKbps(made.current) : srcKbps
    if (l.pace.best !== null && takes > 0) {
      const kbps = l.pace.best * takes
      if (kbps > l.noted * 1.1) {
        l.noted = kbps
        noteLine(kbps, false)
      }
    }
    if (v.paused || now < l.settled) return l.slow.notLooking(stands)
    if (v.networkState === v.NETWORK_IDLE) l.full = now
    const pace = l.pace.now()
    const isAuto = wishRef.current.quality === 'auto'
    const all: Choice[] = isAuto ? choices(playableRef.current, srcHeight, srcKbps) : []
    const brings = l.pace.lately(LATELY_MS)
    if (l.slow.look(now, stands, pace === null ? null : pace / rate, ahead, brings === null ? null : brings / rate)) {
      l.slow.reset()
      const kbps = brings !== null && takes > 0 ? brings * takes : null
      if (kbps !== null) noteLine(kbps, true)
      measureAnew()
      const to = isAuto ? stepDown(all, takes, kbps === null ? null : kbps / rate) : null
      if (!to) return
      autoTakes(to.conversion)
      auto.current.up.slowed()
      showNotice(`Slow connection: playing at ${qualityRows(playableRef.current, srcHeight, srcKbps, to.conversion).find((r) => r.id === to.conversion?.id)?.label ?? ''}`)
      void changeOver(to.conversion, audioIndexRef.current, 'down', brings ?? 0)
      return
    }
    if (!isAuto) return
    const easy = !stands && (ahead >= EASY_AHEAD_SEC || now - l.full < FULL_SAYS_MS)
    const better = auto.current.up.look(now, easy, stands, all, takes, l.pace.best === null || takes <= 0 ? null : (l.pace.best * takes) / rate)
    if (!better) return
    auto.current.up.began() // (given up for the viewer's sake, a seek or another sound: tried again after as long)
    void changeOver(better.conversion, audioIndexRef.current, 'up')
  }
  const lookAtLineRef = useRef(lookAtLine)
  lookAtLineRef.current = lookAtLine
  useEffect(() => {
    const t = window.setInterval(() => lookAtLineRef.current(), LINE_LOOK_MS)
    return () => window.clearInterval(t)
  }, [])

  const converted = conversionOf(wish, playable, autoPick)
  // (Said while something is on its way: paused before the film got there, nothing is.)
  const saysChanging = changing && (playing || waiting) ? changing : null
  const changeSub = (idx: number | null) => {
    ownTracks.current.sub = true
    setSubIndex(idx)
    setSubsOn(idx != null)
    setMenu('none')
    lastReport.current = 0
  }

  const rating = item.officialRating ?? series?.officialRating
  const advisories = item.advisories?.length ? item.advisories : (series?.advisories ?? [])
  const hidden = !visible && playing && menu === 'none' && !dragging

  if (!source) return <div className="player player--empty">No media for this title.</div>

  return (
    <div ref={boxRef} className={'player' + (hidden ? ' player--hidden' : '')} style={shape ? ({ '--shape': shape } as React.CSSProperties) : undefined} onMouseMove={poke} onMouseLeave={() => playing && menu === 'none' && setVisible(false)}>
      {screens.all.map((id) => (
        <video key={id} ref={(el) => holdScreen(id, el)} className={id === screens.front ? undefined : 'player__behind'} aria-hidden={id === screens.front ? undefined : true} playsInline preload={id === 0 ? 'metadata' : 'auto'} onClick={togglePlay} onDoubleClick={toggleFullscreen} />
      ))}
      {waiting && !error && (
        <div className="player__wait">
          <div className="spinner" />
        </div>
      )}
      {advisory && rating && (
        <div className="player__advisory">
          <span className="player__age">{ageLabel(rating)}</span>
          {advisories.length > 0 && <span>{advisories.join(', ')}</span>}
        </div>
      )}
      {skip && tracksOf === item.id && (
        <button className="btn btn--white player__skip" onClick={() => seekTo(skip.endMs / 1000)}>
          {skip.type === 'intro' ? 'Skip intro' : 'Skip outro'}
        </button>
      )}
      {error && (
        <div className="player__error" role="alert">
          <div className="player__error-box">
            <p>
              <Said text={error} />
            </p>
            {/* A file that is gone stays gone: asking again gets the same (docs/api/errors.md). */}
            {errorKind !== 'final' && (
              <button type="button" className="btn btn--white" onClick={() => tryAgain()}>
                Try again
              </button>
            )}
          </div>
        </div>
      )}
      {!error && (away || placeTrouble || notice || saysChanging) && (
        <div className="player__notes">
          {away && (
            <div className="player__notice" role="status">
              {WAITING_FOR_SERVER}
            </div>
          )}
          {placeTrouble && !away && (
            <div className="player__notice player__notice--lasting" role="alert">
              {placeTrouble}
            </div>
          )}
          {notice && (
            <div className="player__notice" role="status">
              <Said text={notice} />
            </div>
          )}
          {saysChanging && (
            <div className="player__notice" role="status">
              {saysChanging}
            </div>
          )}
        </div>
      )}

      <div className="player__controls" onClick={(e) => e.stopPropagation()}>
        <SeekBar sourceId={source.id} duration={duration} current={shown} buffered={buffered} segments={source.segments ?? []} chapters={chapters} trick={trick} onSeek={seekTo} onDrag={onDrag} />
        <div className="controls">
          <button className="controls__btn" onClick={() => seekTo(absTime() - 10)} aria-label="Back 10 seconds">
            <IconReplay10 size={26} />
          </button>
          <button className="controls__btn" onClick={togglePlay} aria-label={playing ? 'Pause' : 'Play'}>
            {playing ? <IconPause size={30} /> : <IconPlay size={30} />}
          </button>
          <button className="controls__btn" onClick={() => seekTo(absTime() + 10)} aria-label="Forward 10 seconds">
            <IconForward10 size={26} />
          </button>
          <div className="controls__volume">
            <button className="controls__btn" onClick={() => setMuted((m) => !m)} aria-label={muted ? 'Unmute' : 'Mute'}>
              {muted || volume === 0 ? <IconVolumeOff size={26} /> : <IconVolume size={26} />}
            </button>
            <input type="range" min={0} max={1} step={0.05} value={muted ? 0 : volume} onChange={(e) => { setVolume(Number(e.target.value)); setMuted(false) }} aria-label="Volume" />
          </div>
          <div className="controls__time">
            {fmt(shown)} / {fmt(duration)}
          </div>
          {chapters.length > 0 ? (
            <div className="controls__chapters">
              <button className={'controls__chapter' + (menu === 'chapters' ? ' controls__chapter--open' : '')} onClick={() => setMenu((m) => (m === 'chapters' ? 'none' : 'chapters'))} aria-label={chapter >= 0 ? `Chapters: ${chapters[chapter].name}` : 'Chapters'} aria-expanded={menu === 'chapters'}>
                <span>{chapter >= 0 ? chapters[chapter].name : 'Chapters'}</span>
                <IconChevronRight size={18} />
              </button>
              {menu === 'chapters' && <ChaptersPanel chapters={chapters} current={chapter} onChapter={goToChapter} />}
            </div>
          ) : (
            <div className="controls__spacer" />
          )}
          {next && (
            <button className="controls__btn" onClick={onNext} aria-label="Next episode" title={next.title}>
              <IconSkipNext size={28} />
            </button>
          )}
          {(subTracks.length > 0 || audioTracks.length > 1) && (
            <div className="controls__menu-anchor">
              <button className={'controls__btn' + (menu === 'tracks' ? ' controls__btn--open' : '')} onClick={() => setMenu((m) => (m === 'tracks' ? 'none' : 'tracks'))} aria-label="Audio and subtitles">
                <IconSubtitles size={26} />
              </button>
              {menu === 'tracks' && (
                <TracksPanel audioTracks={audioTracks} audioIndex={audioIndex} onAudio={changeAudio} subTracks={subTracks} subIndex={subIndex} subsOn={subsOn} onSub={changeSub} subDelay={subDelay} onSubDelay={(by) => moveSubDelay(by == null ? null : by * SUB_DELAY_STEP)} />
              )}
            </div>
          )}
          <div className="controls__menu-anchor">
            <button className={'controls__btn controls__rate' + (menu === 'speed' ? ' controls__btn--open' : '')} onClick={() => setMenu((m) => (m === 'speed' ? 'none' : 'speed'))} aria-label="Playback speed">
              {rate}x
            </button>
            {menu === 'speed' && (
              <SpeedPanel speeds={SPEEDS} rate={rate} onRate={(r) => { setRate(r); setMenu('none') }} />
            )}
          </div>
          <div className="controls__menu-anchor">
            <button className={'controls__btn' + (menu === 'quality' ? ' controls__btn--open' : '')} onClick={() => setMenu((m) => (m === 'quality' ? 'none' : 'quality'))} aria-label="Settings">
              <IconSettings size={26} />
            </button>
            {menu === 'quality' && (
              <SettingsPanel autoplay={autoplay} onAutoplay={() => setAutoplay((a) => !a)} rows={qualityRows(playable, srcHeight, srcKbps, converted, wish.quality === 'auto')} quality={wish.quality === 'auto' ? 'auto' : (converted?.id ?? 'original')} onQuality={changeQuality} />
            )}
          </div>
          <button className="controls__btn" onClick={toggleFullscreen} aria-label="Fullscreen">
            <IconFullscreen size={26} />
          </button>
        </div>
      </div>
    </div>
  )
}
