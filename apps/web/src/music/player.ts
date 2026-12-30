// The music player: one for the whole app, alive across pages. It owns the queue and
// says what plays; the sound itself is the engine's (engine.ts). The bar and the pages
// read it and tell it what to do.
import { music, type MusicTrack } from '../api/music'
import { session } from '../api/session'
import { connection } from '../api/connection'
import { Engine, type EngineEvent, type EngineTrack } from './engine'
import { musicPrefs } from './prefs'
import { LineLimit, NOTE_LIGHTER, PACE_ENOUGH, SongPace, lighterFor, lighterOf, lineWay } from './slowLine'
import { toast } from './toast'
import { append, asEntries, emptyQueue, entered, heardEnough, insertNext, moveItem, nextIndex, previousIndex, removeAt, setShuffle, startQueue, type Queue, type Repeat } from './queue'
import { makePresence } from './presence'
import { chooseStream, inAlbumRun, levelGain, runsOn, type Stream } from './stream'
import { lookAtStream } from '../player/look'
import { CODE_WORDS } from '../api/words'
import { mediaPass } from '../app/mediaPass'

export interface PlayerState {
  queue: Queue
  /** What the listener asked for: playing or paused. */
  playing: boolean
  /** Playing was asked for and the sound has not started (or stopped to load more). */
  waiting: boolean
  shuffle: boolean
  repeat: Repeat
  /** 0 to 1. */
  volume: number
  muted: boolean
  /** The song that could not be played, in words; null when all is well. */
  error: string | null
  /** How the song playing is sent: the file itself, or converted. */
  stream: Stream | null
  /** What the queue was started from (an album, an artist, a playlist); null for songs picked from a list of songs. */
  from: PlayedFrom | null
  /** The kept queue could not be read back, in words (the bar's place says so, with Try again); null otherwise. */
  restoreFailed: string | null
}

/**
 * What a queue was started from: the album, the artist or the playlist whose tile, page
 * or menu played it. It is how that tile (and that page's Play) knows it is the one
 * playing. A song says which album it is on, but a song played from the list of all
 * songs is not "the album playing": pressed there, the album's tile starts the album.
 */
export interface PlayedFrom {
  kind: 'album' | 'artist' | 'playlist' | 'mix'
  id: string
}
export const samePlace = (a: PlayedFrom | null | undefined, b: PlayedFrom | null | undefined) => !!a && !!b && a.kind === b.kind && a.id === b.id

export interface Progress {
  /** Seconds into the song. */
  position: number
  /** The song's length in seconds (the file's own once known, else the library's). */
  duration: number
}

/** How long before a song's end the next one starts loading (at once when the join must be exact). */
export const PRELOAD_SECONDS = 20
/** Previous restarts the song when it is further in than this; before it, the song before. */
export const RESTART_AFTER_SECONDS = 3
/** Songs in a row that would not play before the player stops trying the next. */
const MAX_FAILURES = 3
/** The most songs remembered across a reload. */
const SAVED_MAX = 500
/** While a song plays, its place is saved this often (seconds of the song). */
const SAVE_EVERY_SECONDS = 5
/** How long the note about a song that would not play stays up. */
export const ERROR_SHOWN_MS = 6000
/**
 * How long a song may wait for its sound while it is meant to play before the player
 * looks into it: the server asked, and the song opened again where it was, or given up as
 * one that would not play. A stream that stopped sending (a hung server or disk, a link
 * that drops packets without closing) left the bar saying "Pause" over silence, the time
 * stuck, for as long as one cared to look (audit 2026-12-20 WP-2).
 */
export const STALL_MS = 15_000
/** Times in a row a song that stopped coming is opened again before it counts as one that would not play. */
const STALL_REOPENS = 2
/** How far a song opened again must play on for its reopenings to stop counting as "in a row" (seconds). */
const STALL_RECOVERED_SECONDS = 30
/**
 * Times in a row a song that has no sound yet but still comes is waited on. (Opened again
 * after STALL_MS all the same, what had come of it was thrown away, and on a slow line it
 * began from nothing every fifteen seconds: Firefox was silent 46 s of 60 on a line that
 * carried the song, and for good on one of 200 kbit/s, where a lighter copy took it 25 s
 * to open in its middle.)
 */
const STALL_WAITS = 4
/** How often it is looked at how fast the song playing comes. */
const LOOK_MS = 1_000
/** With this much of the song playing in hand (seconds), the line has room for the next one. (Chrome never keeps more than 10 to 16.) */
export const ROOM_SECONDS = 8
/** ... and when the song playing comes this many times as fast as it plays: one share for it, one for what is fetched beside it. */
const ROOM_FOR_TWO = 2
/** With less than this in hand, on a line that is slower than the song, whatever is fetched beside it gives way. */
const GIVE_WAY_SECONDS = 3

const fresh = (): PlayerState => ({ queue: emptyQueue, playing: false, waiting: false, shuffle: false, repeat: 'off', volume: 1, muted: false, error: null, stream: null, from: null, restoreFailed: null })
let state: PlayerState = fresh()
let progress: Progress = { position: 0, duration: 0 }
const stateListeners = new Set<() => void>()
const progressListeners = new Set<() => void>()

function set(patch: Partial<PlayerState>) {
  state = { ...state, ...patch }
  watchStall()
  watchLine()
  stateListeners.forEach((l) => l())
}

// ---- a song that stopped coming (see STALL_MS) ----

let stallTimer: ReturnType<typeof setTimeout> | undefined
/** The song (its place and id) the watch is on, while one is waiting for its sound and meant to play. */
let stallOn: string | null = null
/** Openings again in a row of the song playing, and where the last was. */
let stallReopens = 0
let stallFrom = 0
/** Times in a row it was waited on, because it still came. */
let stallWaits = 0

function watchStall() {
  const track = currentTrack()
  const on = state.playing && state.waiting && track ? state.queue.index + ':' + track.id : null
  if (on === stallOn) return
  clearTimeout(stallTimer)
  stallOn = on
  if (on) stallTimer = setTimeout(onStall, STALL_MS)
}

function onStall() {
  const track = currentTrack()
  const on = stallOn
  stallOn = null
  if (!track || !on || !state.playing || !state.waiting) return
  // It comes, too slowly to be heard yet: opened again it would only begin anew.
  if (stallWaits < STALL_WAITS && engine.cameWithin(STALL_MS)) {
    stallWaits++
    watchStall()
    return
  }
  const index = state.queue.index
  const position = progress.position
  // Where to come back to if it is the server that is gone (see serverAway).
  if (failures === 0) stalled = { index, id: track.id, position, playing: true }
  void connection.check().then((up) => {
    // Moved on meanwhile, or the sound came: nothing to do.
    if (state.queue.index !== index || currentTrack()?.id !== track.id || !state.playing || !state.waiting) return
    if (!up) {
      serverAway()
      return
    }
    if (stallReopens < STALL_REOPENS) {
      stallReopens++
      stallFrom = position
      reopen(position, true)
      return
    }
    stallReopens = 0
    onError(`"${track.title}" stopped coming from the server.`)
  })
}

