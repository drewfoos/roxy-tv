package tv.roxy.tv.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import timber.log.Timber
import tv.roxy.tv.data.Compat
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.ServerAddress
import tv.roxy.tv.data.Session
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A call not sent because the server is known to be away (see [RoxyApi.awayGate]). Reads as any failed connection. */
class ServerAwayException : IOException("Can't reach Roxy")

/**
 * An HTTP error from Roxy Server. `code == 404` on a contract endpoint means "server not
 * updated yet". Its message is a sentence for people (the server's own `error`, or plain
 * words when the answer was not Roxy's), never the request's line or its body; what a
 * person is shown goes through [errorWords] (docs/api/errors.md).
 */
class ApiException(
    val code: Int,
    message: String,
    /** The server's own name for the refusal ("setup_code"), when it gave one (its body's `code`, or X-Roxy-Code). */
    val errorCode: String? = null,
    /** The reference the server's log has the real cause under (its body's `ref`, or X-Roxy-Ref). */
    val ref: String? = null,
    /** Why this device was signed out, on a 401 (`removed`, `password`, `idle`, …). */
    val reason: String? = null,
    /** Retry-After, in seconds, when the answer had one. */
    val retryAfterSec: Int? = null,
    /** The other service that let the server down (`sonarr`, `tmdb`, …), on an `upstream_*` refusal. */
    val upstream: String? = null,
    /** That service's own words, given to an admin only. */
    val detail: String? = null,
    /** Roxy answered (its JSON); false for a page of a proxy or another server in front of it. */
    val roxy: Boolean = true,
) : IOException(message) {
    val isUnauthorized: Boolean get() = code == 401
    val isNotFound: Boolean get() = code == 404
}

/**
 * Client for Roxy Server's native API (docs/api/native.md). Suspend functions, lenient JSON:
 * the app reads only the fields it needs and ignores the rest. Server URL and token come
 * from [Prefs.session]; [http] adds `Authorization: Bearer` to every request (Coil shares it
 * for images).
 */
