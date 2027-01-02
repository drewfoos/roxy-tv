// The player of podcasts and audiobooks: one <audio>, one thing at a time, with a place
// that is never lost. Apart from the music's player on purpose: another queue, other
// buttons (ten seconds back, thirty on, the speed), other rules (docs/api/listen.md, "A
// player's rules"). When one of the two is started the other stops (app/sound.ts).
//
// A place is a time in the whole: a book is several files, one after the other.
import { listen, type ListenChoices, type ListenItem, type ListenItemPage } from '../api/listen'
import { connection, connectionWords } from '../api/connection'
import { session } from '../api/session'
import { mediaPass } from '../app/mediaPass'
import { sound } from '../app/sound'
import { toast } from '../music/toast'
import { presence, readKept, writeKept, type Kept } from './kept'
import { byOf } from './text'

/** What stops it by itself: at a time, at the end of this chapter, or at its own end. */
export type Sleep = { kind: 'time'; until: number } | { kind: 'chapter' } | { kind: 'end' }

export interface ListenState {
  item: ListenItemPage | null
  /** It is meant to sound (it may still be `waiting` for its sound). */
  playing: boolean
  waiting: boolean
  /** What was asked for and is not here yet: its button turns meanwhile. */
  opening: string | null
  error: string | null
  speed: number
  sleep: Sleep | null
  volume: number
  muted: boolean
}

export interface ListenProgress {
  positionMs: number
  lengthMs: number
}

export const BACK_MS = 10_000
export const AHEAD_MS = 30_000
export const SPEEDS = [0.5, 0.75, 0.9, 1, 1.1, 1.2, 1.3, 1.5, 1.75, 2, 2.5, 3, 3.5] as const
/** The server is told the place this often while it plays. */
export const SAY_EVERY_MS = 10_000
/** A pause as long as this: the place is asked for before it goes on, it may have moved on another device. */
export const ASK_AFTER_MS = 30_000
/** Places nearer to each other than this are the same place. */
const SAME_PLACE_MS = 5000
/** No sound for this long while it should play: looked into. */
export const STALL_MS = 30_000
/** The last seconds before the sleep timer stops it get quieter. */
export const FADE_MS = 10_000
/** When to look again whether the server has measured it, each after the one before. */
const MEASURE_MS = [1500, 3000, 6000, 12_000, 25_000, 45_000, 60_000, 60_000, 60_000]
/** Times a file is loaded again by itself before the failure is said. */
const TRIES = 2

/**
 * How far back it begins after a pause of `ms`: the sentence one was in was lost. The
 * longer ago, the more of it.
 */
export function backAfter(ms: number): number {
  if (ms >= 24 * 3600_000) return 30_000
  if (ms >= 3600_000) return 15_000
  if (ms >= 60_000) return 3000
  return ms >= 2000 ? 800 : 0
}

// ---- what this browser remembers ----

const SPEED_KEY = 'roxy.listen.speed'
const VOLUME_KEY = 'roxy.listen.volume'
const numberAt = (key: string, other: number, low: number, high: number) => {
  try {
    const n = Number.parseFloat(localStorage.getItem(key) ?? '')
    return Number.isFinite(n) ? Math.max(low, Math.min(high, n)) : other
  } catch {
    return other
  }
}
const keep = (key: string, n: number) => {
  try {
    localStorage.setItem(key, String(n))
  } catch {
    /* kept for this visit only */
  }
}
/** The speed of whatever has none of its own, on this device. */
export const usualSpeed = () => numberAt(SPEED_KEY, 1, 0.5, 3.5)

// ---- state ----

const fresh = (): ListenState => ({ item: null, playing: false, waiting: false, opening: null, error: null, speed: usualSpeed(), sleep: null, volume: numberAt(VOLUME_KEY, 1, 0, 1), muted: false })
let state = fresh()
let progress: ListenProgress = { positionMs: 0, lengthMs: 0 }
const stateListeners = new Set<() => void>()
const progressListeners = new Set<() => void>()
const changeListeners = new Set<() => void>()

function set(patch: Partial<ListenState>) {
  state = { ...state, ...patch }
  watchStall()
  stateListeners.forEach((l) => l())
  media()
}

function tell() {
  const next = { positionMs: position(), lengthMs: length() }
  if (next.positionMs === progress.positionMs && next.lengthMs === progress.lengthMs) return
  progress = next
  progressListeners.forEach((l) => l())
}

/** Something the lists show is another: a place, what is next in line. The pages ask again. */
export const listenChanges = {
  subscribe(l: () => void): () => void {
    changeListeners.add(l)
    return () => changeListeners.delete(l)
  },
  tell: () => changeListeners.forEach((l) => l()),
}

