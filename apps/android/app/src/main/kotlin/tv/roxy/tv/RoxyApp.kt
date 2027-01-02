package tv.roxy.tv

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import timber.log.Timber
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Updates
import tv.roxy.tv.data.ItemCache
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.RemotePlay
import tv.roxy.tv.data.downloads.Downloads
import java.io.File

class RoxyApp : Application(), SingletonImageLoader.Factory {

    /**
     * Process-wide scope for work that must outlive an activity (final progress report, logout).
     * A failure in one launch is logged, never fatal: a server restart mid-call must not crash the app.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t -> Timber.e(t, "uncaught in app scope") })

    /** What the profiles searched the music for on this phone (music/RecentSearches.kt). */
    val searched by lazy { tv.roxy.tv.music.SearchedMusic(tv.roxy.tv.music.RecentSearches(File(filesDir, "recent-searches")), musicPlayer.now, profile = { prefs.session.value.profileId }, scope = scope) }

    lateinit var prefs: Prefs
        private set

    lateinit var api: RoxyApi
        private set

    /** Offline downloads: the index, the files and the queue (see data/downloads). */
    lateinit var downloads: Downloads
        private set

    /** App updates published on the server (bar above the nav, install through the system). */
    lateinit var updates: Updates
        private set

    /** Whether Roxy Server is answering (the "Can't reach Roxy" banner, reloads when it is back). */
    lateinit var server: tv.roxy.tv.data.ServerStatus
        private set

    /** Saves made in passing that the server did not take (a heart, the Watchlist, a watched mark): the shells say them (data/SaveFailures.kt). */
    val saveFailures = tv.roxy.tv.data.SaveFailures()

    /** Items the lists have shown, so a detail page can draw its header before its own fetch lands. */
    val items = ItemCache()

    /** The manga side: its places, its pages' files, its last answers (manga/MangaReading.kt). */
    val manga by lazy { tv.roxy.tv.manga.MangaReading(this, api) { prefs.session.value.profileId } }

    /** Pictures fetched before the page that draws them asks (ui/PicturesAhead.kt). */
    internal val picturesAhead by lazy { tv.roxy.tv.ui.PicturesAhead(this) }

    /** What the phone's music pages read last (ui/phone/music/MusicLastRead.kt). */
    val musicLastRead = tv.roxy.tv.ui.phone.music.MusicLastRead()

    /** The pages of films, series, Discover's titles and albums, read before they are opened (ui/Pages.kt, ui/PagesAhead.kt). */
    val pages by lazy {
        tv.roxy.tv.ui.Pages(
            api, items, scope,
            draw = if (isTelevision(this)) tv.roxy.tv.ui.tv.TvPagePictures(api) { androidx.compose.ui.unit.Density(tvDensity(this)) }
            else tv.roxy.tv.ui.phone.PhonePagePictures(api, { resources.displayMetrics }, kept = { keptSongs.extras?.cover(it) }),
            toDisk = picturesAhead::toDisk, toMemory = picturesAhead::toMemory,
            profile = { prefs.session.value.profileId },
            readAlbum = ::readAlbum,
        )
    }