class RoxyApi(private val prefs: Prefs) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // For the pictures (Coil's, which are enqueued): a page of posters is fetched a
        // handful at a time. The app's own calls are not held by it: each runs at once, on
        // its coroutine's thread (execute()), so what is asked for ahead of a page has a
        // limit of its own (ui/PagesAhead.kt). The server also limits calls per client.
        .dispatcher(Dispatcher().apply { maxRequests = 12; maxRequestsPerHost = 6 })
        .addInterceptor(Interceptor { chain ->
            val asked = chain.request()
            // The probe asks one address whether Roxy is there: no login goes with it, and
            // what it finds is its caller's to judge.
            if (asked.tag(Probe::class.java) != null) return@Interceptor chain.proceed(asked)
            // Only Roxy Server gets the token and profile; images from TMDB (Discover) go bare.
            if (!ways(prefs.session.value).knows(asked.url)) return@Interceptor chain.proceed(asked)
            // The server is known to be away: say so now. On a network that swallows the
            // packets (away from home, no VPN) every page otherwise sat on its spinner for
            // the whole connect timeout before saying "Can't reach Roxy".
            if (awayGate?.invoke() == true) throw ServerAwayException()
            // That look may have moved the app to another of the server's addresses (home
            // Wi-Fi left, Tailscale on): a request written for the old one goes to the new.
            val s = prefs.session.value
            val req = ways(s).aimed(asked) ?: return@Interceptor chain.proceed(asked)
            val b = req.newBuilder()
            if (s.token != null && req.header("Authorization") == null) b.header("Authorization", "Bearer ${s.token}")
            // Watch state, favourites and Home are per profile (docs/api/native.md "Profiles").
            // A request that names its profile keeps it: a queued report belongs to the profile
            // that made it, whichever is active by the time it is sent.
            if (req.header(PROFILE_HEADER) == null) s.profileId?.let { b.header(PROFILE_HEADER, it) }
            // Which app this is, in the server's terms: one it no longer works with is told
            // so (426) instead of being served answers it would misread.
            b.header(Compat.HEADER, Compat.CLIENT_LEVEL.toString())
            val sent = b.build()
            // An answer from Roxy means the server is there; a failed connection (not one we
            // cancelled) tells ServerStatus to check, which drives the "Can't reach Roxy"
            // banner. So does a proxy's "bad gateway" page: something answered, but not Roxy.
            val resp = try { chain.proceed(sent) } catch (e: IOException) {
                if (!chain.call().isCanceled()) onReachability?.invoke(false)
                throw e
            }
            onReachability?.invoke(answeredByRoxy(resp.code, resp.header("Content-Type")))
            // The profile this request named is not the login's any more (deleted on another
            // device): the server refuses it instead of quietly using another profile. If it is
            // the active one, back to "Who's watching?".
            profileRefused(resp.code, resp.header(PROFILE_GONE_HEADER), sent.header(PROFILE_HEADER))?.let { prefs.forgetProfile(it) }
            // The server ended this device's sign-in (signed out from another device, the
            // password changed, six months unused): every page and the players hear it at once,
            // with the server's reason, instead of a dead end each (error audit PV-11, TV-2, PM-2).
            // Only a request that carried this sign-in's token, answered by Roxy's JSON (a HEAD
            // has no reason to give: the next GET says it).
            if (resp.code == 401 && s.token != null && sent.header("Authorization") == "Bearer ${s.token}") {
                val said = runCatching { resp.peekBody(4096).string() }.getOrDefault("")
                if (serverCode(said) == "unauthorized") onSignedOut?.invoke(s.token, serverField(said, "reason"))
            }
            // The server no longer serves this version of the app: the "Update needed" page.
            if (resp.code == Compat.REFUSED && Compat.refused(resp.code, runCatching { resp.peekBody(4096).string() }.getOrDefault(""))) onCompat?.invoke(Compat.Verdict.AppTooOld)
            // The answer can still die on its way (a long list over a link that drops): that
            // is a failed call too, though its first bytes said the server was there.
            resp.newBuilder().body(watched(resp.body) { if (!chain.call().isCanceled()) onReachability?.invoke(false) }).build()
        })
        .build()

    /** Told whether each call to the server got an answer (set by ServerStatus; any thread). */
    @Volatile var onReachability: ((Boolean) -> Unit)? = null

    /**
     * Told whether this app and the server can work together, each time the server says:
     * every look for it ([reachableNow]) and a refusal of this app's version (set by
     * ServerStatus; any thread).
     */
    @Volatile var onCompat: ((Compat.Verdict) -> Unit)? = null

    /**
     * Told that the server refused this sign-in ([token]) as signed out, with its `reason`
     * when it gave one (set by RoxyApp: the session goes, and the sign-in page says why;
     * any thread).
     */
    @Volatile var onSignedOut: ((token: String, reason: String?) -> Unit)? = null

    /** Asked before each call to the server: true = it is away, fail the call at once (set by ServerStatus; any thread, may block for one probe). */
    @Volatile var awayGate: (() -> Boolean)? = null

    /** Marks the reachability probe's own request, which the gate lets through. */
    private object Probe

    /** The session's addresses as URLs, worked out once per session value. */
    @Volatile private var waysOf: Pair<Session, Ways>? = null
    private fun ways(s: Session): Ways {
        waysOf?.let { if (it.first === s) return it.second }
        return Ways(s.serverUrl, s.knownAddresses).also { waysOf = s to it }
    }

    val baseUrl: String get() = prefs.session.value.serverUrl.trimEnd('/')

    /** The music half of the API (docs/api/music.md). */
    val music = MusicApi(this)

    /** The manga half of the API (docs/api/manga.md). */
    val manga = MangaApi(this)

    /** The listening half of the API: podcasts and audiobooks (docs/api/listen.md). */
    val listen = ListenApi(this)

    /**
     * What an image at [url] is kept under on disk: the server's id and the image's path,
     * not the address it was asked at. Null for anything that is not this server's (or
     * while its id is unknown): that keeps the address as its key.
     */
    fun imageCacheKey(url: String): String? {
        val s = prefs.session.value
        val u = url.toHttpUrlOrNull() ?: return null
        if (s.serverId.isEmpty() || !ways(s).knows(u)) return null
        return serverImageKey(u, s.serverId)
    }
    private val token: String? get() = prefs.session.value.token

    // ---- auth ----

    /** Logs in against [serverUrl] (not the stored one) so the login screen can try a new server. Does not persist anything. */
    suspend fun login(serverUrl: String, username: String, password: String, device: String, deviceId: String, version: String): LoginResponse =
        withContext(Dispatchers.IO) {
            val body = LoginRequest(username, password, client = "Roxy TV", device = device, deviceId = deviceId, version = version)
            val req = Request.Builder()
                .url(serverUrl.trimEnd('/') + "/v1/auth/login")
                .post(json.encodeToString(LoginRequest.serializer(), body).toRequestBody(JSON_TYPE))
                .build()
            execute<LoginResponse>(req)
        }

    suspend fun me(): MeResponse = get("/v1/auth/me")

    // ---- comments (read from Trakt by the server: docs/api/comments.md) ----

    /** A page of an episode's top-level comments. [sort]: likes, newest, oldest or replies. */
    suspend fun comments(itemId: String, sort: String = "likes", page: Int = 1): CommentsPage =
        get("/v1/items/$itemId/comments?sort=${CommentsPage.sortOrDefault(sort)}&page=${page.coerceAtLeast(1)}")

    /** The replies to one comment, oldest first. */
    suspend fun commentReplies(commentId: Long, page: Int = 1): CommentsPage = get("/v1/comments/$commentId/replies?page=${page.coerceAtLeast(1)}")

    // ---- first-time setup (before anyone is signed in) ----

    /** The public identity of the server at [serverUrl] (its id, name; product "roxy"). For pinning a server once signed in. */
    suspend fun serverInfoAt(serverUrl: String): ServerIdentity = withContext(Dispatchers.IO) {
        execute<ServerIdentity>(Request.Builder().url(serverUrl.trimEnd('/') + "/v1/system/info").get().build())
    }

    /** Whether the server at [serverUrl] still needs setting up, and whether this device may. */
    suspend fun setupStatus(serverUrl: String): SetupStatus = withContext(Dispatchers.IO) {
        execute<SetupStatus>(Request.Builder().url(serverUrl.trimEnd('/') + "/v1/setup").get().build())
    }

    /** Creates the server's admin and signs in as them. [code]: the server's setup code, when it asks for one ([SetupStatus.code]). */
    suspend fun setupAdmin(serverUrl: String, name: String, password: String, device: String, deviceId: String, version: String, code: String = ""): LoginResponse =
        withContext(Dispatchers.IO) {
            val body = SetupAdmin(name, password, device, deviceId, version, code)
            execute<LoginResponse>(
                Request.Builder().url(serverUrl.trimEnd('/') + "/v1/setup/admin")
                    .post(json.encodeToString(SetupAdmin.serializer(), body).toRequestBody(JSON_TYPE)).build(),
            )
        }

    suspend fun tmdbSettings(): TmdbSettings = get("/v1/settings/tmdb")
    suspend fun saveTmdbKey(key: String): TmdbSettings = putJson("/v1/settings/tmdb", json.encodeToString(TmdbKey.serializer(), TmdbKey(key)))

    suspend fun logout() { postNoBody("/v1/auth/logout", "") }

    // ---- users (admin) ----
    suspend fun users(): List<ServerUser> = get<UsersResponse>("/v1/users").users
    suspend fun createUser(name: String, password: String, role: String): ServerUser =
        postJson("/v1/users", json.encodeToString(UserEdit.serializer(), UserEdit(name = name, password = password, role = role)))
    suspend fun updateUser(id: String, role: String? = null, password: String? = null, disabled: Boolean? = null): ServerUser =
        patchJson("/v1/users/$id", json.encodeToString(UserEdit.serializer(), UserEdit(role = role, password = password, disabled = disabled)))
    suspend fun deleteUser(id: String) = delete("/v1/users/$id")
    suspend fun adminRequests(): List<AdminRequest> = get<AdminRequestsResponse>("/v1/requests").requests
    suspend fun waitingRequests(): Int = get<AdminRequestsResponse>("/v1/requests").waiting
    suspend fun approveRequest(id: String) = postNoBody("/v1/discover/requests/$id/approve", "")
    suspend fun declineRequest(id: String, reason: String = "") =
        postNoBody("/v1/discover/requests/$id/decline", json.encodeToString(DeclineBody.serializer(), DeclineBody(reason)))

    /** Change this account's password; other devices are signed out. 403 = wrong current password. */
    suspend fun changePassword(current: String, new: String) =
        postNoBody("/v1/me/password", json.encodeToString(PasswordChange.serializer(), PasswordChange(current, new)))

    // ---- library ----

    suspend fun home(): HomeResponse = get("/v1/home")

    suspend fun items(
        type: String,
        parent: String? = null,
        recursive: Boolean = false,
        sort: String? = null,
        desc: Boolean = false,
        limit: Int? = null,
        includeSources: Boolean = false,
        favorites: Boolean = false,
        offset: Int? = null,
    ): ItemsResponse {
        val q = buildList {
            add("type=$type")
            parent?.let { add("parent=$it") }
            if (recursive) add("recursive=1")
            sort?.let { add("sort=$it") }
            if (desc) add("desc=1")
            limit?.let { add("limit=$it") }
            offset?.takeIf { it > 0 }?.let { add("offset=$it") }
            if (includeSources) add("include=sources")
            if (favorites) add("favorites=1")
        }.joinToString("&")
        return get("/v1/items?$q")
    }

    /**
     * Every item a query matches, page after page: /v1/items sends 100 by default and at
     * most 2000 a request, so a long show's episodes came back cut off (and the next
     * episode was picked from the first page only). For whole lists: a show's or a
     * season's episodes.
     */
    suspend fun allItems(type: String, parent: String? = null, recursive: Boolean = false, sort: String? = null, includeSources: Boolean = false): ItemsResponse {
        // One request up to the server's cap: one consistent query; pages only past it.
        return collectPages(ITEMS_PAGE) { offset -> items(type = type, parent = parent, recursive = recursive, sort = sort, limit = ITEMS_PAGE, includeSources = includeSources, offset = offset) }
    }

    suspend fun item(id: String): Item = get("/v1/items/$id")

    /**
     * What the library has for the words of a search, best first: by name, other names, the
     * people in it, episodes, and with a word spelled wrong. Null from a server from before
     * its search (404): the titles the app has are looked through then.
     */
    suspend fun search(words: String): SearchFound? = try {
        get<SearchFound>("/v1/search?q=" + words.urlEncoded())
    } catch (e: ApiException) {
        if (e.isNotFound) null else throw e
    }

    /** The caller's favourites (the Watchlist): series and movies, newest first. */
    suspend fun favorites(limit: Int = 200): ItemsResponse =
        items(type = "series,movie", recursive = true, sort = "date_created", desc = true, limit = limit, favorites = true)

    suspend fun setFavorite(itemId: String, on: Boolean) {
        if (on) postNoBody("/v1/me/favorite/$itemId", "") else delete("/v1/me/favorite/$itemId")
    }

    /** "Remove from Continue Watching": the episode's show (or the film) stays off it until something of it is played again. */
    suspend fun removeFromContinue(itemId: String) = delete("/v1/me/continue/$itemId")

    /**
     * [at]: when an offline watched mark was made (Unix ms), so the server can drop it if the item was played since.
     * [profileId]: the profile the mark is for, when not the active one's request (a queued mark).
     */
    suspend fun setPlayed(itemId: String, on: Boolean, at: Long? = null, ageMs: Long? = null, profileId: String? = null) {
        val q = listOfNotNull(at?.let { "at=$it" }, ageMs?.let { "age=$it" }).joinToString("&")
        if (on) postNoBody("/v1/me/played/$itemId" + (if (q.isEmpty()) "" else "?$q"), "", profileId) else delete("/v1/me/played/$itemId")
    }

    // ---- profiles ----

    suspend fun profiles(): ProfilesResponse = get("/v1/me/profiles")

    suspend fun createProfile(name: String, avatarUrl: String?, avatarName: String?): Profile =
        postJson("/v1/me/profiles", json.encodeToString(ProfileRequest.serializer(), ProfileRequest(name, avatarUrl, avatarName)))

    /** [avatarUrl] null keeps the picture, "-" clears it. */
    suspend fun updateProfile(id: String, name: String?, avatarUrl: String?, avatarName: String?): Profile =
        patchJson("/v1/me/profiles/$id", json.encodeToString(ProfileRequest.serializer(), ProfileRequest(name, avatarUrl, avatarName)))

    suspend fun deleteProfile(id: String) = delete("/v1/me/profiles/$id")

    suspend fun avatarSearch(q: String): List<Character> = get<CharactersResponse>("/v1/avatars/search?q=" + java.net.URLEncoder.encode(q, "UTF-8")).characters

    suspend fun avatarSuggested(): List<Character> = get<CharactersResponse>("/v1/avatars/suggested").characters

    /** The cached avatar; [key] (the server's avatarKey) busts Coil's cache after a change. */
    fun profileAvatarUrl(id: String, widthPx: Int, key: String = ""): String = "$baseUrl/v1/me/profiles/$id/avatar?w=$widthPx&v=$key"

    /**
     * Is the server reachable right now? A fast probe (3 s) of the unauthenticated system
     * endpoint, for the "you're not on the home network" state. Never throws.
     */
    suspend fun reachable(): Boolean = withContext(Dispatchers.IO) { reachableNow() }

    /**
     * [reachable] for a thread that may block (the gate, on the HTTP client's threads).
     *
     * A server can have more than one address (home network, Tailscale; see
     * [Session.knownAddresses]). All are asked at once and the app moves to the best one
     * that answers as this server: at home that is the home address even with Tailscale on,
     * away from home the Tailscale one, with nothing to change by hand. The first answer
     * waits [BETTER_WAIT_MS] for a better address still to answer, no longer.
     *
     * When the address in use answers, that is the answer, at once: the call that asked
     * does not wait for a better address (on Tailscale that was 0.7 s on the first call
     * after every quiet minute, for a home address that was never going to answer). The
     * better addresses still out are heard in the background, and the app moves to one
     * that answers, so coming home is still noticed by the same look.
     */
    fun reachableNow(): Boolean {
        val s = prefs.session.value
        val current = s.serverUrl.trim().trimEnd('/')
        val urls = s.knownAddresses
        if (urls.isEmpty()) return false
        val answers = LinkedBlockingQueue<Pair<Int, Boolean>>()
        val calls = urls.mapIndexed { i, url ->
            val call = runCatching { probe.newCall(Request.Builder().url("$url/v1/system/info").get().tag(Probe::class.java, Probe).build()) }.getOrNull()
            if (call == null) answers.put(i to false)
            call?.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { answers.put(i to false) }
                override fun onResponse(call: Call, response: Response) {
                    val ok = runCatching {
                        response.use {
                            val body = it.peekBody(64 * 1024).string()
                            val ours = it.isSuccessful && isThisServer(body, s.serverId, other = url != current)
                            // The same answer says which apps the server works with.
                            if (ours) Compat.verdictOf(body)?.let { v -> onCompat?.invoke(v) }
                            if (ours) serverApiLevel = apiLevelOf(body)
                            ours
                        }
                    }.getOrDefault(false)
                    answers.put(i to ok)
                }
            })
            call
        }
        val said = arrayOfNulls<Boolean>(urls.size)
        val started = System.nanoTime() / 1_000_000
        val best = firstBest(urls.size, BETTER_WAIT_MS, PROBE_MS + 500, inUse = urls.indexOf(current), said = said) { ms -> answers.poll(ms, TimeUnit.MILLISECONDS) }
        fun move(i: Int) {
            if (urls[i] == prefs.session.value.serverUrl.trim().trimEnd('/')) return
            Timber.i("server address: now %s", if (ServerAddress.rank(urls[i]) == 1) "Tailscale" else "home network")
            prefs.useAddress(urls[i])
        }
        if (best >= 0 && urls[best] == current && (0 until best).any { said[it] == null }) {
            val left = PROBE_MS + 500 - (System.nanoTime() / 1_000_000 - started)
            kotlin.concurrent.thread(isDaemon = true, name = "roxy-address") {
                runCatching { betterLater(best, said, left, onBetter = ::move) { ms -> answers.poll(ms, TimeUnit.MILLISECONDS) } }
                calls.forEach { it?.cancel() }
            }
            return true
        }
        calls.forEach { it?.cancel() }
        if (best < 0) return false
        move(best)
        return true
    }

    /**
     * The API level the server last said (`/v1/system/info`'s `api.level`; 0 for a server that
     * says none, null until it has answered). The player goes by it (MpvPlayer.tokenGoesIntoTheUrl).
     */
    @Volatile var serverApiLevel: Int? = null
        private set

    @Serializable private data class ApiLevelInfo(val api: Compat.Levels? = null)

    private fun apiLevelOf(body: String): Int? = runCatching { json.decodeFromString(ApiLevelInfo.serializer(), body).api?.level ?: 0 }.getOrNull()

    // Its own dispatcher: with the server away the shared one can be full of calls waiting
    // out their connect timeout, and the look that would end the wait must not queue behind them.
    internal val probe: OkHttpClient by lazy {
        http.newBuilder().dispatcher(Dispatcher()).connectTimeout(PROBE_MS, TimeUnit.MILLISECONDS).readTimeout(PROBE_MS, TimeUnit.MILLISECONDS).build()
    }

    /**
     * Seek-preview thumbnails for a source: the manifest, or null while the server is still
     * generating them (202) or has none (404). Sheets come from [trickplaySheetUrl].
     */
    suspend fun trickplay(sourceId: String): TrickplayManifest? = withContext(Dispatchers.IO) {
        http.newCall(request("/v1/sources/$sourceId/trickplay").get().build()).execute().use { resp ->
            if (resp.code != 200) return@withContext null
            json.decodeFromString<TrickplayManifest>(resp.body.string())
        }
    }

    fun trickplaySheetUrl(sourceId: String, sheet: Int): String = "$baseUrl/v1/sources/$sourceId/trickplay/$sheet"

    /**
     * The fonts a file carries, by their content: a player opening the file with its fonts
     * apart (streamUrl + attachments=apart) is handed them as a folder (player/Fonts.kt).
     * A server from before 2026-12-17 answers 404.
     */
    suspend fun fonts(sourceId: String): List<FontFile> = get<FontsResponse>("/v1/sources/$sourceId/fonts").fonts

    /** A video's start, as this device timed it: written in the server's log (a server from before 2026-12-17 answers 404). */
    suspend fun startReport(r: StartReport) = postNoBody("/v1/diagnostics/start", json.encodeToString(StartReport.serializer(), r))

    /** One of a file's attachments (a font): /v1/sources/{id}/attachments/{index}. */
    fun attachmentUrl(sourceId: String, index: Int): String = "$baseUrl/v1/sources/$sourceId/attachments/$index"

    /**
     * [http] with little room for what has come and is not read yet: a font that is held back
     * so that a video has the line (FontStore.held) is one whose body is not read, and the
     * server goes on sending until that room is full. Android gives a connection megabytes of
     * it, a whole font; this is enough for 25 Mbit/s and more on four connections far from home.
     */
    private val heldBackHttp: OkHttpClient by lazy {
        http.newBuilder().socketFactory(object : javax.net.SocketFactory() {
            private val plain = getDefault()
            override fun createSocket(): java.net.Socket = plain.createSocket().apply { receiveBufferSize = 128 * 1024 } // before it connects: the window is agreed then
            override fun createSocket(host: String?, port: Int) = plain.createSocket(host, port)
            override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int) = plain.createSocket(host, port, localHost, localPort)
            override fun createSocket(host: java.net.InetAddress?, port: Int) = plain.createSocket(host, port)
            override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int) = plain.createSocket(address, port, localAddress, localPort)
        }).build()
    }

    /**
     * An authenticated URL's body handed to [into] as it comes (a chunk and its length), for a
     * file not to be held whole in memory (a font). Cancelling the caller stops the download at
     * once: a blocking read went on to its end after the player had given up waiting for it, and
     * four such fonts ran on beside the stream they were meant to spare (six-area audit N4).
     */
    suspend fun download(url: String, into: (ByteArray, Int) -> Unit) = withContext(Dispatchers.IO) {
        val call = heldBackHttp.newCall(okhttp3.Request.Builder().url(url).get().build())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val watcher = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try { kotlinx.coroutines.awaitCancellation() } finally { if (!done.get()) call.cancel() }
        }
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} GET $url")
                val input = resp.body.byteStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    ensureActive()
                    if (n > 0) into(buf, n)
                }
            }
        } catch (e: IOException) {
            ensureActive() // stopped because the caller gave up: that is its cancellation
            throw e
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }

    /** Raw bytes of an authenticated URL (sheets, attachments). */
    suspend fun bytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(okhttp3.Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} GET $url")
            resp.body.bytes()
        }
    }

    /** Franchise view: movies/OVAs/side stories linked to an item, and the series it is part of. */
    suspend fun related(id: String): RelatedResponse = get("/v1/items/$id/related")

    /**
     * A series' season list in release order: its seasons, the specials that came out
     * between them ("OVAs"), and the franchise's films the library holds.
     */
    suspend fun sections(id: String): List<Section> = get<SectionsResponse>("/v1/items/$id/sections").sections

    /** The episode a show's Play means for this profile (a film: itself), worked out by the server. */
    suspend fun next(id: String): Item? = get<NextResponse>("/v1/items/$id/next").item

    /** A film's or show's trailers, featurettes and other extras (each plays like any item). */
    suspend fun extras(id: String): List<Item> = get<ItemsResponse>("/v1/items/$id/extras").items

    suspend fun source(id: String): MediaSource = get("/v1/sources/$id")

    /** Everything a film's page shows, in one answer that waits for nobody. A server from before 2026-12-28 answers 404. */
    suspend fun filmPage(id: String): FilmPage = get("/v1/items/$id/page" + castAudio())

    /**
     * Everything a series' page shows, the same way, with the episodes of the season it opens
     * on, or of [season]: the one on the screen of a page that is read again.
     */
    suspend fun seriesPage(id: String, season: String? = null): SeriesPage {
        val audio = castAudio()
        return get("/v1/items/$id/page" + audio + if (season == null) "" else (if (audio.isEmpty()) "?" else "&") + "episodes=" + season.urlEncoded())
    }

    /** Everything the page of a title on Discover shows. It waits only for a title TMDB was never asked about. */
    suspend fun discoverPage(type: String, tmdbId: Int): DiscoverTitlePage = get("/v1/discover/$type/$tmdbId/page" + castAudio())

    /** The "More details" page: item, library facts, TMDB extras, provider links. */
    suspend fun itemDetails(id: String): ItemDetails = get("/v1/items/$id/details" + castAudio())

    /** "More details" for a Discover title (it may not be in the library). */
    suspend fun discoverMoreDetails(type: String, tmdbId: Int): ItemDetails = get("/v1/discover/$type/$tmdbId/details" + castAudio())

    /**
     * The language this viewer listens in, sent with a details call: the server answers an
     * anime's voice cast in that language first when the title has it.
     */
    private fun castAudio(): String {
        val lang = prefs.settings.value.audioLangs.firstOrNull()?.takeIf { l -> l.isNotBlank() && l.all { it.isLetterOrDigit() || it == '-' } } ?: return ""
        return "?audio=$lang"
    }

    // ---- discover (TMDB through the server; requests) ----

    suspend fun discover(): DiscoverResponse = get("/v1/discover")

    suspend fun discoverSearch(q: String): List<DiscoverItem> = get<DiscoverItemsResponse>("/v1/discover/search?q=" + java.net.URLEncoder.encode(q, "UTF-8")).items

    suspend fun discoverDetail(type: String, tmdbId: Int): DiscoverDetail = get("/v1/discover/$type/$tmdbId")

    suspend fun person(tmdbId: Int): Person = get("/v1/people/$tmdbId")

    /** "More like this" for a library title (TMDB recommendations, library titles marked). */
    suspend fun similar(itemId: String): List<DiscoverItem> = get<DiscoverItemsResponse>("/v1/items/$itemId/similar").items

    /** Request a title; [seasons] narrows a series to those seasons (empty = everything the library lacks). */
    /**
     * [films] (TMDB ids, a series' main Request only): the films the server marked
     * `withRequest` on [discoverFilms]. The server checks each again and ignores the rest.
     */
    suspend fun discoverRequest(type: String, tmdbId: Int, seasons: List<Int> = emptyList(), episodes: List<String> = emptyList(), films: List<Int> = emptyList()): RequestRow =
        postJson("/v1/discover/request", json.encodeToString(DiscoverRequestBody.serializer(), DiscoverRequestBody(type, tmdbId, seasons, episodes, films)))

    /** An anime series' films as the server places them among its seasons. Slow the first time (the server reads AniList). */
    suspend fun discoverFilms(tmdbId: Int): DiscoverFilms = get("/v1/discover/tv/$tmdbId/films")

    suspend fun discoverRequests(): List<DiscoverItem> = get<DiscoverItemsResponse>("/v1/discover/requests").items

    /**
     * Ask Sonarr / Radarr to look for what the request still lacks (all, or these "S1E3"
     * episodes / these seasons). Throws [ApiException] 409 with the server's words when
     * there is nothing to search.
     */
    suspend fun searchAgain(requestId: String, episodes: List<String> = emptyList(), seasons: List<Int> = emptyList()) {
        postNoBody("/v1/discover/requests/$requestId/search", json.encodeToString(SearchBody.serializer(), SearchBody(episodes, seasons)))
    }

    /** Admin: drop the failed / stalled download, blocklist it, and let the arr app pick another (all, or these "S1E3" episodes). */
    suspend fun tryAnotherRelease(requestId: String, episodes: List<String> = emptyList()) {
        postNoBody("/v1/discover/requests/$requestId/replace", json.encodeToString(EpisodeCodes.serializer(), EpisodeCodes(episodes)))
    }

    suspend fun deleteRequest(id: String) = delete("/v1/discover/requests/$id")

    /** Filtered browsing over TMDB's discover endpoint (one page of 20). */
    suspend fun discoverBrowse(f: BrowseFilters, page: Int): BrowseResult {
        val q = buildList {
            add("type=${f.type}")
            add("sort=${f.sort}")
            if (f.anime) add("anime=1")
            if (f.genres.isNotEmpty()) add("genres=" + f.genres.joinToString(","))
            if (f.language.isNotEmpty()) add("lang=${f.language}")
            if (f.yearFrom > 0) add("yearFrom=${f.yearFrom}")
            if (f.yearTo > 0) add("yearTo=${f.yearTo}")
            if (f.minRating > 0) add("minRating=${f.minRating}")
            if (f.status.isNotEmpty()) add("status=${f.status}")
            add("page=$page")
        }.joinToString("&")
        return get("/v1/discover/browse?$q")
    }

    suspend fun discoverEpisodes(tmdbId: Int, season: Int): List<DiscoverEpisode> = get<DiscoverEpisodesResponse>("/v1/discover/tv/$tmdbId/season/$season").episodes

    suspend fun discoverGenres(type: String): List<Genre> = get<GenresResponse>("/v1/discover/genres?type=$type").genres

    // ---- arr settings (admin) ----

    // ---- artwork (admin) ----

    suspend fun imageCandidates(itemId: String, type: String): ArtCandidates = get("/v1/items/$itemId/images/$type/candidates")

    /** Store [url] as the item's image of [type] and lock it against metadata refreshes. */
    suspend fun setImage(itemId: String, type: String, url: String) {
        withContext(Dispatchers.IO) { answered(request("/v1/items/$itemId/images/$type").put(json.encodeToString(ImageUrlBody.serializer(), ImageUrlBody(url)).toRequestBody(JSON_TYPE)).build()) }
    }

    suspend fun fanartSettings(): FanartSettings = get("/v1/settings/fanart")
    suspend fun saveFanartSettings(apiKey: String): FanartSettings = putJson("/v1/settings/fanart", json.encodeToString(FanartSettings.serializer(), FanartSettings(apiKey)))

    /** Whether the server shows episode comments (admin; the key itself comes back as dots). */
    suspend fun traktSettings(): TraktSettings = get("/v1/settings/trakt")

    /** Sets the server's Trakt Client ID (an empty one turns comments off). Trakt is asked once whether it takes the key. */
    suspend fun saveTraktSettings(clientId: String): TraktSettings = putJson("/v1/settings/trakt", json.encodeToString(TraktSettings.serializer(), TraktSettings(clientId)))

    /** Admin: the server's other addresses (its Tailscale one, a domain), which every signed-in app is told. */
    suspend fun addressSettings(): AddressSettings = get("/v1/settings/addresses")
    /** Saves the whole list; the server checks each address and refuses a bad one in its own words ([ApiException.message]). */
    suspend fun saveAddressSettings(addresses: List<String>): AddressSettings =
        putJson("/v1/settings/addresses", json.encodeToString(AddressList.serializer(), AddressList(addresses)))

    /** Which encoder the server transcodes with; the first call can take a few seconds (the server test-encodes). */
    suspend fun transcodingSettings(): TranscodingSettings = get("/v1/settings/transcoding")

    // ---- library management (admin) ----

    suspend fun libraryManage(): LibraryManage = get("/v1/library/manage")

    // ---- media folders (admin) ----
    suspend fun mediaFolders(): List<MediaFolder> = get<MediaFoldersResponse>("/v1/library/folders").libraries
    suspend fun browseFolders(path: String): FolderListing = get("/v1/library/browse?path=" + path.urlEncoded())
    suspend fun addMediaFolder(path: String, name: String, kind: String, anime: Boolean): MediaFolder =
        postJson("/v1/library/folders", json.encodeToString(FolderEdit.serializer(), FolderEdit(path, name, kind, anime)))
    suspend fun updateMediaFolder(id: Long, name: String, kind: String, anime: Boolean): MediaFolder =
        patchJson("/v1/library/folders/$id", json.encodeToString(FolderEdit.serializer(), FolderEdit("", name, kind, anime)))
    suspend fun removeMediaFolder(id: Long) = delete("/v1/library/folders/$id")
    /** Absolute URL for a relative image path from the server, sized for [widthPx]. */
    fun absoluteImage(rel: String?, widthPx: Int): String? = rel?.let { (if (it.startsWith("http")) it else baseUrl + it) + (if ('?' in it) "&w=" else "?w=") + serverWidth(widthPx) }
    /** mode: files (new / removed files) | missing (titles without a match) | replace (look everything up again). */
    suspend fun libraryScan(mode: String) = postNoBody("/v1/library/scan", json.encodeToString(ScanMode.serializer(), ScanMode(mode)))
    suspend fun identifySearch(itemId: String, provider: String, query: String): IdentifyResults =
        get("/v1/items/$itemId/identify?provider=${provider.urlEncoded()}&q=${query.urlEncoded()}")
    suspend fun identify(itemId: String, provider: String, providerId: String) =
        postNoBody("/v1/items/$itemId/identify", json.encodeToString(IdentifyChoice.serializer(), IdentifyChoice(provider, providerId)))
    suspend fun editMetadata(itemId: String, edit: MetadataEdit): Item = putJson("/v1/items/$itemId/metadata", json.encodeToString(MetadataEdit.serializer(), edit))
    /** Redo any mix of parts for some titles, or all of them (Library > Refresh). */
    suspend fun libraryRefresh(ids: List<String>, all: Boolean, parts: RefreshParts) = postNoBody(
        "/v1/library/refresh",
        json.encodeToString(RefreshRequest.serializer(), RefreshRequest(ids, all, parts.metadata, parts.images, parts.trickplay, parts.segments)),
    )
    suspend fun saveTranscodingSettings(hwAccel: String): TranscodingSettings = putJson("/v1/settings/transcoding", json.encodeToString(TranscodingChoice.serializer(), TranscodingChoice(hwAccel)))

    suspend fun arrSettings(): ArrSettingsResponse = get("/v1/settings/arr")

    // Every field is sent, defaults included: the server keeps any field left out, so an
    // emptied URL or "Same as above" (empty / 0) would otherwise never reach it.
    private val jsonAllFields = Json(json) { encodeDefaults = true }
    suspend fun saveArrSettings(s: ArrSettings): ArrSettingsResponse = putJson("/v1/settings/arr", jsonAllFields.encodeToString(ArrSettings.serializer(), s))

    suspend fun testArr(kind: String, url: String, apiKey: String): ArrProbe =
        postJson("/v1/settings/arr/test", json.encodeToString(ArrTestBody.serializer(), ArrTestBody(kind, url, apiKey)))

    suspend fun retryRequests(): List<DiscoverItem> = postJson<DiscoverItemsResponse>("/v1/discover/requests/retry", "{}").items

    // ---- webhooks + API keys (admin) ----

    suspend fun apiKeys(): List<ApiKeyRow> = get<ApiKeysResponse>("/v1/auth/keys").keys

    /** Creates a key; the token comes back once. */
    suspend fun createApiKey(name: String): ApiKeyCreated = postJson("/v1/auth/keys", json.encodeToString(NameBody.serializer(), NameBody(name)))

    suspend fun deleteApiKey(id: String) = delete("/v1/auth/keys/$id")

    suspend fun webhookEvents(limit: Int = 30): List<WebhookEvent> = get<WebhookEventsResponse>("/v1/webhooks/events?limit=$limit").events

    // ---- legal ----

    suspend fun legal(doc: String): LegalDoc = get("/v1/legal/$doc")

    /** The same, from a server URL typed on the login screen (no session yet). */
    // ---- signing a TV in from a phone (server link.go) ----

    /** Asks [serverUrl] for a link code; the TV shows it as a QR and as text. */
    suspend fun linkStart(serverUrl: String, device: String, deviceId: String, version: String): LinkStart = withContext(Dispatchers.IO) {
        val body = LinkStartRequest(client = "Roxy TV", device = device, deviceId = deviceId, version = version)
        execute<LinkStart>(Request.Builder().url(serverUrl.trimEnd('/') + "/v1/link/start").post(json.encodeToString(LinkStartRequest.serializer(), body).toRequestBody(JSON_TYPE)).build())
    }

    /** A crash saved by an earlier run (diagnostics/CrashReports); the server logs it. */
    suspend fun reportCrash(text: String) = postNoBody("/v1/diagnostics/crash", json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.JsonObject(mapOf("report" to kotlinx.serialization.json.JsonPrimitive(text)))))

    /** Phone side: which device a code belongs to (needs a signed-in user). */
    suspend fun linkInfo(code: String): LinkInfo = get("/v1/link/$code")

    /** Phone side: sign that device in as this user. */
    suspend fun linkApprove(code: String) = postNoBody("/v1/link/$code/approve", "")

    /** Where the QR picture for a code is. */
    fun linkQrUrl(serverUrl: String, link: LinkStart): String = serverUrl.trimEnd('/') + "/v1/link/${link.code}/qr.png?secret=${link.secret}"

    /** Waits (up to the server's 25 s) for the phone's approval; `status` is "pending" or "done". */
    suspend fun linkWait(serverUrl: String, link: LinkStart): LinkResult = withContext(Dispatchers.IO) {
        execute<LinkResult>(Request.Builder().url(serverUrl.trimEnd('/') + "/v1/link/${link.code}/wait?secret=${link.secret}").get().build())
    }

    /** How many posters the sign-in wall of [serverUrl] has (public; 0 on an older server). */
    suspend fun showcaseCountAt(serverUrl: String): Int = withContext(Dispatchers.IO) {
        val base = serverUrl.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
        execute<ShowcaseCount>(Request.Builder().url("$base/v1/showcase").get().build()).count
    }

    suspend fun legalAt(serverUrl: String, doc: String): LegalDoc = withContext(Dispatchers.IO) {
        execute<LegalDoc>(Request.Builder().url(serverUrl.trimEnd('/') + "/v1/legal/$doc").get().build())
    }

    // ---- "Play on" (docs/api/native.md "Sessions") ----

    /** Long-poll for the next command aimed at this device; null after the server's wait with nothing to do. */
    suspend fun sessionCommands(name: String, client: String, waitSec: Int = 25): RemoteCommand? = withContext(Dispatchers.IO) {
        // caps=handoff: this app echoes a handed-over "play"'s id back in its state (RemotePlay.handOver).
        val req = request("/v1/sessions/commands?name=${name.urlEncoded()}&client=${client.urlEncoded()}&wait=$waitSec&caps=handoff").get().build()
        val text = answered(req)
        if (text.isBlank()) null // 204: nothing to do
        else decoded(req, text) { json.decodeFromString(RemoteCommandBody.serializer(), it) }.command
    }

    /** This player's state for "Play on" ([RemoteNow.seq] orders the reports; see RemotePlay.reportState). */
    suspend fun sessionState(state: RemoteNow) =
        postNoBody("/v1/sessions/state", json.encodeToString(RemoteNow.serializer(), state))

    suspend fun sessionPlayers(): List<RemotePlayer> = get<RemotePlayers>("/v1/sessions/players").players

    suspend fun sendSessionCommand(deviceId: String, cmd: RemoteCommand) =
        postNoBody("/v1/sessions/players/$deviceId/command", json.encodeToString(RemoteCommand.serializer(), cmd))

    private fun String.urlEncoded() = java.net.URLEncoder.encode(this, "UTF-8")

    suspend fun legalStatus(): LegalStatus = get("/v1/legal/status")

    suspend fun acceptLegal(version: String) = postNoBody("/v1/legal/accept", json.encodeToString(VersionBody.serializer(), VersionBody(version)))

    // ---- app updates ----

    /** The newest build of this app the server hosts (404 when none is published). */
    suspend fun latestAppBuild(applicationId: String): tv.roxy.tv.data.AppUpdate = get("/v1/apps/tv/latest?package=$applicationId")

    // ---- watch state ----

    /** What this profile is part-way through, one entry per show, most recent first (Continue Watching; the TV's Watch Next row). */
    suspend fun resume(limit: Int = 20): ItemsResponse = get("/v1/me/resume?limit=$limit")

    /** What this profile played, newest first (My Lists > History). */
    suspend fun history(limit: Int = 100): ItemsResponse = get("/v1/me/history?limit=$limit")

    /** [at]: when an offline report was made (Unix ms), so the server can drop it if it is out of date. */
    /**
     * [ageMs]: how long ago, by this device's clock, the position was reached (a player left
     * paused, a report sent from the offline queue). The server orders reports by it, so a
     * stale one cannot undo what another device did since; [at] is for older servers.
     * [profileId]: the profile that watched, sent with this request whichever profile is
     * active now (a queued report); null = the active one, as every other call.
     * [sourceSize]: how large the file playing is, which says with [sourceId] what file the
     * track numbers are of: one replaced on the server while it plays goes on playing here.
     */
    suspend fun progress(itemId: String, positionMs: Long, audioIndex: Int? = null, subtitleIndex: Int? = null, at: Long? = null, ageMs: Long? = null, sourceId: String? = null, durationMs: Long? = null, profileId: String? = null, knewPlayed: Boolean? = null, sourceSize: Long? = null) {
        val body = ProgressRequest(itemId, positionMs, audioIndex, subtitleIndex, at, ageMs, sourceId, durationMs, knewPlayed, sourceSize)
        postNoBody("/v1/me/progress", json.encodeToString(ProgressRequest.serializer(), body), profileId)
    }

    // ---- urls the player and image loader fetch on their own ----

    // libmpv (and an external player) cannot send headers, so the credential has to ride
    // in the URL. It is a media token: one source, one day, nothing else; the account
    // token never goes into a URL.
    //
    // A media token belongs to the sign-in that asked for it (the server ties it to that
    // sign-in's device, and signing out ends it), so the cache does too: after a sign-out
    // and a new sign-in in the same run of the app, a token of the old sign-in is never
    // handed out. (It used to be: the cache was keyed by source alone and kept for the
    // life of the process, so replaying something within its day sent a dead token.)
    private class MediaTokens(val account: String?) {
        val bySource = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    }

    @Volatile private var mediaTokens = MediaTokens(null)

    /** The cache of the sign-in [account]; the cache of another sign-in is dropped. */
    private fun mediaTokensOf(account: String?): MediaTokens {
        mediaTokens.let { if (it.account == account) return it }
        return synchronized(this) {
            mediaTokens.takeIf { it.account == account } ?: MediaTokens(account).also { mediaTokens = it }
        }
    }

    /** A media token for [sourceId], reused while it has more than an hour left. */
    suspend fun mediaToken(sourceId: String): String {
        val now = System.currentTimeMillis()
        // Kept in the cache of the sign-in it was asked under: when the sign-in changes
        // while the request is out, the answer lands in a cache nobody reads any more.
        val cache = mediaTokensOf(token)
        cache.bySource[sourceId]?.let { (tok, exp) -> if (exp - now > 3_600_000L) return tok }
        val r: MediaTokenResponse = get("/v1/sources/$sourceId/token")
        val exp = runCatching { java.time.Instant.parse(r.expiresAt).toEpochMilli() }.getOrDefault(now + 6 * 3_600_000L)
        cache.bySource[sourceId] = r.token to exp
        return r.token
    }

    /** The cached media token, for places that cannot wait (fetched when playback started). */
    fun cachedMediaToken(sourceId: String): String? =
        mediaTokensOf(token).bySource[sourceId]?.takeIf { (_, exp) -> exp - System.currentTimeMillis() > 60_000L }?.first

    /**
     * Forgets the cached media token of [sourceId], so the next [mediaToken] asks the server
     * for a new one: for a caller the server has just refused (401 / 403) a stream, a
     * subtitle or a transcode with it.
     */
    fun forgetMediaToken(sourceId: String) {
        mediaTokensOf(token).bySource.remove(sourceId)
    }

    fun streamUrl(sourceId: String, mediaToken: String): String = "$baseUrl/v1/stream/$sourceId?mt=$mediaToken"

    /**
     * Why the server would not open [sourceId] for the player, which saw only a status (mpv
     * reads no body): a HEAD of the file's stream under this sign-in, which starts no
     * conversion and reads nothing of the file. Null when the file itself opens (the refusal
     * was the media token's or the conversion's); the refusal with its code and reference
     * otherwise (X-Roxy-Code, X-Roxy-Ref). A sign-in the server ended is asked once more with
     * a GET, whose answer names the reason (and tells the app it is signed out). Throws an
     * IOException when nothing answers: the server is away.
     */
    suspend fun whyRefused(sourceId: String): ApiException? = withContext(Dispatchers.IO) {
        val resp = http.fetch(request("/v1/stream/$sourceId").head().build())
        if (resp.ok) return@withContext null
        val refused = refusal(resp.code, resp.text, resp.headers)
        if (refused.code != 401 || !refused.roxy) return@withContext refused
        try { answered(request("/v1/auth/me").get().build()); refused } catch (e: ApiException) { e }
    }

    /** The stream with no credential in it, for requests made with [http] (it sends the token as a header). */
    fun streamUrlForHttp(sourceId: String): String = "$baseUrl/v1/stream/$sourceId"

    /**
     * The source re-encoded by the server (H.264 at [height]p, [kbps] video, AAC audio;
     * subtitles, fonts and chapters copied) as a Matroska stream starting at [startSec].
     * Timestamps keep the file's clock, so the stream's first frame is at [startSec].
     * [fontsApart]: the player has the file's fonts apart (player/Fonts.kt), and the
     * conversion carries none (`attachments=apart`): with them it began with every font of
     * the file, 44 MB before the first picture of an anime episode, again at every restart
     * (six-area audit N1). A server from before that ignores it and sends them as ever.
     * [light]: for a slow or a metered line, made by the server's processor where that is
     * quick enough; [kbps] is then small for the size, and the whole stream's. An older
     * server ignores it and makes the same rate with its graphics card.
     */
    fun transcodeUrl(sourceId: String, height: Int, kbps: Int, startSec: Double, mediaToken: String, fontsApart: Boolean = false, light: Boolean = false): String =
        "$baseUrl/v1/sources/$sourceId/transcode?height=$height&bitrate=$kbps&start=${"%.3f".format(java.util.Locale.ROOT, startSec)}" +
            (if (fontsApart) "&attachments=apart" else "") + (if (light) "&light=1" else "") + "&mt=$mediaToken"

    /**
     * Absolute image URL for an item's image, or null when the server has none (no 404 spam).
     * [heightPx] as well for a picture drawn whole inside a box (a logo): the copy sent is no
     * larger than the box needs, by whichever side fills it.
     */
    fun imageUrl(item: Item, type: String, widthPx: Int? = null, heightPx: Int? = null): String? {
        val rel = item.images[type] ?: return null
        val abs = if (rel.startsWith("http")) rel else baseUrl + rel
        if (widthPx == null || widthPx <= 0) return abs
        return abs + (if ('?' in abs) "&w=" else "?w=") + serverWidth(widthPx) + if (heightPx != null) "&h=$heightPx" else ""
    }

    // ---- player helpers ----

    /** Label + stream summary + direct-play URL for an item that carries `mediaSources`. */
    fun Item.toEpisode(): Episode {
        val source = primarySource
        val streams = source?.streams.orEmpty()
        val video = streams.firstOrNull { it.type == "video" }
        val audios = streams.filter { it.type == "audio" }
        val subs = streams.filter { it.type == "subtitle" }

        val videoLine = buildString {
            append(video?.codec ?: "?")
            video?.profile?.let { append(' ').append(it) }
            append(' ').append(video?.bitDepth?.takeIf { it > 0 } ?: 8).append("-bit")
            append(' ').append(video?.width ?: 0).append('x').append(video?.height ?: 0)
            video?.rangeType?.let { append(' ').append(it) }
            append(" | ").append(source?.container ?: "?")
        }
        val tracksLine = buildString {
            append("audio: ").append(audios.joinToString(", ") { "${it.codec}${it.language?.let { l -> "/$l" } ?: ""}" }.ifEmpty { "none" })
            append(" | subs: ").append(subs.joinToString(", ") { "${it.codec}${it.language?.let { l -> "/$l" } ?: ""}${if (it.isExternal) "(ext)" else ""}" }.ifEmpty { "none" })
            append(" | fonts: ").append(source?.attachments?.size ?: 0)
        }
        return Episode(
            id = id,
            title = displayLabel,
            videoLine = videoLine,
            tracksLine = tracksLine,
            streamUrl = source?.let { s -> cachedMediaToken(s.id)?.let { streamUrl(s.id, it) } } ?: "",
            hasAss = subs.any { it.codec.equals("ass", true) || it.codec.equals("ssa", true) },
            isHi10p = video?.codec.equals("h264", true) && video?.bitDepth == 10,
        )
    }

    // ---- transport ----

    private suspend inline fun <reified T> get(path: String): T = withContext(Dispatchers.IO) {
        execute<T>(request(path).get().build())
    }

    /**
     * A POST whose answer is not read. Its refusal is read as every other call's ([answered]):
     * the server's words and code, never "HTTP 409 POST /v1/…: {json}" (error audit EC-4).
     */
    private suspend fun postNoBody(path: String, body: String, profileId: String? = null) {
        withContext(Dispatchers.IO) { answered(request(path).post(body.toRequestBody(JSON_TYPE)).apply { if (profileId != null) header(PROFILE_HEADER, profileId) }.build()) }
    }

    private suspend inline fun <reified T> postJson(path: String, body: String): T = withContext(Dispatchers.IO) {
        execute<T>(request(path).post(body.toRequestBody(JSON_TYPE)).build())
    }

    private suspend inline fun <reified T> patchJson(path: String, body: String): T = withContext(Dispatchers.IO) {
        execute<T>(request(path).patch(body.toRequestBody(JSON_TYPE)).build())
    }

    private suspend inline fun <reified T> putJson(path: String, body: String): T = withContext(Dispatchers.IO) {
        execute<T>(request(path).put(body.toRequestBody(JSON_TYPE)).build())
    }

    /** A DELETE whose answer is not read; refused as every other call is ([answered]). */
    private suspend fun delete(path: String) {
        withContext(Dispatchers.IO) { answered(request(path).delete().build()) }
    }

    private fun request(path: String): Request.Builder = Request.Builder().url(baseUrl + path)

    private suspend inline fun <reified T> execute(req: Request): T = decoded(req, answered(req)) { json.decodeFromString<T>(it) }

    /** [req]'s answer as text, or the server's refusal as this client names it. Cancelled with its caller (see fetch). */
    private suspend fun answered(req: Request): String {
        val resp = http.fetch(req)
        val text = resp.text
        if (!resp.ok) {
            // The request's line is for the log; what a person reads comes from the answer.
            Timber.w("HTTP %d %s %s", resp.code, req.method, req.url.encodedPath)
            throw refusal(resp.code, text, resp.headers)
        }
        return text
    }

    /**
     * [text] read by [parse]. A 200 that is not our JSON (a captive portal, a half-started
     * server) is a network-style failure, not a bug: an IOException like the rest.
     */
    private suspend fun <T> decoded(req: Request, text: String, parse: (String) -> T): T =
        try { parseUnlessCancelled(text, parse) } catch (e: IllegalArgumentException) { // SerializationException is one
            Timber.w("not Roxy's answer to %s %s", req.method, req.url.encodedPath)
            throw NotRoxyAnswer(e)
        }

    /**
     * A GET of [path] read as [how] says: the doorway for this package's other files
     * (MusicApi.kt), whose calls are not written in this class. The same sign-in, the same
     * errors and the same giving-up as every call here.
     */
    internal suspend fun <T> read(path: String, how: kotlinx.serialization.DeserializationStrategy<T>): T = withContext(Dispatchers.IO) {
        val req = request(path).get().build()
        decoded(req, answered(req)) { json.decodeFromString(how, it) }
    }

    /**
     * The same doorway for a call that sends something: [method] on [path] with [body] as
     * JSON (an empty one when there is none to send), the answer read as [how] says, or not
     * read at all when [how] is null (a 204). [profileId] names the profile the call is made
     * for when that is not the one in use: a report kept from earlier is its maker's.
     */
    internal suspend fun <T> send(method: String, path: String, body: String?, how: kotlinx.serialization.DeserializationStrategy<T>?, profileId: String? = null): T? = withContext(Dispatchers.IO) {
        val sent = if (body == null && method == "DELETE") null else (body ?: "").toRequestBody(JSON_TYPE)
        val req = request(path).method(method, sent).apply { if (profileId != null) header(PROFILE_HEADER, profileId) }.build()
        val text = answered(req)
        if (how == null) null else decoded(req, text) { json.decodeFromString(how, it) }
    }

    /** A file as it is, sent to be read by the server. */
    internal suspend fun <T> sendFile(path: String, file: ByteArray, how: kotlinx.serialization.DeserializationStrategy<T>): T = withContext(Dispatchers.IO) {
        val req = request(path).post(file.toRequestBody("application/octet-stream".toMediaType())).build()
        decoded(req, answered(req)) { json.decodeFromString(how, it) }
    }

    /** The server's `{"error": "..."}` text when the body is one, for messages shown to people. */
    private fun serverField(body: String, name: String): String? = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(body).let { (it as? kotlinx.serialization.json.JsonObject)?.get(name) as? kotlinx.serialization.json.JsonPrimitive }?.takeIf { it.isString }?.content
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * A refusal as this client names it: the server's words, code, reference, reason and
     * wait, from its JSON and from its X-Roxy-Code / X-Roxy-Ref / Retry-After headers (a HEAD
     * and some answers carry no body). An answer that is not Roxy's JSON (a proxy's page)
     * says so in plain words: its HTML never reaches a message.
     */
    internal fun refusal(code: Int, text: String, headers: okhttp3.Headers): ApiException {
        val roxyJson = serverMessage(text) != null || serverCode(text) != null
        val roxy = roxyJson || headers[CODE_HEADER] != null || answeredByRoxy(code, headers["Content-Type"]) && !looksLikeAPage(text)
        val words = serverMessage(text) ?: when {
            !roxy -> "Can't reach Roxy right now."
            code >= 500 -> "Roxy had a problem."
            else -> "Roxy refused that (${code})."
        }
        return ApiException(
            code, words,
            errorCode = serverCode(text) ?: headers[CODE_HEADER]?.takeIf { it.isNotBlank() },
            ref = serverField(text, "ref") ?: headers[REF_HEADER]?.takeIf { it.isNotBlank() },
            reason = serverField(text, "reason"),
            retryAfterSec = headers["Retry-After"]?.trim()?.toIntOrNull(),
            upstream = serverField(text, "upstream"),
            detail = serverField(text, "detail"),
            roxy = roxy,
        )
    }

    /** A body that is a web page (a proxy's, a captive portal's), not an answer of Roxy's. */
    private fun looksLikeAPage(text: String): Boolean = text.trimStart().let { it.startsWith("<") }

    private fun serverMessage(body: String): String? = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(body).let { (it as? kotlinx.serialization.json.JsonObject)?.get("error") as? kotlinx.serialization.json.JsonPrimitive }?.content
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** The `code` of a server's error answer, when it has one. */
    private fun serverCode(body: String): String? = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(body).let { (it as? kotlinx.serialization.json.JsonObject)?.get("code") as? kotlinx.serialization.json.JsonPrimitive }?.takeIf { it.isString }?.content
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private companion object {
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        const val PROFILE_HEADER = "X-Roxy-Profile"
        const val PROFILE_GONE_HEADER = "X-Roxy-Profile-Gone"
        const val CODE_HEADER = "X-Roxy-Code"
        const val REF_HEADER = "X-Roxy-Ref"
    }
}

