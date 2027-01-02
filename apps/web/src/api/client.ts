// The /v1 client. Same origin as the page: the server serves the app itself, and the
// Vite dev server proxies /v1 to it. Every call carries the device token and the
// profile; a 401 clears the session so the app returns to the login screen.
import type { CommentSort, CommentsPage } from './comments'
import { session, deviceName, type Session } from './session'
import { connection, connectionWords } from './connection'
import type { AccountUser, ActiveSessions, AddressSettings, ApiKeyRow, ArrSettings, ArrTest, AvatarCharacter, BrowseResponse, DatabaseExamination, DatabaseInfo, IdentifyCandidate, LibraryFolder, ManageStatus, MediaRequest, SignedInDevice, TranscodingSettings, WebhookEvent } from './admin'
import type { DiscoverDetail, DiscoverEpisode, DiscoverFilms, DiscoverItem, DiscoverResponse, ItemDetails, HomeResponse, Item, ItemsResponse, LegalDoc, RequestRow, LoginResponse, MediaSource, MediaTokenResponse, Profile, ProfilesResponse, RelatedResponse, SearchResponse, Section, SetupStatus, SourceFont, StandInFace, StandInTable, SystemInfo, TitlePageAnswer, TrickplayManifest, UserData, Me } from './types'
import { serverWidth } from './imageWidths'
import { tmdbSized } from './tmdbSizes'
import { CUT_SHORT, NOT_ROXY, readAnswer, SIGNED_OUT, TITLE_GONE, TOOK_TOO_LONG, type ErrorFacts } from './words'

// The words of every error code live beside the client; reached from here as well.
export * from './words'

export const APP_VERSION = '0.1.0'

export class ApiError extends Error {
  ref: string
  retryAfterSec: number | undefined
  reason: string
  upstream: string
  detail: string
  serverWords: string
  constructor(
    public status: number,
    message: string,
    /** The server's name for the refusal (its `code`: "downloads_busy"), '' when it gave none. */
    public code = '',
    facts: ErrorFacts = {},
  ) {
    super(message)
    this.ref = facts.ref ?? ''
    this.retryAfterSec = facts.retryAfterSec
    this.reason = facts.reason ?? ''
    this.upstream = facts.upstream ?? ''
    this.detail = facts.detail ?? ''
    this.serverWords = facts.serverWords ?? message
  }
}

/** The request got no answer: no network, or the server is not there. */
export class NetworkError extends ApiError {
  constructor(message: string) {
    super(0, message)
  }
}

/**
 * The error an answer that is not OK stands for (see readAnswer): every place that reads
 * an error answer itself (a download's check) makes its error here, so all of them say
 * the table's words.
 */
export function errorOfAnswer(status: number, headers: Headers | undefined | null, body: unknown): ApiError {
  const a = readAnswer(status, headers, body)
  return new ApiError(status, a.words, a.code, a.facts)
}

/**
 * Codes a client asks again for by itself after `Retry-After`, saying nothing unless that
 * fails too ("Quietly" in docs/api/errors.md): the server did nothing with the request.
 */
const QUIET_CODES = new Set(['rate_limited', 'too_many_at_once', 'busy'])
/** Times a call is asked again quietly, and the longest wait taken for it. */
export const QUIET_TRIES = 2
export const QUIET_WAIT_MAX_SEC = 10

/**
 * The request was given up on at its limit (callLimitMs): no answer in time. A kind of
 * NetworkError, so everything that waits for the server treats it as one; what said "not
 * saved" can say "Roxy didn't answer in time" instead of "can't reach" (app/saving.ts).
 */
export class TimedOut extends NetworkError {
  constructor(message: string) {
    super(message)
    this.name = 'TimedOut'
  }
}

/**
 * For a side load a page can do without (extras, related titles): any answer that is an
 * error gives `empty`, but no answer at all is thrown on, so the row is not remembered as
 * empty and loads by itself when the server is back.
 */
export function orEmpty<T>(empty: T): (e: unknown) => T {
  return (e) => {
    if (e instanceof NetworkError) throw e
    return empty
  }
}

/** How long a read may go without its whole answer before it is given up on. */
export const CALL_LIMIT_MS = 30_000
/**
 * The same for calls that are slow by their nature: every change (the server may be
 * waiting on Sonarr or Radarr, and giving up here would not undo it), Discover (it asks
 * TMDB and AniList: a first look for a series' films takes ten seconds and more), the
 * pages of music Discover (a search, an artist, an album: the server asks the music
 * source, which may take fifteen seconds; the rows themselves never wait for it), a search
 * for podcasts and free audiobooks (two places on the internet are asked) and the
 * sign-in code's wait (held open by the server for 25 s on purpose).
 */
export const SLOW_CALL_LIMIT_MS = 120_000

/**
 * Changes that are one flag on one row, which the server makes in milliseconds: a heart,
 * the Watchlist, watched, Continue Watching, a video's place (player/placeSaves: one not
 * taken is kept and sent again). Given the 120 s of every change, a hung one
 * looked saved for two minutes and then quietly undid itself (audit 2026-12-20 WG-1); it
 * is given up on sooner, and said (app/saving.ts).
 */