// ---- a line too slow for the songs (see slowLine.ts) ----

/** How fast the song playing comes, and what songs may take on this line since one was too much for it. */
let pace = new SongPace()
let line = new LineLimit(undefined, lineWay)
let lineTimer: ReturnType<typeof setInterval> | undefined

function watchLine() {
  const on = state.playing && currentTrack() != null
  if (on === (lineTimer != null)) return
  clearInterval(lineTimer)
  lineTimer = on ? setInterval(lookAtLine, LOOK_MS) : undefined
}

/**
 * Looks at how the song playing comes. When it runs short on a line slower than itself,
 * first whatever is fetched beside it gives way (the next song of an album, whole, took
 * half the line from the one playing); still too slow without that, it is asked for lighter.
 */
function lookAtLine() {
  const track = currentTrack()
  const come = engine.come()
  if (!track || !state.stream || !state.playing || come == null) return
  if (state.waiting && engine.takeOver()) return
  pace.look(state.queue.index + '|' + state.stream.url, come * 1000, state.waiting)
  const part = state.waiting ? pace.partDry() : pace.part()
  if (part == null) return
  if (engine.fetchingAside()) {
    if (part >= 1 || (engine.ahead() ?? Infinity) >= GIVE_WAY_SECONDS) return
    if (line.kbps() == null) line.set(Infinity)
    if (engine.stopAside()) prepared = null
    pace.forget() // it has the whole line from here on
    return
  }
  if (state.waiting && part < PACE_ENOUGH) songTooSlow(track, state.stream, part)
}

/** The song playing comes at `part` of the speed it plays at, and ran dry: it goes on lighter, and so do the songs after it for a while. */
function songTooSlow(track: MusicTrack, sent: Stream, part: number) {
  if (isPlainOnly(track.id)) return
  const to = lighterFor(sent.converted?.kbps || Math.round((track.bitrate ?? 0) / 1000), part)
  if (to == null || chooseStream(track, lighterOf(musicPrefs.get().quality, to)).url === sent.url) return
  const said = Number.isFinite(line.kbps() ?? Infinity)
  line.set(to)
  reopen(Math.max(progress.position, engine.position()))
  if (!said && state.stream?.lighter) toast.show(NOTE_LIGHTER, ERROR_SHOWN_MS)
}

function setProgress(next: Progress) {
  if (next.position === progress.position && next.duration === progress.duration) return
  progress = next
  progressListeners.forEach((l) => l())
}

/**
 * A new song is in the player: its place is put in hand first (who is told of the song
 * must not read the last song's place) and whoever follows the place is told after.
 * (`progress = p; setProgress(p)` told nobody: the new place was "the one in hand".)
 */
function songProgress(next: Progress) {
  progress = next
}
function tellProgress() {
  progressListeners.forEach((l) => l())
}

export function currentTrack(s: PlayerState = state): MusicTrack | null {
  return s.queue.index >= 0 ? (s.queue.tracks[s.queue.index] ?? null) : null
}

// ---- the engine ----

let engine = makeEngine()
/** Whether this play of the song was counted, and how many songs in a row would not play. */
let counted = false
let failures = 0
/** The song in the player failed and the player stopped on it: it has to be loaded again before it can play (see toggle). */
let broken = false
/**
 * Songs whose conversion failed here, and when: asked for as the file itself for a while
 * (see onError). A while, not the rest of the visit: a conversion is also refused when too
 * many were asked for at once (skipping fast through a queue), and one such refusal pinned
 * the song to its full file for as long as the page stayed open, against "data saver".
 */
const plainOnly = new Map<string, number>()
const PLAIN_ONLY_MS = 10 * 60 * 1000
const isPlainOnly = (id: string) => Date.now() - (plainOnly.get(id) ?? -Infinity) < PLAIN_ONLY_MS
/**
 * The song that was in the player, and where, when songs began to fail: if it turns out
 * that the server is not answering (not the song's doing at all), the player goes back to
 * it and waits there (see serverAway).
 */
let stalled: { index: number; id: string; position: number; playing: boolean } | null = null
/** Waiting on `stalled` for the server to answer again: it is played on from there then. */
let resumeWhenBack = false
/**
 * The profile (its storage key) whose kept queue has been brought back, or was found to
 * be none: from then on an empty queue is the listener's doing and may be written down.
 * Before that it is only "not read yet" (see saveNow).
 */
let settledFor: string | null = null
/** The queue place and song made ready to follow the one playing (null: nothing is). */
let prepared: { index: number; id: string; url: string; exact: boolean } | null = null
let savedAtPosition = 0
let errorTimer: ReturnType<typeof setTimeout> | undefined

function makeEngine(): Engine {
  const e = new Engine()
  e.on(onEngine)
  return e
}

/** A song as the engine is told to play it: its stream, its level, and how it must join. */
function engineTrack(index: number): { track: EngineTrack; stream: Stream } | null {
  const t = state.queue.tracks[index]
  if (!t) return null
  const prefs = musicPrefs.get()
  const asSet = chooseStream(t, isPlainOnly(t.id) ? 'original' : prefs.quality)
  let stream = asSet
  const exact = prefs.gapless && runsOn(state.queue, index)
  // As light as the line carries, once a song was too much for it: not one that plays from
  // memory (only one with an exact join does), nor one whose conversion failed.
  if (!isPlainOnly(t.id) && !(exact && engine.holds(asSet.url))) {
    const lighter = chooseStream(t, lighterOf(prefs.quality, line.kbps()))
    if (lighter.url !== asSet.url) stream = { ...lighter, lighter: true }
  }
  return {
    stream,
    track: {
      id: t.id,
      url: stream.url,
      duration: t.durationMs / 1000,
      gainDb: levelGain(t, prefs.levelling, inAlbumRun(state.queue, index)),
      exact,
      channels: t.channels,
      measured: typeof t.measuredMs === 'number' && t.measuredMs > 0 ? t.measuredMs / 1000 : undefined,
    },
  }
}

function onEngine(e: EngineEvent) {
  switch (e.type) {
    case 'time':
      onTime()
      break
    case 'playing':
      failures = 0
      stalled = null
      stallWaits = 0
      if (stoppedNote && state.error === stoppedNote) set({ error: null })
      stoppedNote = null
      if (state.waiting) set({ waiting: false })
      mediaState()
      break
    case 'waiting':
      if (!state.playing) break
      set({ waiting: true })
      lookAtLine()
      break
    case 'paused':
    case 'blocked':
      set({ playing: false, waiting: false })
      mediaState()
      saveNow()
      break
    case 'resumed':
      set({ playing: true })
      mediaState()
      break
    case 'advanced':
      onAdvanced({ playing: e.playing !== false })
      break
    case 'ended': {
      // Nothing had been made ready to follow (a song shorter than the time it takes, or
      // the queue changed at the last moment): what follows is played now.
      const at = nextIndex(state.queue, state.repeat, true)
      if (at != null) {
        load(at, true)
        break
      }
      // The end of the queue: stop on the last song, ready to play it again. Loaded
      // anew, paused, so that playing it again is a play of its own: only sought back to
      // its start, it was still "the play that was counted", and however often the last
      // song of a queue (or a queue of one) was heard again, it was one listen.
      load(state.queue.index, false)
      // What the queue was started from (an album's tile, a playlist's page) has played
      // to its end: it is not "the one playing" any more. Still marked so, its Play was
      // a "go on", and played the last song once more where the album should start.
      if (state.from) set({ from: null })
      mediaState()
      saveNow()
      break
    }
    case 'error':
      onError()
      break
  }
}