// ---- the sound ----

let audio: HTMLAudioElement | null = null
/** Which of the item's files is in it. */
let at = 0
/** The file in it is not (or not any more) one it could play: loaded anew before it goes on. */
let broken = true
/** Where to go in that file as soon as it is known (seconds). */
let pending: number | null = null
/** Every opening, every press that changes what should happen: what was asked for before is let go. */
let turn = 0
let pausedAt = 0
/** Where the listener last went by hand: going on after a pause never begins before it. */
let floor = 0
/** Times it was moved by hand. */
let hands = 0
let tries = 0
/** Where it was when it last failed. */
let failedAt = 0

function element(): HTMLAudioElement {
  if (audio) return audio
  const a = new Audio()
  a.preload = 'auto'
  a.addEventListener('loadedmetadata', () => {
    if (pending != null) {
      const last = Number.isFinite(a.duration) ? Math.max(0, a.duration - 1) : Infinity
      a.currentTime = Math.min(pending, last)
      pending = null
    }
    tell()
  })
  a.addEventListener('durationchange', tell)
  a.addEventListener('timeupdate', onTime)
  a.addEventListener('playing', onSounding)
  a.addEventListener('waiting', () => state.playing && !state.waiting && set({ waiting: true }))
  a.addEventListener('pause', () => {
    // By something else than this player: the headphones pulled out, the system. (Told a
    // moment late, when what paused it was this player going on to another file, it sounds again.)
    if (!state.playing || a.ended || broken || !a.paused) return
    stopHere()
  })
  a.addEventListener('ended', onEnded)
  a.addEventListener('error', () => void onError())
  audio = a
  return a
}

const files = () => state.item?.files ?? []

/** Where it is in the whole. */
function position(): number {
  const f = files()[at]
  if (!f || !audio || broken) return progress.positionMs
  const ms = f.startMs + Math.round((pending ?? audio.currentTime) * 1000)
  const next = files()[at + 1]
  // (A book's file may sound a moment longer than the book says it is.)
  return next ? Math.min(ms, next.startMs) : ms
}

/** How long the whole is. One file says so itself once it is here; before that, what is told of it. */
function length(): number {
  const said = state.item?.lengthMs ?? 0
  if (broken && progress.lengthMs > 0) return progress.lengthMs
  if (files().length > 1 || !audio || broken) return said
  return Number.isFinite(audio.duration) && audio.duration > 0 ? Math.round(audio.duration * 1000) : said
}

function applySpeed() {
  if (!audio) return
  // (The usual one too: a file that is loaded begins at it.)
  audio.defaultPlaybackRate = state.speed
  audio.playbackRate = state.speed
  ;(audio as HTMLAudioElement & { preservesPitch?: boolean }).preservesPitch = true
}

function applyVolume(part = 1) {
  if (!audio) return
  audio.volume = Math.max(0, Math.min(1, state.volume * part))
  audio.muted = state.muted
}

/** Puts the file that holds `ms` in the player, at that moment. */
function load(ms: number) {
  const a = element()
  const all = files()
  if (!all.length) return
  let i = 0
  while (i + 1 < all.length && all[i + 1].startMs <= ms) i++
  at = i
  broken = false
  const into = Math.max(0, ms - all[i].startMs) / 1000
  pending = into > 0 ? into : null
  a.src = listen.fileUrl(all[i].id)
  a.load()
  applySpeed()
  applyVolume()
  tell()
}

/** Goes to a moment of the whole. */
function goTo(ms: number) {
  const most = length()
  const to = Math.max(0, most > 0 ? Math.min(ms, most - 500) : ms)
  const all = files()
  let i = 0
  while (i + 1 < all.length && all[i + 1].startMs <= to) i++
  if (broken || i !== at || !audio) {
    load(to)
    if (state.playing) start()
  } else if (pending != null || audio.readyState === 0) pending = (to - all[i].startMs) / 1000
  else audio.currentTime = (to - all[i].startMs) / 1000
  // (A jump is not the time passing by: the end of the chapter it is now in counts.)
  chapterWas = chapterAt(to)
  tell()
}

function start() {
  const a = element()
  const my = turn
  applySpeed()
  applyVolume()
  void a.play().catch((e: unknown) => {
    if (my !== turn || !state.playing) return
    // (Another file was loaded meanwhile, which starts by itself; a file that cannot be
    // played is told by its own event.)
    if ((e as { name?: string } | null)?.name !== 'NotAllowedError') return
    set({ playing: false, waiting: false, error: 'This browser wants a press before it plays: press Play.' })
  })
}