/**
 * Whether an HTTP answer came from Roxy itself. Having a network, or the internet, says
 * nothing about the home server: a proxy in front of it (Tailscale serve, a reverse proxy)
 * answers 502 / 503 / 504 with a page of its own while the server is down. Roxy's own
 * errors with those codes ("the server is already transcoding…") are JSON.
 */
fun answeredByRoxy(code: Int, contentType: String?): Boolean =
    code !in 502..504 || contentType.orEmpty().startsWith("application/json", ignoreCase = true)

/**
 * Whether the system/info [body] is Roxy answering, and for an address [other] than the
 * one signed in to, the very server signed in to ([serverId]): the same private address
 * is somebody else's machine on another network, and must not be handed the login.
 */
fun isThisServer(body: String, serverId: String, other: Boolean): Boolean {
    if (!isRoxyInfo(body)) return false
    if (!other) return true
    if (serverId.isEmpty()) return false
    return Regex(""""id"\s*:\s*"([^"]*)"""").find(body)?.groupValues?.get(1) == serverId
}

/**
 * Which of [n] addresses (best first) to use, from their answers as they come in
 * ([next] waits up to the given milliseconds for one: index and whether it is the
 * server; null = nothing came). The first good answer waits [betterWaitMs] for a better
 * address still out; -1 when none answered within [totalMs].
 *
 * [inUse] (an index, or -1) is the address the app is at: its good answer ends the look
 * at once, with the better addresses not heard from yet left to [betterLater]. [said]
 * is filled with what each address answered (null = not heard from).
 */
fun firstBest(
    n: Int, betterWaitMs: Long, totalMs: Long, now: () -> Long = { System.nanoTime() / 1_000_000 },
    inUse: Int = -1, said: Array<Boolean?> = arrayOfNulls(n), next: (Long) -> Pair<Int, Boolean>?,
): Int {
    var best = -1
    val end = now() + totalMs
    var until = end
    while (true) {
        if (best >= 0 && best == inUse) return best
        if (best >= 0 && (0 until best).all { said[it] == false }) return best
        if (said.all { it != null }) return best
        val wait = until - now()
        if (wait <= 0) return best
        val (i, ok) = next(wait) ?: return best
        if (i !in 0 until n) continue
        said[i] = ok
        if (ok && (best < 0 || i < best)) {
            if (best < 0) until = minOf(end, now() + betterWaitMs)
            best = i
        }
    }
}

/**
 * After [firstBest] ended at the address in use ([best]): hears the better addresses that
 * had not answered ([said] null) for up to [totalMs] more, and calls [onBetter] for each
 * that answers as the server and is better than the best so far. Returns that best.
 */
fun betterLater(
    best: Int, said: Array<Boolean?>, totalMs: Long, now: () -> Long = { System.nanoTime() / 1_000_000 },
    onBetter: (Int) -> Unit, next: (Long) -> Pair<Int, Boolean>?,
): Int {
    var at = best
    val end = now() + totalMs
    while ((0 until at).any { said[it] == null }) {
        val wait = end - now()
        if (wait <= 0) break
        val (i, ok) = next(wait) ?: break
        if (i !in said.indices) continue
        said[i] = ok
        if (ok && i < at) { at = i; onBetter(i) }
    }
    return at
}

/**
 * The disk-cache key of a server's image: the same at every address of that server (home
 * network, Tailscale), so moving between them does not download every poster again, and
 * different for another server. Null when the address carries a secret (a media token, a
 * sign-in code): such an answer is not kept under a shared name.
 */
fun serverImageKey(url: HttpUrl, serverId: String): String? {
    if (serverId.isEmpty() || url.queryParameterNames.any { it in SECRET_PARAMS }) return null
    return "roxy:" + serverId + ":" + url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
}

private val SECRET_PARAMS = setOf("mt", "secret", "token", "api_key", "apikey")

/** A session's addresses as URLs: which requests are for the server, and where they go now. */
class Ways(current: String, known: List<String>) {
    private val cur: HttpUrl? = current.trim().toHttpUrlOrNull()
    private val all: List<HttpUrl> = (known.mapNotNull { it.toHttpUrlOrNull() } + listOfNotNull(cur))

    /** Whether [url] is at one of the server's addresses. */
    fun knows(url: HttpUrl): Boolean = all.any { it.at(url) }

    /**
     * [req] as it should be sent: unchanged at the address in use, moved to it from another
     * of the server's addresses. Null = send it as it is and without the login (an address
     * that cannot be moved: one of them sits under a path).
     */
    fun aimed(req: Request): Request? {
        val c = cur ?: return null
        if (c.at(req.url)) return req
        val from = all.firstOrNull { it.at(req.url) } ?: return null
        if (c.encodedPath != "/" || from.encodedPath != "/") return null
        return req.newBuilder().url(req.url.newBuilder().scheme(c.scheme).host(c.host).port(c.port).build()).build()
    }

    private fun HttpUrl.at(o: HttpUrl) = scheme == o.scheme && host == o.host && port == o.port
}

/**
 * [body], telling [onCut] when reading it fails: the connection went with the answer half
 * read. The failure is passed on unchanged.
 */
fun watched(body: okhttp3.ResponseBody, onCut: () -> Unit): okhttp3.ResponseBody {
    val source = object : okio.ForwardingSource(body.source()) {
        private var told = false
        override fun read(sink: okio.Buffer, byteCount: Long): Long = try { super.read(sink, byteCount) } catch (e: IOException) {
            if (!told) { told = true; onCut() }
            throw e
        }
    }.buffer()
    return object : okhttp3.ResponseBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun source() = source
    }
}