function onTime() {
  const position = engine.position()
  const duration = engine.duration()
  setProgress({ position, duration })
  if (stallReopens > 0 && position >= stallFrom + STALL_RECOVERED_SECONDS) stallReopens = 0
  const track = currentTrack()
  if (track && !counted && engine.heard() >= heardEnough(duration)) {
    counted = true
    reportPlay(track.id)
  }
  prepareNext()
  if (Math.abs(position - savedAtPosition) >= SAVE_EVERY_SECONDS) saveNow()
}

/**
 * Tells the engine what follows the song playing, once it is time to: at once when the
 * join has to be exact (the song is decoded for it, which takes a moment), else a little
 * before the end. And once the line has room for it: the song playing has some seconds in
 * hand, so what is fetched beside it does not take its line. Where the line carries one
 * song and not two, only once all of this one has come, and then through an element (which
 * sounds as soon as some of it is there: fetched whole, it would not be ready in time).
 * Asked again after anything that can change what follows.
 */
function prepareNext() {
  const at = nextIndex(state.queue, state.repeat, true)
  const next = at == null ? null : engineTrack(at)
  if (at == null || !next) {
    if (prepared) {
      prepared = null
      engine.setNext(null)
    }
    return
  }
  const left = progress.duration - progress.position
  const held = next.track.exact && engine.holds(next.track.url)
  const tight = !held && (line.kbps() != null || (pace.latest ?? Infinity) < ROOM_FOR_TWO)
  const underWay = prepared != null && prepared.index === at && prepared.url === next.track.url
  const due = next.track.exact || tight || (progress.duration > 0 && left <= PRELOAD_SECONDS)
  const room = underWay || held || (engine.ahead() ?? Infinity) >= (tight ? Infinity : ROOM_SECONDS)
  if (!due || !room) {
    // What was made ready is no longer what follows (the queue changed).
    if (prepared && !underWay) {
      prepared = null
      engine.setNext(null)
    }
    return
  }
  // (Under way, it goes on as it was begun: the limit may have ended meanwhile.)
  if (underWay) next.track.exact = prepared!.exact
  else if (tight) next.track.exact = false
  prepared = { index: at, id: next.track.id, url: next.track.url, exact: next.track.exact }
  engine.setNext(next.track)
}

/** The engine went on to the song that was made ready (playing it, unless the player was paused in the moment the song before ended). */
function onAdvanced(e: { playing: boolean } = { playing: true }) {
  const to = prepared
  prepared = null
  const index = to && state.queue.tracks[to.index]?.id === to.id ? to.index : nextIndex(state.queue, state.repeat, true)
  if (index == null) return
  counted = false
  const made = engineTrack(index)
  // The new song's own place is in hand before anybody is told of the new song: who
  // hears of it (the owner's "Now playing" page) was told it stood where the last ended.
  songProgress({ position: engine.position(), duration: engine.duration() })
  set({ queue: { ...state.queue, index }, playing: e.playing, waiting: false, stream: made?.stream ?? null })
  tellProgress()
  const track = currentTrack()
  if (track) mediaTrack(track)
  saveNow()
  prepareNext()
}

// The note stays while the next song starts (it says why the song changed) and goes by
// itself after a moment.
function showError(message: string) {
  set({ error: message })
  clearTimeout(errorTimer)
  errorTimer = setTimeout(() => {
    if (state.error === message) set({ error: null })
  }, ERROR_SHOWN_MS)
}

/** A song that would not play: `words` say why, when it is known better than "could not be played". */
function onError(words?: string) {
  const stopped = words != null // (only the stall watch has words of its own)
  const track = currentTrack()
  const failed = state.stream
  // A conversion that fails is the conversion's doing as a rule (the server says so of a
  // file it cannot convert, and a full queue answers the same way to a player): the file
  // itself is tried once before the song is given up. It was skipped as unplayable. (Not
  // for one that stopped coming and was light because the line is slow: the file is heavier.)
  if (track && failed?.converted && !(stopped && failed.lighter) && !isPlainOnly(track.id)) {
    plainOnly.set(track.id, Date.now())
    if (chooseStream(track, 'original').url !== failed.url) {
      reopen(progress.position)
      sayWhyNotConverted(track, failed.url)
      return
    }
  }
  // The song, or the server? A server that is not answering (it is being restarted) fails
  // this song and every one after it: the player ran through three and stopped on the
  // third, at its start. Where it is known already, nothing is skipped; where it is not,
  // the server is asked, and if it does not answer the player goes back to where it was.
  if (track && failures === 0) stalled = { index: state.queue.index, id: track.id, position: progress.position, playing: state.playing }
  if (connection.get() !== 'ok') {
    serverAway()
    return
  }
  void connection.check().then((up) => {
    if (!up) serverAway()
  })
  failures++
  set({ waiting: false })
  const said = words ?? (track ? `"${track.title}" could not be played.` : 'That song could not be played.')
  showError(said)
  // Why, asked of the server about the same song (the element cannot read its answer):
  // the file gone, refused, or the browser's media pass lost (WP-8, WP-14).
  if (track && failed && !words) sayWhyNotPlayed(track, failed.url, said, state.queue.index)
  const at = nextIndex(state.queue, state.repeat === 'one' ? 'off' : state.repeat, false)
  // One bad file is skipped; a run of them (the server gone, a format the browser has no
  // decoder for) stops the player instead of racing through the whole queue.
  if (state.playing && at != null && at !== state.queue.index && failures < MAX_FAILURES) {
    load(at, true)
    return
  }
  // Stopped on a song that did not load. The engine is told so (it still took itself to
  // be playing, and "play" was then nothing to it), and the song is marked: Play loads it
  // again. Without both, Play after a server restart showed "playing" for good.
  set({ playing: false })
  engine.pause()
  broken = true
  // Stopped after a run of them: said until the listener plays again. The note went after
  // 6 s and a stopped bar was left with no word why (WP-8).
  if (failures >= MAX_FAILURES) {
    clearTimeout(errorTimer)
    stoppedNote = `${failures} songs in a row could not be played. ${state.error ?? said}`
    set({ error: stoppedNote })
  }
}

/** The note saying the player stopped after a run of songs that would not play (it stays until a song plays). */
let stoppedNote: string | null = null

/**
 * Why a song would not play, as the server says it of the same address: its words take
 * the place of "could not be played" while that note still names the song. A refused
 * media pass is asked for again, and the song loaded once more if the player stopped on it.
 */