/** Called within a press, before anything is waited for: the element may play later then (Safari). */
function bless() {
  const a = element()
  if (broken && !a.src) a.load()
}

function onSounding() {
  if (state.waiting || state.error) set({ waiting: false, error: null })
  measure()
}

// ---- time passing ----

let chapterWas = 0
let toldAt = 0

/** The chapter a moment is in; -1 where it has none. */
export function chapterIn(item: Pick<ListenItemPage, 'chapters'> | null, ms: number): number {
  const all = item?.chapters ?? []
  let i = -1
  while (i + 1 < all.length && all[i + 1].startMs <= ms) i++
  return i
}
const chapterAt = (ms: number) => chapterIn(state.item, ms)

function onTime() {
  if (!state.item || !audio || broken) return
  tell()
  if (!state.playing) return
  const ms = progress.positionMs
  // Well past where it failed: what comes next is another failure. (Not at its first
  // sound: a file with a bad spot would be loaded again and again at it.)
  if ((tries || restarts) && Math.abs(ms - failedAt) > 10_000) tries = restarts = 0
  const chapter = chapterAt(ms)
  if (chapter !== chapterWas) {
    // (By the time passing: a jump has set the chapter itself.)
    chapterWas = chapter
    if (state.sleep?.kind === 'chapter') {
      set({ sleep: null })
      listenPlayer.pause()
      toast.show('Stopped at the end of the chapter')
      return
    }
  }
  // What the listener leaves out at its end is its end.
  const end = state.item.choices.skipEndMs ?? 0
  if (end > 0 && progress.lengthMs > 4 * end && ms >= progress.lengthMs - end) return void finish()
  if (Date.now() - toldAt >= SAY_EVERY_MS) say('playing')
  else if (Date.now() - wroteAt >= 2000) write(false)
}

function onEnded() {
  if (at + 1 < files().length) {
    load(files()[at + 1].startMs)
    if (state.playing) start()
    return
  }
  void finish()
}

/** It was heard to its end: said so, and the next in line begins. */
async function finish() {
  const item = state.item
  if (!item) return
  const stops = state.sleep?.kind === 'end' || state.sleep?.kind === 'chapter'
  // (Something was asked for by hand and is on its way: that comes now, not the next in line.)
  const other = !!state.opening
  const my = other ? turn : ++turn
  const whole = length()
  audio?.pause()
  // (Its end, whatever the browser's last word of its time was.)
  broken = true
  progress = { positionMs: whole, lengthMs: whole }
  progressListeners.forEach((l) => l())
  set({ waiting: false, playing: false, sleep: stops ? null : state.sleep, item: { ...item, place: { positionMs: whole, ofMs: whole, finished: true, heardAt: new Date().toISOString() } } })
  await sayNow('stopped', { finished: true })
  if (my !== turn) return
  listenChanges.tell()
  if (stops || other) return
  let next: ListenItem | undefined
  try {
    next = (await listen.home()).next.find((n) => n.id !== item.id)
  } catch {
    if (my === turn) set({ error: "The next one in line couldn't be started. Try again in a moment." })
    return
  }
  if (my !== turn || !next) return
  await open(next.id, { play: true })
}

// ---- telling the server ----

/** The server is being asked whether another device went further: until it has answered, it is not told a place. */
let asking: object | null = null
/** Something was to be told meanwhile. */
let held = false
let wroteAt = 0
/** The last place the server took, and of what. */
let taken: { id: string; positionMs: number; state: string; heardAt: string } | null = null
let sending: Promise<void> | null = null
let again: (() => Promise<void>) | null = null
let refusedSaid = false

const profileNow = () => session.get()?.profileId ?? null

/** Written down in this browser, so that a place the server could not be told is not lost with the tab. */
function write(told: boolean) {
  const profile = profileNow()
  if (!profile || !state.item || asking) return
  wroteAt = Date.now()
  writeKept(profile, { id: state.item.id, positionMs: progress.positionMs, at: wroteAt, told })
}

type How = 'playing' | 'paused' | 'stopped'

/** Tells the server the place, unless it has it, or it is not known yet whether ours is the later one. */
function say(how: How, last = false) {
  if (!state.item) return
  toldAt = Date.now()
  if (asking) {
    held = true
    return
  }
  if (taken?.id === state.item.id && taken.positionMs === progress.positionMs && taken.state === how) return
  write(false)
  void sayNow(how, { last })
}