const val PROBE_MS = 3_000L
/** How long the first address to answer waits for a better one (the home network's). */
const val BETTER_WAIT_MS = 700L

/**
 * Whether the body of GET /v1/system/info is Roxy's. On another network the saved address
 * can belong to something else (a Wi-Fi sign-in page answers every address with 200): that
 * is not the server being back.
 */
fun isRoxyInfo(body: String): Boolean = Regex(""""product"\s*:\s*"roxy"""").containsMatchIn(body)

/**
 * The profile the server refused, if this answer is that refusal: a 409 marked with the
 * X-Roxy-Profile-Gone header, to a request that named a profile ([sentProfile]). Any other
 * 409 (a title already requested, say) is not.
 */
fun profileRefused(code: Int, goneHeader: String?, sentProfile: String?): String? =
    if (code == 409 && goneHeader != null) sentProfile?.takeIf { it.isNotEmpty() } else null

// ---- wire types (subset of the native API; unknown fields are ignored) ----

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val client: String,
    val device: String,
    val deviceId: String,
    val version: String,
)

@Serializable
data class LoginResponse(val token: String, val user: User)

@Serializable
private data class LinkStartRequest(val client: String, val device: String, val deviceId: String, val version: String)

@Serializable
data class ShowcaseCount(val count: Int = 0)