function sayWhyNotPlayed(track: MusicTrack, url: string, said: string, index: number) {
  void lookAtStream(url, false).then(async (look) => {
    let better: string | null = null
    if (look.kind === 'refused')
      better = look.code === 'file_gone' ? `"${track.title}" is no longer on the server.` : `"${track.title}" could not be played. ${look.words}`
    else if (look.kind === 'expired') {
      // The pass every song, cover and poster is fetched with was refused: asked for again.
      const ok = await mediaPass.renew()
      if (ok && broken && state.queue.index === index && currentTrack()?.id === track.id) {
        if (state.error === said || state.error === stoppedNote) set({ error: null })
        stoppedNote = null
        failures = 0
        load(index, true, progress.position)
        return
      }
    }
    if (!better) return
    if (state.error === said) showError(better)
    else if (stoppedNote && state.error === stoppedNote && stoppedNote.endsWith(said)) {
      stoppedNote = stoppedNote.slice(0, stoppedNote.length - said.length) + better
      set({ error: stoppedNote })
    }
  })
}

/**
 * A conversion that failed, the song's own file playing in its place: said why. Busy
 * converting, the file plays only until the server's wait is over (it was pinned for ten
 * minutes, against "data saver", with nothing said: WP-17); a song that cannot be
 * converted says so.
 */
function sayWhyNotConverted(track: MusicTrack, url: string) {
  void lookAtStream(url, true).then((look) => {
    if (look.kind === 'busy') {
      plainOnly.set(track.id, Date.now() - PLAIN_ONLY_MS + Math.max(1, look.waitSec) * 1000)
      if (currentTrack()?.id === track.id) showError(CODE_WORDS.conversions_busy as string)
    } else if (look.kind === 'refused' && look.code === 'cannot_convert') {
      if (currentTrack()?.id === track.id) showError(CODE_WORDS.cannot_convert as string)
    }
  })
}

const SERVER_AWAY = 'The server is not answering.'
const GOES_ON = ' The music goes on when it is back.'

/**
 * The server is not answering, so no song can be loaded: the player stays on the song it
 * was playing when the failing began, at its place, and plays on from there by itself
 * when the server answers again (if it was playing).
 */
function serverAway() {
  const at = stalled
  if (!at || state.queue.tracks[at.index]?.id !== at.id) return // the listener has changed the queue since
  resumeWhenBack = resumeWhenBack || at.playing
  failures = 0
  clearTimeout(errorTimer)
  prepared = null
  engine.setNext(null)
  engine.pause()
  broken = true
  songProgress({ position: at.position, duration: (state.queue.tracks[at.index]?.durationMs ?? 0) / 1000 })
  set({ queue: { ...state.queue, index: at.index }, playing: false, waiting: false, error: resumeWhenBack ? SERVER_AWAY + GOES_ON : SERVER_AWAY })
  tellProgress()
  saveNow()
}
connection.onBack(() => {
  const at = stalled
  if (!resumeWhenBack || !at) {
    if (state.error === SERVER_AWAY) set({ error: null }) // no longer so
    return
  }
  resumeWhenBack = false
  if (!broken || state.queue.index !== at.index || state.queue.tracks[at.index]?.id !== at.id) return
  set({ error: null })
  load(at.index, true, at.position)
})

/**
 * The song playing goes on from `position` as another stream (another quality, or the
 * same asked for anew: `fresh`). It is the same play: what was heard of it stays heard,
 * and one that was counted is not counted again. (Loaded as a new one, a long song was
 * counted a second time four minutes on, and one opened again before its half was counted
 * only if another half was heard after it.)
 */
function reopen(position: number, fresh = false) {
  load(state.queue.index, state.playing, position, fresh, true)
}

/** Makes the song at `index` the current one, playing it when `play` is set (`fresh`: its file asked for anew; `same`: see reopen). */
function load(index: number, play: boolean, startAt = 0, fresh = false, same = false) {
  const made = engineTrack(index)
  const track = state.queue.tracks[index]
  if (!made || !track) return
  if (!fresh) stallReopens = 0 // another song, or the listener's own doing: a fresh count
  stallOn = null // a new load is watched from its own start
  stallWaits = 0
  pace.forget()
  if (!same) {
    counted = false
    prepared = null
  }
  broken = false
  settledFor = storageKey()
  songProgress({ position: startAt, duration: track.durationMs / 1000 })
  set({ queue: { ...state.queue, index }, playing: play, waiting: play, error: failures > 0 ? state.error : null, stream: made.stream })
  tellProgress()
  engine.setVolume(state.volume, state.muted)
  engine.load(made.track, play, startAt, fresh, same)
  mediaTrack(track)
  saveNow()
  prepareNext()
}

// ---- what the bar and the pages ask for ----

export interface PlayOptions {
  /** Shuffle the list (the chosen song still plays first). Left out: as the player is set. */
  shuffle?: boolean
  /** The album, artist or playlist the list is (its tile, its page). Left out: songs from a list of songs. */
  from?: PlayedFrom
}

