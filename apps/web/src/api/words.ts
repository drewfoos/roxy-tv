// The words for every code of docs/api/errors.md ("How clients word them"): what the web
// says for each refusal and failure the server names, the same words the phone and the TV
// show. A module of its own, beside the client, so that what draws errors (the notices,
// the sign-in) does not depend on the client itself (tests stand in for the client whole).
import { session } from './session'

/** What an error answer carries besides its words and code (docs/api/errors.md, "The shape of an error"). */
export interface ErrorFacts {
  /** The reference the server's log has the real cause under. */
  ref?: string
  /** Seconds the server asked to be left alone for (its `Retry-After`). */
  retryAfterSec?: number
  /** Why the server ended this device's sign-in (`unauthorized` only). */
  reason?: string
  /** Which other service let the request down (`upstream_*`): sonarr, radarr, tmdb, anilist. */
  upstream?: string
  /** That service's own words, sent to an admin only. */
  detail?: string
  /** The server's own sentence, as it sent it (the message is the table's words). */
  serverWords?: string
}

/** How a reference is said under the words: "… Reference 6004615f." (see splitReference). */
export const withReference = (words: string, ref: string | undefined): string => (ref ? `${words} Reference ${ref}.` : words)

/** The words and the reference apart, for a place that shows the reference small under them. */
export function splitReference(text: string): { words: string; ref: string | null } {
  const m = /^([\s\S]*?)\s*Reference ([0-9A-Za-z-]{4,40})\.?$/.exec(text)
  return m && m[1] ? { words: m[1], ref: m[2] } : { words: text, ref: null }
}

/** A sentence of the server's own: capital first, a stop at its end. */
export function sentence(words: string): string {
  const w = words.trim()
  if (!w) return w
  return w[0].toUpperCase() + w.slice(1) + (/[.!?…]$/.test(w) ? '' : '.')
}

/** "{Service}" of the table: `upstream` as people write it. */
export function serviceName(upstream: string | undefined): string {
  switch ((upstream ?? '').toLowerCase()) {
    case 'sonarr':
      return 'Sonarr'
    case 'radarr':
      return 'Radarr'
    case 'tmdb':
      return 'TMDB'
    case 'anilist':
      return 'AniList'
    case 'prowlarr':
      return 'Prowlarr'
    case 'trakt':
      return 'Trakt'
    case '':
      return 'A service the server uses'
    default:
      return upstream!.charAt(0).toUpperCase() + upstream!.slice(1)
  }
}

/** A wait as people say it: "30 seconds", "a minute", "5 minutes". */
export function waitWords(sec: number | undefined): string {
  if (sec == null || !Number.isFinite(sec) || sec <= 0) return 'a moment'
  if (sec < 60) return sec === 1 ? 'a second' : `${Math.ceil(sec)} seconds`
  const min = Math.ceil(sec / 60)
  return min === 1 ? 'a minute' : `${min} minutes`
}

/** Why the server ended this device's sign-in (`reason` of `unauthorized`), in words. */
export const SIGNED_OUT_WORDS: Record<string, string> = {
  removed: 'This device was signed out from another device. Sign in again.',
  password: 'You were signed out because the password was changed. Sign in with the new password.',
  idle: "You were signed out because this device wasn't used for six months. Sign in again.",
  signed_out: 'You signed out on this device. Sign in again.',
  account_disabled: "This account has been turned off. Ask the server's owner.",
  account_deleted: 'This account no longer exists on this server.',
}
export const SIGNED_OUT = "You're signed out. Sign in again."

type Said = string | ((f: ErrorFacts, admin: boolean) => string)
/** The server's own `error` is what is said (its words say what to do). */
export const SERVER: Said = (f) => sentence(f.serverWords ?? '')
export const ROXY_PROBLEM = 'Roxy had a problem. Try again in a moment.'
export const TOO_MANY_REQUESTS = 'Roxy is getting too many requests from this device. Try again in a moment.'