export const QUICK_CHANGE_LIMIT_MS = 20_000
const QUICK_CHANGES = ['/v1/me/favorite/', '/v1/me/played/', '/v1/me/continue/', '/v1/music/favorites/', '/v1/me/progress', '/v1/manga/', '/v1/listen/items/', '/v1/listen/next', '/v1/listen/choices/']

export function callLimitMs(method: string, path: string): number {
  if (method !== 'GET' && QUICK_CHANGES.some((p) => path.startsWith(p))) return QUICK_CHANGE_LIMIT_MS
  if (method !== 'GET' || path.startsWith('/v1/discover/') || path.startsWith('/v1/link/') || path.startsWith('/v1/music/discover/') || path.startsWith('/v1/listen/find')) return SLOW_CALL_LIMIT_MS
  return CALL_LIMIT_MS
}

/**
 * A call had no limit: against a server that took the connection and then said nothing (a
 * frozen host, a link that drops packets without closing) it waited for as long as the
 * browser cared to, minutes, with the page on its skeleton and nothing telling the app
 * the server was gone. Now it is given up on after its limit, as a call that got no
 * answer: the app shows it is waiting for the server and looks for it.
 *
 * `left`: the caller's own signal, for a call nobody waits for any more (the page that
 * made it is gone). The call ends at once with an AbortError; that says nothing about
 * the server, so the connection is not marked.
 *
 * Whose call it is is settled as it is made: asked again after a wait, with the profile
 * switched meanwhile, it is still the one's who made it. `as`: the profile it is for, where
 * that is not the one in use (something that waited for its turn).
 */
async function request<T>(method: string, path: string, body?: unknown, auth = true, keepalive = false, left?: AbortSignal, as?: string): Promise<T> {
  const now = auth ? session.get() : null
  const who = now && as ? { ...now, profileId: as } : now
  const limit = new AbortController()
  const ms = callLimitMs(method, path)
  const until = Date.now() + ms
  const timer = setTimeout(() => limit.abort(), ms)
  const leave = () => limit.abort()
  if (left?.aborted) leave()
  else left?.addEventListener('abort', leave)
  try {
    for (let tries = 0; ; tries++) {
      try {
        return await send<T>(method, path, body, who, keepalive, limit.signal, left)
      } catch (e) {
        // Too many requests, or the server busy for a moment: asked again after the wait it
        // named, a few times, within the call's own limit, and said only when that fails too
        // (docs/api/errors.md). A page used to show "too many requests; slow down" (WG-15).
        const wait = e instanceof ApiError && QUIET_CODES.has(e.code) ? e.retryAfterSec : undefined
        if (wait == null || tries >= QUIET_TRIES || wait > QUIET_WAIT_MAX_SEC || Date.now() + wait * 1000 >= until || left?.aborted) throw e
        await new Promise((r) => setTimeout(r, Math.max(wait, 0.25) * 1000))
        if (left?.aborted) throw leftError()
      }
    }
  } finally {
    clearTimeout(timer)
    left?.removeEventListener('abort', leave)
  }
}

const leftError = () => new DOMException('The page that asked is gone.', 'AbortError')

async function send<T>(method: string, path: string, body: unknown, s: Session | null, keepalive: boolean, signal: AbortSignal, left?: AbortSignal): Promise<T> {
  const headers: Record<string, string> = {}
  // (A file is sent as it is.)
  const file = typeof Blob !== 'undefined' && body instanceof Blob
  if (body !== undefined && !file) headers['Content-Type'] = 'application/json'
  if (s) {
    headers.Authorization = 'Bearer ' + s.token
    if (s.profileId) headers['X-Roxy-Profile'] = s.profileId
  }
  // keepalive lets a small request (a progress report) outlive the page that sent it.
  let res: Response
  try {
    res = await fetch(path, { method, headers, body: file ? (body as Blob) : body === undefined ? undefined : JSON.stringify(body), keepalive, signal })
  } catch {
    if (left?.aborted) throw leftError()
    // The browser's own text here is "Failed to fetch" / "NetworkError when attempting…":
    // say what happened instead, and let the app show it is waiting for the server.
    if (signal.aborted) throw await givenUp()
    connection.failed()
    const link = connection.get()
    throw new NetworkError(connectionWords(link === 'ok' ? 'away' : link).title)
  }
  // A proxy in front of the server answering for it (502 / 503 / 504 with a page of its
  // own) is not Roxy answering; Roxy's own errors with those codes are JSON.
  const json = (res.headers?.get('content-type') ?? '').includes('json')
  if (res.status >= 502 && res.status <= 504 && !json) {
    connection.failed()
    throw new NetworkError(connectionWords('away').title)
  }
  connection.answered()
  if (!res.ok) {
    let body: unknown = null
    try {
      body = await res.json()
    } catch {
      /* not JSON */
    }
    // An error that is not JSON is not Roxy's (an HTML page: a proxy, another server on
    // that address): its words are not said. It used to read "500 POST /v1/music/playlists".
    const err = body && typeof body === 'object' ? errorOfAnswer(res.status, res.headers, body) : new ApiError(res.status, NOT_ROXY)
    if (res.status === 401 && s) session.expire(s.token, err.code === 'unauthorized' || !err.code ? err.message : SIGNED_OUT)
    // The profile this request named is not this login's any more (deleted on another
    // device): forget it, which sends the app to "Who's watching?", saying why.
    if (res.status === 409 && err.code === 'profile_gone' && s?.profileId) session.forgetProfile(s.profileId, err.message)
    throw err
  }
  if (res.status === 204) return undefined as T
  let text: string
  try {
    text = await res.text()
  } catch {
    if (left?.aborted) throw leftError()
    // The answer began and never ended within the limit: no answer, as far as the page goes.
    if (signal.aborted) throw await givenUp()
    // Cut off in the middle (the connection dropped): no answer either. Its own text was
    // the browser's ("Failed to fetch") and the app never looked for the server (WG-6).
    connection.failed()
    throw new NetworkError(connectionWords(connection.get() === 'offline' ? 'offline' : 'away').title)
  }
  if (!text) return undefined as T
  try {
    return JSON.parse(text) as T
  } catch {
    // Half an answer: "Unterminated string in JSON at position 864" was what a page said.
    throw new ApiError(res.status, CUT_SHORT)
  }
}