/** A TV sign-in code: what the TV shows, the secret it polls with, the link the QR carries. */
@Serializable
data class LinkStart(val code: String, val secret: String, val url: String, val expiresIn: Int = 600)

@Serializable
data class LinkInfo(
    val code: String, val client: String = "", val device: String = "", val expiresIn: Int = 0, val approved: Boolean = false,
    /** Where the asking device connected from: "home" | "tailscale" | "internet" (newer servers; "" otherwise). */
    val network: String = "",
)

/** GET /v1/system/info: public, no sign-in. */
@Serializable
data class ServerIdentity(val id: String = "", val name: String = "", val product: String = "", val version: String = "", val api: Compat.Levels? = null)

@Serializable
data class LinkResult(val status: String, val token: String? = null, val user: User? = null, val deviceId: String? = null)

@Serializable
data class User(val id: String, val name: String, val isAdmin: Boolean = false)

/** `/v1/auth/me`: a user, or `{apiKey: true}` for an integration key. */
@Serializable
data class MeResponse(
    val id: String? = null, val name: String? = null, val isAdmin: Boolean = false, val apiKey: Boolean = false, val profileId: String? = null,
    /** Every address the server is set to answer at (home first), and its id; empty on an older server. */
    val addresses: List<String> = emptyList(), val serverId: String = "",
    /** The server shows episode comments (its owner gave it a Trakt key): the pages have the section only then. */
    val comments: Boolean = false,
    /** A music source is set up on the server and has answered (docs/api/music-discover.md): the app shows music Discover only then. */
    val musicDiscover: Boolean = false,
)

/** A stretch of a comment's text; [spoiler]: it stays covered until the reader uncovers it. */
@Serializable
data class CommentPart(val text: String = "", val spoiler: Boolean = false)

/**
 * A comment on an episode, or a reply to one, written by a Trakt user: its text is shown as
 * text. [spoiler]: the whole of it is one. [rating]: what its writer gave the episode, 1 to 10.
 */
@Serializable
data class Comment(
    val id: Long, val parts: List<CommentPart> = emptyList(), val spoiler: Boolean = false, val review: Boolean = false,
    val likes: Int = 0, val replies: Int = 0, val createdAt: String = "", val user: String = "", val rating: Int? = null,
)

/**
 * A page of comments. [enabled] false: the server has no Trakt key. [known] false with no
 * [problem]: Trakt has no such episode. [problem]: why there are none just now ("key":
 * Trakt refuses the server's key, "busy": it asked for a pause, "down": no answer).
 * [url]: the episode's page at Trakt.
 */
@Serializable
data class CommentsPage(
    val enabled: Boolean = false, val source: String = "", val url: String = "", val known: Boolean = false, val problem: String = "",
    val sort: String = "", val sorts: List<String> = emptyList(), val page: Int = 0, val pages: Int = 0, val total: Int = 0,
    val comments: List<Comment> = emptyList(),
) {
    companion object {
        /** The orders a list of comments can be asked for in; the first is the default. */
        val SORTS = listOf("likes", "newest", "oldest", "replies")
        fun sortOrDefault(sort: String) = sort.takeIf { it in SORTS } ?: SORTS.first()
    }
}

@Serializable
data class Profile(
    val id: String,
    val name: String,
    val isDefault: Boolean = false,
    val avatarName: String = "",
    val hasAvatar: Boolean = false,
    /** Changes with the picture; goes on the avatar URL so a new picture is never served from cache. */
    val avatarKey: String = "",
)

@Serializable
data class MediaFacts(
    val files: Int = 0,
    val bytes: Long = 0,
    val video: List<String> = emptyList(),
    val audio: List<String> = emptyList(),
    val subtitles: List<String> = emptyList(),
    val subFormats: List<String> = emptyList(),
)

@Serializable
data class CastMember(val name: String, val character: String = "", val photo: String? = null, val tmdbId: Int = 0)

@Serializable
data class Person(
    val tmdbId: Int, val name: String = "", val biography: String? = null, val birthday: String? = null, val deathday: String? = null,
    val placeOfBirth: String? = null, val knownFor: String? = null, val photo: String? = null, val homepage: String? = null, val imdbId: String? = null,
    val credits: List<DiscoverItem> = emptyList(),
)