/**
 * Every code of docs/api/errors.md and what the web says for it: the table's "What a
 * client says", the same words the phone and the TV show. `errorWords.test.ts` reads the
 * document and fails on a code it lists that is not here, or one here it does not list.
 */
export const CODE_WORDS: Record<string, Said> = {
  // signed in or not
  unauthorized: (f) => SIGNED_OUT_WORDS[f.reason ?? ''] ?? SIGNED_OUT,
  profile_gone: 'That profile no longer exists. Choose a profile.',
  client_too_old: 'This app is too old for this server. Update the app.',
  too_many_wrong_passwords: (f) => `Too many wrong passwords. Try again in ${waitWords(f.retryAfterSec)}.`,
  link_expired: 'This code has expired. Ask the TV for a new one.',
  setup_code: SERVER,
  // the server's own failures
  server_error: ROXY_PROBLEM,
  disk_full: "The server's disk is full, so this wasn't saved. The server's owner needs to make room.",
  busy: 'Roxy is busy. Try again in a moment.',
  // busy and limits that pass
  rate_limited: TOO_MANY_REQUESTS,
  too_many_at_once: TOO_MANY_REQUESTS,
  body_timeout: 'The upload stopped. Try again.',
  poll_replaced: SERVER,
  check_running: 'A check of the database is already running.',
  // playing a video or a song
  file_gone: 'This video is no longer on the server.',
  file_replaced: 'This video was replaced on the server. Playing the new file.',
  file_unreadable: "The server can't read this file. The server's owner can see why.",
  not_media: "This file isn't a video or a song any more. The server's owner can see why.",
  conversions_full: 'The server is converting as many videos as it can. Try again when one ends, or choose Original quality.',
  too_many_conversions: 'This device started too many videos at once. Wait a moment.',
  conversions_busy: 'Playing the original file: Roxy is busy converting.',
  cannot_convert: "This song can't be converted, so its original file plays.",
  waveform_busy: SERVER,
  downloads_busy: 'Too many downloads are under way. Try again when one has finished.',
  // not set up
  discover_not_set_up: (_f, admin) => (admin ? 'Discover needs a TMDB key: add one under Account → Server.' : "Discover isn't set up on this server yet."),
  requests_not_set_up: (_f, admin) => (admin ? 'Connect Sonarr and Radarr under Account → Server.' : "Requests aren't set up on this server yet."),
  no_source: "Music Discover isn't set up on this server.",
  // another service
  upstream_away: (f, admin) => `${serviceName(f.upstream)} isn't answering. ${admin ? 'Check its address under Account → Server.' : 'Try again later.'}`,
  upstream_key: (f, admin) => `${serviceName(f.upstream)} refused the server's key. ${admin ? 'Enter it again under Account → Server.' : "The server's owner needs to enter it again."}`,
  upstream_error: (f, admin) =>
    admin && (f.serverWords || f.detail) ? [sentence(f.serverWords ?? ''), f.detail ? sentence(f.detail) : ''].filter(Boolean).join(' ') : `${serviceName(f.upstream)} couldn't do this. The server's owner can see why.`,
  source_away: "The music source isn't answering. Try again in a moment.",
  source_key: "The music source refuses the server's key. The server's owner needs to fix it.",
  source_later: 'The music source is holding back for now. Try again later.',
  not_a_source: SERVER,
  source_cannot: "The music source can't do that.",
  trakt_key: SERVER,
  // limits of what is saved
  too_many_profiles: 'An account has at most 6 profiles. Remove one to add another.',
  not_a_title: 'Only a show or a film can be on the Watchlist.',
  too_many_ids: SERVER,
  too_many_songs: "That's more songs than a playlist holds.",
  too_many_playlists: 'You have as many playlists as a profile can have. Delete one to make another.',
  playlist_full: 'That playlist is full.',
  playlists_full: 'Your playlists are full. Remove some songs first.',
  too_many_entries: SERVER,
  import_full: "That's as much listening history as a profile keeps.",
  too_many_aliases: SERVER,
  unknown_artist: "That artist isn't in the library.",
  unknown_time_zone: SERVER,
  // music Discover
  in_library: 'That song is already in your library.',
  too_many_gets: SERVER,
  unknown_song: "That suggestion isn't there any more. Open Discover again.",
  too_many_hidden: "That's as many suggestions as can be hidden.",
  not_found: SERVER,
  // podcasts and audiobooks
  listen_address: "That isn't an address. A podcast's looks like https://example.com/feed.xml.",
  listen_no_podcast: "There's no podcast at that address.",
  listen_gone: "Its server doesn't have this any more.",
  listen_locked: "Its server doesn't let Roxy in. If it's a paid podcast, its address may have changed.",
  listen_too_large: "What's at that address is too large.",
  listen_away: "Its server isn't answering. Try again in a moment.",
  listen_no_sound: "What its server sends can't be played.",
  listen_book_gone: "That book isn't there any more.",
  listen_no_list: "That isn't a list of podcasts. Another app calls it an OPML file.",
}