/**
 * A call given up on at its limit. That is the server away only when it does not answer
 * its health check either: a slow call behind a server that answers (it waits on Sonarr,
 * a hung save) marked the connection lost, and the strip said "Can't reach your Roxy
 * server" beside a page the server was answering (WG-13). Asked, so it is said rightly.
 */
async function givenUp(): Promise<TimedOut> {
  const up = await connection.check()
  const link = connection.get()
  return new TimedOut(up ? TOOK_TOO_LONG : connectionWords(link === 'ok' ? 'away' : link).title)
}

const get = <T>(path: string, auth = true) => request<T>('GET', path, undefined, auth)
const post = <T>(path: string, body?: unknown) => request<T>('POST', path, body ?? {})
/** A POST that may outlive the page that sent it (what a page says as it closes). */
const postLast = <T>(path: string, body?: unknown) => request<T>('POST', path, body ?? {}, true, true)
const del = <T>(path: string, body?: unknown) => request<T>('DELETE', path, body)
// (`as`: the profile it is for, see request.)
const put = <T>(path: string, body?: unknown, as?: string) => request<T>('PUT', path, body ?? {}, true, false, undefined, as)
const patch = <T>(path: string, body?: unknown, as?: string) => request<T>('PATCH', path, body ?? {}, true, false, undefined, as)

function q(params: Record<string, string | number | boolean | undefined>): string {
  const parts: string[] = []
  for (const [k, v] of Object.entries(params)) {
    if (v === undefined || v === false || v === '') continue
    parts.push(`${k}=${encodeURIComponent(v === true ? '1' : String(v))}`)
  }
  return parts.length ? '?' + parts.join('&') : ''
}

/** The request helpers, for the API's other sections (music.ts) that live in files of their own. */
/** put, for a small change that must outlive the page that makes it. */
const putLast = <T>(path: string, body?: unknown, as?: string) => request<T>('PUT', path, body ?? {}, true, true, undefined, as)
const patchLast = <T>(path: string, body?: unknown, as?: string) => request<T>('PATCH', path, body ?? {}, true, true, undefined, as)
export const call = { get, post, postLast, del, put, putLast, patch, patchLast, q }

/** The scripts the server has a subtitle fallback font for (GET /v1/subtitles/fallback-font?script=). */
export type FallbackScript = 'cjk' | 'arab' | 'thai'

export interface ItemsQuery {
  type: string
  parent?: string
  recursive?: boolean
  sort?: 'date_created' | 'title' | 'index'
  desc?: boolean
  limit?: number
  offset?: number
  includeSources?: boolean
  favorites?: boolean
}

/**
 * Pages of /v1/items until the total. Offsets move when the list changes underneath (a scan
 * adds or removes an episode between two pages): one shifts across the boundary and comes
 * twice, or is skipped, and a removal plus an addition leaves the total as it was. Each page
 * carries the server's items change counter (version): when it differs from the first
 * page's, the read starts over (three tries); an item seen twice is kept once. Lists up to
 * the server's cap (20000, 5000 with sources) come in one request: one consistent read.
 */
/** A plain fetch with the device token: for answers that are not the API's JSON. */
export function signedFetch(path: string, method = 'GET'): Promise<Response> {
  const s = session.get()
  return fetch(path, { method, headers: s ? { Authorization: 'Bearer ' + s.token } : {} })
}