@Serializable
data class TmdbExtras(
    val originalTitle: String = "",
    val firstAired: String = "",
    val lastAired: String = "",
    val status: String = "",
    val episodes: Int = 0,
    val seasons: Int = 0,
    val runtimeMinutes: Int = 0,
    val networks: List<String> = emptyList(),
    val companies: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val cast: List<CastMember> = emptyList(),
    val homepage: String = "",
    val tagline: String = "",
)

/** One language's voice cast of an anime: [language] is its code ("jpn", "eng"), [name] what to call it, [original] the language it was made in. */
@Serializable
data class CastGroup(val language: String = "", val name: String = "", val original: Boolean = false, val members: List<CastMember> = emptyList())

/**
 * [casts] and [castLanguage] (the one to show first) are there for anime with more than one voice cast; without them the cast is [TmdbExtras.cast],
 * and without that [cast], the actors the title's .nfo names (a title no provider knows). [directors] and [writers]: the .nfo's, else a film's from TMDB.
 */
@Serializable
data class ItemDetails(
    val item: Item, val facts: MediaFacts? = null, val tmdb: TmdbExtras? = null, val links: Map<String, String> = emptyMap(), val backdrop: String? = null,
    val casts: List<CastGroup> = emptyList(), val castLanguage: String = "",
    val cast: List<CastMember> = emptyList(), val directors: List<String> = emptyList(), val writers: List<String> = emptyList(),
)

@Serializable
data class ProfilesResponse(val profiles: List<Profile> = emptyList(), val current: String? = null)

@Serializable
data class ProfileRequest(val name: String? = null, val avatarUrl: String? = null, val avatarName: String? = null)

/** An AniList character offered as an avatar. */
@Serializable
data class Character(val id: Int, val name: String, val image: String, val series: String = "")

@Serializable
data class CharactersResponse(val characters: List<Character> = emptyList())

@Serializable
data class ItemsResponse(
    val items: List<Item> = emptyList(),
    val total: Int = 0,
    /**
     * The server's items change counter when the page was read (-1: an older server). It
     * moves when items are added, removed or changed (membership and order), not when their
     * files, user data or availability do: no snapshot of everything a page carries.
     */
    val version: Long = -1,
    /**
     * From collectPages: false when the list could not be read whole (an empty page short
     * of the server's total, or it changed through every try); [total] is then the server's.
     */
    val complete: Boolean = true,
)

/** What a whole-list read asks for: the most /v1/items sends in one request (5000 with sources), one consistent query. */
const val ITEMS_PAGE = 20000

/**
 * Pages of [page] from [fetch] (given the offset) until a short page or [ItemsResponse.total].
 * Offsets move when the list changes underneath (a scan adds or removes an episode between
 * two pages): one shifts across the boundary and comes twice, or is skipped. A change shows
 * as a different version (the server's items change counter): the read starts over (three
 * tries), and an item seen twice is kept once.
 */
suspend fun collectPages(page: Int, fetch: suspend (offset: Int) -> ItemsResponse): ItemsResponse {
    var out = mutableListOf<Item>()
    var total = 0
    var complete = false
    for (attempt in 0 until 3) {
        out = mutableListOf()
        var first = Long.MIN_VALUE
        var moved = false
        var stalled = false
        var offset = 0
        while (true) {
            val r = fetch(offset)
            // The version moves on any change, a removal plus an addition too (the total
            // alone stays the same then); an older server sends none: its total.
            val mark = if (r.version >= 0) r.version else r.total.toLong()
            if (offset == 0) { first = mark; total = r.total } else if (mark != first) { moved = true; break }
            out += r.items
            // Advance by what came, not by what was asked: the server may send fewer (its own
            // cap, lower with sources), and a short page is not the end then; the total is.
            offset += r.items.size
            if (out.size >= r.total) break
            if (r.items.isEmpty()) { stalled = true; break } // short of the total, nothing more: no progress
        }
        complete = !moved && !stalled
        if (complete || stalled) break // a stall would stall again
    }
    val unique = out.distinctBy { it.id }
    if (!complete) timber.log.Timber.w("items: read %d of %d; the list is incomplete", unique.size, total)
    return ItemsResponse(unique, if (complete) unique.size else maxOf(total, unique.size), complete = complete)
}

@Serializable
data class HomeResponse(val rows: List<HomeRow> = emptyList())

/** One horizontal row on Home. `key`: continue | recentEpisodes | recentMovies | series | movies. */
@Serializable
data class HomeRow(val key: String, val title: String = "", val items: List<Item> = emptyList())

@Serializable
data class UserData(
    val positionMs: Long = 0,
    val played: Boolean = false,
    val playCount: Int = 0,
    val isFavorite: Boolean = false,
    val lastPlayedAt: String? = null,
    /** The subtitle stream last chosen for this item; -1 = subtitles off, null = none saved. */
    val subtitleIndex: Int? = null,
    /** The audio stream last chosen for this item (the file's stream number), null = none saved. */
    val audioIndex: Int? = null,
)

@Serializable
data class TrickplayManifest(
    val intervalMs: Int = 10_000,
    val width: Int = 320,
    val height: Int = 180,
    val columns: Int = 10,
    val rows: Int = 10,
    val count: Int = 0,
    val sheets: Int = 0,
) {
    val perSheet: Int get() = columns * rows
    fun tileIndex(positionSec: Double): Int = ((positionSec * 1000) / intervalMs).toInt().coerceIn(0, (count - 1).coerceAtLeast(0))
    fun sheetOf(tile: Int): Int = tile / perSheet
    fun columnOf(tile: Int): Int = (tile % perSheet) % columns
    fun rowOf(tile: Int): Int = (tile % perSheet) / columns
}

/**
 * A film's page ([RoxyApi.filmPage]). [similar] and [details] are null when TMDB or AniList
 * was not asked for them yet: each is asked for by its own address, which waits.
 */
@Serializable
data class FilmPage(val item: Item, val partOf: List<Item> = emptyList(), val similar: List<DiscoverItem>? = null, val extras: List<Item> = emptyList(), val details: ItemDetails? = null)

/**
 * A series' page ([RoxyApi.seriesPage]). [similar], [details] and [discover] are null when
 * TMDB or AniList was not asked for them yet, and [discover] for a series TMDB does not know
 * (its names and seasons from .nfo files): there is nothing to ask for then.
 */
@Serializable
data class SeriesPage(
    val item: Item,
    val seasons: List<Item> = emptyList(),
    val sections: List<Section> = emptyList(),
    /** How many episodes each season has, by its id. */
    val counts: Map<String, Int> = emptyMap(),
    /** What Play plays; null: nothing can. */
    val next: Item? = null,
    val episodes: SeasonEpisodes = SeasonEpisodes(),
    val related: List<RelatedEntry> = emptyList(),
    val partOf: List<Item> = emptyList(),
    val extras: List<Item> = emptyList(),
    val similar: List<DiscoverItem>? = null,
    val details: ItemDetails? = null,
    /** The title as Discover has it: the seasons the library lacks, the request. */
    val discover: DiscoverDetail? = null,
)

/** The episodes under [parent]: a season, the series itself ([recursive]: one without seasons), or the film a film's entry of the season list shows. Fewer [items] than [total]: read the list by itself. */
@Serializable
data class SeasonEpisodes(val parent: String = "", val recursive: Boolean = false, val items: List<Item> = emptyList(), val total: Int = 0)

/** The page of a title on Discover ([RoxyApi.discoverPage]). [films] (an anime series') and [details] are null when they were not asked for yet. */
@Serializable
data class DiscoverTitlePage(val title: DiscoverDetail, val films: DiscoverFilms? = null, val details: ItemDetails? = null)

@Serializable
data class RelatedResponse(val related: List<RelatedEntry> = emptyList(), val partOf: List<Item> = emptyList())

@Serializable
data class SectionsResponse(val sections: List<Section> = emptyList())

@Serializable
data class NextResponse(val item: Item? = null)

/** One entry of a series' season list (see [RoxyApi.sections]). */
@Serializable
data class Section(
    /** season | specials | movie */
    val kind: String,
    val title: String = "",
    /** The season whose episodes it shows (for specials, the Specials season, narrowed to [episodeIds]). */
    val seasonId: String? = null,
    val episodeIds: List<String> = emptyList(),
    /** A film: the entry's one row. */
    val item: Item? = null,
    val episodes: Int = 0,
    val year: Int? = null,
)

@Serializable
data class RelatedEntry(
    /** movie | ova | special | side_story | spin_off | alternative | summary | sequel | prequel | parent | other */
    val relation: String = "other",
    val provider: String = "",
    val providerId: String = "",
    val title: String = "",
    val format: String? = null,
    val year: Int? = null,
    val episodes: Int? = null,
    val inLibrary: Boolean = false,
    val item: Item? = null,
    /** The provider's poster, for titles the library does not hold. */
    val posterUrl: String? = null,
) {
    val key: String get() = "$provider:$providerId"
    val label: String get() = when (relation) {
        "movie" -> "Movie"
        "ova" -> "OVA"
        "special" -> "Special"
        "side_story" -> "Side story"
        "spin_off" -> "Spin-off"
        "alternative" -> "Alternative"
        "summary" -> "Recap"
        "sequel" -> "Sequel"
        "prequel" -> "Prequel"
        else -> "Related"
    }
}

/** GET /v1/search. [why], by a title's id: what found it, when its name does not say. [corrected]: the words as they were read, "" when that is as typed. */
@Serializable
data class SearchFound(
    val titles: List<Item> = emptyList(), val episodes: List<Item> = emptyList(),
    val why: Map<String, FoundBy> = emptyMap(), val corrected: String = "",
) {
    val isEmpty: Boolean get() = titles.isEmpty() && episodes.isEmpty()
}

/** `otherName` | `character` | `person`, and the name that was found. */
@Serializable
data class FoundBy(val by: String = "", val text: String = "")

@Serializable
data class Item(
    val id: String,
    val type: String,
    val title: String = "",
    val sortTitle: String? = null,
    val parentId: String? = null,
    val seriesId: String? = null,
    val seriesTitle: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    val tagline: String? = null,
    val genres: List<String> = emptyList(),
    /** Content descriptors ("Sexual Content", "Violence"); on series and movies only. */
    val advisories: List<String> = emptyList(),
    val communityRating: Double? = null,
    /** How many ratings [communityRating] comes from; null when the server does not know. */
    val ratingCount: Int? = null,
    val officialRating: String? = null,
    val premiered: String? = null,
    val airDate: String? = null,
    val status: String? = null,
    val studio: String? = null,
    /** Series: seasons the provider knows (specials excluded); the library may hold fewer. */
    val seasonCount: Int? = null,
    /** Series: linked movies / OVAs / side stories, so the title page knows to show the tab at once. */
    val relatedCount: Int = 0,
    val indexAired: Int? = null,
    val seasonAired: Int? = null,
    /** An extra (type "extra"): trailer, featurette, behindthescenes, deleted, interview, scene, short, clip, theme or extra. */
    val extraType: String? = null,
    val indexAbsolute: Int? = null,
    /**
     * An episode's place in the order its series is watched in: the season list read from
     * the top, so the OVAs that came out between two seasons sit between them. The server
     * gives it; a show's episodes sorted by it are in the order "next episode" follows
     * (see [tv.roxy.tv.ui.inPlayOrder]). Null from a server that does not give one.
     */
    val watchOrder: Long? = null,
    val runtimeMs: Long? = null,
    val dateCreated: String? = null,
    /** Placeholder from provider metadata (no file). */
    val isVirtual: Boolean = false,
    val hasMedia: Boolean = true,
    /** available | missing | unaired (episodes and movies). */
    val availability: String? = null,
    /** poster | backdrop | logo | thumb -> relative URL. Absent key = no image. */
    val images: Map<String, String> = emptyMap(),
    /** tmdb | tvdb | imdb | anilist | mal -> id (series and movies). */
    val providerIds: Map<String, String> = emptyMap(),
    /** Distinct audio languages across the title's media (series and movies), for "Dub | Sub". */
    val audioLanguages: List<String> = emptyList(),
    /** Matched on AniList (series, movies, and episodes via their series): use Dub / Sub wording. */
    val isAnime: Boolean = false,
    val userData: UserData? = null,
    val mediaSources: List<Item.Source> = emptyList(),
) {
    @Serializable
    data class Source(
        val id: String,
        val container: String? = null,
        /** File size in bytes (what a download will take). */
        val size: Long = 0,
        val durationMs: Long? = null,
        val isPrimary: Boolean = false,
        val streams: List<MediaStream> = emptyList(),
        val attachments: List<Attachment> = emptyList(),
        val segments: List<MediaSegment> = emptyList(),
        /** See [MediaSource.incomplete], [MediaSource.playableMs]. */
        val incomplete: Boolean = false,
        val playableMs: Long? = null,
        /** See [MediaSource.chapters]. */
        val chapters: List<Chapter> = emptyList(),
    ) {
        /** The same file as `/v1/sources/{id}` answers it: the server fills both from one read. */
        fun asMediaSource() = MediaSource(id, container, size, durationMs, streams, attachments, segments, incomplete, playableMs, chapters)
    }

    val isPlayable: Boolean get() = hasMedia && availability != "missing" && availability != "unaired"
    val isEpisode: Boolean get() = type == "episode"
    val isSeries: Boolean get() = type == "series"
    val isMovie: Boolean get() = type == "movie"
    val isSeason: Boolean get() = type == "season"

    val primarySource: Source? get() = mediaSources.firstOrNull { it.isPrimary } ?: mediaSources.firstOrNull()

    /** A public page for the title, for sharing: TMDB first, then AniList, then IMDb. */
    val shareUrl: String?
        get() {
            providerIds["tmdb"]?.let { return "https://www.themoviedb.org/${if (isMovie) "movie" else "tv"}/$it" }
            providerIds["anilist"]?.let { return "https://anilist.co/anime/$it" }
            providerIds["imdb"]?.let { return "https://www.imdb.com/title/$it/" }
            return null
        }

    /** "S01E03" for episodes ("S01" when the episode number is unknown, "E03" when the season is), "" otherwise. */
    val episodeCode: String
        get() {
            if (!isEpisode) return ""
            val e = indexAired ?: indexAbsolute
            return seasonAired?.let { "S%02d".format(it) }.orEmpty() + e?.let { "E%02d".format(it) }.orEmpty()
        }

    /** Whole minutes, rounded; null when unknown or under half a minute. */
    val runtimeMinutes: Long?
        get() = runtimeMs?.takeIf { it > 0 }?.let { (it + 30_000) / 60_000 }?.takeIf { it > 0 }

    /** Episode: "Series - S01E03 - Title"; others: title. */
    val displayLabel: String
        get() = if (isEpisode) listOfNotNull(seriesTitle, episodeCode, title).filter { it.isNotEmpty() }.joinToString(" - ") else title

    /**
     * The red bar under a thumbnail (Netflix): 0..1 of the runtime when there is a
     * resumable position, a full bar once the episode counts as watched, null otherwise.
     */
    val progressFraction: Float?
        get() {
            val ud = userData ?: return null
            val len = runtimeMs ?: primarySource?.durationMs
            if (ud.positionMs > 0 && len != null && len > 0) return (ud.positionMs.toFloat() / len.toFloat()).coerceIn(0f, 1f)
            return if (ud.played) 1f else null
        }

    /**
     * Watched with nothing to resume: the dimmed still, the replay badge, "Watched". A
     * watched episode that has a position again is a rewatch under way (the server keeps
     * it in Continue Watching), so it shows as in progress: the bar and "Nm left".
     */
    val isWatched: Boolean
        get() = userData?.played == true && (userData?.positionMs ?: 0L) <= 0L
}