export const player = {
  get: () => state,
  subscribe(l: () => void) {
    stateListeners.add(l)
    return () => {
      stateListeners.delete(l)
    }
  },
  progress: () => progress,
  subscribeProgress(l: () => void) {
    progressListeners.add(l)
    return () => {
      progressListeners.delete(l)
    }
  },
  /** What the visualizer reads (null until something has played, or without Web Audio). */
  analyser: () => engine.analyser(),
  /** The rate sound leaves the browser at, once known. */
  outputRate: () => engine.outputRate(),
  /** Whether the equalizer's filters are in the sound's path now. */
  eqActive: () => engine.eqActive(),
  /** The decoded songs held in memory now, and what they take. */
  memory: () => engine.memory(),
  /** How songs have followed each other since the page opened. */
  joins: () => ({ ...engine.stats, voice: engine.voice() }),

  /** Plays `tracks` from the one at `start`, replacing the queue. */
  playTracks(tracks: MusicTrack[], start = 0, options: PlayOptions = {}) {
    if (!tracks.length) return
    const shuffle = options.shuffle ?? state.shuffle
    failures = 0
    const queue = startQueue(tracks, start, shuffle)
    state = { ...state, queue, shuffle, error: null, from: options.from ?? null }
    load(queue.index, true)
  },
  /**
   * Makes one song the current one without playing it: a song arrived at by its link (a
   * page may not start sound by itself, and somebody who opens a link has not asked for
   * any yet). A song the queue holds is gone to; another is put after the one that was
   * current, and the rest of the queue stays as it was.
   */
  /** Whether this profile's kept queue has been brought back (or found to be none). */
  queueSettled: () => settledFor === storageKey(),
  cue(track: MusicTrack) {
    failures = 0
    const at = state.queue.tracks.findIndex((t) => t.id === track.id)
    if (at >= 0) return load(at, false)
    const index = state.queue.index < 0 ? 0 : state.queue.index + 1
    state = { ...state, queue: insertNext(state.queue, [track]), error: null }
    load(index, false)
  },
  playNext(tracks: MusicTrack[]) {
    const had = currentTrack()
    set({ queue: insertNext(state.queue, tracks) })
    if (!had) load(0, true)
    else queueChanged()
  },
  addToQueue(tracks: MusicTrack[]) {
    const had = currentTrack()
    set({ queue: append(state.queue, tracks) })
    if (!had) load(0, true)
    else queueChanged()
  },
  toggle() {
    const track = currentTrack()
    if (!track) return
    if (state.playing) {
      player.pause()
      return
    }
    // A queue brought back after a reload has nothing loaded yet; a song that failed to
    // load has to be loaded again (the server may be back).
    if (engine.voice() == null || broken) {
      failures = 0
      load(state.queue.index, true, progress.position)
      return
    }
    set({ playing: true, waiting: true })
    engine.play()
    mediaState()
  },
  pause() {
    // Waiting for the server, or about to (its answer is on the way), it goes on by itself
    // when the server is back: not once it was paused. A video opened meanwhile pauses the
    // music, and it began under the video.
    if (stalled) stalled.playing = false
    if (resumeWhenBack) {
      resumeWhenBack = false
      if (state.error === SERVER_AWAY + GOES_ON) set({ error: SERVER_AWAY })
    }
    if (!state.playing) return
    set({ playing: false, waiting: false })
    engine.pause()
    mediaState()
    saveNow()
  },
  next() {
    const at = nextIndex(state.queue, state.repeat, false)
    if (at != null) load(at, state.playing)
  },
  /** The song before; or, further into a song than a few seconds, the start of this one. */
  previous() {
    // Back to the start of this song: a play of its own (heard again in full, it is
    // another listen; only sought back, it was still the play already counted).
    const again = () => (engine.voice() != null && !broken ? load(state.queue.index, state.playing) : player.seek(0))
    if (progress.position > RESTART_AFTER_SECONDS) {
      again()
      return
    }
    const at = previousIndex(state.queue, state.repeat)
    if (at != null) load(at, state.playing)
    else again()
  },
  seek(seconds: number) {
    if (!currentTrack()) return
    const to = Math.max(0, Math.min(seconds, progress.duration || seconds))
    pace.forget() // what comes now is another part of it
    engine.seek(to)
    setProgress({ position: to, duration: progress.duration })
    mediaPosition()
    prepareNext()
  },
  /** Jumps to a song of the queue. */
  jump(index: number) {
    if (index >= 0 && index < state.queue.tracks.length) load(index, true)
  },
  /** Moves a song of the queue from one place to another. */
  move(from: number, to: number) {
    const queue = moveItem(state.queue, from, to)
    if (queue === state.queue) return
    set({ queue })
    queueChanged()
  },
  remove(index: number) {
    const { queue, changed } = removeAt(state.queue, index)
    if (!changed) {
      set({ queue })
      queueChanged()
      return
    }
    if (queue.index < 0) {
      player.clear()
      return
    }
    state = { ...state, queue }
    load(queue.index, state.playing)
  },
  clear() {
    engine.clear()
    prepared = null
    broken = false
    set({ queue: emptyQueue, playing: false, waiting: false, error: null, stream: null, from: null })
    setProgress({ position: 0, duration: 0 })
    mediaTrack(null)
    saveNow()
  },
  /**
   * Stops and puts the player away, its queue with it. What comes back brings all of it
   * back, playing or not as it was, unless something else was started meanwhile.
   */
  close(): () => void {
    const was = { queue: state.queue, from: state.from, playing: state.playing, position: progress.position, key: storageKey() }
    player.clear()
    return () => {
      if (was.queue.index < 0 || currentTrack() || storageKey() !== was.key) return
      set({ queue: was.queue, from: was.from })
      load(was.queue.index, was.playing, was.position)
    }
  },
  setShuffle(on: boolean) {
    set({ shuffle: on, queue: setShuffle(state.queue, on) })
    queueChanged()
  },
  cycleRepeat() {
    const order: Repeat[] = ['off', 'all', 'one']
    set({ repeat: order[(order.indexOf(state.repeat) + 1) % order.length] })
    queueChanged()
  },
  setVolume(v: number) {
    const volume = Math.max(0, Math.min(1, v))
    set({ volume, muted: volume === 0 ? state.muted : false })
    engine.setVolume(state.volume, state.muted)
    save()
  },
  toggleMute() {
    set({ muted: !state.muted })
    engine.setVolume(state.volume, state.muted)
    save()
  },
  dismissError() {
    if (state.error) set({ error: null })
  },
}

/** The queue, shuffle or repeat changed: what follows the song playing may have. */
function queueChanged() {
  // Its place among its album's songs decides how a song is levelled and joined.
  const made = engineTrack(state.queue.index)
  if (made && engine.voice() != null) engine.setGain(made.track.gainDb)
  prepareNext()
  save()
}

// The equalizer follows its setting: given to the engine when the page opens and each
// time the setting itself changes (not for every other setting: the filters are put in
// the sound's path anew each time).
let eqApplied: unknown = undefined
function applyEq() {
  const eq = musicPrefs.get().eq
  if (eq === eqApplied) return
  eqApplied = eq
  engine.setEq(eq.on ? { preamp: eq.preamp, filters: eq.filters } : null)
}
applyEq()

// A setting changed: levelling applies at once; another quality reloads the song where
// it is (it is another stream).
// (Begun with the settings as they are: begun with nothing, the first change of ANY
// setting in a visit looked like a change of these, and threw the prepared song away.)
let qualitySet = musicPrefs.get().quality
const streamKey = () => [musicPrefs.get().quality, musicPrefs.get().levelling, musicPrefs.get().gapless].join('|')
let streamPrefs = streamKey()
musicPrefs.subscribe(() => {
  applyEq()
  // Only what decides which stream is asked for, how loud it plays and how it joins has
  // anything to do with the songs. Every setting came through here (the visualizer's
  // style, the waveform, the equalizer), and each time the song made ready to follow was
  // thrown away and fetched and decoded again: a gapless join lost to a visualizer.
  const now = streamKey()
  const changed = now !== streamPrefs
  streamPrefs = now
  if (!changed) return
  // Another quality picked by hand is what is asked for, whatever the line was seen to carry before.
  if (musicPrefs.get().quality !== qualitySet) line.forget()
  qualitySet = musicPrefs.get().quality
  const made = engineTrack(state.queue.index)
  if (!made || engine.voice() == null) return
  if (made.stream.url !== state.stream?.url) {
    reopen(progress.position)
    return
  }
  engine.setGain(made.track.gainDb)
  prepared = null
  engine.setNext(null)
  prepareNext()
})

// ---- listens ----

interface PendingPlay {
  id: string
  at: number
  /** How often the server answered this report with a failure of its own. */
  tries?: number
}
const playsKey = (profile: string) => 'roxy.music.plays.' + profile
/** A listen the server has failed on this often is let go: it is not going to count. */
const PLAY_TRIES = 5
/** A listen is kept this long at most; the server dates an older one "now" anyway. */
const PLAY_KEEP_MS = 30 * 24 * 3600 * 1000

/**
 * The listens of a profile that storage would not take (it is blocked, or full): held
 * here, so that they are still sent. They were written, read back as "none", and no
 * listen was ever sent from a browser that keeps nothing.
 */
const heldPlays = new Map<string, PendingPlay[]>()