function sayNow(how: How, o: { finished?: boolean; last?: boolean } = {}): Promise<void> {
  const item = state.item
  const profile = profileNow()
  if (!item || !profile) return Promise.resolve()
  toldAt = Date.now()
  const positionMs = progress.positionMs
  const ofMs = progress.lengthMs || undefined
  const go = async () => {
    try {
      // (Named: by the time its turn comes another profile may be there.)
      const now = await listen.place(item.id, { positionMs, ofMs, state: how, ...(o.finished ? { finished: true } : {}) }, o.last, profile)
      if (profileNow() !== profile) return
      refusedSaid = false
      taken = { id: item.id, positionMs, state: how, heardAt: now?.heardAt ?? '' }
      if (state.item?.id === item.id && progress.positionMs === positionMs) write(true)
    } catch (e) {
      // No answer: the strip says so, and the place goes with the next word, or when the
      // server is back. A refusal is said, once.
      const status = (e as { status?: number } | null)?.status ?? 0
      if (!status || refusedSaid) return
      refusedSaid = true
      toast.show(`Your place in "${item.title}" isn't being saved. ${e instanceof Error ? e.message : ''}`.trim(), 6000)
    }
  }
  if (o.last) return go()
  // One at a time, in order: only the newest of those that wait is sent.
  if (sending) {
    again = go
    return sending
  }
  const run = async () => {
    let next: (() => Promise<void>) | null = go
    while (next) {
      await next()
      next = again
      again = null
    }
  }
  sending = run().finally(() => (sending = null))
  return sending
}

connection.onBack(() => {
  const k = profileNow() && readKept(profileNow()!)
  if (state.item && k && k.id === state.item.id && !k.told) say(state.playing ? 'playing' : 'paused')
  if (resumeWhenBack) {
    resumeWhenBack = false
    if (state.item && !state.playing) listenPlayer.toggle()
  }
})
if (typeof window !== 'undefined') {
  // Closing the page, or a phone's browser put away: the last word outlives it.
  window.addEventListener('pagehide', () => {
    void sendSpeed(true)
    if (!state.item || over()) return
    tell()
    say('paused', true)
  })
}

// ---- opening ----

/** The later of the place the server has and the one this browser could not tell it. */
function placeOf(item: ListenItemPage, kept: Kept | null): { positionMs: number; since: number; untold?: boolean } {
  const p = item.place
  const heard = p ? Date.parse(p.heardAt) : 0
  if (kept && kept.id === item.id && !kept.told && kept.at > heard && kept.positionMs > 0) return { positionMs: kept.positionMs, since: Math.max(0, Date.now() - kept.at), untold: true }
  if (!p || p.finished) return { positionMs: 0, since: 0 }
  return { positionMs: p.positionMs, since: Math.max(0, Date.now() - heard) }
}

async function open(id: string, o: { play: boolean; atMs?: number; quiet?: boolean }): Promise<void> {
  const my = ++turn
  measuring = null
  const profile = profileNow()
  if (!profile) return
  if (!o.quiet) set({ opening: id, error: null })
  // (Not any more once something else was asked for, or what plays was pressed again.)
  const wanted = () => my === turn && (o.quiet || state.opening === id)
  const were = new Map(unsaved)
  let item: ListenItemPage
  try {
    item = asChosen(await listen.item(id), were)
  } catch (e) {
    if (!wanted()) return
    const status = (e as { status?: number } | null)?.status
    // What was kept here is not there any more: forgotten, without a word.
    if (o.quiet) {
      if (status === 404) writeKept(profile, null)
      else if (!status) unrestored = true
      return
    }
    set({ opening: null })
    toast.show(e instanceof Error ? e.message : "That couldn't be played.", 6000)
    return
  }
  if (!wanted() || profileNow() !== profile) return
  if (!item.files.length) {
    set({ opening: null })
    if (!o.quiet) toast.show("There's nothing to play in it.", 6000)
    return
  }
  const from = placeOf(item, readKept(profile))
  if (o.quiet && from.positionMs === 0) return // (finished elsewhere: no bar for it)
  const start0 = item.choices.skipStartMs ?? 0
  let ms = o.atMs ?? (from.positionMs > 0 ? (o.play ? Math.max(0, from.positionMs - backAfter(from.since)) : from.positionMs) : start0)
  if (item.lengthMs && ms >= item.lengthMs - 1000) ms = 0
  // The one before is told where it was left.
  if (state.item && state.item.id !== item.id && !(state.item.place?.finished ?? false)) {
    tell()
    say('stopped')
  }
  audio?.pause()
  broken = true
  tries = 0
  restarts = 0
  resumeWhenBack = false
  unrestored = false
  floor = o.atMs ?? 0
  pausedAt = o.play ? 0 : Date.now() - (o.atMs == null ? from.since : 0)
  toldAt = Date.now()
  taken = null
  progress = { positionMs: ms, lengthMs: item.lengthMs ?? 0 }
  chapterWas = chapterIn(item, ms)
  // (Heard to its end and begun again: it is not "heard" while it plays.)
  set({ item: item.place?.finished ? { ...item, place: undefined } : item, opening: null, error: null, playing: o.play, waiting: o.play, speed: item.choices.speed || usualSpeed(), sleep: o.play && state.sleep?.kind === 'time' ? state.sleep : null })
  progressListeners.forEach((l) => l())
  presence.set(true)
  const untold = from.untold
  write(!o.play && !untold)
  if (!o.play) {
    // A place the server never heard of (it was away when the page was closed): told now, with how long ago it was.
    if (untold) listen.place(item.id, { positionMs: from.positionMs, ofMs: item.lengthMs, agoMs: Math.round(from.since) }).then(() => my === turn && write(true), () => undefined)
    return
  }
  load(ms)
  start()
  listenChanges.tell()
}