@Serializable
data class MediaSource(
    val id: String,
    val container: String? = null,
    /** File size in bytes. */
    val size: Long = 0,
    val durationMs: Long? = null,
    val streams: List<MediaStream> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val segments: List<MediaSegment> = emptyList(),
    /** The file ends before its own header says (a cut or unfinished copy): it plays [playableMs], not [durationMs]. */
    val incomplete: Boolean = false,
    /** With [incomplete]: how far the file plays. */
    val playableMs: Long? = null,
    /** The file's own chapters, in order: two or more, or none. Sent with one item or one source, never in a list. */
    val chapters: List<Chapter> = emptyList(),
)

/** A chapter of a file: where it starts and its title, "" when the file gives none (see [tv.roxy.tv.player.Chapters]). */
@Serializable
data class Chapter(val startMs: Long, val title: String = "")

/** A skippable range: intro | outro | recap | preview. */
@Serializable
data class MediaSegment(val type: String, val startMs: Long, val endMs: Long, val origin: String? = null) {
    val startSec: Double get() = startMs / 1000.0
    val endSec: Double get() = endMs / 1000.0
    val label: String get() = when (type) { "intro" -> "Skip intro"; "outro" -> "Skip outro"; "recap" -> "Skip recap"; "preview" -> "Skip preview"; else -> "Skip" }
}

@Serializable
data class MediaStream(
    val index: Int = 0,
    val type: String,
    val codec: String = "",
    val profile: String? = null,
    val bitDepth: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    /** The picture's size as shown: [width] stretched by the shape of its pixels (a DVD's 720x480 at 10:11 is 655x480) and turned by its rotation; 0 from a server (or a probe) that does not say. */
    val displayWidth: Int = 0,
    val displayHeight: Int = 0,
    val rangeType: String? = null,
    /** How the picture is encoded for light, in ffmpeg's words (smpte2084 = HDR10's, arib-std-b67 = HLG's); for Dolby Vision, the picture underneath. */
    val colorTransfer: String? = null,
    /** The Dolby Vision profile (5: nothing but Dolby Vision; 7, 8: an HDR10 or HLG picture underneath); 0 when it is not Dolby Vision. */
    val dvProfile: Int = 0,
    val language: String? = null,
    val detectedLanguage: String? = null,
    val title: String? = null,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val isExternal: Boolean = false,
    /** An audio track's channels (6 = 5.1); 0 when the server does not say. */
    val channels: Int = 0,
    /** An audio track's sample rate in Hz; 0 when the server does not say. */
    val sampleRate: Int = 0,
    /** A video's field order, ffprobe's: tt, bb, tb, bt for an interlaced picture, progressive; null when not known. */
    val fieldOrder: String? = null,
    /** The rate a display should be set to for this video, worked out by the server (23.976 for a file whose header says 23.81); null when not known. */
    val displayRate: Double? = null,
    /** The frames come at no one standard rate (a mixed-rate file): no display rate should be asked for. */
    val variableRate: Boolean = false,
) {
    /** The picture's size as shown ([displayWidth] by [displayHeight]); the stored size when the server does not say. */
    val shownSize: Pair<Int, Int>
        get() = if (displayWidth > 0 && displayHeight > 0) displayWidth to displayHeight else width to height
}

@Serializable
data class Attachment(val index: Int = 0, val filename: String = "", val mime: String? = null)

/** How long a video took to start on this device, and where the time went (POST /v1/diagnostics/start; player/StartTimeline.kt). */
@Serializable
data class StartReport(
    val itemId: String, val way: String, val via: String, val device: String, val resumeSec: Int,
    val factsMs: Long? = null, val fontsMs: Long? = null, val loadMs: Long? = null, val loadedMs: Long? = null, val playingMs: Long? = null,
    /** The start failed: the refusal's code ("conversions_full"), else the app's own word ("http 503", "away"). */
    val failed: String? = null,
    /** The refusal's reference, so the owner finds this report beside the server's "play refused" line. */
    val ref: String? = null,
)

/** A font a file carries, by its content (GET /v1/sources/{id}/fonts). */
@Serializable
data class FontFile(val index: Int = 0, val filename: String = "", val size: Long = 0, val sha256: String = "")

@Serializable
data class FontsResponse(val fonts: List<FontFile> = emptyList())

/** A TMDB title on Discover, with what the library and the request list know about it. */
@Serializable
data class DiscoverItem(
    val tmdbId: Int,
    val type: String, // tv | movie
    val title: String = "",
    val year: Int? = null,
    val overview: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val isAnime: Boolean = false,
    /** The role, on a person's credits. */
    val character: String = "",
    val libraryItemId: String? = null,
    /** pending | sent | failed when someone asked for it. */
    val requestStatus: String? = null,
    /** What Sonarr / Radarr are doing with the request (null before it reached them). */
    val download: DownloadStatus? = null,
) {
    val isMovie: Boolean get() = type == "movie"
    val inLibrary: Boolean get() = !libraryItemId.isNullOrEmpty()
}

/**
 * A request's download status from the server's tracker. [state]: searching | notFound |
 * waiting | queued | downloading | stalled | importing | attention | failed | complete.
 */
@Serializable
data class DownloadStatus(
    /** The server's state as sent; read [state], which corrects a premature "complete". */
    @SerialName("state") val rawState: String = "",
    val progress: Double = 0.0,
    val timeLeftSec: Int = 0,
    /** Sonarr's / Radarr's own words when something is wrong. */
    val message: String? = null,
    val have: Int = 0,
    val wanted: Int = 0,
    val upcoming: Int = 0,
    val nextAir: String? = null,
    val lastSearch: String? = null,
    val groups: List<DownloadGroup> = emptyList(),
    val canSearch: Boolean = false,
    val canRetry: Boolean = false,
    /** When the server last looked; open episode lists reload when it changes. */
    val updatedAt: String? = null,
    /** Every requested episode still missing, each with its own state. */
    val episodes: List<EpisodeDownload> = emptyList(),
    /** waiting: "airing", "release" (not out at all) or "digital" (in cinemas, waiting for the digital release). */
    val waitingFor: String? = null,
    /** The server's own "an admin should look" flag (older servers leave it out). */
    @SerialName("isProblem") val serverProblem: Boolean = false,
) {
    /**
     * The state to show. "complete" with nothing had, wanted or upcoming means Sonarr has not
     * listed the episodes yet (older servers said "complete" then): treat it as searching.
     */
    val state: String get() = if (rawState == "complete" && wanted == 0 && have == 0 && upcoming == 0) "searching" else rawState
    /** Episodes in the download client right now (downloading, stalled, importing, queued). */
    val activeEpisodes: List<EpisodeDownload> get() = episodes.filter { it.state in setOf("downloading", "stalled", "importing", "queued") }
    /** Something is moving in the download client (a ring on the poster). */
    val isMoving: Boolean get() = state in setOf("downloading", "stalled", "importing")
    /** Worth refreshing every few seconds. */
    val isActive: Boolean get() = state in setOf("downloading", "importing", "queued", "searching", "stalled")
    /** Something an admin can fix by trying another release. */
    val isProblem: Boolean get() = serverProblem || state in setOf("failed", "attention", "stalled")
}

@Serializable
data class DownloadGroup(val state: String, val label: String = "", val count: Int = 0, val progress: Double = 0.0, val timeLeftSec: Int = 0, val message: String? = null)

@Serializable
data class DiscoverEpisode(val number: Int, val title: String = "", val overview: String? = null, val airDate: String? = null, val still: String? = null, val have: Boolean = false, val requested: Boolean = false, val download: EpisodeDownload? = null)

/** One requested episode's own download state (see [DownloadStatus.state] for the values). */
@Serializable
data class EpisodeDownload(
    val season: Int = 0, val episode: Int = 0, val state: String = "", val progress: Double = 0.0, val timeLeftSec: Int = 0,
    val message: String? = null, val airDate: String? = null,
    /** The server's rules: not downloading, not being searched, not searched a moment ago. */
    val canSearch: Boolean = false,
    /** Failed, unimportable, or stalled long enough to be worth replacing. */
    val canRetry: Boolean = false,
)

@Serializable
private data class EpisodeCodes(val episodes: List<String> = emptyList())

@Serializable
private data class SearchBody(val episodes: List<String> = emptyList(), val seasons: List<Int> = emptyList())

@Serializable
data class DiscoverEpisodesResponse(val episodes: List<DiscoverEpisode> = emptyList())

@Serializable
data class DiscoverRow(val key: String, val title: String = "", val items: List<DiscoverItem> = emptyList())

@Serializable
data class DiscoverResponse(val rows: List<DiscoverRow> = emptyList(), val requestsEnabled: Map<String, Boolean> = emptyMap())

@Serializable
data class DiscoverItemsResponse(val items: List<DiscoverItem> = emptyList())

@Serializable
data class RequestRow(
    val id: String,
    /** Who asked: named to them and to admins only, the two who may remove it. */
    val userId: String = "",
    val type: String = "",
    val tmdbId: Int = 0,
    val title: String = "",
    val year: Int? = null,
    val userName: String = "",
    val status: String = "pending",
    val error: String? = null,
    val createdAt: String = "",
    val seasons: List<Int> = emptyList(),
)

/** The Discover title page: a [DiscoverItem]'s fields plus the longer facts. */
@Serializable
data class DiscoverDetail(
    val tmdbId: Int,
    val type: String,
    val title: String = "",
    val year: Int? = null,
    val overview: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val isAnime: Boolean = false,
    val libraryItemId: String? = null,
    val requestStatus: String? = null,
    val tagline: String? = null,
    val status: String? = null,
    val seasonCount: Int = 0,
    val episodes: Int = 0,
    val runtimeMinutes: Int = 0,
    val networks: List<String> = emptyList(),
    val tvdbId: Int = 0,
    val imdbId: String? = null,
    val request: RequestRow? = null,
    val requestsEnabled: Boolean = false,
    val seasons: List<DiscoverSeason> = emptyList(),
    val download: DownloadStatus? = null,
    /** TMDB logo art (English or language-less), drawn over the banner. */
    val logo: String? = null,
    /** US age rating (TV-14, PG-13). */
    val officialRating: String? = null,
    /** The vertical banner (TMDB's poster with no words on it, the server's copy): a server address, asked at its width. The phone's banner only. */
    val hero: String? = null,
    /** These facts are hours old and are being read again: shown as they are, and asked for once more behind them ([RoxyApi.discoverDetail] waits for the new ones). */
    val stale: Boolean = false,
) {
    val isMovie: Boolean get() = type == "movie"
    val inLibrary: Boolean get() = !libraryItemId.isNullOrEmpty()
    /** Seasons with something still to fetch (not complete in the library, not requested). */
    val missingSeasons: List<DiscoverSeason> get() = seasons.filter { !it.special && !it.complete && !it.requested }
}

@Serializable
private data class DiscoverRequestBody(
    val type: String, val tmdbId: Int, val seasons: List<Int> = emptyList(), val episodes: List<String> = emptyList(),
    val films: List<Int> = emptyList(),
)

/** One film of an anime series on its Discover page. Where it sits and what may be done with it are the server's word. */
@Serializable
data class DiscoverFilm(
    val anilistId: Int = 0,
    /** Null: TMDB's film could not be told for certain, so it cannot be requested. */
    val tmdbId: Int? = null,
    val title: String = "",
    val year: Int? = null,
    val date: String? = null,
    val poster: String? = null,
    /** The season number the film is shown after; 0 before the first; -1 under "More films". */
    val afterSeason: Int = -1,
    val eligible: Boolean = false,
    /** Why the film is only listed ("Side story", "After the latest season"). */
    val note: String? = null,
    val libraryItemId: String? = null,
    val requestStatus: String? = null,
    val inRadarr: Boolean = false,
    /** The page's main Request brings this film. */
    val withRequest: Boolean = false,
)

@Serializable
data class DiscoverFilms(
    val films: List<DiscoverFilm> = emptyList(),
    /** The series' request brings films between its seasons as they are announced. */
    val auto: Boolean = false,
    val requestsEnabled: Boolean = false,
)