    /** An album as the server has it now; one kept on this phone whole follows it (a song added to the album, one gone). */
    private suspend fun readAlbum(id: String): tv.roxy.tv.api.AlbumDetail {
        val key = tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_ALBUM, id)
        val ticket = keptGroups.asking(key)
        return api.music.album(id).also { keptGroups.seen(key, tv.roxy.tv.music.GroupRead(it.album.title, listOfNotNull(it.album.art), it.tracks), ticket) }
    }

    /** What a play request just read about its file, for the player it opens (see FetchedSources). */
    val fetchedSources = tv.roxy.tv.data.FetchedSources()

    /** What follows an episode, for the player (see [tv.roxy.tv.data.ShowOrders]). */
    val showOrders = tv.roxy.tv.data.ShowOrders()

    /** Fonts of the files the player opens with their fonts apart, kept by their content (player/Fonts.kt). */
    val fonts by lazy {
        tv.roxy.tv.player.FontStore(java.io.File(cacheDir, "fonts"), list = { api.fonts(it) }, fetch = { s, i, into -> api.download(api.attachmentUrl(s, i), into) })
    }

    /** "Play on": this device as a player others drive, and as a remote for them. */
    lateinit var remote: RemotePlay
        private set

    /** Whether the app is what the screen shows, for the music on a TV. */
    val whileOpen by lazy { tv.roxy.tv.music.WhileOpen() }

    /** The app's screens call this from onStart and onStop. */
    fun setForeground(on: Boolean) {
        remote.setForeground(on)
        server.setForeground(on)
        whileOpen.setForeground(on)
    }

    /** The music's player, as the pages reach it (the service behind it starts with the first song). */
    lateinit var musicPlayer: tv.roxy.tv.music.MusicPlayer
        private set

    /** Podcasts and audiobooks: their player, their places, their copies on this phone (listen/ListenSide.kt). */
    lateinit var listen: tv.roxy.tv.listen.ListenSide
        private set

    /** The songs kept on this phone (music/Kept.kt). */
    lateinit var keptSongs: tv.roxy.tv.music.KeptSongs
        private set

    /** The hearts pressed on this phone (music/Hearts.kt). */
    lateinit var hearts: tv.roxy.tv.music.Hearts
        private set

    /** Albums, playlists and the liked songs kept on this phone whole, following their changes (music/KeptGroups.kt). */
    lateinit var keptGroups: tv.roxy.tv.music.KeptGroups
        private set

    /** Music Discover: the profile's gets, what it hid and its rows (music/Discover.kt). */
    lateinit var discover: tv.roxy.tv.music.Discover
        private set

    /** The listens the player counted that have not reached the server yet (music/Reports.kt). */
    lateinit var listens: tv.roxy.tv.music.ListenLog
        private set

    /** Hearts and playlist additions made while the server could not be reached, to be sent when it is back (music/Marks.kt; OA-3). */
    lateinit var later: tv.roxy.tv.music.Later
        private set
    private val sendingMarks = kotlinx.coroutines.sync.Mutex()

    /**
     * Sends what was made away (hearts, songs added to playlists), the oldest first: at the
     * start, for a profile that takes over, and when the server is back. What reached the
     * server is said once in passing; what it refused is said as any save it refused.
     */
    fun sendMarks() {
        if (!prefs.session.value.isLoggedIn) return
        scope.launch {
            if (!sendingMarks.tryLock()) return@launch
            try {
                val sent = tv.roxy.tv.music.sendMarks(
                    later.log, later::mine,
                    heart = { m ->
                        api.music.favorite(m.what, m.id, m.on)
                        hearts.sent(m.what, m.id, m.on)
                        if (m.what == "track") keptSongs.hearted(m.id, m.on)
                        keptGroups.hearted(m.what, m.id, m.on)
                    },
                    add = { m -> api.music.addToPlaylist(m.id, m.tracks); keptGroups.refresh(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, m.id)) },
                )
                tv.roxy.tv.music.marksSentWords(sent)?.let { saveFailures.say(tv.roxy.tv.data.SaveFailures.Said(it)) }
                for ((m, e) in sent.refused) {
                    if (m.kind == tv.roxy.tv.music.Mark.HEART) hearts.dropped(m.what, m.id)
                    saveFailures.tell(if (m.kind == tv.roxy.tv.music.Mark.HEART) tv.roxy.tv.music.heartNotSaved(m.what, m.on) else "Couldn't add the songs to " + m.name, e)
                }
            } finally {
                sendingMarks.unlock()
            }
        }
    }
    private val sendingListens = kotlinx.coroutines.sync.Mutex()

    /**
     * Sends the listens that wait, the oldest first: after one was counted, when the server is
     * back, and when the app starts. One sending at a time, so none goes out twice at once.
     */
    /**
     * Asks the server about the songs of a queue put back from earlier (MusicPlayer.lookAgain):
     * at the start, for a profile that takes over, and when the server is back.
     */
    private fun lookAgainAtTheQueue() {
        if (!prefs.session.value.isLoggedIn) return
        scope.launch { runCatching { musicPlayer.lookAgain() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else Timber.i("music: the kept queue's songs could not be asked for (%s)", it.message) } }
    }

    /** What fetching the kept songs waits for now: somebody signed in, and the Wi-Fi when "Wi-Fi only" is on (null: nothing). */
    private val keptWaitsFor: () -> tv.roxy.tv.music.KeptWait? = {
        when {
            !prefs.session.value.isLoggedIn -> tv.roxy.tv.music.KeptWait.SignIn
            !server.hasNetwork.value -> tv.roxy.tv.music.KeptWait.Network
            prefs.downloadsWifiOnly.value && !downloads.isUnmetered() -> tv.roxy.tv.music.KeptWait.Wifi
            else -> null
        }
    }

    /**
     * The server is back: copies that could not be fetched are tried again, and the kept
     * songs are asked about (one gone from the library goes from the phone).
     */
    /** [retryFailed]: the server's return (copies that failed are tried again, the kept groups catch up); else only the songs are asked about. */
    private fun settleKeptSongs(retryFailed: Boolean = true) {
        if (!prefs.session.value.isLoggedIn) return
        if (retryFailed) {
            keptSongs.retry()
            // The albums and playlists kept whole catch up with what they are now (songs added elsewhere, taken out).
            scope.launch { keptGroups.catchUp() }
        }
        val ids = keptSongs.index.value.songs.keys.toList()
        if (ids.isEmpty()) return
        scope.launch {
            runCatching { api.music.tracksByIds(ids).associateBy { it.id } }
                // And the covers, words and shapes not on the phone yet (songs kept before they travelled with them).
                .onSuccess { keptSongs.settle(it); keptSongs.fillExtras() }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else Timber.i("music: the kept songs could not be asked about (%s)", it.message) }
        }
    }

    fun sendListens() {
        if (!prefs.session.value.isLoggedIn) return
        scope.launch {
            if (!sendingListens.tryLock()) return@launch
            try { sendWaitingListens() } finally { sendingListens.unlock() }
        }
    }

    /** One sending of the signed-in login's listens that wait (the caller holds [sendingListens]). */
    private suspend fun sendWaitingListens() {
        val login = tv.roxy.tv.music.loginOf(prefs.session.value) ?: return
        val sent = tv.roxy.tv.music.sendListens(listens, mine = { tv.roxy.tv.music.listenIsOf(it, login) }) { api.music.played(it.trackId, it.at, it.profileId) }
        if (sent > 0) Timber.i("music: %d listen(s) reached the server, %d wait", sent, listens.all().size)
    }

    /**
     * Logs this device out (every profile of the login). What waits to be told the server
     * goes first, while the server answers (at most [LOG_OUT_SENDS_MS]): the listens counted
     * with the server away (a flight). What could not be sent stays on the phone, with the
     * songs kept on it and the downloads, and is sent when that login signs in here again
     * (error audit 2026-12-20, PM-6: a log out deleted both while its dialog said they stay).
     */
    suspend fun logOut() {
        kotlinx.coroutines.withTimeoutOrNull(LOG_OUT_SENDS_MS) {
            sendingListens.lock()
            try { sendWaitingListens() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Timber.i("music: the listens could not be sent before the log out (%s)", e.message) } finally { sendingListens.unlock() }
        }
        val told = runCatching { api.logout() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else Timber.w("logout: %s", it.message) }.isSuccess
        // The server never heard it (away): this device is signed out all the same, and the
        // sign-in page says the server still lists it (error audit TV-20).
        prefs.clearSession(signedOutWhy = if (told) null else LOGGED_OUT_UNTOLD)
    }

    /**
     * The phone's in-app player page, registered by the phone shell. Every "play" on the
     * phone opens it (the video in a box with the page under it, fullscreen by turning
     * the phone); without it (the TV) playback goes to the full-screen activity.
     */
    @Volatile var openPlayerPage: ((item: Item, fromStart: Boolean, startMs: Long?) -> Unit)? = null

    /** Opens Account → Server → Sonarr & Radarr (set by the phone layout), for "set up requests" prompts. */
    @Volatile var openArrSettings: (() -> Unit)? = null
    /** Phone: an admin's Identify / Edit details for a title ("identify" | "edit"), set by the phone UI. */
    var openTitleAdmin: ((tv.roxy.tv.api.Item, String) -> Unit)? = null

    /** Directory holding the bundled fallback fonts for libass (copied from assets). */
    lateinit var fontsDir: File
        private set

    override fun onCreate() {
        super.onCreate()
        // DebugTree builds a stack trace per call to name the tag; fine while debugging, too
        // costly on a TV for the player's logging. Other builds log info and above under one tag.
        if (BuildConfig.DEBUG) Timber.plant(Timber.DebugTree()) else Timber.plant(InfoTree)
        tv.roxy.tv.diagnostics.CrashReports.install(this)
        // The first read of a SharedPreferences file waits for the file to be loaded: on the
        // main thread that was 665 ms for Music Home's on the emulator (six-area audit L10).
        // Asked for here, off the main thread, each loads while the app starts.
        scope.launch(Dispatchers.IO) { for (name in PREFS_READ_AHEAD) getSharedPreferences(name, MODE_PRIVATE) }
        // Not in a unit test. Nothing reads them there (libmpv cannot load in a JVM test), and
        // every test gets an app of its own whose folder is kept until the whole run ends:
        // on a machine that has the fonts that was 39 MB a test, 12 GB a run, and the run
        // ended with "Disk quota exceeded" once it no longer fitted (2026-12-14).
        fontsDir = if (underUnitTest()) File(filesDir, "fonts") else Fonts.install(this)
        prefs = Prefs(this, scope)
        api = RoxyApi(prefs)
        // Before anything that begins work of its own and asks whether there is a network (a kept song was asked for with none, and failed).
        server = tv.roxy.tv.data.ServerStatus(this, api, prefs, scope)
        // The loader of pictures is one a process and fetches through the app it was made for:
        // in a unit test's process, where every test has an app of its own, that was the first
        // test's app for all of them (PictureLoaderPerAppTest).
        if (underUnitTest()) @OptIn(coil3.annotation.DelicateCoilApi::class) coil3.SingletonImageLoader.reset()
        // The server ended this device's sign-in: back to the sign-in page, which says why,
        // with the user name kept (error audit PV-11, TV-2, TV-7, EC-10). Only for the sign-in
        // the refused request carried: an answer to the one before a new sign-in is not this one's.
        api.onSignedOut = { token, reason ->
            scope.launch {
                if (prefs.session.value.token != token) return@launch
                Timber.w("the server signed this device out (%s)", reason ?: "no reason given")
                prefs.clearSession(signedOutWhy = tv.roxy.tv.api.signedOutWords(reason))
            }
        }
        downloads = Downloads(this, prefs, scope)
        prefs.onProfileForgotten = { downloads.dropPendingOf(it) }
        updates = Updates(this, api, prefs, scope)
        remote = RemotePlay(this, api, prefs, scope)
        musicPlayer = tv.roxy.tv.music.MusicPlayer(this, baseUrl = { api.baseUrl }, music = { api.music }, kept = tv.roxy.tv.music.QueueFiles(filesDir), profile = { prefs.session.value.profileId }, autoplay = { prefs.musicAutoplay.value }, scope = scope)
        listen = tv.roxy.tv.listen.ListenSide(this, api, prefs, server, scope, unmetered = { downloads.isUnmetered() })
        // Whose bar stands, and whose a headset's Play is, with the app gone too: the one of the two that sounded last.
        scope.launch { musicPlayer.now.map { it.playing || it.loading }.distinctUntilChanged().collect { if (it) prefs.setLastSound("music") } }
        listens = tv.roxy.tv.music.ListenLog(File(filesDir, "music-listens.json"))
        // A heart the server took: the liked songs, kept on the phone, take the song or let it go (KeptGroups.hearted). One it
        // did not take goes back and is said (SaveFailures).
        // A heart pressed with no answer from the server (a flight) is kept to be sent when it is back, and said so (OA-3).
        later = tv.roxy.tv.music.Later(
            tv.roxy.tv.music.MarksLog(File(filesDir, "music-marks.json")), profile = { prefs.session.value.profileId }, login = { tv.roxy.tv.music.loginOf(prefs.session.value) },
            hasNetwork = { server.hasNetwork.value },
            playlists = { keptGroups.list().let { g -> tv.roxy.tv.music.KeptLibrary(keptSongs.index.value, g, prefs.session.value.profileId).playlists } },
            place = if (isTelevision(this)) "TV" else "phone",
        )
        hearts = tv.roxy.tv.music.Hearts(
            scope, notSaved = { kind, on, e -> saveFailures.tell(tv.roxy.tv.music.heartNotSaved(kind, on), e) },
            later = { kind, id, on -> later.heart(kind, id, on); saveFailures.say(tv.roxy.tv.data.SaveFailures.Said(later.heartWords(kind, on))); true },
        ) { kind, id, on ->
            api.music.favorite(kind, id, on)
            // Taken: one made away on the same thing no longer waits (it would undo this), and the kept song says it.
            later.settled(kind, id)
            if (kind == "track") keptSongs.hearted(id, on)
            keptGroups.hearted(kind, id, on)
        }
        keptSongs = tv.roxy.tv.music.KeptSongs(
            File(filesDir, "music-kept"), scope,
            fetch = { track, to, progress -> tv.roxy.tv.music.fetchSong(api.http, tv.roxy.tv.music.keptUrl(api.baseUrl, track), to, progress) },
            // The same word as for shows: on Wi-Fi only, unless that was turned off.
            // Signed out, nothing is fetched (the songs stay, and wait for a sign-in: D1).
            mayFetch = { keptWaitsFor() == null },
            // What waited when the app last went goes on now, and the process is kept up while songs are fetched.
            startNow = prefs.session.value.isLoggedIn, onWork = { tv.roxy.tv.music.KeptService.start(this) },
            // Once, and again only after a writing went through (error audit 2026-12-20, EC-2).
            unwritten = { scope.launch { saveFailures.say(tv.roxy.tv.data.SaveFailures.Said(tv.roxy.tv.music.KEPT_UNWRITTEN)) } },
            waitsFor = keptWaitsFor,
            // A song that could not be kept is said, with why and a way to try again (error audit 2026-12-20, PM-4).
            couldNotKeep = { failed -> saveFailures.say(tv.roxy.tv.data.SaveFailures.Said(tv.roxy.tv.music.keptFailedWords(failed)) { keptSongs.retry() }) },
            // A kept song's cover, words and shape travel with it (offline audit OM-4).
            extras = tv.roxy.tv.music.KeptExtras(
                File(filesDir, "music-kept"),
                fetchCover = { art, to -> tv.roxy.tv.music.fetchCoverInto(api.http, api.music.artUrl(art, tv.roxy.tv.music.KEPT_COVER_PX) ?: throw java.io.FileNotFoundException("no such cover"), to) },
                fetchLyrics = { id -> api.music.lyrics(id) }, fetchWave = { id -> api.music.waveform(id) },
            ),
        )
        api.music.keptLyrics = { id -> keptSongs.extras?.lyrics(id) }
        api.music.keptWave = { id -> keptSongs.extras?.wave(id) }
        if (!underUnitTest()) tv.roxy.tv.music.KeptService.followNetworks(this, keptSongs)
        keptGroups = tv.roxy.tv.music.KeptGroups(
            File(filesDir, "music-kept"), keptSongs, scope,
            read = { key -> tv.roxy.tv.music.readGroup(api.music, key) }, track = { id -> api.music.tracksByIds(listOf(id)).firstOrNull() },
            profile = { prefs.session.value.profileId }, playlists = { api.music.playlists() },
        )
        // The covers, words and shapes of songs kept before they travelled with them, or that could not be fetched then (OM-4).
        if (prefs.session.value.isLoggedIn) keptSongs.fillExtras()
        // At the start, and for each profile that takes over (its playlists and liked songs are its own), the kept groups
        // catch up with what they are now. (When the server is back: settleKeptSongs.)
        scope.launch { prefs.session.map { it.isLoggedIn to it.profileId }.distinctUntilChanged().collect { (signedIn, _) -> if (signedIn) keptGroups.catchUp() } }
        // "Wi-Fi only" turned off: the songs that waited for Wi-Fi are fetched now, as the downloads are.
        scope.launch { prefs.downloadsWifiOnly.drop(1).collect { if (!it) { keptSongs.work(); keptSongs.fillExtrasOwed() } } }
        api.music.tick = hearts::tick
        api.music.rowsSeen = hearts::seen
        discover = tv.roxy.tv.music.Discover(scope, api.music, hearts::tick)
        // The queue is a profile's: put back for the one in use, and gone from the bar when another takes over. Signed in
        // (again): the listens that waited for this login go out.
        scope.launch { prefs.session.map { it.profileId }.distinctUntilChanged().collect { id -> musicPlayer.profileIs(id); hearts.forget(); hearts.pending(later.log.hearts(id)); discover.forget(); lookAgainAtTheQueue(); sendListens(); sendMarks(); if (prefs.session.value.isLoggedIn) keptSongs.work() } }
        // Signed out: its profiles' queues go. The listens not sent yet wait for that login to sign in here again, and the
        // songs kept on the phone stay, as the downloads do (Drew's call D1, error audit 2026-12-20: the log-out dialog says
        // so, and both were deleted).
        scope.launch { prefs.session.map { it.isLoggedIn }.distinctUntilChanged().collect { if (!it) musicPlayer.signedOut() } }
        // Kept songs found on the phone with no index to name them (it could not be read): the library is asked what they
        // are at once, not at the server's next return (EC-2).
        if (keptSongs.index.value.songs.values.any { it.found }) settleKeptSongs(retryFailed = false)
        // Where the player stands is written down every few seconds while a song plays, and
        // nothing runs while none does (six-area audit L8: a loop that woke every 10 s for good).
        scope.launch { keepPlaceWhilePlaying(musicPlayer.now.map { it.playing }) { musicPlayer.keepPlace() } }
        // Back after a restart or a Wi-Fi drop: positions saved meanwhile go up, waiting downloads resume.
        // And what was watched elsewhere meanwhile reaches the downloads (offline audit OV-1).
        server.onBack = {
            scope.launch { downloads.syncProgress(api); downloads.kick(); downloads.learnFromServer(api) }; sendListens(); sendMarks(); lookAgainAtTheQueue(); settleKeptSongs()
            scope.launch { manga.places.tellUnsent() }
            listen.serverBack()
            // "Server not answering. Press Play to try again." (or, with no network, its own words): it is back (PM-3).
            if (tv.roxy.tv.music.asksForPlay(musicPlayer.note.value)) musicPlayer.tell(null)
        }
        sendListens()
        followTheServerOnTheLauncher()
        if (prefs.session.value.isLoggedIn) {
            tv.roxy.tv.diagnostics.CrashReports.sendPending(this, api, scope)
            // How earlier runs ended when that left no crash file: an ANR, a native crash, a kill for memory.
            scope.launch(Dispatchers.IO) { tv.roxy.tv.diagnostics.ExitReports.sendNew(this@RoxyApp) { api.reportCrash(it) } }
        }
        Timber.i("Roxy TV started. server=%s user=%s fontsDir=%s", prefs.session.value.serverUrl, prefs.session.value.userName, fontsDir)
    }

    /**
     * A TV's launcher row (Watch Next) follows the server's Continue Watching, not only this
     * TV's player: every hour (WatchNextJob), when the server says watch state changed (a
     * nudge, a title marked here), and at the app's stop (MainActivity.onStop).
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun followTheServerOnTheLauncher() {
        if (underUnitTest() || !tv.roxy.tv.tv.WatchNext.supported(this)) return
        tv.roxy.tv.tv.WatchNextJob.schedule(this)
        scope.launch { items.changes.drop(1).debounce(3_000).collect { tv.roxy.tv.tv.WatchNext.sync(this@RoxyApp) } }
    }

    /**
     * (Android ends an app with its process and never calls this. A unit test's app is ended so, in a process that goes
     * on: what it had begun went on too, and wrote into the settings of the tests after it, which are one file for all.)
     */
    override fun onTerminate() {
        scope.cancel()
        super.onTerminate()
    }

    /** Coil loads images through the API's OkHttp client, so every image request carries the Bearer token. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { api.http }, cacheStrategy = { tv.roxy.tv.ui.PicturesKept }))
                // An image is the same image at each of the server's addresses: one copy on disk.
                add(coil3.intercept.Interceptor { chain -> picturesAhead.load(chain.request) { chain.proceed() } })
                add(coil3.intercept.Interceptor { chain -> chain.withRequest(withServerImageKey(chain.request, api::imageCacheKey)).proceed() })
            }
            // The fade-in is one animation per card as thumbnails land: a phone shrugs, a TV's processor stutters.
            .crossfade(!isTelevision(this))
            .eventListener(object : coil3.EventListener() {
                override fun onSuccess(request: coil3.request.ImageRequest, result: coil3.request.SuccessResult) { if (!tv.roxy.tv.ui.PicturesAhead.isAhead(request)) tv.roxy.tv.ui.PageClock.picture(request.data.toString()) }
            })
            // Kept in the system's folder for temporary files, which on a device is this app's own; on a computer
            // it is everybody's and stays: a unit test found the pictures of the runs before it (PictureLoaderPerAppTest).
            .apply { if (underUnitTest()) diskCache(DiskCache.Builder().directory(File(cacheDir, "pictures")).build()) }
            .build()

    companion object {
        fun get(context: Context): RoxyApp = context.applicationContext as RoxyApp

        /**
         * The SharedPreferences files read on the main thread (a page, the player's start), by
         * name: loaded ahead at the start. A new one goes here too (PrefsReadAheadTest).
         */
        internal val PREFS_READ_AHEAD = listOf("roxy-wrapped", "player-offsets", "audio", "roxy-lines", "roxy-manga", "roxy-listen", "roxy-listen-last")

        /** How long a log out waits for the listens that wait to be sent first (RoxyApp.logOut). */
        const val LOG_OUT_SENDS_MS = 5_000L

        /** Run by Robolectric on a computer, not on a device (it names itself in the build's fingerprint). */
        fun underUnitTest(): Boolean = android.os.Build.FINGERPRINT == "robolectric"
    }
}