/** Before its first sound its length is the podcast's word for it, and it may have no chapters: the server measures the copy. */
let measuring: string | null = null
function measure() {
  const item = state.item
  if (!item || item.measured || measuring === item.id) return
  measuring = item.id
  const look = (n: number) => {
    if (n >= MEASURE_MS.length) return
    setTimeout(() => {
      if (measuring !== item.id || state.item?.id !== item.id) return
      listen.item(item.id).then(
        (now) => {
          if (measuring !== item.id || state.item?.id !== item.id) return
          if (!now.measured) return look(n + 1)
          measuring = null
          set({ item: { ...now, place: state.item.place, choices: state.item.choices } })
          chapterWas = chapterAt(progress.positionMs)
          tell()
        },
        () => look(n + 1),
      )
    }, MEASURE_MS[n])
  }
  look(0)
}

// ---- failures ----

/** It stopped because the server was away: it goes on by itself when it is back. */
let resumeWhenBack = false
/** What was kept could not be read back (the server was away). */
let unrestored = false
let stallTimer: ReturnType<typeof setTimeout> | undefined
let stalled = false
let restarts = 0

function watchStall() {
  const on = state.playing && state.waiting
  if (on === stalled) return
  stalled = on
  clearTimeout(stallTimer)
  if (on) stallTimer = setTimeout(() => void onStall(), STALL_MS)
}

/** Loads the file again where it is, and goes on. */
function reload() {
  const ms = position()
  failedAt = ms
  load(ms)
  start()
}

async function onStall() {
  stalled = false
  const my = turn
  if (!state.item || !state.playing || !state.waiting) return
  const up = await connection.check()
  if (my !== turn || !state.playing || !state.waiting) return
  if (!up) return away()
  if (restarts < TRIES) {
    restarts++
    reload()
    watchStall()
    return
  }
  fail("It isn't coming through. Try again in a moment.")
}

function away() {
  resumeWhenBack = true
  const link = connection.get()
  fail(connectionWords(link === 'ok' ? 'away' : link).title + '. It goes on when the server is back.')
}

function fail(words: string) {
  tell()
  const ms = progress.positionMs
  broken = true
  audio?.pause()
  progress = { ...progress, positionMs: ms }
  pausedAt = Date.now()
  set({ playing: false, waiting: false, error: words })
  write(false)
}

async function onError() {
  const item = state.item
  const file = files()[at]
  if (!item || !file || broken) return
  // Where it was, before the element forgets it.
  tell()
  if (!state.playing) {
    broken = true // (nobody waits for it: loaded anew at the next press)
    return
  }
  const my = turn
  if (!state.waiting) set({ waiting: true })
  let why: (Error & { status?: number }) | null
  try {
    why = await listen.whyNot(file.id)
  } catch {
    const up = await connection.check()
    if (my !== turn || !state.playing) return
    if (!up) return away()
    why = null
  }
  if (my !== turn || !state.playing) return
  if (why?.status === 401 && tries < TRIES) {
    tries++
    await mediaPass.renew()
    if (my !== turn || !state.playing) return
    return reload()
  }
  if (!why && tries < TRIES) {
    tries++
    return reload()
  }
  fail(why?.message || "This browser can't play it. The app can.")
}

// ---- the sleep timer ----