/** One season on a Discover title page, with what the library holds and whether it is requested. */
@Serializable
data class DiscoverSeason(
    val number: Int,
    val name: String = "",
    val episodes: Int = 0,
    val airDate: String? = null,
    val poster: String? = null,
    val have: Int = 0,
    val known: Int = 0,
    val requested: Boolean = false,
    /** TMDB season 0: requested one episode at a time. */
    val special: Boolean = false,
) {
    val complete: Boolean get() = episodes > 0 && have >= episodes
    /** Not out yet: no air date (announced) or one still to come ("2027" counts as to come). */
    val notOut: Boolean get() = airDate.isNullOrBlank() || java.time.LocalDate.now().toString().let { today -> airDate >= today || today.startsWith(airDate) }
    val partial: Boolean get() = have > 0 && !complete
}

/** The Discover filter bar. Defaults mean "no filter": the curated rows show instead of a grid. */
@Serializable
data class BrowseFilters(
    val type: String = "tv",        // tv | movie
    val sort: String = "popular",   // popular | top | newest | oldest | votes
    val anime: Boolean = false,
    val genres: List<Int> = emptyList(),
    val language: String = "",      // ISO 639-1 original language
    val yearFrom: Int = 0,
    val yearTo: Int = 0,
    val minRating: Double = 0.0,
    val status: String = "",        // tv: airing | ended
    /** The user touched the bar or applied the sheet: show the grid even with default values. */
    val browsing: Boolean = false,
) {
    /** Show the filtered grid instead of the curated rows? */
    val isActive: Boolean get() = browsing || sort != "popular" || anime || genres.isNotEmpty() || language.isNotEmpty() || yearFrom > 0 || yearTo > 0 || minRating > 0 || status.isNotEmpty()
    val count: Int get() = listOf(anime, genres.isNotEmpty(), language.isNotEmpty(), yearFrom > 0 || yearTo > 0, minRating > 0, status.isNotEmpty()).count { it }
}

@Serializable
data class BrowseResult(val items: List<DiscoverItem> = emptyList(), val page: Int = 1, val totalPages: Int = 1)

@Serializable
data class Genre(val id: Int, val name: String)

@Serializable
data class GenresResponse(val genres: List<Genre> = emptyList())

/** One arr server's connection and defaults. */
@Serializable
data class ArrConfig(
    val url: String = "",
    val apiKey: String = "",
    val rootFolder: String = "",
    val qualityProfileId: Int = 0,
    val animeRootFolder: String = "",
    val animeQualityProfileId: Int = 0,
    /** Sonarr: older anime (first aired before 2010, ended); 0 = the anime profile. */
    val oldAnimeQualityProfileId: Int = 0,
    val animeSeriesType: String = "",
    val tags: List<Int> = emptyList(),
    val animeTags: List<Int> = emptyList(),
    val seasonFolders: Boolean? = null,
    val minimumAvailability: String = "",
    val searchOnAdd: Boolean? = null,
    val externalUrl: String = "",
)

@Serializable
data class RemoteCommand(val type: String, val itemId: String = "", val positionMs: Long = 0, val seconds: Int = 0, val from: String = "", val fromStart: Boolean = false, val handoff: String = "")

@Serializable
private data class RemoteCommandBody(val command: RemoteCommand)

@Serializable
data class RemoteNow(val itemId: String = "", val title: String = "", val positionMs: Long = 0, val paused: Boolean = false, val seq: Long = 0, val handoff: String = "", val handoffError: String = "")

@Serializable
data class RemotePlayer(val deviceId: String, val name: String = "", val client: String = "", val nowPlaying: RemoteNow? = null, val caps: List<String> = emptyList())

@Serializable
private data class RemotePlayers(val players: List<RemotePlayer> = emptyList())

@Serializable
data class ArtCandidate(val source: String = "", val url: String = "", val preview: String = "", val lang: String = "", val width: Int = 0, val height: Int = 0, val score: Double = 0.0, val selected: Boolean = false)

@Serializable
data class ArtCandidates(val candidates: List<ArtCandidate> = emptyList())

@Serializable
private data class ImageUrlBody(val url: String)

@Serializable
private data class AddressList(val addresses: List<String>)

/**
 * The server's other addresses. [advertised] is its home address ("" when not set);
 * [fromEnvironment] means the list is fixed where the server is started; [checks] come
 * with a save: what asking each address "are you this server?" came to.
 */
@Serializable
data class AddressSettings(
    val advertised: String = "", val addresses: List<String> = emptyList(), val fromEnvironment: Boolean = false,
    val checks: List<AddressCheck> = emptyList(),
)

/** [state]: ok, notRoxy (something else answered) or unreachable (nothing answered from where the server runs). */
@Serializable
data class AddressCheck(val address: String = "", val state: String = "")

@Serializable
data class FanartSettings(val apiKey: String = "", val enabled: Boolean = false)

/** `/v1/settings/trakt`: the key episode comments are read with. [clientId] comes back masked. */
@Serializable
data class TraktSettings(val clientId: String = "", val enabled: Boolean = false)

/** The server's transcoding encoder: [hwAccel] is the saved choice, [encoder] what runs now. */
@Serializable
/** [lastScanError]: one line per library the last full scan failed on (`library "Name": reason`), until a clean scan. */
data class LibraryManage(val scanning: Boolean = false, val lastScanAt: String? = null, val lastScanError: String? = null, val queue: Int = 0, val titles: List<LibraryTitle> = emptyList())

@Serializable
data class LibraryTitle(
    val id: String,
    val type: String = "series",
    val title: String = "",
    val year: Int? = null,
    val matched: Boolean = false,
    val locked: Boolean = false,
    val providerIds: Map<String, String> = emptyMap(),
    /** Relative poster URL (/v1/items/{id}/images/poster?v=...), when the title has one. */
    val poster: String? = null,
)

@Serializable
data class MatchCandidate(val provider: String = "tmdb", val id: String = "", val title: String = "", val year: Int? = null, val overview: String? = null, val poster: String? = null)

@Serializable
data class IdentifyResults(val candidates: List<MatchCandidate>? = null, val query: String = "")

@Serializable
private data class ScanMode(val mode: String)

@Serializable
data class SetupStatus(
    val required: Boolean = false, val allowed: Boolean = false, val tmdb: Boolean = false, val serverName: String = "",
    /** Setup asks for the server's setup code: it is in the server's log from when it started, and in setup-code.txt in its data folder. */
    val code: Boolean = false,
)

@Serializable
private data class SetupAdmin(val name: String, val password: String, val device: String, val deviceId: String, val version: String, val code: String = "")

@Serializable
data class TmdbSettings(val set: Boolean = false, val source: String = "")

@Serializable
private data class TmdbKey(val key: String)

@Serializable
data class ServerUser(val id: String, val name: String = "", val role: String = "requester", val isDisabled: Boolean = false, val isYou: Boolean = false, val createdAt: String = "")

@Serializable
private data class UsersResponse(val users: List<ServerUser> = emptyList())

/** Only the non-null fields are sent (explicitNulls = false). */
@Serializable
private data class UserEdit(val name: String? = null, val password: String? = null, val role: String? = null, val disabled: Boolean? = null)

@Serializable
private data class DeclineBody(val reason: String)

@Serializable
data class AdminRequest(
    val id: String,
    val type: String = "",
    val tmdbId: Int = 0,
    val title: String = "",
    val year: Int? = null,
    val userName: String = "",
    val status: String = "pending",
    val seasons: List<Int> = emptyList(),
    val episodes: List<String> = emptyList(),
    val error: String? = null,
    val createdAt: String = "",
    val poster: String? = null,
    val download: DownloadStatus? = null,
)

@Serializable
private data class AdminRequestsResponse(val requests: List<AdminRequest> = emptyList(), val waiting: Int = 0)

@Serializable
data class MediaFolder(
    val id: Long = 0,
    val name: String = "",
    val kind: String = "series",
    val root: String = "",
    val animeMode: Boolean = false,
    val series: Int = 0,
    val movies: Int = 0,
    val files: Int = 0,
    val reachable: Boolean = true,
)

@Serializable
private data class MediaFoldersResponse(val libraries: List<MediaFolder> = emptyList())

@Serializable
data class FolderEntry(val name: String = "", val path: String = "", val videos: Int = 0, val skip: String = "")

@Serializable
data class FolderListing(val path: String = "", val parent: String? = null, val dirs: List<FolderEntry> = emptyList(), val videos: Int = 0)

@Serializable
private data class FolderEdit(val path: String, val name: String, val kind: String, val anime: Boolean)

@Serializable
private data class PasswordChange(val current: String, val new: String)

@Serializable
data class MediaTokenResponse(val token: String = "", val expiresAt: String = "")

/** What Library > Refresh redoes. */
data class RefreshParts(val metadata: Boolean = true, val images: Boolean = false, val trickplay: Boolean = false, val segments: Boolean = false) {
    val any: Boolean get() = metadata || images || trickplay || segments
}

@Serializable
private data class RefreshRequest(val ids: List<String>, val all: Boolean, val metadata: Boolean, val images: Boolean, val trickplay: Boolean, val segments: Boolean)

@Serializable
private data class IdentifyChoice(val provider: String, val id: String)

/** Hand-entered details (no defaults, so every field is sent). */
@Serializable
data class MetadataEdit(val title: String, val year: Int?, val overview: String, val genres: List<String>, val studio: String, val premiered: String, val locked: Boolean)

@Serializable
data class TranscodingSettings(val hwAccel: String = "auto", val encoder: String = "", val options: List<EncoderOption> = emptyList())

@Serializable
data class EncoderOption(val id: String, val label: String, val available: Boolean = false, val suggested: String? = null)

@Serializable
data class TranscodingChoice(val hwAccel: String)

@Serializable
data class ArrSettings(val sonarr: ArrConfig = ArrConfig(), val radarr: ArrConfig = ArrConfig())

@Serializable
data class ArrSettingsResponse(val sonarr: ArrConfig = ArrConfig(), val radarr: ArrConfig = ArrConfig(), val requestsEnabled: Map<String, Boolean> = emptyMap())

@Serializable
data class ArrNamed(
    val id: Int = 0, val name: String = "", val label: String = "", val path: String = "", val freeSpace: Long = 0,
    /** Root folders: the Roxy library that reads it; roxyMatch "yes" | "maybe" | "" (Roxy doesn't read it). */
    val roxy: String = "", val roxyMatch: String = "",
)

@Serializable
data class ArrProbe(val version: String = "", val appName: String = "", val supported: Boolean = true, val note: String? = null, val rootFolders: List<ArrNamed> = emptyList(), val qualityProfiles: List<ArrNamed> = emptyList(), val tags: List<ArrNamed> = emptyList())

@Serializable
private data class ArrTestBody(val kind: String, val url: String, val apiKey: String)

@Serializable
data class LegalDoc(val doc: String = "", val title: String = "", val version: String = "", val body: String = "")

@Serializable
data class LegalStatus(val version: String = "", val accepted: Boolean = false, val acceptedVersion: String = "")

@Serializable
private data class VersionBody(val version: String)

@Serializable
data class ApiKeyRow(val id: String, val name: String = "", val createdAt: String = "")

@Serializable
data class ApiKeysResponse(val keys: List<ApiKeyRow> = emptyList())

@Serializable
data class ApiKeyCreated(val id: String, val name: String = "", val token: String = "")

@Serializable
private data class NameBody(val name: String)

/** One Sonarr / Radarr notification the server received and what it did. */
@Serializable
data class WebhookEvent(val id: Long = 0, val at: String = "", val source: String = "", val eventType: String = "", val title: String = "", val path: String = "", val result: String = "")

@Serializable
data class WebhookEventsResponse(val events: List<WebhookEvent> = emptyList())

@Serializable
private data class ProgressRequest(val itemId: String, val positionMs: Long, val audioIndex: Int? = null, val subtitleIndex: Int? = null, val at: Long? = null, val ageMs: Long? = null, val sourceId: String? = null, val durationMs: Long? = null,
    /** What the viewing knew of the item's watched state when it began (offline audit OA-1). */
    val knewPlayed: Boolean? = null, val sourceSize: Long? = null)

/**
 * Subtitle tracks as mpv will number them (1..N in container order; embedded first,
 * sidecars after, the order `--sub-auto` uses), paired with the server's sniffed language.
 * Works on a live source or on a downloaded item's snapshot.
 */
fun subtitleInfos(streams: List<MediaStream>): List<SubtitleInfo> {
    var n = 0
    return streams.filter { it.type == "subtitle" }.map { s ->
        n += 1
        SubtitleInfo(mpvId = n, index = s.index, codec = s.codec, language = s.language, detectedLanguage = s.detectedLanguage, title = s.title.orEmpty(), isExternal = s.isExternal, isForced = s.isForced, isHearingImpaired = s.isHearingImpaired)
    }
}

/** A subtitle track as the player sees it, with the server's sniffed language. */
data class SubtitleInfo(
    val mpvId: Int,
    val index: Int,
    val codec: String,
    val language: String?,
    val detectedLanguage: String?,
    val title: String,
    val isExternal: Boolean,
    /** Flagged forced in the container (a signs & songs track, to the player's track kinds). */
    val isForced: Boolean = false,
    /** For the deaf and hard of hearing (sound cues written out): a file named `.hi`, `.sdh` or `.cc`, or flagged so in the container. */
    val isHearingImpaired: Boolean = false,
) {
    /** The language to trust: sniffed text beats the container tag. */
    val effectiveLanguage: String get() = (detectedLanguage ?: language).orEmpty().lowercase()
}

/** Playable summary of an item: label, stream lines for the episode list, direct-play URL. */
data class Episode(
    val id: String,
    val title: String,
    val videoLine: String,
    val tracksLine: String,
    val streamUrl: String,
    val hasAss: Boolean,
    val isHi10p: Boolean,
)