/**
 * What a person reads for an error answer: the table's words for its code, else (no code:
 * an older server, a plain refusal) the server's own sentence for a 4xx and Roxy's "had a
 * problem" for a 5xx; the reference after them when the answer carried one. An admin is
 * given the words an admin can act on where the table has them.
 */
export function wordsFor(status: number, code: string, facts: ErrorFacts, admin = !!session.get()?.isAdmin): string {
  const said = code ? CODE_WORDS[code] : undefined
  let words: string
  if (said) words = typeof said === 'string' ? said : said(facts, admin)
  else if (status >= 500) words = ROXY_PROBLEM
  else words = sentence(facts.serverWords ?? '')
  if (!words) words = status >= 500 ? ROXY_PROBLEM : `Roxy refused it (error ${status}). Try again.`
  return withReference(words, facts.ref)
}

/** Said for an answer that is not Roxy's (an HTML page of a proxy or another server). */
export const NOT_ROXY = "Can't reach your Roxy server: something else answered in its place."


/** Said for a title the library no longer has (a 404 of the title itself). */
export const TITLE_GONE = "This title isn't in the library any more."

/** Said for an answer that arrived cut short (half its JSON). */
export const CUT_SHORT = "The server's answer was cut short. Try again."

/** Said for a call given up on at its limit while the server answers its health check. */
export const TOOK_TOO_LONG = "Roxy didn't answer in time. Try again."

/** What an error answer says: its code, the table's words for it, and the rest it carries. */
export interface Answer {
  status: number
  code: string
  words: string
  facts: ErrorFacts
}

/**
 * Reads an answer that is not OK from its status, its headers and its body (already read,
 * or null when it was not JSON): the players' look at a stream and the client's errors
 * both go by it, so all of them say the table's words.
 */
export function readAnswer(status: number, headers: Headers | undefined | null, body: unknown): Answer {
  const j = (body && typeof body === 'object' ? body : {}) as Record<string, unknown>
  const str = (v: unknown) => (typeof v === 'string' ? v : undefined)
  // A header is taken only in its own shape: a code is a word, a reference letters and
  // digits, a wait a number (whatever else a stand-in or a proxy puts there is not).
  const header = (name: string, shape: RegExp) => {
    const v = headers?.get?.(name)
    return typeof v === 'string' && shape.test(v.trim()) ? v.trim() : undefined
  }
  const code = str(j.code) ?? header('X-Roxy-Code', /^[a-z][a-z_]{1,40}$/) ?? ''
  const retry = Number(header('Retry-After', /^\d{1,6}$/) ?? NaN)
  const facts: ErrorFacts = {
    ref: str(j.ref) ?? header('X-Roxy-Ref', /^[0-9A-Za-z-]{4,40}$/),
    retryAfterSec: Number.isFinite(retry) && retry >= 0 ? retry : undefined,
    reason: str(j.reason),
    upstream: str(j.upstream),
    detail: str(j.detail),
    serverWords: str(j.error) ?? '',
  }
  return { status, code, words: wordsFor(status, code, facts), facts }
}