let sleepTimer: ReturnType<typeof setInterval> | undefined
function watchSleep() {
  clearInterval(sleepTimer)
  sleepTimer = undefined
  applyVolume()
  if (state.sleep?.kind !== 'time') return
  sleepTimer = setInterval(() => {
    const s = state.sleep
    if (s?.kind !== 'time') return watchSleep()
    const left = s.until - Date.now()
    if (left > 0) return void (left < FADE_MS && applyVolume(left / FADE_MS))
    set({ sleep: null })
    if (state.playing) {
      listenPlayer.pause()
      toast.show('The sleep timer stopped it')
    }
    watchSleep()
  }, 500)
}

// ---- pausing and going on ----

/** It stopped sounding: noted, told and remembered. */
function stopHere() {
  turn++
  tell()
  pausedAt = Date.now()
  set({ playing: false, waiting: false, opening: null })
  say('paused')
}

/** Heard to its end, and nobody has gone back in it since. */
const over = () => !!state.item?.place?.finished && !state.playing && progress.lengthMs > 0 && progress.positionMs >= progress.lengthMs - 1000

async function goOn() {
  const item = state.item
  if (!item) return
  turn++
  const long = pausedAt ? Date.now() - pausedAt : 0
  const anew = over()
  const ms = anew ? (item.choices.skipStartMs ?? 0) : Math.max(Math.min(floor, progress.positionMs), progress.positionMs - backAfter(long))
  if (anew) state = { ...state, item: { ...item, place: undefined } }
  set({ playing: true, waiting: true, opening: null, error: null })
  if (broken || !audio) load(ms)
  else if (Math.abs(ms - progress.positionMs) > 200) goTo(ms)
  start()
  pausedAt = 0
  if (long < ASK_AFTER_MS || anew) return
  // It was paused for a while: heard further on another device meanwhile? It plays at once
  // from here, and nothing is told to the server until it has said (the older place would win).
  const mine = (asking = {})
  held = false
  const hand = hands
  const were = new Map(unsaved)
  try {
    const now = asChosen(await listen.item(item.id), were)
    // (Closed, or moved by hand since: that is where it is to be.)
    if (asking !== mine || state.item?.id !== item.id || hands !== hand) return
    const p = now.place
    const known = Math.max(taken?.id === item.id ? Date.parse(taken.heardAt) || 0 : 0, item.place ? Date.parse(item.place.heardAt) || 0 : 0)
    if (p && !p.finished && Date.parse(p.heardAt) > known + 1000 && Math.abs(p.positionMs - ms) > SAME_PLACE_MS) {
      const was = ms
      goTo(p.positionMs)
      floor = p.positionMs
      toast.show('Moved to where you left off on another device', undefined, { label: 'Go back', onSelect: () => listenPlayer.seek(was) })
    }
    set({ item: { ...now, place: p } })
  } catch {
    /* not known: it goes on from here */
  } finally {
    if (asking === mine) {
      asking = null
      if (held) say(state.playing ? 'playing' : 'paused')
    }
  }
}

// ---- what the page may do ----