/** Runs [keep] every [everyMs] while [playing] says so; nothing wakes while it does not ([sleep]: tests count the waits). */
internal suspend fun keepPlaceWhilePlaying(
    playing: kotlinx.coroutines.flow.Flow<Boolean>, everyMs: Long = 10_000,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }, keep: () -> Unit,
) {
    playing.distinctUntilChanged().collectLatest { on -> while (on) { sleep(everyMs); keep() } }
}

/**
 * [request] with its disk-cache key set by [keyOf] (see RoxyApi.imageCacheKey) when it
 * asks for an address and has no key of its own. The memory cache keeps its own keys
 * (they carry the size, and the placeholder lookups name them by address).
 */
fun withServerImageKey(request: coil3.request.ImageRequest, keyOf: (String) -> String?): coil3.request.ImageRequest {
    if (request.diskCacheKey != null) return request
    val url = when (val d = request.data) { is String -> d; is coil3.Uri -> d.toString(); else -> return request }
    val key = keyOf(url) ?: return request
    return request.newBuilder().diskCacheKey(key).build()
}

/**
 * Copies every font in the assets fonts folder into filesDir/fonts once per app version, so
 * libmpv can read them from disk. A stamp file holds the version that copied them: an
 * unchanged install skips the whole folder (51 fonts, about 39 MB, used to be inflated and
 * rewritten on the main thread at every cold start because the size check never matched
 * compressed assets).
 */