export async function collectPages(fetch: (limit: number, offset: number) => Promise<ItemsResponse>, page = 20000): Promise<ItemsResponse> {
  let items: Item[] = []
  let total: number | undefined
  let complete = false
  // The version when the server sends it, else (an older server) the total.
  const mark = (r: ItemsResponse) => r.version ?? r.total
  for (let attempt = 0; attempt < 3 && !complete; attempt++) {
    items = []
    let first: number | undefined
    let moved = false
    let stalled = false
    // Advance by what came, not by what was asked: the server may send fewer than asked
    // (its own cap, lower with sources), and a short page is not the end then; the total is.
    for (let offset = 0; ; ) {
      const r = await fetch(page, offset)
      if (offset === 0) {
        first = mark(r)
        total = r.total
      } else if (mark(r) !== first) {
        moved = true
        break
      }
      items.push(...r.items)
      offset += r.items.length
      if (r.total != null ? items.length >= r.total : r.items.length < page) break
      if (r.items.length === 0) {
        // Short of the total and nothing more comes: no progress, not the end.
        stalled = true
        break
      }
    }
    complete = !moved && !stalled
    if (stalled) break // reading again would stall the same way
  }
  const seen = new Set<string>()
  items = items.filter((it) => !seen.has(it.id) && (seen.add(it.id), true))
  if (!complete) console.warn(`items: read ${items.length} of ${total ?? '?'}; the list is incomplete`)
  return { items, total: complete ? items.length : (total ?? items.length), complete }
}

/** A title the library no longer has says so in words ("item not found" was a page's error: WG-15). */
const titleGone = (e: unknown): never => {
  if (e instanceof ApiError && e.status === 404 && (e.code === '' || e.code === 'not_found')) throw new ApiError(404, TITLE_GONE, e.code, { ref: e.ref, serverWords: e.serverWords })
  throw e
}