export const listenPlayer = {
  get: () => state,
  progress: () => progress,
  subscribe(l: () => void): () => void {
    stateListeners.add(l)
    return () => stateListeners.delete(l)
  },
  subscribeProgress(l: () => void): () => void {
    progressListeners.add(l)
    return () => progressListeners.delete(l)
  },
  /** Plays an item from its place, or from a moment of it. The one in the player goes on. */
  play(id: string, atMs?: number) {
    bless()
    if (state.item?.id === id) {
      // Another one is on its way: this press says it is not wanted any more.
      if (state.opening) set({ opening: null })
      if (atMs != null) listenPlayer.seek(atMs)
      if (!state.playing) void goOn()
      return
    }
    void open(id, { play: true, atMs })
  },
  toggle() {
    if (!state.item) return
    if (state.playing) return listenPlayer.pause()
    bless()
    void goOn()
  },
  pause() {
    if (!state.playing) return
    resumeWhenBack = false
    stopHere()
    audio?.pause()
  },
  /** By hand, to a moment of the whole. */
  seek(ms: number) {
    if (!state.item) return
    const to = Math.max(0, ms)
    hands++
    goTo(to)
    floor = progress.positionMs
    if (!state.playing) pausedAt = Date.now()
    say(state.playing ? 'playing' : 'paused')
    media()
  },
  skip(by: number) {
    listenPlayer.seek(progress.positionMs + by)
  },
  /** To the chapter before or after; before its first seconds are over, to the one before. */
  chapter(by: 1 | -1) {
    const all = state.item?.chapters ?? []
    const now = chapterAt(progress.positionMs)
    const to = by > 0 ? now + 1 : progress.positionMs - (all[now]?.startMs ?? 0) > 3000 ? now : now - 1
    if (all[to]) listenPlayer.seek(all[to].startMs)
  },
  /** How fast this show or book is heard, from now on and on every device of the profile. */
  setSpeed(speed: number) {
    const v = Math.max(0.5, Math.min(3.5, Math.round(speed * 20) / 20))
    const item = state.item
    if (!item || v === state.speed) return
    set({ speed: v, item: { ...item, choices: { ...item.choices, speed: v } } })
    applySpeed()
    const about = item.showId ?? item.id
    const profile = profileNow()
    if (choosing && (choosing.about !== about || choosing.profile !== profile)) void sendSpeed()
    clearTimeout(choosing?.timer)
    if (!profile) return
    choosing = { about, profile, speed: v, timer: setTimeout(() => void sendSpeed(), SPEED_WAIT_MS) }
    unsaved.set(speedKey(about, profile), choosing)
  },
  /** When the speed chosen here is saved: for a page about to change what else is chosen for the show, whose answer names them all. */
  speedSaved: () => sendSpeed(),
  /** How a show or a book is heard was changed on its page: what is in the player of it follows. */
  chosen(about: string, choices: ListenChoices) {
    const item = state.item
    if (!item || (item.showId ?? item.id) !== about) return
    set({ item: { ...item, choices }, speed: choices.speed || usualSpeed() })
    applySpeed()
  },
  /** What has no speed of its own is heard at this one, on this device. */
  setUsualSpeed(speed: number) {
    keep(SPEED_KEY, speed)
  },
  setSleep(sleep: Sleep | null) {
    set({ sleep })
    watchSleep()
  },
  setVolume(v: number) {
    const volume = Math.max(0, Math.min(1, v))
    keep(VOLUME_KEY, volume)
    set({ volume, muted: false })
    applyVolume()
  },
  toggleMute() {
    set({ muted: !state.muted })
    applyVolume()
  },
  dismissError() {
    resumeWhenBack = false
    set({ error: null })
  },
  /** Stops and puts the player away; what was heard of it stays. Answers how to take that back. */
  close(): () => void {
    const item = state.item
    if (!item) return () => undefined
    const profile = profileNow()
    tell()
    const ms = progress.positionMs
    if (!item.place?.finished) say('stopped')
    put()
    if (profile) writeKept(profile, null)
    listenChanges.tell()
    return () => void (state.item || open(item.id, { play: false, atMs: ms }))
  },
  /** It was marked heard (or not begun) in a list: the player does not say otherwise afterwards. */
  marked(id: string) {
    if (state.item?.id !== id) return
    const profile = profileNow()
    put()
    if (profile) writeKept(profile, null)
  },
}

// ---- the speed chosen, on its way to the server ----

/** It waits this long for another press: what one goes through on the way to a speed is not sent. */
const SPEED_WAIT_MS = 600
interface Chosen {
  about: string
  profile: string
  speed: number
  timer: ReturnType<typeof setTimeout>
}
/** The speed that waits, with the show and the profile it is for: both may be others by the time it goes. */
let choosing: Chosen | null = null
let speedSent: Promise<void> = Promise.resolve()

/** The last speed of each show that the server has not answered for yet, waiting or on its way. */
const unsaved = new Map<string, Chosen>()
const speedKey = (about: string, profile: string | null) => `${profile ?? ''} ${about}`

/**
 * An item as the server answered, with the speed chosen here where the answer may not know of
 * it yet. `were`: what was unsaved as the item was asked for (saved since, the answer can be
 * from before). So nothing waits for a slow line, and no old speed comes back by it.
 */
function asChosen(item: ListenItemPage, were: Map<string, Chosen>): ListenItemPage {
  const key = speedKey(item.showId ?? item.id, profileNow())
  const c = unsaved.get(key) ?? were.get(key)
  return c ? { ...item, choices: { ...item.choices, speed: c.speed } } : item
}

/** Sends the speed that waits, now, after those before it (`last`: at once, the page is closing). Done when it is answered. */
function sendSpeed(last = false): Promise<void> {
  const c = choosing
  choosing = null
  if (!c) return speedSent
  clearTimeout(c.timer)
  const key = speedKey(c.about, c.profile)
  const done = () => void (unsaved.get(key) === c && unsaved.delete(key))
  if (!session.get()) {
    done() // (signed out: there is nobody to save it for)
    return speedSent
  }
  const go = () =>
    listen.choose(c.about, { speed: c.speed }, last, c.profile).then(done, (e: unknown) => {
      done()
      toast.show(`The speed wasn't saved. ${e instanceof Error ? e.message : ''}`.trim(), 6000)
    })
  speedSent = last ? go() : speedSent.then(go)
  return speedSent
}