function pendingPlays(profile: string): PendingPlay[] {
  const held = heldPlays.get(profile)
  if (held) return held
  try {
    const v = JSON.parse(localStorage.getItem(playsKey(profile)) ?? '[]') as unknown
    if (!Array.isArray(v)) return []
    const oldest = Date.now() - PLAY_KEEP_MS
    return v.filter((p): p is PendingPlay => !!p && typeof p.id === 'string' && typeof p.at === 'number' && p.at >= oldest).slice(-200)
  } catch {
    return []
  }
}

function storePlays(profile: string, list: PendingPlay[]) {
  try {
    if (list.length) localStorage.setItem(playsKey(profile), JSON.stringify(list))
    else localStorage.removeItem(playsKey(profile))
    heldPlays.delete(profile)
  } catch {
    // Storage will not take it: kept here for as long as the page is open.
    heldPlays.set(profile, list.slice(-200))
  }
}

/**
 * A listen was counted. It is written down before it is sent, and kept until the server
 * has answered for it: a report that got no answer goes again later, and since the time
 * names the listen, going twice counts once.
 */
function reportPlay(id: string) {
  const profile = session.get()?.profileId
  if (!profile) return
  storePlays(profile, [...pendingPlays(profile), { id, at: Date.now() }])
  void sendPlays()
}

const same = (a: PendingPlay, b: PendingPlay) => a.id === b.id && a.at === b.at

/**
 * What an answer to a report means for the report:
 *  - "done": it counted, or the server will never take it (the song is gone, the report
 *    is malformed): not sent again;
 *  - "later": nothing is wrong with it and nothing can be sent now (no answer at all, too
 *    many requests, this sign-in or profile is not accepted): the pass ends, all is kept;
 *  - "failed": the server answered with a failure of its own for THIS report. It is kept
 *    and the others are sent: one report the server chokes on used to be sent first at
 *    every pass, for good, with every later listen waiting behind it.
 */
export function playAnswer(status: number): 'done' | 'later' | 'failed' {
  if (status >= 200 && status < 300) return 'done'
  if (status === 401 || status === 409 || status === 426 || status === 429 || status === 0) return 'later'
  if (status >= 400 && status < 500) return 'done'
  return 'failed'
}

let sending = false
/** Sends the listens not yet answered for. */
export async function sendPlays(): Promise<void> {
  const profile = session.get()?.profileId
  if (!profile || sending) return
  sending = true
  try {
    // Each kept listen once a pass, and the ones counted while this pass ran too.
    const tried: PendingPlay[] = []
    const failed: PendingPlay[] = []
    let taken = false
    for (;;) {
      const play = pendingPlays(profile).find((p) => !tried.some((t) => same(t, p)))
      if (!play) break
      tried.push(play)
      let status = 200
      try {
        await music.played(play.id, play.at)
      } catch (e) {
        status = (e as { status?: number } | null)?.status ?? 0
      }
      if (session.get()?.profileId !== profile) return
      const answer = playAnswer(status)
      if (answer === 'later') return
      if (answer === 'failed') {
        failed.push(play)
        continue
      }
      // Counted, not just answered for: a report the server refused (its song is gone)
      // shows a server that answers, not one that can write a listen down.
      if (status >= 200 && status < 300) taken = true
      storePlays(profile, pendingPlays(profile).filter((p) => !same(p, play)))
    }
    // A report the server failed on is given up after a few passes, so that one it
    // chokes on is not sent for ever. But only a pass in which the server took another
    // report says that: with every report failing (a database that is locked for a
    // while) it is the server, and five songs later all the kept listens were gone.
    if (!taken || failed.length === 0) return
    storePlays(
      profile,
      pendingPlays(profile)
        .map((p) => (failed.some((f) => same(f, p)) ? { ...p, tries: (p.tries ?? 0) + 1 } : p))
        .filter((p) => (p.tries ?? 0) < PLAY_TRIES),
    )
  } finally {
    sending = false
  }
}
connection.onBack(() => void sendPlays())

// ---- the keyboard's media keys and the system's "now playing" ----

/** A video has the screen (and the keys): the system is told nothing of the music meanwhile. */
let aside = false

function mediaTrack(track: MusicTrack | null) {
  const ms = typeof navigator !== 'undefined' ? navigator.mediaSession : undefined
  if (!ms || typeof MediaMetadata === 'undefined' || aside) return
  if (!track) {
    ms.metadata = null
    ms.playbackState = 'none'
    return
  }
  const art = [96, 256, 512].flatMap((w) => {
    const src = music.artUrl(track.art, w)
    return src ? [{ src, sizes: `${w}x${w}` }] : []
  })
  ms.metadata = new MediaMetadata({ title: track.title, artist: track.artist, album: track.album ?? '', artwork: art })
  mediaState()
}

function mediaState() {
  const ms = typeof navigator !== 'undefined' ? navigator.mediaSession : undefined
  if (!ms || aside) return
  ms.playbackState = currentTrack() ? (state.playing ? 'playing' : 'paused') : 'none'
  mediaPosition()
}

function mediaPosition() {
  const ms = typeof navigator !== 'undefined' ? navigator.mediaSession : undefined
  if (!ms?.setPositionState || !(progress.duration > 0) || aside) return
  try {
    ms.setPositionState({ duration: progress.duration, position: Math.min(progress.position, progress.duration), playbackRate: 1 })
  } catch {
    /* a position past the length, for a moment while the song changes */
  }
}

const MEDIA_ACTIONS: MediaSessionAction[] = ['play', 'pause', 'previoustrack', 'nexttrack', 'seekto', 'seekbackward', 'seekforward']

/**
 * Gives the media keys and the system's "now playing" up: a video is playing in this tab,
 * and they are its. Kept, the keyboard's play/pause key did nothing to the video (the
 * music's handler took it and had nothing to pause), started the music under the video
 * once the video was paused, and the system showed the song's name all the while.
 */
export function releaseMediaKeys() {
  const ms = typeof navigator !== 'undefined' ? navigator.mediaSession : undefined
  aside = true
  if (!ms) return
  mediaKeys = false
  for (const action of MEDIA_ACTIONS) {
    try {
      ms.setActionHandler(action, null)
    } catch {
      /* an action this browser does not know */
    }
  }
  ms.metadata = null
  ms.playbackState = 'none'
}

let mediaKeys = false
/** Takes the media keys (play/pause, next, previous) while there is a queue. Called by the bar. */
export function claimMediaKeys() {
  const ms = typeof navigator !== 'undefined' ? navigator.mediaSession : undefined
  // Back from a video: the system is told of the song again.
  if (aside) {
    aside = false
    const track = currentTrack()
    if (track) mediaTrack(track)
  }
  if (!ms || mediaKeys) return
  mediaKeys = true
  const on = (action: MediaSessionAction, handler: MediaSessionActionHandler) => {
    try {
      ms.setActionHandler(action, handler)
    } catch {
      /* an action this browser does not know */
    }
  }
  on('play', () => !state.playing && player.toggle())
  on('pause', () => player.pause())
  on('previoustrack', () => player.previous())
  on('nexttrack', () => player.next())
  on('seekto', (d) => d.seekTime != null && player.seek(d.seekTime))
  on('seekbackward', (d) => player.seek(progress.position - (d.seekOffset ?? 10)))
  on('seekforward', (d) => player.seek(progress.position + (d.seekOffset ?? 10)))
}