export const api = {
  // ---- server and auth ----
  systemInfo: () => get<SystemInfo>('/v1/system/info', false),
  setupStatus: () => get<SetupStatus>('/v1/setup', false),
  /** First-time setup: makes the admin (only while no account exists, from the home network, with the server's setup code) and signs this browser in. */
  setupAdmin: (name: string, password: string, code = '') =>
    request<LoginResponse>('POST', '/v1/setup/admin', { name, password, code, client: 'roxy-web', device: deviceName(), deviceId: session.deviceId(), version: APP_VERSION }, false),
  async login(username: string, password: string): Promise<LoginResponse> {
    return request<LoginResponse>('POST', '/v1/auth/login', { username, password, client: 'roxy-web', device: deviceName(), deviceId: session.deviceId(), version: APP_VERSION }, false)
  },
  // ---- signing this browser in from a phone (the same flow a TV uses) ----
  linkStart: () =>
    request<{ code: string; secret: string; url: string; expiresIn: number }>('POST', '/v1/link/start', { client: 'roxy-web', device: deviceName(), deviceId: session.deviceId(), version: APP_VERSION }, false),
  /** Long-polls up to ~25 s; "done" carries this browser's own token. */
  /** `left` ends the wait when the page showing the code is gone (the server holds it open for 25 s). */
  linkWait: (code: string, secret: string, left?: AbortSignal) =>
    request<{ status: 'pending' } | ({ status: 'done' } & LoginResponse)>('GET', '/v1/link/' + encodeURIComponent(code) + '/wait?secret=' + encodeURIComponent(secret), undefined, false, false, left),
  linkQrUrl: (code: string, secret: string) => '/v1/link/' + encodeURIComponent(code) + '/qr.png?secret=' + encodeURIComponent(secret),
  // ---- signing a TV in from this device (the TV shows a code as a QR) ----
  /** network: where the device asking is, per the server (absent on older servers). */
  linkInfo: (code: string) => get<{ code: string; client: string; device: string; expiresIn: number; approved: boolean; network?: 'home' | 'tailscale' | 'internet' }>('/v1/link/' + encodeURIComponent(code)),
  linkApprove: (code: string) => post<void>('/v1/link/' + encodeURIComponent(code) + '/approve'),
  logout: () => post<void>('/v1/auth/logout'),
  /**
   * Asks the server for the cookie that lets the browser load pictures and songs on its
   * own (an <img> or an <audio> cannot send the Bearer header). It is not the token: it
   * opens those few addresses for reading and nothing else, so everything the app asks
   * for itself, and every change, still goes with the token.
   */
  cookie: () => post<void>('/v1/auth/cookie'),
  /** Who this login is now (its level can be changed by an admin while it is signed in). */
  me: () => get<Me>('/v1/auth/me'),

  // ---- profiles ----
  profiles: () => get<ProfilesResponse>('/v1/me/profiles'),
  createProfile: (name: string, avatarUrl?: string, avatarName?: string) => post<Profile>('/v1/me/profiles', { name, avatarUrl, avatarName }),
  profileAvatarUrl: (id: string, widthPx: number, key = '') => `/v1/me/profiles/${id}/avatar?w=${serverWidth(Math.round(widthPx))}&v=${encodeURIComponent(key)}`,
  /** `avatarUrl` "-" clears the picture; undefined leaves it alone. */
  updateProfile: (id: string, body: { name?: string; avatarUrl?: string; avatarName?: string }) => patch<Profile>(`/v1/me/profiles/${id}`, body),
  deleteProfile: (id: string) => del<void>(`/v1/me/profiles/${id}`),
  avatarsSuggested: () => get<{ characters: AvatarCharacter[] }>('/v1/avatars/suggested'),
  avatarsSearch: (query: string) => get<{ characters: AvatarCharacter[] }>('/v1/avatars/search?q=' + encodeURIComponent(query)),

  // ---- account ----
  /** Signs the login out of every other device; 403 = wrong current password, 429 = throttled. */
  changePassword: (current: string, next: string) => post<void>('/v1/me/password', { current, new: next }),
  /** Every device signed in with this login, not only the ones connected now. */
  devices: () => get<{ devices: SignedInDevice[] }>('/v1/devices'),
  /** Admin: everything playing from the server right now, every login's. */
  activeSessions: () => get<ActiveSessions>('/v1/sessions/active'),
  /** Sign one of this login's other devices out. */
  signOutDevice: (id: string) => del<void>(`/v1/devices/${id}`),

  // ---- admin: users ----
  users: () => get<{ users: AccountUser[] }>('/v1/users'),
  createUser: (name: string, password: string, role: string) => post<AccountUser>('/v1/users', { name, password, role }),
  updateUser: (id: string, body: { name?: string; password?: string; role?: string; disabled?: boolean }) => patch<AccountUser>(`/v1/users/${id}`, body),
  deleteUser: (id: string) => del<void>(`/v1/users/${id}`),

  // ---- admin: requests ----
  requests: () => get<{ requests: MediaRequest[]; waiting: number }>('/v1/requests'),
  approveRequest: (id: string) => post<void>(`/v1/discover/requests/${id}/approve`),
  declineRequest: (id: string, reason?: string) => post<void>(`/v1/discover/requests/${id}/decline`, { reason }),
  retryRequests: () => post<void>('/v1/discover/requests/retry'),

  // ---- admin: library ----
  libraryManage: () => get<ManageStatus>('/v1/library/manage'),
  libraryScan: (mode: 'files' | 'missing' | 'replace') => post<void>('/v1/library/scan', { mode }),
  libraryRefresh: (body: { ids?: string[]; all?: boolean; metadata: boolean; images: boolean; trickplay: boolean; segments: boolean }) => post<void>('/v1/library/refresh', body),
  folders: () => get<{ libraries: LibraryFolder[] }>('/v1/library/folders'),
  addFolder: (body: { path: string; name: string; kind: string; anime: boolean }) => post<LibraryFolder>('/v1/library/folders', body),
  updateFolder: (id: string, body: { name?: string; kind?: string; anime?: boolean }) => patch<LibraryFolder>(`/v1/library/folders/${id}`, body),
  deleteFolder: (id: string) => del<void>(`/v1/library/folders/${id}`),
  acceptEmptyFolder: (id: string) => post<void>(`/v1/library/folders/${id}/accept-empty`),
  browse: (path?: string) => get<BrowseResponse>('/v1/library/browse' + (path ? '?path=' + encodeURIComponent(path) : '')),
  identifySearch: (itemId: string, provider: 'tmdb' | 'anilist', query: string) => get<{ candidates: IdentifyCandidate[] }>(`/v1/items/${itemId}/identify?provider=${provider}&q=${encodeURIComponent(query)}`),
  identifyApply: (itemId: string, provider: 'tmdb' | 'anilist', id: string | number) => post<void>(`/v1/items/${itemId}/identify`, { provider, id: String(id) }),
  putMetadata: (itemId: string, body: { title?: string; year?: number | null; overview?: string; genres?: string[]; studio?: string; premiered?: string; locked?: boolean }) => put<void>(`/v1/items/${itemId}/metadata`, body),

  // ---- admin: integrations ----
  arrSettings: () => get<ArrSettings>('/v1/settings/arr'),
  saveArrSettings: (body: ArrSettings) => put<ArrSettings>('/v1/settings/arr', body),
  testArr: (kind: 'sonarr' | 'radarr', url: string, apiKey: string) => post<ArrTest>('/v1/settings/arr/test', { kind, url, apiKey }),
  fanart: () => get<{ apiKey: string; enabled: boolean }>('/v1/settings/fanart'),
  trakt: () => get<{ clientId: string; enabled: boolean }>('/v1/settings/trakt'),
  saveTrakt: (clientId: string) => put<{ clientId: string; enabled: boolean }>('/v1/settings/trakt', { clientId }),
  /** An episode's comments, read from Trakt by the server (docs/api/comments.md). */
  comments: (itemId: string, sort: CommentSort, page: number) =>
    get<CommentsPage>(`/v1/items/${encodeURIComponent(itemId)}/comments?sort=${sort}&page=${page}`),
  commentReplies: (id: number, page = 1) => get<CommentsPage>(`/v1/comments/${id}/replies?page=${page}`),
  saveFanart: (apiKey: string) => put<{ apiKey: string; enabled: boolean }>('/v1/settings/fanart', { apiKey }),
  addresses: () => get<AddressSettings>('/v1/settings/addresses'),
  saveAddresses: (addresses: string[]) => put<AddressSettings>('/v1/settings/addresses', { addresses }),
  tmdb: () => get<{ set: boolean; source?: string }>('/v1/settings/tmdb'),
  saveTmdb: (key: string) => put<{ set: boolean }>('/v1/settings/tmdb', { key }),
  transcoding: () => get<TranscodingSettings>('/v1/settings/transcoding'),
  database: () => get<DatabaseInfo>('/v1/system/database'),
  /** A look at the database's health, asked for by a person (deep: every index against its table too). */
  databaseCheck: (deep = false) => post<DatabaseExamination>('/v1/system/database/check' + (deep ? '?deep=1' : '')),
  saveTranscoding: (hwAccel: string) => put<TranscodingSettings>('/v1/settings/transcoding', { hwAccel }),
  apiKeys: () => get<{ keys: ApiKeyRow[] }>('/v1/auth/keys'),
  createApiKey: (name: string) => post<{ id: string; name: string; token: string }>('/v1/auth/keys', { name }),
  deleteApiKey: (id: string) => del<void>(`/v1/auth/keys/${id}`),
  webhookEvents: (limit = 30) => get<{ events: WebhookEvent[] }>(`/v1/webhooks/events?limit=${limit}`),

  // ---- library ----
  home: () => get<HomeResponse>('/v1/home'),
  items: (query: ItemsQuery) =>
    get<ItemsResponse>(
      '/v1/items' +
        q({ type: query.type, parent: query.parent, recursive: query.recursive, sort: query.sort, desc: query.desc, limit: query.limit, offset: query.offset, include: query.includeSources ? 'sources' : undefined, favorites: query.favorites }),
    ),
  /**
   * Every item a query matches, page after page: /v1/items sends 100 by default and at
   * most 2000 a request, so a long show's episodes (SpongeBob's 700) came back cut off
   * and "next episode" was picked from the first page only. For whole lists (a show's or
   * a season's episodes), not for rows that want the first few.
   */
  allItems: async (query: Omit<ItemsQuery, 'limit' | 'offset'>): Promise<ItemsResponse> =>
    // The server sends up to 20000 in one request (5000 with sources): one query, one
    // consistent view; pages only past that.
    collectPages((limit, offset) => api.items({ ...query, limit, offset })),
  /** Shows, films and episodes by words as people type them; null from a server that has no such search. */
  search: (query: string): Promise<SearchResponse | null> =>
    get<SearchResponse>('/v1/search?q=' + encodeURIComponent(query)).catch((e: unknown) => {
      if (e instanceof ApiError && e.status === 404) return null
      throw e
    }),
  /** The episode a show's Play means for this profile (a film: itself), worked out by the server. */
  next: (id: string) => get<{ item: Item | null }>(`/v1/items/${id}/next`).then((r) => r.item),
  /** A title (show, film, episode); one the library no longer has says so in words ("item not found" was a page's error: WG-15). */
  item: (id: string) => get<Item>(`/v1/items/${id}`).catch(titleGone),
  /** Everything a film's or a series' page shows; `episodes`: the season on screen, when it is read again. */
  titlePage: (id: string, audio: string, episodes?: string) => get<TitlePageAnswer>(`/v1/items/${id}/page?audio=${encodeURIComponent(audio)}${episodes ? `&episodes=${encodeURIComponent(episodes)}` : ''}`).catch(titleGone),
  /** The part of it that asks TMDB and AniList, and waits for them. */
  itemDetails: (id: string, audio: string) => get<ItemDetails>(`/v1/items/${id}/details?audio=${encodeURIComponent(audio)}`),
  source: (id: string) => get<MediaSource>(`/v1/sources/${id}`),
  related: (id: string) => get<RelatedResponse>(`/v1/items/${id}/related`),
  sections: (id: string) => get<{ sections: Section[] }>(`/v1/items/${id}/sections`).then((r) => r.sections),
  /** A film's or show's trailers, featurettes and other extras (each plays like any item). */
  extras: (id: string) => get<{ items: Item[] }>(`/v1/items/${id}/extras`),
  similar: (id: string) => get<{ items: DiscoverItem[] }>(`/v1/items/${id}/similar`),
  /** The Watchlist: the profile's favourites, newest first (the same query as the phone). */
  favorites: (limit = 200) => get<ItemsResponse>(`/v1/items?type=series,movie&recursive=1&favorites=1&sort=date_created&desc=1&limit=${limit}`),
  history: (limit = 100) => get<ItemsResponse>(`/v1/me/history?limit=${limit}`),

  // ---- watch state ----
  /** subtitleIndex: a track, SUBTITLES_OFF (-1) for off, or undefined to leave the saved choice alone. */
  // ageMs: how long ago (this tab's clock) the position was reached, so a report from a tab
  // left paused cannot undo an episode finished on another device since.
  // sourceId: the version playing; its own length decides "watched".
  // durationMs: its length, by which the server finds the version if sourceId is gone.
  // sourceSize: how large it is: with sourceId, which file the track numbers are of (one
  // replaced on the server while it plays goes on playing here).
  // state: what the player is doing, for the admin's "Now playing" ('stopped' = it closed).
  // profile: whose place it is, when it may be sent after another profile was chosen.
  progress: (itemId: string, positionMs: number, audioIndex?: number, subtitleIndex?: number, ageMs?: number, sourceId?: string, durationMs?: number, state?: 'playing' | 'paused' | 'stopped', sourceSize?: number, profile?: string) =>
    request<void>('POST', '/v1/me/progress', { itemId, positionMs, audioIndex, subtitleIndex, ageMs, sourceId, sourceSize, durationMs, state }, true, true, undefined, profile),
  /** What the player is doing, when there is no new position to save with it. */
  playState: (itemId: string, state: 'playing' | 'paused' | 'stopped') => request<void>('POST', '/v1/me/playing', { itemId, state }, true, true),
  setPlayed: (itemId: string, on: boolean) => (on ? post<{ userData: UserData }>(`/v1/me/played/${itemId}`) : del<{ userData: UserData }>(`/v1/me/played/${itemId}`)),
  setFavorite: (itemId: string, on: boolean) => (on ? post<{ userData: UserData }>(`/v1/me/favorite/${itemId}`) : del<{ userData: UserData }>(`/v1/me/favorite/${itemId}`)),
  /** "Remove from Continue Watching": the episode's show (or the film) stays off it until something of it is played again. */
  removeFromContinue: (itemId: string) => del<void>(`/v1/me/continue/${itemId}`),

  // ---- media ----
  mediaToken: (sourceId: string) => get<MediaTokenResponse>(`/v1/sources/${sourceId}/token`),
  /**
   * The file itself. [playerView]: as a player reads it in one pass (`attachments=apart`: a
   * Matroska file's fonts a gap the browser steps over, and the Tags after its clusters
   * not pointed at). Played as it is, the browser read every font at every open (megabytes
   * ahead of the first frame; the page fetches them itself for its subtitle renderer, see
   * sourceFonts) and went to the end of the file and back. Never for a download.
   */
  streamUrl: (sourceId: string, mediaToken: string, playerView = false) => `/v1/stream/${sourceId}?mt=${mediaToken}${playerView ? '&attachments=apart' : ''}`,
  /**
   * The source re-encoded to H.264 at a height and bitrate with one browser-safe audio
   * track, timestamps from zero at startSec (web=1). [to]: see player/quality.ts; light: for
   * a slow line, made by the server's processor. [mp4]: as fragmented MP4 rather than
   * Matroska (see prefersMp4 in player/stream.ts).
   */
  transcodeUrl: (sourceId: string, to: { height: number; kbps: number; light: boolean }, audioIndex: number | null, startSec: number, mediaToken: string, mp4 = false) =>
    `/v1/sources/${sourceId}/transcode?height=${to.height}&bitrate=${to.kbps}&start=${startSec.toFixed(3)}&web=1${to.light ? '&light=1' : ''}${audioIndex != null ? `&audio=${audioIndex}` : ''}${mp4 ? '&container=mp4' : ''}&mt=${mediaToken}`,
  /**
   * The video copied with one audio track (by stream index), from startSec. Its zero is
   * the keyframe the seek lands on, up to a GOP before startSec: remuxStart says where.
   * [mp4]: as fragmented MP4 rather than Matroska.
   */
  remuxUrl: (sourceId: string, audioIndex: number | null, startSec: number, mediaToken: string, mp4 = false) =>
    `/v1/sources/${sourceId}/remux?start=${startSec.toFixed(3)}${audioIndex != null ? `&audio=${audioIndex}` : ''}${mp4 ? '&container=mp4' : ''}&mt=${mediaToken}`,
  /** Where in the file a remux from startSec begins (its zero), in seconds. */
  remuxStart: async (sourceId: string, startSec: number) =>
    (await get<{ startSec: number }>(`/v1/sources/${sourceId}/remux/start?start=${startSec.toFixed(3)}`)).startSec,
  /** Seek-preview sheets: the manifest, or null while the server is still generating them. */
  async trickplay(sourceId: string): Promise<TrickplayManifest | null> {
    const res = await signedFetch(`/v1/sources/${sourceId}/trickplay`)
    if (res.status !== 200) return null
    return (await res.json()) as TrickplayManifest
  },
  trickplaySheetUrl: (sourceId: string, sheet: number) => `/v1/sources/${sourceId}/trickplay/${sheet}`,
  /** Subtitle and font bytes are fetched with the device token (fetch, not a URL the browser follows). */
  async subtitleText(sourceId: string, index: number): Promise<string> {
    const res = await signedFetch(`/v1/sources/${sourceId}/subtitles/${index}`)
    if (!res.ok) throw errorOfAnswer(res.status, res.headers, await res.json().catch(() => null))
    return res.text()
  },
  async attachmentBytes(sourceId: string, index: number): Promise<Uint8Array> {
    const res = await signedFetch(`/v1/sources/${sourceId}/attachments/${index}`)
    if (!res.ok) throw errorOfAnswer(res.status, res.headers, await res.json().catch(() => null))
    return new Uint8Array(await res.arrayBuffer())
  },
  /**
   * A file's fonts, named by their content: the attachments that really are fonts, each with
   * the SHA-256 of its bytes, so a font is fetched once for every file that carries it (the
   * episodes of a season carry the same ones). Each is fetched with attachmentBytes.
   */
  sourceFonts: async (sourceId: string) => (await get<{ fonts: SourceFont[] | null }>(`/v1/sources/${sourceId}/fonts`)).fonts ?? [],
  /**
   * The server's font for letters the renderer's own font lacks, by script (Chinese,
   * Japanese and Korean; Arabic; Thai), with its family name; null when it has none. The
   * first is asked for as it always was, with no script named. A server that knows only
   * that one answers every script with it.
   */
  async subtitleFallbackFont(script: FallbackScript = 'cjk'): Promise<{ family: string; bytes: Uint8Array } | null> {
    const res = await signedFetch(`/v1/subtitles/fallback-font${script === 'cjk' ? '' : `?script=${script}`}`)
    if (res.status === 404) return null
    if (!res.ok) throw new ApiError(res.status, `fallback font: ${res.status}`)
    const family = res.headers.get('X-Roxy-Font-Family') ?? ''
    if (!family) return null
    return { family, bytes: new Uint8Array(await res.arrayBuffer()) }
  },
  /**
   * The fonts the server stands in for families a styled subtitle names and its file does
   * not carry (Times New Roman: Liberation Serif), each with the families it is for and
   * the faces it has; generic: the one for any other family.
   */
  subtitleStandIns: () => get<StandInTable>('/v1/subtitles/stand-ins'),
  /** One face of a stand-in font. */
  async subtitleStandInFont(family: string, face: StandInFace): Promise<Uint8Array> {
    const res = await signedFetch(`/v1/subtitles/stand-in-font?family=${encodeURIComponent(family)}&face=${face}`)
    if (!res.ok) throw new ApiError(res.status, `stand-in font ${family} ${face}: ${res.status}`)
    return new Uint8Array(await res.arrayBuffer())
  },

  // ---- legal ----
  legal: (doc: 'terms' | 'privacy') => get<LegalDoc>(`/v1/legal/${doc}`, false),
  legalStatus: () => get<{ version: string; accepted: boolean; acceptedVersion?: string }>('/v1/legal/status'),

  // ---- discover ----
  discover: () => get<DiscoverResponse>('/v1/discover'),
  discoverSearch: (query: string) => get<{ items: DiscoverItem[] }>('/v1/discover/search?q=' + encodeURIComponent(query)),
  discoverDetail: (type: string, tmdbId: number | string) => get<DiscoverDetail>(`/v1/discover/${type}/${tmdbId}`),
  /** Cast, studio, dates, keywords and links for a Discover title. */
  /** `audio`: the viewer's audio language; the server picks which cast to show first by it. */
  discoverMoreDetails: (type: string, tmdbId: number | string, audio?: string) =>
    get<ItemDetails>(`/v1/discover/${type}/${tmdbId}/details${audio ? `?audio=${encodeURIComponent(audio)}` : ''}`),
  discoverEpisodes: (tmdbId: number | string, season: number) => get<{ episodes: DiscoverEpisode[] }>(`/v1/discover/tv/${tmdbId}/season/${season}`),
  /** "Your requests": the signed-in user's requests as Discover titles, with download status. */
  discoverRequests: () => get<{ items: DiscoverItem[] }>('/v1/discover/requests'),
  /** Request a title; `seasons` narrows a series (empty = everything the library lacks), `episodes` are specials ("S0E5"). */
  /** `films`: TMDB ids of the series' films the server put on the main button (withRequest). */
  discoverRequest: (type: string, tmdbId: number, seasons?: number[], episodes?: string[], films?: number[]) =>
    post<RequestRow>('/v1/discover/request', { type, tmdbId, seasons: seasons ?? [], episodes: episodes ?? [], films: films ?? [] }),
  /** The films of an anime series, placed in its season list by the server. */
  discoverFilms: (tmdbId: number | string) => get<DiscoverFilms>(`/v1/discover/tv/${tmdbId}/films`),
  deleteRequest: (id: string) => del<void>(`/v1/discover/requests/${id}`),
  /**
   * Ask Sonarr / Radarr to look again for what the request still lacks: everything, or just
   * these "S1E3" episodes and / or seasons. 409 with a message when nothing can be searched.
   */
  searchAgain: (id: string, which: string[] | { episodes?: string[]; seasons?: number[] } = []) => {
    const w = Array.isArray(which) ? { episodes: which } : which
    return post<void>(`/v1/discover/requests/${id}/search`, { episodes: w.episodes ?? [], seasons: w.seasons ?? [] })
  },
  /** Admin: blocklist the failed / stalled download and let the arr app pick another release. */
  tryAnotherRelease: (id: string, episodes: string[] = []) => post<void>(`/v1/discover/requests/${id}/replace`, { episodes }),

  // ---- images ----
  /** Absolute-enough image URL (same origin) for an item's art, or null when the server has none. */
  imageUrl(item: Item, type: string, widthPx?: number): string | null {
    const rel = item.images?.[type]
    if (!rel) return null
    if (!widthPx || widthPx <= 0) return rel
    // A title of Discover's carries TMDB's addresses: TMDB's size for the width, not ?w=.
    if (rel.startsWith('https://image.tmdb.org/')) return tmdbSized(rel, widthPx)
    return rel + (rel.includes('?') ? '&w=' : '?w=') + serverWidth(Math.round(widthPx))
  },
}

/** Pixel width for the server's `?w=` resizing (imageWidths.ts). */
export { px } from './imageWidths'