/** Empties the player. */
function put() {
  turn++
  measuring = null
  resumeWhenBack = false
  broken = true
  pending = null
  asking = null
  if (audio) {
    audio.pause()
    audio.removeAttribute('src')
    audio.load()
  }
  clearInterval(sleepTimer)
  sleepTimer = undefined
  progress = { positionMs: 0, lengthMs: 0 }
  state = { ...fresh(), volume: state.volume, muted: state.muted }
  set({})
  progressListeners.forEach((l) => l())
  presence.set(false)
}

/** What was in the player before the reload, paused where it was. */
export async function restoreListen(): Promise<void> {
  const profile = profileNow()
  if (!profile || state.item || state.opening) return
  const k = readKept(profile)
  if (k) await open(k.id, { play: false, quiet: true })
}
connection.onBack(() => {
  if (unrestored) void restoreListen()
})

// Another profile, or nobody: what one was hearing is not the other's.
let whose = profileNow()
session.subscribe(() => {
  const now = profileNow()
  if (now === whose) return
  whose = now
  if (state.item || state.opening) put()
})

// ---- the keyboard's media keys and the system's "now playing" ----

let mine = false
const ACTIONS: MediaSessionAction[] = ['play', 'pause', 'previoustrack', 'nexttrack', 'seekto', 'seekbackward', 'seekforward']
const system = () => (typeof navigator !== 'undefined' ? navigator.mediaSession : undefined)

/** Takes the media keys while the listening bar is the one shown. */
export function claimListenKeys() {
  const ms = system()
  mine = true
  if (!ms) return
  const on = (action: MediaSessionAction, handler: MediaSessionActionHandler) => {
    try {
      ms.setActionHandler(action, handler)
    } catch {
      /* an action this browser does not know */
    }
  }
  on('play', () => !state.playing && listenPlayer.toggle())
  on('pause', () => listenPlayer.pause())
  // The buttons of a headset and a car: back a little and on, never out of the episode.
  on('previoustrack', () => listenPlayer.skip(-BACK_MS))
  on('nexttrack', () => listenPlayer.skip(AHEAD_MS))
  on('seekto', (d) => d.seekTime != null && listenPlayer.seek(d.seekTime * 1000))
  on('seekbackward', (d) => listenPlayer.skip(-(d.seekOffset ? d.seekOffset * 1000 : BACK_MS)))
  on('seekforward', (d) => listenPlayer.skip(d.seekOffset ? d.seekOffset * 1000 : AHEAD_MS))
  media()
}

/** Gives them up: to nobody, or to the music, which has taken them already then. */
export function releaseListenKeys() {
  mine = false
  shown = ''
  const ms = system()
  if (!ms || sound.last() === 'music') return
  for (const action of ACTIONS) {
    try {
      ms.setActionHandler(action, null)
    } catch {
      /* an action this browser does not know */
    }
  }
  ms.metadata = null
  ms.playbackState = 'none'
}

let shown = ''
function media() {
  const ms = system()
  if (!ms || !mine) return
  const item = state.item
  if (item && shown !== item.id && typeof MediaMetadata !== 'undefined') {
    shown = item.id
    const artwork = [160, 320, 640].flatMap((w) => {
      const src = listen.artUrl(item.image, w)
      return src ? [{ src, sizes: `${w}x${w}` }] : []
    })
    ms.metadata = new MediaMetadata({ title: item.title, artist: byOf(item), album: item.kind === 'book' ? (item.series ?? '') : '', artwork })
  }
  ms.playbackState = item ? (state.playing ? 'playing' : 'paused') : 'none'
  if (!item || !ms.setPositionState || !(progress.lengthMs > 0)) return
  try {
    ms.setPositionState({ duration: progress.lengthMs / 1000, position: Math.min(progress.positionMs, progress.lengthMs) / 1000, playbackRate: state.speed })
  } catch {
    /* a place past the length, for a moment */
  }
}

sound.join('listen', { playing: () => state.playing, pause: () => listenPlayer.pause(), subscribe: listenPlayer.subscribe })

/** For tests: as the page finds it. */
export function resetListenForTests() {
  put()
  clearTimeout(choosing?.timer)
  choosing = null
  unsaved.clear()
  speedSent = Promise.resolve()
  audio = null
  at = 0
  taken = null
  sending = null
  again = null
  refusedSaid = false
  unrestored = false
  toldAt = 0
  wroteAt = 0
  mine = false
  shown = ''
  whose = profileNow()
  state = fresh()
  sound.join('listen', { playing: () => state.playing, pause: () => listenPlayer.pause(), subscribe: listenPlayer.subscribe })
}