// ---- remembered across a reload ----

interface Saved {
  ids: string[]
  index: number
  position: number
  shuffle: boolean
  repeat: Repeat
  volume: number
  muted: boolean
  /** The order from before shuffle was turned on (absent while it is off). */
  unshuffled?: string[]
  /** What the queue was started from (absent for songs from a list of songs). */
  from?: PlayedFrom
}

const keyFor = (profile: string | null | undefined) => (profile ? 'roxy.music.' + profile : null)
const storageKey = () => keyFor(session.get()?.profileId)

let saveTimer: ReturnType<typeof setTimeout> | undefined
function save() {
  clearTimeout(saveTimer)
  saveTimer = setTimeout(() => saveNow(), 400)
}

/** Writes the queue and the place in it down, for `key` (the profile it belongs to). */
function saveNow(key: string | null = storageKey()) {
  clearTimeout(saveTimer)
  if (!key) return
  // An empty queue is written down only when it is the listener's doing. Before this
  // profile's kept queue has been read back (or when that reading failed) the queue in
  // hand is empty because nothing was read yet: written then (the page closed during the
  // reading, a volume touched meanwhile), it replaced the kept queue with nothing. What
  // was set meanwhile (volume, shuffle) is put into what is kept, and that is all.
  if (state.queue.index < 0 && settledFor !== key) {
    try {
      const kept = JSON.parse(localStorage.getItem(key) ?? 'null') as Record<string, unknown> | null
      if (kept && Array.isArray(kept.ids)) localStorage.setItem(key, JSON.stringify({ ...kept, shuffle: state.shuffle, repeat: state.repeat, volume: state.volume, muted: state.muted }))
    } catch {
      /* nothing kept that can be read: nothing to add to */
    }
    return
  }
  // Only what was changed here is written. A tab that brought the queue back and was
  // never touched has nothing to say: closed, it wrote the queue as it was when it
  // opened over what the tab the music plays in had saved since, and the place was lost.
  const json = snapshot()
  if (asLeft.get(key) === json) return
  asLeft.set(key, json)
  try {
    localStorage.setItem(key, json)
  } catch {
    /* storage full or blocked: the queue is simply not remembered */
  }
}
/** What this page last wrote down for a profile's queue, or had in hand when it brought the queue back. */
const asLeft = new Map<string, string>()

/** The queue and the place in it, as they are written down. */
function snapshot(): string {
  // Around the song playing when the queue is longer than what is kept.
  const { tracks, index, unshuffled } = state.queue
  const from = Math.max(0, Math.min(index - 50, tracks.length - SAVED_MAX))
  const kept = tracks.slice(from, from + SAVED_MAX)
  // Where the song is now, not where it was when the time was last shown.
  const position = engine.voice() != null ? engine.position() : progress.position
  savedAtPosition = position
  const saved: Saved = {
    ids: kept.map((t) => t.id),
    index: index < 0 ? -1 : index - from,
    position: Math.floor(position),
    shuffle: state.shuffle,
    repeat: state.repeat,
    volume: state.volume,
    muted: state.muted,
  }
  // The order to go back to when shuffle is turned off: kept whole or not at all (a part
  // of it would put the songs back in an order that never was).
  if (unshuffled && unshuffled.length === tracks.length && tracks.length <= SAVED_MAX) saved.unshuffled = unshuffled.map((t) => t.id)
  if (state.from) saved.from = state.from
  return JSON.stringify(saved)
}

function readSaved(): Saved | null {
  const key = storageKey()
  if (!key) return null
  try {
    const v = JSON.parse(localStorage.getItem(key) ?? 'null') as Partial<Saved> | null
    if (!v || !Array.isArray(v.ids)) return null
    const strings = (list: unknown) => (Array.isArray(list) ? list.filter((x): x is string => typeof x === 'string').slice(0, SAVED_MAX) : [])
    const repeat: Repeat = v.repeat === 'all' || v.repeat === 'one' ? v.repeat : 'off'
    const unshuffled = strings(v.unshuffled)
    return {
      ids: strings(v.ids),
      index: typeof v.index === 'number' ? v.index : -1,
      position: typeof v.position === 'number' && v.position > 0 ? v.position : 0,
      shuffle: v.shuffle === true,
      repeat,
      volume: typeof v.volume === 'number' && v.volume >= 0 && v.volume <= 1 ? v.volume : 1,
      muted: v.muted === true,
      unshuffled: unshuffled.length ? unshuffled : undefined,
      from: readFrom(v.from),
    }
  } catch {
    return null
  }
}

function readFrom(v: unknown): PlayedFrom | undefined {
  const f = v as Partial<PlayedFrom> | null | undefined
  return f && typeof f.id === 'string' && f.id && (f.kind === 'album' || f.kind === 'artist' || f.kind === 'playlist' || f.kind === 'mix') ? { kind: f.kind, id: f.id } : undefined
}

let restoredFor: string | null = null
/**
 * Brings back the queue this profile had when the page was last open: paused, at the
 * place it was, with the order shuffle will go back to. Songs that are gone from the
 * library are left out. Once per profile.
 */
export function restorePlayer(): Promise<void> {
  const key = storageKey()
  if (!key) return Promise.resolve()
  // Asked for again while it is under way: the same reading is waited for (a song's
  // link waits for it before it touches the queue, see pages/Music.tsx).
  if (restoredFor === key) return restoring ?? Promise.resolve()
  restoredFor = key
  const mine = (restoring = restore(key).finally(() => {
    if (restoring === mine) restoring = null
  }))
  return mine
}
let restoring: Promise<void> | null = null

/** How long after an error answer the kept queue is asked for again, try by try. */
export const RESTORE_AGAIN_MS = [3000, 10_000, 30_000]
let restoreAgain: ReturnType<typeof setTimeout> | undefined

/** A later try at bringing the kept queue back (see restore). */
function restore2(key: string, again: number): Promise<void> {
  restoredFor = key
  const mine = (restoring = restore(key, again).finally(() => {
    if (restoring === mine) restoring = null
  }))
  return mine
}