object Fonts {
    fun install(context: Context): File {
        val dir = File(context.filesDir, "fonts").apply { mkdirs() }
        val stamp = File(dir, ".installed")
        val version = BuildConfig.VERSION_CODE.toString()
        if (runCatching { stamp.readText() }.getOrNull() == version) return dir
        val assets = context.assets
        val names = runCatching { assets.list("fonts")?.toList().orEmpty() }.getOrDefault(emptyList())
        for (name in names) {
            if (!name.endsWith(".ttf") && !name.endsWith(".ttc") && !name.endsWith(".otf")) continue
            val target = File(dir, name)
            val size = runCatching { assets.openFd("fonts/$name").use { it.length } }.getOrNull()
            if (target.exists() && size != null && target.length() == size) continue
            assets.open("fonts/$name").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            Timber.i("Installed font %s (%d bytes)", name, target.length())
        }
        runCatching { stamp.writeText(version) }
        return dir
    }
}

/** Release / perf logging: info and above, one fixed tag, no stack walk per line. */
private object InfoTree : Timber.Tree() {
    override fun isLoggable(tag: String?, priority: Int): Boolean = priority >= android.util.Log.INFO
    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        android.util.Log.println(priority, "Roxy", message)
        if (t != null) android.util.Log.println(priority, "Roxy", android.util.Log.getStackTraceString(t))
    }
}

/** The sign-in page's line after a log out the server did not hear (it was away). */
const val LOGGED_OUT_UNTOLD = "Signed out on this device. Roxy couldn't be reached, so it still lists this device: remove it under Account → Devices in Roxy on the web."