async function restore(key: string, again = 0): Promise<void> {
  void sendPlays()
  const settled = () => {
    if (storageKey() === key) settledFor = key
  }
  const saved = readSaved()
  if (!saved) return settled()
  set({ shuffle: saved.shuffle, repeat: saved.repeat, volume: saved.volume, muted: saved.muted })
  engine.setVolume(saved.volume, saved.muted)
  if (!saved.ids.length || currentTrack()) return settled()
  let found: MusicTrack[]
  try {
    found = await music.tracksByIds([...new Set(saved.ids)])
  } catch (e) {
    // Not read: asked again when the server answers again (nothing else asked a second
    // time, and the queue stayed empty for the whole visit).
    if (restoredFor === key) restoredFor = null
    // The server did answer, with a failure of its own (too many requests as the page
    // opened, a database busy with a scan): "when it answers again" never comes, so it
    // is asked again after a while, a few times.
    if ((e as { status?: number } | null)?.status && again < RESTORE_AGAIN_MS.length) {
      clearTimeout(restoreAgain)
      restoreAgain = setTimeout(() => {
        if (session.get() && restoredFor == null && storageKey() === key) void restore2(key, again + 1)
      }, RESTORE_AGAIN_MS[again])
    } else if ((e as { status?: number } | null)?.status && storageKey() === key) {
      // Asked again and again and still refused: said in the bar's place, with Try again.
      // The queue was gone for the visit with no word, and the next song played wrote it
      // over for good (audit 2026-12-20 WP-13).
      const why = e instanceof Error && e.message ? ` ${e.message}` : ''
      set({ restoreFailed: `Your queue couldn't be brought back.${why}` })
    }
    return
  }
  if (state.restoreFailed) set({ restoreFailed: null })
  // The queue as it was saved: in its order (whatever order the answer came in), a song
  // that was in it twice in it twice, a song that is gone left out.
  const byId = new Map(found.map((t) => [t.id, t]))
  const inOrder = (ids: string[]) => ids.flatMap((id) => (byId.has(id) ? [byId.get(id)!] : []))
  const tracks = entered(inOrder(saved.ids))
  // Something was started while the saved queue was being read: that wins.
  if (currentTrack() || storageKey() !== key || !tracks.length) return settled()
  const wanted = saved.ids[saved.index]
  // The place it was at: the same entry when its song is still there, else the start.
  const before = saved.ids.slice(0, Math.max(0, saved.index)).filter((id) => byId.has(id)).length
  const same = wanted != null && byId.has(wanted)
  const at = same ? before : 0
  // The order from before shuffle: the same songs (the ones that are still there).
  let unshuffled: MusicTrack[] | null = null
  if (saved.shuffle && saved.unshuffled) {
    unshuffled = asEntries(tracks, inOrder(saved.unshuffled)) // (the same entries, in the order from before)
  }
  set({ queue: { tracks, index: at, unshuffled }, stream: null, from: saved.from ?? null })
  setProgress({ position: same ? saved.position : 0, duration: tracks[at].durationMs / 1000 })
  savedAtPosition = progress.position
  mediaTrack(tracks[at])
  settled()
  // As it stands now is as it was found: nothing to write until something changes here.
  asLeft.set(key, snapshot())
}

// The kept queue could not be read (the server was away as the page opened): read when
// the server is back.
connection.onBack(() => {
  if (session.get() && restoredFor == null) void restorePlayer()
})

/** The listener's Try again (and a return to the tab) for a kept queue that could not be read back. */
export function restoreAgainNow(): Promise<void> {
  clearTimeout(restoreAgain)
  if (!state.restoreFailed) return Promise.resolve()
  set({ restoreFailed: null })
  restoredFor = null
  return restorePlayer()
}
/** Lets the kept queue go: the next song played starts a new one (the listener said so). */
export function forgetUnrestoredQueue() {
  set({ restoreFailed: null })
  const key = storageKey()
  if (key) settledFor = key
}
if (typeof window !== 'undefined') window.addEventListener('focus', () => void (state.restoreFailed && restoreAgainNow()))

/** What the browser keeps for the people who use it, not for a profile: left at sign-out. */
const BROWSERS_OWN = new Set(['roxy.music.prefs', 'roxy.music.nodecode', 'roxy.music.decoding'])

/**
 * Signing out takes what a profile left in this browser with it: its queue with the
 * place in the song, and its listens not yet sent (each with its time). They used to
 * stay for good, readable by whoever uses the browser next, and were never removed, not
 * even for a profile that no longer exists. (A change of profile within a sign-in keeps
 * them: that is the same people.)
 */
export function forgetProfilesMusic() {
  try {
    const mine: string[] = []
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i)
      if (k && k.startsWith('roxy.music.') && !BROWSERS_OWN.has(k)) mine.push(k)
    }
    mine.forEach((k) => localStorage.removeItem(k))
  } catch {
    /* storage blocked: nothing was kept either */
  }
}

// Another profile, or signed out: the music stops. For another profile the queue is
// written down for the profile it belongs to (with the place in the song) before it is
// taken away; signed out, nothing of any profile is left behind.
let owner = session.get()?.profileId ?? null
session.subscribe(() => {
  const signedIn = !!session.get()
  const now = session.get()?.profileId ?? null
  if (now === owner && signedIn) return
  if (!signedIn) {
    clearTimeout(saveTimer)
    forgetProfilesMusic()
    if (owner === null) return // nothing was playing for anybody
  } else if (currentTrack()) saveNow(keyFor(owner))
  owner = now
  clearTimeout(saveTimer)
  engine.clear()
  prepared = null
  broken = false
  restoredFor = null
  settledFor = null
  restoring = null
  // What it was started from goes with the queue: left behind, the profile before's
  // album showed as the one playing to the next profile, and was saved as theirs.
  // Shuffle, repeat and mute are the queue's own, kept with it for each profile: they do
  // not go along to the next profile (one that had kept nothing here started shuffled,
  // on repeat and muted, and that was then saved as its own). The volume is the room's.
  state = { ...state, queue: emptyQueue, playing: false, waiting: false, error: null, stream: null, from: null, shuffle: false, repeat: 'off', muted: false }
  stateListeners.forEach((l) => l())
  setProgress({ position: 0, duration: 0 })
  mediaTrack(null)
})

// The owner's "Now playing" page hears what this player does (presence.ts has the rule).
// Told behind everything else: a message that does not arrive costs the listener nothing.
const presence = makePresence((trackId, said, positionMs, last) => {
  if (!session.get()) return
  void music.playing(trackId, said, positionMs, last).catch(() => {})
})
const tellPresence = () => presence.look({ id: currentTrack()?.id ?? null, playing: state.playing, positionMs: Math.round(progress.position * 1000) })
stateListeners.add(tellPresence)
progressListeners.add(tellPresence)

if (typeof window !== 'undefined')
  window.addEventListener('pagehide', () => {
    saveNow()
    presence.leave()
  })

/** For tests: the player as a page that was just opened has it. */
export function resetPlayerForTests() {
  clearTimeout(saveTimer)
  clearTimeout(errorTimer)
  clearTimeout(stallTimer)
  stallOn = null
  stallReopens = 0
  stallWaits = 0
  clearInterval(lineTimer)
  lineTimer = undefined
  pace = new SongPace()
  line = new LineLimit(undefined, lineWay)
  qualitySet = musicPrefs.get().quality
  engine = makeEngine()
  eqApplied = undefined
  applyEq()
  counted = false
  failures = 0
  prepared = null
  savedAtPosition = 0
  restoredFor = null
  settledFor = null
  broken = false
  plainOnly.clear()
  stalled = null
  resumeWhenBack = false
  aside = false
  mediaKeys = false
  heldPlays.clear()
  asLeft.clear()
  clearTimeout(restoreAgain)
  streamPrefs = streamKey()
  connection.reset()
  restoring = null
  sending = false
  owner = session.get()?.profileId ?? null
  state = fresh()
  progress = { position: 0, duration: 0 }
  presence.reset()
}
